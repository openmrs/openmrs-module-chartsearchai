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

import java.util.concurrent.CancellationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartTooLargeException;
import org.openmrs.module.chartsearchai.api.provider.CancellationSignal;
import org.openmrs.module.chartsearchai.api.ChartSearchService;
import org.openmrs.module.chartsearchai.api.impl.LlmProvider.LlmResponse;
import org.openmrs.module.chartsearchai.reference.AlreadyOrderedDrug;
import org.openmrs.module.chartsearchai.reference.ChartReadStatus;
import org.openmrs.module.chartsearchai.reference.ConflictingOrderStatement;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.ModuleAnswerStatement;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjector;
import org.openmrs.module.chartsearchai.reference.DrugReferenceLoad;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Answers natural language questions about a patient's chart using direct
 * LLM inference. Delegates chart assembly (querystore retrieval + serialization)
 * to {@link ChartBuildingStrategy} and focuses on the LLM call and citation
 * handling. The static helpers on this class are thin {@link QueryPreprocessor}
 * delegates kept for backward-compatible test access; new code should call the
 * underlying class directly.
 *
 * <p>The {@code protected resolve*} methods and package-private setters exposed
 * here are test seams, not an extension point. Subclassing this bean outside the
 * test package is not a supported integration; Spring wiring assumes the singleton
 * is this concrete class.
 */
@Service("chartSearchAi.llmInferenceService")
public class LlmInferenceService implements ChartSearchService {

	private static final Logger log = LoggerFactory.getLogger(LlmInferenceService.class);

	/** The order a client reads references in: newest record first, an undated one last. */
	private static final Comparator<RecordReference> NEWEST_FIRST = Comparator.comparing(RecordReference::getDate,
			Comparator.nullsLast(Comparator.reverseOrder()));

	/** Sink for the progressive-reasoning preview pass's answer tokens: the preview's answer is never
	 *  shown — only its reasoning surfaces, and only the full-chart pass is committed. */
	private static final Consumer<String> DISCARD_TOKENS = token -> { };

	@Autowired
	private LlmProvider llmProvider;

	@Autowired
	private ChartBuildingStrategy chartBuildingStrategy;

	@Autowired
	private CitationGroundingVerifier citationGroundingVerifier;

	@Autowired
	private DrugReferenceInjector drugReferenceInjector;

	@Autowired
	private DrugSafetyValidator drugSafetyValidator;

	@Autowired
	private TokenCounter tokenCounter;

	/** Test seam: production wires {@link CitationGroundingVerifier} via {@link Autowired}. */
	void setCitationGroundingVerifier(CitationGroundingVerifier citationGroundingVerifier) {
		this.citationGroundingVerifier = citationGroundingVerifier;
	}

	/** Test seam: production wires {@link DrugReferenceInjector} via {@link Autowired}. */
	void setDrugReferenceInjector(DrugReferenceInjector drugReferenceInjector) {
		this.drugReferenceInjector = drugReferenceInjector;
	}

	/** Test seam: production wires {@link DrugSafetyValidator} via {@link Autowired}. */
	void setDrugSafetyValidator(DrugSafetyValidator drugSafetyValidator) {
		this.drugSafetyValidator = drugSafetyValidator;
	}

	/** Test seam: production wires the engine-specific exact counter via Spring. */
	void setTokenCounter(TokenCounter tokenCounter) {
		this.tokenCounter = tokenCounter;
	}

	/** Test seam: production wires {@link LlmProvider} via {@link Autowired}.
	 *  Package-private to allow {@code LlmInferenceServiceWarmupIntegrationTest} to
	 *  inject a stub without bringing up Spring; matches the seam pattern established
	 *  in {@code QueryStoreChartBuilder}. */
	void setLlmProvider(LlmProvider llmProvider) {
		this.llmProvider = llmProvider;
	}

	/** Test seam: production wires {@link ChartBuildingStrategy} via {@link Autowired}. */
	void setChartBuildingStrategy(ChartBuildingStrategy chartBuildingStrategy) {
		this.chartBuildingStrategy = chartBuildingStrategy;
	}

	@Override
	public ChartAnswer search(Patient patient, String question) {
		// LOG FORMAT — stable contract: operators grep these fields for SLO dashboards
		// and latency triage. Renaming a field is a breaking change. Field set:
		// patient, chartBuildMs, llmMs, totalMs, inputTokens, cachedTokens, outcome={ok,error}.
		// cachedTokens is meaningful only on engines that report KV-cache reuse in their
		// usage metadata (LocalLlmEngine populates it; remote engines may report 0 always).
		// try/finally so an exception from buildChart or LLM still emits a timing line —
		// otherwise the exact queries operators most need to diagnose would be invisible.
		long buildStart = System.currentTimeMillis();
		long buildMs = 0;
		long llmMs = 0;
		long inputTokens = 0;
		long cachedTokens = 0;
		String outcome = "error";
		try {
			AssembledChart assembled = assembleChart(patient, question, CancellationSignal.NONE);
			// Whether this layer's two stamped chart reads happened (issue #247). The injector's pass
			// is what states it; ChartAnswer.getChartReadForSafety() is canonical for the three answers
			// and for why that pass rather than validate's.
			ChartReadStatus chartRead = assembled.chartRead;
			// The KV seed and scope, as searchStreaming takes them (ADR Decision 164): the chart before injection,
			// and no scope for a query-scoped slice.
			String uninjectedRecords = chartTextOrPlaceholder(assembled.uninjected);
			String kvCacheScope = assembled.uninjected.isQueryScoped() ? null : kvCacheScopeFor(patient);
			PatientChart chart = assembled.injected;
			// The question as the drug-safety layer reads it: the clinician's own words, or the module's medication check
			// where the model read a question the router found no reading in as asking about her drugs (ADR Decision 489).
			// Every safety read below takes it; retrieval above and the model's prompt keep the question as typed.
			String safetyQuestion = assembled.safetyQuestion;
			// Resolved once, off the chart that was actually assembled, and carried on the answer —
			// so the audit row the REST layer writes states the mode instead of re-deriving it
			// (issue #178). After inject() deliberately: that is the chart the LLM sees.
			String searchMode = chartBuildingStrategy.searchModeLabel(chart);
			// And, off the same chart and for the same reason, how much of it is the module's own
			// reference material (issue #229). After inject() is not incidental: that is the chart the
			// LLM sees, and the injector is what appends the records being measured. Carried on the
			// answer because by audit-write time this chart is gone.
			ChartSearchAiUtils.ReferenceSlice referenceSlice =
					ChartSearchAiUtils.referenceSlice(chart.getMappings());
			// And, off the same chart, the drug class the module reports as named-but-unresolved
			// (issue #354). Read off the injected chart rather than by asking the question again, so
			// the wire statement and the prompt record cannot disagree — the reason is at
			// ChartSearchAiUtils.unresolvedDrugClass. It is carried because a prompt record only
			// reaches a client if the model cites it, which on the issue's own reproduction it did
			// not.
			String unresolvedDrugClass = ChartSearchAiUtils.unresolvedDrugClass(chart.getMappings());
			// And what this install's contraindication screen had to ask the patient's recorded
			// conditions WITH (issue #378). A load-time verdict rather than a reading of this chart,
			// so it is resolved here only to keep every module statement in one place; it is carried
			// for the reason the three above are — nothing a /search consumer reads could otherwise
			// tell a screen that cannot fire from one that asked and found nothing.
			DrugReferenceLoad.Coverage conditionRuleCoverage =
					drugSafetyValidator.conditionRuleCoverage();
			// Beside it and for the same reason: the dose ceiling is the one screen that reads her AGE,
			// and a client can say "not checked against her age" only where the answer says it had none.
			DrugReferenceLoad.Coverage doseCeilingCoverage = drugSafetyValidator.doseCeilingCoverage();
			// And whether this chart's prompt asks the model for one line per safety finding (issue
			// #397). After inject() deliberately, as searchMode, referenceSlice and
			// unresolvedDrugClass above are — and this one means NOTHING anywhere else:
			// DrugReferenceInjector is the sole producer of `safety_finding` mappings, so a read
			// hoisted above that line is unconditionally false and #397's whole payload is reverted
			// with the build green. A local for the same reason they are, and so that this comment
			// has somewhere to live.
			boolean enumerateFindings = severalFindingsAboutOneDrug(chart);
			// And whether the prompt carries the module's reference records, which decides the local
			// engine's repetition penalty (issue #512, ADR Decision 117). Off the slice above, and so
			// off the post-inject chart for the reason it is.
			LlmEngine.ReferenceRecords referenceRecords = LlmEngine.ReferenceRecords.in(referenceSlice);
			buildMs = System.currentTimeMillis() - buildStart;

			// Issue #469: a question the module resolved itself is answered from its own findings, and
			// the model is not asked to restate them. One method for both paths, so they cannot differ.
			if (answersFromTheModule(chart)) {
				ChartAnswer answer = answerFromTheModule(patient, safetyQuestion, chart, searchMode,
						referenceSlice, unresolvedDrugClass, chartRead.stated(), conditionRuleCoverage, doseCeilingCoverage,
						token -> { }, refs -> { }, ungrounded -> { });
				outcome = "ok";
				return answer;
			}

			long llmStart = System.currentTimeMillis();
			// The drugs the question proposes that her orders already carry (issue #548), off the
			// post-inject chart for the reason the flag above is: the injector is the stamp's only writer.
			LlmResponse response = llmProvider.search(chartTextOrPlaceholder(chart),
					chart.getFocusIndices(), question, kvCacheScope, uninjectedRecords, enumerateFindings,
					referenceRecords, chart.getDrugsAlreadyOrdered());
			response = readAgainstTheChart(response, chart);
			llmMs = System.currentTimeMillis() - llmStart;
			inputTokens = response.getInputTokens();
			cachedTokens = response.getCachedTokens();

			List<RecordReference> cited = extractCitedReferences(response.getAnswer(),
					response.getCitations(), chart.getMappings());
			// Issue #398, before every check below and before grounding: each of them judges the
			// answer this method is about to publish, so a repair running after any of them would
			// leave that key describing prose the caller never receives.
			List<Integer> owedRepair = findingsOwedARepair(response.getAnswer(), cited,
					chart.getMappings());
			if (!owedRepair.isEmpty()) {
				// Into llmMs and not beside it: the repair IS a second inference, and a timing line
				// that left it out would under-report precisely the cost this feature adds, on the
				// field an operator reads to decide whether to keep paying it.
				long repairStart = System.currentTimeMillis();
				response = withRepairedFindingEnumeration(response,
						llmProvider.search(chartTextOrPlaceholder(chart), chart.getFocusIndices(),
								findingEnumerationRepairQuestion(owedRepair), kvCacheScope, uninjectedRecords, false,
								referenceRecords, noDrugsAlreadyOrdered()),
						owedRepair, chart.getMappings());
				response = readAgainstTheChart(response, chart);
				llmMs += System.currentTimeMillis() - repairStart;
				cited = extractCitedReferences(response.getAnswer(), response.getCitations(),
						chart.getMappings());
				inputTokens = response.getInputTokens();
				cachedTokens = response.getCachedTokens();
			}
			// Issue #515: whether the answer's caution lead says a drug can be given beside a withholding finding
			// about it (ChartSearchService.CautionLedOverWithholding is canonical for what an entry asserts,
			// and whose withholding a question-pair finding's clause states). Resolved here, after the repair,
			// for the reason the searchStreaming twin states: one answer, and the one the early done carries there.
			List<ChartSearchService.CautionLedOverWithholding> cautionLedOverWithholding =
					CautionLeadOverWithholdingCheck.report(patient, response.getAnswer(), chart.getMappings(),
							drugSafetyValidator);
			// ADR Decision 135: an order the answer says has ended where no record does. Of the model's answer
			// before anything is appended, so the module's own ended-order sentence is never read as one.
			List<String> unsupportedEndedOrderClaims = EndedOrderClaimCheck.report(patient, response.getAnswer(),
					chart.getMappings(), drugSafetyValidator);
			ClassCodeFidelityCheck.reportClassCodeDefects(patient, question, response.getAnswer(),
					cited, chart.getMappings());
			// The prose check's own answer, carried rather than re-derived (issue #337 round two): a
			// consumer could not re-ask it if it wanted to, the chart being gone by REST time, and a
			// second walk would be the two-resolutions-that-agree shape #151 forbids.
			List<Integer> unfaithfullyRenderedCitations =
					ReferenceProseFidelityCheck.reportUnfaithfulReferenceProse(patient,
							response.getAnswer(), cited, chart.getMappings());
			// And the third of them (issue #377): the chart citations the answer offered as evidence
			// of an active drug order that cannot be one. Carried rather than re-derived for the
			// reason its neighbour is — the chart is gone by REST time.
			// Both of its answers come off ONE report: the citations that cannot be the order, and
			// how many active-order claims the answer made against how many offered no chart record
			// at all (issue #379). Destructured here rather than re-asked, because a second walk is
			// the two-resolutions-that-agree shape #151 forbids — and because a failed check must
			// state no measurement on BOTH keys, which one null report gives and two calls could not.
			ActiveOrderCitationFidelityCheck.Report activeOrderReport =
					ActiveOrderCitationFidelityCheck.examineActiveOrderClaims(patient,
							response.getAnswer(), cited, chart.getMappings());
			List<Integer> misattributedOrderCitations =
					activeOrderReport == null ? null : activeOrderReport.getMisattributed();
			ActiveOrderClaims activeOrderClaims =
					activeOrderReport == null ? null : activeOrderReport.getClaims();
			// And the fourth (issue #337 round three): the cited safety findings whose RATING the
			// answer states nowhere. Carried rather than re-derived for the reason its neighbours
			// are — the chart, which is where the rating travels, is gone by REST time.
			List<ChartSearchService.UnstatedFindingSeverity> unstatedFindingSeverities =
					SafetyFindingSeverityFidelityCheck.reportUnstatedFindingSeverities(patient,
							response.getAnswer(), cited, chart.getMappings());
			// And its inverse (issue #560): a rating the answer attaches, in the sentence citing it, to a
			// finding that carries none. Carried for the reason the fourth is.
			List<ChartSearchService.UnfoundedFindingSeverity> unfoundedFindingSeverities =
					UnfoundedFindingSeverityCheck.reportUnfoundedFindingSeverities(patient,
							response.getAnswer(), cited, chart.getMappings());
			// ADR Decision 136: a cited finding's unknown-significance qualifier the answer drops. Carried for the
			// reason its neighbours are, and null on the early done for the same reason.
			List<Integer> unstatedSignificanceQualifiers = SignificanceQualifierCheck.report(patient,
					response.getAnswer(), cited, chart.getMappings());
			// And the fifth (issue #395): the findings the prompt carried, counted against the ones
			// the answer cited. ChartSearchService.ChartAnswer.getFindingCitationExtent() is
			// canonical for what that measures and for the gap it was published to fill.
			//
			// What "the answer cited it" means is NOT one reading across the keys above: some take
			// the markers the prose anchors, some the resolution's union. ADR Decision 97 records it
			// key by key and publishes no mapping over them, every attempt at one so far having been
			// falsified. So do not narrow a sibling key on the strength of a grouping — for
			// ClassCodeFidelityCheck, whose #142 leg POOLS the cited records' codes as support,
			// narrowing would ADD accusations rather than remove them. Mutate a check's selection and
			// read the failures.
			// Carried rather than re-derived for the reason its neighbours are: the chart, which is
			// the carrier of the population, is gone by REST time.
			FindingCitationExtent findingCitationExtent =
					SafetyFindingCitationExtentCheck.measureFindingCitations(patient,
							response.getAnswer(), cited, chart.getMappings());
			// And the sixth (issue #276): the cited reference records whose answer quoted one of the
			// dosing ceilings they publish and left a stricter one from the same record unstated. It
			// judges no finding — a claim about a cited reference record.
			// Carried rather than re-derived for the reason its neighbours are: the ceilings travel
			// on the chart, and the chart is gone by REST time.
			List<ChartSearchService.UnstatedDosingCeiling> unstatedDosingCeilings =
					DosingCeilingFidelityCheck.reportUnstatedDosingCeilings(patient,
							response.getAnswer(), cited, chart.getMappings());
			// And the statement none of the checks above is (issue #315): the cited chart records whose
			// drug order has ended, each with the date it ended. A projection rather than a check —
			// it judges no prose and reports no discrepancy — so it lives in ChartSearchAiUtils beside
			// the chart's other statements. Carried rather than re-derived for the reason its
			// neighbours are: the stop date travels on the chart, and the chart is gone by REST time.
			List<ChartSearchService.OrderStopDate> orderStopDates =
					ChartSearchAiUtils.orderStopDates(response.getAnswer(), cited, chart.getMappings());
			List<RecordReference> references = groundReferences(response.getAnswer(), cited,
					chart.getMappings());
			// A per-call sink, never a field: the validator is a Spring singleton, so a field would be
			// one slot shared by every concurrent request (issue #172). What it hears is how bounded
			// the interaction list behind these chips is — the statement issue #336 exists for, and one
			// no consumer can re-derive from the chips themselves. Which arm states it, and when none
			// does, is PairChipExtent's and ChartAnswer.getPairChipExtent()'s to say, not a sink site's.
			PairChipExtent.Sink pairExtent = new PairChipExtent.Sink();
			DrugSafetyValidator.SafetyCheckResult safetyResult = drugSafetyValidator.validateWithStatus(
					response.getAnswer(), QuestionSafetyCheckRequest.reading(safetyQuestion), patient, chart.getMappings(),
					pairExtent);
			List<SafetyWarning> safetyWarnings = safetyResult.getWarnings();
			// MEASURED on the model's own prose, so the key reports what the MODEL stated; the answer is
			// COMPLETED below, so what a client is handed names every order the findings it CITES cover
			// (issue #516) — `cited`, off the injected records, and never the chips above, which include
			// findings the answer never mentioned. Two different answers to two different questions —
			// see FindingPartnerCoverage.
			ChartSearchService.FindingPartnerCoverage findingPartnerCoverage =
					FindingPartnerCoverageCheck.measure(patient, response.getAnswer(), cited,
							chart.getMappings(), drugSafetyValidator);
			// And whether each "X interacts with active order Y" claim the model wrote states a pair the
			// findings relate (issue #514). After validate() because the chips are part of what can
			// relate a pair, and on the MODEL's prose, before anything below appends to it.
			ChartSearchService.InteractionClaimPairs interactionClaimPairs =
					InteractionClaimPairFidelityCheck.examine(patient, response.getAnswer(), cited,
							chart.getMappings(), safetyWarnings);
			String completedAnswer = FindingPartnerCoverageCheck.withUnstatedPartnersNamed(
					response.getAnswer(), cited, chart.getMappings(), drugSafetyValidator);
			// And, beside it and asked of the MODEL's prose too, what the chart records of a drug held
			// only as an ended order where the answer did not say it (issue #472, ADR Decision 110).
			completedAnswer = EndedOrderStatement.withEndedOrdersStated(completedAnswer,
					EndedOrderStatement.unstatedEndedOrders(response.getAnswer(), safetyWarnings,
							drugSafetyValidator));
			// And the findings about the drug proposed against her own orders the answer does not cite (ADR
			// Decision 147), asked of the MODEL's prose.
			completedAnswer = OwnOrderFindingStatement.withUnstatedOwnOrderFindings(completedAnswer, cited,
					chart.getMappings(), chart.getProposalOwnOrderFindingLines());
			// And the drugs the question listed as hers that her chart holds no active order for (issue
			// #515), as the pre-answer pass stamped them on the chart.
			completedAnswer = ListedDrugStatement.withListedDrugsStated(completedAnswer,
					chart.getListedDrugsWithNoActiveOrder());
			// And that a dose the question states was not checked, where the dataset publishes no dose ceiling (ADR
			// Decision 274).
			completedAnswer = DoseStatement.withDoseNotChecked(completedAnswer, chart.statesADose(), doseCeilingCoverage);
			// And the drug-class note's own sentence where the answer does not cite the note (ADR Decision 166).
			completedAnswer = DrugClassStatement.withDrugClassStated(completedAnswer, unresolvedDrugClass, cited);
			// And which of her orders are in that class, where its ATC group IS the class (ADR Decision 275).
			completedAnswer = DrugClassMembersStatement.withMembersStated(completedAnswer, chart.getNamedClassAtcGroup(),
					chart.getOrdersInTheNamedClass());
			// And which drug the data's name in the answer is, where the question named it otherwise (ADR Decision 277).
			completedAnswer = NameAsAskedStatement.withNamesAsAskedStated(completedAnswer, chart.getNamedAsAsked());
			// And that no interaction check was run for a word in its drug place the data has no near name for (ADR
			// Decision 384).
			completedAnswer = UncheckedWordStatement.withUncheckedWordStated(completedAnswer,
					chart.getUncheckedWordStatement());
			// And, on a question asking only for her allergies, which of her own orders conflict with them
			// (ADR Decision 124), or after a model's answer that names such an order (ADR Decision 210) — last, so it
			// follows every sentence the module appends, and it marks the chips it states, which is why the chips it
			// hands back are the ones the answer carries.
			// ADR Decision 138's record numbers are joined first, so the records the statement cites are attached for
			// the findings it states (ADR Decision 168).
			ConflictingOrderStatement.Stated conflicting = ConflictingOrderStatement.state(safetyQuestion, completedAnswer,
					DrugReferenceInjector.withFindingCitations(safetyWarnings, chart.getMappings()),
					chart.getOrderRecordNumbers(), recordsTheModelCites(response.getAnswer(), cited), chart.getMappings());
			completedAnswer = conflicting.getAnswer();
			safetyWarnings = aboutTheDrugAsked(conflicting.getWarnings(), chart, safetyQuestion);
			// And the order records it cites, as the module's, by the one method that decides which indices become
			// references; after grounding, which judges what the MODEL cited.
			List<RecordReference> answerReferences = withReferencesTheModuleStated(references,
					statedByTheModule(OwnOrderFindingStatement.citedRecords(response.getAnswer(), cited,
							chart.getMappings(), chart.getProposalOwnOrderFindingLines()),
							conflicting.getCitedOrderRecords()), chart.getMappings());
			ChartAnswer answer = new ChartAnswer(completedAnswer, answerReferences,
					response.getInputTokens(), response.getOutputTokens(),
					response.getCachedTokens(), safetyWarnings, searchMode, referenceSlice,
					pairExtent.stated(), unresolvedDrugClass, unfaithfullyRenderedCitations,
					misattributedOrderCitations, unstatedFindingSeverities, unstatedDosingCeilings,
					activeOrderClaims,
					findingCitationExtent, chartRead.stated(), conditionRuleCoverage, orderStopDates,
					findingPartnerCoverage, false, interactionClaimPairs, cautionLedOverWithholding,
					unfoundedFindingSeverities, doseCeilingCoverage, unsupportedEndedOrderClaims,
					unstatedSignificanceQualifiers, safetyResult.getStatus(), safetyResult.getIssues(),
					OwnOrderFindingStatement.statedFindings(response.getAnswer(), cited, chart.getMappings(),
							chart.getProposalOwnOrderFindingLines()), !chart.getHistoryQuestionDrugRows().isEmpty(),
					// A list the model wrote is shown as its own heading and its count (ADR Decision 528).
					ModelAnswerList.summaryOf(response.getAnswer()), false, chart.getWithheldTypes(),
					// Under it, the answer as published, the module's own sentences after the model's included.
					detailsUnder(completedAnswer, ModelAnswerList.summaryOf(response.getAnswer()),
							Collections.<String> emptySet()));
			outcome = "ok";
			return answer;
		}
		finally {
			log.info("[timing] search patient={} chartBuildMs={} llmMs={} totalMs={} inputTokens={} cachedTokens={} outcome={}",
					patient == null ? null : patient.getPatientId(),
					buildMs, llmMs, buildMs + llmMs,
					inputTokens, cachedTokens, outcome);
		}
	}

