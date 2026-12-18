/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.web.rest;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.openmrs.Patient;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.reference.DateFormatUtil;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.api.ChartSearchService;
import org.openmrs.module.chartsearchai.api.ChartTooLargeException;
import org.openmrs.module.chartsearchai.api.InsufficientContextException;
import org.openmrs.module.chartsearchai.api.IncompleteChartException;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ActiveOrderClaims;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.api.ChartSearchService.FindingCitationExtent;
import org.openmrs.module.chartsearchai.api.ChartSearchService.OrderStopDate;
import org.openmrs.module.chartsearchai.api.ChartSearchService.RecordReference;
import org.openmrs.module.chartsearchai.api.ChartSearchService.UnstatedDosingCeiling;
import org.openmrs.module.chartsearchai.api.ChartSearchService.UnstatedFindingSeverity;
import org.openmrs.module.chartsearchai.api.AuditLogService;
import org.openmrs.module.chartsearchai.api.PatientAccessCheck;
import org.openmrs.module.chartsearchai.api.impl.HostDiagnostics;
import org.openmrs.module.chartsearchai.api.impl.LocalLlmEngine;
import org.openmrs.module.chartsearchai.api.conversation.ConversationService;
import org.openmrs.module.chartsearchai.api.conversation.PriorClinicalTurn;
import org.openmrs.module.chartsearchai.api.conversation.impl.ConversationServiceImpl;
import org.openmrs.module.chartsearchai.api.impl.PrewarmBootstrapService;
import org.openmrs.module.chartsearchai.api.impl.PrewarmStatus;
import org.openmrs.module.chartsearchai.api.impl.WarmupExecutor;
import org.openmrs.module.chartsearchai.api.provider.AccountContext;
import org.openmrs.module.chartsearchai.api.provider.AnswerEnvelope;
import org.openmrs.module.chartsearchai.api.provider.ClinicalAnswerProvider;
import org.openmrs.module.chartsearchai.api.provider.ClinicalAnswerProviderRegistry;
import org.openmrs.module.chartsearchai.api.provider.HubClinicalAnswerProvider;
import org.openmrs.module.chartsearchai.api.provider.ProviderCapability;
import org.openmrs.module.chartsearchai.api.provider.ProviderDescriptor;
import org.openmrs.module.chartsearchai.api.provider.ProviderMode;
import org.openmrs.module.chartsearchai.api.provider.ProviderUnavailableException;
import org.openmrs.module.chartsearchai.api.provider.TurnEvent;
import org.openmrs.module.chartsearchai.api.provider.TurnEventType;
import org.openmrs.module.chartsearchai.api.provider.TurnCancellation;
import org.openmrs.module.chartsearchai.api.provider.TurnPreemptionRegistry;
import org.openmrs.module.chartsearchai.api.provider.TurnRequest;
import org.openmrs.module.chartsearchai.api.provider.TurnResult;
import org.openmrs.module.chartsearchai.model.ChartSearchAuditLog;
import org.openmrs.module.chartsearchai.reference.DrugReferenceLoad;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.RestatedReversePairs;
import org.openmrs.module.chartsearchai.model.ClinicalConversation;
import org.openmrs.module.chartsearchai.model.ClinicalConversationTurn;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.util.HtmlUtils;

