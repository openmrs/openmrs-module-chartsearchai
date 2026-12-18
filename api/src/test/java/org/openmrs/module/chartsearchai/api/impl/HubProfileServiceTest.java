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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

public class HubProfileServiceTest extends BaseModuleContextSensitiveTest {

	private static final String HUB_EXECUTION_MODES_JSON = "["
			+ "{\"id\":\"quick\",\"topology\":\"single\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\",\"resolve_refs\",\"final_resolve_refs\"],"
			+ "\"required_roles\":[\"answer\"],\"supports_indepth_toggle\":false},"
			+ "{\"id\":\"fast_checked\",\"topology\":\"single\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\",\"resolve_refs\",\"review\",\"gate\",\"final_resolve_refs\",\"ground_verdicts\"],"
			+ "\"required_roles\":[\"answer\",\"review\",\"grounding\"],\"supports_indepth_toggle\":false},"
			+ "{\"id\":\"standard\",\"topology\":\"single\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\",\"resolve_refs\",\"final_resolve_refs\",\"indepth\",\"indepth_gate\"],"
			+ "\"required_roles\":[\"answer\",\"indepth\"],\"supports_indepth_toggle\":true},"
			+ "{\"id\":\"verified\",\"topology\":\"single\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\",\"resolve_refs\",\"review\",\"gate\",\"final_resolve_refs\",\"ground_verdicts\",\"indepth\",\"indepth_gate\"],"
			+ "\"required_roles\":[\"answer\",\"review\",\"grounding\",\"indepth\"],\"supports_indepth_toggle\":true},"
			+ "{\"id\":\"agree\",\"topology\":\"single\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\",\"resolve_refs\",\"final_resolve_refs\",\"agree\",\"indepth\",\"indepth_gate\"],"
			+ "\"required_roles\":[\"answer\",\"second\",\"indepth\"],\"supports_indepth_toggle\":true},"
			+ "{\"id\":\"team\",\"topology\":\"team\",\"output_mode\":\"product\","
			+ "\"stages\":[\"context\",\"gather\",\"answer\",\"gate\",\"resolve_refs\",\"review\",\"gate\",\"final_resolve_refs\",\"ground_verdicts\",\"indepth\",\"indepth_gate\"],"
			+ "\"required_roles\":[\"answer\",\"orchestrator\",\"expert\",\"review\",\"grounding\",\"indepth\"],\"supports_indepth_toggle\":true},"
			+ "{\"id\":\"bare_eval\",\"topology\":\"single\",\"output_mode\":\"bare\","
			+ "\"stages\":[\"context\",\"answer\",\"gate\"],"
			+ "\"required_roles\":[\"answer\"],\"supports_indepth_toggle\":false}"
			+ "]";

	@Test
	public void modelsUriDerivesFromTheOneConfiguredHubChatEndpoint() {
		assertEquals("http://hub:8080/v1/models",
				HubProfileService.modelsUri("http://hub:8080/v1/chat/completions").toString());
		assertThrows(IllegalArgumentException.class,
				() -> HubProfileService.modelsUri("http://hub:8080/other"));
	}

