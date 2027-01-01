/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.LogCapture;
import org.openmrs.Patient;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.conversation.PriorClinicalTurn;

/**
 * {@link HubClinicalAnswerProvider} resolves an OpenMRS clinician preset into one med-agent-hub
 * backing-model and execution call and maps the hub's staged SSE wire onto the canonical turn
 * lifecycle. These tests drive the provider through a scripted transport so the mapping,
 * single-call contract, and readiness rules are pinned without a live hub.
 */
public class HubClinicalAnswerProviderTest {

	@Test
	public void outboundRequestKeepsTheCapturedAccountContext() throws Exception {
		User user = new User(1);
		user.addRole(new Role("Organizational: Doctor"));
		AccountContext account = AccountContext.fromSession(new UserContext(null) {
			@Override
			public User getAuthenticatedUser() {
				return user;
			}

			@Override
			public Set<Role> getAllRoles() {
				return user.getAllRoles();
			}

			@Override
			public Locale getLocale() {
				return Locale.ENGLISH;
			}
		});
		TurnRequest request = new TurnRequest(patient(), "Question", "conversation", "request",
				ProviderMode.QUERY_SCOPED, "gemma-4-12b", Collections.emptyList(), account);
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", answerPayload("Answer")));
		provider(transport, "http://hub.example/v1/chat/completions")
				.execute(request, new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(1, transport.calls.get());
		assertSame(account, transport.lastRequest.getAccountContext());
		assertEquals(Collections.singletonList("Organizational: Doctor"),
				transport.lastRequest.getAccountContext().getAssignedRoles());
	}

	private static Patient patient() {
		Patient patient = new Patient();
		patient.setUuid("patient-uuid-1");
		return patient;
	}

	private static TurnRequest request(String profileId) {
		return new TurnRequest(patient(), "What medications is this patient on?", "conversation-1",
				"request-1", ProviderMode.QUERY_SCOPED, profileId,
				Collections.singletonList(new PriorClinicalTurn("prior q", "prior a")), AccountContext.unavailable());
	}

	private static class CollectingSink implements TurnEventSink {

		final List<TurnEvent> events = new ArrayList<>();

		@Override
		public void accept(TurnEvent event) {
			events.add(event);
		}

		List<TurnEventType> types() {
			return events.stream().map(TurnEvent::getType).collect(Collectors.toList());
		}
	}

	/** Scripted hub transport: records calls and emits a prepared SSE sequence. */
	private static class ScriptedHubTransport implements HubStreamTransport {

		final AtomicInteger calls = new AtomicInteger();

		HubCallRequest lastRequest;

		List<HubWireEvent> events = Collections.emptyList();

		RuntimeException failure;

		boolean cancelOnFailure = true;

		/** Cancel the turn after the events, then return cleanly: a preempt whose stream ends at EOF. */
		boolean cancelThenEnd;

		int httpStatus = 200;

		String errorBody;

		CancellationSignal lastCancellation;

		@Override
		public void stream(HubCallRequest request, Consumer<HubWireEvent> sink, CancellationSignal cancellation) {
			calls.incrementAndGet();
			lastRequest = request;
			lastCancellation = cancellation;
			if (httpStatus < 200 || httpStatus >= 300) {
				throw new HubTransportException(httpStatus, errorBody == null ? "" : errorBody);
			}
			for (HubWireEvent event : events) {
				sink.accept(event);
			}
			if (cancelThenEnd && cancellation instanceof TurnCancellation) {
				((TurnCancellation) cancellation).cancel();
				return;
			}
			// Thrown AFTER emitting events — reproduces a real preempt: the connection is force-closed
			// mid-stream, after some events (e.g. answer_done) already arrived. Production gets here
			// because cancel() itself closed the resource; mirror that causality instead of the test
			// pre-cancelling (which would trip execute()'s own "not started yet" guard).
			if (failure != null) {
				if (cancelOnFailure && cancellation instanceof TurnCancellation) {
					((TurnCancellation) cancellation).cancel();
				}
				throw failure;
			}
		}
	}

	// One rule for a stream that stops after its answer without the Hub's done: a transport failure there settles
	// exactly as a clean end there does (aStreamThatEndsWithoutDoneIsATurnError). Its interrupted stages are
	// settled first, the delivered answer reaching the client in them, and the turn is an incomplete stream.
	@Test
	public void aTransportFailureAfterAnswerDoneSettlesAsAStreamEndingThereDoes() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("answer_done", answerPayload("Aspirin 81mg.")));
		transport.failure = new RuntimeException("upstream read timed out");
		transport.cancelOnFailure = false;
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("hub_stream_incomplete", result.getProblemCode());
		assertNull(result.getAnswer());
		TurnEvent validation = sink.events.stream().filter(event -> event.getType() == TurnEventType.ANSWER_VALIDATION)
				.findFirst().orElseThrow(() -> new AssertionError("expected ANSWER_VALIDATION event"));
		assertEquals("Aspirin 81mg.", validation.getAnswer().getText());
		assertEquals("unavailable",
				((Map<?, ?>) validation.getAnswer().getPayload().get("answerValidation")).get("status"));
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.TURN_ERROR), sink.types());
	}

	// A Hub error after its answer settles the stages it left open, as a stream ending there does.
	@Test
	public void aHubErrorAfterItsAnswerSettlesTheInterruptedStagesFirst() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Arrays.asList(wire("answer_done", answerPayload("Aspirin 81mg.")),
				wire("error", Collections.<String, Object>singletonMap("code", "review_evidence_overflow")));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		TurnEvent validation = sink.events.stream().filter(event -> event.getType() == TurnEventType.ANSWER_VALIDATION)
				.findFirst().orElseThrow(() -> new AssertionError("expected ANSWER_VALIDATION event"));
		assertEquals("unavailable",
				((Map<?, ?>) validation.getAnswer().getPayload().get("answerValidation")).get("status"));
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.TURN_ERROR), sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
	}

	// A Hub that announces its In-Depth inside answer_done and fails before indepth_pending still leaves the
	// In-Depth open; it is opened and settled as interrupted, in lifecycle order, before the error.
	@Test
	public void aHubErrorBeforeIndepthPendingSettlesTheInDepthTheAnswerAnnounced() throws Exception {
		Map<String, Object> answered = answerPayload("Aspirin 81mg.");
		answered.put("answerValidation", Collections.singletonMap("status", "checked"));
		answered.put("inDepth", Collections.singletonMap("status", "pending"));
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Arrays.asList(wire("answer_done", answered),
				wire("error", Collections.<String, Object>singletonMap("code", "review_evidence_overflow")));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.INDEPTH_PENDING, TurnEventType.INDEPTH_ERROR, TurnEventType.TURN_ERROR), sink.types());
		TurnEvent settled = sink.events.stream().filter(event -> event.getType() == TurnEventType.INDEPTH_ERROR)
				.findFirst().orElseThrow(() -> new AssertionError("expected INDEPTH_ERROR event"));
		assertNotEquals("pending", ((Map<?, ?>) settled.getAnswer().getPayload().get("inDepth")).get("status"));
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
	}

	@Test
	public void aTransportFailureAfterDoneDoesNotEmitASecondTerminalEvent() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", answerPayload("Aspirin 81mg.")));
		transport.failure = new RuntimeException("connection close failed");
		transport.cancelOnFailure = false;
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.TURN_DONE), sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
	}

	@Test
	public void aTransportFailureAfterHubErrorPreservesTheError() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("error",
				Collections.<String, Object>singletonMap("code", "upstream_unavailable")));
		transport.failure = new RuntimeException("connection close failed");
		transport.cancelOnFailure = false;
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("upstream_unavailable", result.getProblemCode());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR),
				sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
	}

	/**
	 * A 404 from a URL missing its path, a 401 from a bad key and a 502 from a gateway all reach the
	 * clinician as one problem code, so the status is what lets an operator tell them apart. The peer's
	 * own text stays at DEBUG (ADR Decision 102).
	 */
	@Test
	public void aRejectedHubRequestLogsItsStatusAndKeepsThePeersTextOutOfWarn() throws Exception {
		for (int status : new int[] { 401, 404, 429, 502 }) {
			ScriptedHubTransport transport = new ScriptedHubTransport();
			transport.httpStatus = status;
			transport.errorBody = "{\"detail\":\"Metformin 500 mg twice daily\"}";
			try (LogCapture capture = LogCapture.on(HubClinicalAnswerProvider.class.getName(), Level.DEBUG)) {
				TurnResult result = provider(transport, "http://hub.example/v1/chat/completions")
						.execute(request("gemma-4-12b"), new CollectingSink(), CancellationSignal.NONE)
						.toCompletableFuture().get();

				assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
				assertTrue(capture.hasMessageAt(Level.WARN, "HTTP " + status), capture.describeAll().toString());
				for (String warning : capture.messagesAt(Level.WARN)) {
					assertFalse(warning.contains("Metformin"), warning);
				}
				assertTrue(capture.hasMessageAt(Level.DEBUG, "Metformin"),
						"the body is still available at DEBUG: " + capture.describeAll());
			}
		}
	}

	/**
	 * Jackson puts the text it could not parse into its message, so a stream that fails before the
	 * answer can carry the Hub's words; WARN states the failure's type and the trace waits at DEBUG.
	 */
	@Test
	public void aFailedHubTurnLogsTheFailureTypeAndKeepsThePeersTextOutOfWarn() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.failure = new RuntimeException("Hub stream failed: Unrecognized token 'Metformin_500_mg_BID'",
				new java.io.IOException("Unrecognized token 'Metformin_500_mg_BID'"));
		transport.cancelOnFailure = false;
		try (LogCapture capture = LogCapture.on(HubClinicalAnswerProvider.class.getName(), Level.DEBUG)) {
			TurnResult result = provider(transport, "http://hub.example/v1/chat/completions")
					.execute(request("gemma-4-12b"), new CollectingSink(), CancellationSignal.NONE)
					.toCompletableFuture().get();

			assertEquals("provider_failure", result.getProblemCode());
			assertTrue(capture.hasMessageAt(Level.WARN, "IOException"), capture.describeAll().toString());
			for (String warning : capture.messagesAt(Level.WARN)) {
				assertFalse(warning.contains("Metformin"), warning);
			}
			assertFalse(capture.hasThrowableAt(Level.WARN), "a WARN carried the exception and its text");
			assertTrue(capture.hasThrowableAt(Level.DEBUG), "the trace is still available at DEBUG");
		}
	}

	private static HubClinicalAnswerProvider provider(ScriptedHubTransport transport, String endpoint) {
		return provider(transport, endpoint, false, "");
	}

	private static HubClinicalAnswerProvider provider(ScriptedHubTransport transport, String endpoint,
			boolean withholdsFromCaller) {
		return provider(transport, endpoint, withholdsFromCaller, "");
	}

	private static HubClinicalAnswerProvider provider(ScriptedHubTransport transport, String endpoint,
			String presetsJson) {
		return provider(transport, endpoint, false, presetsJson);
	}

	private static HubClinicalAnswerProvider provider(ScriptedHubTransport transport, String endpoint,
			boolean withholdsFromCaller, String presetsJson) {
		return new HubClinicalAnswerProvider(transport) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_HUB_ENDPOINT_URL.equals(property)) {
					return endpoint;
				}
				if (ChartSearchAiConstants.GP_HUB_PRESETS.equals(property)) {
					return presetsJson;
				}
				return defaultValue;
			}

			@Override
			protected boolean queryStoreWithholdsFromCaller() {
				return withholdsFromCaller;
			}
		};
	}

	private static Map<String, Object> answerPayload(String answer) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("answer", answer);
		payload.put("references", Collections.emptyList());
		payload.put("answerValidation", Collections.singletonMap("status", "checking"));
		return payload;
	}

	private static HubWireEvent wire(String event, Map<String, Object> payload) {
		return new HubWireEvent(event, payload);
	}

	@Test
	public void descriptorIsNotReadyWhenTheHubEndpointIsUnset() {
		HubClinicalAnswerProvider provider = provider(new ScriptedHubTransport(), "");
		ProviderDescriptor descriptor = provider.descriptor();
		assertEquals(HubClinicalAnswerProvider.PROVIDER_ID, descriptor.getId());
		assertEquals("Med-Agent Hub", descriptor.getLabel());
		assertFalse(descriptor.isReady());
		assertNotNull(descriptor.getUnavailableReason());
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.ANSWER));
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.TOKEN_STREAMING));
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.INDEPTH));
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.ANSWER_REVIEW));
	}

	@Test
	public void descriptorIsNotReadyWhenTheHubEndpointLacksTheChatCompletionsPath() {
		ProviderDescriptor descriptor = provider(new ScriptedHubTransport(), "http://hub.example").descriptor();
		assertFalse(descriptor.isReady());
		assertTrue(descriptor.getUnavailableReason().contains("/v1/chat/completions"),
				descriptor.getUnavailableReason());
	}

	@Test
	public void anUnsupportedFullChartRequestFailsBeforeCallingTheHub() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnRequest fullChartRequest = new TurnRequest(patient(),
				"What medications is this patient on?", "conversation-1", "request-1",
				ProviderMode.FULL_CHART_STABLE, "gemma-4-12b", Collections.emptyList(), AccountContext.unavailable());

		TurnResult result = provider.execute(fullChartRequest, sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals(HubClinicalAnswerProvider.PROBLEM_UNSUPPORTED_MODE,
				result.getProblemCode());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR),
				sink.types());
		assertEquals(0, transport.calls.get());
	}

	@Test
	public void aStagedHubStreamMapsOntoTheCanonicalLifecycleInOneCall() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("Aspirin 81mg.");
		Map<String, Object> validated = new LinkedHashMap<>(answer);
		validated.put("answerValidation", Collections.singletonMap("status", "checked"));
		Map<String, Object> pending = new LinkedHashMap<>(validated);
		pending.put("inDepth", Collections.singletonMap("status", "pending"));
		Map<String, Object> indepthDone = new LinkedHashMap<>(validated);
		Map<String, Object> finalInDepthPayload = new LinkedHashMap<>();
		finalInDepthPayload.put("status", "done");
		finalInDepthPayload.put("validation", Collections.singletonMap("summary",
				"One claim is not supported by its cited source."));
		indepthDone.put("inDepth", finalInDepthPayload);
		Map<String, Object> done = new LinkedHashMap<>(indepthDone);
		transport.events = Arrays.asList(
				wire("answer_done", answer),
				wire("answer_validation", validated),
				wire("indepth_pending", pending),
				wire("indepth_done", indepthDone),
				wire("done", done));

		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(1, transport.calls.get(), "exactly one hub call per turn");
		assertEquals("gemma-4-12b", transport.lastRequest.getProfileId());
		Map<String, Object> execution = transport.lastRequest.getExecution();
		assertEquals("quick", execution.get("mode"));
		assertEquals("gemma-4-12b", execution.get("preset_id"));
		@SuppressWarnings("unchecked")
		Map<String, Object> checks = (Map<String, Object>) execution.get("checks");
		assertEquals("findings", checks.get("confidence"));
		assertEquals(Boolean.TRUE, checks.get("drug_safety"));
		assertEquals("patient-uuid-1", transport.lastRequest.getPatientUuid());
		assertEquals("conversation-1", transport.lastRequest.getConversationId());
		assertEquals(1, transport.lastRequest.getPriorTurns().size());
		assertEquals("prior q", transport.lastRequest.getPriorTurns().get(0).getQuestion());

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.INDEPTH_PENDING,
				TurnEventType.INDEPTH_DONE, TurnEventType.TURN_DONE), sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg.", result.getAnswer().getText());
		assertEquals("checked",
				((Map<?, ?>) result.getAnswer().getPayload().get("answerValidation")).get("status"));
		Map<?, ?> finalInDepth = (Map<?, ?>) result.getAnswer().getPayload().get("inDepth");
		Map<?, ?> finalInDepthValidation = (Map<?, ?>) finalInDepth.get("validation");
		assertEquals("One claim is not supported by its cited source.",
				finalInDepthValidation.get("summary"));
		assertEquals(done, sink.events.get(sink.events.size() - 1).getAnswer().getPayload(),
				"turn_done must relay the final post-review, post-grounding envelope");
		assertNull(result.getProblemCode());
	}

	@Test
	public void aMissingProfileFailsExplicitlyWithoutCallingTheHub() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnResult result = provider
				.execute(request(null), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(0, transport.calls.get());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("profile_required", result.getProblemCode());
	}

	@Test
	public void aCallerQueryStoreWithholdsRecordsFromIsRefusedWithoutCallingTheHub() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		HubClinicalAnswerProvider provider = provider(transport, "http://hub.example/v1/chat/completions", true);
		CollectingSink sink = new CollectingSink();
		TurnResult result = provider
				.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(0, transport.calls.get());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("provider_not_permitted", result.getProblemCode());
	}

	@Test
	public void aHubRejectionEndsInTurnErrorWithTheHubProblemCode() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.httpStatus = 422;
		transport.errorBody = "{\"detail\":{\"code\":\"insufficient_context\",\"message\":\"chart too large\"}}";
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(1, transport.calls.get());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR), sink.types());
		assertEquals("insufficient_context", result.getProblemCode());
		assertNull(result.getAnswer());
	}

	@Test
	public void aStreamThatEndsWithoutDoneIsATurnError() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("answer_done", answerPayload("partial")));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("hub_stream_incomplete", result.getProblemCode());
		assertTrue(sink.types().contains(TurnEventType.ANSWER_DONE));
		assertTrue(sink.types().contains(TurnEventType.TURN_ERROR));
		assertFalse(sink.types().contains(TurnEventType.TURN_DONE));
	}

	@Test
	public void aDoneEventWithoutAnAnswerIsOneTurnErrorNotAFalseSuccess() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", Collections.emptyMap()));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR),
				sink.types());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertEquals("hub_stream_incomplete", result.getProblemCode());
	}

	@Test
	public void theCallersCancellationSignalIsHandedToTheTransport() throws Exception {
		// So a preempting turn can force-close the hub's open response body (via
		// TurnCancellation.bindCloseable) rather than the hub connection running to its own
		// natural completion. A silently-dropped cancellation here is exactly what let a
		// preempted turn keep occupying the hub's router slot indefinitely.
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", answerPayload("Aspirin 81mg.")));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnCancellation cancellation = new TurnCancellation();

		provider.execute(request("gemma-4-12b"), sink, cancellation).toCompletableFuture().get();

		assertTrue(transport.lastCancellation == cancellation);
	}

	@Test
	public void aCancelledStreamThatEndsCleanlyAfterItsAnswerCompletesAsDoneWithThatAnswer() throws Exception {
		// The same preempt, but the transport returns at EOF instead of failing: the answer that
		// reached the client is still the turn's outcome, not an incomplete stream.
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("answer_done", answerPayload("Aspirin 81mg.")));
		transport.cancelThenEnd = true;
		HubClinicalAnswerProvider provider = provider(transport, "http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, new TurnCancellation())
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg.", result.getAnswer().getText());
		assertNull(result.getProblemCode());
		assertEquals(TurnEventType.TURN_DONE, sink.types().get(sink.types().size() - 1));
	}

	@Test
	public void aCancelledStreamThatAlreadyProducedAnAnswerCompletesAsDoneWithThatAnswer() throws Exception {
		// The real preempt shape: a fast answer already arrived (answer_done/answer_validation),
		// only In-Depth was still generating when this turn got cancelled. The answer itself is
		// not wrong just because a later stage got cut short — discarding it as a generic failure
		// would silently drop a perfectly good answer from history instead of persisting it (with
		// In-Depth left at whatever partial state it reached).
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("Aspirin 81mg.");
		transport.events = Collections.singletonList(wire("answer_done", answer));
		transport.failure = new RuntimeException("connection reset");
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnCancellation cancellation = new TurnCancellation();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, cancellation)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg.", result.getAnswer().getText());
		assertEquals("unavailable",
				((Map<?, ?>) result.getAnswer().getPayload().get("answerValidation")).get("status"));
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.TURN_DONE), sink.types());
		assertEquals("unavailable", ((Map<?, ?>) sink.events.get(sink.events.size() - 1)
				.getAnswer().getPayload().get("answerValidation")).get("status"));
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		assertNull(result.getProblemCode());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void aCancelledStreamsDanglingPendingInDepthIsPersistedAsFailedNotLeftPending() throws Exception {
		// The persisted record is the source of truth for every future reader (audit review,
		// re-hydrating a reload, another UI) — not just this session's frontend, which separately
		// reinterprets a dangling "pending" as failed on its own hydration path. No further
		// generation will ever happen for this turn, so the stored record must say so, not claim
		// forever that In-Depth is still running.
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("Aspirin 81mg.");
		Map<String, Object> checked = answerPayload("Aspirin 81mg.");
		checked.put("answerValidation", Collections.singletonMap("status", "checked"));
		Map<String, Object> pending = new LinkedHashMap<>(checked);
		pending.put("inDepth", new LinkedHashMap<>(Collections.singletonMap("status", "pending")));
		transport.events = Arrays.asList(wire("answer_done", answer),
				wire("answer_validation", checked), wire("indepth_pending", pending));
		transport.failure = new RuntimeException("connection reset");
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnCancellation cancellation = new TurnCancellation();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, cancellation)
				.toCompletableFuture().get();

		assertNotNull(result.getAnswer());
		Map<String, Object> inDepth = (Map<String, Object>) result.getAnswer().getPayload().get("inDepth");
		assertEquals("failed", inDepth.get("status"));
		Map<String, Object> validation = (Map<String, Object>) result.getAnswer().getPayload()
				.get("answerValidation");
		assertEquals("checked", validation.get("status"));
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.INDEPTH_PENDING,
				TurnEventType.INDEPTH_ERROR, TurnEventType.TURN_DONE), sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		Map<?, ?> terminalInDepth = (Map<?, ?>) sink.events.get(sink.events.size() - 1)
				.getAnswer().getPayload().get("inDepth");
		assertEquals("failed", terminalInDepth.get("status"));
	}

	@Test
	public void finalDoneAfterInDepthDoesNotEmitABackwardsEvidenceEvent() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("Initial answer.");
		Map<String, Object> checked = new LinkedHashMap<>(answer);
		checked.put("answerValidation", Collections.singletonMap("status", "checked"));
		Map<String, Object> pending = new LinkedHashMap<>(checked);
		pending.put("inDepth", Collections.singletonMap("status", "pending"));
		Map<String, Object> complete = new LinkedHashMap<>(checked);
		complete.put("inDepth", Collections.singletonMap("status", "complete"));
		Map<String, Object> finalEnvelope = new LinkedHashMap<>(complete);
		finalEnvelope.put("trace", Collections.singletonMap("total_ms", Integer.valueOf(10)));
		transport.events = Arrays.asList(wire("answer_done", answer),
				wire("answer_validation", checked), wire("indepth_pending", pending),
				wire("indepth_done", complete), wire("done", finalEnvelope));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink,
				CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.ANSWER_VALIDATION, TurnEventType.INDEPTH_PENDING,
				TurnEventType.INDEPTH_DONE, TurnEventType.TURN_DONE), sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		assertEquals(finalEnvelope.get("trace"), result.getAnswer().getPayload().get("trace"));
		assertEquals(finalEnvelope.get("trace"), sink.events.get(sink.events.size() - 1)
				.getAnswer().getPayload().get("trace"));
	}

	@Test
	public void aCancelledStreamThatNeverProducedAnAnswerReportsCancellation() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.failure = new RuntimeException("connection reset");
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();
		TurnCancellation cancellation = new TurnCancellation();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, cancellation)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertNull(result.getAnswer());
		assertEquals("cancelled", result.getProblemCode());
		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR), sink.types());
	}

	@Test
	public void eventsAfterTheFirstTerminalHubEventAreIgnored() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("Aspirin 81mg.");
		transport.events = Arrays.asList(
				wire("done", answer),
				wire("error", Collections.singletonMap("code", "late_error")),
				wire("answer_validation", answer));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.TURN_DONE), sink.types());
		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg.", result.getAnswer().getText());
	}

	@Test
	public void aChangedFinalDoneEnvelopeIsEmittedBeforeTheTerminalMarker() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> checking = answerPayload("Initial answer.");
		Map<String, Object> finalAnswer = new LinkedHashMap<>(checking);
		finalAnswer.put("answer", "Checked answer.");
		finalAnswer.put("answerValidation", Collections.singletonMap("status", "edited"));
		transport.events = Arrays.asList(wire("answer_done", checking), wire("done", finalAnswer));
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.ANSWER_DONE,
				TurnEventType.EVIDENCE_UPDATED, TurnEventType.TURN_DONE), sink.types());
		assertEquals("Checked answer.", sink.events.get(2).getAnswer().getText());
		assertEquals("Checked answer.", result.getAnswer().getText());
	}

	@Test
	public void cancellationBeforeTheHubCallNeverContactsTheTransport() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		HubClinicalAnswerProvider provider = provider(transport,
				"http://hub.example/v1/chat/completions");

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request("gemma-4-12b"), sink, () -> true)
				.toCompletableFuture().get();

		assertEquals(0, transport.calls.get());
		assertEquals("cancelled", result.getProblemCode());
	}

	@Test
	public void answerDeltaEventsStreamBeforeAnswerDoneAndPassLifecycle() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		Map<String, Object> answer = answerPayload("ART started.");
		transport.events = Arrays.asList(
				wire("reasoning_delta", Collections.singletonMap("delta", "Checking ART. ")),
				wire("reasoning_delta", Collections.singletonMap("delta", "")),
				wire("answer_delta", Collections.singletonMap("delta", "ART ")),
				wire("reasoning_delta", Collections.singletonMap("delta", "late reasoning")),
				wire("answer_delta", Collections.singletonMap("delta", "")),
				wire("answer_delta", Collections.singletonMap("delta", "started.")),
				wire("answer_done", answer),
				wire("answer_delta", Collections.singletonMap("delta", "late chunk")),
				wire("done", answer));
		HubClinicalAnswerProvider provider = provider(transport, "http://hub.example/v1/chat/completions");
		CollectingSink sink = new CollectingSink();

		TurnResult result = provider.execute(request("gemma-4-12b"), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(Arrays.asList(
				TurnEventType.TURN_STARTED,
				TurnEventType.REASONING_DELTA,
				TurnEventType.ANSWER_DELTA,
				TurnEventType.ANSWER_DELTA,
				TurnEventType.ANSWER_DONE,
				TurnEventType.EVIDENCE_UPDATED,
				TurnEventType.TURN_DONE), sink.types());
		assertEquals(Collections.singletonList("Checking ART. "),
				sink.events.stream()
						.filter(event -> event.getType() == TurnEventType.REASONING_DELTA)
						.map(TurnEvent::getTextDelta)
						.collect(Collectors.toList()));
		assertEquals(Arrays.asList("ART ", "started."),
				sink.events.stream()
						.filter(event -> event.getType() == TurnEventType.ANSWER_DELTA)
						.map(TurnEvent::getTextDelta)
						.collect(Collectors.toList()));
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		assertEquals("ART started.", result.getAnswer().getText());
	}

	@Test
	public void fastAndAlternativePresetsResolveTheirNamedBackingModels() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", answerPayload("Answer.")));
		HubClinicalAnswerProvider provider = provider(transport, "http://hub.example/v1/chat/completions");

		provider.execute(request("gemma-4-e4b"), new CollectingSink(), CancellationSignal.NONE)
				.toCompletableFuture().get();
		assertNotNull(transport.lastRequest);
		assertEquals("gemma-e4b", transport.lastRequest.getProfileId());
		Map<String, Object> e4bExecution = transport.lastRequest.getExecution();
		assertEquals("quick", e4bExecution.get("mode"));
		assertEquals("gemma-4-e4b", e4bExecution.get("preset_id"));

		transport.lastRequest = null;
		provider.execute(request("gemma-4-26b"), new CollectingSink(), CancellationSignal.NONE)
				.toCompletableFuture().get();
		assertNotNull(transport.lastRequest);
		assertEquals("gemma-26b", transport.lastRequest.getProfileId());
		Map<String, Object> gemma26bExecution = transport.lastRequest.getExecution();
		assertEquals("quick", gemma26bExecution.get("mode"));
		assertEquals("gemma-4-26b", gemma26bExecution.get("preset_id"));

		transport.lastRequest = null;
		provider.execute(request("qwen-3.5-9b"), new CollectingSink(), CancellationSignal.NONE)
				.toCompletableFuture().get();
		assertNotNull(transport.lastRequest);
		assertEquals("qwen3.5-9b", transport.lastRequest.getProfileId());
		Map<String, Object> qwenExecution = transport.lastRequest.getExecution();
		assertEquals("quick", qwenExecution.get("mode"));
		assertEquals("qwen-3.5-9b", qwenExecution.get("preset_id"));
	}

	@Test
	public void inDepthOverridePromotesQuickToStandardOrSetsFalseOnHubCall() throws Exception {
		ScriptedHubTransport transport = new ScriptedHubTransport();
		transport.events = Collections.singletonList(wire("done", answerPayload("Answer.")));
		HubClinicalAnswerProvider provider = provider(transport, "http://hub.example/v1/chat/completions");

		provider.execute(turnRequestWithInDepth("gemma-4-12b", "request-in-depth-on", Boolean.TRUE),
				new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();
		Map<String, Object> onExecution = transport.lastRequest.getExecution();
		assertEquals("standard", onExecution.get("mode"));
		assertEquals(Boolean.TRUE, onExecution.get("indepth"));

		transport.lastRequest = null;
		provider.execute(turnRequestWithInDepth("gemma-4-12b", "request-in-depth-off", Boolean.FALSE),
				new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();
		Map<String, Object> offExecution = transport.lastRequest.getExecution();
		assertEquals("quick", offExecution.get("mode"));
		assertEquals(Boolean.FALSE, offExecution.get("indepth"));

		String checkedPresets = "["
				+ "{\"id\":\"fast-checked\",\"label\":\"Fast Checked\",\"default\":true,\"model\":\"gemma-4-12b\","
				+ "\"execution\":{\"mode\":\"fast_checked\",\"preset_id\":\"fast-checked\"}},"
				+ "{\"id\":\"fast-alias\",\"label\":\"Fast Alias\",\"default\":false,\"model\":\"gemma-4-12b\","
				+ "\"execution\":{\"mode\":\"fast\",\"preset_id\":\"fast-alias\"}}"
				+ "]";
		HubClinicalAnswerProvider checkedProvider = provider(transport,
				"http://hub.example/v1/chat/completions", checkedPresets);

		transport.lastRequest = null;
		checkedProvider.execute(turnRequestWithInDepth("fast-checked", "request-fast-checked-on", Boolean.TRUE),
				new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();
		Map<String, Object> promotedFast = transport.lastRequest.getExecution();
		assertEquals("verified", promotedFast.get("mode"));
		assertEquals(Boolean.TRUE, promotedFast.get("indepth"));
		assertEquals("fast-checked", promotedFast.get("preset_id"));

		transport.lastRequest = null;
		checkedProvider.execute(turnRequestWithInDepth("fast-checked", "request-fast-checked-off", Boolean.FALSE),
				new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();
		Map<String, Object> unpromotedFast = transport.lastRequest.getExecution();
		assertEquals("fast_checked", unpromotedFast.get("mode"));
		assertEquals(Boolean.FALSE, unpromotedFast.get("indepth"));

		transport.lastRequest = null;
		checkedProvider.execute(turnRequestWithInDepth("fast-alias", "request-fast-alias-on", Boolean.TRUE),
				new CollectingSink(), CancellationSignal.NONE).toCompletableFuture().get();
		Map<String, Object> promotedAlias = transport.lastRequest.getExecution();
		assertEquals("verified", promotedAlias.get("mode"));
		assertEquals(Boolean.TRUE, promotedAlias.get("indepth"));
		assertEquals("fast-alias", promotedAlias.get("preset_id"));
	}

	private static TurnRequest turnRequestWithInDepth(String profileId, String requestId, Boolean inDepth) {
		return new TurnRequest(patient(), "Summarize meds", "conversation-1", requestId,
				ProviderMode.QUERY_SCOPED, profileId, Collections.emptyList(),
				AccountContext.unavailable(), inDepth);
	}
}