	@Override
	public void warmup(Patient patient) {
		warmup(patient, false);
	}

	@Override
	public void warmup(Patient patient, boolean pin) {
		// Two operational kill switches first, each as its own early-return so the downstream
		// usePreFilter() GP read is not evaluated when warmup is fundamentally impossible.
		if (!resolveWarmupEnabled()) {
			return;
		}
		if (!llmProvider.supportsWarmup()) {
			return;
		}
		// Chart-byte-stability gate — the single warmup-viability decision point. queryScoped mode
		// produces question-DEPENDENT slice prompts, so there is no stable full-chart prefix to
		// prime and warmup must not run (it would prefill bytes no real query reuses).
		if (!shouldRunWarmup(chartBuildingStrategy.usePreFilter(), resolveQueryScopedMode())) {
			return;
		}
		PatientChart chart = chartBuildingStrategy.buildChart(patient, "");
		// Race guard: trust the CHART, not a re-read of the chartMode GP. If the mode read that
		// gated this warmup disagreed with the read that built the chart (transient GP-read
		// failure, or an operator flip in between), persisting a question-dependent slice under
		// the patient's KV scope would purge their real full-chart entry — pinned entries
		// included. A skipped warmup is always safe; a mis-scoped persist is not.
		if (chart.isQueryScoped()) {
			return;
		}
		// Pass the patient UUID as the KV-cache scope so the local engine can replace this patient's
		// stale on-disk entry when their chart changes, instead of leaving an orphan per chart version.
		// pin=true (prewarm bootstrap) exempts the saved entry from the LRU cap so it joins the durable
		// warm corpus; the chart-open path passes pin=false.
		llmProvider.warmup(chartTextOrPlaceholder(chart),
				patient == null ? null : patient.getUuid(), pin);
	}

	/** Test seam wrapping the static {@link #isWarmupEnabled()}; production delegates,
	 *  tests override to control the gate without an OpenMRS context. */
	protected boolean resolveWarmupEnabled() {
		return isWarmupEnabled();
	}

	/** Test seam wrapping {@link ChartSearchAiUtils#isGroundingEnabled()}; production
	 *  delegates, tests override to exercise the grounding path without an OpenMRS context. */
	protected boolean resolveGroundingEnabled() {
		return ChartSearchAiUtils.isGroundingEnabled();
	}