	@org.junit.jupiter.api.BeforeEach
	public void enableTheHub() {
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_PROVIDERS_ENABLED, "hub");
	}

	// The picker would offer profiles of a provider that require() refuses, so a Hub that is not
	// the active system provider lists nothing and is not asked.
	@Test
	public void profilesAreNotListedForAHubThatIsNotEnabled() throws Exception {
		java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			asked.incrementAndGet();
			byte[] body = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_PROVIDERS_ENABLED, "bundled");
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			org.openmrs.api.APIException failure = assertThrows(org.openmrs.api.APIException.class,
					() -> new HubProfileService().listProfiles());
			assertTrue(failure.getMessage().contains(ChartSearchAiConstants.GP_PROVIDERS_ENABLED), failure.getMessage());
			assertEquals(0, asked.get(), "a Hub that is not enabled is not asked for its profiles");

			// Even if both appear in providers.enabled, bundled wins when default is bundled.
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_PROVIDERS_ENABLED, "bundled,hub");
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_DEFAULT_PROVIDER, "bundled");
			org.openmrs.api.APIException inactiveFailure = assertThrows(org.openmrs.api.APIException.class,
					() -> new HubProfileService().listProfiles());
			assertTrue(inactiveFailure.getMessage().contains(ChartSearchAiConstants.GP_PROVIDERS_ENABLED),
					inactiveFailure.getMessage());
			assertEquals(0, asked.get(), "a Hub that is not active is not asked for its profiles");
		}
		finally {
			server.stop(0);
		}
	}

	@SuppressWarnings("unchecked")
	@Test
	public void listProfilesJoinsClientPresetsWithHubBackingModelsAndKeepsConfiguredDefaultStrict() throws Exception {
		String response = "{\"object\":\"list\","
				+ "\"data\":["
				+ "{\"id\":\"gemma-4-12b\",\"available\":true,\"backend_metadata\":{\"context_window\":16384}},"
				+ "{\"id\":\"gemma-26b\",\"available\":true,\"backend_metadata\":{\"context_window\":24576}},"
				+ "{\"id\":\"gemma-e4b\",\"available\":true,\"backend_metadata\":{\"context_window\":16384}},"
				+ "{\"id\":\"qwen3.5-9b\",\"available\":true}"
				+ "],"
				+ "\"execution_modes\":" + HUB_EXECUTION_MODES_JSON
				+ "}";
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			byte[] body = response.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			Map<String, Object> payload = new HubProfileService().listProfiles();
			List<Map<String, Object>> profiles = (List<Map<String, Object>>) payload.get("data");
			assertEquals(4, profiles.size());
			assertEquals("gemma-4-12b", profiles.get(0).get("id"));
			assertEquals("Gemma 4 12B", profiles.get(0).get("label"));
			assertTrue((Boolean) profiles.get(0).get("default"));
			assertTrue((Boolean) profiles.get(0).get("available"));
			assertTrue((Boolean) profiles.get(0).get("staged"));
			assertTrue((Boolean) profiles.get(0).get("exact_tokenizer"));
			assertFalse((Boolean) profiles.get(0).get("indepth"));
			assertFalse((Boolean) profiles.get(0).get("validation"));
			assertEquals(Arrays.asList("context", "answer", "gate", "resolve_refs", "final_resolve_refs"),
					profiles.get(0).get("stages"));
			assertEquals(16384, profiles.get(0).get("context_window"));
			assertEquals("gemma-4-26b", profiles.get(1).get("id"));
			assertEquals("Gemma 4 26B", profiles.get(1).get("label"));
			assertFalse((Boolean) profiles.get(1).get("default"));
			assertTrue((Boolean) profiles.get(1).get("available"));
			assertFalse((Boolean) profiles.get(1).get("indepth"));
			assertFalse((Boolean) profiles.get(1).get("validation"));
			assertEquals(24576, profiles.get(1).get("context_window"));
			assertEquals("gemma-4-e4b", profiles.get(2).get("id"));
			assertEquals("Gemma 4 E4B (Fast)", profiles.get(2).get("label"));
			assertFalse((Boolean) profiles.get(2).get("default"));
			assertTrue((Boolean) profiles.get(2).get("available"));
			assertFalse((Boolean) profiles.get(2).get("indepth"));
			assertFalse((Boolean) profiles.get(2).get("validation"));
			assertEquals("qwen-3.5-9b", profiles.get(3).get("id"));
			assertEquals("Qwen 3.5 9B", profiles.get(3).get("label"));
			assertFalse((Boolean) profiles.get(3).get("default"));
			assertTrue((Boolean) profiles.get(3).get("available"));
			assertFalse((Boolean) profiles.get(3).get("indepth"));
			assertFalse((Boolean) profiles.get(3).get("validation"));
			assertEquals("gemma-4-12b", new HubProfileService().resolveDefaultProfileId());

			// Custom catalog where the default preset is unavailable: discovery keeps default=true on
			// the configured default preset (never promotes fallback), while runtime default falls back.
			String customPresets = "["
					+ "{\"id\":\"gemma-4-12b\",\"label\":\"Gemma 4 12B\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"preset_id\":\"gemma-4-12b\"}},"
					+ "{\"id\":\"unavailable-default\",\"label\":\"Primary\",\"default\":true,\"model\":\"missing-model\","
					+ "\"execution\":{\"mode\":\"quick\",\"preset_id\":\"unavailable-default\"}}"
					+ "]";
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, customPresets);
			Map<String, Object> fallbackPayload = new HubProfileService().listProfiles();
			List<Map<String, Object>> fallbackProfiles = (List<Map<String, Object>>) fallbackPayload.get("data");
			assertEquals(2, fallbackProfiles.size());
			assertTrue((Boolean) fallbackProfiles.get(0).get("available"));
			assertFalse((Boolean) fallbackProfiles.get(0).get("default"),
					"discovery metadata must not promote fallback presets to default=true");
			assertFalse((Boolean) fallbackProfiles.get(1).get("available"));
			assertTrue((Boolean) fallbackProfiles.get(1).get("default"));
			assertEquals("gemma-4-12b", new HubProfileService().resolveDefaultProfileId());

			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
		}
		finally {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			server.stop(0);
		}
	}

	@SuppressWarnings("unchecked")
	@Test
	public void missingBackingOrVerifierModelMarksAffectedPresetUnavailableWithoutBlockingReadyPresets() throws Exception {
		String response = "{\"object\":\"list\","
				+ "\"data\":[{\"id\":\"gemma-4-12b\",\"available\":true},{\"id\":\"gemma-e4b\",\"available\":true}],"
				+ "\"execution_modes\":" + HUB_EXECUTION_MODES_JSON + "}";
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			byte[] body = response.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			Map<String, Object> payload = new HubProfileService().listProfiles();
			List<Map<String, Object>> profiles = (List<Map<String, Object>>) payload.get("data");
			assertEquals(4, profiles.size());
			assertTrue((Boolean) profiles.get(0).get("available"));
			assertFalse((Boolean) profiles.get(1).get("available"));
			assertTrue(((List<?>) profiles.get(1).get("unavailable_reasons"))
					.contains("model_unavailable:gemma-26b"));
			assertTrue((Boolean) profiles.get(2).get("available"));
			assertFalse((Boolean) profiles.get(3).get("available"));
			assertTrue(((List<?>) profiles.get(3).get("unavailable_reasons"))
					.contains("model_unavailable:qwen3.5-9b"));

			String verifiedPresets = "["
					+ "{\"id\":\"gemma-4-12b\",\"label\":\"Gemma 4 12B\",\"default\":true,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"preset_id\":\"gemma-4-12b\"}},"
					+ "{\"id\":\"verified\",\"label\":\"Verified\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"verified\",\"preset_id\":\"verified\",\"verifier_model\":\"qwen3.5-9b\"}}"
					+ "]";
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, verifiedPresets);
			Map<String, Object> verifiedPayload = new HubProfileService().listProfiles();
			List<Map<String, Object>> verifiedProfiles = (List<Map<String, Object>>) verifiedPayload.get("data");
			assertEquals(2, verifiedProfiles.size());
			assertTrue((Boolean) verifiedProfiles.get(0).get("available"));
			assertFalse((Boolean) verifiedProfiles.get(1).get("available"));
			assertTrue(((List<?>) verifiedProfiles.get(1).get("unavailable_reasons"))
					.contains("verifier_model_unavailable:qwen3.5-9b"));
		}
		finally {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			server.stop(0);
		}
	}

	@SuppressWarnings("unchecked")
	@Test
	public void executionModesArrayResolvesHubAliasesAndMarksUnrunnableModesUnavailable() throws Exception {
		java.util.concurrent.atomic.AtomicReference<String> hubBody = new java.util.concurrent.atomic.AtomicReference<>(
				"{\"object\":\"list\","
						+ "\"data\":[{\"id\":\"gemma-4-12b\",\"available\":true}],"
						+ "\"execution_modes\":" + HUB_EXECUTION_MODES_JSON + "}");
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			byte[] body = hubBody.get().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			String customPresets = "["
					+ "{\"id\":\"unknown-default\",\"label\":\"Retired\",\"default\":true,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"retired_mode\"}},"
					+ "{\"id\":\"fast-alias\",\"label\":\"Fast Checked\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"fast\"}},"
					+ "{\"id\":\"bare-alias\",\"label\":\"Bare Standard\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"bare\"}},"
					+ "{\"id\":\"checked-alias\",\"label\":\"Checked\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"checked\"}},"
					+ "{\"id\":\"verify-alias\",\"label\":\"Verify\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"verify\"}},"
					+ "{\"id\":\"cross-checked-alias\",\"label\":\"Cross Checked\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"cross_checked\"}},"
					+ "{\"id\":\"standard-no-indepth\",\"label\":\"Standard Compact\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"standard\",\"indepth\":false}},"
					+ "{\"id\":\"team-mode\",\"label\":\"Team\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"team\"}},"
					+ "{\"id\":\"bare-eval\",\"label\":\"Bare Eval\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"bare_eval\"}},"
					+ "{\"id\":\"eval-alias\",\"label\":\"Eval Alias\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"eval\"}},"
					+ "{\"id\":\"quick-indepth-invalid\",\"label\":\"Invalid Quick InDepth\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"indepth\":true}}"
					+ "]";
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, customPresets);

			Map<String, Object> payload = new HubProfileService().listProfiles();
			List<Map<String, Object>> profiles = (List<Map<String, Object>>) payload.get("data");
			assertEquals(11, profiles.size());

			assertFalse((Boolean) profiles.get(0).get("available"));
			assertTrue(((List<?>) profiles.get(0).get("unavailable_reasons"))
					.contains("execution_mode_unavailable:retired_mode"));

			assertTrue((Boolean) profiles.get(1).get("available"));
			assertEquals("fast_checked", profiles.get(1).get("mode"));
			assertFalse((Boolean) profiles.get(1).get("indepth"));
			assertTrue((Boolean) profiles.get(1).get("validation"));
			assertTrue((Boolean) profiles.get(1).get("staged"));
			assertEquals(Arrays.asList("context", "answer", "gate", "resolve_refs", "review", "gate",
					"final_resolve_refs", "ground_verdicts"), profiles.get(1).get("stages"));

			assertTrue((Boolean) profiles.get(2).get("available"));
			assertEquals("standard", profiles.get(2).get("mode"));
			assertTrue((Boolean) profiles.get(2).get("indepth"));
			assertFalse((Boolean) profiles.get(2).get("validation"));
			assertTrue((Boolean) profiles.get(2).get("staged"));

			for (int index : new int[] { 3, 4, 5 }) {
				assertTrue((Boolean) profiles.get(index).get("available"));
				assertEquals("verified", profiles.get(index).get("mode"));
				assertTrue((Boolean) profiles.get(index).get("indepth"));
				assertTrue((Boolean) profiles.get(index).get("validation"));
				assertTrue((Boolean) profiles.get(index).get("staged"));
			}

			assertTrue((Boolean) profiles.get(6).get("available"));
			assertFalse((Boolean) profiles.get(6).get("indepth"));
			assertEquals(Arrays.asList("context", "answer", "gate", "resolve_refs", "final_resolve_refs"),
					profiles.get(6).get("stages"));

			assertTrue((Boolean) profiles.get(7).get("available"));
			assertEquals("team", profiles.get(7).get("topology"));
			assertTrue((Boolean) profiles.get(7).get("validation"));
			assertTrue((Boolean) profiles.get(7).get("indepth"));

			assertFalse((Boolean) profiles.get(8).get("available"));
			assertTrue(((List<?>) profiles.get(8).get("unavailable_reasons"))
					.contains("execution_mode_unavailable:bare_eval"));

			assertFalse((Boolean) profiles.get(9).get("available"));
			assertTrue(((List<?>) profiles.get(9).get("unavailable_reasons"))
					.contains("execution_mode_unavailable:eval"));

			assertFalse((Boolean) profiles.get(10).get("available"));
			assertTrue(((List<?>) profiles.get(10).get("unavailable_reasons"))
					.contains("execution_mode_unavailable:quick"));

			assertEquals("fast-alias", new HubProfileService().resolveDefaultProfileId());

			hubBody.set("{\"object\":\"list\",\"data\":[],\"execution_modes\":{}}");
			org.openmrs.api.APIException invalidModes = assertThrows(org.openmrs.api.APIException.class,
					() -> new HubProfileService().listProfiles());
			assertTrue(invalidModes.getMessage().contains("execution_modes"), invalidModes.getMessage());
		}
		finally {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			server.stop(0);
		}
	}

	@SuppressWarnings("unchecked")
	@Test
	public void secondaryRoleModelsVisibilityAndDiscoveryFieldsFollowHubExecutionPlan() throws Exception {
		String response = "{\"object\":\"list\","
				+ "\"data\":["
				+ "{\"id\":\"gemma-4-12b\",\"available\":true,\"backend_metadata\":{\"context_window\":16384}},"
				+ "{\"id\":\"qwen3.5-9b\",\"available\":false},"
				+ "{\"id\":\"unflagged-model\"}"
				+ "],"
				+ "\"execution_modes\":" + HUB_EXECUTION_MODES_JSON + ","
				+ "\"backend\":{\"endpoint\":\"http://internal-router:11434/v1\",\"models_endpoint\":\"http://internal-router:11434/v1/models\"}"
				+ "}";
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			byte[] body = response.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			String customPresets = "["
					+ "{\"id\":\"bare-eval-default\",\"default\":true,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"bare_eval\"}},"
					+ "{\"id\":\"team-missing-expert\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"team\",\"orchestrator_model\":\"missing-orchestrator\",\"specialist_model\":\"missing-expert\"}},"
					+ "{\"id\":\"agree-unready-second\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"agree\",\"second_model\":\"qwen3.5-9b\"}},"
					+ "{\"id\":\"verified-roles-missing-grounding\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"verified\",\"roles\":{\"review\":\"gemma-4-12b\",\"grounding\":\"missing-grounding\"}}},"
					+ "{\"id\":\"standard-missing-indepth\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"standard\",\"indepth_model\":\"missing-indepth\"}},"
					+ "{\"id\":\"unflagged-primary\",\"default\":false,\"model\":\"unflagged-model\","
					+ "\"execution\":{\"mode\":\"quick\"}},"
					+ "{\"id\":\"non-exact-tokenizer\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"exact_tokenizer\":false}},"
					+ "{\"id\":\"temporal-warn\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"checks\":{\"temporal\":\"warn\"}}},"
					+ "{\"id\":\"small-context-budget\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"context_window\":4096}},"
					+ "{\"id\":\"missing-top-level-model\",\"default\":false,\"model\":\"missing-top-level\","
					+ "\"execution\":{\"mode\":\"quick\",\"roles\":{\"answer\":\"gemma-4-12b\"}}},"
					+ "{\"id\":\"missing-roles-answer\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"roles\":{\"answer\":\"missing-answer\"}}},"
					+ "{\"id\":\"quick-missing-indepth\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"quick\",\"indepth_model\":\"missing-indepth\"}},"
					+ "{\"id\":\"standard-compact-ready\",\"default\":false,\"model\":\"gemma-4-12b\","
					+ "\"execution\":{\"mode\":\"standard\",\"indepth\":false,\"context_window\":32768}}"
					+ "]";
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, customPresets);

			Map<String, Object> payload = new HubProfileService().listProfiles();
			assertFalse(payload.containsKey("backend"), "internal router URLs must not be relayed on /models");
			List<Map<String, Object>> profiles = (List<Map<String, Object>>) payload.get("data");
			assertEquals(13, profiles.size());

			assertEquals("evaluation", profiles.get(0).get("visibility"));
			assertFalse((Boolean) profiles.get(0).get("staged"));
			assertFalse((Boolean) profiles.get(0).get("available"));

			assertFalse((Boolean) profiles.get(1).get("available"));
			List<?> teamReasons = (List<?>) profiles.get(1).get("unavailable_reasons");
			assertTrue(teamReasons.contains("orchestrator_model_unavailable:missing-orchestrator"), teamReasons.toString());
			assertTrue(teamReasons.contains("expert_model_unavailable:missing-expert"), teamReasons.toString());
			assertEquals(Arrays.asList("gemma-4-12b", "missing-orchestrator", "missing-expert"),
					profiles.get(1).get("required_models"));

			assertFalse((Boolean) profiles.get(2).get("available"));
			assertFalse((Boolean) profiles.get(2).get("validation"));
			assertTrue(((List<?>) profiles.get(2).get("unavailable_reasons"))
					.contains("second_model_unavailable:qwen3.5-9b"));
			assertEquals(Arrays.asList("gemma-4-12b", "qwen3.5-9b"), profiles.get(2).get("required_models"));

			assertFalse((Boolean) profiles.get(3).get("available"));
			assertTrue(((List<?>) profiles.get(3).get("unavailable_reasons"))
					.contains("grounding_model_unavailable:missing-grounding"));
			assertEquals(Arrays.asList("gemma-4-12b", "missing-grounding"), profiles.get(3).get("required_models"));

			assertFalse((Boolean) profiles.get(4).get("available"));
			assertTrue(((List<?>) profiles.get(4).get("unavailable_reasons"))
					.contains("indepth_model_unavailable:missing-indepth"));
			assertEquals(Arrays.asList("gemma-4-12b", "missing-indepth"), profiles.get(4).get("required_models"));

			assertFalse((Boolean) profiles.get(5).get("available"));
			assertTrue(((List<?>) profiles.get(5).get("unavailable_reasons"))
					.contains("model_unavailable:unflagged-model"));

			assertFalse((Boolean) profiles.get(6).get("available"));
			assertFalse((Boolean) profiles.get(6).get("exact_tokenizer"));
			assertTrue(((List<?>) profiles.get(6).get("unavailable_reasons"))
					.contains("invalid_execution_spec:non-exact-tokenizer"));

			assertFalse((Boolean) profiles.get(7).get("available"));
			assertTrue(((List<?>) profiles.get(7).get("unavailable_reasons"))
					.contains("invalid_execution_spec:temporal-warn"));

			assertFalse((Boolean) profiles.get(8).get("available"));
			assertTrue(((List<?>) profiles.get(8).get("unavailable_reasons"))
					.contains("invalid_execution_spec:small-context-budget"));

			assertFalse((Boolean) profiles.get(9).get("available"));
			assertTrue(((List<?>) profiles.get(9).get("unavailable_reasons"))
					.contains("model_unavailable:missing-top-level"));
			assertEquals(Arrays.asList("missing-top-level", "gemma-4-12b"), profiles.get(9).get("required_models"));

			assertFalse((Boolean) profiles.get(10).get("available"));
			assertTrue(((List<?>) profiles.get(10).get("unavailable_reasons"))
					.contains("model_unavailable:missing-answer"));
			assertEquals(Arrays.asList("gemma-4-12b", "missing-answer"), profiles.get(10).get("required_models"));

			assertFalse((Boolean) profiles.get(11).get("available"));
			assertTrue(((List<?>) profiles.get(11).get("unavailable_reasons"))
					.contains("indepth_model_unavailable:missing-indepth"));
			assertEquals(Arrays.asList("gemma-4-12b", "missing-indepth"), profiles.get(11).get("required_models"));

			assertTrue((Boolean) profiles.get(12).get("available"));
			assertTrue((Boolean) profiles.get(12).get("staged"));
			assertTrue((Boolean) profiles.get(12).get("exact_tokenizer"));
			assertEquals(Integer.valueOf(32768), profiles.get(12).get("context_window"));
			assertEquals(Arrays.asList("gemma-4-12b"), profiles.get(12).get("required_models"));

			assertEquals("standard-compact-ready", new HubProfileService().resolveDefaultProfileId());
		}
		finally {
			Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_PRESETS, "");
			server.stop(0);
		}
	}

	@Test
	public void profileDiscoveryGivesUpOnABodyTheHubNeverFinishes() throws Exception {
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			// Headers now, the body never: the request timeout no longer applies past this point.
			exchange.sendResponseHeaders(200, 4096);
			try {
				release.await(30, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			HubProfileService service = new HubProfileService();
			service.bodyDeadline = java.time.Duration.ofSeconds(1);
			long start = System.nanoTime();
			org.openmrs.api.APIException failure = assertThrows(org.openmrs.api.APIException.class, service::listProfiles);
			assertTrue(failure.getMessage().contains("timed out"), failure.getMessage());
			assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10,
					"the caller is released at the deadline, not when the Hub finishes");
		}
		finally {
			release.countDown();
			server.stop(0);
		}
	}

	@Test
	public void profileDiscoveryRejectsAnOversizedBody() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			exchange.sendResponseHeaders(200, 0);
			try (OutputStream output = exchange.getResponseBody()) {
				byte[] padding = new byte[8192];
				java.util.Arrays.fill(padding, (byte) ' ');
				for (int i = 0; i < 1024; i++) output.write(padding);
				output.write("{\"data\":[]}".getBytes(StandardCharsets.UTF_8));
			} catch (java.io.IOException expectedAfterClientCloses) {
				// The client should close before the full oversized response is written.
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			org.openmrs.api.APIException failure = assertThrows(org.openmrs.api.APIException.class,
					() -> new HubProfileService().listProfiles());
			assertTrue(failure.getMessage().contains("ceiling"));
		} finally {
			server.stop(0);
		}
	}

	/** A parser quotes what it could not parse, and the REST layer logs this message, so a body that
	 *  is not JSON is reported by type and never by the Hub's own words (ADR Decision 102). */
	@Test
	public void profileDiscoveryDoesNotRepeatAnUnparseableBodyInItsMessage() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/v1/models", exchange -> {
			byte[] body = "Metformin_500_mg_BID".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		try {
			Context.getAdministrationService().setGlobalProperty(
					ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
					"http://localhost:" + server.getAddress().getPort() + "/v1/chat/completions");
			org.openmrs.api.APIException failure = assertThrows(org.openmrs.api.APIException.class,
					() -> new HubProfileService().listProfiles());
			assertFalse(failure.getMessage().contains("Metformin"), failure.getMessage());
			assertTrue(failure.getMessage().contains("not JSON"), failure.getMessage());
		} finally {
			server.stop(0);
		}
	}

	/** A refused connection carries no message on Java 17 and 21, so the failure names its type. */
	@Test
	public void aRefusedConnectionIsReportedByItsType() throws Exception {
		int closedPort;
		try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
			closedPort = probe.getLocalPort();
		}
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_HUB_ENDPOINT_URL,
				"http://localhost:" + closedPort + "/v1/chat/completions");
		org.openmrs.api.APIException failure = assertThrows(org.openmrs.api.APIException.class,
				() -> new HubProfileService().listProfiles());
		assertTrue(failure.getMessage().contains("ConnectException"), failure.getMessage());
	}

}
