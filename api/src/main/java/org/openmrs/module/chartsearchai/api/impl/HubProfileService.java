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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.provider.ClinicalAnswerProviderRegistry;
import org.openmrs.module.chartsearchai.api.provider.HubClinicalAnswerProvider;
import org.openmrs.module.chartsearchai.api.provider.HubPreset;
import org.openmrs.module.chartsearchai.api.provider.HubPresetCatalog;
import org.springframework.stereotype.Component;

/**
 * Combines OpenMRS-configured clinician presets with {@code med-agent-hub}'s backing model and
 * execution-mode inventory from {@code GET /v1/models}.
 */
@Component("chartSearchAi.hubProfileService")
public class HubProfileService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/**
	 * How long the body may take once the headers have arrived. The request timeout stops applying
	 * at the headers, so a Hub that stalls mid-body would otherwise hold the caller for good.
	 * Package-private so a test can shorten it.
	 */
	Duration bodyDeadline = Duration.ofSeconds(10);

	private static final ExecutorService BODY_READERS = Executors.newCachedThreadPool(runnable -> {
		Thread thread = new Thread(runnable, "chartsearchai-hub-profile-body");
		thread.setDaemon(true);
		return thread;
	});

	private final HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.version(HttpClient.Version.HTTP_1_1)
			.build();

	public Map<String, Object> listProfiles() {
		String activeProvider = ClinicalAnswerProviderRegistry.activeProviderId(
				Context.getAdministrationService().getGlobalProperty(
						ChartSearchAiConstants.GP_PROVIDERS_ENABLED, ChartSearchAiConstants.DEFAULT_PROVIDER),
				Context.getAdministrationService().getGlobalProperty(
						ChartSearchAiConstants.GP_DEFAULT_PROVIDER, ChartSearchAiConstants.DEFAULT_PROVIDER));
		if (!HubClinicalAnswerProvider.PROVIDER_ID.equals(activeProvider)) {
			throw new APIException("Cannot list profiles: the Hub provider is not the active provider in "
					+ ChartSearchAiConstants.GP_PROVIDERS_ENABLED + "/"
					+ ChartSearchAiConstants.GP_DEFAULT_PROVIDER + ".");
		}
		String endpoint = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_HUB_ENDPOINT_URL);
		if (endpoint == null || endpoint.trim().isEmpty()) {
			throw new APIException("Cannot list profiles: "
					+ ChartSearchAiConstants.GP_HUB_ENDPOINT_URL + " is not set.");
		}
		HubPresetCatalog catalog;
		try {
			catalog = HubPresetCatalog.load(Context.getAdministrationService()
					.getGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, ""));
		}
		catch (IllegalArgumentException e) {
			throw new APIException(
					"Invalid " + ChartSearchAiConstants.GP_HUB_PRESETS + " configuration: " + e.getMessage(), e);
		}
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(modelsUri(endpoint))
				.timeout(Duration.ofSeconds(10))
				.GET();
		String apiKey = runtimeApiKey();
		if (apiKey != null && !apiKey.trim().isEmpty()) {
			request.header("Authorization", "Bearer " + apiKey.trim());
		}
		try {
			HttpResponse<InputStream> response = httpClient.send(
					request.build(), HttpResponse.BodyHandlers.ofInputStream());
			Map<String, Object> payload;
			try (InputStream body = new BoundedResponseStream(response.body(), RemoteLlmEngine.MAX_RESPONSE_BYTES)) {
				if (response.statusCode() < 200 || response.statusCode() >= 300) {
					throw new APIException("Hub profile discovery failed: HTTP " + response.statusCode());
				}
				payload = readWithinDeadline(body);
			}
			if (!(payload.get("data") instanceof List)) {
				throw new APIException("Hub profile discovery returned no data list.");
			}
			if (payload.get("execution_modes") != null && !(payload.get("execution_modes") instanceof List)) {
				throw new APIException("Hub profile discovery returned an invalid execution_modes list.");
			}
			return buildDiscoveryPayload(catalog, payload);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new APIException("Hub profile discovery was interrupted.", e);
		}
		catch (JsonProcessingException e) {
			// A parser quotes what it could not parse and callers log this message, so name the type
			// and leave the Hub's text on the cause (ADR Decision 102).
			throw new APIException("Hub profile discovery returned a body that is not JSON ("
					+ e.getClass().getSimpleName() + ").", e);
		}
		catch (IOException | IllegalArgumentException e) {
			// The exception, not its message: a refused connection's carries none on Java 17 and 21.
			throw new APIException("Hub profile discovery failed: " + e, e);
		}
	}

	/**
	 * Resolves the default clinician Hub preset id when a request omits {@code profile}, preferring
	 * the available preset marked {@code default=true} in {@code chartsearchai.hub.presets} (or the
	 * built-in catalog when blank) and falling back to the first available preset, or {@code null}
	 * when none is available.
	 */
	public String resolveDefaultProfileId() {
		Map<String, Object> payload = listProfiles();
		Object dataObj = payload.get("data");
		if (!(dataObj instanceof List)) {
			return null;
		}
		String firstAvailable = null;
		for (Object item : (List<?>) dataObj) {
			if (!(item instanceof Map)) {
				continue;
			}
			Map<?, ?> entry = (Map<?, ?>) item;
			Object idObj = entry.get("id");
			if (!(idObj instanceof String) || ((String) idObj).trim().isEmpty()) {
				continue;
			}
			Object visibility = entry.get("visibility");
			if (visibility != null && !"product".equals(visibility)) {
				continue;
			}
			if (Boolean.FALSE.equals(entry.get("available"))) {
				continue;
			}
			String id = ((String) idObj).trim();
			if (Boolean.TRUE.equals(entry.get("default"))) {
				return id;
			}
			if (firstAvailable == null) {
				firstAvailable = id;
			}
		}
		return firstAvailable;
	}

	/** Parses the body on its own thread and gives up, closing the body, when the deadline passes. */
	private Map<String, Object> readWithinDeadline(InputStream body) throws IOException {
		Future<Map<String, Object>> parsed = BODY_READERS.submit(
				() -> MAPPER.readValue(body, new TypeReference<Map<String, Object>>() {}));
		try {
			return parsed.get(bodyDeadline.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException e) {
			parsed.cancel(true);
			body.close();
			throw new APIException("Hub profile discovery timed out after " + bodyDeadline.getSeconds()
					+ " seconds waiting for the body.");
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new APIException("Hub profile discovery was interrupted.", e);
		}
		catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof IOException) {
				throw (IOException) cause;
			}
			if (cause instanceof RuntimeException) {
				throw (RuntimeException) cause;
			}
			throw new APIException("Hub profile discovery failed: " + cause, cause);
		}
	}

	static URI modelsUri(String chatEndpoint) {
		String normalized = chatEndpoint == null ? "" : chatEndpoint.trim();
		if (!normalized.endsWith("/v1/chat/completions")) {
			throw new IllegalArgumentException(
					"Hub endpoint must end with /v1/chat/completions.");
		}
		return URI.create(normalized.substring(
				0, normalized.length() - "/v1/chat/completions".length()) + "/v1/models");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> buildDiscoveryPayload(HubPresetCatalog catalog,
			Map<String, Object> hubPayload) {
		Map<String, Map<String, Object>> backingModelsById = new LinkedHashMap<>();
		for (Object item : (List<?>) hubPayload.get("data")) {
			if (!(item instanceof Map)) {
				continue;
			}
			Map<?, ?> entry = (Map<?, ?>) item;
			Object idObj = entry.get("id");
			if (!(idObj instanceof String) || ((String) idObj).trim().isEmpty()) {
				continue;
			}
			Map<String, Object> copy = new LinkedHashMap<>();
			for (Map.Entry<?, ?> kv : entry.entrySet()) {
				if (kv.getKey() != null) {
					copy.put(String.valueOf(kv.getKey()), kv.getValue());
				}
			}
			backingModelsById.put(((String) idObj).trim(), copy);
		}
		Map<String, Object> executionModes = null;
		Object modesObj = hubPayload.get("execution_modes");
		if (modesObj instanceof List) {
			executionModes = new LinkedHashMap<>();
			for (Object item : (List<?>) modesObj) {
				if (!(item instanceof Map)) {
					continue;
				}
				Map<?, ?> entry = (Map<?, ?>) item;
				Object idObj = entry.get("id");
				if (!(idObj instanceof String) || ((String) idObj).trim().isEmpty()) {
					continue;
				}
				Map<String, Object> copy = new LinkedHashMap<>();
				for (Map.Entry<?, ?> kv : entry.entrySet()) {
					if (kv.getKey() != null) {
						copy.put(String.valueOf(kv.getKey()), kv.getValue());
					}
				}
				executionModes.put(((String) idObj).trim().toLowerCase(Locale.ROOT), copy);
			}
		}
		List<HubPreset> presets = catalog.getPresets();
		List<Map<String, Object>> data = new ArrayList<>(presets.size());
		for (int i = 0; i < presets.size(); i++) {
			data.add(presets.get(i).toDiscoveryEntry((i + 1) * 10, backingModelsById, executionModes));
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("object", "list");
		result.put("data", Collections.unmodifiableList(data));
		if (hubPayload.containsKey("execution_modes")) {
			result.put("execution_modes", hubPayload.get("execution_modes"));
		}
		if (hubPayload.containsKey("backend")) {
			result.put("backend", hubPayload.get("backend"));
		}
		return result;
	}

	private String runtimeApiKey() {
		Properties properties = Context.getRuntimeProperties();
		return properties == null ? null : properties.getProperty(ChartSearchAiConstants.RP_HUB_API_KEY);
	}
}
