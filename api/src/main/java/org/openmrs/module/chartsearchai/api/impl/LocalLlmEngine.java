/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.impl;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.util.OpenmrsUtil;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartTooLargeException;
import org.openmrs.module.chartsearchai.api.provider.CancellationSignal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Local LLM engine that manages an embedded llama-server subprocess for GGUF
 * model inference. The server is started lazily on first use and automatically
 * stopped after an idle period to free memory. It exposes an
 * OpenAI-compatible chat completions API internally.
 *
 * <p>Public methods ({@code infer}, {@code inferStreaming}, {@code warmup},
 * {@code close}) are {@code synchronized} so that only one call is in flight
 * at a time. Three reasons:
 * <ul>
 *   <li>The subprocess is launched with {@code --parallel 1} (see
 *       {@link #buildServerCommand}), so concurrent callers would queue inside
 *       llama-server with no parallelism gain.</li>
 *   <li>The prefix-cache-reuse strategy ({@code --cache-reuse} +
 *       {@code cache_prompt=true}, primed by {@link #warmup}) assumes serial
 *       access on the same chart prefix; interleaved calls with different
 *       prefixes would thrash the KV cache and erase the warmup gain.</li>
 *   <li>Subprocess and HTTP-client lifecycle state ({@code serverProcess},
 *       {@code loadedModelPath}, {@code loadedContextSize}, {@code httpClient},
 *       {@code endpoint}, {@code idleUnloadFuture}) is shared mutable state that
 *       {@link #ensureServerRunning} and the idle timer mutate; without the
 *       monitor, callers could race on start/stop or tear down the
 *       {@code HttpClient} mid-request.</li>
 * </ul>
 * {@link RemoteLlmEngine} does not synchronize {@code infer} for this reason —
 * the remote endpoint handles concurrency itself and there is no subprocess to
 * manage.
 *
 * <p>See {@code docs/adr.md} &mdash; Decision 12: Concurrency model &mdash;
 * for the fuller rationale (alternatives considered, impact on concurrent
 * users, future options).
 */
@Component("chartSearchAi.localLlmEngine")
public class LocalLlmEngine implements LlmEngine {

	private static final Logger log = LoggerFactory.getLogger(LocalLlmEngine.class);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/**
	 * How long {@link #waitForServerReady} polls {@code /health}. It bounds the POLL and not the
	 * whole of {@code startServer}: the deadline is tested at the top of each iteration, so the
	 * final health request, the two readiness probes after it, the wait
	 * {@link #CHILD_BIND_SETTLE_MS} bounds and any teardown on a refusal are all spent past it —
	 * and all of it under the engine monitor. Do not read this as a ceiling on how long a start can
	 * hold the lock.
	 */
	private static final int SERVER_STARTUP_TIMEOUT_SECONDS = 120;

	private static final int HEALTH_POLL_INTERVAL_MS = 500;

	/** No {@code -t}: llama-server picks its own thread count. What an unset {@code chartsearchai.llm.threads} means. */
	static final int THREADS_AUTO = 0;

	/**
	 * How long after the child was launched its bind attempt has been decided, one way or the
	 * other — and so the earliest moment at which the child's liveness distinguishes a child that
	 * HOLDS the port from one that has not yet tried for it. Only one process can hold
	 * {@code 127.0.0.1:<port>}, so a child still alive past this point is the listener answering
	 * there; a child that lost the port is gone by it.
	 *
	 * <p>{@code docs/adr.md} Decision 107 row 7 measured the bind 0.138 s after exec — before the
	 * model is touched — and row 9 the exit ~0.06 s after losing it, so this is about two and a
	 * half times what a doomed child needs to announce itself by dying. A host slow enough to
	 * exceed it is the residue, which that decision names rather than claims away.
	 *
	 * <p>It is counted from the launch and not from the health reply, which is what keeps it off
	 * the ordinary start path: {@code /health} answers {@code ok} only once the model is loaded, so
	 * on any start that actually loaded one the window has long since passed and
	 * {@link #requireListenerMayBeServed} waits no further. The wait it can cost is therefore
	 * bounded by this value and paid only by a start whose first healthy reply arrives inside the
	 * window — which is the impostor case.
	 */
	static final long CHILD_BIND_SETTLE_MS = 500;

	/** How long {@link #requireLoopbackPortFree} waits for its connection. Loopback refuses
	 *  immediately when nothing listens, so this bounds only a pathological case. */
	private static final int PORT_PROBE_TIMEOUT_MS = 250;

	/** How many of the child's last output lines a startup failure quotes. */
	private static final int RECENT_SERVER_OUTPUT_LINES = 5;

	/** How long {@link #stopServer()} waits for a forcibly-destroyed child to be reaped, so the
	 *  next start's port check does not meet it still listening. Short because this is held under
	 *  the engine monitor. */
	private static final int REAP_WAIT_SECONDS = 2;


	/** Volatile so that {@link #serverHandle()} can read it without the monitor a running query holds. */
	private volatile Process serverProcess;

	private String loadedModelPath;

	private int loadedContextSize = -1;

	/** The {@code -t} the running server was launched with, so a change to {@code chartsearchai.llm.threads}
	 *  restarts it. */
	private int loadedThreads = THREADS_AUTO;

	/** The resolved KV-cache directory the running server was configured for (the
	 *  {@link #resolveKvCacheDir()} value at launch; null when disabled). Used ONLY for the restart
	 *  decision — it must reflect intent, not whether the directory could be created, otherwise a
	 *  one-time {@code mkdirs} failure (effective path nulled below) would never equal the intended
	 *  path and the server would restart on every call. */
	private String loadedKvCacheDir;

	/** The {@code --slot-save-path} the running server was actually launched with, or null when KV
	 *  persistence is off OR the directory could not be created. Save/restore is gated on this, so a
	 *  server running without the flag never attempts (and logs) doomed slot calls. */
	private String loadedSlotSavePath;

	/** The identity of the llama-server binary the running server was launched from; see {@link #kvDiscriminator()}. */
	private String loadedServerBuild;

	private int serverPort;

	/** How the running server is addressed and authenticated: the loopback URLs plus the secret
	 *  minted for THIS start. Every request the engine sends is built by this object — see
	 *  {@link LlamaServerEndpoint} for why there is exactly one. Cleared by {@link #stopServer()},
	 *  but do NOT read it as "a server is running": the crash path reaches {@code startServer}
	 *  without {@code stopServer}, so a dead child's endpoint can still be here. Nothing reads it
	 *  in that state, because {@code startServer} replaces it before any request is built. */
	private LlamaServerEndpoint endpoint;

	/**
	 * The last lines the child wrote before it died, so a startup failure can say WHY. What it
	 * catches is an ARGUMENT this build does not accept — {@code error: invalid argument: …},
	 * which llama-server prints directly rather than through its log system, so it survives the
	 * {@code --log-disable} the launch passes. That is the shape #445 introduced, by adding two
	 * flags an older or operator-supplied build may reject. It does NOT catch a failed bind or a
	 * missing model file: measured, those go through the log system and {@code --log-disable}
	 * suppresses them, leaving the backend's startup banner instead, which is why the failure
	 * message says so rather than presenting the banner as a cause. Guarded by its own lock — see
	 * {@link #rememberServerOutput}.
	 *
	 * <p>Replaced per start rather than cleared, and each start's drain thread closes over ITS
	 * deque: the predecessor's thread is never joined, so a line it had not yet read would
	 * otherwise land after a clear and be quoted as the new child's.
	 */
	private java.util.Deque<String> recentServerOutput = new java.util.ArrayDeque<>();

	/**
	 * A child this engine gave up on without seeing it reaped — the forcible-destroy and interrupt
	 * paths. Kept so that {@link #startServer} can try again rather than leave an orphan holding
	 * the port with nothing in the module able to kill it.
	 *
	 * <p>Cleared only by {@link #reapAbandonedProcess()}, which only a start reaches, so
	 * {@code close()} and {@code shutdown()} leave it set and a second abandonment overwrites the
	 * first. Both are tolerable rather than tidy, and the reason is that every setter has ALREADY
	 * sent {@code destroyForcibly}: what is held is a handle to something being killed, not a
	 * running server, and it is not read for any purpose except that one retry.
	 */
	private Process abandonedProcess;

	private HttpClient httpClient;

	private final ScheduledExecutorService idleTimer = Executors.newSingleThreadScheduledExecutor(
			r -> {
				Thread t = new Thread(r, "chartsearchai-llm-idle-timer");
				t.setDaemon(true);
				return t;
			});

	private ScheduledFuture<?> idleUnloadFuture;

	/** When the engine last started a server or completed a call, on {@link #clock}. */
	private long lastActivityNanos;

	/** The idle timeout the last arming read; 0 when that arming turned idle unloading off. */
	private int armedIdleMinutes;

	/** Monotonic nanoseconds; package-private so a test can move time without waiting. */
	LongSupplier clock = System::nanoTime;

	@Override
	public synchronized InferenceResult infer(String systemPrompt, String userMessage,
			int timeoutSeconds) {
		return infer(systemPrompt, userMessage, timeoutSeconds, ReferenceRecords.ABSENT);
	}

	@Override
	public synchronized InferenceResult infer(String systemPrompt, String userMessage,
			int timeoutSeconds, final ReferenceRecords referenceRecords) {
		ensureServerRunning();
		return postForResult(buildRequestBody(systemPrompt, userMessage, false, referenceRecords),
				timeoutSeconds);
	}

	/**
	 * As {@link #infer(String, String, int, ReferenceRecords)}, starting from the patient's saved chart prefix as
	 * {@link #inferStreaming} does, so a {@code /search} answer depends on its prompt and not on what this server
	 * ran before it (ADR Decisions 157, 164).
	 */
	@Override
	public synchronized InferenceResult infer(String systemPrompt, String userMessage, int timeoutSeconds,
			String cacheScope, String cacheSeed, final ReferenceRecords referenceRecords) {
		ensureServerRunning();
		startFromSavedPrefix(systemPrompt, timeoutSeconds, cacheScope, cacheSeed);
		return postForResult(buildRequestBody(systemPrompt, userMessage, false, referenceRecords),
				timeoutSeconds);
	}

	/**
	 * Restores the patient's saved chart prefix into the slot before an answer, making the entry first where there is
	 * none — the ONE place the rule lives for both answer paths ({@link #inferStreaming} and the scoped
	 * {@link #infer}). A null {@code cacheSeed}, or KV persistence off, does nothing.
	 */
	private void startFromSavedPrefix(String systemPrompt, int timeoutSeconds, String cacheScope, String cacheSeed) {
		// Every query starts from the patient's SAVED chart prefix, restored into the slot, and never
		// from whatever the slot last held — ADR Decision 157. llama-server's prefix reuse is
		// deterministic per path but not equal across paths, so a slot left by a warmup, by an earlier
		// question, by this question a moment ago or by a fresh prefill each moved a borderline answer
		// (measured on the demo and locally). The seed is the question-INDEPENDENT prefix #warmup
		// primes, so warmup-saved and query-saved entries share one filename per patient+chart; a
		// missing entry is made the way warmup makes it, and then restored like any other, because a
		// slot that has just been primed is itself a different path from one restored from disk.
		String cacheDir = loadedSlotSavePath;
		String cacheKey = (cacheDir != null && cacheSeed != null)
				? kvCacheKey(cacheScope, systemPrompt, cacheSeed, kvDiscriminator())
				: null;
		KvQueryAction action = kvQueryAction(cacheKey != null,
				cacheKey != null && new File(cacheDir, cacheKey).isFile());
		if (action == KvQueryAction.PRIME_SAVE_AND_RESTORE) {
			primeAndPersist(systemPrompt, cacheSeed, timeoutSeconds, cacheKey, cacheScope, cacheDir, false);
		}
		if (action != KvQueryAction.NONE) {
			if (restoreSlot(cacheKey, timeoutSeconds)) {
				log.debug("Query restored KV cache from disk: {}", cacheKey);
			}
			else {
				log.warn("Query could not restore the saved KV prefix {}; this answer starts from "
						+ "whatever the server last held, so the same question may be answered "
						+ "differently next time", cacheKey);
			}
		}
	}

	@Override
	public synchronized InferenceResult infer(String systemPrompt, String userMessage,
			int timeoutSeconds, ObjectNode responseFormat) {
		ensureServerRunning();
		String requestBody = responseFormat == null
				? buildRequestBody(systemPrompt, userMessage, false)
				: buildRequestBody(systemPrompt, userMessage, false,
						ChartSearchAiConstants.DEFAULT_LLM_MAX_OUTPUT_TOKENS, responseFormat);
		return postForResult(requestBody, timeoutSeconds);
	}

	/**
	 * Sends a pre-built request body to the local llama-server and parses the (non-streaming)
	 * result. Shared by every {@link #infer} overload. Called only from {@code synchronized}
	 * methods, so it runs under the engine lock.
	 */
	private InferenceResult postForResult(String requestBody, int timeoutSeconds) {
		HttpRequest request = completionsRequest(requestBody, timeoutSeconds);

		try {
			HttpResponse<String> response = getHttpClient().send(request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				log.error("Local llama-server returned HTTP {}: {}", response.statusCode(),
						truncate(response.body()));
				rejectIfUnauthorized(response.statusCode());
				if (response.statusCode() == 400 && LlmResponseParser.isContextOverflowError(response.body())) {
					throw new ChartTooLargeException(
							"Patient chart exceeds the LLM context window of "
									+ getContextSize() + " tokens. Increase "
									+ ChartSearchAiConstants.GP_LLM_CONTEXT_SIZE
									+ " or enable embedding pre-filter.");
				}
				throw new APIException("Local llama-server returned HTTP " + response.statusCode());
			}

			resetIdleTimer();
			return LlmResponseParser.parseResponse(response.body(), log);
		}
		catch (IOException e) {
			throw new APIException("Failed to call local llama-server: " + e.getMessage(), e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new APIException("Local llama-server call was interrupted", e);
		}
	}

	/** Exact prompt count after llama-server applies this model's chat template. */
	synchronized int countChatInputTokens(String systemPrompt, String userMessage) {
		ensureServerRunning();
		try {
			return requestChatInputTokenCount(getHttpClient(), endpoint, systemPrompt, userMessage);
		}
		catch (IOException e) {
			throw new APIException("Failed to count local chat input tokens: " + e.getMessage(), e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new APIException("Local chat input token count was interrupted", e);
		}
		finally {
			resetIdleTimer();
		}
	}

	/** Package-visible transport seam for llama.cpp's chat-template-aware count endpoint. */
	static int requestChatInputTokenCount(HttpClient client, LlamaServerEndpoint endpoint, String systemPrompt,
			String userMessage) throws IOException, InterruptedException {
		ObjectNode body = MAPPER.createObjectNode();
		body.set("messages", ChatMessages.systemAndUser(MAPPER, systemPrompt, userMessage));
		HttpRequest request = endpoint.request(endpoint.inputTokensUrl(), Duration.ofSeconds(30))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body),
						StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> response = client.send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new APIException("Local chat input token count returned HTTP "
					+ response.statusCode());
		}
		JsonNode root = MAPPER.readTree(response.body());
		JsonNode count = root.get("input_tokens");
		// An integral, non-negative count only: canConvertToInt alone reads -0.5 as 0 and 41.9 as 41.
		if (count == null || !count.isIntegralNumber() || !count.canConvertToInt() || count.asInt() < 0) {
			throw new APIException("Local chat input token count returned malformed JSON");
		}
		return count.asInt();
	}

	@Override
	public synchronized InferenceResult inferStreaming(String systemPrompt, String userMessage,
			int timeoutSeconds, Consumer<String> tokenConsumer) {
		return inferStreaming(systemPrompt, userMessage, timeoutSeconds, tokenConsumer, null, null);
	}

	@Override
	public synchronized InferenceResult inferStreaming(String systemPrompt, String userMessage,
			int timeoutSeconds, Consumer<String> tokenConsumer, String cacheScope, String cacheSeed) {
		return inferStreaming(systemPrompt, userMessage, timeoutSeconds, tokenConsumer, cacheScope,
				cacheSeed, ReferenceRecords.ABSENT);
	}

	@Override
	public synchronized InferenceResult inferStreaming(String systemPrompt, String userMessage,
			int timeoutSeconds, Consumer<String> tokenConsumer, String cacheScope, String cacheSeed,
			final ReferenceRecords referenceRecords) {
		return inferStreaming(systemPrompt, userMessage, timeoutSeconds, tokenConsumer,
				cacheScope, cacheSeed, referenceRecords, CancellationSignal.NONE);
	}

	@Override
	public synchronized InferenceResult inferStreaming(String systemPrompt, String userMessage,
			int timeoutSeconds, Consumer<String> tokenConsumer, String cacheScope, String cacheSeed,
			final ReferenceRecords referenceRecords, CancellationSignal cancellation) {
		ensureServerRunning();

		startFromSavedPrefix(systemPrompt, timeoutSeconds, cacheScope, cacheSeed);

		String requestBody = buildRequestBody(systemPrompt, userMessage, true, referenceRecords);

		HttpRequest request = completionsRequest(requestBody, timeoutSeconds);

		try {
			HttpResponse<InputStream> response = getHttpClient().send(request,
					HttpResponse.BodyHandlers.ofInputStream());

			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
				log.error("Local llama-server returned HTTP {}: {}", response.statusCode(),
						truncate(body));
				rejectIfUnauthorized(response.statusCode());
				if (response.statusCode() == 400 && LlmResponseParser.isContextOverflowError(body)) {
					throw new ChartTooLargeException(
							"Patient chart exceeds the LLM context window of "
									+ getContextSize() + " tokens. Increase "
									+ ChartSearchAiConstants.GP_LLM_CONTEXT_SIZE
									+ " or enable embedding pre-filter.");
				}
				throw new APIException("Local llama-server returned HTTP " + response.statusCode());
			}

			InputStream responseBody = response.body();
			cancellation.bindCloseable(responseBody);
			InferenceResult result;
			try {
				result = LlmResponseParser.parseStreamingResponse(responseBody, tokenConsumer, log);
			}
			finally {
				cancellation.unbindCloseable(responseBody);
			}

			resetIdleTimer();
			return result;
		}
		catch (IOException e) {
			throw new APIException("Failed to call local llama-server: " + e.getMessage(), e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new APIException("Local llama-server call was interrupted", e);
		}
	}

	/**
	 * The disk-KV action a query takes, given whether KV persistence is active for this call
	 * ({@code kvEnabled}: a slot-save-path is configured and a cache seed was supplied) and whether
	 * the chart's prefix is saved on disk ({@code fileExists}). Pure so the policy is unit tested
	 * without a live server.
	 *
	 * <p>Whether the prefix is already in the server's RAM is deliberately NOT an input: a query
	 * restores even then, because what the slot holds depends on what ran before, and the answer
	 * must not (ADR Decision 157). The restore is the price — measured at about 9 ms for a 51 MB
	 * entry from the page cache.
	 *
	 * <ul>
	 *   <li>{@code NONE} — KV off: the query starts from whatever the slot holds, and so can still
	 *       depend on it.</li>
	 *   <li>{@code RESTORE} — the entry exists: load it, then answer.</li>
	 *   <li>{@code PRIME_SAVE_AND_RESTORE} — no entry: make it exactly as {@link #warmup} does,
	 *       then restore it like any other, since a just-primed slot is not the same path as a
	 *       restored one.</li>
	 * </ul>
	 */
	enum KvQueryAction {
		NONE, RESTORE, PRIME_SAVE_AND_RESTORE
	}

	static KvQueryAction kvQueryAction(boolean kvEnabled, boolean fileExists) {
		if (!kvEnabled) {
			return KvQueryAction.NONE;
		}
		return fileExists ? KvQueryAction.RESTORE : KvQueryAction.PRIME_SAVE_AND_RESTORE;
	}

	@Override
	public synchronized void warmup(String systemPrompt, String userMessage, int timeoutSeconds) {
		warmup(systemPrompt, userMessage, timeoutSeconds, null);
	}

	@Override
	public synchronized void warmup(String systemPrompt, String userMessage, int timeoutSeconds,
			String cacheScope) {
		warmup(systemPrompt, userMessage, timeoutSeconds, cacheScope, false);
	}

	@Override
	public synchronized void warmup(String systemPrompt, String userMessage, int timeoutSeconds,
			String cacheScope, boolean pin) {
		ensureServerRunning();

		// Disk-persisted KV cache (on by default). When enabled, a patient's prefilled chart KV is
		// restored from disk (I/O-bound, tens of ms) instead of recomputed (CPU-bound, tens of
		// seconds to minutes on a GPU-less host). The key is the exact prompt prefix scoped by the
		// patient UUID, so a restore only ever reuses the right patient's state. The restored KV is
		// NOT what a fresh prefill of the whole question would produce — close, and different enough
		// to move a borderline answer — which is why every query now restores the same entry before
		// it answers (ADR Decision 157) rather than only a cold one. On a miss we prefill as before
		// and then save, so the next visit (or the next process lifetime) is fast — and the save
		// replaces this patient's previous entry so a changed chart leaves no orphan.
		String cacheDir = loadedSlotSavePath;
		// Bind the key to the model, context and llama-server build the server is actually running
		// (set by ensureServerRunning above), so a KV saved under one model is never restored under
		// another — including a model file replaced in place at the same path (a redeploy that
		// ships a newer gguf into the preserved volume), which the path alone would not catch — and
		// a slot saved by one build is never handed to another, which refuses it.
		String discriminator = kvDiscriminator();
		String cacheKey = cacheDir != null
				? kvCacheKey(cacheScope, systemPrompt, userMessage, discriminator) : null;
		if (cacheKey != null && new File(cacheDir, cacheKey).isFile()
				&& restoreSlot(cacheKey, timeoutSeconds)) {
			log.warn("Warmup restored KV cache from disk: {}", cacheKey);
			// A prewarm pass over a patient already prefilled by an earlier query finds the .bin on
			// disk and only needs to pin it (no re-prefill) so it joins the durable corpus.
			if (pin) {
				writePinMarker(new File(cacheDir), cacheKey);
			}
			resetIdleTimer();
			return;
		}

		if (primeAndPersist(systemPrompt, userMessage, timeoutSeconds, cacheKey, cacheScope, cacheDir, pin)) {
			resetIdleTimer();
		}
	}

	/**
	 * Prefills the question-independent chart prefix and, when {@code cacheKey} is non-null, saves
	 * it as the patient's entry. The ONE way an entry is made — by {@link #warmup} and by a query
	 * that found none — so every entry a query restores was computed the same way (ADR Decision 157).
	 * Returns whether the prefill succeeded; a failure is logged, never thrown, except a refused key.
	 */
	private boolean primeAndPersist(String systemPrompt, String userMessage, int timeoutSeconds,
			String cacheKey, String cacheScope, String cacheDir, boolean pin) {
		// max_tokens=1 forces llama-server to do the prompt prefill (loading the system+user
		// message into the KV cache) without spending time on real generation. cache_prompt=false
		// makes it a prefill from scratch: reusing whatever prefix the slot shared — another
		// patient's system prompt, this patient's last question — makes the saved bytes depend on
		// that history (measured: three histories, three identical files only without reuse).
		String requestBody = buildRequestBody(systemPrompt, userMessage, false, 1, defaultResponseFormat(),
				ReferenceRecords.ABSENT, false);

		HttpRequest request = completionsRequest(requestBody, timeoutSeconds);

		try {
			HttpResponse<String> response = getHttpClient().send(request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				log.warn("Warmup returned HTTP {}: {}", response.statusCode(),
						truncate(response.body()));
				// A 401 here is not a warm-cache miss to shrug off: it says this server is
				// rejecting the key this start minted, which no re-prefill addresses.
				rejectIfUnauthorized(response.statusCode());
				return false;
			}

			InferenceResult result = LlmResponseParser.parseResponse(response.body(), log);
			// WARN — visible under OpenMRS's default log4j2 (org.openmrs.* pinned to WARN);
			// the cached-token count is the only direct evidence the warmup primed the KV.
			log.warn("Warmup primed KV cache: {} input ({} cached)",
					result.getInputTokens(), result.getCachedTokens());
			// Persisted so the next query — even after a server restart — restores this entry
			// instead of re-paying the prefill.
			if (cacheKey != null) {
				persistKvEntry(cacheKey, cacheScope, cacheDir, timeoutSeconds, pin);
			}
			return true;
		}
		catch (IOException e) {
			log.warn("Warmup failed: {}", e.getMessage());
			return false;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log.debug("Warmup interrupted");
			return false;
		}
	}

	/**
	 * The model-identity discriminator folded into the KV-cache key: the model path, context size,
	 * and the model file's length + last-modified time. Path alone is not enough — a redeploy can
	 * ship a newer gguf at the SAME path into the preserved volume, and restoring KV produced by the
	 * old weights into the new model would be silent corruption. Length+mtime change when the file
	 * is replaced, so the key changes and the stale entry simply misses (then re-prefills). Tolerates
	 * a null/missing model file (length and mtime read as 0) so it never throws on the warmup path.
	 */
	static String modelDiscriminator(String modelPath, int contextSize) {
		long length = 0L;
		long lastModified = 0L;
		if (modelPath != null) {
			File modelFile = new File(modelPath);
			length = modelFile.length();
			lastModified = modelFile.lastModified();
		}
		return modelPath + " " + contextSize + " " + length + " " + lastModified;
	}

	/**
	 * As {@link #modelDiscriminator(String, int)}, followed by the identity of the llama-server build that
	 * saves and restores the entry. A slot one build saved does not restore on another: b8850 and v1.1.0
	 * each refuse the other's file with HTTP 400 ("invalid slot save file"), in both directions, measured
	 * 2026-12-06. A refused restore leaves the chart unprimed for good, the entry still being on disk, so
	 * the build is part of the key and an entry from another build is a miss, which re-primes it.
	 * ADR Decision 827.
	 */
	static String modelDiscriminator(String modelPath, int contextSize, String serverBuild) {
		return modelDiscriminator(modelPath, contextSize) + " " + serverBuild;
	}

	/** The discriminator every KV key this engine makes is bound to: the running model, context and server build. */
	String kvDiscriminator() {
		return modelDiscriminator(loadedModelPath, loadedContextSize, loadedServerBuild);
	}

	/** Records the identity of the llama-server binary just launched; see {@link #modelDiscriminator(String, int, String)}. */
	void recordServerBuild(String serverBuild) {
		loadedServerBuild = serverBuild;
	}

	/**
	 * The KV-cache filename for a prompt prefix: an optional {@code <scope>-} prefix followed by a
	 * hex SHA-256 of {@code systemPrompt}, {@code userMessage}, and {@code discriminator}
	 * (NUL-separated so the boundaries are unambiguous) plus {@code .bin}. The digest changes
	 * whenever the system prompt or chart text changes, so a stale chart never restores the wrong
	 * KV — a miss simply falls back to a fresh prefill. The {@code discriminator} carries the
	 * model + context identity, so a KV produced under one model is never restored under another
	 * (the operator-driven model A/B swap on {@code chartsearchai.llm.modelFilePath} would otherwise
	 * match by prompt hash and risk loading mismatched KV). The {@code scope} (e.g. the patient
	 * UUID, sanitized) groups a subject's entries so {@link #purgeKvScopeEntries} can drop the
	 * previous one when the chart changes. The whole name is path-traversal safe for llama-server's
	 * {@code --slot-save-path}.
	 */
	static String kvCacheKey(String scope, String systemPrompt, String userMessage,
			String discriminator) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update((systemPrompt == null ? "" : systemPrompt).getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			md.update((userMessage == null ? "" : userMessage).getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			md.update((discriminator == null ? "" : discriminator).getBytes(StandardCharsets.UTF_8));
			byte[] digest = md.digest();
			StringBuilder sb = new StringBuilder();
			String prefix = sanitizeScope(scope);
			if (!prefix.isEmpty()) {
				sb.append(prefix).append('-');
			}
			for (byte b : digest) {
				sb.append(Character.forDigit((b >> 4) & 0xF, 16));
				sb.append(Character.forDigit(b & 0xF, 16));
			}
			return sb.append(".bin").toString();
		}
		catch (NoSuchAlgorithmException e) {
			// SHA-256 is mandated by the JLS; unreachable on any conformant JVM.
			throw new APIException("SHA-256 unavailable for KV-cache key", e);
		}
	}

	/**
	 * Reduces a cache scope (e.g. a patient UUID) to a filename-safe token: characters outside
	 * {@code [A-Za-z0-9_.-]} become {@code _}, capped at 64 chars. Returns "" for null/blank, which
	 * yields a scope-less (hash-only) filename. UUIDs pass through unchanged.
	 */
	static String sanitizeScope(String scope) {
		if (scope == null) {
			return "";
		}
		String trimmed = scope.trim();
		if (trimmed.isEmpty()) {
			return "";
		}
		String cleaned = trimmed.replaceAll("[^A-Za-z0-9_.-]", "_");
		return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
	}

	/**
	 * Deletes every persisted KV file for {@code scope} except {@code keepFilename} — the subject's
	 * now-current entry. Called after a save so a changed chart (which hashes to a new filename)
	 * does not leave the previous version as an orphan. A no-op when {@code scope} is null/blank,
	 * since scope-less entries cannot be grouped.
	 */
	static void purgeKvScopeEntries(File dir, String scope, String keepFilename) {
		String prefix = sanitizeScope(scope);
		if (prefix.isEmpty()) {
			return;
		}
		String match = prefix + "-";
		File[] files = dir.listFiles((d, name) ->
				name.startsWith(match) && name.endsWith(".bin") && !name.equals(keepFilename));
		if (files == null) {
			return;
		}
		for (File f : files) {
			if (!f.delete()) {
				log.warn("Could not delete superseded KV-cache file {}", f);
			}
			// A superseded entry may carry a prewarm pin marker; delete it too, or it would pin a
			// .bin that no longer exists (and skew the pinned-corpus accounting).
			File pin = new File(dir, f.getName() + PIN_SUFFIX);
			if (pin.exists() && !pin.delete()) {
				log.warn("Could not delete orphaned KV pin marker {}", pin);
			}
		}
	}

	/** Suffix of the zero-byte sidecar that marks a {@code .bin} as pinned (exempt from the LRU cap).
	 *  Written by the prewarm bootstrap so a host with disk for every patient keeps a durable,
	 *  uncapped warm corpus, while ad-hoc warmup/query entries stay under {@code kvCacheMaxEntries}. */
	static final String PIN_SUFFIX = ".pin";

	/** True when {@code scope} (e.g. a patient UUID) has at least one pinned entry — a
	 *  {@code <scope>-<hash>.bin.pin} sidecar — in {@code dir}. Used by the per-edit auto-refresh to
	 *  re-pin only patients already in the durable corpus. Matches by the same sanitized
	 *  {@code <scope>-} prefix as {@link #kvCacheKey}/{@link #purgeKvScopeEntries}, so a scope that is
	 *  merely a leading substring of another does not match. */
	static boolean hasPinnedEntry(File dir, String scope) {
		if (dir == null || !dir.isDirectory()) {
			return false;
		}
		String prefix = sanitizeScope(scope);
		if (prefix.isEmpty()) {
			return false;
		}
		String match = prefix + "-";
		File[] pins = dir.listFiles((d, name) -> name.startsWith(match) && name.endsWith(".bin" + PIN_SUFFIX));
		return pins != null && pins.length > 0;
	}

	/** Marks {@code cacheKey} as pinned by writing its zero-byte sidecar, so {@link #evictOldestKvEntries}
	 *  never reclaims it. Idempotent; a write failure is logged and left non-fatal (the entry simply
	 *  stays subject to the cap). */
	static void writePinMarker(File dir, String cacheKey) {
		File pin = new File(dir, cacheKey + PIN_SUFFIX);
		if (pin.exists()) {
			return;
		}
		try {
			java.nio.file.Files.write(pin.toPath(), new byte[0]);
		}
		catch (IOException e) {
			log.warn("Could not write KV pin marker {}: {}", pin, e.getMessage());
		}
	}

	/**
	 * Keeps at most {@code maxEntries} <em>unpinned</em> {@code .bin} files in {@code dir}, deleting
	 * the oldest (by last-modified time) first. Each persisted KV file is large (proportional to the
	 * chart's token count), so this bounds disk use for the ad-hoc warmup/query pool. Pinned entries
	 * (a {@code <name>.pin} sidecar exists) are the prewarm bootstrap's durable corpus — they are
	 * neither counted toward {@code maxEntries} nor evicted, so the cap never reclaims them.
	 * Non-{@code .bin} files (including the {@code .pin} sidecars themselves) are never touched.
	 */
	static void evictOldestKvEntries(File dir, int maxEntries) {
		// Pinned entries (a <name>.pin sidecar exists) are the prewarm bootstrap's durable corpus:
		// excluded from the candidate list so they are neither counted toward the cap nor deleted.
		// The cap therefore governs only the ad-hoc (chart-open warmup + query-save) pool.
		File[] files = dir.listFiles((d, name) ->
				name.endsWith(".bin") && !new File(d, name + PIN_SUFFIX).exists());
		if (files == null || files.length <= maxEntries) {
			return;
		}
		Arrays.sort(files, Comparator.comparingLong(File::lastModified));
		for (int i = 0; i < files.length - maxEntries; i++) {
			if (!files[i].delete()) {
				log.warn("Could not evict stale KV-cache file {}", files[i]);
			}
		}
	}

	/** POSTs a {@code /slots/0} save/restore action, returning true on a 2xx response. The slot id
	 *  is fixed at 0 because the server runs {@code --parallel 1}. Failures (missing file, disabled
	 *  endpoint, I/O, a rejected key) are logged and treated as a miss so warmup degrades to a
	 *  plain prefill — see the comment on the non-2xx branch for why a 401 does not throw here. */
	private boolean slotAction(String action, String filename, int timeoutSeconds) {
		ObjectNode body = MAPPER.createObjectNode();
		body.put("filename", filename);
		try {
			HttpRequest request = endpoint.request(endpoint.slotUrl(action),
							Duration.ofSeconds(timeoutSeconds))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body),
							StandardCharsets.UTF_8))
					.build();
			HttpResponse<String> response = getHttpClient().send(request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() >= 200 && response.statusCode() < 300) {
				return true;
			}
			// Logged and treated as a miss, 401 included. A 401 here says the key is being
			// rejected, which is worth naming — but it must not throw: saveSlot runs AFTER the
			// answer has been streamed to the client, so a throw would discard a delivered
			// answer over a cache write. The inference paths fail loudly on 401 already, so
			// nothing about a rejected key is silent.
			log.warn("KV-cache slot {} returned HTTP {}{}: {}", action, response.statusCode(),
					LlamaServerEndpoint.refusesCredentials(response.statusCode())
							? " (this module's key was rejected)" : "",
					truncate(response.body()));
			return false;
		}
		catch (IOException e) {
			log.warn("KV-cache slot {} failed: {}", action, e.getMessage());
			return false;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private boolean restoreSlot(String filename, int timeoutSeconds) {
		return slotAction("restore", filename, timeoutSeconds);
	}

	private boolean saveSlot(String filename, int timeoutSeconds) {
		return slotAction("save", filename, timeoutSeconds);
	}

	/**
	 * Persists the current slot's KV under {@code cacheKey}, then drops this scope's superseded
	 * entries (a changed chart hashes to a new filename, so its old file would otherwise orphan) and
	 * applies the global count cap. Called only by {@link #primeAndPersist}, so every entry is made
	 * one way. No-op when the save itself fails. Caller guarantees KV persistence is active
	 * ({@code cacheKey} and {@code cacheDir} non-null). When {@code pin} is true, marks the saved
	 * entry as pinned (prewarm-bootstrap corpus) BEFORE the cap is applied, so it is exempt from
	 * eviction — the pin write precedes {@link #evictOldestKvEntries} so the just-saved entry cannot
	 * be reclaimed by the same call.
	 */
	private void persistKvEntry(String cacheKey, String cacheScope, String cacheDir, int timeoutSeconds,
			boolean pin) {
		if (saveSlot(cacheKey, timeoutSeconds)) {
			purgeKvScopeEntries(new File(cacheDir), cacheScope, cacheKey);
			if (pin) {
				writePinMarker(new File(cacheDir), cacheKey);
			}
			evictOldestKvEntries(new File(cacheDir), getKvCacheMaxEntries());
		}
	}

	/** The effective KV-cache directory, or null when disk KV persistence is disabled. Read on the
	 *  request/daemon thread; {@link #loadedSlotSavePath} caches what the running server was actually
	 *  launched with. */
	String resolveKvCacheDir() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_KV_CACHE_DIR);
		// Only the default (empty) branch needs the application-data directory, and resolving it
		// touches the filesystem; skip that work for explicit-path and disable-token deployments,
		// since ensureServerRunning calls this on every request.
		boolean usesAppData = value == null || value.trim().isEmpty();
		return resolveKvCacheDir(value,
				usesAppData ? OpenmrsUtil.getApplicationDataDirectory() : null);
	}

	/**
	 * Pure resolution of the configured {@link ChartSearchAiConstants#GP_LLM_KV_CACHE_DIR} value
	 * against the application-data directory. Disk KV persistence is ON by default: an empty/unset
	 * value resolves to {@code <appdata>/chartsearchai/kvcache}. An explicit path is used verbatim.
	 * A disable token ({@code off}/{@code false}/{@code none}/{@code disabled}, case-insensitive)
	 * turns the feature off (returns null) — the escape hatch for hosts where the on-disk KV files
	 * (which contain the model's encoding of the chart) or their disk footprint are unwanted.
	 */
	static String resolveKvCacheDir(String gpValue, String appDataDir) {
		String value = gpValue == null ? "" : gpValue.trim();
		if (value.isEmpty()) {
			return new File(appDataDir, "chartsearchai/kvcache").getAbsolutePath();
		}
		if (value.equalsIgnoreCase("off") || value.equalsIgnoreCase("false")
				|| value.equalsIgnoreCase("none") || value.equalsIgnoreCase("disabled")) {
			return null;
		}
		return value;
	}

	int getKvCacheMaxEntries() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_KV_CACHE_MAX_ENTRIES);
		if (value != null && !value.trim().isEmpty()) {
			try {
				int parsed = Integer.parseInt(value.trim());
				if (parsed > 0) {
					return parsed;
				}
			}
			catch (NumberFormatException e) {
				log.warn("Invalid KV-cache max entries '{}', using default", value);
			}
		}
		return ChartSearchAiConstants.DEFAULT_LLM_KV_CACHE_MAX_ENTRIES;
	}

	@Override
	public synchronized void close() {
		if (idleUnloadFuture != null) {
			idleUnloadFuture.cancel(false);
			idleUnloadFuture = null;
		}
		stopServer();
	}

	@Override
	public void shutdown() {
		idleTimer.shutdownNow();
		close();
	}

	private void ensureServerRunning() {
		String modelPath = resolveModelPath();

		if (serverProcess != null && serverProcess.isAlive() && !configurationChangedSinceLaunch(modelPath)) {
			return;
		}

		if (serverProcess != null && serverProcess.isAlive()) {
			log.info("LLM config changed (model {}→{}, ctx {}→{}, kvCacheDir {}→{}, threads {}→{}), "
					+ "restarting server", loadedModelPath, modelPath, loadedContextSize, getContextSize(),
					loadedKvCacheDir, resolveKvCacheDir(), loadedThreads, getThreads());
			stopServer();
		}

		startServer(modelPath);
		resetIdleTimer();
	}

	/**
	 * Whether the configuration read now differs from the one {@link #recordLaunch} recorded for the
	 * running server — the restart decision {@link #ensureServerRunning} takes on every query.
	 * {@code false} when nothing has been recorded.
	 */
	boolean configurationChangedSinceLaunch(String modelPath) {
		// The CONFIGURED (intended) directory, not the effective --slot-save-path. The restart
		// decision must compare intent so a one-time mkdirs failure (which nulls the effective path)
		// does not differ on every call and loop. Do not swap this for loadedSlotSavePath.
		return serverNeedsRestart(loadedModelPath, loadedContextSize, loadedKvCacheDir, loadedThreads,
				modelPath, getContextSize(), resolveKvCacheDir(), getThreads());
	}

	/**
	 * Decides whether a running llama-server needs to be restarted because its
	 * model path or context size differs from the latest configured values.
	 * Returns false when nothing has been loaded yet — the caller handles the
	 * initial start in that case.
	 */
	static boolean shouldRestartServer(String loadedPath, int loadedCtx,
			String currentPath, int currentCtx) {
		if (loadedPath == null) {
			return false;
		}
		return !loadedPath.equals(currentPath) || loadedCtx != currentCtx;
	}

	/**
	 * Whether a running server must restart, factoring in the KV-cache directory alongside model
	 * path and context size. The {@code loadedKvCacheDir} argument is the CONFIGURED (intended)
	 * directory the server was started for, NOT the effective path that {@code mkdirs} may have
	 * nulled — comparing the effective path here would make a one-time directory-creation failure
	 * differ from the intended value on every subsequent call and restart the server in a loop.
	 * Returns false when nothing is loaded yet (the caller handles the initial start).
	 */
	static boolean serverNeedsRestart(String loadedModel, int loadedCtx, String loadedKvCacheDir,
			String currentModel, int currentCtx, String currentKvCacheDir) {
		if (loadedModel == null) {
			return false;
		}
		return shouldRestartServer(loadedModel, loadedCtx, currentModel, currentCtx)
				|| !Objects.equals(loadedKvCacheDir, currentKvCacheDir);
	}

	/**
	 * As {@link #serverNeedsRestart(String, int, String, String, int, String)}, and also when the
	 * configured thread count differs from the one the server was launched with.
	 */
	static boolean serverNeedsRestart(String loadedModel, int loadedCtx, String loadedKvCacheDir,
			int loadedThreads, String currentModel, int currentCtx, String currentKvCacheDir,
			int currentThreads) {
		if (loadedModel == null) {
			return false;
		}
		return serverNeedsRestart(loadedModel, loadedCtx, loadedKvCacheDir, currentModel, currentCtx,
				currentKvCacheDir) || loadedThreads != currentThreads;
	}

	/**
	 * Builds the llama-server argument list. Tuned for chart-search workloads:
	 * long input prompts (whole patient charts), single-user latency-sensitive
	 * generation.
	 *
	 * <p>Flag rationale:
	 * <ul>
	 *   <li>{@code --host 127.0.0.1} and {@code --no-webui} — the two security-relevant flags
	 *       (#445). The first pins the bind rather than resting on llama.cpp's default, which reads
	 *       {@code LLAMA_ARG_HOST} from the environment the child inherits from this JVM; the
	 *       second closes the Web UI root. It is not the only route that answers a caller with no
	 *       credential — {@code /health} is public by design, which is measured in ADR Decision 107
	 *       row 5 and which the readiness probe depends on, and so was {@code /v1/models} on b8850
	 *       (v1.1.0 asks the key for it) — it is the only one this module can close, and it needs
	 *       none of it. Both flags are pinned in
	 *       {@code LocalLlmServerAuthTest}; read the nested {@code CLAUDE.md} in this package
	 *       before changing either.</li>
	 *   <li>{@code -ngl 99} — offload all layers to GPU when a GPU build is in use; no-op on CPU build.</li>
	 *   <li>{@code -fa on} — flash attention; cuts attention compute on long-context chart prompts.</li>
	 *   <li>{@code --parallel 1} — single decode slot. Chart-search is one request at a time per
	 *       process; the default 4 slots add LRU eviction noise that interferes with prefix-cache
	 *       reuse for no benefit.</li>
	 *   <li>No memory-lock flag: the weights are pinned in RAM so the OS cannot page them out under
	 *       memory pressure, but through the child's environment ({@link #applyChildEnvironment}),
	 *       because b8850 spells it {@code --mlock} and exits on {@code --load-mode}, and v1.1.0
	 *       spells it {@code --load-mode} and exits on {@code --mlock}.</li>
	 *   <li>{@code -b 4096 -ub 1024} — large batch sizes for prompt processing. Default 2048/512
	 *       leaves prompt-processing parallelism on the table for chart-length inputs.</li>
	 *   <li>{@code --cache-reuse 0} + {@code cache_prompt=true} (in request body) — reuse the
	 *       chart prefix's KV cache across successive queries on the same patient via the
	 *       request-body flag (exact-prefix match). The CLI flag is pinned to 0 (llama.cpp's
	 *       default) because the focus-hint prompt structure keeps the prefix bytes identical
	 *       across successive queries on the same patient — KV shifting (the {@code N>0}
	 *       behavior) is for fuzzy prefix matching when the prefix bytes drift slightly.
	 *       <strong>Since issue #317 that drift case does arise</strong>, and this justification no
	 *       longer covers it: a drug-order record states whether its order is in force, so an order
	 *       lapsing changes bytes mid-chart between one query and the next. Whether {@code N>0}
	 *       recovers anything there is UNMEASURED on this prompt shape, and no mechanism argument is
	 *       offered either way: the server's loop re-aligns after a mid-prompt edit and shifts as
	 *       many chunks as it finds, so this is the case it is built for, but "built for it" is not
	 *       a measurement. The value is left at 0 as the known-safe default rather than tuned on a
	 *       guess. What has changed is that the trade-off is now open instead of settled. Note that cache_prompt itself
	 *       makes the output depend on the slot's history — deterministic per path, different
	 *       across paths — observed as "is she pregnant?" alternating between Gravida and
	 *       Self-Induced Abortion for patient 4acc0b80, and as a warmup flipping "Is warfarin safe
	 *       for her?" on the demo. cache_prompt stays on because the latency win is the whole
	 *       point; the history is taken out instead, by restoring the saved prefix before every
	 *       streaming query ({@link #kvQueryAction}, ADR Decision 157).</li>
	 *   <li>{@code --cache-ram 0} — turn off llama-server's host-memory prompt cache, which is on at
	 *       8192 MiB unless set. It saves the slot's whole state each time the slot moves to an unrelated
	 *       prompt, and nothing this module sends is ever served from it: every answer restores its chart
	 *       prefix from the module's disk entry first ({@link #kvQueryAction}), a prime runs with
	 *       {@code cache_prompt} off, and a reading call's state is never the one saved. It is not the
	 *       slot's own KV, which {@code cache_prompt} reuses and this flag leaves alone. Measured on the
	 *       bundled server with Gemma 4 E4B: two entries, 330 and 434 MiB, per question on a
	 *       12,400-token chart, held until the idle unload (ADR Decision 661).</li>
	 *   <li>{@code --reasoning-budget 0} — disable reasoning channel; json_schema does not
	 *       constrain it and Gemma 4 burns thousands of tokens before the answer.</li>
	 * </ul>
	 *
	 * <p>Thread count and KV-cache dtype are left to llama-server's auto-detect by default. Explicit
	 * pinning (e.g. {@code -t/--tb}) and KV quantization (e.g. {@code --cache-type-k/v q4_0})
	 * regress prefill on hosts where logical-core count exceeds physical cores or where the
	 * backend's native KV path is faster than the dequantize-on-read kernel — both common. The
	 * thread count can still be pinned by an operator through {@code chartsearchai.llm.threads}
	 * (see {@link #buildServerCommand(String, String, int, int, String, int)}); nothing pins it by
	 * default.
	 */
	static List<String> buildServerCommand(String binaryPath, String modelPath, int port,
			int contextSize) {
		return buildServerCommand(binaryPath, modelPath, port, contextSize, null);
	}

	/**
	 * As {@link #buildServerCommand(String, String, int, int)} but, when {@code slotSavePath} is
	 * non-blank, adds {@code --slot-save-path} so llama-server can persist a slot's KV cache to disk
	 * and restore it later. Restoring a patient's prefilled chart KV from disk is I/O-bound (tens of
	 * ms) versus re-running the full prefill, which on a GPU-less host is tens of seconds to minutes;
	 * see {@link #warmup}.
	 */
	static List<String> buildServerCommand(String binaryPath, String modelPath, int port,
			int contextSize, String slotSavePath) {
		return buildServerCommand(binaryPath, modelPath, port, contextSize, slotSavePath, THREADS_AUTO);
	}

	/**
	 * As {@link #buildServerCommand(String, String, int, int, String)} but, when {@code threads} is
	 * positive, adds {@code -t threads}. {@code --threads-batch} is not added: llama-server defaults it
	 * to {@code --threads}, so the one flag sets prefill and generation alike. {@link #THREADS_AUTO}
	 * adds nothing, which is the command every install launched before {@code chartsearchai.llm.threads}
	 * existed.
	 */
	static List<String> buildServerCommand(String binaryPath, String modelPath, int port,
			int contextSize, String slotSavePath, int threads) {
		List<String> cmd = new ArrayList<>();
		cmd.add(binaryPath);
		cmd.add("-m");
		cmd.add(modelPath);
		cmd.add("--port");
		cmd.add(String.valueOf(port));
		// Both flags are load-bearing; the rationale is this method's own javadoc, the
		// measurements are ADR Decision 107 rows 4 and 6, and the rule is the nested CLAUDE.md.
		cmd.add("--host");
		cmd.add(LlamaServerEndpoint.LOOPBACK_HOST);
		cmd.add("--no-webui");
		cmd.add("-ngl");
		cmd.add("99");
		cmd.add("-fa");
		cmd.add("on");
		cmd.add("-c");
		cmd.add(String.valueOf(contextSize));
		cmd.add("--parallel");
		cmd.add("1");
		cmd.add("-b");
		cmd.add("4096");
		cmd.add("-ub");
		cmd.add("1024");
		cmd.add("--cache-reuse");
		cmd.add("0");
		// llama-server's host-memory prompt cache, 8192 MiB unless set: nothing this module sends is served
		// from it, and it grows with every patient asked about. ADR Decision 661.
		cmd.add("--cache-ram");
		cmd.add("0");
		cmd.add("--reasoning-budget");
		cmd.add("0");
		if (slotSavePath != null && !slotSavePath.trim().isEmpty()) {
			cmd.add("--slot-save-path");
			cmd.add(slotSavePath.trim());
		}
		if (threads > 0) {
			cmd.add("-t");
			cmd.add(String.valueOf(threads));
		}
		cmd.add("--log-disable");
		return cmd;
	}

	/**
	 * The command {@link #startServer} launches: {@link #buildServerCommand(String, String, int, int, String, int)}
	 * with the context size and thread count read from their global properties now.
	 */
	List<String> currentServerCommand(String binaryPath, String modelPath, int port, String slotSavePath) {
		return buildServerCommand(binaryPath, modelPath, port, getContextSize(), slotSavePath, getThreads());
	}

	/**
	 * What the server just launched by {@code command} was configured with, which
	 * {@link #configurationChangedSinceLaunch} compares against. The context size and thread count are
	 * read back from {@code command} rather than from their global properties again, so a change made
	 * while the server was starting is a change the next query sees.
	 */
	void recordLaunch(String modelPath, String configuredKvCacheDir, String slotSavePath, List<String> command) {
		loadedModelPath = modelPath;
		loadedContextSize = Integer.parseInt(command.get(command.indexOf("-c") + 1));
		int threadsAt = command.indexOf("-t");
		loadedThreads = threadsAt < 0 ? THREADS_AUTO : Integer.parseInt(command.get(threadsAt + 1));
		loadedKvCacheDir = configuredKvCacheDir;
		loadedSlotSavePath = slotSavePath;
	}

	/**
	 * The llama-server this engine launched, or {@code null} before the first start and after a stop. A
	 * child that crashed is still returned until the next query replaces it; the caller asks
	 * {@link ProcessHandle#isAlive()}. Not synchronized: {@code /hostdiagnostics} reads it while a query
	 * holds the monitor, which is when it is wanted.
	 */
	public ProcessHandle serverHandle() {
		Process process = serverProcess;
		return process == null ? null : process.toHandle();
	}

	/** llama.cpp b8850's environment form of {@code --mlock}; any of {@code 1/true/on/enabled} turns it on. */
	static final String MLOCK_ENV = "LLAMA_ARG_MLOCK";

	/** llama.cpp v1.1.0's environment form of {@code --load-mode}, which replaced {@code --mlock}. */
	static final String LOAD_MODE_ENV = "LLAMA_ARG_LOAD_MODE";

	/** The {@code --load-mode} value that does what b8850's default mmap plus {@code --mlock} did. */
	static final String LOCKED_LOAD_MODE = "mmap+mlock";

	/**
	 * The environment {@link #startServer} gives the child before its key is handed over: the
	 * binary's own directory on the library path, and the weights locked in RAM.
	 *
	 * <p>The lock goes in the ENVIRONMENT, set for both llama.cpp builds this module may launch,
	 * because each refuses the other's flag at startup: b8850 has {@code --mlock} and exits on
	 * {@code --load-mode}; v1.1.0 replaced {@code --mlock} with {@code --load-mode} and exits on
	 * {@code --mlock}. Each reads only its own variable, so one module build launches either binary,
	 * which is what lets the bundled natives move between them without a release in lockstep.
	 * Measured on macOS arm64 (2026-12-06), wired memory while each served Gemma 4 E4B Q4_K_M:
	 * +4,847 MB for b8850 with {@code LLAMA_ARG_MLOCK=1}, +4,720 MB for v1.1.0 with
	 * {@code LLAMA_ARG_LOAD_MODE=mmap+mlock} (+4,780 MB with both set), against -154 MB and -51 MB
	 * with neither. ADR Decision 827.
	 */
	static void applyChildEnvironment(ProcessBuilder pb, String serverBinaryPath) {
		String binDir = new File(serverBinaryPath).getParent();
		if (binDir != null) {
			pb.environment().put("DYLD_LIBRARY_PATH", binDir);
			pb.environment().put("LD_LIBRARY_PATH", binDir);
		}
		pb.environment().put(MLOCK_ENV, "1");
		pb.environment().put(LOAD_MODE_ENV, LOCKED_LOAD_MODE);
	}

	private void startServer(String modelPath) {
		// A child this engine could not confirm dead still holds the port, and the port check
		// below would blame it on a stranger. Try once more before probing.
		reapAbandonedProcess();
		java.util.Deque<String> startOutput = beginServerOutputCapture();

		String serverBinaryPath = LlamaServerBinary.resolve();
		recordServerBuild(LlamaServerBinary.buildIdentity(new File(serverBinaryPath)));
		serverPort = getServerPort();

		// The intended (configured) directory drives the restart decision; the effective path is
		// what we actually launch with — nulled if the directory can't be created, so save/restore
		// is skipped without forcing a per-call restart (the two must not be conflated).
		String configuredKvCacheDir = resolveKvCacheDir();
		String slotSavePath = configuredKvCacheDir;
		if (slotSavePath != null) {
			// llama-server's --slot-save-path requires the directory to exist; create it up front
			// so the first save does not fail on a fresh install.
			File dir = new File(slotSavePath);
			if (!dir.isDirectory() && !dir.mkdirs()) {
				log.warn("Could not create KV-cache directory {}; disabling disk KV persistence "
						+ "for this server start", slotSavePath);
				slotSavePath = null;
			}
		}

		List<String> command = currentServerCommand(serverBinaryPath, modelPath, serverPort, slotSavePath);

		// Nothing may already be listening on the port we are about to hand a patient's chart to
		// (issue #445). Without this, a local process that bound the port while the server was
		// down — which it is at Tomcat boot and after every idle unload — is ADOPTED by the
		// readiness poll below, and receives the system prompt and the serialized chart.
		requireLoopbackPortFree(serverPort);

		log.info("Starting llama-server on port {} with model {}", serverPort, modelPath);

		endpoint = LlamaServerEndpoint.open(serverPort);

		try {
			ProcessBuilder pb = new ProcessBuilder(command);
			pb.redirectErrorStream(true);
			applyChildEnvironment(pb, serverBinaryPath);
			// The key goes into the child's environment, never onto its command line, which is
			// world-readable through ps. Before start(), so the child parses it at launch.
			endpoint.handOverTo(pb);
			serverProcess = pb.start();

			// Drain server output in a daemon thread to prevent buffer blocking. The process and
			// the deque are captured as LOCALS: reading the fields would give a thread outliving
			// its own child either a stranger's stream or an NPE after stopServer nulled it.
			Process child = serverProcess;
			Thread outputDrain = new Thread(() -> {
				try (BufferedReader reader = new BufferedReader(
						new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
					String line;
					while ((line = reader.readLine()) != null) {
						log.debug("llama-server: {}", line);
						rememberServerOutput(startOutput, line);
					}
				}
				catch (IOException e) {
					log.debug("llama-server output stream closed");
				}
			}, "chartsearchai-llama-server-output");
			outputDrain.setDaemon(true);
			outputDrain.start();

			waitForServerReady();
			recordLaunch(modelPath, configuredKvCacheDir, slotSavePath, command);
			log.info("llama-server started successfully on port {}", serverPort);
		}
		catch (IOException e) {
			throw new APIException(
					"Failed to start llama-server. Ensure the binary exists at "
							+ serverBinaryPath + ": " + e.getMessage(), e);
		}
	}

	/**
	 * Refuses to launch onto a port something is already listening on, so that a local process
	 * which bound it while the server was down fails the start LOUDLY instead of being adopted as
	 * the server (issue #445). The port is unbound at Tomcat boot and after every
	 * {@code chartsearchai.llm.idleTimeoutMinutes} unload, so that window arises by default rather
	 * than having to be raced for.
	 *
	 * <p>It CONNECTS rather than trying to bind, because the engine's question is <em>does a
	 * connection to the address I am about to dial reach somebody?</em> and a bind answers a
	 * different one — wrongly in both directions, measured over four socket shapes in
	 * {@code docs/adr.md} Decision 107 row 11. Only {@link ConnectException} reads as a free port;
	 * every other {@link IOException} establishes no refusal and refuses the start, because
	 * treating one as "nothing listening" is how this check fails OPEN — including a listener whose
	 * accept backlog is full, which answers with a timeout and is refused HERE rather than passed
	 * on to a later gate. That shape is what the branch is TESTED through, being the one reachable
	 * on a healthy host:
	 * {@code LocalLlmServerAuthTest.aPortHeldByAListenerThatAcceptsNothingFailsTheStart}, and through
	 * the probe's seam by {@code LocalLlmServerAuthTest.aProbeThatTimesOutFailsTheStart}. It is not
	 * the only path in: a connect that SUCCEEDS and then fails to close lands here too, where the
	 * message says nothing could be established about a probe that established a listener. The
	 * verdict is still right — refuse — and only the wording misdiagnoses, which is why this
	 * branch reports the exception it caught rather than guessing.
	 *
	 * <p>A review round proposed that a socket bound but never LISTENING is the shape this check
	 * passes over, its connect being refused. Measured on macOS 14 (driving this method against a
	 * {@code Socket} bound to a loopback port and left unlistened), it is not: the SYN is dropped
	 * rather than reset, the probe ends in {@code SocketTimeoutException}, and it is refused by
	 * the branch above like any other listener that answers nothing. Only the platform it was
	 * measured on is claimed — a kernel that answers such a port with a reset would read it as
	 * free — so no test pins it in either direction, and README describes the BRANCH rather than
	 * enumerating shapes.
	 */
	static void requireLoopbackPortFree(int port) {
		requireLoopbackPortFree(port, LOOPBACK_PROBE);
	}

	/** One connect to a loopback address within a timeout: what the port check asks, and its test seam. */
	interface LoopbackConnector {

		void connect(InetSocketAddress address, int timeoutMs) throws IOException;
	}

	/**
	 * The production probe. A refused connect reads as a free port, even when the close then
	 * fails; any other failure, of the connect or of the close after it, reads as "could not
	 * establish".
	 */
	static final LoopbackConnector LOOPBACK_PROBE = (address, timeoutMs) -> {
		// Proxy.NO_PROXY, not new Socket(): the no-arg constructor is proxy-aware, and a proxied
		// probe answers about the proxy rather than about the port. The trigger is NOT
		// socksProxyHost alone — measured, that is a no-op here, because the JDK's default
		// selector appends its own loopback bypass to any NON-EMPTY socksNonProxyHosts. It is
		// socksProxyHost together with an EMPTY socksNonProxyHosts, which drops that bypass; on
		// the proxy-aware form a genuinely free port then reads "could not establish" and the
		// engine can never start. Pinned by
		// LocalLlmServerAuthTest.theProbeIsNotRoutedThroughAConfiguredProxy, which sets exactly
		// that pair. (The cost is bounded by PORT_PROBE_TIMEOUT_MS even through a SOCKS handshake
		// — measured 252 ms against an unroutable proxy, not the seconds an earlier form of this
		// comment claimed, which were this class's one-time loading.)
		try (Socket probe = new Socket(java.net.Proxy.NO_PROXY)) {
			probe.connect(address, timeoutMs);
		}
	};

	/** As {@link #requireLoopbackPortFree(int)}, probing through {@code connector}. */
	static void requireLoopbackPortFree(int port, LoopbackConnector connector) {
		try {
			// getByName(LOOPBACK_HOST), not getLoopbackAddress(): the latter is ::1 on a JVM
			// started with -Djava.net.preferIPv6Addresses, which would probe an address the
			// engine never dials and the child never binds — reporting a real 127.0.0.1 squatter
			// as free, and a ::1 listener that can never receive the chart as a conflict.
			connector.connect(new InetSocketAddress(
					InetAddress.getByName(LlamaServerEndpoint.LOOPBACK_HOST), port),
					PORT_PROBE_TIMEOUT_MS);
		}
		catch (ConnectException refused) {
			// The ONE exception that means nothing is listening, and the only one that may read as
			// a free port — a port whose previous socket is still in TIME_WAIT refuses this way
			// too, which is what keeps the restart path working. An earlier form caught
			// IOException here and set a flag; that was a measured no-op, because the catch
			// reassigned the flag, so a close() or a getByName failure still read as "free".
			return;
		}
		catch (IOException e) {
			// Anything else — a resolution failure, a timeout against a listener that accepts
			// nothing — establishes NO refusal, so it must not be read as a free port. That is the
			// one direction this check exists to prevent. Note what this does NOT cover: when the
			// connect is refused and the close then fails, the ConnectException handler above wins
			// and the close failure is suppressed. That is the right answer (the port IS free) but
			// it is not this branch, and an earlier comment claimed it was.
			throw new APIException("Could not establish whether anything is listening on "
					+ LlamaServerEndpoint.authority(port)
					+ " (" + e.getClass().getSimpleName() + ": " + e.getMessage()
					+ "). Refusing to start rather than launch onto a port that may already be"
					+ " serving another process.", e);
		}
		throw new APIException("Something is already listening on "
				+ LlamaServerEndpoint.authority(port)
				+ ", the port configured for the local LLM server ("
				+ ChartSearchAiConstants.GP_LLM_SERVER_PORT
				+ "). Refusing to start: a foreign listener on this port would receive the "
				+ "system prompt and the patient's chart. Stop it, or configure another port — and "
				+ "note it may be this module's own previous llama-server, if that one outlived "
				+ "being shut down, in which case the next attempt will succeed.");
	}

	/**
	 * Whether the listener that has just reported itself healthy may be served. Named for what it
	 * DECIDES rather than for what it proves: its three questions cannot establish that the
	 * listener is the process this engine spawned, and
	 * {@link LlamaServerEndpoint}'s class javadoc says why no bearer token can.
	 *
	 * <p>Four things are asked, and the LAST is the one the ticket (#445) turns on.
	 * <ul>
	 *   <li>{@code childAlive} — the spawned process's liveness, asked before anything is sent to
	 *       the listener so that a child already gone is reported as that rather than as whatever
	 *       the probes then say about a stranger. On its own this leg establishes nothing about
	 *       who holds the port: {@link #waitForServerReady} sends its first health request a few
	 *       milliseconds after {@code pb.start()}, and Decision 107 row 7 measured the child's
	 *       bind 0.138 s after exec — so at a reply that early the child is alive and has not yet
	 *       tried for the port, whoever is answering.</li>
	 *   <li>An unauthenticated call must be REFUSED. See
	 *       {@link LlamaServerEndpoint#unauthenticatedProbeStatus}: without this the module
	 *       cannot tell an enforcing server from one that ignored the key and would take the
	 *       chart from anyone.</li>
	 *   <li>This start's key must not be REFUSED, so a rejected key surfaces here rather than as
	 *       a refusal on a clinician's query. Not "accepted": see
	 *       {@link LlamaServerEndpoint#doesNotRefuseThisModulesKey} for why anything
	 *       {@link LlamaServerEndpoint#refusesCredentials} does not name passes, and why this leg
	 *       alone is fail-open.</li>
	 *   <li>And liveness AGAIN, not before {@link #CHILD_BIND_SETTLE_MS} has passed since
	 *       {@code launchedAtNanos} — a {@link System#nanoTime} reading taken as readiness began,
	 *       which is the child's launch plus one thread construction. This is the leg that ties
	 *       this listener to the child, and what a child alive by then establishes about the port
	 *       is that constant's javadoc. A child that lost the port has exited before the window
	 *       closes, so the start fails loudly instead. The two probes above are spent inside the
	 *       same window and pay part of it.</li>
	 * </ul>
	 *
	 * <p>Two ways to reach that were on the table. Sleeping past the bind latency before the FIRST
	 * health poll would delay every poll on the grid, including the "exited during startup" report
	 * that an ordinary failure — a missing model file — reaches first, and it would still accept
	 * the first healthy reply, leaving nothing that observes the child a second time. Re-asking
	 * liveness here, after a delay counted from the launch, was taken instead: it is the last thing
	 * before {@code loadedModelPath} is set, it says in its own message what refused the start, and
	 * counting from the launch rather than from the reply is what makes it free on every start that
	 * loaded a model. It does not accept the first healthy reply; it accepts a healthy reply beside
	 * a child that has already survived its bind.
	 *
	 * <p>The wait interrupts rather than swallowing, so a cancelled start unwinds through
	 * {@link #waitForServerReady}'s own handler, which stops the child BEFORE re-setting the flag.
	 *
	 * <p>Package-private and static, taking everything it reads, because llama-server itself cannot
	 * be launched under test — the convention {@link #buildServerCommand},
	 * {@link #serverNeedsRestart} and {@link #kvQueryAction} already follow in this class. Liveness
	 * arrives as a supplier rather than a {@link Process} for the same reason: production passes
	 * {@code serverProcess::isAlive}, and a test can then pass the liveness of a REAL OS process
	 * (an exited child, or the running JVM) instead of standing one in.
	 */
	static void requireListenerMayBeServed(LlamaServerEndpoint endpoint,
			HttpClient client, BooleanSupplier childAlive, long launchedAtNanos)
			throws InterruptedException {
		if (!childAlive.getAsBoolean()) {
			throw new APIException("A listener on " + endpoint.authority()
					+ " reported itself healthy but the llama-server this module spawned has "
					+ "exited, so that listener is another process. Refusing to serve it.");
		}
		int unauthenticated = endpoint.unauthenticatedProbeStatus(client);
		if (!LlamaServerEndpoint.refusesCredentials(unauthenticated)) {
			throw new APIException("The listener on " + endpoint.authority()
					+ " did not refuse an inference request carrying no credential"
					+ (unauthenticated < 0
							? " — the probe could not be completed at all"
							: " — it answered HTTP " + unauthenticated)
					+ ". Refusing to send it a patient's chart.");
		}
		if (!endpoint.doesNotRefuseThisModulesKey(client)) {
			throw new APIException("The listener on " + endpoint.authority()
					+ " rejected this module's own key. Refusing to serve it.");
		}
		long remaining = CHILD_BIND_SETTLE_MS - millisSince(launchedAtNanos);
		if (remaining > 0) {
			Thread.sleep(remaining);
		}
		if (!childAlive.getAsBoolean()) {
			throw new APIException("A listener on " + endpoint.authority()
					+ " reported itself healthy but the llama-server this module spawned was no "
					+ "longer alive when readiness re-checked it, " + millisSince(launchedAtNanos)
					+ " ms into this start, past the point its bind attempt was decided. Either "
					+ "that listener took the port and the child died of losing it, or the child "
					+ "died after the reply; this module cannot tell, and neither may be served a "
					+ "patient's chart. Refusing to serve it.");
		}
	}

	/**
	 * Milliseconds elapsed since a {@link System#nanoTime} reading. That clock and not
	 * {@code currentTimeMillis}, because this measures a DURATION on the start path: a wall clock
	 * stepped backwards by an NTP correction or a suspended VM would leave
	 * {@link #requireListenerMayBeServed} sleeping for the size of the step, with the engine
	 * monitor held and every query behind it.
	 */
	private static long millisSince(long nanos) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanos);
	}

	/**
	 * Opens the capture for one server start: a FRESH deque, published as the one
	 * {@link #lastServerOutput()} reads, and returned so that start's drain thread can close over
	 * it. Fresh rather than cleared — the predecessor's drain thread is never joined, so a line it
	 * had not yet read would otherwise land after a clear and be quoted as the new child's. One
	 * method because the two halves are the property: a test that only wrote through the field
	 * would not exercise what the drain thread does.
	 */
	java.util.Deque<String> beginServerOutputCapture() {
		java.util.Deque<String> output = new java.util.ArrayDeque<>();
		recentServerOutput = output;
		return output;
	}

	/**
	 * Keeps the last {@code RECENT_SERVER_OUTPUT_LINES} lines the child wrote, under the deque's
	 * OWN lock and never the engine's. That is the whole point: every entry point into this class
	 * is {@code synchronized}, and the monitor is held unbroken from there through
	 * {@code startServer} and the whole of {@link #waitForServerReady} — so a ring guarded by the
	 * engine would block the drain thread on its FIRST line and still be empty when the failure
	 * message read it. Package-private so that behaviour can be tested with the monitor held, the
	 * way production holds it.
	 */
	static void rememberServerOutput(java.util.Deque<String> output, String line) {
		synchronized (output) {
			output.addLast(line);
			while (output.size() > RECENT_SERVER_OUTPUT_LINES) {
				output.removeFirst();
			}
		}
	}

	String lastServerOutput() {
		java.util.Deque<String> output = recentServerOutput;
		synchronized (output) {
			return output.isEmpty() ? "(none captured)" : String.join(" | ", output);
		}
	}

	/**
	 * Polls {@code /health} until the listener on the port answers {@code ok}, then puts that
	 * listener through {@link #requireListenerMayBeServed} before the caller adopts it.
	 */
	private void waitForServerReady() {
		// The moment CHILD_BIND_SETTLE_MS is counted from, stamped HERE rather than passed in from
		// startServer: all that separates this line from pb.start() is the construction of one
		// daemon thread, while a value handed in from startServer can be taken ahead of the port
		// probe, silently and fail-open. No behavioural case sees which moment the gate is handed —
		// every test of it supplies that value directly — so
		// ArchitectureGuardTest.theBindSettleWindowIsCountedFromTheFirstThingReadinessDoes reads
		// this stamp, its finality and the call below. Erring a millisecond late only lengthens the
		// window.
		final long launchedAtNanos = System.nanoTime();
		long deadline = System.currentTimeMillis() + (SERVER_STARTUP_TIMEOUT_SECONDS * 1000L);

		while (System.currentTimeMillis() < deadline) {
			if (!serverProcess.isAlive()) {
				// With the child's own last words — see the recentServerOutput field for which
				// failures those actually name and which --log-disable hides. The hint is not
				// decoration: measured, a failed bind and a missing model file leave only the
				// backend's startup banner here, which reads to an operator as the cause.
				throw new APIException(
						"llama-server process exited during startup with code "
								+ serverProcess.exitValue() + ". Its last output: "
								+ lastServerOutput()
								+ " — note the launch passes --log-disable, which suppresses this "
								+ "build's own bind and model-loading diagnostics, so those lines "
								+ "may be its startup banner rather than the cause.");
			}
			try {
				HttpResponse<String> response = getHttpClient().send(
						endpoint.request(endpoint.healthUrl(), LlamaServerEndpoint.PROBE_TIMEOUT)
								.GET()
								.build(),
						HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() == 200) {
					JsonNode json = MAPPER.readTree(response.body());
					String status = json.has("status") ? json.get("status").asText() : "";
					if ("ok".equals(status)) {
						// stopServer() before the refusal propagates, exactly as the timeout path
						// below does, and for a sharper reason: a refusal leaves a LIVE child
						// whose listener we have just declined to serve, and the next call's
						// ensureServerRunning sees a live process needing no restart, returns, and
						// sends the chart to it — the refusal undone one call later.
						try {
							requireListenerMayBeServed(endpoint, getHttpClient(),
									serverProcess::isAlive, launchedAtNanos);
						}
						catch (APIException refused) {
							stopServer();
							throw refused;
						}
						return;
					}
				}
			}
			catch (IOException e) {
				// Server not ready yet
			}
			catch (InterruptedException e) {
				// NOT "not ready yet": swallowing this would clear the cancellation and keep
				// polling for the rest of the deadline with a child mid-launch. Same handling as
				// the sleep below, and for the same reason. The readiness gate's own wait unwinds
				// here too, and must: it is this handler that stops the child before the flag is
				// re-set.
				stopServer();
				Thread.currentThread().interrupt();
				throw new APIException("Interrupted while waiting for llama-server to start");
			}
			try {
				Thread.sleep(HEALTH_POLL_INTERVAL_MS);
			}
			catch (InterruptedException e) {
				// stopServer() BEFORE re-setting the flag, and that order is load-bearing:
				// Process.waitFor throws immediately on an already-interrupted thread, so
				// re-setting it first would SIGKILL the child and return without ever waiting for
				// the reap — leaving an mlock'd orphan on the port that nothing here has a handle
				// to. Measured both orderings. stopServer at all because this child never reached
				// requireListenerMayBeServed and loadedModelPath is still null, so
				// serverNeedsRestart would say no restart is needed and the next query would send
				// the chart to a listener readiness never examined.
				stopServer();
				Thread.currentThread().interrupt();
				throw new APIException("Interrupted while waiting for llama-server to start");
			}
		}
		stopServer();
		throw new APIException("llama-server did not become healthy within "
				+ SERVER_STARTUP_TIMEOUT_SECONDS + " seconds");
	}

	/**
	 * Gives a child this engine could not confirm dead one more chance to be reaped, so the port
	 * check that follows is not told a stranger holds the port. Best effort and bounded, and it
	 * promises nothing beyond the retry: an entry that outlives it is left for the port check,
	 * which refuses the start only if something is actually listening on the port configured NOW —
	 * a survivor on a port the global property has since changed is neither reaped nor refused.
	 */
	private void reapAbandonedProcess() {
		if (abandonedProcess == null) {
			return;
		}
		if (abandonedProcess.isAlive()) {
			abandonedProcess.destroyForcibly();
			try {
				abandonedProcess.waitFor(REAP_WAIT_SECONDS, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if (!abandonedProcess.isAlive()) {
			abandonedProcess = null;
		}
	}

	private void stopServer() {
		if (serverProcess != null) {
			log.info("Stopping llama-server");
			serverProcess.destroy();
			try {
				if (!serverProcess.waitFor(10, TimeUnit.SECONDS)) {
					serverProcess.destroyForcibly();
					// destroyForcibly() returns before the process is reaped, and the listening
					// socket is released only when it is. Without this wait, the NEXT start's
					// requireLoopbackPortFree finds a still-listening child and refuses the start,
					// accusing our own dying child of squatting the port — on the restart path,
					// which ensureServerRunning takes on any model, context or KV-directory
					// change. SECONDS rather than the ten above: a SIGKILLed process is reaped in
					// milliseconds unless it is stuck in uninterruptible I/O, and this wait is
					// taken under the engine monitor, where a clinician's query and a container
					// shutdown both queue behind it.
					if (!serverProcess.waitFor(REAP_WAIT_SECONDS, TimeUnit.SECONDS)) {
						log.warn("llama-server survived being forcibly destroyed; keeping its "
								+ "handle so the next start can try again rather than leave an "
								+ "orphan holding port {}", serverPort);
						abandonedProcess = serverProcess;
					}
				}
			}
			catch (InterruptedException e) {
				serverProcess.destroyForcibly();
				// Nothing waited for the reap, so this child is not known to be gone.
				abandonedProcess = serverProcess;
				Thread.currentThread().interrupt();
			}
			serverProcess = null;
			loadedModelPath = null;
			loadedContextSize = -1;
			loadedThreads = THREADS_AUTO;
			loadedKvCacheDir = null;
			loadedSlotSavePath = null;
		}
		// Outside the block above, beside the HttpClient: a start that minted a secret and then
		// failed to launch leaves an endpoint with no process, and that stamp must clear too.
		endpoint = null;
		httpClient = null;
	}

	static boolean isContextOverflowError(String responseBody) {
		return LlmResponseParser.isContextOverflowError(responseBody);
	}

	String buildRequestBody(String systemPrompt, String userMessage, boolean stream) {
		return buildRequestBody(systemPrompt, userMessage, stream, ReferenceRecords.ABSENT);
	}

	/**
	 * The chart-answer request, for a prompt whose chart does or does not carry the module's
	 * reference records — the one input that decides whether the DRY sampler is sent (issue #512,
	 * ADR Decision 117).
	 */
	String buildRequestBody(String systemPrompt, String userMessage, boolean stream,
			ReferenceRecords referenceRecords) {
		return buildRequestBody(systemPrompt, userMessage, stream,
				ChartSearchAiConstants.DEFAULT_LLM_MAX_OUTPUT_TOKENS, defaultResponseFormat(),
				referenceRecords);
	}

	String buildRequestBody(String systemPrompt, String userMessage, boolean stream,
			int maxTokens) {
		return buildRequestBody(systemPrompt, userMessage, stream, maxTokens, defaultResponseFormat());
	}

	/** The chart-answer schema, built in this one place for the answer and the warmup alike. */
	private ObjectNode defaultResponseFormat() {
		return ChartAnswerResponseFormat.build(MAPPER, resolveReasoningMaxChars());
	}

	/** Test seam wrapping {@link ChartSearchAiUtils#getReasoningMaxChars()} (fail-safe 0). */
	int resolveReasoningMaxChars() {
		return ChartSearchAiUtils.getReasoningMaxChars();
	}

	/**
	 * How many tokens DRY scans for repeats: the context of the server the request goes to, which is
	 * the {@code -c} it was launched with ({@link #recordLaunch}); before any launch, the configured
	 * {@link #getContextSize()}, or the default where that cannot be read. Never 0, which turns DRY off.
	 *
	 * <p>Not {@code -1}. b8850's server reads {@code -1} as its slot's context ({@code n_ctx_slot} in
	 * {@code server-task.cpp}: the {@code -c} rounded up to a multiple of 256), and v1.1.0 refuses it
	 * with HTTP 400 ("Field 'dry_penalty_last_n': Value must be between 0 <= value <= 2147483647, but
	 * got -1"). The launched {@code -c} scans the same tokens {@code -1} did, because DRY never scans
	 * past the tokens in the sequence and no answer's sequence outgrows {@code -c}:
	 * {@link LocalLlamaTokenCounter} refuses a prompt longer than the context less
	 * {@link ChartSearchAiConstants#DEFAULT_LLM_MAX_OUTPUT_TOKENS}, the most an answer may generate.
	 * ADR Decision 827.
	 */
	int resolveDryPenaltyLastN() {
		if (loadedContextSize > 0) {
			return loadedContextSize;
		}
		try {
			return getContextSize();
		}
		catch (RuntimeException e) {
			return ChartSearchAiConstants.DEFAULT_LLM_CONTEXT_SIZE;
		}
	}

	/**
	 * As {@link #buildRequestBody(String, String, boolean, int)} but with a caller-supplied
	 * {@code response_format} (e.g. the verdict-only {@link EntailmentBatchResponseFormat}) in
	 * place of the default chart-answer schema. Every other field — temperature, the pinned
	 * sampler chain, DRY penalties, {@code cache_prompt} — is identical, so KV-cache reuse and
	 * decoding behaviour are unchanged.
	 */
	String buildRequestBody(String systemPrompt, String userMessage, boolean stream,
			int maxTokens, ObjectNode responseFormat) {
		return buildRequestBody(systemPrompt, userMessage, stream, maxTokens, responseFormat,
				ReferenceRecords.ABSENT);
	}

	/**
	 * The one body every chat-completions request to the spawned server is built from — warmup
	 * included, the slot save and restore calls not. {@code referenceRecords} decides the sampler
	 * chain and nothing else.
	 */
	String buildRequestBody(String systemPrompt, String userMessage, boolean stream,
			int maxTokens, ObjectNode responseFormat, ReferenceRecords referenceRecords) {
		return buildRequestBody(systemPrompt, userMessage, stream, maxTokens, responseFormat,
				referenceRecords, true);
	}

	/**
	 * As above, with {@code cachePrompt} false only for {@link #primeAndPersist}, whose saved entry
	 * must not depend on what the slot held before it (ADR Decision 157). Every answer reuses.
	 */
	String buildRequestBody(String systemPrompt, String userMessage, boolean stream,
			int maxTokens, ObjectNode responseFormat, ReferenceRecords referenceRecords,
			boolean cachePrompt) {
		ObjectNode root = MAPPER.createObjectNode();
		root.put("temperature", 0.0);
		root.put("max_tokens", maxTokens);
		root.put("stream", stream);
		// At temperature=0 the decode is greedy (argmax). The default sampler chain
		// (penalties, dry, top_n_sigma, top_k, typ_p, top_p, min_p, xtc, temperature)
		// runs every one of those samplers per token. At greedy most are no-ops on
		// the OUTPUT but still consume CPU, so we pin the chain to the two samplers
		// that matter: DRY (penalizes multi-token sequence repeats, which is the
		// failure mode small models exhibit on chart search — verbatim repetition
		// of date+finding blocks — without penalizing single-token repetition,
		// which is required for legitimate extraction of dates and identifiers
		// from the chart) and temperature.
		//
		// Except for a prompt carrying the module's reference records (issue #512,
		// ADR Decision 117), which gets temperature alone and no dry_* field. An
		// answer over those records is expected to restate them — an order name
		// like "Isoniazid / pyrazinamide / rifampin", a mechanism sentence — and
		// with the whole context in DRY's window every such copy past eight
		// tokens is penalised mid-word: "riframpin", "zidovudeine", and a script
		// switch ("Efavirenز", ending in an Arabic letter) of the kind recorded
		// below. Null is read as absent, which is the request as it was before.
		boolean dry = referenceRecords != ReferenceRecords.PRESENT;
		ArrayNode samplers = MAPPER.createArrayNode();
		if (dry) {
			samplers.add("dry");
		}
		samplers.add("temperature");
		root.set("samplers", samplers);
		// DRY parameters tuned for extractive QA over patient charts: penalize
		// n-gram repeats of length >= 8. Catastrophic loops observed in the
		// 14-model benchmark were all 10+ token sequences ("Ovarian cyst, Zika
		// virus disease, Haemoglobin: 15.8 g/dL (HIGH)," is ~18 tokens; "On
		// 2024-02-28, the patient had a high temperature" is 15+). At
		// allowed_length=4 the penalty fired on 4-7 token date n-grams in the
		// chart context (e.g. "on 2023-05-04 [") and forced the model to drift
		// to neighboring digits (2023-05-04 -> 2023-05-03, 2026-02-28 ->
		// 2026-02-18) or switch scripts to dodge ("Serum potassium" -> "Serum
		// पोटेशियम"). allowed_length=8 keeps the loop-catching margin while
		// letting date and identifier n-grams pass through unchanged. Raising it
		// moved where the penalty starts and left copying from the prompt
		// penalised, which is what the reference-records carve-out above is for;
		// every other request still sends exactly these values.
		if (dry) {
			root.put("dry_multiplier", 0.8);
			root.put("dry_base", 1.75);
			root.put("dry_allowed_length", 8);
			root.put("dry_penalty_last_n", resolveDryPenaltyLastN());
		}
		// llama.cpp-specific extension. Without it, each request reprocesses the
		// whole prompt from scratch, so successive queries on the same patient
		// pay full prefill cost every time. With it set, llama-server reuses
		// the slot's KV cache for any matching prefix — typically the system
		// prompt + chart text are byte-identical between queries on one patient,
		// so only the new question's tokens need processing. Order-of-magnitude
		// latency win for repeat queries.
		root.put("cache_prompt", cachePrompt);
		if (stream) {
			ObjectNode streamOptions = MAPPER.createObjectNode();
			streamOptions.put("include_usage", true);
			root.set("stream_options", streamOptions);
		}

		root.set("response_format", responseFormat);
		root.set("messages", ChatMessages.systemAndUser(MAPPER, systemPrompt, userMessage));

		try {
			return MAPPER.writeValueAsString(root);
		}
		catch (IOException e) {
			throw new APIException("Failed to build request body", e);
		}
	}

	/**
	 * The one chat-completions request shape the three inference paths share, built by
	 * {@link LlamaServerEndpoint} so it carries this start's key. The paths differ in how they read
	 * the RESPONSE, never in how the request is addressed or authenticated.
	 */
	private HttpRequest completionsRequest(String requestBody, int timeoutSeconds) {
		return endpoint.request(endpoint.completionsUrl(), Duration.ofSeconds(timeoutSeconds))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
				.build();
	}

	/**
	 * Turns a refused credential — {@link LlamaServerEndpoint#refusesCredentials} — into a named
	 * failure rather than a generic HTTP error. Used
	 * by the three INFERENCE branches; {@code slotAction} deliberately does not call it, and the
	 * comment on its non-2xx branch says why. It means the listener on the port is not
	 * accepting the key this start minted — either a foreign process holds it, or the launched
	 * build did not read {@link LlamaServerEndpoint#API_KEY_ENV} — and no retry or re-prefill
	 * recovers from either.
	 */
	private void rejectIfUnauthorized(int statusCode) {
		if (LlamaServerEndpoint.refusesCredentials(statusCode)) {
			throw new APIException("The local llama-server rejected this module's key (HTTP "
					+ statusCode + "). Whatever is listening on "
					+ LlamaServerEndpoint.authority(serverPort)
					+ " is not the server this module authenticated to.");
		}
	}

	private String resolveModelPath() {
		String configuredPath = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH);
		if (configuredPath == null || configuredPath.trim().isEmpty()) {
			throw new IllegalStateException(
					"LLM model path not configured. Set the global property: "
							+ ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH);
		}
		return ChartSearchAiUtils.resolveModelPath(
				configuredPath.trim(), ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH);
	}

	int getContextSize() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_CONTEXT_SIZE);
		if (value != null && !value.trim().isEmpty()) {
			try {
				int parsed = Integer.parseInt(value.trim());
				if (parsed > 0) {
					return parsed;
				}
			}
			catch (NumberFormatException e) {
				log.warn("Invalid context size '{}', using default", value);
			}
		}
		return ChartSearchAiConstants.DEFAULT_LLM_CONTEXT_SIZE;
	}

	/**
	 * {@code chartsearchai.llm.threads}, or {@link #THREADS_AUTO} when it is unset or is anything but a
	 * positive integer — so a typo launches the auto-detected count rather than one nobody chose.
	 */
	int getThreads() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_THREADS);
		if (value != null && !value.trim().isEmpty()) {
			try {
				int parsed = Integer.parseInt(value.trim());
				if (parsed > 0) {
					return parsed;
				}
			}
			catch (NumberFormatException e) {
				// reported below with the non-positive case
			}
			log.warn("Invalid thread count '{}', leaving it to llama-server's auto-detect", value);
		}
		return THREADS_AUTO;
	}

	int getServerPort() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_SERVER_PORT);
		if (value != null && !value.trim().isEmpty()) {
			try {
				int parsed = Integer.parseInt(value.trim());
				if (parsed > 0 && parsed <= 65535) {
					return parsed;
				}
			}
			catch (NumberFormatException e) {
				log.warn("Invalid server port '{}', using default", value);
			}
		}
		return ChartSearchAiConstants.DEFAULT_LLM_SERVER_PORT;
	}

	private int getIdleTimeoutMinutes() {
		String value = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_IDLE_TIMEOUT_MINUTES);
		if (value != null && !value.trim().isEmpty()) {
			try {
				int parsed = Integer.parseInt(value.trim());
				if (parsed >= 0) {
					return parsed;
				}
			}
			catch (NumberFormatException e) {
				log.warn("Invalid idle timeout value '{}', using default", value);
			}
		}
		return ChartSearchAiConstants.DEFAULT_LLM_IDLE_TIMEOUT_MINUTES;
	}

	private synchronized void resetIdleTimer() {
		lastActivityNanos = clock.getAsLong();
		int idleMinutes = getIdleTimeoutMinutes();
		armedIdleMinutes = idleMinutes;
		scheduleIdleUnload(TimeUnit.MINUTES.toNanos(idleMinutes), idleMinutes);
	}

	private void scheduleIdleUnload(long delayNanos, int idleMinutes) {
		if (idleUnloadFuture != null) {
			idleUnloadFuture.cancel(false);
			idleUnloadFuture = null;
		}
		if (idleMinutes > 0) {
			try {
				idleUnloadFuture = idleTimer.schedule(this::unloadIfIdle, delayNanos,
						TimeUnit.NANOSECONDS);
			}
			catch (java.util.concurrent.RejectedExecutionException e) {
				log.debug("Idle timer already shut down, skipping schedule");
			}
		}
	}

	/**
	 * The idle timer's callback. It takes the engine lock, so a timer that expires while a call is
	 * in flight waits for the call. A successful inference, and any count whether or not it
	 * succeeds, calls {@link #resetIdleTimer} when it completes, which has moved
	 * {@code lastActivityNanos} by the time this runs: the server is closed only when the
	 * full idle interval has elapsed since the last activity, otherwise the remainder is waited
	 * out. Without the re-check, a first inference longer than the interval (the startup timer is
	 * armed before it) would be followed at once by an unload that throws away the prompt cache it
	 * just built. The interval is the one the LAST arming read, not the one this timer was armed
	 * with: a call that re-armed it while the callback waited may have changed the timeout, or turned
	 * idle unloading off, in which case there is nothing to do.
	 */
	synchronized void unloadIfIdle() {
		int idleMinutes = armedIdleMinutes;
		if (idleMinutes <= 0) {
			return;
		}
		long idleFor = clock.getAsLong() - lastActivityNanos;
		long limit = TimeUnit.MINUTES.toNanos(idleMinutes);
		if (idleFor < limit) {
			scheduleIdleUnload(limit - idleFor, idleMinutes);
			return;
		}
		log.info("LLM idle for {} minutes, stopping server to free memory", idleMinutes);
		close();
	}

	/**
	 * The client every call to the local server goes through, built with proxying OFF.
	 *
	 * <p>{@code NO_PROXY} is the security-relevant part, not tidiness. {@link HttpClient} defaults
	 * to {@code ProxySelector.getDefault()}, which honours {@code http.proxyHost} — and although
	 * that selector's default {@code http.nonProxyHosts} excludes loopback, a deployment that
	 * overrides the property can put loopback back in scope. Measured, with a control in the same
	 * run: with {@code http.proxyHost} set and {@code http.nonProxyHosts} emptied, the production
	 * {@code /health} request reached the PROXY and not the server, carrying
	 * {@code Authorization: Bearer <this start's secret>} — so the credential minted to keep a
	 * local process out was handed to a third party, and the completions POST on the same client
	 * would have taken the patient's chart with it. Off unconditionally, because there is no
	 * deployment in which a loopback subprocess should be reached through a proxy.
	 *
	 * <p>Package-private so {@code LocalLlmServerAuthTest} can ask the real client what it selects.
	 */
	synchronized HttpClient getHttpClient() {
		if (httpClient == null) {
			httpClient = HttpClient.newBuilder()
					.connectTimeout(Duration.ofSeconds(5))
					.proxy(HttpClient.Builder.NO_PROXY)
					.build();
		}
		return httpClient;
	}

	private static String truncate(String text) {
		if (text == null) {
			return "";
		}
		return text.length() > 500 ? text.substring(0, 500) + "..." : text;
	}

}