	/**
	 * Whether an answer short of the findings its prompt carried is repaired by asking again —
	 * issue #398, {@code chartsearchai.drugSafety.repairFindingEnumeration}, shipping OFF.
	 * {@code protected} for the reason its siblings are: a test drives the two answer paths with no
	 * OpenMRS runtime behind them, and a repair gated on an unreadable global property would be
	 * silently untested on the arrangement it exists for.
	 */
	protected boolean resolveFindingEnumerationRepair() {
		// AND-ed with issue #403's mode, and the direction is the point: where the prompt asked the
		// model to SUMMARISE the findings rather than list them, an answer citing fewer than the
		// prompt carried is the ASKED-FOR shape, so a repair would re-add exactly the enumeration
		// that mode removes — one inference per answer to undo the change the operator turned on.
		// Suppressed here rather than at the repair's own call site so the two toggles cannot be read
		// in different orders on the two answer paths.
		if (ChartSearchAiUtils.getBooleanGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_FINDINGS_RENDERED_BY_CLIENT,
				ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_FINDINGS_RENDERED_BY_CLIENT)) {
			// SAID rather than done silently, because since the summarise mode became the DEFAULT this
			// branch overrides a setting the operator had to go out of their way to turn on. An
			// operator who wants the repair has to turn the summarise mode off, and a log line is how
			// they find that out without reading this method.
			if (ChartSearchAiUtils.getBooleanGlobalProperty(
					ChartSearchAiConstants.GP_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION)) {
				log.warn("{} is on, so {} is not applied — prose asked to summarise is short of the "
						+ "findings by design. Turn the first off to use the repair.",
						ChartSearchAiConstants.GP_DRUG_SAFETY_FINDINGS_RENDERED_BY_CLIENT,
						ChartSearchAiConstants.GP_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION);
			}
			return false;
		}
		return ChartSearchAiUtils.getBooleanGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION,
				ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION);
	}

	/**
	 * Pure-logic decision for whether the current retrieval mode produces a
	 * question-independent chart prefix that warmup can usefully prime. Warmup
	 * primes the cache with one specific prompt prefix; that only pays off if
	 * real queries will reuse those same bytes. Operational kill switches
	 * (warmup disabled, provider doesn't support warmup) are checked at the
	 * {@link #warmup(Patient)} call site instead, so this helper focuses
	 * narrowly on chart-byte-stability semantics.
	 *
	 * <p>Within the fullChart mode (this overload's scope), every configuration since the
	 * querystore migration (#51) produces a question-independent chart prefix, so warmup is viable:
	 * <ul>
	 *   <li>{@code preFilter=false} — {@link QueryStoreChartBuilder} returns the patient's full
	 *       chart via {@code getPatientChart}; bytes do not vary with the question, which is what
	 *       makes warmup viable. They are not, however, permanent: since issue #317 a drug-order
	 *       record also states whether its order is in force, so an order lapsing moves the bytes
	 *       from that record onward and warmup's primed prefix is reusable only up to it. See
	 *       {@code QueryStoreChartBuilder}'s class javadoc for what that costs.</li>
	 *   <li>{@code preFilter=true} — full chart plus a small trailing "Records ranked by
	 *       similarity to the query: ..." focus hint. The records section (the bulk of the prompt)
	 *       is byte-identical across queries; the hint and the question vary only at the very end,
	 *       where they don't break llama-server's prefix-cache match.</li>
	 * </ul>
	 *
	 * <p>The per-query chart prefix this decision point was reserved for now exists:
	 * {@code chartsearchai.chartMode=queryScoped} builds question-dependent slice prompts, gated by
	 * the {@link #shouldRunWarmup(boolean, boolean)} overload. This one-arg form remains the
	 * fullChart-mode contract (and its tests remain the fullChart spec).
	 */
	static boolean shouldRunWarmup(boolean preFilterEnabled) {
		return true;
	}

	/**
	 * As {@link #shouldRunWarmup(boolean)} but aware of the {@code chartsearchai.chartMode} GP:
	 * queryScoped mode assembles a question-dependent slice per query, so no warmup prefix can
	 * ever be reused — warmup (and the per-patient KV scope, see {@link #kvCacheScopeFor}) must
	 * disengage. This is exactly the "future per-query mode" the one-arg overload's contract
	 * reserved this decision point for.
	 */
	static boolean shouldRunWarmup(boolean preFilterEnabled, boolean queryScopedMode) {
		return shouldRunWarmup(preFilterEnabled) && !queryScopedMode;
	}

	/**
	 * The KV-cache scope (patient UUID) to pass on the streaming query path so the local engine can
	 * restore this patient's prefilled chart from disk when the prompt cache is cold and persist a
	 * fresh cold prefill — or {@code null} when the engine must do no disk KV work. Gated by the SAME
	 * chart-byte-stability condition as {@link #shouldRunWarmup}: only when the chart prefix is
	 * question-independent does a per-patient KV entry match the next query. (Whether to PROACTIVELY
	 * warm is a separate toggle; query-path restore is a pure latency win whenever the chart is
	 * stable, so it is intentionally NOT gated on {@code chartsearchai.warmup.enabled} — operators
	 * disable on-disk KV entirely via {@code chartsearchai.llm.kvCacheDir=off}.)
	 */
	String kvCacheScopeFor(Patient patient) {
		if (patient == null || patient.getUuid() == null) {
			return null;
		}
		if (!shouldRunWarmup(chartBuildingStrategy.usePreFilter(), resolveQueryScopedMode())) {
			return null;
		}
		return patient.getUuid();
	}

	/** Test seam wrapping {@link ChartBuildingStrategy#queryScopedMode()}; production delegates,
	 *  tests override to exercise the queryScoped gating without an OpenMRS context. */
	protected boolean resolveQueryScopedMode() {
		return chartBuildingStrategy.queryScopedMode();
	}

	/** Test seam wrapping {@link PipelineSettings#progressiveReasoningEnabled()}; production
	 *  delegates, tests override to exercise the preview path without an OpenMRS context. */
	protected boolean resolveProgressiveReasoningEnabled() {
		return PipelineSettings.progressiveReasoningEnabled();
	}

	/**
	 * Progressive reasoning (stage 1): when {@code chartsearchai.progressiveReasoning.enabled}, run a
	 * fast LLM pass over ONLY the querystore top-K focused chart and stream its reasoning to
	 * {@code previewReasoningConsumer} — the dedicated preliminary channel on the 7-arg path (or the
	 * reasoning channel via the 6-arg overload) — ahead of the unchanged full-chart answer. The
	 * focused chart is a few hundred tokens vs the full chart's several thousand, so on a GPU-less
	 * host its prefill — and thus time-to-first-reasoning — is far smaller. Quality is unaffected:
	 * the preview's answer tokens are discarded ({@link #DISCARD_TOKENS}); only the full-chart pass
	 * (run by the caller after this) is committed; and the preview uses a {@code null} KV scope so it
	 * does no on-disk KV I/O and never writes the patient's persisted full-chart KV entry. (It does
	 * occupy llama-server's single slot, so the full pass that follows restores the full-chart KV
	 * from disk rather than reusing warm RAM — keep {@code chartsearchai.llm.kvCacheDir} enabled.)
	 * A preview failure is
	 * swallowed — the full-chart answer is authoritative and must never be blocked by this optional
	 * speed-up. Returns the elapsed wall time (the {@code previewMs} timing field), or 0 when the
	 * gate is off or the focused chart has no records. The focused chart reads {@code searchByPatient},
	 * which QueryStore filters by caller as it does the full chart, so it carries the full chart's
	 * {@code withheldTypes}: without the notice the preview reasons that the patient has none of them.
	 */
	private long maybeEmitPreliminaryReasoning(Patient patient, String question,
			Consumer<String> previewReasoningConsumer, Set<String> withheldTypes, CancellationSignal cancellation) {
		long start = System.currentTimeMillis();
		try {
			if (!resolveProgressiveReasoningEnabled()) {
				return 0L;
			}
			// queryScoped mode: the committed answer itself starts after a small slice prefill, so
			// a preview pass would only occupy llama-server's single slot and DELAY that answer.
			if (resolveQueryScopedMode()) {
				return 0L;
			}
			PatientChart focused = chartBuildingStrategy.buildFocusedChart(patient, question);
			if (focused != null && !focused.getMappings().isEmpty()) {
				focused.markWithheldTypes(withheldTypes);
				// `false` explicitly, and it is a decision rather than a default. THE LOAD-BEARING
				// REASON IS THAT THIS PROMPT HAS NOTHING TO ENUMERATE: buildFocusedChart goes to
				// QueryStoreChartBuilder.buildFocused and never through drugReferenceInjector
				// .inject, the sole producer of `safety_finding` mappings, so a preview chart carries
				// none — threading searchStreaming's own flag down here (the natural edit, that flag
				// being a live local at the call above) would send the 126-character sentence to a
				// prompt with no finding in it, and spend those bytes on the one pass that shares
				// llama-server's single slot with the committed answer. That the preview also
				// DISCARDS its answer (DISCARD_TOKENS) is the weaker reason, and was the only one
				// this comment gave. FindingEnumerationClauseContextTest
				// .theProgressiveReasoningPreviewIsHandedFalseWhereTheCommittedAnswerIsHandedTrue
				// reddens on either edit — this literal flipped, or that flag threaded in — because
				// there the two passes' flags differ. Passed at the call site because the flag-less
				// arity was removed — the @param on `search` is canonical for why.
				// The reference-records value, by contrast, is READ off the focused chart rather than
				// written as a literal (issue #512): it states what the prompt carries, which for this
				// chart is none, and a read cannot go stale if that ever changes.
				llmProvider.searchStreaming(focused.getText(), focused.getFocusIndices(), question,
						DISCARD_TOKENS, previewReasoningConsumer, null, null, false,
						LlmEngine.ReferenceRecords.in(ChartSearchAiUtils.referenceSlice(focused.getMappings())),
						focused.getDrugsAlreadyOrdered(), cancellation);
			}
		}
		catch (RuntimeException e) {
			// The preview is an optional speed-up; if anything fails (including reading the gate GP
			// when no OpenMRS context is available) skip it. The full-chart answer is authoritative
			// and must never be blocked by it.
			log.warn("Preliminary reasoning skipped for patient [id={}]: {}",
					patient == null ? null : patient.getPatientId(), e.getMessage());
			return 0L;
		}
		return System.currentTimeMillis() - start;
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer) {
		return searchStreaming(patient, question, tokenConsumer, chunk -> { });
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer) {
		return searchStreaming(patient, question, tokenConsumer, reasoningConsumer, refs -> { });
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
			Consumer<List<RecordReference>> citationsConsumer) {
		return searchStreaming(patient, question, tokenConsumer, reasoningConsumer,
				citationsConsumer, ungrounded -> { });
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
			Consumer<List<RecordReference>> citationsConsumer,
			Consumer<ChartAnswer> ungroundedAnswerConsumer) {
		// No separate preliminary channel requested: route the progressive-reasoning preview (if any)
		// to the reasoning channel, exactly as before the preliminary channel existed.
		return searchStreaming(patient, question, tokenConsumer, reasoningConsumer, citationsConsumer,
				ungroundedAnswerConsumer, reasoningConsumer);
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
			Consumer<List<RecordReference>> citationsConsumer,
			Consumer<ChartAnswer> ungroundedAnswerConsumer, Consumer<String> preliminaryReasoningConsumer) {
		return searchStreaming(patient, question, tokenConsumer, reasoningConsumer, citationsConsumer,
				ungroundedAnswerConsumer, preliminaryReasoningConsumer, CancellationSignal.NONE);
	}

	@Override
	public ChartAnswer searchStreaming(Patient patient, String question,
			Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
			Consumer<List<RecordReference>> citationsConsumer,
			Consumer<ChartAnswer> ungroundedAnswerConsumer, Consumer<String> preliminaryReasoningConsumer,
			CancellationSignal cancellation) {
		// LOG FORMAT — stable contract: same field set as search() with op=searchStreaming
		// in the log tag, plus previewMs (progressive-reasoning preview pass) and groundMs (Tier-2
		// grounding, timed separately so the tail is visible). Streaming is the path the frontend
		// actually uses by default, so this is what demo operators see in their logs. try/finally
		// so exceptions still emit a timing line.
		long buildStart = System.currentTimeMillis();
		long buildMs = 0;
		long previewMs = 0;
		long llmMs = 0;
		long groundMs = 0;
		long inputTokens = 0;
		long cachedTokens = 0;
		String outcome = "error";
		try {
			requireActiveTurn(cancellation);
			AssembledChart assembled = assembleChart(patient, question, cancellation);
			// Whether this layer's two stamped chart reads happened (issue #247). The injector's pass
			// is what states it; ChartAnswer.getChartReadForSafety() is canonical for the three answers
			// and for why that pass rather than validate's.
			ChartReadStatus chartRead = assembled.chartRead;
			// The chart as warmup builds it, before the question's reference records are appended:
			// the KV seed, so this query restores the same saved entry a chart-open warmup made and
			// computes everything the question added on top of it (ADR Decision 157). Seeded off the
			// injected chart instead, a drug question keys an entry of its own, made from whatever the
			// slot last held — and the answer depends on that history again.
			String uninjectedRecords = chartTextOrPlaceholder(assembled.uninjected);
			PatientChart chart = assembled.injected;
			// The question as the drug-safety layer reads it: the clinician's own words, or the module's medication check
			// where the model read a question the router found no reading in as asking about her drugs (ADR Decision 489).
			// Every safety read below takes it; retrieval above and the model's prompt keep the question as typed.
			String safetyQuestion = assembled.safetyQuestion;
			// One resolution for BOTH answers this method produces (issue #178). The early-done path
			// audits the ungrounded answer and the classic path audits the returned one, so a mode
			// each of them derived separately is two audit-write sites that can disagree — which is
			// half of what #178 was, one layer up.
			String searchMode = chartBuildingStrategy.searchModeLabel(chart);
			// The slice too, and for the reason just given about the mode: one resolution for both
			// answers this method produces (issue #229). Off the post-inject chart, which is the whole
			// point of the number — see the same pair in search() above.
			ChartSearchAiUtils.ReferenceSlice referenceSlice =
					ChartSearchAiUtils.referenceSlice(chart.getMappings());
			// The class statement too, one resolution for both answers this method produces and for
			// the same reason (issue #354). Both need it, and the ungrounded one especially: with
			// async grounding the early "done" is emitted from THAT answer, so a statement set only
			// on the returned one would be absent from the event the user actually sees.
			String unresolvedDrugClass = ChartSearchAiUtils.unresolvedDrugClass(chart.getMappings());
			// The condition-rule coverage too, one resolution for both answers this method produces
			// and for the same reason (issue #378). The ungrounded one especially: with async
			// grounding the early "done" is emitted from THAT answer, and this statement is known
			// before the model is called, so there is no reason for that event to carry less.
			DrugReferenceLoad.Coverage conditionRuleCoverage =
					drugSafetyValidator.conditionRuleCoverage();
			// Beside it and for the same reason: the dose ceiling is the one screen that reads her AGE,
			// and a client can say "not checked against her age" only where the answer says it had none.
			DrugReferenceLoad.Coverage doseCeilingCoverage = drugSafetyValidator.doseCeilingCoverage();
			// The finding-enumeration flag too, off the same post-inject chart and for the reason
			// search() gives at the same position (issue #397): DrugReferenceInjector is the sole
			// producer of `safety_finding` mappings, so a read hoisted above the inject() line above
			// is unconditionally false and this issue's whole payload is reverted with the build
			// green.
			boolean enumerateFindings = severalFindingsAboutOneDrug(chart);
			// And whether the prompt carries the module's reference records, which decides the local
			// engine's repetition penalty (issue #512, ADR Decision 117). Off the slice above, and so
			// off the post-inject chart for the reason it is.
			LlmEngine.ReferenceRecords referenceRecords = LlmEngine.ReferenceRecords.in(referenceSlice);
			buildMs = System.currentTimeMillis() - buildStart;

			// Issue #469, the same branch as search()'s and through the same method. Ahead of the
			// progressive-reasoning preview deliberately: that preview is a model pass, and there is no
			// model answer here for it to be a preview of.
			if (answersFromTheModule(chart)) {
				ChartAnswer answer = answerFromTheModule(patient, safetyQuestion, chart, searchMode,
						referenceSlice, unresolvedDrugClass, chartRead.stated(), conditionRuleCoverage, doseCeilingCoverage,
						tokenConsumer, citationsConsumer, ungroundedAnswerConsumer);
				outcome = "ok";
				return answer;
			}

			// Progressive reasoning: stream a fast preview reasoning from the focused top-K chart to
			// the preliminary channel before the full-chart answer prefills. No-op (returns 0) when the
			// gate is off. Runs after the full chart is built so the patient's querystore index is
			// already warm when the preview's searchByPatient runs (a cold patient pays it once).
			previewMs = maybeEmitPreliminaryReasoning(patient, question, preliminaryReasoningConsumer,
					chart.getWithheldTypes(), cancellation);
			requireActiveTurn(cancellation);

			long llmStart = System.currentTimeMillis();
			// KV scope: decided against the CHART that was built, not a re-read of the chartMode
			// GP. A query-scoped slice must never carry a patient KV scope — persisting its
			// question-dependent prompt under that scope would purge the patient's real
			// full-chart entry (pin included) with a file no future request can hit. The GP
			// re-read inside kvCacheScopeFor can disagree with the build (transient read failure
			// or an operator flip mid-request); chart.isQueryScoped() cannot.
			String kvCacheScope = chart.isQueryScoped() ? null : kvCacheScopeFor(patient);
			LlmResponse response = llmProvider.searchStreaming(
					chartTextOrPlaceholder(chart), chart.getFocusIndices(), question, tokenConsumer,
					reasoningConsumer, kvCacheScope, uninjectedRecords, enumerateFindings, referenceRecords,
					chart.getDrugsAlreadyOrdered(), cancellation);
			response = readAgainstTheChart(response, chart);
			llmMs = System.currentTimeMillis() - llmStart;
			inputTokens = response.getInputTokens();
			cachedTokens = response.getCachedTokens();

			// Citations are known as soon as the answer is generated. Hand them to the caller
			// BEFORE the grounding pass (which can add a tail of Tier-2 entailment calls) so the UI
			// can render the answer and its clickable citations immediately; the returned answer
			// carries the grounded references once verification completes.
			List<RecordReference> cited = extractCitedReferences(response.getAnswer(),
					response.getCitations(), chart.getMappings());
			// Issue #398, before the citations reach the caller and before the ungrounded handoff
			// below: the repair's own prose streams through the SAME token consumer, so a user
			// watching the answer being written sees the continuation arrive rather than finding it
			// only in the final object. That ordering is the whole reason the repair appends
			// instead of replacing — by here the short answer has already been streamed.
			List<Integer> owedRepair = findingsOwedARepair(response.getAnswer(), cited,
					chart.getMappings());
			if (!owedRepair.isEmpty()) {
				// Into llmMs, for the reason the sibling path states.
				long repairStart = System.currentTimeMillis();
				response = withRepairedFindingEnumeration(response,
						llmProvider.searchStreaming(chartTextOrPlaceholder(chart),
								chart.getFocusIndices(),
								findingEnumerationRepairQuestion(owedRepair), tokenConsumer,
								reasoningConsumer, kvCacheScope, uninjectedRecords, false, referenceRecords,
								noDrugsAlreadyOrdered(), cancellation),
						owedRepair, chart.getMappings());
				response = readAgainstTheChart(response, chart);
				llmMs += System.currentTimeMillis() - repairStart;
				cited = extractCitedReferences(response.getAnswer(), response.getCitations(),
						chart.getMappings());
				inputTokens = response.getInputTokens();
				cachedTokens = response.getCachedTokens();
			}
			citationsConsumer.accept(cited);

			// Issue #515, resolved ONCE and handed to both answers this method produces, the early one
			// included: it reads the prose and the injected finding records, both in hand here, and never
			// the chips, which are raised only after grounding. Before the handoff for the reason
			// orderStopDates below is — that event is what a streaming user reads.
			List<ChartSearchService.CautionLedOverWithholding> cautionLedOverWithholding =
					CautionLeadOverWithholdingCheck.report(patient, response.getAnswer(), chart.getMappings(),
							drugSafetyValidator);
			// ADR Decision 135, resolved once and handed to both answers, for the reason the line above is.
			List<String> unsupportedEndedOrderClaims = EndedOrderClaimCheck.report(patient, response.getAnswer(),
					chart.getMappings(), drugSafetyValidator);

			// Resolved ONCE for this method and handed to BOTH answers it produces, the ungrounded one
			// below included (issue #315). It is a projection over the answer's own markers and its
			// resolution, both already in hand here, so unlike the checks further down it owes
			// nothing to the grounding pass and does not wait for it — the same argument
			// unresolvedDrugClass, chartReadForSafety and conditionRuleCoverage are stated on the early
			// `done` for, that being what a streaming user reads. Withholding it until the `grounded`
			// event would leave exactly this ticket's clinician reading an answer about an ended
			// prescription with no end date beside it.
			List<ChartSearchService.OrderStopDate> orderStopDates =
					ChartSearchAiUtils.orderStopDates(response.getAnswer(), cited, chart.getMappings());

			// The answer is complete: hand the whole (not yet grounding-verified) result to the
			// caller before the grounding pass, so the REST layer can finish the user-visible
			// response (emit "done", persist the audit row) without waiting out the Tier-2 tail.
			// Fires regardless of whether grounding is enabled — see the interface contract.
			// The listed-drug sentence (issue #515) is on this answer too: the chart stamped it before the
			// model was asked, so unlike the ended-order sentence it owes the chips nothing.
			String earlyAnswer = UncheckedWordStatement.withUncheckedWordStated(NameAsAskedStatement.withNamesAsAskedStated(
							DrugClassMembersStatement.withMembersStated(
							DrugClassStatement.withDrugClassStated(DoseStatement.withDoseNotChecked(
									ListedDrugStatement.withListedDrugsStated(OwnOrderFindingStatement
											.withUnstatedOwnOrderFindings(response.getAnswer(), cited, chart.getMappings(),
												chart.getProposalOwnOrderFindingLines()),
										chart.getListedDrugsWithNoActiveOrder()), chart.statesADose(), doseCeilingCoverage),
								unresolvedDrugClass, cited), chart.getNamedClassAtcGroup(), chart.getOrdersInTheNamedClass()),
						chart.getNamedAsAsked()), chart.getUncheckedWordStatement());
			ungroundedAnswerConsumer.accept(new ChartAnswer(earlyAnswer,
					// ADR Decision 170: the records the own-order statement cites, as the module's, on this answer too.
					withReferencesTheModuleStated(cited, OwnOrderFindingStatement.citedRecords(response.getAnswer(), cited,
							chart.getMappings(), chart.getProposalOwnOrderFindingLines()), chart.getMappings()),
					response.getInputTokens(), response.getOutputTokens(),
					response.getCachedTokens(), Collections.<SafetyWarning> emptyList(), searchMode,
					referenceSlice, null, unresolvedDrugClass, null, null, null, null, null, null,
					chartRead.stated(), conditionRuleCoverage, orderStopDates, null, false, null,
					cautionLedOverWithholding, null, doseCeilingCoverage, unsupportedEndedOrderClaims, null,
					DrugSafetyValidator.STATUS_UNAVAILABLE, Collections.emptyList(),
					OwnOrderFindingStatement.statedFindings(response.getAnswer(), cited, chart.getMappings(),
							chart.getProposalOwnOrderFindingLines()), !chart.getHistoryQuestionDrugRows().isEmpty(),
					ModelAnswerList.summaryOf(response.getAnswer()), false, chart.getWithheldTypes(),
					detailsUnder(earlyAnswer, ModelAnswerList.summaryOf(response.getAnswer()),
							Collections.<String> emptySet())));

			// After the user-visible handoff, before grounding: the exact comparisons over what the
			// answer did with the records it cites — the class-code defects a set-membership
			// comparison can and cannot see (issues #142 and #338), prose reproduced from a cited
			// reference record and then rewritten inside the sentence it was copying (issue #337),
			// and, since issue #377, the chart citations offered as evidence of an active drug order
			// that cannot be one, and, since #337's third round, a cited finding whose RATING the
			// answer states nowhere, how many findings the prompt carried against how many the
			// answer cited, and, last, a cited reference record whose answer quoted one of its
			// dosing ceilings and left a stricter one from it unstated (issue #276).
			// None blocks: the class-code check reports only to the log and
			// the rest carry their answers onto the ChartAnswer this method RETURNS, so no consumer
			// above waits on any of them. Microseconds for the first and the third — measured by
			// calling their own entry points from a throwaway same-package case, the active-order
			// check costs 0.93 us on an answer stating no active-order claim, which is the ordinary
			// one, and 171 us on a five-claim answer over a 400-record chart. The finding-severity
			// check is in the same band on a stock install, where its rated-record gate returns before
			// it reads anything; ADR Decision 78 carries the measured table and the date it was taken,
			// and its rated rows predate issue #409 round two, which added a chart walk and a marker
			// decode to exactly those arrangements. No re-measured figure is quoted here because none
			// has been taken. The prose check is the outlier and is why this comment stopped
			// saying microseconds of all of them: it is a word-level dynamic program, ~0.7 ms on a
			// realistic chart and ~1.2 ms at the largest injected record set anyone has swept (ADR
			// Decision 61).
			ClassCodeFidelityCheck.reportClassCodeDefects(patient, question, response.getAnswer(),
					cited, chart.getMappings());
			// Its answer is carried onto the ChartAnswer this method returns (issue #337 round two).
			// The early one above cannot have it and states null: the check runs HERE, after the
			// user-visible handoff, and moving it ahead would put a word-level dynamic program in
			// front of the "done" event for a statement that is not needed to render the answer.
			List<Integer> unfaithfullyRenderedCitations =
					ReferenceProseFidelityCheck.reportUnfaithfulReferenceProse(patient,
							response.getAnswer(), cited, chart.getMappings());
			// Its answer is carried the same way and states null on the early `done` for the same
			// reason (issue #377): the check runs here, after the user-visible handoff.
			// One report, two answers, for the reason search() states.
			ActiveOrderCitationFidelityCheck.Report activeOrderReport =
					ActiveOrderCitationFidelityCheck.examineActiveOrderClaims(patient,
							response.getAnswer(), cited, chart.getMappings());
			List<Integer> misattributedOrderCitations =
					activeOrderReport == null ? null : activeOrderReport.getMisattributed();
			ActiveOrderClaims activeOrderClaims =
					activeOrderReport == null ? null : activeOrderReport.getClaims();
			// The fourth, carried the same way and stating null on the early `done` for the same
			// reason (issue #337 round three): the check runs here, after the user-visible handoff.
			List<ChartSearchService.UnstatedFindingSeverity> unstatedFindingSeverities =
					SafetyFindingSeverityFidelityCheck.reportUnstatedFindingSeverities(patient,
							response.getAnswer(), cited, chart.getMappings());
			// And its inverse (issue #560), carried the same way and stating null on the early `done` for
			// the same reason.
			List<ChartSearchService.UnfoundedFindingSeverity> unfoundedFindingSeverities =
					UnfoundedFindingSeverityCheck.reportUnfoundedFindingSeverities(patient,
							response.getAnswer(), cited, chart.getMappings());
			// ADR Decision 136: a cited finding's unknown-significance qualifier the answer drops. Carried for the
			// reason its neighbours are, and null on the early done for the same reason.
			List<Integer> unstatedSignificanceQualifiers = SignificanceQualifierCheck.report(patient,
					response.getAnswer(), cited, chart.getMappings());
			// The fifth, carried the same way and stating null on the early `done` for the same
			// reason (issue #395): the check runs here, after the user-visible handoff. It is two
			// walks, one decode of the answer's markers and a set
			// intersection (issue #409 added the decode; before it, this read of the answer was only
			// whether there was any prose at all) — and it
			// still runs here rather than ahead of the handoff, because a client that got a zeroed
			// extent on the early event and a real one on the final would read the first as a
			// measurement.
			FindingCitationExtent findingCitationExtent =
					SafetyFindingCitationExtentCheck.measureFindingCitations(patient,
							response.getAnswer(), cited, chart.getMappings());
			// The sixth, carried the same way and stating null on the early `done` for the same
			// reason (issue #276): the check runs here, after the user-visible handoff. It judges a
			// cited reference record and no finding.
			List<ChartSearchService.UnstatedDosingCeiling> unstatedDosingCeilings =
					DosingCeilingFidelityCheck.reportUnstatedDosingCeilings(patient,
							response.getAnswer(), cited, chart.getMappings());

			requireActiveTurn(cancellation);
			long groundStart = System.currentTimeMillis();
			// Entailment calls the model too, so a cancel interrupts it as it does the answer call; a check the
			// interrupt ends degrades to its Tier-1 verdict, and the check below then stops the turn.
			String groundedAnswer = response.getAnswer();
			List<RecordReference> groundedCitations = cited;
			List<RecordReference> references = LlmProvider.interruptible(cancellation,
					() -> groundReferences(groundedAnswer, groundedCitations, chart.getMappings()));
			requireActiveTurn(cancellation);
			groundMs = System.currentTimeMillis() - groundStart;

			// A per-call sink, never a field: the validator is a Spring singleton, so a field would be
			// one slot shared by every concurrent request (issue #172). What it hears is how bounded
			// the interaction list behind these chips is — the statement issue #336 exists for, and one
			// no consumer can re-derive from the chips themselves. Which arm states it, and when none
			// does, is PairChipExtent's and ChartAnswer.getPairChipExtent()'s to say, not a sink site's.
			PairChipExtent.Sink pairExtent = new PairChipExtent.Sink();
			DrugSafetyValidator.SafetyCheckResult safetyResult = drugSafetyValidator.validateWithStatus(
					response.getAnswer(), QuestionSafetyCheckRequest.reading(safetyQuestion), patient, chart.getMappings(),
					pairExtent);
			List<SafetyWarning> safetyWarnings = safetyResult.getWarnings();
			// MEASURED on the model's own prose, so the key reports what the MODEL stated; the answer is
			// COMPLETED below, so what a client is handed names every order the findings it CITES cover
			// (issue #516) — `cited`, off the injected records, and never the chips above, which include
			// findings the answer never mentioned. Two different answers to two different questions —
			// see FindingPartnerCoverage.
			ChartSearchService.FindingPartnerCoverage findingPartnerCoverage =
					FindingPartnerCoverageCheck.measure(patient, response.getAnswer(), cited,
							chart.getMappings(), drugSafetyValidator);
			// And whether each "X interacts with active order Y" claim the model wrote states a pair the
			// findings relate (issue #514). After validate() because the chips are part of what can
			// relate a pair, and on the MODEL's prose, before anything below appends to it.
			ChartSearchService.InteractionClaimPairs interactionClaimPairs =
					InteractionClaimPairFidelityCheck.examine(patient, response.getAnswer(), cited,
							chart.getMappings(), safetyWarnings);
			String completedAnswer = FindingPartnerCoverageCheck.withUnstatedPartnersNamed(
					response.getAnswer(), cited, chart.getMappings(), drugSafetyValidator);
			// And, beside it and asked of the MODEL's prose too, what the chart records of a drug held
			// only as an ended order where the answer did not say it (issue #472, ADR Decision 110).
			completedAnswer = EndedOrderStatement.withEndedOrdersStated(completedAnswer,
					EndedOrderStatement.unstatedEndedOrders(response.getAnswer(), safetyWarnings,
							drugSafetyValidator));
			// And the findings about the drug proposed against her own orders the answer does not cite (ADR
			// Decision 147), asked of the MODEL's prose.
			completedAnswer = OwnOrderFindingStatement.withUnstatedOwnOrderFindings(completedAnswer, cited,
					chart.getMappings(), chart.getProposalOwnOrderFindingLines());
			// And the drugs the question listed as hers that her chart holds no active order for (issue
			// #515), as the pre-answer pass stamped them on the chart.
			completedAnswer = ListedDrugStatement.withListedDrugsStated(completedAnswer,
					chart.getListedDrugsWithNoActiveOrder());
			// And that a dose the question states was not checked, where the dataset publishes no dose ceiling (ADR
			// Decision 274).
			completedAnswer = DoseStatement.withDoseNotChecked(completedAnswer, chart.statesADose(), doseCeilingCoverage);
			// And the drug-class note's own sentence where the answer does not cite the note (ADR Decision 166).
			completedAnswer = DrugClassStatement.withDrugClassStated(completedAnswer, unresolvedDrugClass, cited);
			// And which of her orders are in that class, where its ATC group IS the class (ADR Decision 275).
			completedAnswer = DrugClassMembersStatement.withMembersStated(completedAnswer, chart.getNamedClassAtcGroup(),
					chart.getOrdersInTheNamedClass());
			// And which drug the data's name in the answer is, where the question named it otherwise (ADR Decision 277).
			completedAnswer = NameAsAskedStatement.withNamesAsAskedStated(completedAnswer, chart.getNamedAsAsked());
			// And that no interaction check was run for a word in its drug place the data has no near name for (ADR
			// Decision 384).
			completedAnswer = UncheckedWordStatement.withUncheckedWordStated(completedAnswer,
					chart.getUncheckedWordStatement());
			// And, on a question asking only for her allergies, which of her own orders conflict with them
			// (ADR Decision 124), or after a model's answer that names such an order (ADR Decision 210) — last, so it
			// follows every sentence the module appends, and it marks the chips it states, which is why the chips it
			// hands back are the ones the answer carries.
			// ADR Decision 138's record numbers are joined first, so the records the statement cites are attached for
			// the findings it states (ADR Decision 168).
			ConflictingOrderStatement.Stated conflicting = ConflictingOrderStatement.state(safetyQuestion, completedAnswer,
					DrugReferenceInjector.withFindingCitations(safetyWarnings, chart.getMappings()),
					chart.getOrderRecordNumbers(), recordsTheModelCites(response.getAnswer(), cited), chart.getMappings());
			completedAnswer = conflicting.getAnswer();
			safetyWarnings = aboutTheDrugAsked(conflicting.getWarnings(), chart, safetyQuestion);
			// And the order records it cites, as the module's, by the one method that decides which indices become
			// references; after grounding, which judges what the MODEL cited.
			List<RecordReference> answerReferences = withReferencesTheModuleStated(references,
					statedByTheModule(OwnOrderFindingStatement.citedRecords(response.getAnswer(), cited,
							chart.getMappings(), chart.getProposalOwnOrderFindingLines()),
							conflicting.getCitedOrderRecords()), chart.getMappings());
			ChartAnswer answer = new ChartAnswer(completedAnswer, answerReferences,
					response.getInputTokens(), response.getOutputTokens(),
					response.getCachedTokens(), safetyWarnings, searchMode, referenceSlice,
					pairExtent.stated(), unresolvedDrugClass, unfaithfullyRenderedCitations,
					misattributedOrderCitations, unstatedFindingSeverities, unstatedDosingCeilings,
					activeOrderClaims,
					findingCitationExtent, chartRead.stated(), conditionRuleCoverage, orderStopDates,
					findingPartnerCoverage, false, interactionClaimPairs, cautionLedOverWithholding,
					unfoundedFindingSeverities, doseCeilingCoverage, unsupportedEndedOrderClaims,
					unstatedSignificanceQualifiers, safetyResult.getStatus(), safetyResult.getIssues(),
					OwnOrderFindingStatement.statedFindings(response.getAnswer(), cited, chart.getMappings(),
							chart.getProposalOwnOrderFindingLines()), !chart.getHistoryQuestionDrugRows().isEmpty(),
					// A list the model wrote is shown as its own heading and its count (ADR Decision 528).
					ModelAnswerList.summaryOf(response.getAnswer()), false, chart.getWithheldTypes(),
					// Under it, the answer as published, the module's own sentences after the model's included.
					detailsUnder(completedAnswer, ModelAnswerList.summaryOf(response.getAnswer()),
							Collections.<String> emptySet()));
			outcome = "ok";
			return answer;
		}
		finally {
			log.info("[timing] searchStreaming patient={} chartBuildMs={} previewMs={} llmMs={} groundMs={} totalMs={} inputTokens={} cachedTokens={} outcome={}",
					patient == null ? null : patient.getPatientId(),
					buildMs, previewMs, llmMs, groundMs, buildMs + previewMs + llmMs + groundMs,
					inputTokens, cachedTokens, outcome);
		}
	}

	/** Whether this chart's question is answered by the module: the injector composed an answer for
	 *  it, which it does only with {@code chartsearchai.drugSafety.answerFromFindings} on (issue #469).
	 *  The stamp alone and no second read of the property, so the pass that composed the answer and
	 *  the one that serves it cannot disagree about it. */
	private static boolean answersFromTheModule(PatientChart chart) {
		return chart.getModuleAnswer() != null;
	}

	/**
	 * The answer to a question the module resolved itself, composed by {@code DrugReferenceInjector}
	 * from its own findings — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/469">#469</a>, ADR
	 * Decision 108. BOTH answer paths reach it, which is what keeps them from differing.
	 *
	 * <p><b>No model is asked, for any part of it.</b> Not for the answer, not for a repair (every
	 * finding is cited by construction, so none is owed), not for a preview, and not for grounding —
	 * Tier-2 is a model call, and grading a citation against text the module wrote would be circular —
	 * so every reference carries no verdict, exactly as with grounding off.
	 *
	 * <p><b>The checks of what a model WROTE are not run</b>: the class-code check logs nothing, and the
	 * prose, active-order, finding-severity, finding-citation and dosing-ceiling keys,
	 * {@code findingPartners}, {@code interactionClaimPairs}, {@code cautionLedOverWithholding} and
	 * {@code unfoundedFindingSeverities} state null, no measurement. ADR Decision 85 already said two of them would otherwise
	 * report on prose no model wrote. {@code answeredByTheModule} says why they are null, since a null
	 * alone could mean a check that failed. The statements that are not judgements of prose are made
	 * as on the model's path: the references (inline markers, and the chart records a cited finding
	 * derives from), {@code orderStopDates}, the chips and their pair extent.
	 *
	 * <p><b>The chips pass reads the question and the composed answer's CITATIONS, never its prose</b> —
	 * {@code validate} is handed the markers of its finding lines alone ({@link #findingLineMarkersOf}). The composed text names
	 * her own orders, and scoping the order-driven contraindication arm by text the module itself just
	 * wrote would be circular: the ticket's M8 and N5 cells are a model's answer raising a chip the
	 * question alone does not. The markers are a different input: each line cites the chart record of
	 * the order its finding is about (ADR Decision 140), and a chart record an answer cites is subject
	 * matter on the model's path too — so a contraindication of that order, her allergy to the drug she
	 * is prescribed, stands beside this answer as it does beside a model's citing that order. A cited
	 * finding record adds nothing there, being reference material. The partner completion (ADR Decision
	 * 100) still runs over it, over the findings it cites — every one, by construction — and finds
	 * nothing to add where the composed text names every order they cover.
	 *
	 * <p>The streaming consumers are handed the same things in the same order as on the model's path —
	 * the text once, then the citations, then the early answer — so a streaming client sees an answer
	 * arrive rather than a {@code done} with no tokens before it.
	 */
	private ChartAnswer answerFromTheModule(Patient patient, String question, PatientChart chart,
			String searchMode, ChartSearchAiUtils.ReferenceSlice referenceSlice,
			String unresolvedDrugClass, Boolean chartReadForSafety,
			DrugReferenceLoad.Coverage conditionRuleCoverage, DrugReferenceLoad.Coverage doseCeilingCoverage,
			Consumer<String> tokenConsumer,
			Consumer<List<RecordReference>> citationsConsumer,
			Consumer<ChartAnswer> ungroundedAnswerConsumer) {
		String composed = chart.getModuleAnswer();
		List<RecordMapping> mappings = chart.getMappings();
		PairChipExtent.Sink pairExtent = new PairChipExtent.Sink();
		// Every chip whose finding the composed text states is published as stated, so a client does not
		// repeat it in full beneath the answer that just said it — asked of the module's own text.
		DrugSafetyValidator.SafetyCheckResult safetyResult = drugSafetyValidator.validateWithStatus(
				findingLineMarkersOf(composed, mappings), QuestionSafetyCheckRequest.reading(question), patient, mappings,
				pairExtent);
		List<SafetyWarning> safetyWarnings = aboutTheDrugAsked(DrugReferenceInjector.withFindingCitations(
				ModuleAnswerStatement.markStated(composed, safetyResult.getWarnings()),
				mappings), chart, question);
		// The orders of the findings it states, never of those it only counts: the chips beside it name those (ADR
		// Decision 493).
		// Never where the answer states its findings over fewer orders than their records name: those it left out are left out
		// because the question did not ask of them (ADR Decision 633).
		String answer = !chart.getFindingsAsStated().isEmpty() ? composed : FindingPartnerCoverageCheck.withUnstatedPartnersNamed(composed,
				extractCitedReferences(DrugReferenceInjector.withoutCountingLines(composed), null, mappings), mappings,
				drugSafetyValidator);
		// Issue #472's statement too, so the two paths cannot differ: a question proposing nothing about a drug
		// her chart holds only as an ended order is composed from its findings (ADR Decision 321), and this says
		// what the chart records of it.
		answer = EndedOrderStatement.withEndedOrdersStatedOnALine(answer,
				EndedOrderStatement.unstatedEndedOrders(composed, safetyWarnings,
						drugSafetyValidator));
		// And issue #515's: a proposal after a list is composed since ADR Decision 149, and the sentence takes a
		// line of its own, since the composed lines end in markers.
		answer = ListedDrugStatement.withListedDrugsStatedOnALine(answer, chart.getListedDrugsWithNoActiveOrder());
		// And which drug the data's name in it is, where the question named it otherwise (ADR Decision 277).
		answer = NameAsAskedStatement.withNamesAsAskedStatedOnALine(answer, chart.getNamedAsAsked());
		// And that a dose the question states was not checked, where the data publishes no ceiling (ADR Decision 322).
		answer = DoseStatement.withDoseNotCheckedOnALine(answer, chart.statesADose(), doseCeilingCoverage);
		List<RecordReference> references = extractCitedReferences(answer, null, mappings);
		List<ChartSearchService.OrderStopDate> orderStopDates =
				ChartSearchAiUtils.orderStopDates(answer, references, mappings);
		// The sentence a client shows (ADR Decisions 512, 517, 519), and under it the FINAL answer without the lines it
		// states whole (ADR Decision 560) — final, since the lines appended above are written after the summary was — and
		// whether those details say what was not checked, read off the same text a client shows.
		String summary = chart.getModuleAnswerSummary();
		// One line composed and more appended above is an answer of more than one line, so it has one sentence a client
		// shows (ADR Decisions 519, 562): the module's own line, what was appended under it.
		if (summary == null && composed != null && !composed.contains("\n") && answer.startsWith(composed + "\n")) {
			summary = composed;
		}
		String details = detailsUnder(answer, summary, chart.getModuleAnswerLinesStatedWhole());
		boolean detailsStateLimits = false;
		if (details != null) {
			for (String line : details.split("\n", -1)) {
				detailsStateLimits |= DrugReferenceInjector.saysWhatWasNotChecked(line);
			}
		}
		log.info("Answered from the module's own drug-safety check, no model call (issue #469) "
				+ "patient={} findings={}", patient == null ? null : patient.getPatientId(),
				ChartSearchAiUtils.safetyFindingMappings(mappings).size());
		tokenConsumer.accept(answer);
		citationsConsumer.accept(references);
		ungroundedAnswerConsumer.accept(new ChartAnswer(answer, references, 0, 0, 0,
				Collections.<SafetyWarning> emptyList(), searchMode, referenceSlice, null,
				unresolvedDrugClass, null, null, null, null, null, null, chartReadForSafety,
				conditionRuleCoverage, orderStopDates, null, true, null, null, null, doseCeilingCoverage, null, null,
				DrugSafetyValidator.STATUS_UNAVAILABLE, Collections.emptyList(), null,
				!chart.getHistoryQuestionDrugRows().isEmpty(), summary, detailsStateLimits, chart.getWithheldTypes(),
				details));
		return new ChartAnswer(answer, references, 0, 0, 0, safetyWarnings, searchMode, referenceSlice,
				pairExtent.stated(), unresolvedDrugClass, null, null, null, null, null, null,
				chartReadForSafety, conditionRuleCoverage, orderStopDates, null, true, null, null, null,
				doseCeilingCoverage, null, null, safetyResult.getStatus(), safetyResult.getIssues(), null,
				!chart.getHistoryQuestionDrugRows().isEmpty(), summary, detailsStateLimits, chart.getWithheldTypes(),
				details);
	}

	/**
	 * What a client shows under {@code summary} (ADR Decision 560): {@code answer}'s lines in order, without the summary's
	 * own line and the lines it states whole, the composer's record of which those are — and only above the answer's first
	 * heading, so no heading is shown without the lines under it. A model's answer has no such record, so under its
	 * summary is all of it, or the rest where it opens with the summary.
	 *
	 * @return those lines, or {@code null} where there is no summary
	 */
	static String detailsUnder(String answer, String summary, Set<String> linesStatedWhole) {
		if (summary == null || answer == null) {
			return null;
		}
		List<String> kept = new ArrayList<String>();
		boolean belowAHeading = false;
		for (String line : answer.split("\n", -1)) {
			belowAHeading |= DrugReferenceInjector.isAHeading(line);
			if (belowAHeading || !(line.equals(summary) || linesStatedWhole.contains(line))) {
				kept.add(line);
			}
		}
		return String.join("\n", kept);
	}

	private static void requireActiveTurn(CancellationSignal cancellation) {
		if (cancellation.isCancelled()) {
			throw new CancellationException("Turn cancelled");
		}
	}

	/** How many times {@link #assembleChart} builds a query-scoped slice before it refuses one that
	 *  still does not fit. Each rebuild reads QueryStore again, so the bound is small. */
	private static final int MAX_SLICE_ASSEMBLIES = 3;

	/** The chart before and after the injector appended this module's reference records, the read status
	 *  that injection pass stated, and the question the drug-safety layer reads. */
	private static final class AssembledChart {

		private final PatientChart uninjected;

		private final PatientChart injected;

		private final ChartReadStatus chartRead;

		/** The question the drug-safety layer reads (ADR Decision 489). */
		private final String safetyQuestion;

		private AssembledChart(PatientChart uninjected, PatientChart injected, ChartReadStatus chartRead,
				String safetyQuestion) {
			this.uninjected = uninjected;
			this.injected = injected;
			this.chartRead = chartRead;
			this.safetyQuestion = safetyQuestion;
		}
	}

	/**
	 * Builds the chart, appends this module's reference records, and checks the exact prompt the model
	 * will read against the input budget. A question the module answers from its own findings needs
	 * no model prompt and is not counted.
	 *
	 * <p>A query-scoped slice is budgeted by the builder BEFORE the injector appends active orders,
	 * drug references and safety findings, which ADR Decision 57 leaves uncapped. Where they push the
	 * composed prompt over the budget, the slice is rebuilt with their size reserved, so only its
	 * optional recency and similarity records give way and every protected and injected record stays.
	 * The protected tiers and the reservation together exceeding the budget is the builder's
	 * {@code InsufficientContextException}. A full chart has no optional records, so one that does not
	 * fit is refused at once. A count that fails is no count, as an unavailable counter is: the chart
	 * as assembled is answered unbudgeted, so this check can refuse a prompt and never fail one.
	 *
	 * @throws ChartTooLargeException where the composed prompt still exceeds the input budget
	 */
	private AssembledChart assembleChart(Patient patient, String question, CancellationSignal cancellation) {
		int reservedTokens = 0;
		for (int assembly = 1;; assembly++) {
			PatientChart built = chartBuildingStrategy.buildChart(patient, question, reservedTokens);
			requireActiveTurn(cancellation);
			ChartReadStatus chartRead = new ChartReadStatus();
			SafetyReading reading = readForDrugSafety(patient, question, built, chartRead, cancellation);
			PatientChart injected = reading.chart;
			requireActiveTurn(cancellation);
			AssembledChart assembled = new AssembledChart(built, injected, chartRead, reading.question);
			if (tokenCounter == null || !tokenCounter.isAvailable() || answersFromTheModule(injected)) {
				return assembled;
			}
			int budget;
			int composed;
			int slice;
			try {
				budget = tokenCounter.inputBudget();
				composed = tokenCounter.countPrompt(chartTextOrPlaceholder(injected), injected.getFocusIndices(),
						question, severalFindingsAboutOneDrug(injected), injected.getDrugsAlreadyOrdered());
				// The slice exactly as the builder counted it, so the difference is what injection added;
				// counted only where a rebuild needs it.
				slice = composed <= budget || !built.isQueryScoped() || assembly == MAX_SLICE_ASSEMBLIES ? 0
						: tokenCounter.countPrompt(chartTextOrPlaceholder(built), Collections.<Integer>emptyList(),
								question, false, Collections.<AlreadyOrderedDrug>emptyList());
			}
			catch (RuntimeException e) {
				// A count the engine could not answer is no count, as an unavailable counter is
				// (TokenCounter.countPrompt): the chart as assembled goes to the model unbudgeted.
				log.warn("Could not count the prompt for patient [id={}]; it is not budgeted: {}",
						patient == null ? null : patient.getPatientId(), e.getMessage());
				return assembled;
			}
			if (composed <= budget) {
				return assembled;
			}
			if (!built.isQueryScoped() || assembly == MAX_SLICE_ASSEMBLIES) {
				throw new ChartTooLargeException("The complete chart, reference material, and question "
						+ "exceed the configured model input budget.");
			}
			reservedTokens = Math.max(reservedTokens + composed - budget, composed - slice);
		}
	}

	/**
	 * The markers of {@code answer}'s lines that state a FINDING — that cite a {@code safety_finding} record — alone,
	 * ascending and space-separated: what the chips pass reads of a composed answer (see {@link #answerFromTheModule}).
	 * A line listing rows below the severity floor cites her orders too, so a clinician can open them, but is not a
	 * finding about them, and her other conflicts with those orders are not what the answer is about (ADR Decision
	 * 145). Decided from the record a marker cites, never from the line's words.
	 */
	private static String findingLineMarkersOf(String answer, List<RecordMapping> mappings) {
		Set<Integer> findings = new HashSet<Integer>();
		for (RecordMapping finding : ChartSearchAiUtils.safetyFindingMappings(mappings)) {
			findings.add(Integer.valueOf(finding.getIndex()));
		}
		Set<Integer> cited = new TreeSet<Integer>();
		for (String line : answer.split("\n")) {
			Set<Integer> markers = ChartSearchAiUtils.citedIndexes(line);
			if (!Collections.disjoint(markers, findings)) {
				cited.addAll(markers);
			}
		}
		StringBuilder markers = new StringBuilder();
		for (Integer index : cited) {
			markers.append(markers.length() == 0 ? "" : " ").append('[').append(index).append(']');
		}
		return markers.toString();
	}

	/**
	 * The chips a response publishes: all but those about a drug the question proposes nothing about and that is not one
	 * of her own prescriptions (ADR Decision 148) — {@code SafetyWarning.isAboutADrugOtherThanTheOneProposed()} and not
	 * {@code isAboutAnotherOfHerMedications()}: in practice a drug the question only LISTS as hers, which her chart does
	 * not hold. On <em>"The patient is currently on Abacavir, Lopinavir / ritonavir, … is it safe to give
	 * Fluconazole?"</em> eight of twelve chips were that regimen's interactions with itself and her orders, nothing about
	 * fluconazole. A conflict of one of her OWN orders stays — her allergy to a drug she is prescribed, beside an answer
	 * whose finding is about that order (ADR Decision 140). Nor any interaction chip about GIVING the drug a question
	 * asks whether she has ever taken (ADR Decision 151, {@code DrugReferenceInjector.isAboutGivingTheDrugAHistoryQuestionNames}):
	 * <em>"Has she ever taken fluconazole?"</em> published that fluconazole interacts with her lidocaine. Taken off where the chips are final, so every check before
	 * it still reads them.
	 */
	/**
	 * As above, and none at all where the question asks nothing of drug safety — it names no drug, asks for no safety or
	 * interaction reading nor a screen of her medications, and asks nothing of her allergies (ADR Decision 390): "Who
	 * prescribed her medications?" published Sarah Taylor's ten allergy chips. And where it asks whether she is allergic to
	 * one thing it names, only what the check found of allergies: "Is she allergic to peanuts?" published that peanut
	 * interacts with her NSAIDs.
	 */
	private static List<SafetyWarning> aboutTheDrugAsked(List<SafetyWarning> chips, PatientChart chart, String question) {
		// Nor where a word in a drug's place has no near drug name: the pair asked about was never checked, which the
		// answer says, and the named drug's other findings are not what was asked (ADR Decision 479). "Can oranges be given
		// to a patient on nevirapine?" carried nevirapine's own interactions as chips.
		if (!asksAboutDrugSafety(question, chart) || chart.getUncheckedWordStatement() != null) {
			return new ArrayList<SafetyWarning>();
		}
		// Nor where the model answers a question naming a factor the findings do not weigh — her eyes, her kidneys, her
		// pregnancy, a dose (ADR Decision 588, the owner's direction): the findings beside "The records do not address eye
		// medication risks." read as the check of what was asked, which they are not.
		if (chart.getModuleAnswer() == null && QueryScopeRouter.namesAFactorTheFindingsDoNotWeigh(question)) {
			return new ArrayList<SafetyWarning>();
		}
		boolean allergyToOneThing = QueryScopeRouter.asksWhetherAllergicToOneNamedThing(question);
		// And of a question asking what one drug does to her, only the findings the model judged to bear on it (ADR Decision
		// 613): the duplicate order beside "Should I stop his nevirapine because of the rash?" was not what was asked.
		Set<String> bearing = chart.getFindingsBearingOnTheQuestion();
		List<SafetyWarning> published = new ArrayList<SafetyWarning>(chips.size());
		for (SafetyWarning each : chips) {
			// As the module's answer stated it: over the orders asked about alone (ADR Decision 633).
			SafetyWarning chip = DrugReferenceInjector.asStated(chart, each);
			if (bearing != null && !bearing.contains(chip.getDetail())) {
				continue;
			}
			if (allergyToOneThing && !SafetyWarning.TYPE_CONTRAINDICATION.equals(chip.getType())) {
				continue;
			}
			// And none about none of the drugs the question names (ADR Decision 387).
			if ((!chip.isAboutADrugOtherThanTheOneProposed() || chip.isAboutAnotherOfHerMedications())
					&& !DrugReferenceInjector.isAboutGivingTheDrugAHistoryQuestionNames(chip,
							chart.getHistoryQuestionDrugRows())
					&& !DrugReferenceInjector.isAboutNoneOf(chip, chart.getQuestionSubstances())) {
				published.add(chip);
			}
		}
		return published;
	}

	/** The chart the drug-safety layer injected and the question it read, as {@link #readForDrugSafety} decided them. */
	private static final class SafetyReading {

		private final PatientChart chart;

		private final String question;

		private SafetyReading(PatientChart chart, String question) {
			this.chart = chart;
			this.question = question;
		}
	}

	/**
	 * Injects the drug-safety layer for {@code question}, and where that ran no check of her medications for a question
	 * naming no drug, asks the model whether it asks about the safety of her drugs; a YES injects again for {@link
	 * QueryScopeRouter#MEDICATION_CHECK_QUESTION} (ADR Decision 489). "Any drugs that I should not give him?" ran no
	 * check at all, beside two Major interactions in his chart, while "What medications should he avoid?" ran one.
	 *
	 * <p>For a question naming no drug the screen of her orders is the only check, so the model is asked where that
	 * screen did not run — {@link PatientChart#screenedHerOrders}, the validator's own answer as the injector stamped it.
	 * Not where the router merely sees a safety cue, nor where {@link QueryScopeRouter#isInteractionScreening} holds:
	 * "Any drugs that I should not give her?" passes both and ran no screen, so a gate on either left it to neither.
	 * Asked AFTER the first injection, so the drugs the question names, a word standing in a drug's place and a module
	 * answer already composed are the injector's own answers, never re-derived here; and not of a question about her
	 * allergies, whose chips are drawn for that question. Only adds a check: a NO, an unreadable reply or a failed
	 * engine keeps the first injection.
	 */
	private SafetyReading readForDrugSafety(Patient patient, String asAsked, PatientChart built,
			ChartReadStatus chartRead, CancellationSignal cancellation) {
		PatientChart injected = drugReferenceInjector.inject(built, patient, asAsked, chartRead);
		// The question as the drug-safety layer read it is what every reading below, and the chips, read: "Do his ARVs
		// interact with TB drugs?", read as of his TB drugs, published none of the chips its answer stated (ADR Decision 644).
		String question = injected != null && injected.getQuestionAsRead() != null ? injected.getQuestionAsRead() : asAsked;
		// A question asking what one drug does to her is injected again, keeping only the findings the model judges to bear
		// on it (ADR Decision 613). Again rather than in the one pass, so an injector a caller substitutes, which never says
		// the question asks so, is called as it always was.
		if (injected != null && injected.asksWhatADrugDoesToHer() && ChartSearchAiUtils.getBooleanGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL,
			ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL)) {
			injected = drugReferenceInjector.injectKeepingWhatBearsOn(built, patient, question, chartRead,
				(asked, findings) -> LlmProvider.interruptible(cancellation, () -> llmProvider.findingsBearingOn(asked, findings)));
		}
		SafetyReading reading = readForDrugSafety(patient, question, built, chartRead, cancellation, injected);
		// Nor a question naming a group of hers and not asked of it: a rewrite can drop the group, and the screen of all her
		// medications its plain form runs answers nothing asked (ADR Decision 637).
		if (reading.chart != injected || !aWordingRuleKeptTheReadingOff(question, injected)
				|| injected.namesAGroupOfHersNotAskedOf()) {
			return reading;
		}
		// A wording rule of the router kept the model from reading the question, so it is read again as one plain English
		// question (ADR Decision 608): "¿Qué medicamentos debo evitar?" stood a word in a drug's place and ran no check. The
		// rewrite is used only where it runs the screen of her orders, which a rewrite naming a drug the data resolves, or
		// standing a word it does not know in a drug's place, never does — the default model rewrote "mwarobaini" (neem) as
		// "quinine". Nor where the model read the rewrite as proposing a drug it does not name: whether a question names its
		// drug cannot be judged on a rewrite, which may have translated, dropped or replaced the name — the demo's model
		// rewrote it "Can I give him neem along with its medications?", which no shape read a name in. The router's own
		// choice of drug stands, its grammar never reading a name as no drug.
		String plain = LlmProvider.interruptible(cancellation, () -> llmProvider.inPlainEnglish(question));
		if (plain == null || plain.equalsIgnoreCase(question.trim())) {
			return reading;
		}
		SafetyReading plainReading = readForDrugSafety(patient, plain, built, chartRead, cancellation,
			drugReferenceInjector.inject(built, patient, plain, chartRead));
		if (plainReading.chart == null || plainReading.chart.getModuleAnswer() == null
				|| !plainReading.chart.screenedHerOrders()
				|| QueryScopeRouter.A_DRUG_TO_GIVE_QUESTION.equals(plainReading.question)) {
			return reading;
		}
		// The patient id and nothing of the question, which can name her medications (ADR Decision 102).
		log.info("Patient {}: the question read in plain English runs a check of her medications (ADR Decision 608)",
			patient == null ? null : patient.getPatientId());
		return plainReading;
	}

	/**
	 * Whether a wording rule of the router, and not the question's naming a drug or the screen's having run, kept the model
	 * from reading {@code question} (ADR Decision 608): a word read in a drug's place, her allergies, something beside her
	 * medications, a drug's record, one thing in a drug's place, or drug resistance — the rules {@link
	 * #readForDrugSafety(Patient, String, PatientChart, ChartReadStatus, CancellationSignal, PatientChart)} stops at.
	 */
	private static boolean aWordingRuleKeptTheReadingOff(String question, PatientChart injected) {
		return injected != null && question != null && !question.trim().isEmpty() && DrugSafetySettings.isDrugReferenceEnabled()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL)
				&& injected.getQuestionSubstances().isEmpty() && !injected.screenedHerOrders()
				&& (injected.getUncheckedWordStatement() != null || QueryScopeRouter.asksAboutAllergies(question)
						|| QueryScopeRouter.asksOfSomethingElseWithHerMedications(question) || injected.asksOnlyAboutADrugsRecord()
						|| DrugReferenceInjector.asksOfOneThingInADrugsPlace(question)
						|| QueryScopeRouter.asksOfDrugResistance(question));
	}

	/** {@link #readForDrugSafety(Patient, String, PatientChart, ChartReadStatus, CancellationSignal)} over the chart
	 *  {@code injected} for {@code question}. */
	private SafetyReading readForDrugSafety(Patient patient, String question, PatientChart built,
			ChartReadStatus chartRead, CancellationSignal cancellation, PatientChart injected) {
		// A screen the router's safety words alone admitted, answered by the module for a question naming no drug, may be a
		// proposal of a drug it does not name: the model is asked, and a yes runs the router's own choice of drug, whose
		// answer leads with the check choosing none (ADR Decision 605). "Is any drug safe for him?" was answered with the
		// screen alone, its "No rated interactions" read as a yes.
		if (injected != null && injected.getModuleAnswer() != null && injected.screenedHerOrders()
				&& injected.getQuestionSubstances().isEmpty() && DrugSafetySettings.isDrugReferenceEnabled()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL)
				&& QueryScopeRouter.admitsAScreenByItsSafetyWordsAlone(question)
				&& Boolean.TRUE.equals(LlmProvider.interruptible(cancellation,
					() -> Boolean.valueOf(llmProvider.readsAsADrugToGive(question))))) {
			log.info("Patient {}: the model read the question as proposing a drug it does not name; running the check as "
					+ "that choice (ADR Decision 605)", patient == null ? null : patient.getPatientId());
			return new SafetyReading(drugReferenceInjector.inject(built, patient, QueryScopeRouter.A_DRUG_TO_GIVE_QUESTION,
				chartRead), QueryScopeRouter.A_DRUG_TO_GIVE_QUESTION);
		}
		if (injected == null || question == null || question.trim().isEmpty() || !DrugSafetySettings.isDrugReferenceEnabled()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(
					ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL)
				|| !injected.getQuestionSubstances().isEmpty() || injected.getUncheckedWordStatement() != null
				|| injected.getModuleAnswer() != null || injected.screenedHerOrders()
				|| QueryScopeRouter.asksAboutAllergies(question)
				// Nor something else asked beside her medications, which the router reads as no question of their own
				// safety: the model read "Is orange juice ok with her meds?" as one (ADR Decision 492).
				|| QueryScopeRouter.asksOfSomethingElseWithHerMedications(question)
				// Nor a question the injector read as one of a drug's record or of how she takes it, which asks nothing of
				// its safety: the model read "Can she eat oranges with her nevirapine?" and "Can she drive on nevirapine?"
				// as one (ADR Decision 500).
				|| injected.asksOnlyAboutADrugsRecord()
				// Nor one thing asked of where a drug would stand, which the model read as one: "amox ok?" (ADR Decision 514).
				|| DrugReferenceInjector.asksOfOneThingInADrugsPlace(question)
				// Nor drug resistance, how her infection responds to treatment: "Any drug resistance?" (ADR Decision 525).
				|| QueryScopeRouter.asksOfDrugResistance(question)
				// Nor a group of her medications named and not asked of, whose screen of all her medications answers nothing
				// it asks: the model read "Is it safe to give him an NSAID with his BP meds?" as one (ADR Decision 637).
				|| injected.namesAGroupOfHersNotAskedOf()) {
			return new SafetyReading(injected, question);
		}
		// Only the model call runs under the cancel interrupt, keeping the chart reads around it outside.
		LlmProvider.MedicationSafetyReading reading = LlmProvider.interruptible(cancellation,
				() -> llmProvider.readMedicationSafetyQuestion(question));
		if (reading == null || reading == LlmProvider.MedicationSafetyReading.OTHER) {
			return new SafetyReading(injected, question);
		}
		// A question asking which drugs not to give her runs as the router's own such question, whose answer says first
		// that the check lists none (ADR Decision 491); one proposing a drug it does not name, as the router's own choice of
		// drug, whose answer says first that the check chooses none (ADR Decision 605); any other, as the screen of her
		// medications.
		String checkQuestion = reading == LlmProvider.MedicationSafetyReading.DRUGS_TO_AVOID
				? QueryScopeRouter.DRUGS_TO_AVOID_QUESTION
				: reading == LlmProvider.MedicationSafetyReading.A_DRUG_TO_GIVE ? QueryScopeRouter.A_DRUG_TO_GIVE_QUESTION
				: QueryScopeRouter.MEDICATION_CHECK_QUESTION;
		// The patient id and nothing of the question, which can name her medications (ADR Decision 102).
		log.info("Patient {}: the model read the question as {}; running the medication check for it (ADR Decision 489)",
			patient == null ? null : patient.getPatientId(), reading);
		return new SafetyReading(drugReferenceInjector.inject(built, patient, checkQuestion, chartRead), checkQuestion);
	}

	/** Whether {@code question} asks anything of drug safety (ADR Decision 390): it names a drug the data resolved, asks for a
	 *  safety or interaction reading or a screen of her medications, or asks about her allergies. */
	private static boolean asksAboutDrugSafety(String question, PatientChart chart) {
		// A drug named only to ask of its record in her chart asks nothing of its safety, whatever its words — "Was aspirin
		// stopped?" (ADR Decision 399).
		// Nor something else's interactions with her medications, a drug named there aside: "Oranges: any interactions with
		// her meds?" asks nothing of her medications' own safety (ADR Decision 473).
		return question != null && !chart.asksOnlyAboutADrugsRecord() && (!chart.getQuestionSubstances().isEmpty()
				|| !QueryScopeRouter.asksOfSomethingElseWithHerMedications(question)
						&& (QueryScopeRouter.asksForADrugSafetyReading(question) || QueryScopeRouter.isInteractionScreening(question)
								|| QueryScopeRouter.asksAboutAllergies(question)));
	}

	/**
	 * Substitutes a placeholder when the chart has no records, so the LLM
	 * produces a query-specific "no records" answer instead of one based
	 * on demographics alone. The withheld-types opening stays in front of it: a chart empty because the
	 * user may read none of what was asked is not a chart that records nothing.
	 */
	private static String chartTextOrPlaceholder(PatientChart chart) {
		return chart.getMappings().isEmpty() ? chart.getWithheldTypesNotice() + "(No relevant records found)"
				: chart.getText();
	}

	/**
	 * The words the repair pass asks its second question in — issue #398. A CONSTANT because it is
	 * a prompt, and this module's one measured lesson about prompts
	 * (<a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/397">#397</a>, ADR
	 * Decision 84) is that their bytes must be pinnable; {@code FindingEnumerationRepairTest} reads
	 * the composed question off the provider it hands the service.
	 *
	 * <p><b>It names records and asks for nothing else.</b> It carries no verdict instruction: the
	 * lead is the original answer's and the continuation is appended after it, so a repair that
	 * asked for a call would put a second one in the same answer — the failure ADR Decision 84
	 * measured the {@code ", and nothing else"} wording causing, one surface over.
	 */
	static final String FINDING_ENUMERATION_REPAIR_INSTRUCTION =
			"For these records only, state each one on a line of its own, naming the active order "
					+ "it is about and the severity that finding states, and citing its record "
					+ "number: ";

	/**
	 * The findings this answer owes a repair for — issue #398. The gate and the population in one
	 * place, so the two answer paths cannot come to disagree about either; an empty list is both
	 * "the repair is off" and "the answer cited them all", which are the same instruction to a caller.
	 *
	 * <p><b>A BLANK answer owes nothing, and that gate is here rather than in the append step.</b> Its
	 * citations do resolve — {@code extractCitedReferences} reads the structured array for a blank
	 * answer on purpose — so findings really are owed by the count, and nothing downstream would stop
	 * the pass. Two things make it the one original to refuse. A continuation appended to nothing IS
	 * the answer, so this pass would have composed the lead, where the rule is that the original's
	 * opening is never re-decided. And it is what keeps "may only ADD" true of the published count:
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes} reads a blank answer's resolution
	 * and a real answer's MARKERS, so appending here flips the reading underneath the key and can
	 * LOWER it (issue #409).
	 * &rarr; {@code FindingEnumerationRepairTest.aBlankAnswerIsNotRepairedAtAll}
	 */
	private List<Integer> findingsOwedARepair(String answer, List<RecordReference> cited,
			List<RecordMapping> mappings) {
		if (!resolveFindingEnumerationRepair() || ChartSearchAiUtils.isBlank(answer)) {
			return Collections.emptyList();
		}
		return SafetyFindingCitationExtentCheck.uncitedFindingIndexes(answer, cited, mappings);
	}

	/**
	 * The second question, composed from the records the answer left uncited. Package-private so a
	 * case can read what the model was asked without reaching into the provider.
	 *
	 * @param uncited the uncited carried findings, in the injector's order, as
	 *            {@code SafetyFindingCitationExtentCheck.uncitedFindingIndexes} answers
	 * @return the question, naming every uncited record and no cited one
	 */
	static String findingEnumerationRepairQuestion(List<Integer> uncited) {
		StringBuilder question = new StringBuilder(FINDING_ENUMERATION_REPAIR_INSTRUCTION);
		String separator = "";
		for (Integer index : uncited) {
			question.append(separator).append('[').append(index).append(']');
			separator = ", ";
		}
		return question.append('.').toString();
	}

	/**
	 * The repaired answer, or {@code original} where the repair bought nothing — issue #398.
	 *
	 * <p><b>It may only ADD, and only what the count can see.</b> The continuation is kept only where
	 * its own prose anchors at least one finding that was uncited before it —
	 * {@link SafetyFindingCitationExtentCheck#citedFindingIndexes}, the reading the published count
	 * uses, so the two cannot come to disagree (issue #409). A follow-up carrying no marker, or
	 * naming the owed records only in its structured array, leaves the response byte for byte as it
	 * was. That is the direction this pass is allowed to move the two published keys it touches: an
	 * appended continuation can raise {@code findingCitations.cited} and cannot lower it.
	 *
	 * <p><b>The lead is not re-decided.</b> The continuation goes AFTER the original answer, whose
	 * opening is what {@code score_directness.classify} reads — the property ADR Decision 84
	 * measured an arm losing while it gained completeness, and the one this pass must not trade.
	 */
	private LlmResponse withRepairedFindingEnumeration(LlmResponse original,
			LlmResponse continuation, List<Integer> uncited, List<RecordMapping> mappings) {
		if (continuation == null || ChartSearchAiUtils.isBlank(continuation.getAnswer())) {
			return original;
		}
		// The SAME reading the published count uses, reached through the check's own helper rather
		// than spelled here (issue #409): a continuation whose structured array names an owed finding
		// its prose anchors nowhere raises nothing the extent can see, so keeping it would append
		// text to the caller's answer and leave the shortfall standing.
		Set<Integer> nowCited = SafetyFindingCitationExtentCheck.citedFindingIndexes(
				continuation.getAnswer(), extractCitedReferences(continuation.getAnswer(),
						continuation.getCitations(), mappings),
				mappings);
		if (Collections.disjoint(nowCited, uncited)) {
			log.debug("Finding-enumeration repair discarded: the continuation cites none of {}",
					uncited);
			return original;
		}
		List<Integer> citations = new ArrayList<Integer>();
		if (original.getCitations() != null) {
			citations.addAll(original.getCitations());
		}
		if (continuation.getCitations() != null) {
			for (Integer index : continuation.getCitations()) {
				if (!citations.contains(index)) {
					citations.add(index);
				}
			}
		}
		// Built by LlmResponse and never here: that type's own javadoc carries why, and the reason
		// is a guard this class would otherwise trip on a descriptor it shares with ChartAnswer.
		return original.continuedWith(continuation, citations);
	}

	/**
	 * Whether this chart's prompt carries more than one injected safety finding AND every one of
	 * them names the same drug — the only fact about the chart the #397 clause in
	 * {@code LlmProvider.buildUserMessage} needs. Issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/397">#397</a>.
	 *
	 * <p><b>Both conjuncts read the SAME selection of the carried population,
	 * {@code ChartSearchAiUtils.safetyFindingMappings}</b> — the first its SIZE, the second through
	 * {@code ChartSearchAiUtils.findingSubjects}, a projection of that one walk and not a second
	 * walk. An earlier draft walked the mappings here instead and justified it by saying the
	 * two questions are asked of charts that do not coexist — which is false: {@code chart} is the
	 * same live local at this call and at {@code SafetyFindingCitationExtentCheck}'s, in both answer
	 * methods. Two selections would
	 * let a filter added to one drift from the other silently, so that the prompt asks for an
	 * enumeration of a population {@code findingCitations} then counts differently. That check runs
	 * after the answer and needs the index SET; this runs before there is one and needs only whether
	 * there are two records, so it counts the records rather than crossing into the check to count
	 * the indexes they were numbered with.
	 *
	 * <p>The threshold is TWO because one finding is not an enumeration. Nothing published records
	 * the per-cell carried counts of the measured corpus, so no claim is made about them here.
	 *
	 * <p><b>ONE SUBJECT, and that conjunct is the clause's own precondition rather than a
	 * refinement of it.</b> The sentence reads "Where more than one finding names <em>it</em>", and
	 * its {@code it} is a drug; a chart whose findings name several drugs offers no single referent
	 * for it, so the sentence describes an arrangement that chart does not have. Measured over the
	 * bundled DDInter knowledge base through {@code DrugReferenceTestSupport.injectorWithSafety(
	 * ddinterServiceWithGroups()).injectRecords}, with the subjects read back by the same
	 * {@code findingSubjects} this method calls, on a two-order chart with six resolved active
	 * drugs: {@code "do any of her meds interact?"} —
	 * an issue #113 interaction SCREEN, which needs no drug in the question at all — injects ten
	 * findings naming FIVE subjects, and this conjunct is what keeps the clause off it. Without it
	 * the flag is true there, and no arm of #397's A/B contains such a cell. That population is also
	 * the one with a recorded measurement of citing NONE of its findings — see
	 * {@code eval/drift-metric/score_probe_safety.py}'s {@code findings_incompletely_stated}
	 * docstring, where a wh-question carried ten screening-arm findings and cited none of them.
	 *
	 * <p><b>What it does NOT establish is that the QUESTION names that drug.</b> A screen whose
	 * findings happen to name one of her own drugs still takes the clause (measured: the same
	 * arrangement with four resolved drugs injects two findings naming one subject), and there the
	 * antecedent for {@code it} is in the records rather than the question. That is unmeasured and
	 * is not claimed closed; what the conjunct does guarantee is that whenever the clause is sent,
	 * exactly one drug in the prompt satisfies its own description. Narrowing on the question's
	 * phrasing instead — {@code QueryScopeRouter.isInteractionScreening} negated — was measured and
	 * is worse in both directions. {@code "Does clarithromycin interact with any of her current
	 * medications?"} carries the screening cue yet its findings name the one drug the question names,
	 * the screening arm standing down because the question resolved a drug (four resolved active
	 * drugs: four findings, one subject), so a phrasing gate withholds the clause there for no
	 * reason. {@code "Do her clarithromycin and amiodarone interact?"} carries no screening cue and
	 * names two (six resolved active drugs: nine findings, two subjects), so a phrasing gate sends
	 * it. Both figures are from the arrangement above through the same helper.
	 *
	 * <p><b>Gating at all — rather than appending the clause unconditionally — is also about the
	 * absent-data prompt.</b> The empty-chart message's exact bytes are pinned by
	 * {@code AbsentDataEvalTest.theEmptyChartPromptAsksTheModelToNameWhatIsMissing} after 19
	 * measured cases, and that test is how this method came to exist rather than by design. It
	 * cannot see a widened CALL SITE, though — it builds its bytes through an arity that hardcodes
	 * the flag false, so a literal {@code true} where this method is called left the whole build
	 * green until
	 * {@code FindingEnumerationClauseContextTest.theCallSitesHandTheProviderFalseForThePopulationsTheGateWithholdsFrom}
	 * existed. Widen either call site and read that case's failure.
	 */
	static boolean severalFindingsAboutOneDrug(PatientChart chart) {
		List<RecordMapping> mappings = chart.getMappings();
		return ChartSearchAiUtils.safetyFindingMappings(mappings).size() > 1
				&& ChartSearchAiUtils.findingSubjects(mappings).size() == 1;
	}

	/**
	 * What the finding-enumeration repair hands the provider for issue #548's clause: nothing. The repair
	 * asks a question of its own about the findings the answer left out, and the clause is about the
	 * clinician's question.
	 */
	private static List<AlreadyOrderedDrug> noDrugsAlreadyOrdered() {
		return Collections.<AlreadyOrderedDrug> emptyList();
	}

	/**
	 * The model's answer read against the chart it was asked about, before anything reads it, so every check, the
	 * references and both answers a streaming request produces describe the one text the caller receives: a compact
	 * citation group whose numbers are one record recorded on several dates split into single markers (ADR Decision
	 * 211), then each misplaced marker removed (ADR Decision 186). Split FIRST, so the removal weighs every marker the
	 * answer carries rather than a group it cannot read.
	 */
	private static LlmResponse readAgainstTheChart(LlmResponse response, PatientChart chart) {
		return withMisplacedMarkersRemoved(
			response.withAnswer(LlmAnswerExtractor.splitGroupsOfOneRecord(response.getAnswer(), chart.getMappings())),
			chart);
	}

	/**
	 * The model's answer with each citation marker it put on an item another item's own marker shows belongs elsewhere
	 * removed (ADR Decision 186). Reached through {@link #readAgainstTheChart} alone.
	 */
	private static LlmResponse withMisplacedMarkersRemoved(LlmResponse response, PatientChart chart) {
		return response.withAnswer(MisplacedCitationMarkers.removed(response.getAnswer(), chart.getMappings()));
	}

	static boolean isWarmupEnabled() {
		String value = org.openmrs.api.context.Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_WARMUP_ENABLED, "true");
		return !"false".equalsIgnoreCase(value.trim());
	}

	/**
	 * Annotates each index-validated citation with a grounding verdict when
	 * {@code chartsearchai.grounding.enabled} is set, otherwise returns the
	 * references unchanged. Annotate-only: it never drops or reorders
	 * references, so disabling the flag (or a verifier failure, which degrades
	 * to an unverified verdict) leaves today's behavior intact.
	 */
	private List<RecordReference> groundReferences(String answer, List<RecordReference> references,
			List<RecordMapping> mappings) {
		if (references == null || references.isEmpty() || !resolveGroundingEnabled()) {
			return references;
		}
		return citationGroundingVerifier.verify(answer, references, mappings);
	}

	static List<RecordReference> extractCitedReferences(List<Integer> citations,
			List<RecordMapping> mappings) {
		return extractCitedReferences(null, citations, mappings);
	}

	static List<RecordReference> extractCitedReferences(String answer, List<Integer> citations,
			List<RecordMapping> mappings) {
		return extractCitedReferences(answer, citations, mappings, Collections.<Integer, List<Integer>> emptyMap());
	}

	/**
	 * The records the MODEL's own answer cites: each marker its prose prints ({@link ChartSearchAiUtils#citedIndexes}),
	 * kept only where the answer's own resolution, {@code cited}, admits it — an index is not a citation until that
	 * resolution admits one. Asked of the model's prose, so a sentence the module appended names nothing here (ADR
	 * Decision 210).
	 */
	static Set<Integer> recordsTheModelCites(String modelAnswer, List<RecordReference> cited) {
		Set<Integer> printed = ChartSearchAiUtils.citedIndexes(modelAnswer);
		Set<Integer> admitted = new TreeSet<Integer>();
		if (cited != null) {
			for (RecordReference reference : cited) {
				if (reference != null && printed.contains(Integer.valueOf(reference.getIndex()))) {
					admitted.add(Integer.valueOf(reference.getIndex()));
				}
			}
		}
		return admitted;
	}

	/** The records several sentences the module appended cite, one map, each record's findings unioned in order. */
	@SafeVarargs
	static Map<Integer, List<Integer>> statedByTheModule(Map<Integer, List<Integer>>... statements) {
		Map<Integer, List<Integer>> merged = new LinkedHashMap<Integer, List<Integer>>();
		for (Map<Integer, List<Integer>> statement : statements) {
			for (Map.Entry<Integer, List<Integer>> record : statement.entrySet()) {
				List<Integer> findings = merged.get(record.getKey());
				if (findings == null) {
					findings = new ArrayList<Integer>();
					merged.put(record.getKey(), findings);
				}
				for (Integer finding : record.getValue()) {
					if (!findings.contains(finding)) {
						findings.add(finding);
					}
				}
			}
		}
		return merged;
	}

	/**
	 * {@code references} with the records a sentence the MODULE appended cites (ADR Decision 168) added as the
	 * module's — through {@link #extractCitedReferences(String, List, List, Map)}, the one method deciding which
	 * indices become references and the only writer of {@code attachedByTheModule}. A record already among
	 * {@code references} stays as it is: the model cited it, and its citation keeps its grounding verdict.
	 */
	static List<RecordReference> withReferencesTheModuleStated(List<RecordReference> references,
			Map<Integer, List<Integer>> statedByTheModule, List<RecordMapping> mappings) {
		if (statedByTheModule == null || statedByTheModule.isEmpty()) {
			return references;
		}
		Set<Integer> already = new HashSet<Integer>();
		List<RecordReference> merged = new ArrayList<RecordReference>();
		if (references != null) {
			for (RecordReference reference : references) {
				already.add(reference.getIndex());
				merged.add(reference);
			}
		}
		for (RecordReference stated : extractCitedReferences(null, null, mappings, statedByTheModule)) {
			if (!already.contains(stated.getIndex())) {
				merged.add(stated);
			}
		}
		Collections.sort(merged, NEWEST_FIRST);
		return merged;
	}

	/**
	 * Builds the clickable reference list for an answer, reconciling the two
	 * sources of citation indices the MODEL can disagree with itself about: its
	 * structured {@code citations} array and the {@code [N]} markers it writes
	 * inline in the prose. (A third source, which is not the model's at all, is
	 * the last paragraph below.) The inline markers that map to a real retrieved
	 * record are what the answer cites: a record the model cited inline but omitted
	 * from the array still resolves to a reference, and one it listed in the array
	 * but anchored in no sentence does NOT, once any marker resolves — the model
	 * lists records it merely reviewed there (ADR Decision 185, which reversed the
	 * union this method took before). The array is read only where no inline marker
	 * resolves: a mistyped {@code [99]} beside real array entries keeps them. And
	 * the abstention-dump carve-out below: an answer whose prose cites nothing inline
	 * discards the array entirely. Indices with no matching record are dropped and
	 * logged, exactly as the array path already drops unmapped indices; the
	 * prose itself is never rewritten.
	 *
	 * <p>An inline {@code [N]} marker in the answer is the authoritative record of
	 * what the model cited: the system prompt instructs it to "Cite EVERY record
	 * you reference by its number in brackets", and its own few-shot demonstrates
	 * that an abstention answer carries {@code "citations": []}. A small local
	 * model breaks that contract by writing an abstention ("no cancer found") with
	 * no inline markers yet dumping its whole reviewed record set into the
	 * structured array. So when the answer is real prose that anchors NO citation
	 * inline, the structured array is treated as unanchored and no references are
	 * surfaced — a "not found" answer must not arrive with the entire chart
	 * attached. This is scoped to non-blank prose: an empty/blank answer is the
	 * absence of an answer (a distinct degenerate output), not an answer that
	 * failed to anchor its citations, so the array still resolves there — as does
	 * the legacy {@code answer == null} entry point.
	 *
	 * <p><b>A third source, and the only one that is not the model's</b> (issue #305): a record the
	 * model DID cite may declare, through {@link RecordMapping#getDerivedFrom()}, the chart records
	 * it was derived from — an injected {@code safety_finding} names the recorded allergy or
	 * condition its match fired on. Those records join the reference list and are marked
	 * {@link RecordReference#isAttachedByTheModule()}. It is a ONE-LEVEL step by construction here:
	 * the derivation is read off what the model cited and never off what this step added, so a
	 * record that later carried a derivation of its own would not be followed. Resolved after both
	 * of the reads above — see the comment at the walk for which one is load-bearing and why.
	 *
	 * <p><b>A fourth, also the module's</b> (ADR Decision 168): {@code statedByTheModule}, the records a
	 * sentence the module appended to the answer cites, each with the findings that sentence states. They are
	 * attached as the derivations are, for those findings, and a record the model cited stays the model's.
	 */
	static List<RecordReference> extractCitedReferences(String answer, List<Integer> citations,
			List<RecordMapping> mappings, Map<Integer, List<Integer>> statedByTheModule) {
		Map<Integer, RecordMapping> indexMap = new HashMap<Integer, RecordMapping>();
		for (RecordMapping mapping : mappings) {
			indexMap.put(mapping.getIndex(), mapping);
		}

		Set<Integer> seen = new LinkedHashSet<Integer>();
		if (citations != null) {
			for (Integer index : citations) {
				seen.add(index);
			}
		}
		if (answer != null) {
			Set<Integer> inline = ChartSearchAiUtils.citedIndexes(answer);
			// Real answer prose that anchors NO citation inline: the structured
			// array is unanchored (the abstention-dump failure mode), so surface
			// nothing rather than the records the model merely reviewed. The
			// !isBlank guard exempts a blank answer — see the method javadoc.
			if (inline.isEmpty() && !ChartSearchAiUtils.isBlank(answer)) {
				return new ArrayList<RecordReference>();
			}
			// Prose that anchors a citation which RESOLVES says what the answer cites, so an array
			// entry no marker anchors is a record the model reviewed and not one a sentence is about
			// (ADR Decision 185). Where no marker resolves — a mistyped [99] — the array stands.
			if (!Collections.disjoint(inline, indexMap.keySet())) {
				seen.clear();
			}
			seen.addAll(inline);
		}

		// The chart records the model's own citations were DERIVED from (issue #305) — a recorded
		// allergy or condition an injected safety_finding fired on, resolved deterministically by
		// DrugReferenceInjector and carried on the mapping. Attached here because this method is the
		// only thing that decides which indices become references, and attaching a citation anywhere
		// else is how the deterministic layer and the answer come apart.
		//
		// AFTER the two reads above, and the reason is the SECOND of them rather than the carve-out.
		// Measured: moving this block ahead of the carve-out leaves the whole suite green, because
		// that carve-out returns an unconditional empty list — whatever `seen` held cannot reach a
		// client, so an abstaining answer acquires nothing either way.
		//
		// What the position does decide is narrower than "this block runs late", and the mutation
		// that shows it is not a move: it is which set `!seen.contains(derived)` below reads. Have it
		// read the citations array ALONE — the state before `seen.addAll(inline)` — and a record the
		// model cited INLINE ONLY, its finding in the array, is admitted here and published as
		// `attachedByTheModule`: the module claiming a citation the model wrote. Iterating a
		// pre-inline snapshot while leaving that check on `seen` changes nothing, measured. So keep
		// this after both reads, and read `seen`. →
		// LlmInferenceServiceTest.extractCitedReferences_shouldNotClaimARecordTheModelCitedInlineOnly
		//
		// A SECOND pass over what the model cited, and ONE level: the derivations read here are the
		// model's own citations', never those of a record this step added, so the walk cannot chain.
		// That is the rule rather than a property of today's data — no chart record carries a
		// derivation at all. What keeps the iteration safe is separate and simpler: additions go into
		// `attached` and reach `seen` only after the loop.
		//
		// The loop's SUBJECT carries the gate, and it is a mutation of its own — distinct from the
		// check inside, which cannot see it. Iterate `indexMap.keySet()` rather than `seen` and every
		// mapping's derivations are collected whatever the model cited, which is ADR Decision 80's
		// refused alternative: attach the record unconditionally. Reddens →
		// LlmInferenceServiceTest.extractCitedReferences_shouldNotSurfaceADerivationOfAFindingTheModelDidNotCite
		// and, over the real injector, →
		// LlmInferenceServiceFindingProvenanceContextTest.aFindingTheModelDidNotCiteBringsNoChartRecordIntoTheReferences
		Set<Integer> attached = new LinkedHashSet<Integer>();
		// Which cited finding(s) each attached record was attached FOR, recorded where the attachment is
		// decided rather than reconstructed later, so a client can name the finding a record backs.
		Map<Integer, List<Integer>> attachedFor = new HashMap<Integer, List<Integer>>();
		for (Integer index : seen) {
			RecordMapping mapping = indexMap.get(index);
			if (mapping == null) {
				continue;
			}
			for (Integer derived : mapping.getDerivedFrom()) {
				// Already cited by the model is a no-op, and it must stay the MODEL's citation: it
				// carries a claim of the model's, so grounding reads it as the model's like every
				// other citation the model emitted (issue #305's own first measured form).
				// The mapping check is for a CALLER mismatch and not for the injector: a derivation is
				// resolved off the same mapping list that arrives here, so on the production path
				// every derived index maps. It bites where a caller hands this method a different
				// list than the one the numbers were resolved against — which the legacy
				// answer-less entry point makes possible — and it fails closed there, dropping the
				// attachment rather than publishing a reference to nothing. Unlike the array path
				// above it does not WARN, because an unmapped derivation is the module's own
				// bookkeeping and not something the model claimed.
				if (!seen.contains(derived) && indexMap.containsKey(derived)) {
					attached.add(derived);
					List<Integer> findings = attachedFor.get(derived);
					if (findings == null) {
						findings = new ArrayList<Integer>();
						attachedFor.put(derived, findings);
					}
					if (!findings.contains(index)) {
						findings.add(index);
					}
				}
			}
		}
		// The records a sentence the module appended cites (ADR Decision 168), after the model's own and for the
		// findings that sentence states — attached like a derivation, and a no-op where the model cited it.
		for (Map.Entry<Integer, List<Integer>> stated : statedByTheModule.entrySet()) {
			Integer index = stated.getKey();
			if (seen.contains(index) || !indexMap.containsKey(index)) {
				continue;
			}
			attached.add(index);
			List<Integer> findings = attachedFor.get(index);
			if (findings == null) {
				findings = new ArrayList<Integer>();
				attachedFor.put(index, findings);
			}
			for (Integer finding : stated.getValue()) {
				if (!findings.contains(finding)) {
					findings.add(finding);
				}
			}
		}
		seen.addAll(attached);

		List<RecordReference> references = new ArrayList<RecordReference>();
		for (Integer index : seen) {
			RecordMapping mapping = indexMap.get(index);
			if (mapping != null) {
				// Citation metadata travels with the reference, not inside the record text the model
				// reads (issue #117): a client renders provenance and the withheld-partner count on
				// the citation chip, so the record has nothing about itself for the model to recite.
				// And, for module-supplied reference material alone, what the record says (ADR Decision 224).
				String referenceText = ChartSearchAiConstants.REFERENCE_GROUP_REFERENCE.equals(
						ChartSearchAiUtils.referenceGroup(mapping.getResourceType())) ? mapping.getText() : null;
				references.add(new RecordReference(index, mapping.getResourceType(),
						mapping.getResourceUuid(), mapping.getDate(), null, mapping.getSource(),
						mapping.getWithheldInteractions(), attached.contains(index), attachedFor.get(index), referenceText));
			} else {
				log.warn("LLM cited record [{}] which does not exist in the provided records", index);
			}
		}
		Collections.sort(references, NEWEST_FIRST);
		return references;
	}

	// =====================================================================
	// Static delegate wrappers to QueryPreprocessor — kept so existing test
	// call sites that use LlmInferenceService.X(...) continue to resolve.
	// New code should call QueryPreprocessor directly. (The embedding/scoring
	// delegators were removed with the legacy retrieval pipeline in issue #51.)
	// =====================================================================

	static int extractRecencyCap(String question) {
		return QueryPreprocessor.extractRecencyCap(question);
	}

	static String stripQueryStopwords(String question) {
		return QueryPreprocessor.stripQueryStopwords(question);
	}

	static String[] extractQueryTerms(String normalizedQuery) {
		return QueryPreprocessor.extractQueryTerms(normalizedQuery);
	}
}
