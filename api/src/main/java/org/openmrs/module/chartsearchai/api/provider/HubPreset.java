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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One client-owned clinician preset mapping an OpenMRS preset id to a {@code med-agent-hub}
 * backing model and structured execution spec.
 */
public final class HubPreset {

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
		Map<String, Object> primaryMeta = backingModelsById.get(model);
		if (primaryMeta == null || Boolean.FALSE.equals(primaryMeta.get("available"))) {
			unavailableReasons.add("model_unavailable:" + model);
		}
		String verifierModel = getVerifierModel();
		if (verifierModel != null) {
			Map<String, Object> verifierMeta = backingModelsById.get(verifierModel);
			if (verifierMeta == null || Boolean.FALSE.equals(verifierMeta.get("available"))) {
				unavailableReasons.add("verifier_model_unavailable:" + verifierModel);
			}
		}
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
		if (!isRunnableProductMode(executionModes, modeMeta, mode, explicitIndepth, indepth, defaultIndepth)) {
			unavailableReasons.add("execution_mode_unavailable:" + rawMode);
		}

		List<String> stages = stagesForMode(rawModeStages, indepth);
		boolean validation = rawModeStages != null
				? (verifierModel != null || stages.contains("review")
						|| stages.contains("ground_verdicts") || stages.contains("agree"))
				: (verifierModel != null || "fast_checked".equals(mode) || "verified".equals(mode)
						|| "agree".equals(mode) || "team".equals(mode));
		List<String> requiredModels = new ArrayList<>();
		requiredModels.add(model);
		if (verifierModel != null && !verifierModel.equals(model)) {
			requiredModels.add(verifierModel);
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
		entry.put("visibility", "product");
		entry.put("selection_priority", selectionPriority);
		entry.put("topology", topologyForMode(modeMeta, mode));
		entry.put("staged", indepth || validation || stages.contains("gather"));
		entry.put("validation", validation);
		entry.put("indepth", indepth);
		entry.put("temporal_enforcement", temporalEnforcement());
		entry.put("stages", stages);
		entry.put("required_models", Collections.unmodifiableList(requiredModels));
		entry.put("context_window", contextWindow(primaryMeta));
		entry.put("exact_tokenizer", Boolean.FALSE);
		entry.put("unavailable_reasons", Collections.unmodifiableList(unavailableReasons));
		return Collections.unmodifiableMap(entry);
	}

	private static boolean isRunnableProductMode(Map<String, Object> executionModes, Map<?, ?> modeMeta,
			String canonicalMode, Object explicitIndepth, boolean indepth, boolean defaultIndepth) {
		if (executionModes != null && modeMeta == null) {
			return false;
		}
		if (modeMeta != null && modeMeta.get("output_mode") instanceof String
				&& !"product".equalsIgnoreCase(((String) modeMeta.get("output_mode")).trim())) {
			return false;
		}
		if (modeMeta == null && "bare_eval".equals(canonicalMode)) {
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
			Object value = backendMeta.get(key);
			if (value instanceof Number) {
				return ((Number) value).intValue();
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