/**
 * REST endpoint for AI-powered chart search.
 *
 * <pre>
 * POST /ws/rest/v1/chartsearchai/search
 * {
 *   "patient": "patient-uuid-here",
 *   "question": "What medications is this patient on?"
 * }
 * </pre>
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/chartsearchai")
public class ChartSearchAiRestController {

	private static final Logger log = LoggerFactory.getLogger(ChartSearchAiRestController.class);

	private static final int MAX_QUESTION_LENGTH = 1000;

	private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

	/**
	 * Every line terminator the SSE event-stream grammar recognises — CRLF, CR and LF alike — used by
	 * {@link #writeSseEvent} to decide where one {@code data:} line of a frame ends.
	 *
	 * <p>It is a SET rather than {@code '\n'} because a client's is: the grammar ends a line at any of
	 * the three, so a lone CR left inside a payload ends that {@code data:} line for the client while
	 * this writer still believes it is writing content, and the bytes after it are read as the next
	 * FIELD of the same event — {@code event:} renaming it, {@code data:} appending to it,
	 * {@code id:}/{@code retry:} setting stream state. Splitting on LF alone let a CR in model text
	 * forge a whole {@code done} frame, references stamped {@code grounded: true} and all, which is
	 * the finding recorded as ADR Decision 101.</p>
	 *
	 * <p><b>Exactly those three, and both directions are silent.</b> Shrinking the set reopens the
	 * finding. Widening it corrupts the answer instead: {@code \R} is the tempting simplification and
	 * it also matches VT, FF, NEL, LS and PS, none of which SSE treats as a terminator and none of
	 * which anything strips on the response path — so a form feed in model text would silently become
	 * a newline in the clinician's answer. What reddens on {@code \R} is
	 * {@code ChartSearchAiSseFrameInjectionTest.everyTerminatorTheSpecificationRecognisesIsNeutralised},
	 * which spells all three terminators out as characters and requires a form feed to come back inside
	 * one data line.</p>
	 *
	 * <p>CRLF is first in the alternation so it is consumed as ONE terminator: matched the other way
	 * round it would yield an extra empty line, and an empty {@code data:} line is a LF in the data
	 * the client assembles.</p>
	 */
	private static final Pattern SSE_LINE_TERMINATORS = Pattern.compile("\r\n|\r|\n");

	/**
	 * The keep-alive frame written while the answer is still being generated: an SSE comment, which
	 * the spec requires a client to ignore, so this needs no client change and can raise no phantom
	 * event in the UI.
	 */
	private static final String SSE_KEEP_ALIVE_COMMENT = ": keep-alive\n\n";

	/** Shown when QueryStore could not return a complete chart. Indexing that is not running never
	 *  finishes on its own, so the remedy is an administrator's: a completed QueryStore bootstrap. */
	private static final String INCOMPLETE_CHART_MESSAGE = "This patient's chart could not be read completely, "
			+ "so the answer was withheld. Ask your administrator to check that QueryStore indexing has completed.";

	/**
	 * How often {@link #streamAnswer} writes {@link #SSE_KEEP_ALIVE_COMMENT} until the answer is
	 * finished.
	 *
	 * <p>Fifteen seconds, to sit well inside the read timeouts this module gets deployed behind:
	 * nginx's {@code proxy_read_timeout} defaults to 60s and Cloudflare closes a silent origin
	 * connection at ~120s. Deliberately not a global property — the only requirement on this number
	 * is that it be smaller than every such default, and one large enough to need tuning would
	 * already be broken.</p>
	 *
	 * <p>Measured on the chartsearchai.openmrs.org demo 2026-08-19, which is why this exists: with
	 * Gemma 4 E4B served on that 4-core box, first output arrived after the edge's window and every
	 * query was closed at ~125s having delivered ZERO bytes — non-streaming {@code /search} as a
	 * Cloudflare 524 and the stream as a dropped connection carrying nothing. E2B, whose first
	 * {@code thinking} lands at 27-38s, completed the same question at 149-154s. What decides
	 * whether a long answer survives is therefore whether something is written EARLY, not whether
	 * the answer finishes inside the window — so this keep-alive, not a faster model, is the fix.</p>
	 */
	private static final long KEEP_ALIVE_INTERVAL_MS = 15000L;

	private static String formatDate(Date date) {
		return date != null ? DateFormatUtil.formatDate(date) : null;
	}

	// Defense-in-depth: catches common prompt injection phrases. This is a blocklist
	// and can be bypassed with paraphrasing. The primary defense is the structured-output
	// constraint (response_format: json_schema, used by both engines) which forces LLM
	// output into a fixed {reasoning, answer, citations} shape regardless of prompt content.
	private static final Pattern PROMPT_INJECTION = Pattern.compile(
			"(?i)(ignore\\s+(previous|above|all)\\s+(instructions|prompts|rules)"
			+ "|disregard\\s+(your|the|all)\\s+(instructions|rules|prompt)"
			+ "|override\\s+(your|the|all)\\s+(instructions|rules|prompt)"
			+ "|bypass\\s+(your|the|all)\\s+(instructions|rules|prompt)"
			+ "|you\\s+are\\s+now|new\\s+instructions:|system\\s+prompt:"
			+ "|forget\\s+(your|the|all|previous)\\s+(instructions|rules|prompt))");

	private static final String DISCLAIMER = "This response is AI-generated and may not be "
			+ "accurate. It is not a substitute for clinical judgment. Always verify against "
			+ "the patient's medical records.";

	@Autowired
	@Qualifier("chartSearchAi.chartSearchServiceRouter")
	private ChartSearchService chartSearchService;

	@Autowired
	@Qualifier("chartSearchAi.patientAccessCheck")
	private PatientAccessCheck patientAccessCheck;

	@Autowired
	@Qualifier("chartSearchAi.auditLogService")
	private AuditLogService auditLogService;

	@Autowired
	@Qualifier("chartSearchAi.warmupExecutor")
	private WarmupExecutor warmupExecutor;

	@Autowired
	@Qualifier("chartSearchAi.prewarmBootstrapService")
	private PrewarmBootstrapService prewarmBootstrapService;

	@Autowired
	@Qualifier("chartSearchAi.drugReferenceService")
	private DrugReferenceService drugReferenceService;

	@Autowired
	@Qualifier("chartSearchAi.clinicalAnswerProviderRegistry")
	private ClinicalAnswerProviderRegistry providerRegistry;

	@Autowired
	@Qualifier("chartSearchAi.conversationService")
	private ConversationService conversationService;

	@Autowired
	@Qualifier("chartSearchAi.hubProfileService")
	private org.openmrs.module.chartsearchai.api.impl.HubProfileService hubProfileService;

	// A conversation has at most one turn in flight at a time — a new turn starting for the same
	// conversation always supersedes whatever came before it. This controller is a singleton bean
	// (default Spring MVC @Controller scope), so one registry instance safely tracks preemption
	// across every concurrent request.
	private TurnPreemptionRegistry preemptionRegistry = new TurnPreemptionRegistry();

	/**
	 * Active system-wide provider discovery. Returns the deployment's single active provider with
	 * {@code pickerVisible=false}; an active-but-unready provider stays listed with its reason.
	 */
	@RequestMapping(value = "/providers", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> listProviders() {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		return new ResponseEntity<Object>(
				providersResponse(providerRegistry.descriptors(), providerRegistry.isPickerVisible(),
						providerRegistry.getDefaultProviderId()),
				HttpStatus.OK);
	}

	/**
	 * Lists the clinician Hub presets configured in OpenMRS joined with the Hub's backing-model and
	 * execution-mode availability for the ESM model picker.
	 */
	@RequestMapping(value = "/models", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> listModels() {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		try {
			return new ResponseEntity<Object>(hubProfileService.listProfiles(), HttpStatus.OK);
		}
		catch (Exception e) {
			log.warn("Failed to list hub profiles: {}", e.getMessage());
			return new ResponseEntity<Object>(
					errorResponse("Hub profile discovery is unavailable."),
					HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	/**
	 * Builds the {@code GET /providers} JSON body. Package-private for unit tests.
	 */
	static Map<String, Object> providersResponse(List<ProviderDescriptor> descriptors,
			boolean pickerVisible, String defaultProviderId) {
		List<Map<String, Object>> providers = new ArrayList<Map<String, Object>>();
		for (ProviderDescriptor descriptor : descriptors) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("id", descriptor.getId());
			entry.put("label", descriptor.getLabel());
			entry.put("enabled", descriptor.isEnabled());
			entry.put("ready", descriptor.isReady());
			entry.put("default", descriptor.isDefault());
			entry.put("modes", descriptor.getModes().stream().map(ProviderMode::getWireName)
					.collect(Collectors.toList()));
			entry.put("capabilities", descriptor.getCapabilities().stream()
					.map(ProviderCapability::getWireName).collect(Collectors.toList()));
			entry.put("unavailableReason", descriptor.getUnavailableReason());
			providers.add(entry);
		}
		Map<String, Object> response = new LinkedHashMap<String, Object>();
		response.put("defaultProvider", defaultProviderId);
		response.put("pickerVisible", pickerVisible);
		response.put("providers", providers);
		return response;
	}

	@Autowired
	@Qualifier("chartSearchAi.drugSafetyValidator")
	private DrugSafetyValidator drugSafetyValidator;

	@Autowired
	@Qualifier("chartSearchAi.localLlmEngine")
	private LocalLlmEngine localLlmEngine;

	@RequestMapping(value = "/search", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Object> search(@RequestBody Map<String, String> body) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		if (!isBundledSystemProviderActive()) {
			return new ResponseEntity<Object>(
					providerNotEnabledError("Bundled provider is not enabled."),
					HttpStatus.CONFLICT);
		}

		String patientUuid = body.get("patient");
		String question = asTyped(body.get("question"));

		PatientResolution resolved = resolvePatient(patientUuid);
		if (resolved.hasError()) {
			return new ResponseEntity<Object>(
					errorResponse(resolved.errorMessage), resolved.errorStatus);
		}
		Patient patient = resolved.patient;

		if (question == null || question.trim().isEmpty()) {
			return new ResponseEntity<Object>(
					errorResponse("question is required"), HttpStatus.BAD_REQUEST);
		}
		if (question.length() > MAX_QUESTION_LENGTH) {
			return new ResponseEntity<Object>(
					errorResponse("question exceeds maximum length of "
							+ MAX_QUESTION_LENGTH + " characters"),
					HttpStatus.BAD_REQUEST);
		}

		question = CONTROL_CHARS.matcher(question).replaceAll("");
		if (question.trim().isEmpty()) {
			return new ResponseEntity<Object>(
					errorResponse("question is required"), HttpStatus.BAD_REQUEST);
		}

		String sanitizationError = validateQuestion(question);
		if (sanitizationError != null) {
			return new ResponseEntity<Object>(
					errorResponse(sanitizationError), HttpStatus.BAD_REQUEST);
		}

		User user = Context.getAuthenticatedUser();

		ResponseEntity<Object> rateLimitError = checkRateLimit(user);
		if (rateLimitError != null) {
			return rateLimitError;
		}

		ChartAnswer chartAnswer;
		long responseTimeMs;
		try {
			long startTime = System.currentTimeMillis();
			chartAnswer = chartSearchService.search(patient, question);
			responseTimeMs = System.currentTimeMillis() - startTime;
		}
		catch (InsufficientContextException e) {
			log.warn("Mandatory clinical evidence exceeded the LLM input budget for patient [id={}]: {}",
					patient.getPatientId(), e.getMessage());
			return new ResponseEntity<Object>(
					errorResponse("This patient's required clinical evidence exceeds the LLM's input budget. Contact your "
							+ "administrator to increase the LLM context size."),
					HttpStatus.UNPROCESSABLE_ENTITY);
		}
		catch (ChartTooLargeException e) {
			log.warn("Chart too large for LLM context for patient [id={}]: {}",
					patient.getPatientId(), e.getMessage());
			return new ResponseEntity<Object>(
					errorResponse("This patient's chart is too large to process. "
							+ "Contact your administrator to increase the LLM context size."),
					HttpStatus.PAYLOAD_TOO_LARGE);
		}
		catch (IncompleteChartException e) {
			log.warn("Incomplete chart read for patient [id={}]: {}", patient.getPatientId(), e.getMessage());
			return new ResponseEntity<Object>(errorResponse(INCOMPLETE_CHART_MESSAGE), HttpStatus.SERVICE_UNAVAILABLE);
		}
		catch (IllegalStateException e) {
			log.error("Chart search configuration error", e);
			return new ResponseEntity<Object>(
					errorResponse("Chart search is not properly configured. Contact your administrator."),
					HttpStatus.SERVICE_UNAVAILABLE);
		}
		catch (Exception e) {
			log.error("Chart search failed for patient [id={}]", patient.getPatientId(), e);
			return new ResponseEntity<Object>(
					errorResponse("Chart search failed. Please try again or contact your administrator."),
					HttpStatus.INTERNAL_SERVER_ERROR);
		}

		// One row builder for both request paths. Issue #178 removed the last thing that made this
		// site and the streaming one differ — each derived the search mode for itself — and what was
		// left was the same eleven setters written twice. Two sites that must agree about a row's
		// contents, and agree only by being kept in step by hand, is the structural condition that
		// let search_mode hold one value for 6036 rows; the next column added would land in one of
		// them and be silently absent from the other, exactly as cachedTokens is absent from both.
		String questionId = saveAuditLog(user, patient, question, chartAnswer, responseTimeMs);

		Map<String, Object> response = new HashMap<String, Object>();
		response.put("answer", chartAnswer.getAnswer());
		response.put("disclaimer", DISCLAIMER);

		// Shared with the SSE emission sites so all four stay in step — carries the `grounded`
		// verdict (withheld for reference material, see groundedForWire) and the `group`
		// discriminator; see serializeReferences.
		response.put("references", serializeReferences(chartAnswer.getReferences()));
		putModuleStatements(response, chartAnswer);
		if (questionId != null) {
			response.put("questionId", questionId);
		}

		return new ResponseEntity<Object>(response, HttpStatus.OK);
	}

	/**
	 * Pre-warm the LLM prompt cache for a patient's chart. Called by the frontend
	 * when a patient chart is opened, so the first AI query on that patient does
	 * not pay full prefill cost. Returns 204 No Content when bundled inference is not
	 * the active system provider, or 202 Accepted immediately while warmup runs on a
	 * background daemon thread.
	 */
	@RequestMapping(value = "/warmup", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Object> warmup(@RequestBody Map<String, String> body) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		if (!isBundledSystemProviderActive()) {
			return new ResponseEntity<Object>(HttpStatus.NO_CONTENT);
		}

		PatientResolution resolved = resolvePatient(body.get("patient"));
		if (resolved.hasError()) {
			return new ResponseEntity<Object>(
					errorResponse(resolved.errorMessage), resolved.errorStatus);
		}

		warmupExecutor.submit(resolved.patient);
		return new ResponseEntity<Object>(HttpStatus.ACCEPTED);
	}

	/**
	 * Trigger (or steer) the background prewarm bootstrap: a resumable sweep that pre-fills and pins
	 * every patient's chart KV cache, so a first query on a patient never opened this process is still
	 * warm. Body (all optional): {@code {"scope":"all","action":"start|restart|stop"}}. Returns
	 * 202 Accepted with the current status snapshot; the sweep runs on a background daemon thread.
	 * Requires the {@code Manage AI Prewarm} privilege (a system operation, not a clinical one), and
	 * is gated by {@code chartsearchai.prewarm.enabled}.
	 */
	@RequestMapping(value = "/prewarm", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Object> prewarm(@RequestBody(required = false) Map<String, String> body) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_MANAGE_PREWARM);
		Map<String, String> b = body == null ? Collections.<String, String> emptyMap() : body;
		String scope = b.get("scope");
		// Only the full-database sweep is implemented. Reject any other scope explicitly rather than
		// silently running an "all" sweep — passing e.g. scope=queue must not surprise the caller with
		// a full-DB prefill. ("all" and blank both mean all.)
		if (scope != null && !scope.trim().isEmpty()
				&& !PrewarmBootstrapService.SCOPE_ALL.equalsIgnoreCase(scope.trim())) {
			return new ResponseEntity<Object>(
					errorResponse("Unsupported scope '" + scope + "'. Only 'all' is supported."),
					HttpStatus.BAD_REQUEST);
		}
		PrewarmStatus status = prewarmBootstrapService.trigger(scope, b.get("action"));
		return new ResponseEntity<Object>(status.toMap(), HttpStatus.ACCEPTED);
	}

	/**
	 * Current prewarm-bootstrap status: run state, scope, totals, the resume cursor, and the on-disk
	 * pinned-entry count. Requires the {@code Manage AI Prewarm} privilege.
	 */
	@RequestMapping(value = "/prewarmstatus", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> prewarmStatus() {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_MANAGE_PREWARM);
		return new ResponseEntity<Object>(prewarmBootstrapService.getStatus().toMap(), HttpStatus.OK);
	}

	/**
	 * Which drug-reference dataset this module is <em>actually</em> using: {@code
	 * {enabled, loaded, inert, entryCount, sourceFormat, configuredSourceFormat,
	 * configuredDataFilePath, origin, findings, arms, crossReactivity}}.
	 *
	 * <p>Exists because the answer cannot be got from the log (issue #149). The dataset load is lazy
	 * and cached for the life of the module, so the most recent {@code "Loaded N …"} line may belong
	 * to a load performed before the global properties were last edited, or to a previous process
	 * that a failed restart left running — which is how a verification pass concluded it had switched
	 * {@code sourceFormat} when it had not. Reading this endpoint performs the load if it has not
	 * happened yet and otherwise reports the cached one, so what it returns is what the drug-safety
	 * layer is using at the moment of the call. {@code origin} distinguishes the operator file from
	 * the bundled fallback, which an entry count alone cannot.
	 *
	 * <p>When {@code chartsearchai.drugReference.enabled} is off, reports {@code enabled:false} and
	 * loads nothing — the feature being switched off is a legitimate state, and polling a status
	 * endpoint must not be what triggers a 19 MB parse (or the inert warning) on an install that does
	 * not use it. Both datasets honour that: the {@code crossReactivity} section reports
	 * {@code loaded:false} without parsing the groups file either.
	 *
	 * <p><b>{@code crossReactivity} is the SECOND dataset</b>, added by issue #266. The curated
	 * cross-reactivity groups load from a global property of their own, alongside whatever
	 * {@code sourceFormat} is in force, and until that issue their validity findings reached only the
	 * log — so {@code configured-data-file-not-read} for that file was invisible here, on the one channel
	 * that can answer after a lazy load. Its own subsection ({@code loaded, groupCount,
	 * configuredFilePath, origin, findings}) rather than rows in the top-level {@code findings}, because a
	 * finding naming a file has to be read beside the file it is about; see ADR Decision 48. Everything
	 * the top-level {@code findings} says about the two channels applies to it unchanged.
	 *
	 * <p>Gated on the core {@code Get Global Properties} privilege rather than a clinical one: this
	 * reports what the drug-reference global properties actually produced and carries no patient data,
	 * so it needed no new privilege for an operator (or an administrator diagnosing a silent safety
	 * layer) to read it. Note what that admits: the {@code Authenticated} role holds that privilege by
	 * default on a Reference Application install, so in practice any logged-in user can read this —
	 * which is why the body is confined to configuration metadata such a user can already read through
	 * {@code GET /systemsetting}, and why {@code origin} names the operator file relative to the
	 * application data directory rather than absolutely (core keeps the absolute path behind
	 * {@code View Administration Functions}). Anything patient-derived, or the absolute layout of the
	 * server, does not belong in this response.
	 */
	@RequestMapping(value = "/drugreferencestatus", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> drugReferenceStatus() {
		Context.requirePrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("enabled", DrugSafetySettings.isDrugReferenceEnabled());
		body.putAll(drugReferenceService.getLoadStatus().toMap());
		// APPENDED after the entry load's own keys, never inserted among them: the endpoint's field list
		// is asserted as an ORDERED list, and appending is what keeps that assertion order-sensitive.
		body.put("crossReactivity", drugReferenceService.getCrossReactivityLoadStatus().toMap());
		return new ResponseEntity<Object>(body, HttpStatus.OK);
	}

	/**
	 * The host's CPU, memory and cgroup counters and the local llama-server's CPU time — what an operator
	 * with no shell on the host needs to tell a starved inference server from a slow model — and its OOM
	 * kills, memory stalls and disk, for a container that stopped with nobody watching. The body and what
	 * each counter is for are {@link HostDiagnostics}'s; ADR Decisions 174 and 660 are why it exists.
	 *
	 * <p>Gated on core's {@code View Administration Functions}, not the {@code Get Global Properties}
	 * {@link #drugReferenceStatus} accepts: the {@code llamaServer} section names a process id on the
	 * host, which is server layout, and core keeps that behind this privilege.
	 */
	@RequestMapping(value = "/hostdiagnostics", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> hostDiagnostics() {
		Context.requirePrivilege(PrivilegeConstants.VIEW_ADMIN_FUNCTIONS);
		return new ResponseEntity<Object>(HostDiagnostics.read(localLlmEngine.serverHandle()), HttpStatus.OK);
	}

	/**
	 * This patient's STANDING chart findings: every active order her own allergy and condition records
	 * contraindicate, outside the answer thread (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/280">#280</a>).
	 *
	 * <p><b>Why it is an endpoint of its own and not a key on {@code /search}.</b> The active-order
	 * contraindication arm is bounded to what the response is about, and what that bound gives up is
	 * announcing a prescribing error nobody asks a drug-shaped question about. This is the surface it
	 * was given up TO: a client asks for it, so the finding reaches a clinician who ran no search and
	 * nothing rides an unrelated answer. ADR Decision 79 carries the measurement behind the bound.
	 *
	 * <p>Gated on the same clinical privilege as {@code /search} and resolved through the same
	 * {@link #resolvePatient}, so the per-patient access check is the one the answer path uses.
	 *
	 * <p><b>Deliberately not rate-limited, and the numbers are the argument rather than the
	 * limiter's shape.</b> Measured 2026-09-07 by driving the real
	 * {@code DrugSafetyValidator.standingChartAlerts} over the shipped 2283-entry knowledge base,
	 * best of 15 after 5 warm-up rounds: <b>2.2 ms</b> on an 8-order chart with an allergy and two
	 * conditions, <b>4.9 ms</b> on a 30-order one — CHEAPER than the drug-safety pass
	 * {@code /search} already runs on the same charts, which measured 8.7 ms and 25.6 ms, and that
	 * pass is itself a rounding error beside that endpoint's model call. The precedent that settles it is
	 * {@link #warmup}: same privilege, same {@code resolvePatient}, no limiter, no audit row, and it
	 * spawns a background thread that builds a whole chart. This surface is strictly cheaper and
	 * better bounded than one already shipped. What the existing limiter could not do for it either
	 * way is count it — it counts this user's audit rows — and there is no row here because the row
	 * is question-shaped and there is no question.
	 *
	 * <p><b>{@code screened} is not decoration.</b> An empty {@code alerts} array otherwise carries
	 * two unrelated meanings — this chart holds no such finding, and nobody looked — which is the
	 * distinction issue #378 drew for the condition-rule arm and issue #336 for the interaction
	 * extent, here on the one surface whose WHOLE payload can be empty. The validator decides it and
	 * hands both back in one object, so the flag cannot answer for a different pass than the list
	 * beside it; see {@link DrugSafetyValidator.StandingChartAlerts}, which is canonical for what
	 * {@code false} covers.
	 *
	 * <p><b>And {@code screened} answers only for the CHART.</b> What the loaded DATASET had to ask
	 * with is a second question, and on the shipped default the answer is nothing: DDInter publishes no
	 * hand-authored condition rule, so a patient prescribed a drug her recorded condition
	 * contraindicates gets {@code screened: true} beside an empty {@code alerts}, which this endpoint's
	 * README section defines as a measurement of none. That is issue #378's distinction, and it is
	 * stated here the way #378 states it on {@code /search} — the {@code conditionRuleCoverage} key,
	 * through the shared {@link #putConditionRuleCoverage} so the two surfaces cannot spell one verdict
	 * two ways, and ungated for the reason {@code DrugSafetyValidator.conditionRuleCoverage()} gives:
	 * the verdict is knowable whether or not a screen ran, and withholding it where the arms are off
	 * withholds it exactly where it is worth having. Routing a client to
	 * {@code GET /chartsearchai/drugreferencestatus} instead is what the first draft did, and it does
	 * not hold: that endpoint gates on core's {@code Get Global Properties}, a different privilege from
	 * the one this endpoint requires, which happens to sit on {@code Authenticated} on a stock install
	 * and which a hardened site can take away. It still answers the WIDER question — every arm, and
	 * {@code arms.handAuthoredRules.coverage} beside the condition leg — and is still where a client
	 * goes for that.
	 *
	 * <p>The chips are the {@code /search} chips, through the one serializer, so a finding cannot be
	 * shaped two ways on two surfaces. They carry no {@code interactionPairs} statement because this
	 * pass raises no interaction chip to bound: it has no question, and the screening arm is gated on
	 * one asking to be screened (issue #113).
	 */
	@RequestMapping(value = "/chartalerts", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> chartAlerts(@RequestParam(value = "patient", required = false) String patientUuid) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);

		PatientResolution resolved = resolvePatient(patientUuid);
		if (resolved.hasError()) {
			return new ResponseEntity<Object>(
					errorResponse(resolved.errorMessage), resolved.errorStatus);
		}

		DrugSafetyValidator.StandingChartAlerts standing =
				drugSafetyValidator.standingChartAlerts(resolved.patient);

		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("screened", standing.isScreened());
		putConditionRuleCoverage(body, drugSafetyValidator.conditionRuleCoverage());
		body.put("alerts", serializeSafetyWarnings(AnswerChip.of(standing.getAlerts())));
		return new ResponseEntity<Object>(body, HttpStatus.OK);
	}

	/**
	 * Streaming search endpoint using Server-Sent Events. Streams tokens as they are
	 * generated by the LLM, then sends references and disclaimer as a final "done" event.
	 *
	 * <p>Writes SSE events directly to the response output stream in the request thread, which is
	 * where OpenMRS binds authentication. This avoids the need for {@code SseEmitter}, async servlet
	 * support, and proxy privileges — the authenticated user's session is naturally available
	 * throughout the request. It is NOT "no background threads": {@code SseKeepAlive} runs a timer
	 * that writes comment frames so a reverse proxy never sees a read-idle connection. What holds is
	 * the narrower thing — no thread but the request thread does OpenMRS WORK, and that timer reads
	 * no {@code Context} — which is the scope
	 * {@code ChartSearchAiStreamingTest.streamingEndpoint_shouldNotRunOpenmrsWorkOnBackgroundThreads}
	 * states and enforces.</p>
	 *
	 * <p>SSE event types:</p>
	 * <ul>
	 *   <li>{@code preliminary} — only with {@code chartsearchai.progressiveReasoning.enabled}: a
	 *       chunk of the fast PREVIEW reasoning over the focused top-K chart, streamed before the
	 *       full-chart answer. Render as provisional (clearly an in-progress preview, not the answer)
	 *       and REPLACE it when the first {@code thinking} (or {@code token}) event arrives — the
	 *       preview can be wrong until the committed full-chart pass corrects it</li>
	 *   <li>{@code thinking} — a chunk of the model's reasoning (chain-of-thought), emitted
	 *       before the answer; render distinctly (e.g. a collapsible panel), not as the answer</li>
	 *   <li>{@code token} — a chunk of the answer text</li>
	 *   <li>{@code references} — the answer's citations the moment the answer is complete,
	 *       before grounding verdicts exist; render as unverified until verdicts arrive</li>
	 *   <li>{@code done} — final JSON with answer, references, questionId, and disclaimer.
	 *       With async grounding off (the default) the references carry their grounding
	 *       verdicts; with {@code chartsearchai.grounding.async=true} they do not yet</li>
	 *   <li>{@code grounded} — only with async grounding: the references re-sent with their
	 *       grounding verdicts attached, after the Tier-2 verification tail completes; carries
	 *       the same {@code questionId} as {@code done}. Clients must keep consuming the stream
	 *       after {@code done} to receive it</li>
	 *   <li>{@code error} — an error message if something goes wrong</li>
	 * </ul>
	 *
	 * <p>Between those events the stream also carries SSE <em>comments</em> — lines opening with
	 * {@code :}, one written before generation begins and one every {@code KEEP_ALIVE_INTERVAL_MS}
	 * until the answer is finished. They are not events and carry no data, so a client must skip any
	 * line beginning with {@code :} rather than read it as a frame, with whatever parser it uses:
	 * {@code EventSource} would do that for it, but it issues a GET and sends no body, so it cannot
	 * reach this POST endpoint. Their only job is to stop a reverse proxy closing a connection it has
	 * read nothing on; README's Streaming search (SSE) section carries the read timeouts and the demo
	 * measurements behind them.</p>
	 */
	@RequestMapping(value = "/search/stream", method = RequestMethod.POST)
	public void searchStream(@RequestBody Map<String, String> body,
			HttpServletResponse response) throws IOException {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		if (!isBundledSystemProviderActive()) {
			writeJsonBody(response, HttpServletResponse.SC_CONFLICT,
					providerNotEnabledError("Bundled provider is not enabled."));
			return;
		}

		String patientUuid = body.get("patient");
		String question = asTyped(body.get("question"));

		if (patientUuid == null || patientUuid.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "patient is required");
			return;
		}
		if (question == null || question.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "question is required");
			return;
		}
		if (question.length() > MAX_QUESTION_LENGTH) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
					"question exceeds maximum length of " + MAX_QUESTION_LENGTH + " characters");
			return;
		}

		String sanitizedQuestion = CONTROL_CHARS.matcher(question).replaceAll("");
		if (sanitizedQuestion.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "question is required");
			return;
		}

		String sanitizationError = validateQuestion(sanitizedQuestion);
		if (sanitizationError != null) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, sanitizationError);
			return;
		}

		Patient patient = Context.getPatientService().getPatientByUuid(patientUuid);
		if (patient == null) {
			writeJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Patient not found");
			return;
		}

		User user = Context.getAuthenticatedUser();

		if (!patientAccessCheck.canAccess(user, patient)) {
			writeJsonError(response, HttpServletResponse.SC_FORBIDDEN,
					"You do not have access to this patient's chart");
			return;
		}

		ResponseEntity<Object> rateLimitError = checkRateLimit(user);
		if (rateLimitError != null) {
			writeJsonError(response, 429, "Rate limit exceeded");
			return;
		}

		// All validation passed — start SSE streaming.
		// Unwrap any response wrappers (e.g. Spring's ContentCachingResponseWrapper
		// from ShallowEtagHeaderFilter) that buffer the entire body, which would
		// prevent SSE tokens from streaming to the client in real time.
		HttpServletResponse unwrapped = response;
		while (unwrapped instanceof HttpServletResponseWrapper) {
			javax.servlet.ServletResponse inner =
					((HttpServletResponseWrapper) unwrapped).getResponse();
			if (inner instanceof HttpServletResponse) {
				unwrapped = (HttpServletResponse) inner;
			} else {
				break;
			}
		}

		response.setContentType("text/event-stream");
		response.setCharacterEncoding("UTF-8");
		response.setHeader("Cache-Control", "no-cache");
		response.setHeader("X-Accel-Buffering", "no");
		response.setHeader("Connection", "keep-alive");
		// Disable Tomcat's response buffer so tokens stream immediately
		// instead of accumulating in the default 8KB buffer.
		unwrapped.setBufferSize(0);

		final OutputStream out = unwrapped.getOutputStream();
		// Commit the response headers now so chunked transfer starts
		unwrapped.flushBuffer();

		streamAnswer(out, patient, sanitizedQuestion, user, isAsyncGroundingActive());
	}

	/**
	 * Whether the streaming endpoint should emit {@code done} before the grounding pass and
	 * deliver verdicts in a trailing {@code grounded} event. Only meaningful when grounding
	 * itself is on — with grounding disabled there is no tail to move off the response path.
	 * Resolved here (not in {@link #streamAnswer}) so the orchestration stays free of
	 * {@code Context} reads and unit-testable.
	 */
	private static boolean isAsyncGroundingActive() {
		return ChartSearchAiUtils.isGroundingAsyncEnabled() && ChartSearchAiUtils.isGroundingEnabled();
	}

	/**
	 * The SSE orchestration for one streaming search: runs the service call with the token /
	 * thinking / references channels wired to the output stream, then emits the terminal events.
	 *
	 * <p>With {@code asyncGrounding} off, the classic shape: one {@code done} event after the
	 * service returns, carrying the grounded references. With it on, {@code done} is emitted the
	 * moment the answer is complete (references without verdicts, audit row already saved so
	 * {@code questionId} is present) and a trailing {@code grounded} event delivers the
	 * verdict-annotated references once verification finishes — the user's perceived completion
	 * no longer waits out the grounding tail. If the service returns without ever surfacing an
	 * ungrounded answer (a cache hit returns an already-final answer), the classic {@code done}
	 * is emitted instead and no {@code grounded} event follows.</p>
	 *
	 * <p><b>Either shape owes an audit row on every exit of the try block below that got as far as the
	 * pipeline producing something, not only on the one that reaches its own write site</b> —
	 * {@link #auditStreamedQueryIfUnrecorded} in the {@code finally} is what owes it and what states
	 * the gate, and issue #450 is what a delivered answer with no row cost before that. One row per
	 * query at most, for any implementation of the consumer contract — which includes the threading
	 * requirement {@code ChartSearchService}'s own javadoc states (issue #459).</p>
	 *
	 * <p>Package-private and free of {@code Context} reads so event-order behavior is unit-tested
	 * directly (see {@code ChartSearchAiStreamEventOrderTest}); {@code searchStream} resolves all
	 * configuration before delegating here. The audit row's search mode is NOT among that
	 * configuration: it is stated by the answer the pipeline returns (issue #178), so there is no
	 * parameter for a caller to get wrong and no second derivation to drift from the first.</p>
	 */
	void streamAnswer(final OutputStream out, Patient patient, String sanitizedQuestion, User user,
			boolean asyncGrounding) {
		streamAnswer(out, patient, sanitizedQuestion, user, asyncGrounding, KEEP_ALIVE_INTERVAL_MS);
	}

	/**
	 * As {@link #streamAnswer(OutputStream, Patient, String, User, boolean)}, with the keep-alive
	 * interval given rather than taken from {@link #KEEP_ALIVE_INTERVAL_MS}.
	 *
	 * <p>The interval is a parameter so the periodic writes can be OBSERVED in a test without
	 * waiting a production interval out — the alternative, a mutable field, would put the value on a
	 * Spring singleton where one request could change another's. Production callers use the five-arg
	 * form; nothing but a test should pass this.</p>
	 *
	 * @param keepAliveIntervalMillis how often to write {@link #SSE_KEEP_ALIVE_COMMENT} until the
	 *        answer is finished
	 */
	void streamAnswer(final OutputStream out, Patient patient, String sanitizedQuestion, User user,
			boolean asyncGrounding, long keepAliveIntervalMillis) {
		final SseKeepAlive keepAlive = SseKeepAlive.start(out, keepAliveIntervalMillis);
		// Above the try, both of them, because the finally has to reach them: that is where this
		// method's own audit guarantee lives (issue #450), and a row written from there needs the clock
		// the answer was timed against as much as it needs the state the consumers recorded.
		long startTime = System.currentTimeMillis();
		final StreamAuditState auditState = new StreamAuditState();
		try {
			// It fires in BOTH shapes, and that is not only the async one's business: the consumer's
			// own contract is "the answer is complete", so this is where the classic shape learns the
			// pipeline's own answer — search mode, reference slice, citations and all. Without that
			// capture, a failure in the grounding / fidelity tail, which LlmInferenceService runs with no
			// catch of its own, would reach the finally below holding nothing but the streamed text and
			// file a row stating no mode and no slice for a query whose pipeline had resolved both
			// (issue #450). Which answer each ORDINARY site audits is unchanged.
			//
			// Async grounding only, from the early-return below: the moment the (not yet
			// grounding-verified) answer exists, persist the audit row and emit "done" — the user's
			// perceived completion no longer waits out the grounding tail. The audit's responseTimeMs
			// deliberately measures to THIS point (what the user experienced); the [timing] service log
			// still carries groundMs. A refused write unwinds like any mid-stream disconnect, through
			// writeSseEventOrThrow; a serialization failure is not a disconnect and is thrown as a failure.
			Consumer<ChartAnswer> ungroundedConsumer = ungrounded -> {
				if (!auditState.recordAnswerOnce(ungrounded)) {
					// Interface contract is at-most-once; stay idempotent anyway. Keyed on this consumer
					// having FIRED, not on the done event having gone out: a duplicate done would corrupt
					// every client's completion handling, and a second fire after a REFUSED done write
					// would otherwise re-enter and write a second audit row — a second row, saveAuditLog
					// building a fresh one per call, and a second call past the one the audit suites pin.
					// It reaches the classic shape too, where nothing sets a done flag at all.
					log.warn("Ungrounded-answer consumer fired more than once; ignoring");
					return;
				}
				if (!asyncGrounding) {
					return;
				}
				// AFTER the save returns, never before it. Everything from the service call onward is
				// inside saveAuditLog's own catch, so anything that ESCAPES it was thrown before the
				// insert and means no row exists — and a flag raised ahead of the call would then have the
				// finally decline, leaving a delivered answer unrecorded, which is this issue's own
				// defect. A swallowed persistence failure returns normally, so the flag is still raised and
				// no second row follows it; that failure is answered by the ERROR saveAuditLog logs.
				auditState.earlyQuestionId = saveAuditLog(user, patient, sanitizedQuestion,
						ungrounded, System.currentTimeMillis() - startTime);
				auditState.auditAttempted = true;
				String doneJson;
				try {
					doneJson = doneEventJson(ungrounded, auditState.earlyQuestionId);
				}
				catch (IOException e) {
					throw new APIException("Could not serialize the done event", e);
				}
				writeSseEventOrThrow(out, "done", doneJson);
				auditState.earlyDoneSent = true;
			};

			// Five consumers, four of them events on the wire (the fifth is ungroundedConsumer above,
			// which records the finished answer for the audit row in both shapes and becomes an early
			// "done" in the async one): "token" carries the answer; "thinking" carries the committed full-chart
			// reasoning (chain-of-thought), emitted first so the UI can show live progress and the
			// rationale instead of a dead spinner; "preliminary" carries the optional progressive
			// preview reasoning (only when progressiveReasoning.enabled) — streamed ahead of, and to
			// be REPLACED by, "thinking"; "references" carries the answer's citations the moment the
			// answer is done — BEFORE the grounding pass — so the UI can render clickable citations
			// immediately and not wait on Tier-2 verification. The terminal events re-send the
			// references with grounding verdicts attached: in the classic shape on "done", or — when
			// async grounding is active — on a trailing "grounded" event after an early "done". The
			// frontend must render "thinking" distinctly (e.g. a collapsible panel), never as the
			// answer; citations must show as unverified until verdicts arrive. All unwind on client
			// disconnect via writeSseEventOrThrow, as do the early done above and the terminal events
			// below.
			//
			// Each raw-text channel holds back its own half of a code point split across two chunks,
			// so both halves reach one encode (issue #438 — see WholeCodePoints). The audit state
			// records each chunk as it arrived: it only concatenates, and a split pair concatenates
			// whole.
			final WholeCodePoints tokenText = new WholeCodePoints();
			final WholeCodePoints thinkingText = new WholeCodePoints();
			final WholeCodePoints preliminaryText = new WholeCodePoints();
			ChartAnswer chartAnswer = chartSearchService.searchStreaming(
					patient, sanitizedQuestion,
					token -> {
						auditState.recordToken(token);
						writeTextEventOrThrow(out, "token", tokenText.take(token));
					},
					reasoning -> {
						auditState.recordOutput();
						writeTextEventOrThrow(out, "thinking", thinkingText.take(reasoning));
					},
					citations -> {
						auditState.recordOutput();
						sendReferencesEvent(out, citations);
					},
					ungroundedConsumer,
					preliminary -> {
						auditState.recordOutput();
						writeTextEventOrThrow(out, "preliminary", preliminaryText.take(preliminary));
					});

			if (!auditState.earlyDoneSent) {
				// Classic shape: async off, or the service returned an already-final answer (cache
				// hit) without surfacing an ungrounded stage — audit and emit the single done.
				//
				// The save is skipped where a row was already attempted, which needs a service that
				// swallowed the early done's write failure to reach: neither shipped implementation does,
				// and the point of the guard is that the row count is one per query for EVERY
				// implementation rather than only for one honouring the consumer's at-most-once contract.
				// Reading a flag a consumer set without synchronizing: see StreamAuditState (issue #459).
				// The EVENT still goes out, because a client whose done was refused never received one, and
				// it carries the id of the row that WAS written. No test observes that id: the only
				// arrangement reaching this line has already had a frame write refused, so the peer it would
				// go to is gone. Named rather than pinned — mutating it to null leaves the suite green.
				String questionId = auditState.earlyQuestionId;
				if (!auditState.auditAttempted) {
					questionId = saveAuditLog(user, patient, sanitizedQuestion, chartAnswer,
							System.currentTimeMillis() - startTime);
					// After the save, for the reason the async site above states.
					auditState.auditAttempted = true;
				}
				writeSseEventOrThrow(out, "done", doneEventJson(chartAnswer, questionId));
			} else {
				// done already went out before grounding; deliver the verdicts in the trailing
				// "grounded" event. Same reference serialization as done, so the client can
				// replace its reference list wholesale; questionId correlates the two events.
				Map<String, Object> groundedData = new HashMap<String, Object>();
				groundedData.put("references", serializeReferences(chartAnswer.getReferences()));
				putModuleStatements(groundedData, chartAnswer);
				if (auditState.earlyQuestionId != null) {
					groundedData.put("questionId", auditState.earlyQuestionId);
				}
				writeSseEventOrThrow(out, "grounded", new ObjectMapper().writeValueAsString(groundedData));
			}
		}
		catch (InsufficientContextException e) {
			log.warn("Mandatory clinical evidence exceeded the LLM input budget during streaming for "
					+ "patient [id={}]: {}", patient.getPatientId(), e.getMessage());
			try {
				writeSseEvent(out, "error",
						"This patient's required clinical evidence exceeds the LLM's input budget. Contact your administrator "
								+ "to increase the LLM context size.");
			}
			catch (IOException ioe) {
				log.debug("Could not send insufficient-context error event, client likely disconnected");
			}
		}
		catch (ChartTooLargeException e) {
			log.warn("Chart too large for LLM context during streaming for patient [id={}]: {}",
					patient.getPatientId(), e.getMessage());
			try {
				writeSseEvent(out, "error",
						"This patient's chart is too large to process. "
								+ "Contact your administrator to increase the LLM context size.");
			}
			catch (IOException ioe) {
				log.debug("Could not send too-large error event, client likely disconnected");
			}
		}
		catch (IncompleteChartException e) {
			log.warn("Incomplete chart read during streaming for patient [id={}]: {}",
					patient.getPatientId(), e.getMessage());
			try {
				writeSseEvent(out, "error", INCOMPLETE_CHART_MESSAGE);
			}
			catch (IOException ioe) {
				log.debug("Could not send incomplete-chart error event, client likely disconnected");
			}
		}
		catch (IllegalStateException e) {
			log.error("Chart search configuration error during streaming", e);
			try {
				writeSseEvent(out, "error",
						"Chart search is not properly configured. Contact your administrator.");
			}
			catch (IOException ioe) {
				log.debug("Could not send config error event, client likely disconnected");
			}
		}
		catch (Exception e) {
			// The controller's own refused write, and nothing else: an engine wraps its transport
			// failures with an IOException cause too, and an inference endpoint that hangs up is a
			// failure the client and the operator are both owed (issue #451).
			if (e instanceof ClientDisconnectedException) {
				log.debug("Streaming ended due to client disconnect");
			} else {
				log.error("Chart search streaming failed for patient [id={}]",
						patient.getPatientId(), e);
				try {
					writeSseEvent(out, "error",
							"Chart search failed. Please try again or contact your administrator.");
				}
				catch (IOException ioe) {
					log.debug("Could not send error event, client likely disconnected");
				}
			}
		}
		finally {
			// Every exit stops the timer, including a client disconnect, which unwinds through the
			// catch above rather than returning — the case ChartSearchAiStreamKeepAliveTest's
			// aClientDisconnectStopsTheTimerToo holds, since the happy-path test beside it cannot
			// tell this finally from a statement at the tail of the try block and stayed green when
			// the two were swapped. Once stop() returns, no keep-alive can be in flight or begin (see
			// SseKeepAlive.stop) — which is what lets the flush below take no lock. A comment can
			// still land after the terminal event, because a task parked on the monitor during the
			// final write may take it before stop() does. That is harmless: a comment carries no
			// data, and with async grounding a client already has to keep reading past done. What
			// must not happen is a write after this method returns, which is the window
			// SseKeepAlive's stopped flag closes — shutdownNow alone cannot, since interrupting a
			// thread parked on a monitor does nothing.
			keepAlive.stop();
			// And this method's audit guarantee, over the same set of exits and for the same reason the
			// comment above gives about them (issue #450). After stop() rather than before it, so the
			// insert does not run with the timer still live — nothing pins that order, and it is stated
			// here rather than left to be rediscovered.
			//
			// The elapsed time is measured to HERE, which is what the user experienced of a stream that
			// did not finish. ChartSearchAiStreamDisconnectAuditTest's
			// anEndedStreamsRowStatesHowLongItRanNotTheClock bounds it from both sides (issue #459).
			auditStreamedQueryIfUnrecorded(user, patient, sanitizedQuestion, auditState,
					System.currentTimeMillis() - startTime);
		}

		try {
			out.flush();
		}
		catch (IOException e) {
			log.debug("Could not flush SSE stream, client likely disconnected");
		}
	}

	/**
	 * The audit row for a streaming query whose stream ended before either ordinary write site was
	 * reached — issue #450, and the whole of this method's subject.
	 *
	 * <p>Called from {@link #streamAnswer}'s {@code finally}, so it covers every exit of that try
	 * block rather than one of them: the mid-stream disconnect, where a refused frame becomes the
	 * {@link ClientDisconnectedException} the catch-all reads as a benign client hang-up, and the
	 * tail after the ungrounded handoff, which {@code LlmInferenceService} runs with no catch of its
	 * own.
	 *
	 * <p>It writes THROUGH {@link #saveAuditLog}, never building a row itself, which is that method's
	 * rule; and it writes one row per query at most, which each ordinary write site is what holds by
	 * flagging its attempt. A swallowed persistence failure there is not retried into a second row —
	 * it is answered by the ERROR that method logs.
	 *
	 * <p><b>It is gated on the pipeline having produced something</b>, which {@link StreamAuditState}
	 * records off the five consumer channels: a query that failed before any of them spoke is left
	 * unaudited, because nothing was disclosed and that traffic is the only signal the REST layer
	 * has. Which failures that does and does not cover, what the row states where the pipeline never
	 * surfaced an answer, what it costs, and the pre-persist alternative that was not taken and what
	 * taking it would cost: ADR Decision 105, which is canonical for all of it.
	 *
	 * @param state what this request's consumers recorded as the stream ran
	 */
	private void auditStreamedQueryIfUnrecorded(User user, Patient patient, String question,
			StreamAuditState state, long responseTimeMs) {
		if (state.auditAttempted || !state.produced) {
			return;
		}
		ChartAnswer answer = state.pipelineAnswer != null ? state.pipelineAnswer
				: new ChartAnswer(state.answerSoFar.toString(),
						Collections.<RecordReference> emptyList());
		// INFO, and the level is a judgement rather than an oversight: a client closing a tab
		// mid-answer is an ordinary act, so this is no fault and does not belong beside the ERROR a
		// failed audit write now gets — but it is about the completeness of the compliance trail rather
		// than about the connection, which is what the DEBUG disconnect lines above are about. What
		// distinguishes such a row is ON the row (see the README's audit-log section); this only says
		// one was written here.
		//
		// One count and the patient id. The question and the answer are the two things this row exists
		// to keep OUT of the log and in the table (issue #439). The length is read defensively because
		// this runs in a finally: an NPE here would leave streamAnswer by a path its caller has no catch
		// for, on a request whose own failure has already been handled.
		String answerText = answer.getAnswer() == null ? "" : answer.getAnswer();
		log.info("Streaming query for patient [id={}] ended before its audit row was written;"
				+ " auditing {} characters of answer the pipeline had produced",
				patient.getPatientId(), answerText.length());
		saveAuditLog(user, patient, question, answer, responseTimeMs);
	}

	/**
	 * What one streaming request's consumers record for {@link #auditStreamedQueryIfUnrecorded} — one
	 * object rather than a single-element array per mutable field, an object being all the
	 * effectively-final capture a lambda needs.
	 *
	 * <p>It carries the async shape's early-{@code done} state too — {@link #earlyQuestionId} and
	 * {@link #earlyDoneSent}, which were two single-element arrays beside it. One object, so that the
	 * at-most-once guard ({@link #ungroundedSeen}) and the row flag it has to agree with
	 * ({@link #auditAttempted}) sit together; {@code earlyDoneSent} answers a third question, whether
	 * the early event went out, and the consumer's comment says why that is not the guard.
	 *
	 * <p>Unsynchronized, and that is not an oversight of the kind {@code SseKeepAlive} is careful
	 * about: {@code ChartSearchService}'s javadoc requires any consumer an implementation invokes to
	 * run on the calling thread — here the REQUEST thread — before {@code searchStreaming} returns or
	 * throws, and the {@code finally} that reads this runs on that same thread (issue #459). The keep-alive's own
	 * thread shares {@code out} and never this.
	 */
	private static final class StreamAuditState {

		/**
		 * The answer as the model emitted it, appended BEFORE each frame is written — so a fragment
		 * whose write the client refused is still on the record. Over-recording is the safe direction
		 * for an audit trail: appending after the write instead would drop that fragment, which is the
		 * one a caller who stopped mid-answer stopped to read.
		 */
		final StringBuilder answerSoFar = new StringBuilder();

		/**
		 * The pipeline's own answer, once it has handed one over — a better row than
		 * {@link #answerSoFar} can build, since it states the search mode, the reference slice and the
		 * citations the pipeline resolved and a hand-built one states none of them. Null until the
		 * ungrounded handoff, which is after the {@code references} frame, so the two disconnect
		 * windows the ticket describes both file the hand-built shape.
		 *
		 * <p>It is the UNGROUNDED answer, which the classic shape's own write site does not audit — it
		 * audits the returned one, and {@code ChartSearchAiAuditSearchModeTest} pins that. There is no
		 * returned answer on any exit that reaches {@link #auditStreamedQueryIfUnrecorded}, so nothing
		 * chooses between them there; a real pipeline resolves one label and sets it on both.
		 */
		ChartAnswer pipelineAnswer;

		/** Whether the pipeline produced anything for this query — the gate on auditing it at all. */
		boolean produced;

		/** Whether the ungrounded consumer has fired; see {@link #recordAnswerOnce}. */
		private boolean ungroundedSeen;

		/** The async shape's saved {@code questionId}, or null where that save returned none. */
		String earlyQuestionId;

		/** Whether the async shape's early {@code done} reached the wire. */
		boolean earlyDoneSent;

		/**
		 * Whether a {@link #saveAuditLog} call at an ordinary write site RETURNED. Returned rather than
		 * succeeded: that method swallows a persistence failure, so this says a row was attempted and
		 * not that one exists — see {@link #auditStreamedQueryIfUnrecorded} for why that is the useful
		 * reading. What it must never say is that an attempt which THREW was made, since the throw
		 * means no row, and the {@code finally} is then the only thing that will write one.
		 */
		boolean auditAttempted;

		void recordToken(String token) {
			answerSoFar.append(token);
			produced = true;
		}

		void recordOutput() {
			produced = true;
		}

		/**
		 * Records the pipeline's finished answer, and answers whether this was the FIRST time the
		 * ungrounded consumer fired — which is what the caller's at-most-once handling turns on.
		 *
		 * @return false where it had already fired, in which case nothing is recorded
		 */
		boolean recordAnswerOnce(ChartAnswer answer) {
			if (ungroundedSeen) {
				return false;
			}
			ungroundedSeen = true;
			pipelineAnswer = answer;
			produced = true;
			return true;
		}
	}

	/**
	 * Persists the audit row for one answer and returns its id as the client-facing
	 * {@code questionId}, or {@code null} when the save failed — audit failures are logged and never
	 * break the response, exactly as before the async-grounding split.
	 *
	 * <p>All four legacy search write sites go through here; conversation turns are audited by
	 * {@code ConversationServiceImpl.buildAudit}. The search sites are: the blocking
	 * {@code /search} handler, the streaming classic post-return path, the streaming async
	 * early-{@code done} path, and {@link #auditStreamedQueryIfUnrecorded}, which is the one that
	 * runs when a stream ended before any of the other three could (issue #450). Before issue #178
	 * the blocking site had its own copy of these setters, and the one expression that differed
	 * between the copies — how each derived {@code searchMode} — is the whole of that issue. The mode
	 * now travels on the answer, which left two identical copies; keeping them as copies would leave
	 * the next column added to this table present in one row shape and silently absent from the
	 * other, which is the same defect wearing a different field's name.
	 *
	 * <p>The mode is read off {@code answer}, never re-derived here, so the row states what the
	 * pipeline actually did rather than what a global property says at write time.
	 */
	private String saveAuditLog(User user, Patient patient, String question, ChartAnswer answer,
			long responseTimeMs) {
		ChartSearchAuditLog auditLog = new ChartSearchAuditLog();
		auditLog.setUser(user);
		auditLog.setPatient(patient);
		auditLog.setQuestion(question);
		auditLog.setAnswer(answer.getAnswer());
		auditLog.setReferenceCount(answer.getReferences().size());
		// Written from the answer, never re-derived here, for the reason the mode is: by the time this
		// runs the chart the slice was measured on is gone. A null slice files two nulls rather than
		// two zeros — see ChartAnswer.getReferenceSlice() for what the distinction is and why the
		// columns are nullable (issue #229). Note that setInputTokens/setOutputTokens below do NOT
		// follow that rule — they collapse a measured 0 to null — so this table is not uniform about
		// it and a reader must not generalise either convention to the other. Named rather than
		// located: a line count is a claim about layout that the next insertion falsifies, and this
		// one already had.
		ChartSearchAiUtils.ReferenceSlice referenceSlice = answer.getReferenceSlice();
		auditLog.setReferenceSliceRecords(referenceSlice == null ? null : referenceSlice.getRecords());
		auditLog.setReferenceSliceChars(referenceSlice == null ? null : referenceSlice.getCharacters());
		auditLog.setSearchMode(answer.getSearchMode());
		auditLog.setResponseTimeMs(responseTimeMs);
		auditLog.setInputTokens(answer.getInputTokens() > 0 ? answer.getInputTokens() : null);
		auditLog.setOutputTokens(answer.getOutputTokens() > 0 ? answer.getOutputTokens() : null);
		auditLog.setDateCreated(new Date());
		try {
			auditLogService.saveAuditLog(auditLog);
		}
		catch (Exception e) {
			// ERROR and not WARN: this is an unrecorded access to a patient's chart, and the answer
			// has been delivered either way, so the level is the only signal an operator gets that the
			// compliance trail has a hole in it (issue #450). Nothing here retries or fails the response.
			log.error("Failed to save audit log", e);
		}
		return auditLog.getAuditLogId() != null ? String.valueOf(auditLog.getAuditLogId()) : null;
	}

	/** Serializes the {@code done} event payload: the answer, the disclaimer, the references, the
	 *  questionId, and every statement {@link #putModuleStatements} writes — named rather than
	 *  enumerated, so this comment cannot fall behind that method's keys, which it already had. */
	private String doneEventJson(ChartAnswer answer, String questionId) throws IOException {
		Map<String, Object> doneData = new HashMap<String, Object>();
		doneData.put("answer", answer.getAnswer());
		doneData.put("disclaimer", DISCLAIMER);
		doneData.put("references", serializeReferences(answer.getReferences()));
		putModuleStatements(doneData, answer);
		if (questionId != null) {
			doneData.put("questionId", questionId);
		}
		return new ObjectMapper().writeValueAsString(doneData);
	}

	/** Test seam: production wires {@link ChartSearchService} via {@code Autowired}. */
	void setChartSearchService(ChartSearchService chartSearchService) {
		this.chartSearchService = chartSearchService;
	}

	/** Test seam: production wires {@link AuditLogService} via {@code Autowired}. */
	void setAuditLogService(AuditLogService auditLogService) {
		this.auditLogService = auditLogService;
	}

	/** Test seam: production wires {@link PatientAccessCheck} via {@code Autowired}. */
	void setPatientAccessCheck(PatientAccessCheck patientAccessCheck) {
		this.patientAccessCheck = patientAccessCheck;
	}

	/** Test seam: production wires {@link DrugReferenceService} via {@code Autowired}. */
	void setDrugReferenceService(DrugReferenceService drugReferenceService) {
		this.drugReferenceService = drugReferenceService;
	}

	/** Test seam: production wires {@link ClinicalAnswerProviderRegistry} via {@code Autowired}. */
	void setProviderRegistry(ClinicalAnswerProviderRegistry providerRegistry) {
		this.providerRegistry = providerRegistry;
	}

	/** Test seam: production wires {@link ConversationService} via {@code Autowired}. */
	void setConversationService(ConversationService conversationService) {
		this.conversationService = conversationService;
	}

	/** Test seam: production wires {@link HubProfileService} via {@link Autowired}. */
	void setHubProfileService(org.openmrs.module.chartsearchai.api.impl.HubProfileService hubProfileService) {
		this.hubProfileService = hubProfileService;
	}

	/** Test seam: production uses the default instance constructed above. */
	void setPreemptionRegistry(TurnPreemptionRegistry preemptionRegistry) {
		this.preemptionRegistry = preemptionRegistry;
	}

	/**
	 * Close the active conversation for the selected provider/mode and open a fresh one.
	 *
	 * <pre>
	 * POST /ws/rest/v1/chartsearchai/chat/new
	 * { "patient": "...", "provider": "bundled|hub", "mode": "query_scoped?" }
	 * </pre>
	 */
	@RequestMapping(value = "/chat/new", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Object> chatNew(@RequestBody Map<String, String> body) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		PatientResolution resolved = resolvePatient(body == null ? null : body.get("patient"));
		if (resolved.hasError()) {
			return new ResponseEntity<Object>(errorResponse(resolved.errorMessage), resolved.errorStatus);
		}
		String providerId = resolveProviderId(body);
		ProviderMode mode = resolveMode(body);
		ClinicalConversation conversation;
		try {
			conversation = startNewConversation(resolved.patient, providerId, mode);
		}
		catch (ProviderUnavailableException e) {
			Map<String, Object> error = new LinkedHashMap<String, Object>();
			error.put("error", e.getMessage());
			error.put("problemCode", e.getProblemCode());
			return new ResponseEntity<Object>(error, HttpStatus.BAD_REQUEST);
		}
		Map<String, Object> response = new LinkedHashMap<String, Object>();
		response.put("session", conversation.getUuid());
		response.put("provider", conversation.getProviderId());
		response.put("mode", conversation.getProviderMode());
		response.put("messages", Collections.emptyList());
		return new ResponseEntity<Object>(response, HttpStatus.OK);
	}

	/**
	 * Reload an existing conversation's turns for the authenticated user. {@code session} is
	 * optional: a fresh page load has no client-side session to send, only the patient it's
	 * looking at, so an omitted session falls back to the caller's own latest active conversation
	 * on an enabled provider for that patient (see {@link #buildChatHistoryResponse}).
	 *
	 * <pre>
	 * GET /ws/rest/v1/chartsearchai/chat?patient=...&amp;session=...?
	 * </pre>
	 */
	@RequestMapping(value = "/chat", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> getChat(
			// Not required at the binding: a missing patient is the handler's 400, as on /chartalerts,
			// where Spring's refusal would reach handleUnexpected as a 500.
			@RequestParam(value = "patient", required = false) String patientUuid,
			@RequestParam(value = "session", required = false) String sessionUuid) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);
		PatientResolution resolved = resolvePatient(patientUuid);
		if (resolved.hasError()) {
			return new ResponseEntity<Object>(errorResponse(resolved.errorMessage), resolved.errorStatus);
		}
		return buildChatHistoryResponse(resolved.patient, sessionUuid);
	}

	/**
	 * Resolves which conversation to show — by explicit session, or the caller's latest active
	 * conversation on an enabled provider for this patient when session is omitted — and serializes its turns, including
	 * each assistant turn's full persisted answer envelope (references, blocks, safety warnings,
	 * confidence, answer validation, In-Depth) so a reload restores exactly what was on screen
	 * before it, not just the bare answer text. Package-private for unit tests.
	 */
	ResponseEntity<Object> buildChatHistoryResponse(Patient patient, String sessionUuid) {
		ClinicalConversation conversation;
		if (sessionUuid != null && !sessionUuid.trim().isEmpty()) {
			conversation = conversationService.getByUuid(sessionUuid.trim());
			if (conversation == null || !patient.equals(conversation.getPatient())) {
				return new ResponseEntity<Object>(errorResponse("Conversation not found"), HttpStatus.NOT_FOUND);
			}
		}
		else {
			conversation = conversationService.getLatestActiveConversation(patient);
			if (conversation != null && providerRegistry != null
					&& !providerRegistry.enabledProviderIds().contains(conversation.getProviderId())) {
				conversation = null;
			}
			if (conversation == null) {
				// Nobody has asked anything yet for this patient — a normal empty state, not an
				// error (the caller has no session to have gotten wrong).
				Map<String, Object> empty = new LinkedHashMap<String, Object>();
				empty.put("session", null);
				empty.put("provider", null);
				empty.put("mode", null);
				empty.put("messages", Collections.emptyList());
				return new ResponseEntity<Object>(empty, HttpStatus.OK);
			}
		}
		List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
		for (ClinicalConversationTurn turn : conversationService.getTurns(conversation)) {
			Map<String, Object> user = new LinkedHashMap<String, Object>();
			user.put("role", "user");
			user.put("content", turn.getQuestion());
			user.put("messageId", turn.getRequestId());
			if (turn.getStartedAt() != null) {
				user.put("createdAt", turn.getStartedAt().getTime());
			}
			messages.add(user);
			if (turn.getAnswerText() != null || turn.getTerminalState() != null) {
				Map<String, Object> assistant = new LinkedHashMap<String, Object>();
				Map<String, Object> payload = parseProviderPayload(turn.getProviderPayload());
				if (payload != null) {
					assistant.putAll(payload);
				}
				assistant.put("role", "assistant");
				assistant.put("content", turn.getAnswerText() == null ? "" : turn.getAnswerText());
				assistant.put("messageId", turn.getUuid());
				assistant.put("terminalState", turn.getTerminalState());
				assistant.put("problemCode", turn.getProblemCode());
				if (turn.getCompletedAt() != null) {
					assistant.put("createdAt", turn.getCompletedAt().getTime());
				}
				if (turn.getAuditLog() != null) {
					assistant.put("auditLogId", turn.getAuditLog().getAuditLogId());
				}
				messages.add(assistant);
			}
		}
		Map<String, Object> response = new LinkedHashMap<String, Object>();
		response.put("session", conversation.getUuid());
		response.put("provider", conversation.getProviderId());
		response.put("mode", conversation.getProviderMode());
		response.put("messages", messages);
		return new ResponseEntity<Object>(response, HttpStatus.OK);
	}

	private Map<String, Object> parseProviderPayload(String json) {
		if (json == null || json.trim().isEmpty()) {
			return null;
		}
		try {
			return new ObjectMapper().readValue(json, new TypeReference<Map<String, Object>>() {});
		}
		catch (IOException e) {
			log.warn("Could not parse a persisted turn's provider payload; restoring bare content only", e);
			return null;
		}
	}

	/**
	 * Provider-neutral streaming chat turn. Emits canonical lifecycle SSE event names
	 * ({@code turn_started}, {@code answer_delta}, {@code answer_done}, …). Bundled
	 * {@code /search/stream} remains available for the legacy token/thinking/done wire.
	 *
	 * <pre>
	 * POST /ws/rest/v1/chartsearchai/chat/stream
	 * { "patient": "...", "question": "...", "provider": "bundled|hub",
	 *   "mode": "query_scoped?", "profile": "hub-preset?", "session": "uuid?",
	 *   "ephemeral": "boolean?", "inDepth": "boolean?" }
	 * </pre>
	 */
	@RequestMapping(value = "/chat/stream", method = RequestMethod.POST)
	public void chatStream(@RequestBody Map<String, ?> body, HttpServletResponse response)
			throws IOException {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);

		String patientUuid = stringField(body, "patient");
		String question = asTyped(stringField(body, "question"));
		if (patientUuid == null || patientUuid.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "patient is required");
			return;
		}
		if (question == null || question.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "question is required");
			return;
		}
		if (question.length() > MAX_QUESTION_LENGTH) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
					"question exceeds maximum length of " + MAX_QUESTION_LENGTH + " characters");
			return;
		}
		String sanitizedQuestion = CONTROL_CHARS.matcher(question).replaceAll("");
		if (sanitizedQuestion.trim().isEmpty()) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "question is required");
			return;
		}
		String sanitizationError = validateQuestion(sanitizedQuestion);
		if (sanitizationError != null) {
			writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, sanitizationError);
			return;
		}

		PatientResolution resolved = resolvePatient(patientUuid);
		if (resolved.hasError()) {
			writeJsonError(response, resolved.errorStatus.value(), resolved.errorMessage);
			return;
		}
		User user = Context.getAuthenticatedUser();
		ResponseEntity<Object> rateLimitError = checkRateLimit(user);
		if (rateLimitError != null) {
			writeJsonError(response, 429, "Rate limit exceeded");
			return;
		}

		String providerId = resolveProviderId(body);
		ProviderMode mode = resolveMode(body);
		String profileId = stringField(body, "profile");
		String sessionUuid = stringField(body, "session");
		boolean ephemeral = booleanFlag(body, "ephemeral");
		Boolean inDepth = optionalBooleanFlag(body, "inDepth");
		AccountContext accountContext = AccountContext.fromSession(Context.getUserContext());

		HttpServletResponse unwrapped = response;
		while (unwrapped instanceof HttpServletResponseWrapper) {
			javax.servlet.ServletResponse inner = ((HttpServletResponseWrapper) unwrapped).getResponse();
			if (inner instanceof HttpServletResponse) {
				unwrapped = (HttpServletResponse) inner;
			} else {
				break;
			}
		}
		response.setContentType("text/event-stream");
		response.setCharacterEncoding("UTF-8");
		response.setHeader("Cache-Control", "no-cache");
		response.setHeader("X-Accel-Buffering", "no");
		response.setHeader("Connection", "keep-alive");
		unwrapped.setBufferSize(0);
		final OutputStream out = unwrapped.getOutputStream();
		unwrapped.flushBuffer();

		streamProviderTurn(out, resolved.patient, sanitizedQuestion, providerId, mode, profileId,
				sessionUuid, accountContext, ephemeral, inDepth, KEEP_ALIVE_INTERVAL_MS);
	}

	/**
	 * Orchestrates one provider turn: resolve provider (no silent fallback), open/reuse a
	 * provider-bound conversation (unless {@code ephemeral}), execute, persist/audit, and relay
	 * canonical SSE events. Package-private for unit tests.
	 */
	void streamProviderTurn(OutputStream out, Patient patient, String question, String providerId,
			ProviderMode mode, String profileId, String conversationUuid, AccountContext accountContext) {
		streamProviderTurn(out, patient, question, providerId, mode, profileId, conversationUuid,
				accountContext, false, null, KEEP_ALIVE_INTERVAL_MS);
	}

	/** Per-call interval seam, matching the legacy stream's keep-alive tests. */
	void streamProviderTurn(OutputStream out, Patient patient, String question, String providerId,
			ProviderMode mode, String profileId, String conversationUuid, AccountContext accountContext,
			long keepAliveIntervalMillis) {
		streamProviderTurn(out, patient, question, providerId, mode, profileId, conversationUuid,
				accountContext, false, null, keepAliveIntervalMillis);
	}

	private void streamProviderTurn(OutputStream out, Patient patient, String question, String providerId,
			ProviderMode mode, String profileId, String conversationUuid, AccountContext accountContext,
			boolean ephemeral, Boolean inDepth, long keepAliveIntervalMillis) {
		final SseKeepAlive keepAlive = SseKeepAlive.start(out, keepAliveIntervalMillis);
		final java.io.Closeable stopKeepAlive = keepAlive::stop;
		final Map<TurnEventType, WholeCodePoints> textChannels = new java.util.EnumMap<>(TurnEventType.class);
		textChannels.put(TurnEventType.ANSWER_DELTA, new WholeCodePoints());
		textChannels.put(TurnEventType.REASONING_DELTA, new WholeCodePoints());
		textChannels.put(TurnEventType.PRELIMINARY_DELTA, new WholeCodePoints());
		ClinicalConversation conversation = null;
		TurnCancellation cancellation = null;
		ClinicalConversationTurn startedTurn = null;
		final DeliveredAnswer delivered = new DeliveredAnswer();
		ProviderMode resolvedMode = mode;
		boolean persisted = false;
		boolean providerStarted = false;
		String requestId = UUID.randomUUID().toString();
		long startNs = System.nanoTime();
		try {
			ClinicalAnswerProvider provider;
			try {
				provider = providerRegistry.require(providerId);
				resolvedMode = resolveProviderMode(provider, mode);
			}
			catch (ProviderUnavailableException e) {
				writeSseEvent(out, TurnEventType.TURN_STARTED.getWireName(), "{}");
				writeSseEvent(out, TurnEventType.TURN_ERROR.getWireName(),
						problemCodeJson(e.getProblemCode()));
				return;
			}
			String resolvedProfileId = profileId == null ? null : profileId.trim();
			if (HubClinicalAnswerProvider.PROVIDER_ID.equals(providerId)
					&& (resolvedProfileId == null || resolvedProfileId.isEmpty())) {
				if (hubProfileService == null) {
					writeSseEvent(out, TurnEventType.TURN_STARTED.getWireName(), "{}");
					writeSseEvent(out, TurnEventType.TURN_ERROR.getWireName(),
							problemCodeJson("profile_required"));
					return;
				}
				try {
					resolvedProfileId = hubProfileService.resolveDefaultProfileId();
				}
				catch (Exception e) {
					log.warn("Could not resolve default Hub profile: {}", e.getMessage());
					resolvedProfileId = null;
				}
				if (resolvedProfileId == null || resolvedProfileId.trim().isEmpty()) {
					writeSseEvent(out, TurnEventType.TURN_STARTED.getWireName(), "{}");
					writeSseEvent(out, TurnEventType.TURN_ERROR.getWireName(),
							problemCodeJson("profiles_unavailable"));
					return;
				}
			}

			final String messageId;
			final List<PriorClinicalTurn> prior;
			final String conversationIdForProvider;
			if (ephemeral) {
				messageId = UUID.randomUUID().toString();
				prior = Collections.emptyList();
				conversationIdForProvider = null;
				cancellation = new TurnCancellation();
			}
			else {
				conversation = resolveConversation(patient, providerId, resolvedMode, conversationUuid);
				startedTurn = conversationService.startTurn(conversation, requestId, question);
				messageId = startedTurn.getUuid();
				prior = conversationService.priorClinicalTurns(conversation);
				conversationIdForProvider = conversation.getUuid();
				// A new turn starting for this conversation IS the preempt signal — it cancels
				// whichever turn currently holds that conversation's slot (see TurnPreemptionRegistry),
				// forcibly closing that turn's open hub connection instead of letting it run to the
				// hub's own completion after the browser has already moved on.
				cancellation = preemptionRegistry.begin(conversation.getUuid(),
						startedTurn.getOrdinal() == null ? 0 : startedTurn.getOrdinal());
			}
			final ClinicalConversation activeConversation = conversation;
			final ClinicalConversationTurn turn = startedTurn;
			TurnRequest request = new TurnRequest(patient, question, conversationIdForProvider,
					requestId, resolvedMode, resolvedProfileId, prior, accountContext, inDepth);

			cancellation.bindCloseable(stopKeepAlive);
			final TurnCancellation activeCancellation = cancellation;
			final java.util.concurrent.atomic.AtomicReference<TurnEvent> terminalEvent =
					new java.util.concurrent.atomic.AtomicReference<>();
			providerStarted = true;

			TurnResult result = provider
					.execute(request,
							event -> {
								// Once THIS turn is the one being cancelled, its browser connection is
								// already gone by definition — that is what cancellation means. Writing
								// to it would only throw and abort execute() before it can return a
								// result to persist (see HubClinicalAnswerProvider's partial-answer
								// completion), so drop silently rather than propagate.
								if (activeCancellation.isCancelled()) {
									return;
								}
								// Completion carries the persisted audit identity used by live feedback.
								if (event.getType().isTerminal()) {
									terminalEvent.compareAndSet(null, event);
									return;
								}
								TurnEvent outgoing = withTurnMetadata(event, accountContext);
								delivered.record(outgoing);
								try {
									writeTurnEventOrThrow(out, outgoing, activeConversation, turn,
											messageId, null, textChannels);
								}
								catch (RuntimeException e) {
									// A refused write means the client left: cancel, so the provider keeps
									// what it answered. A persistence failure is not that: the client is
									// still here and gets the provider's error for it, not silence.
									if (e instanceof ClientDisconnectedException) {
										activeCancellation.cancel();
									}
									throw e;
								}
							},
							cancellation)
					.toCompletableFuture().get();
			long responseTimeMs = (System.nanoTime() - startNs) / 1_000_000L;
			Integer auditLogId = null;
			if (ephemeral) {
				TurnResult settled = withTurnMetadata(delivered.attachTo(result), accountContext);
				AnswerEnvelope settledAnswer = settled.getAnswer() != null
						? settled.getAnswer() : settled.getDeliveredAnswer();
				auditLogId = saveEphemeralAuditLog(Context.getAuthenticatedUser(), patient, question,
						providerId, resolvedMode, requestId, settledAnswer, responseTimeMs);
				persisted = true;
			}
			else {
				ClinicalConversationTurn completedTurn = conversationService.finishTurn(turn,
						withTurnMetadata(delivered.attachTo(result), accountContext), responseTimeMs);
				persisted = true;
				if (completedTurn.getAuditLog() != null) {
					auditLogId = completedTurn.getAuditLog().getAuditLogId();
				}
			}
			if (!activeCancellation.isCancelled() && terminalEvent.get() != null) {
				writeTurnEventOrThrow(out, withTurnMetadata(terminalEvent.get(), accountContext),
						activeConversation, turn, messageId, auditLogId, textChannels);
			}
		}
		catch (Exception e) {
			// A broken response can interrupt execute before it returns its terminal result.
			// Settle the stored turn before abandoning the connection; do not persist twice.
			boolean brokenResponse = e instanceof ClientDisconnectedException
					|| e.getCause() instanceof ClientDisconnectedException;
			if (!persisted) {
				if (ephemeral && providerStarted) {
					saveEphemeralAuditLog(Context.getAuthenticatedUser(), patient, question,
							providerId, resolvedMode, requestId, delivered.answer(),
							(System.nanoTime() - startNs) / 1_000_000L);
				}
				else if (startedTurn != null) {
					String problem = cancellation != null && cancellation.isCancelled()
							|| brokenResponse ? "cancelled" : "provider_failure";
					try {
						conversationService.finishTurn(startedTurn,
								TurnResult.error(providerId, resolvedMode, problem, delivered.answer()),
								(System.nanoTime() - startNs) / 1_000_000L);
					}
					catch (RuntimeException persistenceError) {
						log.error("Could not settle interrupted provider turn {}", startedTurn.getUuid(),
								persistenceError);
					}
				}
			}
			if (cancellation != null && cancellation.isCancelled()) {
				return;
			}
			if (brokenResponse) {
				log.debug("Provider chat stream ended due to client disconnect");
				return;
			}
			log.error("Provider chat stream failed for patient [id={}]", patient.getPatientId(), e);
			try {
				writeSseEvent(out, TurnEventType.TURN_ERROR.getWireName(),
						problemCodeJson("provider_failure"));
			}
			catch (IOException | RuntimeException ignored) {
				log.debug("Could not send turn_error after provider failure");
			}
		}
		finally {
			keepAlive.stop();
			if (cancellation != null) {
				cancellation.unbindCloseable(stopKeepAlive);
				if (conversation != null) {
					preemptionRegistry.end(conversation.getUuid(), cancellation);
				}
			}
		}
	}

	/**
	 * What a provider turn has sent its client, for the audit row of a turn that then fails. Recorded
	 * BEFORE each frame is written, as {@link StreamAuditState#recordToken} is, so a fragment whose write
	 * the client refused is still on the record. The last answer envelope sent outranks the deltas,
	 * which only stand in for an answer that never arrived whole. Synchronized because a provider may
	 * deliver events on its own thread while a failed request thread reads the answer.
	 */
	private static final class DeliveredAnswer {

		private final StringBuilder deltas = new StringBuilder();

		private AnswerEnvelope envelope;

		synchronized void record(TurnEvent event) {
			if (event.getType() == TurnEventType.ANSWER_DELTA && event.getTextDelta() != null) {
				deltas.append(event.getTextDelta());
			}
			else if (event.getAnswer() != null) {
				envelope = event.getAnswer();
			}
		}

		/** The answer the client has, or {@code null} when nothing of one was sent. */
		synchronized AnswerEnvelope answer() {
			if (envelope != null) {
				return envelope;
			}
			return deltas.length() == 0 ? null
					: AnswerEnvelope.fromPayload(Collections.singletonMap("answer", deltas.toString()));
		}

		/** A failed result carrying the answer the client has, unless the provider supplied one. */
		TurnResult attachTo(TurnResult result) {
			if (result.getTerminalState() != TurnEventType.TURN_ERROR || result.getDeliveredAnswer() != null) {
				return result;
			}
			return TurnResult.error(result.getProviderId(), result.getMode(), result.getProblemCode(), answer());
		}
	}

	/** Package-private test seam — {@code ResolveConversationTest} exercises this directly rather
	 *  than through the full SSE streaming path. */
	ClinicalConversation resolveConversation(Patient patient, String providerId,
			ProviderMode mode, String conversationUuid) {
		if (conversationUuid != null && !conversationUuid.trim().isEmpty()) {
			ClinicalConversation existing = conversationService.getByUuid(conversationUuid.trim());
			if (existing != null && patient.equals(existing.getPatient())
					&& providerId.equals(existing.getProviderId())
					&& ClinicalConversation.STATUS_ACTIVE.equals(existing.getStatus())
					&& (mode == null || mode.getWireName().equals(existing.getProviderMode()))) {
				return existing;
			}
		}
		return conversationService.openOrCreate(patient, providerId, mode);
	}

	/** Resolve and persist a new provider-bound conversation with the same mode semantics as chat. */
	ClinicalConversation startNewConversation(Patient patient, String providerId,
			ProviderMode requestedMode) {
		ClinicalAnswerProvider provider = providerRegistry.require(providerId);
		return conversationService.startNew(patient, providerId,
				resolveProviderMode(provider, requestedMode));
	}

	private ProviderMode resolveProviderMode(ClinicalAnswerProvider provider,
			ProviderMode requestedMode) {
		if (requestedMode != null) {
			if (!provider.modes().contains(requestedMode)) {
				throw new ProviderUnavailableException("unsupported_mode", "The selected provider does not support this mode.");
			}
			return requestedMode;
		}
		return provider.modes().isEmpty() ? ProviderMode.QUERY_SCOPED : provider.modes().get(0);
	}

	/**
	 * A bundled envelope projects only what the api module can serialize. The module's answer-limit
	 * statements ({@code misattributedOrderCitations}, {@code unstatedFindingSeverities},
	 * {@code conditionRuleCoverage}, {@code interactionPairs}, {@code activeOrderClaims}) and the wire
	 * shape of the safety chips live in {@link #putModuleStatements}; references use
	 * {@link #serializeReferences}. Publish both here as {@code /search} and {@code /search/stream} do,
	 * from the {@link ChartAnswer} the envelope carries, so the provider stream and the persisted turn
	 * state the same facts as the legacy stream. Account metadata comes from the request snapshot,
	 * never the provider's response, and is preserved with both providers' answers for evaluation.
	 */
	private AnswerEnvelope withTurnMetadata(AnswerEnvelope envelope, AccountContext accountContext) {
		if (envelope == null) {
			return envelope;
		}
		Map<String, Object> payload = new LinkedHashMap<String, Object>(envelope.getPayload());
		if (envelope.getSource() != null) {
			payload.put("references", serializeReferences(envelope.getSource().getReferences()));
			putModuleStatements(payload, envelope.getSource());
		}
		payload.put("accountContext", accountContext.toPayload());
		return AnswerEnvelope.fromPayload(payload, envelope.getSource());
	}

	private TurnEvent withTurnMetadata(TurnEvent event, AccountContext accountContext) {
		if (event.getAnswer() == null) {
			return event;
		}
		return TurnEvent.withAnswer(event.getType(), event.getSequence(), event.getProviderId(),
				withTurnMetadata(event.getAnswer(), accountContext));
	}

	private TurnResult withTurnMetadata(TurnResult result, AccountContext accountContext) {
		if (result.getAnswer() == null) {
			return result;
		}
		return TurnResult.done(result.getProviderId(), result.getMode(), withTurnMetadata(result.getAnswer(), accountContext));
	}

	/**
	 * Persists what the event carries when writing a conversation turn, then writes it. The
	 * persistence failure propagates as itself; only a failure of the write, whatever its type, is
	 * the client going away.
	 */
	private void writeTurnEventOrThrow(OutputStream out, TurnEvent event,
			ClinicalConversation conversation, ClinicalConversationTurn turn, String messageId,
			Integer auditLogId, Map<TurnEventType, WholeCodePoints> textChannels) {
		if (turn != null) {
			persistCheckedAnswer(event, turn);
		}
		try {
			writeTurnEvent(out, event, conversation, turn, messageId, auditLogId, textChannels);
		}
		catch (IOException | RuntimeException e) {
			log.debug("Client disconnected during provider turn event {}", event.getType());
			throw new ClientDisconnectedException(e);
		}
	}

	private void persistCheckedAnswer(TurnEvent event, ClinicalConversationTurn turn) {
		TurnEventType type = event.getType();
		if ((type == TurnEventType.ANSWER_VALIDATION || type == TurnEventType.INDEPTH_ERROR)
				&& event.getAnswer() != null) {
			// The composer becomes available after review while In-Depth may still run. Persist only
			// the already checked/edited envelope, including its interrupted In-Depth outcome.
			conversationService.recordCheckedAnswer(turn, event.getAnswer());
		}
	}

	private void writeTurnEvent(OutputStream out, TurnEvent event, ClinicalConversation conversation,
			ClinicalConversationTurn turn, String messageId, Integer auditLogId,
			Map<TurnEventType, WholeCodePoints> textChannels) throws IOException {
		TurnEventType type = event.getType();
		String wire = type.getWireName();
		WholeCodePoints textChannel = textChannels.get(type);
		if (textChannel != null) {
			String text = textChannel.take(event.getTextDelta() == null ? "" : event.getTextDelta());
			if (text != null) writeSseEvent(out, wire, text);
			return;
		}
		if (type == TurnEventType.TURN_ERROR) {
			writeSseEvent(out, wire, problemCodeJson(event.getProblemCode()));
			return;
		}
		String sessionUuid = conversation == null ? null : conversation.getUuid();
		if (type == TurnEventType.TURN_STARTED) {
			Map<String, Object> payload = new LinkedHashMap<String, Object>();
			payload.put("session", sessionUuid);
			payload.put("messageId", messageId);
			payload.put("provider", event.getProviderId());
			writeSseEvent(out, wire, new ObjectMapper().writeValueAsString(payload));
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<String, Object>();
		AnswerEnvelope answer = event.getAnswer();
		if (answer != null) {
			payload.putAll(answer.getPayload());
		}
		payload.put("session", sessionUuid);
		payload.put("messageId", messageId);
		payload.put("provider", event.getProviderId());
		payload.put("disclaimer", DISCLAIMER);
		Integer resolvedAuditLogId = auditLogId != null ? auditLogId
				: (turn != null && turn.getAuditLog() != null ? turn.getAuditLog().getAuditLogId() : null);
		if (resolvedAuditLogId != null) {
			payload.put("auditLogId", resolvedAuditLogId);
		}
		writeSseEvent(out, wire, new ObjectMapper().writeValueAsString(payload));
	}

	private static String problemCodeJson(String problemCode) throws IOException {
		Map<String, Object> payload = new LinkedHashMap<String, Object>();
		payload.put("problemCode", problemCode);
		return new ObjectMapper().writeValueAsString(payload);
	}

	private String resolveProviderId(Map<String, ?> body) {
		String providerId = stringField(body, "provider");
		if (providerId == null || providerId.trim().isEmpty()) {
			return providerRegistry.getDefaultProviderId();
		}
		return providerId.trim();
	}

	/**
	 * The caller's EXPLICIT mode override, or {@code null} when unspecified. Mode is a deployment
	 * setting ({@code chartsearchai.chartMode}), not something callers normally send — {@code null}
	 * here lets {@link #streamProviderTurn}'s {@code resolvedMode} use the provider's configured
	 * mode. A request-layer default would conflict with providers configured for another supported
	 * mode. Package-private for {@code ProviderRestContractTest}.
	 */
	ProviderMode resolveMode(Map<String, ?> body) {
		String mode = stringField(body, "mode");
		if (mode == null || mode.trim().isEmpty()) {
			return null;
		}
		try {
			return ProviderMode.fromWireName(mode.trim());
		}
		catch (IllegalArgumentException e) {
			throw new InvalidProviderModeException(e.getMessage());
		}
	}

	private boolean isBundledSystemProviderActive() {
		if (providerRegistry == null) {
			return true;
		}
		return ChartSearchAiConstants.DEFAULT_PROVIDER.equals(providerRegistry.getDefaultProviderId());
	}

	private static String stringField(Map<String, ?> body, String key) {
		if (body == null) {
			return null;
		}
		Object value = body.get(key);
		if (value == null) {
			return null;
		}
		return value instanceof String ? (String) value : String.valueOf(value);
	}

	private static boolean booleanFlag(Map<String, ?> body, String key) {
		if (body == null) {
			return false;
		}
		Object value = body.get(key);
		if (value instanceof Boolean) {
			return ((Boolean) value).booleanValue();
		}
		return value instanceof String && "true".equalsIgnoreCase(((String) value).trim());
	}

	private static Boolean optionalBooleanFlag(Map<String, ?> body, String key) {
		if (body == null) {
			return null;
		}
		Object value = body.get(key);
		if (value == null) {
			return null;
		}
		if (value instanceof Boolean) {
			return (Boolean) value;
		}
		if (value instanceof String) {
			String trimmed = ((String) value).trim();
			if ("true".equalsIgnoreCase(trimmed)) {
				return Boolean.TRUE;
			}
			if ("false".equalsIgnoreCase(trimmed)) {
				return Boolean.FALSE;
			}
		}
		return null;
	}

	private Integer saveEphemeralAuditLog(User user, Patient patient, String question,
			String providerId, ProviderMode mode, String requestId, AnswerEnvelope answer,
			long responseTimeMs) {
		if (auditLogService == null) {
			return null;
		}
		ChartSearchAuditLog auditLog = ConversationServiceImpl.buildProviderAuditLog(user, patient,
				question, providerId, mode == null ? null : mode.getWireName(), null, requestId,
				answer, responseTimeMs, new Date());
		try {
			auditLogService.saveAuditLog(auditLog);
		}
		catch (Exception e) {
			log.error("Failed to save ephemeral audit log", e);
			return null;
		}
		return auditLog.getAuditLogId();
	}

	static final class InvalidProviderModeException extends IllegalArgumentException {

		private static final long serialVersionUID = 1L;

		InvalidProviderModeException(String message) {
			super(message);
		}
	}

	void setDrugSafetyValidator(DrugSafetyValidator drugSafetyValidator) {
		this.drugSafetyValidator = drugSafetyValidator;
	}

	/** Test seam: production wires {@link LocalLlmEngine} via {@code Autowired}. */
	void setLocalLlmEngine(LocalLlmEngine localLlmEngine) {
		this.localLlmEngine = localLlmEngine;
	}

	@RequestMapping(value = "/auditlog", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Object> getAuditLogs(
			@RequestParam(value = "patient", required = false) String patientUuid,
			@RequestParam(value = "user", required = false) String userUuid,
			@RequestParam(value = "fromDate", required = false) Long fromDateMs,
			@RequestParam(value = "toDate", required = false) Long toDateMs,
			@RequestParam(value = "startIndex", required = false) Integer startIndex,
			@RequestParam(value = "limit", required = false) Integer limit) {

		Context.requirePrivilege(ChartSearchAiConstants.PRIV_VIEW_AUDIT_LOGS);

		Patient patient = null;
		if (patientUuid != null && !patientUuid.trim().isEmpty()) {
			patient = Context.getPatientService().getPatientByUuid(patientUuid);
			if (patient == null) {
				return new ResponseEntity<Object>(
						errorResponse("Patient not found"), HttpStatus.NOT_FOUND);
			}
		}

		User user = null;
		if (userUuid != null && !userUuid.trim().isEmpty()) {
			user = Context.getUserService().getUserByUuid(userUuid);
			if (user == null) {
				return new ResponseEntity<Object>(
						errorResponse("User not found"), HttpStatus.NOT_FOUND);
			}
		}

		Date fromDate = fromDateMs != null ? new Date(fromDateMs) : null;
		Date toDate = toDateMs != null ? new Date(toDateMs) : null;

		List<ChartSearchAuditLog> logs = auditLogService.getAuditLogs(patient, user, fromDate, toDate,
				startIndex, limit);
		Long totalCount = auditLogService.getAuditLogCount(patient, user, fromDate, toDate);

		List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
		for (ChartSearchAuditLog auditLog : logs) {
			Map<String, Object> entry = new HashMap<String, Object>();
			entry.put("auditLogId", auditLog.getAuditLogId());
			entry.put("user", auditLog.getUser() != null ? auditLog.getUser().getUuid() : null);
			entry.put("username", auditLog.getUser() != null ? auditLog.getUser().getUsername() : null);
			entry.put("patient", auditLog.getPatient() != null ? auditLog.getPatient().getUuid() : null);
			entry.put("question", auditLog.getQuestion());
			entry.put("answer", auditLog.getAnswer());
			entry.put("referenceCount", auditLog.getReferenceCount());
			// The prompt COST beside the answer's USE of it: referenceCount is what the answer
			// PUBLISHED — since issue #305 that can include a citation the module attached, so it is
			// not a count of what the model cited; these two are the reference material put in front of the model, most of which
			// is never cited. Published here because the point of issue #229 is that the size was
			// unreadable without a log level nobody can durably set.
			entry.put("referenceSliceRecords", auditLog.getReferenceSliceRecords());
			entry.put("referenceSliceChars", auditLog.getReferenceSliceChars());
			entry.put("searchMode", auditLog.getSearchMode());
			// Conversation turns' attribution: providerId separates a relayed turn's unknown mode
			// from an unfinished query's, which /search and /search/stream rows leave null.
			entry.put("providerId", auditLog.getProviderId());
			entry.put("providerMode", auditLog.getProviderMode());
			entry.put("conversationUuid", auditLog.getConversationUuid());
			entry.put("requestId", auditLog.getRequestId());
			entry.put("responseTimeMs", auditLog.getResponseTimeMs());
			entry.put("inputTokens", auditLog.getInputTokens());
			entry.put("outputTokens", auditLog.getOutputTokens());
			entry.put("dateCreated", auditLog.getDateCreated() != null
					? auditLog.getDateCreated().getTime() : null);
			entry.put("rating", auditLog.getRating());
			entry.put("feedbackComment", auditLog.getFeedbackComment());
			results.add(entry);
		}

		Map<String, Object> response = new HashMap<String, Object>();
		response.put("results", results);
		response.put("totalCount", totalCount);

		return new ResponseEntity<Object>(response, HttpStatus.OK);
	}

	@RequestMapping(value = "/feedback", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Object> submitFeedback(@RequestBody Map<String, Object> body) {
		Context.requirePrivilege(ChartSearchAiConstants.PRIV_QUERY_PATIENT_DATA);

		String validationError = validateFeedbackInput(body);
		if (validationError != null) {
			return new ResponseEntity<Object>(
					errorResponse(validationError), HttpStatus.BAD_REQUEST);
		}

		Integer auditLogId = Integer.valueOf(body.get("questionId").toString());
		String rating = body.get("rating").toString();
		String comment = sanitizeFeedbackComment(
				body.get("comment") != null ? body.get("comment").toString() : null);

		ChartSearchAuditLog auditLog = auditLogService.getAuditLog(auditLogId);
		User user = Context.getAuthenticatedUser();
		if (auditLog == null || auditLog.getUser() == null || !auditLog.getUser().equals(user)) {
			return new ResponseEntity<Object>(
					errorResponse("Question not found"), HttpStatus.NOT_FOUND);
		}

		auditLog.setRating(rating);
		auditLog.setFeedbackComment(comment);
		auditLogService.saveAuditLog(auditLog);

		Map<String, Object> response = new HashMap<String, Object>();
		response.put("success", true);
		return new ResponseEntity<Object>(response, HttpStatus.OK);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	@ResponseBody
	public ResponseEntity<Object> handleBadRequest(HttpMessageNotReadableException ex) {
		return new ResponseEntity<Object>(
				errorResponse("Invalid request body. Expected JSON with 'patient' and 'question' fields."),
				HttpStatus.BAD_REQUEST);
	}

	@ExceptionHandler(InvalidProviderModeException.class)
	@ResponseBody
	public ResponseEntity<Object> handleInvalidProviderMode(InvalidProviderModeException ex) {
		return new ResponseEntity<Object>(errorResponse(ex.getMessage()), HttpStatus.BAD_REQUEST);
	}

	/**
	 * Maps an authorization failure to a proper status with a clean body. Without this, the framework
	 * serializes the thrown exception as an HTTP 200 carrying a full stack trace — both a misleading
	 * status and an information leak. 401 when the caller is unauthenticated; 403 when authenticated
	 * but lacking the privilege.
	 *
	 * <p>Catches both auth-failure types because they are siblings under {@code APIException}, not one
	 * hierarchy: every endpoint's up-front {@link Context#requirePrivilege} gate throws
	 * {@link ContextAuthenticationException} (the active path here, since this controller authorizes
	 * programmatically rather than with {@code @Authorized}), while the {@code @Authorized} AOP throws
	 * {@link APIAuthenticationException}. The second arm is defense-in-depth so an authorization failure
	 * raised by any downstream {@code @Authorized} service call still surfaces as 401/403 rather than
	 * falling to the catch-all as a 500.
	 */
	@ExceptionHandler({ ContextAuthenticationException.class, APIAuthenticationException.class })
	@ResponseBody
	public ResponseEntity<Object> handleAuthFailure(APIException ex) {
		HttpStatus status = Context.isAuthenticated() ? HttpStatus.FORBIDDEN : HttpStatus.UNAUTHORIZED;
		return new ResponseEntity<Object>(
				errorResponse(status == HttpStatus.FORBIDDEN ? "Insufficient privileges" : "Authentication required"),
				status);
	}

	/**
	 * Last-resort handler so an otherwise-unhandled exception surfaces as a clean 500 instead of the
	 * framework's default HTTP 200 + stack trace. The more specific handlers above (auth, malformed
	 * body) take precedence. The streaming endpoint handles its own post-commit errors internally, so
	 * this only sees pre-stream failures there.
	 */
	@ExceptionHandler(Exception.class)
	@ResponseBody
	public ResponseEntity<Object> handleUnexpected(Exception ex) {
		log.error("Unhandled exception in chartsearchai REST controller", ex);
		return new ResponseEntity<Object>(errorResponse("Internal error"),
				HttpStatus.INTERNAL_SERVER_ERROR);
	}

	/**
	 * Result of {@link #resolvePatient}. Either {@code patient} is non-null (success),
	 * or {@code errorStatus} + {@code errorMessage} describe the failure.
	 */
	private static final class PatientResolution {

		final Patient patient;

		final HttpStatus errorStatus;

		final String errorMessage;

		private PatientResolution(Patient patient, HttpStatus errorStatus, String errorMessage) {
			this.patient = patient;
			this.errorStatus = errorStatus;
			this.errorMessage = errorMessage;
		}

		static PatientResolution ok(Patient patient) {
			return new PatientResolution(patient, null, null);
		}

		static PatientResolution error(HttpStatus status, String message) {
			return new PatientResolution(null, status, message);
		}

		boolean hasError() {
			return patient == null;
		}
	}

	private PatientResolution resolvePatient(String patientUuid) {
		if (patientUuid == null || patientUuid.trim().isEmpty()) {
			return PatientResolution.error(HttpStatus.BAD_REQUEST, "patient is required");
		}
		Patient patient = Context.getPatientService().getPatientByUuid(patientUuid);
		if (patient == null) {
			return PatientResolution.error(HttpStatus.NOT_FOUND, "Patient not found");
		}
		User user = Context.getAuthenticatedUser();
		if (!patientAccessCheck.canAccess(user, patient)) {
			return PatientResolution.error(HttpStatus.FORBIDDEN,
					"You do not have access to this patient's chart");
		}
		return PatientResolution.ok(patient);
	}

	private ResponseEntity<Object> checkRateLimit(User user) {
		int maxPerMinute = ChartSearchAiConstants.DEFAULT_RATE_LIMIT_PER_MINUTE;
		String configured = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_RATE_LIMIT_PER_MINUTE);
		if (configured != null && !configured.trim().isEmpty()) {
			try {
				maxPerMinute = Integer.parseInt(configured.trim());
			}
			catch (NumberFormatException e) {
				log.warn("Invalid rate limit value '{}', using default", configured);
			}
		}

		if (maxPerMinute <= 0) {
			return null; // rate limiting disabled
		}

		Date oneMinuteAgo = new Date(System.currentTimeMillis() - 60000);
		long recentCount = auditLogService.getQueryCountByUserSince(user, oneMinuteAgo);

		if (recentCount >= maxPerMinute) {
			log.warn("Rate limit exceeded for user {} ({} queries in last minute)",
					user.getUserId(), recentCount);
			return new ResponseEntity<Object>(
					errorResponse("Rate limit exceeded. Maximum " + maxPerMinute
							+ " queries per minute."),
					HttpStatus.TOO_MANY_REQUESTS);
		}
		return null;
	}

	/**
	 * Validates feedback input fields (questionId and rating). Returns an error
	 * message if validation fails, or null if the input is valid.
	 */
	static String validateFeedbackInput(Map<String, Object> body) {
		Object questionIdObj = body.get("questionId");
		if (questionIdObj == null) {
			return "questionId is required";
		}
		try {
			Integer.valueOf(questionIdObj.toString());
		}
		catch (NumberFormatException e) {
			return "Invalid questionId";
		}
		String rating = body.get("rating") != null ? body.get("rating").toString() : null;
		if (rating == null || (!"positive".equals(rating) && !"negative".equals(rating))) {
			return "rating must be 'positive' or 'negative'";
		}
		return null;
	}

	/**
	 * Sanitizes a feedback comment: strips control characters and truncates
	 * to 500 characters. Returns null if the input is null.
	 */
	static String sanitizeFeedbackComment(String comment) {
		if (comment == null) {
			return null;
		}
		comment = CONTROL_CHARS.matcher(comment).replaceAll("");
		if (comment.length() > 500) {
			comment = comment.substring(0, 500);
		}
		return comment;
	}

	/**
	 * The question as the clinician typed it. OpenMRS core HTML-escapes the strings of a request body
	 * before a controller reads them, so a typed {@code &} arrives as {@code &amp;amp;} and every reading
	 * of the question downstream would read the entity instead (ADR Decision 375). Every endpoint taking a
	 * question ({@code /search}, {@code /search/stream}, {@code /chat/stream}) reads it through this one
	 * method, before any length check or validation sees it.
	 */
	static String asTyped(String question) {
		return question == null ? null : HtmlUtils.htmlUnescape(question);
	}

	/**
	 * Validates and sanitizes the question input. Returns an error message if the question
	 * is rejected, or null if it passes validation.
	 */
	static String validateQuestion(String question) {
		if (PROMPT_INJECTION.matcher(question).find()) {
			log.warn("Rejected question containing prompt injection pattern");
			return "Question contains disallowed content";
		}
		return null;
	}

	/**
	 * Serializes references to the wire shape shared by every emission site: the {@code /search}
	 * response, the early {@code references} SSE event (grounding verdicts not yet attached), the
	 * final {@code done} event (grounded) and the trailing {@code grounded} event of the async
	 * path. One implementation so a field added here cannot reach some clients and not others.
	 *
	 * <p>{@code grounded} is null when grounding is disabled, could not run, or ran and could not
	 * certify the citation — the reasons for that last case are enumerated once, in ADR Decision 11's
	 * {@code grounded} paragraph, and this method restates none of them. Clients must render
	 * null as "unverified", never as "verified". It is ALSO null, unconditionally, for a
	 * {@code reference}-group citation: see {@link #groundedForWire}.
	 *
	 * <p>{@code group} classifies each reference as chart evidence or module-supplied reference
	 * prose (see {@link ChartSearchAiUtils#referenceGroup}), and the list is ordered so the groups
	 * are contiguous with chart evidence first — a client that simply renders the array in order
	 * gets the grouping for free, and one that buckets by {@code group} gets stable buckets. The
	 * sort is stable, so within a group the order established upstream is preserved. It reorders
	 * only the serialized view; {@code index} remains each record's citation number, so inline
	 * {@code [N]} markers in the answer prose keep resolving.
	 *
	 * <p>The sort is narrower in effect than it looks, which is worth knowing before anyone
	 * removes it as redundant: {@code LlmInferenceService.extractCitedReferences} already sorts
	 * date-descending with nulls LAST, and an injected drug-reference record always carries a null
	 * date — so it usually lands at the tail unaided. What this sort actually fixes is the case
	 * where chart records are ALSO null-dated and can therefore sort after it: an allergy, whose
	 * querystore date is administrative and deliberately not rendered. That is not a corner case —
	 * it is exactly the shape of a drug-safety answer, the one place drug-reference records get
	 * cited at all.
	 */
	private List<Map<String, Object>> serializeReferences(List<RecordReference> references) {
		// The copy is load-bearing — do NOT sort `references` in place.
		//
		// Every ChartAnswer-derived path would throw outright: ChartAnswer wraps its references in
		// an unmodifiableList, and that includes each cache hit, which replays the cached answer's
		// own list.
		//
		// On the streaming path the failure would instead be silent. The early "references" event
		// is handed the very list object LlmInferenceService still owns and reuses for its
		// grounding pass, where Tier-2's per-answer cap is allocated walking the list in order.
		// Today's permutation happens not to shift which citations get verified — it is a stable
		// partition on group alone, so chart citations keep their relative order, and
		// reference-group citations never consume the entailment budget anyway (the #106
		// demote-only carve-out). A comparator that later gained a second key would shift cap
		// membership, and nothing would report it.
		List<RecordReference> ordered = new ArrayList<RecordReference>(references);
		// Stable sort on the group rank alone: chart evidence before reference material, with the
		// upstream order untouched inside each group.
		Collections.sort(ordered, Comparator.comparingInt(
			(RecordReference ref) -> groupRank(ref.getResourceType())));

		List<Map<String, Object>> refs = new ArrayList<Map<String, Object>>();
		for (RecordReference ref : ordered) {
			Map<String, Object> refMap = new LinkedHashMap<String, Object>();
			refMap.put("index", ref.getIndex());
			refMap.put("resourceType", ref.getResourceType());
			refMap.put("resourceUuid", ref.getResourceUuid());
			refMap.put("date", formatDate(ref.getDate()));
			refMap.put("grounded", groundedForWire(ref));
			refMap.put("group", ChartSearchAiUtils.referenceGroup(ref.getResourceType()));
			// Citation metadata, for rendering beside the chip: where the cited record came from,
			// and how many of its interaction partners the cited record does not name (usually because
			// they are not relevant to this patient, not because they did not fit). Both used to be
			// appended to the record text itself, where the model recited them into the answer
			// (issue #117) — they are fields so the model has nothing to quote. `source` is null and
			// `withheldInteractions` 0 for a chart record, which is that record's real shape.
			refMap.put("source", ref.getSource());
			refMap.put("withheldInteractions", ref.getWithheldInteractions());
			// Who put this citation on the answer (issue #305). True for a chart record an injected
			// safety_finding the model DID cite was derived from. What a client does with it, and why
			// it is not derivable from the other fields, is on RecordReference.isAttachedByTheModule
			// — one home, which README's client section restates for a client author and nothing
			// else should. Do not restate it here.
			refMap.put("attachedByTheModule", ref.isAttachedByTheModule());
			// Which cited findings it was attached FOR, so a client can say what the record is to the
			// answer — RecordReference.getAttachedFor is the one home for what it means.
			refMap.put("attachedFor", ref.getAttachedFor());
			// What a reference-group citation's record says, so a client can show what an answer resting on it was
			// checked against; null for a chart record (ADR Decision 224). RecordReference.getReferenceText is the one
			// home for when it is set.
			refMap.put("referenceText", ref.getReferenceText());
			refs.add(refMap);
		}
		return refs;
	}

	/**
	 * The grounding verdict this citation may publish: the pipeline's verdict for chart evidence,
	 * and nothing at all — always {@code null} — for module-supplied reference material.
	 *
	 * <p>Grounding treats reference material as DEMOTE-ONLY: a pass is withheld as {@code null}
	 * because a recitation of module-rendered prose embeds near-identically to its source even when
	 * it swaps subject roles (#106), while a Tier-1 off-topic citation still yields {@code false}.
	 * That surviving {@code false} was kept on the wire because it carries information — it says the
	 * citation is not about the record — and it is that value issue #201 removes.
	 *
	 * <p>The reason is that no client had a correct reading of it. The verdict's meaning here is
	 * "off-topic citation", not "unsupported claim", and distinguishing the two requires reading
	 * {@code group}. The reference frontend classified by {@code resourceType} instead (measured on
	 * #201 against {@code openmrs-esm-chartsearchai} at {@code 3003cd2}, which does not declare
	 * {@code group} on its reference type at all), so a {@code safety_finding} fell through to its
	 * grounding branch and rendered <em>"Unsupported — The cited record may not support this
	 * statement"</em>, in red, on this module's own deterministic Major-interaction finding. Both
	 * settlements offered on #201 would fix that one client; the one taken is this, because a field
	 * that must not be interpreted is a trap and withholding it holds for every client rather than
	 * for the one that is patched. Nothing about the grounding pass changes: the verifier still
	 * computes the verdict and {@code RecordReference.getGrounded()} still carries it. Only its
	 * publication stops here.
	 *
	 * <p>{@code null} rather than an omitted key: {@code null} is already this field's documented
	 * value for "grounding disabled or could not run", clients are already instructed to render it
	 * as unverified and never as verified, and the key's unconditional presence is a property
	 * clients rely on. Omitting it would invent a third state and break more for no gain.
	 *
	 * <p>Derived through {@link ChartSearchAiUtils#isGroundingDemoteOnly}, never from a list of
	 * type names — the enumerated form is what left {@code safety_finding} out of the grounding
	 * carve-out for two releases (#122), and it is the same mistake the client above made. So the
	 * group this withholding is keyed on is the same one the {@code group} field publishes, and a
	 * reference type added later is withheld without anyone remembering this method.
	 *
	 * <p>Both halves of {@code ChartSearchAiReferenceGroundingWithholdingTest} guard this, and
	 * neither subsumes the other. Its behavioural sweep catches a hardcoded pair that has fallen
	 * BEHIND the classifier — measured on issue #354, which added a third reference-group type: the
	 * old pair reddens five of its cases on a {@code drug_class_note} citation. Its compiled-class
	 * scan catches one that still AGREES with the classifier, which no behavioural case can see. The
	 * sentence here used to name only the scan, on the premise that a hardcode always agrees; that
	 * premise died with the third type.
	 */
	private static Boolean groundedForWire(RecordReference ref) {
		return ChartSearchAiUtils.isGroundingDemoteOnly(ref.getResourceType())
				? null
				: ref.getGrounded();
	}

	/**
	 * Render order of the reference groups: chart evidence first, module-supplied reference
	 * material last. Adding a group constant without adding it here would leave its entries
	 * ranked as unknown, so {@code ChartSearchAiReferenceGroupingTest} asserts this list covers
	 * every declared {@code REFERENCE_GROUP_*} constant. Package-private for that test only.
	 */
	static final List<String> REFERENCE_GROUP_ORDER = Collections.unmodifiableList(Arrays.asList(
			ChartSearchAiConstants.REFERENCE_GROUP_CHART,
			ChartSearchAiConstants.REFERENCE_GROUP_REFERENCE));

	/**
	 * Sort rank of a resource type's reference group, as its position in
	 * {@link #REFERENCE_GROUP_ORDER}. Derived via {@link ChartSearchAiUtils#referenceGroup} rather
	 * than from {@code resourceType} directly, so ordering and labelling can never disagree.
	 *
	 * <p>Ranks off the ordered list rather than testing for one group, so a third group added
	 * later slots in at its declared position instead of silently tying with chart evidence and
	 * interleaving — which would quietly falsify the contiguous-groups contract this method
	 * exists to uphold. A group missing from the list sorts last rather than first, so an
	 * unranked group is visibly grouped at the end instead of being mistaken for chart evidence.
	 */
	private static int groupRank(String resourceType) {
		int rank = REFERENCE_GROUP_ORDER.indexOf(ChartSearchAiUtils.referenceGroup(resourceType));
		return rank < 0 ? REFERENCE_GROUP_ORDER.size() : rank;
	}

	/**
	 * Serializes the post-answer drug-safety advisories to the wire shape rendered as chips below the
	 * answer. Empty list when the drug-reference feature is off or nothing was flagged. The key is
	 * always present (possibly empty) so the frontend can branch on length without a null check.
	 *
	 * <p><b>{@code severity} is published because the alternative is a client parsing English</b>
	 * (issue #340). It is the rating the two PAIRWISE arms order their chips by before
	 * {@code DrugSafetyValidator.maxPairChips} cuts the list, and until #340 it stopped here — so the
	 * only way to badge a Major differently from a Minor was to substring-match
	 * {@link SafetyWarning#getDetail()}, clinician-facing prose this module rewords freely. Not
	 * hypothetical: {@code eval/drift-metric/score_probe_safety.py} carries such a parse and its own
	 * comment calls it "the fault issue #207 exists to have removed". What it publishes is the SOURCE
	 * dataset's rating, not this module's judgment about what may be done — which is the separate
	 * thing issue #283 deliberately keeps off the wire ({@code DrugSafetyValidator.licensesWithholding}
	 * and the {@code STRENGTH_*} clauses stay prompt-facing).
	 *
	 * <p>Written verbatim and unnormalized, and NOT coerced into a closed vocabulary. See
	 * {@link SafetyWarning#getSeverity()} for what a reader may and may not conclude from it; the
	 * short form is that {@code null} says the rule carries no rating and a non-null value is
	 * whatever the loaded dataset wrote, which the module's own reader
	 * ({@code DrugSafetyValidator.severityRank}) trims, case-folds, and treats as unrated when it does
	 * not recognise it. Null rather than an omitted key, for the reason {@link #groundedForWire}
	 * gives about its own field: the key's unconditional presence is what lets a client read it
	 * without first asking whether it is there.
	 *
	 * <p><b>{@code restsOnAnUncorroboratedChartMatch} is the chip's own provenance answer</b> (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/374">#374</a>), read off
	 * {@link SafetyWarning#restsOnAnUncorroboratedChartMatch()} and never re-derived here. It exists for
	 * the reason {@code severity} above does: the module had made the judgement, the two injected
	 * records stated it, and the only clinician-facing surface said nothing — so a chip asserted a
	 * contraindication of the chart while the {@code safety_finding} beside it hedged. That accessor is
	 * canonical for what the value means, including the two folds that make {@code false} weaker than
	 * it reads, and {@code README.md} carries the client contract. Two things NOT to conclude from this
	 * paragraph's placement beside {@code severity}: the flag is not a strength and must not be read as
	 * one (ADR Decision 44), and {@code detail} is unchanged by it, so the qualification is the
	 * client's to render. ADR Decision 92.
	 *
	 * <p><b>{@code chartOrderBridges} names which of the patient's own active orders each substance
	 * the chip NAMES was resolved from</b>, where the order's own displayed name does not reach that
	 * substance (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/347">#347</a>). Each
	 * entry serializes as {@code {substance, orderDisplay}} — the two public getters of
	 * {@link SafetyWarning.ChartOrderBridge}, and nothing else on that class is a getter.
	 *
	 * <p><b>Why the key exists.</b> One response named one prescription two ways — the answer prose
	 * called it {@code Advil} after the {@code drug_order} record it cited, every chip called it
	 * {@code Ibuprofen} after the knowledge base — and a clinician reading a chip list beside an
	 * answer then has to decide whether those are one prescription or two. The chip side must not be
	 * re-decided (#339's reverted rounds 5-6, and CLAUDE.md), and the module's own statement of the
	 * correspondence is a clause inside the injected {@code safety_finding}, which reaches a client
	 * only if the model cites it — measured on #354's reproduction, it did not. So the module states
	 * it here as well. A client renders it as the order this chip's substance came FROM; it asserts a
	 * RESOLUTION this module performed and no identity of the prescription, which is precisely what
	 * #339's reverted rounds could not say.
	 *
	 * <p><b>Published VERBATIM, not remapped.</b>
	 * {@code ChartSearchAiSafetyWarningSeverityWireTest.everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire}
	 * compares each public accessor's own reading against the key it names, so its CONTRACT is that
	 * the published value equals what the accessor returns — a value the module computes and then
	 * reshapes is indistinguishable there from issue #340's own defect, a value computed and dropped.
	 * <b>The suite exercises it</b>: that fixture's chip 7 carries two bridges for this reason, and a
	 * reshape into maps reddens the guard with the offending value in its message. It did NOT when
	 * this key was first published — every chip there bridged nothing, so two empty lists compared
	 * equal without reaching an element — and that is what the chip closes. ADR Decision 70 records
	 * the state before and after; do not restore the blind spot by removing the chip.
	 *
	 * <p>Two consequences of publishing the object, both measured and neither hidden. The JSON field
	 * names come from {@code ChartOrderBridge}'s getters, so a public getter added there becomes a
	 * wire field — {@code ChartSearchAiChartOrderBridgeTest.theTwoHalvesAreSeparateFieldsAndNotASentenceToParse}
	 * pins the JSON field set. And it is not a JDK type — nor, since issue #552, is
	 * {@link SafetyWarning.CurrentMedicationOrder} — so XStream names its element after the CLASS
	 * ({@code org.openmrs.module.chartsearchai.reference.SafetyWarning_-ChartOrderBridge}) where every
	 * other element takes one of XStream's own built-in names; README scopes the documented field
	 * names to JSON for that reason. A closed list of those names stood here and is not kept — it read
	 * {@code map}/{@code list}/{@code string} while the payload already carried {@code null} and
	 * {@code linked-hash-map}, and issue #374 added {@code boolean}. XStream marshals FIELDS, so a PRIVATE field added to that class
	 * also reaches an XML client, and neither of {@code ChartSearchAiChartOrderBridgeTest}'s other two
	 * cases sees it —
	 * {@code theTwoHalvesAreSeparateFieldsAndNotASentenceToParse} reads GETTERS, and
	 * {@code theWholePayloadStillMarshalsForAnXmlClient} only catches a field XStream REFUSES.
	 * {@code ChartSearchAiChartOrderBridgeTest.everyFieldAnXmlClientReceivesIsAFieldAJsonClientReceives}
	 * is what closes that, structurally and off {@code getDeclaredFields}: every declared field needs a
	 * public getter of its own name. Measured — add a private field with no getter and that one case
	 * reddens while the marshalling case stays green. It is ONE-directional, a field implying a getter
	 * and never the converse, and its own javadoc says why it has no observable value to assert; read
	 * that before deleting it as unused. <b>This paragraph said nothing caught the shape until review
	 * round 1 read it against the guard the same change had added.</b>
	 *
	 * <p>Two fields rather than a rendered sentence, for the same reason {@code severity} above is
	 * published at all: the alternative is a client parsing English. The list is always
	 * present and is EMPTY where the module bridged nothing. <b>Empty says "no attribution to show",
	 * and NOT "the chart records these substances."</b> No rule about which chips are empty is offered
	 * here, and that is deliberate — every draft of one has been measured false, the later ones
	 * against the real pipeline. The mechanism instead: {@code DrugSafetyValidator.chartOrderBridges} walks
	 * the SUBJECT against every active order and the PARTNER against the orders its arm allowed to
	 * witness it, and each item additionally needs {@code addChartOrderBridge}'s
	 * {@code resolvesFromAny} and a display that does not already name the substance. That clause is
	 * the whole of it — the last such rule written here was refuted too, and nothing is claimed about
	 * what a chip's contribution depends on, because the partner witness set is the CALLER's and the
	 * two arms hand down different ones. Rendering empty as "the chart already records it" would tell
	 * a clinician she is on a drug she is not, which is issue #347's own confusion inverted inside the
	 * field added to fix it.
	 */
	private List<Map<String, Object>> serializeSafetyWarnings(List<AnswerChip> chips) {
		// One pair of her own orders raised from each side is published once (issue #513 item 4, ADR Decision 184): both
		// findings stay in the checks, which ask each side for its own date and referent, and the clinician reads the pair
		// once. RestatedReversePairs folds nothing it cannot prove is the same pair, and no contraindication chip.
		chips = RestatedReversePairs.folded(chips);
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		if (chips == null) {
			return out;
		}
		for (AnswerChip chip : chips) {
			// The check's own finding, and below what the answer set on it (ADR Decision 839).
			SafetyWarning warning = chip.getWarning();
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("type", warning.getType());
			map.put("drug", warning.getDrug());
			map.put("detail", warning.getDetail());
			map.put("severity", warning.getSeverity());
			// Copied into an ArrayList, and that is a correctness requirement rather than caution —
			// serializeReferences above copies for its own reason and this is a second one. The
			// blocking /search response is a ResponseEntity<Object> served by the converters
			// openmrs-core registers (webservices.rest leaves <mvc:annotation-driven/> commented out),
			// and for `Accept: application/xml` the one selected for a Map body is
			// xmlMarshallingHttpMessageConverter, a MarshallingHttpMessageConverter over an
			// XStreamMarshaller — read off openmrs-web's own openmrs-servlet.xml (the
			// RequestMappingHandlerAdapter's messageConverters list, lines 117-129 of the 2.8.4
			// artifact), not inferred — and confirmed on a live request, whose XML body is XStream's
			// own <map><entry><string>… . XStreamMarshaller refuses java.util.Collections' immutable
			// wrappers: measured on JDK 21.0.6 with xstream 1.4.21, both
			// Collections$UnmodifiableRandomAccessList and Collections$EmptyList raise
			// ConversionException("No converter available") while an ArrayList marshals. (An earlier
			// draft of this comment attributed it to a modular-JDK access error and quoted "module
			// java.base does not opens java.util"; no such text appears — the behaviour is what was
			// verified, the message was not.) chartOrderBridges() returns an unmodifiableList, or
			// Collections$EmptyList in the empty case, so publishing it as handed turned every
			// chip-carrying XML response into a 500 — the empty case included.
			// ChartSearchAiChartOrderBridgeTest.theWholePayloadStillMarshalsForAnXmlClient pins it.
			map.put("chartOrderBridges",
				new ArrayList<SafetyWarning.ChartOrderBridge>(warning.chartOrderBridges()));
			// The active orders this chip is about (ADR Decision 99), copied out of the unmodifiable
			// list for the same XML-marshalling reason as the line above. Empty for the chip types that
			// list no order here — see SafetyWarning.namedPartners(), canonical for what empty means.
			map.put("namedPartners", new ArrayList<String>(warning.namedPartners()));
			// Issue #374. Needs no copy: the value is an immutable autoboxed Boolean, so there is
			// nothing for a caller to mutate, and XStream has a converter for it (verified by
			// marshalling a payload carrying it). "It is a JDK type" is NOT the criterion and was
			// written here once — both wrappers the paragraph above names are JDK types, and the
			// non-JDK ChartOrderBridge marshals fine; what XStream refuses is java.util.Collections'
			// immutable collection wrappers specifically.
			map.put("restsOnAnUncorroboratedChartMatch", warning.restsOnAnUncorroboratedChartMatch());
			// Issue #472: whether the chip is about a drug this patient's chart records only as an order
			// no longer in force. false is no certificate that the drug is current:
			// SafetyWarning.isAboutAnEndedOrder() says why.
			map.put("aboutAnEndedOrder", warning.isAboutAnEndedOrder());
			// And the date that order stopped, already spelled as every published date is — so the
			// accessor's value IS the wire's, and a client can say when without the model citing it.
			map.put("endedOrderStopDate", warning.getEndedOrderStopDate());
			// Issue #527: whether the module raised the chip from one of this patient's own active
			// orders. The allergen arm words that chip and its proposal twin alike, so without this a
			// client cannot tell them apart. false is no statement that she is off the drug:
			// SafetyWarning.isAboutACurrentMedication() says why.
			map.put("aboutACurrentMedication", warning.isAboutACurrentMedication());
			// Issue #552: which of her active orders a current-medication contraindication is about, by display
			// and uuid — stamped where the chip was raised and never re-resolved here (#151). Copied out of the
			// unmodifiable list for the XML-marshalling reason chartOrderBridges is. Empty is no statement that
			// no order is behind the chip: SafetyWarning.currentMedicationOrders() says why.
			map.put("currentMedicationOrders",
				new ArrayList<SafetyWarning.CurrentMedicationOrder>(warning.currentMedicationOrders()));
			// ADR Decision 124: whether the answer already states this finding, naming her order, so a
			// client need not render it a second time beside an allergy list. AnswerChip.isStatedInTheAnswer()
			// says what false does not say.
			map.put("statedInTheAnswer", chip.isStatedInTheAnswer());
			// Whether the chip is about another of her medications than the drug the response is about, so a
			// client can set it beside the answer rather than among its findings. false is no claim the chip
			// is about that drug: SafetyWarning.isAboutAnotherOfHerMedications() says why.
			map.put("aboutAnotherOfHerMedications", warning.isAboutAnotherOfHerMedications());
			// ADR Decision 210's mark of a possible cross-reactivity beside an answer the module followed with her direct
			// conflicts. Decision 390 retired that statement, so no chip carries the mark; the key stays, false, for the
			// clients that read it (ADR Decision 838).
			map.put("crossReactivityBesideHerStatedConflicts", false);
			// ADR Decision 137: whether the chip is about a drug other than the one the question proposes. false is
			// no claim it is about that drug: SafetyWarning.isAboutADrugOtherThanTheOneProposed() says why.
			map.put("aboutADrugOtherThanTheOneProposed", warning.isAboutADrugOtherThanTheOneProposed());
			// A substance in her own orders, whose namedPartners are those orders (ADR Decision 590).
			map.put("aboutItsOwnOrders", warning.isAboutItsOwnOrders());
			// A chip resting on a shared classification alone is a possible duplicate therapy (ADR Decision 604).
			map.put("restsOnSharedClassificationAlone", warning.restsOnSharedClassificationAlone());
			// ADR Decisions 138 and 840: the record number this chip's own finding has in the prompt or, where it restates
			// a finding over fewer orders, the one the finding it restates has, or null where no single record is it.
			// AnswerChip.getFindingCitation() says what null does not say.
			map.put("findingCitation", chip.getFindingCitation());
			out.add(map);
		}
		return out;
	}

	/**
	 * A copy of a chip statement's wire value that shares no object with it: maps and lists are rebuilt and
	 * the order value objects a chip carries are copied. Strings, numbers and booleans are kept, since
	 * XStream writes those by value.
	 */
	@SuppressWarnings("unchecked")
	private static Object unshared(Object value) {
		if (value instanceof Map) {
			Map<String, Object> copy = new LinkedHashMap<String, Object>();
			for (Map.Entry<String, Object> entry : ((Map<String, Object>) value).entrySet()) {
				copy.put(entry.getKey(), unshared(entry.getValue()));
			}
			return copy;
		}
		if (value instanceof List) {
			List<Object> copy = new ArrayList<Object>();
			for (Object element : (List<?>) value) {
				copy.add(unshared(element));
			}
			return copy;
		}
		if (value instanceof SafetyWarning.ChartOrderBridge) {
			SafetyWarning.ChartOrderBridge bridge = (SafetyWarning.ChartOrderBridge) value;
			return new SafetyWarning.ChartOrderBridge(bridge.getSubstance(), bridge.getOrderDisplay());
		}
		if (value instanceof SafetyWarning.CurrentMedicationOrder) {
			SafetyWarning.CurrentMedicationOrder order = (SafetyWarning.CurrentMedicationOrder) value;
			return new SafetyWarning.CurrentMedicationOrder(order.getOrderDisplay(), order.getOrderUuid());
		}
		return value;
	}

	/**
	 * Writes an ANSWER's drug-safety chips AND the statement of how bounded the interaction list
	 * behind them is, into one payload map. Every surface that emits an answer goes through here,
	 * since issue #354 by way of {@link #putModuleStatements} — which composes this with the
	 * module's other statements, and is this method's only caller. Read that method for what those
	 * are; a list here is one that falls behind, which it already had once.
	 *
	 * <p><b>"Every surface that emits an answer" is the whole of the claim, and since issue #280 it
	 * is narrower than "every surface that emits chips".</b> {@link #chartAlerts} publishes chips
	 * with no answer behind them: it raises no interaction chip, so there is no extent to state,
	 * and it says instead whether the screen ran. It shares {@link #serializeSafetyWarnings} so a
	 * finding is shaped one way on both surfaces, and it must NOT be routed through this method —
	 * an {@code interactionPairs} key there would assert a screen that never ran.
	 *
	 * <p>Named for the CHIPS and not for "findings", deliberately: {@code safety_finding} is a
	 * reference resource type — the citable record form of a chip — and this method has nothing to
	 * do with it.
	 *
	 * <p><b>One method for both keys, and that is the point</b> (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/336">#336</a>). A
	 * capped screen was byte-indistinguishable from a complete one on the wire — 8 of 18 pairs
	 * withheld, 0 signals — so the completeness statement must travel with the chips it is about,
	 * and a fourth emission site added later must not be able to publish one without the other. Two
	 * sites kept in step by hand is the structural condition the {@code search_mode} column's own
	 * comment above records as having held one value for 6036 rows.
	 * {@code ChartSearchAiInteractionPairExtentTest} counts the callers of
	 * {@link #serializeSafetyWarnings} and pins each to the body it belongs in — this one, and
	 * since issue #280 {@link #chartAlerts}, which is not an answer payload. A caller anywhere
	 * else fails the build; do not read that as "any caller but this one", which is what it
	 * asserted before that surface existed.
	 *
	 * <p>{@code interactionPairs} is always present and is {@code null} where the interaction check
	 * stated nothing — see {@code PairChipExtent}, which is canonical for what that does and does
	 * not mean. It is deliberately NOT the count of {@code interaction} chips beside it: the
	 * drug-in-play arm raises chips for drugs only the ANSWER named and unrated class chips this
	 * counts nowhere, so a client must render this as a ratio of pairs, not of chips.
	 */
	private List<Map<String, Object>> putSafetyChips(Map<String, Object> target, ChartAnswer answer) {
		List<Map<String, Object>> warnings = serializeSafetyWarnings(answer.getAnswerChips());
		target.put("safetyWarnings", warnings);
		target.put("interactionPairs", serializePairChipExtent(answer.getPairChipExtent()));
		return warnings;
	}

	/**
	 * Writes every statement this module makes about an ANSWER of its own — as distinct from the
	 * answer text, which is the model's. Each surface that emits an answer calls this one method.
	 *
	 * <p>Scoped to an answer, and since issue #280 that is narrower than "every payload":
	 * {@link #chartAlerts} carries no answer, so none of these statements is about anything it
	 * holds. It makes one of its own instead, {@code screened}, which is about the SCREEN and not
	 * about a response — see {@link #putSafetyChips}, whose claim narrowed the same way and for
	 * the same reason.
	 *
	 * <p><b>One entry point for the same reason {@link #putSafetyChips} is one</b> (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/336">#336</a>): a
	 * payload site added later must not be able to carry the answer while dropping a deterministic
	 * safety statement beside it. {@code putSafetyChips} keeps its own identity — it is named for the
	 * CHIPS and the completeness statement that must travel with them, and the class note is neither
	 * — so this composes the two rather than growing a third key inside it.
	 * {@code ChartSearchAiUnresolvedDrugClassTest} fails the build on a second call to
	 * {@code putSafetyChips}, which is what forces every surface through here.
	 *
	 * <p>{@code unresolvedDrugClass} is always present and is {@code null} where the module states no
	 * class — see {@code ChartAnswer.getUnresolvedDrugClass()}, which is canonical for what that
	 * covers and for why there is no zero to tell it from. It is a bare class NAME rather than an
	 * object: it carries one datum, and a client renders its own sentence from it rather than the
	 * record's prose, which is prompt-facing.
	 *
	 * <p>Why the key exists at all: the deterministic half of issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/354">#354</a> is a
	 * {@code drug_class_note} record in the prompt, and a prompt record reaches a client only if the
	 * model cites it — measured on that issue's own reproduction, it did not, so nothing a
	 * {@code /search} consumer reads reported the class at all. The module states what it did;
	 * whether the answer relays it stays the model's.
	 *
	 * <p>{@code unfaithfullyRenderedCitations} is the same remedy for the same failure, one issue
	 * later (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/337">#337</a>):
	 * the citations whose rendering in the answer the module found unfaithful to the record they point
	 * at. {@code ChartAnswer.getUnfaithfullyRenderedCitations()} is canonical for what it states, for
	 * why no prose travels with it, and for the difference between {@code null} and an empty list — a
	 * difference this method preserves rather than flattening.
	 *
	 * <p>{@code misattributedOrderCitations} is that remedy once more, one issue later
	 * (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/377">#377</a>): the
	 * chart citations the answer offered as evidence of an active drug order that cannot be one.
	 * {@code ChartAnswer.getMisattributedOrderCitations()} is canonical for what it states, for why
	 * no prose travels with it, and for the difference between {@code null} and an empty list. It
	 * reaches this method rather than {@code putSafetyChips} for the reason
	 * {@code unfaithfullyRenderedCitations} does: it is a statement about the ANSWER, not a chip.
	 *
	 * <p>{@code unstatedFindingSeverities} is that remedy a third time, back on the issue the first
	 * one came from (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/337">issue
	 * #337</a>, round three): the citations of safety findings whose RATING the answer states nowhere,
	 * each carrying that rating since
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/387">#387</a>. It
	 * reaches this method rather than {@code putSafetyChips} for the reason its two neighbours do —
	 * it is a statement about the ANSWER, not a chip — and it is emphatically not a restatement of
	 * the chips' own {@code severity}, which is what the answer was supposed to carry and did not.
	 * Nor does carrying the rating make it one: the value is the RECORD's, it differs from the chip's
	 * in form and in extent, and {@link #serializeUnstatedFindingSeverities} carries why.
	 *
	 * <p>{@code chartReadForSafety} is the remedy for the failure one layer UNDER all of these
	 * (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/247">#247</a>): not a
	 * statement the answer got something wrong, but a statement that the chart the whole safety
	 * layer reasons over could not be READ. A failed allergy, condition or active-order read
	 * degrades that context to an empty — or, where the read threw part-way, a partial — set, so
	 * every key above it reports honestly about whatever survived, and the counts a client renders
	 * are the ones a healthy chart produces. Carried raw — a bare three-valued Boolean,
	 * like {@code unresolvedDrugClass} and for the same reason, it being one datum — and needing no
	 * null guard, a Boolean being immutable. {@code ChartAnswer.getChartReadForSafety()} is
	 * canonical for what each of the three values does and does not assert, in particular that it
	 * says nothing about whether anything was SCREENED, and for how it differs from
	 * {@code chartAlerts}' own {@code screened}.
	 *
	 * <p>{@code conditionRuleCoverage} is the same remedy again, from the issue beside it
	 * (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/378">#378</a>): what
	 * the loaded dataset publishes for the hand-authored CONDITION-rule arm, so a client can tell a
	 * contraindication screen that had no rule to ask from one that asked and found nothing. Always
	 * present. A bare token rather than an object, like {@code unresolvedDrugClass} and for the same
	 * reason — it carries one datum. Spelled through {@code DrugReferenceLoad.Coverage.wireToken()},
	 * the same method {@code GET /chartsearchai/drugreferencestatus} spells
	 * {@code arms.conditionRules.coverage} with, so one verdict cannot be named two ways on two
	 * surfaces. {@code ChartAnswer.getConditionRuleCoverage()} is canonical for what each value does
	 * and does not assert — in particular that it is a statement about the DATASET and never that any
	 * recorded condition was screened.
	 *
	 * <p><b>The copy is a correctness requirement</b> and not caution — the measurement is at
	 * {@link #serializeSafetyWarnings}, which takes it for the same reason. What is new here is the
	 * guard around it: unlike {@code chartOrderBridges()} every one of the answer-check accessors can
	 * return null, and {@code new ArrayList<>(null)} throws. Its ROUTINE trigger is not a failed
	 * check but the async-grounding early {@code done}: that answer is handed off before any of them
	 * has run, so {@code LlmInferenceService} passes an explicit {@code null} for each. Mutate a guard
	 * away and read the failures — the {@code chartsearchai.grounding.async=true} wire cases lose
	 * their {@code done} event. The failed-check case reaches it too, and whether any path DELIVERS one
	 * differs by accessor. For the prose and active-order checks none is known: ADR Decision 61
	 * records that no test reaches theirs, a record throwing on read being pre-empted by
	 * {@code referenceSlice}, and the one line their catch is documented as covering — a read of
	 * {@code patient.getPatientId()} — is re-read by both answer methods in their {@code finally}
	 * timing log, so a throw there errors the request instead; Decision 76 records the same of
	 * {@code misattributedOrderCitations}. {@code unstatedFindingSeverities} is the exception and
	 * Decision 78 records it: {@code getFindingSeverity()} is read by nothing else on the answer
	 * path, so a record that throws on it reaches that check and no earlier one, and a test does.
	 * The guard stays because it costs one comparison and the alternative is a 500.
	 *
	 * <p>{@code activeOrderClaims} takes no such guard, and not because it is trusted: it is an
	 * immutable value type, so it is carried rather than copied and there is no {@code
	 * new ArrayList<>(null)} to defend against. What it DOES share with
	 * {@code misattributedOrderCitations} is the null-versus-measurement distinction and one failure
	 * state — the two are one check's two answers off one report (issue #379), so a failed check
	 * states null on both or on neither. {@code ChartSearchService.ActiveOrderClaims} is canonical
	 * for what a zero and a null each assert, and for why the other key could not be read alone.
	 *
	 * <p>{@code interactionClaimPairs} is the same remedy for the PAIR such a claim states (issue
	 * #514): whether the findings it cites, or where it cites none any finding or chip, relate the two
	 * drugs it names. Its list is never null, so {@link #serializeInteractionClaimPairs}' own null test
	 * is the no-measurement case and nothing else; {@code ChartSearchService.InteractionClaimPairs} is
	 * canonical for it.
	 */
	private void putModuleStatements(Map<String, Object> target, ChartAnswer answer) {
		target.put("safetyStatus", answer.getSafetyStatus());
		// The chips and the statement of how bounded they are, written once by putSafetyChips and carried to
		// both surfaces that hold the chips: the top-level keys and the safetyCheck envelope, whose warnings
		// must not travel without the extent (issue #336).
		Map<String, Object> chipStatements = new LinkedHashMap<String, Object>();
		List<Map<String, Object>> safetyWarningsForWire = putSafetyChips(chipStatements, answer);
		target.putAll(chipStatements);
		Map<String, Object> safetyCheck = answer.getSafetyCheck();
		if (safetyCheck == null) {
			target.put("safetyCheck", null);
		} else {
			Map<String, Object> safetyCheckForWire =
				new LinkedHashMap<String, Object>(safetyCheck);
			// Copies sharing no object with the top-level keys: XStream writes an object's second occurrence
			// as a back-reference, so an XML client reading the top-level chips got reference="..." instead.
			safetyCheckForWire.put("warnings", unshared(safetyWarningsForWire));
			// Every statement beside the chip list, under its own key; the list itself is warnings here.
			for (Map.Entry<String, Object> statement : chipStatements.entrySet()) {
				if (statement.getValue() != safetyWarningsForWire) {
					safetyCheckForWire.put(statement.getKey(), unshared(statement.getValue()));
				}
			}
			target.put("safetyCheck", safetyCheckForWire);
		}
		target.put("unresolvedDrugClass", answer.getUnresolvedDrugClass());
		List<Integer> unfaithful = answer.getUnfaithfullyRenderedCitations();
		target.put("unfaithfullyRenderedCitations",
			unfaithful == null ? null : new ArrayList<Integer>(unfaithful));
		List<Integer> misattributed = answer.getMisattributedOrderCitations();
		target.put("misattributedOrderCitations",
			misattributed == null ? null : new ArrayList<Integer>(misattributed));
		target.put("unstatedFindingSeverities",
			serializeUnstatedFindingSeverities(answer.getUnstatedFindingSeverities()));
		// ADR Decision 136: the cited findings whose unknown-significance qualifier the answer drops.
		List<Integer> qualifiers = answer.getUnstatedSignificanceQualifiers();
		target.put("unstatedSignificanceQualifiers", qualifiers == null ? null : new ArrayList<Integer>(qualifiers));
		// ADR Decision 147: the findings the module's own sentence after the answer states, which cites no marker.
		List<Integer> statedByTheModule = answer.getFindingsStatedByTheModule();
		target.put("findingsStatedByTheModule",
			statedByTheModule == null ? null : new ArrayList<Integer>(statedByTheModule));
		target.put("unstatedDosingCeilings",
			serializeUnstatedDosingCeilings(answer.getUnstatedDosingCeilings()));
		target.put("orderStopDates", serializeOrderStopDates(answer.getOrderStopDates()));
		target.put("activeOrderClaims", serializeActiveOrderClaims(answer.getActiveOrderClaims()));
		target.put("findingCitations",
				serializeFindingCitationExtent(answer.getFindingCitationExtent()));
		target.put("findingPartners",
				serializeFindingPartnerCoverage(answer.getFindingPartnerCoverage()));
		target.put("interactionClaimPairs",
				serializeInteractionClaimPairs(answer.getInteractionClaimPairs()));
		target.put("chartReadForSafety", answer.getChartReadForSafety());
		// The record types the user could not read, so a client can say why they are absent. Copied out of
		// the unmodifiable set for the XML-marshalling reason chartOrderBridges is; null survives as null.
		java.util.Set<String> withheldTypes = answer.getWithheldTypes();
		target.put("withheldTypes", withheldTypes == null ? null : new ArrayList<String>(withheldTypes));
		putConditionRuleCoverage(target, answer.getConditionRuleCoverage());
		// The dose-ceiling arm's verdict, in the same vocabulary (ChartAnswer.getDoseCeilingCoverage).
		DrugReferenceLoad.Coverage doseCeilingCoverage = answer.getDoseCeilingCoverage();
		target.put("doseCeilingCoverage", doseCeilingCoverage == null ? null : doseCeilingCoverage.wireToken());
		// ADR Decision 135: the drugs the answer says have an ended order no record states. Copied out of the
		// unmodifiable list for the XML-marshalling reason chartOrderBridges is; null survives as null.
		List<String> unsupportedEndedOrderClaims = answer.getUnsupportedEndedOrderClaims();
		target.put("unsupportedEndedOrderClaims", unsupportedEndedOrderClaims == null ? null
				: new ArrayList<String>(unsupportedEndedOrderClaims));
		// Issue #469: whether any model wrote this answer. Beside the keys it explains — where it is
		// true, the checks of a model's prose above state null because there was no such prose —
		// and on every surface they reach, the early done included. ChartAnswer.isAnsweredByTheModule
		// is canonical for what it does and does not assert.
		target.put("answeredByTheModule", Boolean.valueOf(answer.isAnsweredByTheModule()));
		// ADR Decision 512: the lines a client shows of a module-composed answer, the rest collapsed under them.
		// ChartAnswer.getAnswerSummary is canonical for what they are and when they are null.
		target.put("answerSummary", answer.getAnswerSummary());
		// ADR Decision 560: what a client shows under it — the answer without the lines it states whole. ChartAnswer.
		// getAnswerDetails is canonical for what they are and when they are null.
		target.put("answerDetails", answer.getAnswerDetails());
		// ADR Decision 519: whether what a client collapses under it says what the check did not cover, so its label never
		// promises a limit that is not there. ChartAnswer.answerDetailsStateLimits is canonical for it.
		target.put("answerDetailsStateLimits", Boolean.valueOf(answer.answerDetailsStateLimits()));
		// ADR Decision 156: whether the question asked if she has ever taken one drug, so a client can draw the chips
		// beside such an answer apart from it. ChartAnswer.asksWhetherSheHasTakenADrug is canonical for it.
		target.put("asksWhetherSheHasTakenADrug", Boolean.valueOf(answer.asksWhetherSheHasTakenADrug()));
		// Issue #515: the withholding findings about the drug the answer's caution lead gives.
		// ChartAnswer.getCautionLedOverWithholding() is canonical for null and for what [] does not say.
		target.put("cautionLedOverWithholding",
			serializeCautionLedOverWithholding(answer.getCautionLedOverWithholding()));
		// Issue #560: the ratings the answer attaches to cited findings that carry none.
		// ChartAnswer.getUnfoundedFindingSeverities() is canonical for null and for what [] does not say.
		target.put("unfoundedFindingSeverities",
			serializeUnfoundedFindingSeverities(answer.getUnfoundedFindingSeverities()));
	}

	/**
	 * The wire shape of {@code unfoundedFindingSeverities}: one object per (citation, rating) pair,
	 * {@code citation} the unrated finding's record index and {@code rating} the rating the answer
	 * attached to it — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/560">#560</a>. The same two
	 * key names as {@code unstatedFindingSeverities}, deliberately: the two keys ask one question in
	 * opposite directions. {@code null} for an answer whose check stated no measurement, and a fresh
	 * {@link ArrayList} otherwise, for the XML client {@link #serializeUnstatedFindingSeverities} names.
	 */
	private List<Map<String, Object>> serializeUnfoundedFindingSeverities(
			List<ChartSearchService.UnfoundedFindingSeverity> reported) {
		if (reported == null) {
			return null;
		}
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		for (ChartSearchService.UnfoundedFindingSeverity entry : reported) {
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("citation", entry.getCitation());
			map.put("rating", entry.getRating());
			out.add(map);
		}
		return out;
	}

	/**
	 * The wire shape of {@code cautionLedOverWithholding}: one object per finding, {@code citation} its
	 * record's index and {@code rating} the rating that record states — {@code null} where it states none,
	 * an unrated authored rule — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>. {@code null}
	 * for an answer whose check stated no measurement, as for every key {@link #putModuleStatements} writes.
	 */
	private List<Map<String, Object>> serializeCautionLedOverWithholding(
			List<ChartSearchService.CautionLedOverWithholding> reported) {
		if (reported == null) {
			return null;
		}
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		for (ChartSearchService.CautionLedOverWithholding entry : reported) {
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("citation", entry.getCitation());
			map.put("rating", entry.getRating());
			out.add(map);
		}
		return out;
	}

	/**
	 * The wire shape of {@code unstatedFindingSeverities}: one object per offending citation,
	 * {@code citation} the index the answer printed in brackets and {@code rating} the rating that
	 * finding's own record states and the answer does not — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/387">#387</a>.
	 * {@code null} for an answer whose check stated no measurement and an empty list for one that ran
	 * and named none, the distinction {@link #putModuleStatements} preserves for every key in this
	 * family. {@code ChartSearchService.UnstatedFindingSeverity} is canonical for what each entry
	 * does and does not assert.
	 *
	 * <p>Why the two travel in one object rather than on two keys, why this is not the chips
	 * reconciled against the answer, and how this value differs from a chip's are the value type's own
	 * javadoc and ADR Decision 78's amendment; neither is restated here.
	 *
	 * <p><b>The field is {@code rating} and not {@code severity}, deliberately.</b> This subsystem
	 * spells the concept "rating" throughout — {@code statableRating},
	 * {@code ratingThisRecordStates} — and {@code severity} is the operator's own raw field name,
	 * which a chip publishes and this does not: the two differ in form and in extent, as the value
	 * type's javadoc sets out. Spelling them apart makes that structural rather than a caveat a
	 * client has to read, and it costs nothing here because #387 is already changing this key's
	 * shape, so no consumer ever saw a {@code severity} on it.
	 *
	 * <p>The word is already on this module's wire once, as the user's feedback {@code rating} on
	 * {@code /feedback} and on an {@code /auditlog} row. That is a different concept on different
	 * endpoints and never in the same object as this one, so the two do not collide; it is named here
	 * so the reuse reads as noticed rather than as an accident.
	 *
	 * <p><b>The entry is spelled out as a map rather than handed to the mapper</b>, which is the one
	 * place this differs from {@code SafetyWarning.ChartOrderBridge}, the module's other list-published
	 * two-field type: that one is serialized by the mapper off its getter names, which is why its
	 * javadoc fixes those names as issue #347's contract. Here the KEYS are the contract README states,
	 * so they are written as literals and pinned as literals by
	 * {@code ChartSearchAiUnstatedFindingSeverityTest.theSearchResponseNamesTheFindingsWhoseRatingTheAnswerDropped},
	 * which compares the raw map — and by THAT case alone, measured: handing the value objects to the
	 * mapper instead reddens it and nothing else, the SSE cases passing because Jackson renders the
	 * getters to byte-identical JSON. So renaming an accessor cannot silently move a documented key,
	 * but only while that one assertion stands. An {@code ArrayList} of {@code LinkedHashMap} is also the shape
	 * {@link #serializeSafetyWarnings} publishes, which keeps #347's other half satisfied: the
	 * marshaller refuses {@code Collections}' immutable wrappers, and the accessor hands one out.
	 */
	private List<Map<String, Object>> serializeUnstatedFindingSeverities(
			List<UnstatedFindingSeverity> unstated) {
		if (unstated == null) {
			return null;
		}
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		for (UnstatedFindingSeverity entry : unstated) {
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("citation", entry.getCitation());
			map.put("rating", entry.getRating());
			out.add(map);
		}
		return out;
	}

	/**
	 * The wire shape of {@code unstatedDosingCeilings}: one object per offending citation,
	 * {@code citation} the index the answer printed in brackets, {@code statedCeiling} the dosing
	 * ceiling that record publishes and the answer quoted, and {@code unstatedCeiling} the stricter
	 * one from the same record that the answer states nowhere — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/276">#276</a>.
	 * {@code null} for an answer whose check stated no measurement and an empty list for one that ran
	 * and named none, the distinction {@link #putModuleStatements} preserves for every key in this
	 * family. {@code ChartSearchService.UnstatedDosingCeiling} is canonical for what each entry does
	 * and does not assert — in particular that it is NOT a claim that the answer is wrong.
	 *
	 * <p>Both ceilings are spelled exactly as the cited record spells them, so a client can render
	 * them beside the citation without units of its own. They are reference material rather than
	 * anything about the patient, which is what makes them publishable at all; no prose from the
	 * answer or from the rest of the record reaches this key.
	 *
	 * <p><b>Spelled out as a map rather than handed to the mapper</b>, for the reason
	 * {@link #serializeUnstatedFindingSeverities} states of its own key: the KEYS are the contract
	 * README states, so they are written as literals and pinned as literals by
	 * {@code ChartSearchAiUnstatedDosingCeilingTest.theSearchResponseNamesTheCeilingTheAnswerLeftUnstated},
	 * which compares the raw map — so renaming an accessor cannot silently move a documented key.
	 */
	private List<Map<String, Object>> serializeUnstatedDosingCeilings(
			List<UnstatedDosingCeiling> unstated) {
		if (unstated == null) {
			return null;
		}
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		for (UnstatedDosingCeiling entry : unstated) {
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("citation", entry.getCitation());
			map.put("statedCeiling", entry.getStatedCeiling());
			map.put("unstatedCeiling", entry.getUnstatedCeiling());
			out.add(map);
		}
		return out;
	}

	/**
	 * The wire shape of {@code orderStopDates}: one object per cited chart record whose drug order is
	 * no longer in force, {@code citation} the index the answer printed in brackets and
	 * {@code stopDate} when that order stopped being in force — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/315">#315</a>.
	 * {@code null} for an answer whose producer stated no measurement and an empty list for one that
	 * ran and named none, the distinction {@link #putModuleStatements} preserves for every key in
	 * this family. {@code ChartSearchService.OrderStopDate} is canonical for what each entry does and
	 * does not assert — in particular that an order out of force need not publish a stop date, so
	 * absence from this list is never a claim that a cited order is still in force.
	 *
	 * <p>The date goes through {@link #formatDate} rather than being handed to the mapper, so it is
	 * spelled exactly as a citation's own {@code date} is on the same response — a client parses one
	 * format, not two. It is the ORDER's end instant and not the record's clinical date, which
	 * {@code references} already carries for the same citation; that is the value type's own
	 * distinction and is not restated here.
	 *
	 * <p><b>Spelled out as a map rather than handed to the mapper</b>, for the reason
	 * {@link #serializeUnstatedFindingSeverities} states of its own key: the KEYS are the contract
	 * README states, so they are written as literals and pinned as literals by
	 * {@code ChartSearchAiOrderStopDateTest.theSearchResponseNamesTheDateACitedOrderStopped}, which
	 * compares the raw map — so renaming an accessor cannot silently move a documented key.
	 */
	private List<Map<String, Object>> serializeOrderStopDates(List<OrderStopDate> stopDates) {
		if (stopDates == null) {
			return null;
		}
		List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
		for (OrderStopDate entry : stopDates) {
			Map<String, Object> map = new LinkedHashMap<String, Object>();
			map.put("citation", entry.getCitation());
			map.put("stopDate", formatDate(entry.getStopDate()));
			out.add(map);
		}
		return out;
	}

	/**
	 * The wire shape of {@code findingCitations}: {@code carried} injected safety findings the prompt
	 * held, {@code cited} of them the answer's own text anchored a marker for (issue #409) — issue
	 * #395. {@code null} for an answer whose check stated no measurement, never an empty object and
	 * never a zeroed one, because zero is itself a measurement here (a prompt that carried no
	 * finding, which is the shipped default's ordinary state). See
	 * {@code ChartSearchService.FindingCitationExtent}, which is canonical for
	 * what each value does and does not assert — in particular that {@code cited == carried}
	 * certifies nothing about how those findings were stated, and that "cited" is not one reading
	 * across the keys beside it. ADR Decision 97 records that reading key by key and publishes no
	 * rule over them; mutate a check's selection and read the failures.
	 *
	 * <p>The same shape as {@link #serializePairChipExtent} and {@link #serializeActiveOrderClaims},
	 * and deliberately not folded into either: that one counts drug PAIRS a screen found and
	 * reported, the other CLAIMS an answer made and left unevidenced, this one FINDINGS a prompt
	 * carried and an answer cited. A shared serializer would make one rename move three keys.
	 */
	/**
	 * The wire shape of {@code findingPartners}: {@code named} active orders the safety findings this
	 * answer cited name, {@code stated} of them the MODEL's prose stated — the shortfall ADR Decision 99
	 * moved out of {@code findingCitations}'s reach, which counts FINDINGS and so reads clean when one
	 * finding covering five orders is cited and its prose names four.
	 *
	 * <p>{@code null} where the answer cited no finding naming an order or the check made no
	 * measurement; never a zeroed object, because absence of the population is not a measurement of
	 * none. Read it BESIDE the answer
	 * rather than as a description of it: since ADR Decision 100 the module names the orders the prose
	 * left out, so {@code stated < named} beside prose naming them all says the module supplied the
	 * difference. See {@code ChartSearchService.FindingPartnerCoverage}, canonical for both.
	 */
	private Map<String, Object> serializeFindingPartnerCoverage(
			ChartSearchService.FindingPartnerCoverage coverage) {
		if (coverage == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("named", coverage.getNamed());
		map.put("stated", coverage.getStated());
		return map;
	}

	private Map<String, Object> serializeFindingCitationExtent(FindingCitationExtent extent) {
		if (extent == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("carried", extent.getCarried());
		map.put("cited", extent.getCited());
		return map;
	}

	/**
	 * The wire shape of {@code activeOrderClaims}: {@code stated} active-order claims the answer
	 * made, {@code uncited} of them offering no chart record — issue #379, and what
	 * {@code misattributedOrderCitations} could not be read without. {@code null} for an answer whose
	 * check stated no measurement, never an empty object and never a zeroed one, because zero is
	 * itself a measurement here (an answer that stated no such claim). See
	 * {@code ChartSearchService.ActiveOrderClaims}, which is canonical for what each value does and
	 * does not assert, and for the residues of the run unit the two halves share.
	 *
	 * <p>The same shape as {@link #serializePairChipExtent} and deliberately not folded into it: that
	 * one counts drug PAIRS a screen found and reported, this one counts CLAIMS an answer made and
	 * left unevidenced, and a shared serializer would make one rename move both keys.
	 */
	private Map<String, Object> serializeActiveOrderClaims(ActiveOrderClaims claims) {
		if (claims == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("stated", claims.getStated());
		map.put("uncited", claims.getUncited());
		return map;
	}

	/**
	 * The wire shape of {@code interactionClaimPairs} — issue #514: {@code judged} active-order claims
	 * the check reached a verdict on, {@code misattributedCitations} the findings cited for a judged
	 * claim none of them relates, and {@code unfounded} judged claims naming a partner no finding
	 * relates, citing no finding or one relating another of its partners. {@code null} where the check
	 * stated no measurement, never a zeroed object, since zero is itself a measurement.
	 * {@code ChartSearchService.InteractionClaimPairs} is canonical for what each value does and does
	 * not assert. The list is copied, for the reason {@link #putModuleStatements} gives for its
	 * neighbours.
	 */
	private Map<String, Object> serializeInteractionClaimPairs(ChartSearchService.InteractionClaimPairs pairs) {
		if (pairs == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("judged", pairs.getJudged());
		map.put("misattributedCitations", new ArrayList<Integer>(pairs.getMisattributedCitations()));
		map.put("unfounded", pairs.getUnfounded());
		return map;
	}

	/**
	 * Writes the {@code conditionRuleCoverage} key, and is the one place that key is SPELLED.
	 *
	 * <p>Two surfaces state it and neither derives it from the other: {@link #putModuleStatements}
	 * takes it off the answer, where {@code LlmInferenceService} resolved it once per method, and
	 * {@link #chartAlerts} asks {@code DrugSafetyValidator.conditionRuleCoverage()} directly, having no
	 * answer to read it off. What must not diverge is the KEY and the token, which is why the write
	 * itself is shared rather than copied — {@code ChartSearchAiConditionRuleCoverageTest.theKeyIsWrittenInExactlyOnePlace}
	 * counts the literal and fails on a second spelling of it.
	 *
	 * <p>{@code null} is present-and-null, never absent: an omitted key is a client's own guess, and
	 * {@code ChartAnswer.getConditionRuleCoverage()} is canonical for what each value does and does not
	 * assert — in particular that it is a statement about the DATASET and never that any recorded
	 * condition was screened.
	 */
	private static void putConditionRuleCoverage(Map<String, Object> target,
			DrugReferenceLoad.Coverage coverage) {
		target.put("conditionRuleCoverage", coverage == null ? null : coverage.wireToken());
	}

	/**
	 * The wire shape of {@code interactionPairs}: {@code found} above-floor pairs, {@code reported}
	 * of them shown. {@code null} for an answer whose interaction check stated no measurement — never
	 * an empty object and never a zeroed one, because zero is itself a measurement here (a complete
	 * screen that related no pairs). See {@code PairChipExtent}, which is canonical for what the
	 * zero and the absence each do and do not mean, including a screen whose zero is false.
	 */
	private Map<String, Object> serializePairChipExtent(PairChipExtent extent) {
		if (extent == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("found", extent.getFound());
		map.put("reported", extent.getReported());
		// Always present on a stated extent, and null where its arm measured nothing below the floor —
		// the pairwise arms' case (ADR Decision 127). A list, even an empty one, is a measurement.
		List<Map<String, Object>> belowFloor = null;
		if (extent.getBelowFloor() != null) {
			belowFloor = new ArrayList<Map<String, Object>>();
			for (PairChipExtent.BelowFloorPair pair : extent.getBelowFloor()) {
				Map<String, Object> entry = new LinkedHashMap<String, Object>();
				entry.put("drug", pair.getDrug());
				entry.put("partner", pair.getPartner());
				entry.put("severity", pair.getSeverity());
				belowFloor.add(entry);
			}
		}
		map.put("belowFloor", belowFloor);
		return map;
	}

	/**
	 * Emits the {@code references} SSE event carrying the answer's citations before the grounding
	 * pass completes, so the UI can render clickable citations without waiting on Tier-2
	 * verification. A serialization failure is non-fatal — the final {@code done} event re-sends the
	 * references with verdicts — but a client disconnect during the write unwinds the stream like the
	 * other channels (via {@link #writeSseEventOrThrow}).
	 */
	private void sendReferencesEvent(OutputStream out, List<RecordReference> references) {
		String json;
		try {
			Map<String, Object> data = new HashMap<String, Object>();
			data.put("references", serializeReferences(references));
			json = new ObjectMapper().writeValueAsString(data);
		}
		catch (IOException e) {
			log.warn("Could not serialize early references event; the final done event still carries them", e);
			return;
		}
		writeSseEventOrThrow(out, "references", json);
	}

	/**
	 * Writes one SSE event frame.
	 *
	 * <p>The frame is serialized first and then written while holding the {@code out} monitor — the
	 * same monitor {@link SseKeepAlive} takes. The keep-alive writes from its own thread, and two
	 * unsynchronized writers on one servlet output stream can interleave: a comment landing between
	 * an event's {@code event:} line and its {@code data:} lines would split one event into two
	 * malformed ones for every client. Only the write is inside the lock, never the serialization.</p>
	 *
	 * <p>The payload is broken at every terminator {@link #SSE_LINE_TERMINATORS} recognises, because
	 * a line the framing does not end is a line the CLIENT ends — and then the bytes after it are
	 * the client's next FIELD, not this event's data. Three channels carry model output as raw text
	 * ({@code token}, {@code thinking}, {@code preliminary}), which is attacker-influenced by design,
	 * so this split is the whole of what keeps a generated sentence from renaming the event carrying
	 * it; {@link #writeSseEventOrThrow} says which events those are and which are composed here. → ADR Decision 101;
	 * {@code ChartSearchAiSseFrameInjectionTest}.</p>
	 */
	private void writeSseEvent(OutputStream out, String event, String data) throws IOException {
		StringBuilder sb = new StringBuilder();
		sb.append("event: ").append(event).append('\n');
		for (String line : SSE_LINE_TERMINATORS.split(data, -1)) {
			sb.append("data: ").append(line).append('\n');
		}
		sb.append('\n');
		byte[] frame = sb.toString().getBytes("UTF-8");
		synchronized (out) {
			out.write(frame);
			out.flush();
		}
	}

	/**
	 * The keep-alive for one streaming response: one comment written immediately, the rest on a
	 * daemon timer, and a {@link #stop()} that a write already in flight cannot race.
	 *
	 * <p>One timer per response rather than one shared by the module: a single shared thread would let
	 * one request's blocked write stall every other request's keep-alive, which is the failure this
	 * class exists to prevent. The cost is one daemon thread per in-flight streaming response, each
	 * writing 14 bytes every {@link #KEEP_ALIVE_INTERVAL_MS}.</p>
	 */
	private static final class SseKeepAlive {

		private final OutputStream out;

		private final ScheduledExecutorService timer;

		/**
		 * Guarded by {@code out}: set by {@link #stop()} so a task that wakes after the answer is
		 * finished writes nothing.
		 */
		private boolean stopped;

		private SseKeepAlive(OutputStream out, ScheduledExecutorService timer) {
			this.out = out;
			this.timer = timer;
		}

		/**
		 * Writes the first comment and schedules the rest.
		 *
		 * <p>That first write is on the CALLING thread deliberately. The property that matters is
		 * that a byte has left before generation begins; scheduling it would make that a race
		 * against the model's own first token, which is the race this whole mechanism is about.</p>
		 */
		static SseKeepAlive start(OutputStream out, long intervalMillis) {
			ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
				Thread thread = new Thread(runnable, "chartsearchai-sse-keepalive");
				// Daemon so a timer that somehow outlives its request cannot hold up JVM shutdown.
				thread.setDaemon(true);
				return thread;
			});
			SseKeepAlive keepAlive = new SseKeepAlive(out, timer);
			keepAlive.write();
			// Fixed DELAY, not fixed rate: the question a keep-alive answers is "has anything been
			// written lately", so the clock should start when a write finishes. A write to a slow
			// client can block for longer than the interval, and at a fixed rate the executor then
			// owes several runs and fires them back to back into the same congested socket, growing
			// its queue for as long as the congestion lasts.
			timer.scheduleWithFixedDelay(keepAlive::write, intervalMillis, intervalMillis,
					TimeUnit.MILLISECONDS);
			return keepAlive;
		}

		private void write() {
			try {
				// Encoded outside the lock, for the reason writeSseEvent states: the critical section
				// holds the write and nothing else.
				byte[] frame = SSE_KEEP_ALIVE_COMMENT.getBytes("UTF-8");
				synchronized (out) {
					if (stopped) {
						return;
					}
					out.write(frame);
					out.flush();
				}
			}
			catch (IOException e) {
				// The client is gone. The generation loop discovers that on its own next write and
				// unwinds through writeSseEventOrThrow — a keep-alive is never the reason a request
				// fails, and throwing from here would only cancel the schedule in silence.
				log.debug("Could not write SSE keep-alive, client likely disconnected");
			}
			catch (RuntimeException e) {
				// scheduleWithFixedDelay silently unschedules a task that throws — the documented
				// behaviour of both periodic schedule methods — so without this the rest of a long
				// answer would run with no keep-alive and nothing to say why.
				log.warn("SSE keep-alive failed; the schedule continues", e);
			}
		}

		/**
		 * Stops the timer. Once this returns no keep-alive can be in flight or begin: a task already
		 * holding the monitor completes its write before this can take it, and one that takes it
		 * afterwards sees {@code stopped} and returns.
		 */
		void stop() {
			synchronized (out) {
				stopped = true;
			}
			timer.shutdownNow();
		}
	}

	/**
	 * One raw-text channel's held-back half character: a chunk ending in the high half of a surrogate
	 * pair keeps that half here and prepends it to the channel's next chunk, so the two halves of one
	 * code point are always encoded by the same {@link #writeSseEvent} call (issue #438).
	 *
	 * <p>Each frame is encoded on its own, and an encoder handed an unpaired surrogate substitutes
	 * {@code ?} for it — so a code point the model streamed across two chunks reached the client as
	 * {@code ??}. Why the half is withheld per CHANNEL, rather than encoded through one encoder for the
	 * whole response, is ADR Decision 101.</p>
	 *
	 * <p>What it does with malformed text: a held half followed by anything but a low half is prepended
	 * all the same and encoded as {@code ?}, as before; a held half still pending when the channel ends
	 * is never written. Neither is a character.</p>
	 */
	private static final class WholeCodePoints {

		/** The high half held back from the last chunk, or {@code 0} when none is. */
		private char pending;

		/**
		 * The text of {@code chunk} that is safe to encode now, or {@code null} when the whole of it
		 * was held back and no frame should be written.
		 *
		 * @throws NullPointerException on a {@code null} chunk, which the writer's split refused before
		 *         this existed and which must not now be prepended to a held half as the text
		 *         {@code "?null"}
		 */
		String take(String chunk) {
			Objects.requireNonNull(chunk, "a streamed chunk");
			String text = pending == 0 ? chunk : pending + chunk;
			pending = 0;
			if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
				pending = text.charAt(text.length() - 1);
				text = text.substring(0, text.length() - 1);
				return text.isEmpty() ? null : text;
			}
			return text;
		}
	}

	/**
	 * {@link #writeSseEventOrThrow} for a raw-text channel's chunk once {@link WholeCodePoints#take}
	 * has had it: writes nothing when {@code text} is {@code null}, a chunk held back whole.
	 */
	private void writeTextEventOrThrow(OutputStream out, String event, String text) {
		if (text != null) {
			writeSseEventOrThrow(out, event, text);
		}
	}

	/**
	 * Writes an SSE event, converting a client-disconnect {@link IOException} into the
	 * {@link ClientDisconnectedException} the streaming loop unwinds on. Every event
	 * {@code streamAnswer} writes inside its try goes through here — the three raw-text channels
	 * ({@code token}, {@code thinking}, {@code preliminary}), {@code references}, {@code done} in
	 * either shape and {@code grounded} — so a refused write means the same thing on every frame.
	 * The {@code error} events are written from the catches with {@link #writeSseEvent}, each
	 * handling its own refusal.
	 *
	 * <p>Callers serialize before they call, so a serialization failure never reaches the catch
	 * below and is never mistaken for the client going away.</p>
	 */
	private void writeSseEventOrThrow(OutputStream out, String event, String data) {
		try {
			writeSseEvent(out, event, data);
		}
		catch (IOException e) {
			log.debug("Client disconnected during streaming ({})", event);
			throw new ClientDisconnectedException(e);
		}
	}

	/**
	 * The client refused a frame of the stream — thrown by {@link #writeSseEventOrThrow} and by
	 * nothing else, so it is the one failure {@code streamAnswer} reports as a disconnect. A type
	 * rather than a cause test, because an engine's transport failure carries an
	 * {@link IOException} cause as well (issue #451).
	 */
	private static final class ClientDisconnectedException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		ClientDisconnectedException(Exception cause) {
			super("Client disconnected", cause);
		}
	}

	private void writeJsonError(HttpServletResponse response, int status, String message)
			throws IOException {
		writeJsonBody(response, status, errorResponse(message));
	}

	private void writeJsonBody(HttpServletResponse response, int status, Object body)
			throws IOException {
		response.setStatus(status);
		response.setContentType("application/json");
		response.setCharacterEncoding("UTF-8");
		new ObjectMapper().writeValue(response.getOutputStream(), body);
	}

	private Map<String, String> errorResponse(String message) {
		Map<String, String> error = new HashMap<String, String>();
		error.put("error", message);
		return error;
	}

	private Map<String, String> providerNotEnabledError(String message) {
		Map<String, String> error = new LinkedHashMap<String, String>();
		error.put("error", message);
		error.put("problemCode", "provider_not_enabled");
		return error;
	}
}
