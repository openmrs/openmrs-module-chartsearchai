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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One client-owned clinician preset mapping an OpenMRS preset id to a {@code med-agent-hub}
 * backing model and structured execution spec.
 */
public final class HubPreset {

	private static final int DEFAULT_SPEC_CONTEXT_WINDOW = 49152;

	private static final int DEFAULT_RESERVED_OUTPUT_TOKENS = 4096;

	private static final Set<String> ALLOWED_EXECUTION_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
			"mode", "verifier_model", "second_model", "orchestrator_model", "expert_model", "specialist_model",
			"grounding_model", "indepth_model", "indepth", "checks", "knobs", "context_window",
			"reserved_output_tokens", "exact_tokenizer", "supplemental_sources", "preset_id", "roles")));

	private static final Set<String> ALLOWED_ROLE_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
			"answer", "review", "grounding", "second", "orchestrator", "expert", "specialist", "indepth")));

	private static final Set<String> ALLOWED_CHECK_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
			"temporal", "temporal_render", "grounding", "confidence", "drug_safety", "review_action",
			"review_prompt", "answer_contract")));

	private static final List<String> ROLE_MODEL_SPEC_KEYS = Collections.unmodifiableList(Arrays.asList(
			"verifier_model", "second_model", "orchestrator_model", "expert_model", "specialist_model",
			"grounding_model", "indepth_model"));

	private static final Map<String, String> MODE_ALIASES;
	static {
		Map<String, String> aliases = new LinkedHashMap<>();
		aliases.put("fast", "fast_checked");
		aliases.put("bare", "standard");
		aliases.put("checked", "verified");
		aliases.put("verify", "verified");
		aliases.put("cross_checked", "verified");
		aliases.put("eval", "bare_eval");
		MODE_ALIASES = Collections.unmodifiableMap(aliases);
	}

	private final String id;

	private final String label;

	private final String description;

	private final boolean defaultPreset;

	private final String model;

	private final Map<String, Object> execution;

	public HubPreset(String id, String label, String description, boolean defaultPreset, String model,
			Map<String, Object> execution) {
		if (id == null || id.trim().isEmpty()) {
			throw new IllegalArgumentException("Hub preset id must be non-empty");
		}
		if (model == null || model.trim().isEmpty()) {
			throw new IllegalArgumentException("Hub preset model must be non-empty");
		}
		if (execution == null) {
			throw new IllegalArgumentException("Hub preset execution must be non-null");
		}
		Object modeObj = execution.get("mode");
		if (!(modeObj instanceof String) || ((String) modeObj).trim().isEmpty()) {
			throw new IllegalArgumentException("Hub preset execution.mode must be non-empty");
		}
		this.id = id.trim();
		this.label = (label == null || label.trim().isEmpty()) ? this.id : label.trim();
		this.description = description == null ? "" : description.trim();
		this.defaultPreset = defaultPreset;
		this.model = model.trim();
		this.execution = Collections.unmodifiableMap(copyMap(execution));
	}

	public String getId() {
		return id;
	}

	public String getLabel() {
		return label;
	}

	public String getDescription() {
		return description;
	}

	public boolean isDefaultPreset() {
		return defaultPreset;
	}

	public String getModel() {
		return model;
	}

	public Map<String, Object> getExecution() {
		return execution;
	}

	public String getMode() {
		return ((String) execution.get("mode")).trim();
	}

	public static String canonicalMode(String mode) {
		if (mode == null) {
			return "";
		}
		String normalized = mode.trim().toLowerCase(Locale.ROOT);
		return MODE_ALIASES.getOrDefault(normalized, normalized);
	}

	public String getVerifierModel() {
		Object verifier = execution.get("verifier_model");
		if (verifier instanceof String && !((String) verifier).trim().isEmpty()) {
			return ((String) verifier).trim();
		}
		return null;
	}

	public Map<String, Object> toDiscoveryEntry(int selectionPriority,
			Map<String, Map<String, Object>> backingModelsById, Map<String, Object> executionModes) {
		List<String> unavailableReasons = new ArrayList<>();
		List<String> requiredModels = new ArrayList<>();
		Map<?, ?> roles = execution.get("roles") instanceof Map
				? (Map<?, ?>) execution.get("roles")
				: Collections.emptyMap();
		if (!isBackingModelAvailable(backingModelsById, model)) {
			unavailableReasons.add("model_unavailable:" + model);
		}
		addUnique(requiredModels, model);
		String answerModel = firstNonBlank(roleModel(roles, "answer"), model);
		if (!answerModel.equals(model)) {
			addUnique(requiredModels, answerModel);
			if (!isBackingModelAvailable(backingModelsById, answerModel)) {
				unavailableReasons.add("model_unavailable:" + answerModel);
			}
		}
		Map<String, Object> primaryMeta = backingModelsById.get(answerModel);

		String rawMode = getMode();
		String mode = canonicalMode(rawMode);
		Map<?, ?> modeMeta = executionModes != null && executionModes.get(mode) instanceof Map
				? (Map<?, ?>) executionModes.get(mode)
				: null;
		List<String> rawModeStages = modeStages(modeMeta);
		boolean defaultIndepth = rawModeStages != null
				? rawModeStages.contains("indepth")
				: (!"quick".equals(mode) && !"fast_checked".equals(mode) && !"bare_eval".equals(mode));
		Object explicitIndepth = execution.get("indepth");
		boolean indepth = explicitIndepth instanceof Boolean ? (Boolean) explicitIndepth : defaultIndepth;
		String outputMode = modeMeta != null && modeMeta.get("output_mode") instanceof String
				? ((String) modeMeta.get("output_mode")).trim()
				: ("bare_eval".equals(mode) ? "bare" : "product");
		boolean productOutput = "product".equalsIgnoreCase(outputMode);
		if (!isRunnableProductMode(executionModes, modeMeta, productOutput, mode, explicitIndepth, indepth,
				defaultIndepth)) {
			unavailableReasons.add("execution_mode_unavailable:" + rawMode);
		}

		List<String> stages = stagesForMode(rawModeStages, indepth);
		String verifierModel = getVerifierModel();
		boolean hasReviewStage = rawModeStages != null
				? stages.contains("review")
				: ("fast_checked".equals(mode) || "verified".equals(mode) || "team".equals(mode));
		if (hasReviewStage || verifierModel != null || roleModel(roles, "review") != null) {
			String reviewModel = firstNonBlank(verifierModel, roleModel(roles, "review"), answerModel);
			checkRoleModel(reviewModel, answerModel, "verifier_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
		}
		boolean hasGroundingStage = rawModeStages != null
				? stages.contains("ground_verdicts")
				: ("fast_checked".equals(mode) || "verified".equals(mode) || "team".equals(mode));
		if (hasGroundingStage) {
			String groundingModel = firstNonBlank(executionString("grounding_model"),
					roleModel(roles, "grounding"), answerModel);
			checkRoleModel(groundingModel, answerModel, "grounding_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
		}
		boolean hasAgreeStage = rawModeStages != null ? stages.contains("agree") : "agree".equals(mode);
		if (hasAgreeStage) {
			String secondModel = firstNonBlank(executionString("second_model"),
					roleModel(roles, "second"), answerModel);
			checkRoleModel(secondModel, answerModel, "second_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
		}
		boolean hasGatherStage = rawModeStages != null ? stages.contains("gather") : "team".equals(mode);
		if (hasGatherStage) {
			String orchestratorModel = firstNonBlank(executionString("orchestrator_model"),
					roleModel(roles, "orchestrator"), answerModel);
			checkRoleModel(orchestratorModel, answerModel, "orchestrator_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
			String expertModel = firstNonBlank(executionString("expert_model"),
					executionString("specialist_model"), roleModel(roles, "expert"),
					roleModel(roles, "specialist"), answerModel);
			checkRoleModel(expertModel, answerModel, "expert_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
		}
		if (stages.contains("indepth") || executionString("indepth_model") != null
				|| roleModel(roles, "indepth") != null) {
			String indepthModel = firstNonBlank(executionString("indepth_model"),
					roleModel(roles, "indepth"), answerModel);
			checkRoleModel(indepthModel, answerModel, "indepth_model_unavailable:", backingModelsById,
					unavailableReasons, requiredModels);
		}

		boolean validation = verifierModel != null || hasReviewStage;
		Integer specContextWindow = positiveIntegerOrNull(execution.get("context_window"));
		Integer resolvedContextWindow = specContextWindow != null ? specContextWindow : contextWindow(primaryMeta);
		Object rawExactTokenizer = execution.get("exact_tokenizer");
		Boolean exactTokenizer = rawExactTokenizer instanceof Boolean ? (Boolean) rawExactTokenizer : Boolean.TRUE;
		if (!isValidExecutionSpec(productOutput, hasReviewStage, hasGroundingStage, resolvedContextWindow)) {
			unavailableReasons.add("invalid_execution_spec:" + id);
		}

		Map<String, Object> entry = new LinkedHashMap<>();
		entry.put("id", id);
		entry.put("label", label);
		entry.put("description", description);
		entry.put("model", model);
		entry.put("mode", mode);
		entry.put("execution", execution);
		entry.put("available", unavailableReasons.isEmpty());
		entry.put("default", defaultPreset);
		entry.put("visibility", productOutput ? "product" : "evaluation");
		entry.put("selection_priority", selectionPriority);
		entry.put("topology", topologyForMode(modeMeta, mode));
		entry.put("staged", productOutput);
		entry.put("validation", validation);
		entry.put("indepth", indepth);
		entry.put("temporal_enforcement", temporalEnforcement());
		entry.put("stages", stages);
		entry.put("required_models", Collections.unmodifiableList(requiredModels));
		entry.put("context_window", resolvedContextWindow);
		entry.put("exact_tokenizer", exactTokenizer);
		entry.put("unavailable_reasons", Collections.unmodifiableList(unavailableReasons));
		return Collections.unmodifiableMap(entry);
	}

	private String executionString(String key) {
		Object value = execution.get(key);
		if (value instanceof String && !((String) value).trim().isEmpty()) {
			return ((String) value).trim();
		}
		return null;
	}

	private static String roleModel(Map<?, ?> roles, String key) {
		Object value = roles.get(key);
		if (value instanceof String && !((String) value).trim().isEmpty()) {
			return ((String) value).trim();
		}
		return null;
	}

	private static String firstNonBlank(String... candidates) {
		for (String candidate : candidates) {
			if (candidate != null && !candidate.trim().isEmpty()) {
				return candidate.trim();
			}
		}
		return null;
	}

	private static boolean isBackingModelAvailable(Map<String, Map<String, Object>> backingModelsById,
			String modelId) {
		Map<String, Object> meta = backingModelsById.get(modelId);
		return meta != null && Boolean.TRUE.equals(meta.get("available"));
	}

	private static void addUnique(List<String> items, String value) {
		if (value != null && !items.contains(value)) {
			items.add(value);
		}
	}

	private static void checkRoleModel(String roleModel, String answerModel, String unavailablePrefix,
			Map<String, Map<String, Object>> backingModelsById, List<String> unavailableReasons,
			List<String> requiredModels) {
		addUnique(requiredModels, roleModel);
		if (!roleModel.equals(answerModel) && !isBackingModelAvailable(backingModelsById, roleModel)) {
			unavailableReasons.add(unavailablePrefix + roleModel);
		}
	}

	private static boolean isRunnableProductMode(Map<String, Object> executionModes, Map<?, ?> modeMeta,
			boolean productOutput, String canonicalMode, Object explicitIndepth, boolean indepth,
			boolean defaultIndepth) {
		if (executionModes != null && modeMeta == null) {
			return false;
		}
		if (!productOutput) {
			return false;
		}
		if (explicitIndepth instanceof Boolean && indepth != defaultIndepth) {
			if (modeMeta != null && Boolean.FALSE.equals(modeMeta.get("supports_indepth_toggle"))) {
				return false;
			}
			if (modeMeta == null && ("quick".equals(canonicalMode) || "fast_checked".equals(canonicalMode))) {
				return false;
			}
		}
		return true;
	}

	private static String topologyForMode(Map<?, ?> modeMeta, String canonicalMode) {
		if (modeMeta != null && modeMeta.get("topology") instanceof String
				&& !((String) modeMeta.get("topology")).trim().isEmpty()) {
			return ((String) modeMeta.get("topology")).trim();
		}
		return "team".equals(canonicalMode) ? "team" : "single";
	}

	private String temporalEnforcement() {
		Object checksObj = execution.get("checks");
		if (checksObj instanceof Map) {
			Object temporal = ((Map<?, ?>) checksObj).get("temporal");
			if (temporal instanceof String && !((String) temporal).trim().isEmpty()) {
				return ((String) temporal).trim();
			}
		}
		return "enforce";
	}

	private static List<String> modeStages(Map<?, ?> modeMeta) {
		if (modeMeta == null || !(modeMeta.get("stages") instanceof List)) {
			return null;
		}
		List<String> stages = new ArrayList<>();
		for (Object stage : (List<?>) modeMeta.get("stages")) {
			if (stage instanceof String && !((String) stage).trim().isEmpty()) {
				stages.add(((String) stage).trim());
			}
		}
		return stages.isEmpty() ? null : Collections.unmodifiableList(stages);
	}

	private static List<String> stagesForMode(List<String> rawModeStages, boolean indepth) {
		if (rawModeStages != null) {
			List<String> filtered = new ArrayList<>(rawModeStages.size());
			for (String stage : rawModeStages) {
				if (indepth || (!"indepth".equals(stage) && !"indepth_gate".equals(stage))) {
					filtered.add(stage);
				}
			}
			if (!filtered.isEmpty()) {
				return Collections.unmodifiableList(filtered);
			}
		}
		return indepth ? Collections.unmodifiableList(Arrays.asList("answer", "indepth"))
				: Collections.singletonList("answer");
	}

	private boolean isValidExecutionSpec(boolean productOutput, boolean hasReviewStage, boolean hasGroundingStage,
			Integer resolvedContextWindow) {
		if (!ALLOWED_EXECUTION_KEYS.containsAll(execution.keySet())) {
			return false;
		}
		Object rawIndepth = execution.get("indepth");
		if (rawIndepth != null && !(rawIndepth instanceof Boolean)) {
			return false;
		}
		for (String key : ROLE_MODEL_SPEC_KEYS) {
			Object value = execution.get(key);
			if (value != null && !isNonBlankString(value)) {
				return false;
			}
		}
		Object rawRoles = execution.get("roles");
		if (rawRoles != null) {
			if (!(rawRoles instanceof Map)) {
				return false;
			}
			for (Map.Entry<?, ?> roleEntry : ((Map<?, ?>) rawRoles).entrySet()) {
				if (!(roleEntry.getKey() instanceof String)
						|| !ALLOWED_ROLE_KEYS.contains(((String) roleEntry.getKey()).trim())) {
					return false;
				}
				if (roleEntry.getValue() != null && !isNonBlankString(roleEntry.getValue())) {
					return false;
				}
			}
		}
		Object rawKnobs = execution.get("knobs");
		if (rawKnobs != null) {
			if (!(rawKnobs instanceof Map)) {
				return false;
			}
			for (Object roleKnobs : ((Map<?, ?>) rawKnobs).values()) {
				if (!(roleKnobs instanceof Map)) {
					return false;
				}
			}
		}
		Object rawSupplemental = execution.get("supplemental_sources");
		if (rawSupplemental != null) {
			if (rawSupplemental instanceof String) {
				if (!isNonBlankString(rawSupplemental)) {
					return false;
				}
			} else if (rawSupplemental instanceof List) {
				Set<String> seen = new HashSet<>();
				for (Object item : (List<?>) rawSupplemental) {
					if (!isNonBlankString(item) || !seen.add(((String) item).trim())) {
						return false;
					}
				}
			} else {
				return false;
			}
		}
		Integer specContext = execution.get("context_window") == null
				? Integer.valueOf(DEFAULT_SPEC_CONTEXT_WINDOW)
				: positiveIntegerOrNull(execution.get("context_window"));
		Integer specReserved = execution.get("reserved_output_tokens") == null
				? Integer.valueOf(DEFAULT_RESERVED_OUTPUT_TOKENS)
				: positiveIntegerOrNull(execution.get("reserved_output_tokens"));
		if (specContext == null || specReserved == null) {
			return false;
		}
		int effectiveContext = resolvedContextWindow != null ? resolvedContextWindow.intValue() : specContext.intValue();
		if (specContext.intValue() <= specReserved.intValue() || effectiveContext <= specReserved.intValue()) {
			return false;
		}
		Object rawExactTokenizer = execution.get("exact_tokenizer");
		if (rawExactTokenizer != null && !(rawExactTokenizer instanceof Boolean)) {
			return false;
		}
		if (productOutput && Boolean.FALSE.equals(rawExactTokenizer)) {
			return false;
		}
		Object rawChecks = execution.get("checks");
		Map<?, ?> checks = Collections.emptyMap();
		if (rawChecks != null) {
			if (!(rawChecks instanceof Map)) {
				return false;
			}
			checks = (Map<?, ?>) rawChecks;
			for (Object checkKey : checks.keySet()) {
				if (!(checkKey instanceof String) || !ALLOWED_CHECK_KEYS.contains(checkKey)) {
					return false;
				}
			}
		}
		String temporalRender = checkChoice(checks, "temporal_render", "compact");
		if (temporalRender == null || (!"full".equals(temporalRender) && !"compact".equals(temporalRender))) {
			return false;
		}
		if (checks.containsKey("drug_safety") && !(checks.get("drug_safety") instanceof Boolean)) {
			return false;
		}
		if (productOutput || checks.containsKey("confidence")) {
			String confidence = checkChoice(checks, "confidence", "findings");
			if (confidence == null || (!"levels".equals(confidence) && !"findings".equals(confidence))) {
				return false;
			}
		}
		if (checks.get("review_prompt") != null && !isNonBlankString(checks.get("review_prompt"))) {
			return false;
		}
		boolean hasReviewOrGrounding = hasReviewStage || hasGroundingStage;
		if (!hasReviewOrGrounding) {
			if (checks.get("grounding") != null && !"off".equals(checkChoice(checks, "grounding", ""))) {
				return false;
			}
		} else {
			String grounding = checkChoice(checks, "grounding", "separate");
			if (grounding == null
					|| (!"separate".equals(grounding) && !"folded".equals(grounding) && !"off".equals(grounding))) {
				return false;
			}
			if ("folded".equals(grounding) && !hasReviewStage) {
				return false;
			}
		}
		String temporal = checkChoice(checks, "temporal", productOutput ? "enforce" : "off");
		if (temporal == null
				|| (!"off".equals(temporal) && !"warn".equals(temporal) && !"enforce".equals(temporal))) {
			return false;
		}
		if (productOutput && !"enforce".equals(temporal)) {
			return false;
		}
		String answerContract = checkChoice(checks, "answer_contract", "chart_answer");
		if (answerContract == null
				|| (!"caller".equals(answerContract) && !"chart_answer".equals(answerContract))) {
			return false;
		}
		if (productOutput && !"chart_answer".equals(answerContract)) {
			return false;
		}
		if (productOutput && hasReviewOrGrounding) {
			String reviewAction = checkChoice(checks, "review_action", "label");
			if (!"label".equals(reviewAction)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isNonBlankString(Object value) {
		return value instanceof String && !((String) value).trim().isEmpty();
	}

	private static Integer positiveIntegerOrNull(Object value) {
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
			long parsed = ((Number) value).longValue();
			if (parsed > 0 && parsed <= Integer.MAX_VALUE) {
				return Integer.valueOf((int) parsed);
			}
		}
		return null;
	}

	private static String checkChoice(Map<?, ?> checks, String key, String defaultValue) {
		Object value = checks.get(key);
		if (value == null) {
			return defaultValue;
		}
		if (!(value instanceof String)) {
			return null;
		}
		String trimmed = ((String) value).trim();
		return trimmed.isEmpty() ? defaultValue : trimmed.toLowerCase(Locale.ROOT);
	}

	private static Integer contextWindow(Map<String, Object> primaryMeta) {
		if (primaryMeta == null) {
			return null;
		}
		Object backendMetaObj = primaryMeta.get("backend_metadata");
		if (!(backendMetaObj instanceof Map)) {
			return null;
		}
		Map<?, ?> backendMeta = (Map<?, ?>) backendMetaObj;
		for (String key : Arrays.asList("context_window", "n_ctx", "max_model_len")) {
			Integer parsed = positiveIntegerOrNull(backendMeta.get(key));
			if (parsed != null) {
				return parsed;
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> copyMap(Map<String, Object> source) {
		Map<String, Object> copy = new LinkedHashMap<>();
		for (Map.Entry<String, Object> entry : source.entrySet()) {
			Object val = entry.getValue();
			if (val instanceof Map) {
				copy.put(entry.getKey(), Collections.unmodifiableMap(copyMap((Map<String, Object>) val)));
			} else if (val instanceof List) {
				copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<>((List<Object>) val)));
			} else {
				copy.put(entry.getKey(), val);
			}
		}
		return copy;
	}
}
