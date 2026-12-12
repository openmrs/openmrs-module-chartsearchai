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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.api.ChartSearchService.RecordReference;
import org.openmrs.module.chartsearchai.api.impl.LlmProvider.LlmResponse;
import org.openmrs.module.chartsearchai.reference.AlreadyOrderedDrug;
import org.openmrs.module.chartsearchai.reference.ChartReadStatus;
import org.openmrs.module.chartsearchai.reference.ChartRecord;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjector;
import org.openmrs.module.chartsearchai.reference.DrugReferenceChartTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.SafetyCheckRequest;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Issue #229 — the injected reference slice's size travelling from the chart the LLM actually saw to
 * the answer the REST layer files an audit row from.
 *
 * <p>The measurement itself is pinned in {@code InjectedReferenceSliceTest}; what these cases pin is
 * the CARRYING, which is the step #229 names as its own root cause — the number existed inside the
 * injector and nothing brought it out. Two things have to hold, and they are the two that came apart
 * for this row's sibling field in issue #178.
 *
 * <p><b>It is resolved off the POST-inject chart.</b> The strategy here builds a chart with no
 * reference material and the injector seam returns one the REAL injector produced, so a slice
 * resolved before {@code inject()} reports zero and the ordering cases below fail — not "every case
 * here", because the null-versus-zero case pins the producer-side contract on a directly
 * constructed answer and no ordering can move it. Hoist the resolution and read which fail.
 * That is deliberate:
 * a seam returning the chart unchanged — which is what every other test in this package installs —
 * cannot tell the two orderings apart, so those cases would stay green under exactly the mutation
 * {@code LlmInferenceService}'s own comment guards ("After inject() deliberately: that is the chart
 * the LLM sees").
 *
 * <p><b>The streaming path's two answers carry the SAME slice object.</b> It persists ONE audit row
 * per query, and the two answers this service states a slice on are the two an ordinary write site
 * builds that row from — the ungrounded one or the returned one, depending on whether async
 * grounding is active — so the two must agree. (A stream that reached neither site can be audited
 * from a stand-in the REST layer builds off the streamed text, which states no slice at all; ADR
 * Decision 105 is canonical for that.) Identity rather than equality is what pins the mechanism:
 * two independent derivations over one chart are equal, so an equality check on the numbers stays
 * green under a second resolution at the ungrounded site — measured — and would state a guard that
 * is not there.
 *
 * <p><b>Both answer paths are pinned, each by its own cases.</b> The arrangement is a drug-safety
 * question over a Major-interaction chart, which since issue #562 the module answers itself by
 * default (ADR Decision 131) — so a case that inherited the shipped default would reach
 * {@code answerFromTheModule} and never the model. {@link #setUp} states the property off, before
 * the chart is injected because that is where it is read, and the model-path cases assert that
 * the model wrote the answer; the module-path case turns it back on and asserts the module did.
 */
public class LlmInferenceServiceReferenceSliceTest extends BaseModuleContextSensitiveTest {

	/** The real injected chart the seam hands back — produced by the real injector over the real
	 *  DDInter excerpt, so the mappings being measured are production's own, not a hand-built
	 *  imitation of them. Resolved once: two runs of one arrangement agree, but only one instance
	 *  makes "the answer states THIS chart's slice" a fact rather than a coincidence. */
	private PatientChart injected;

	private TestableService service;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "false");
		injected = injectedChart();
		service = new TestableService();
		service.setChartBuildingStrategy(new StubStrategy());
		service.setLlmProvider(new StubProvider());
		service.setDrugReferenceInjector(new DrugReferenceInjector() {

			@Override
			public PatientChart inject(PatientChart chart, Patient patient, String question,
					ChartReadStatus readStatus) {
				return injected;
			}
		});
		service.setDrugSafetyValidator(new DrugSafetyValidator() {

			// Intercept the status-carrying entry point with mappings and pair extent intact.
			// This fixture supplies warnings without measuring patient-context coverage.
			@Override
			public SafetyCheckResult validateWithStatus(String answer, SafetyCheckRequest.Maker request, Patient patient,
					List<? extends ChartRecord> mappings, PairChipExtent.Sink pairExtentSink) {
				return new SafetyCheckResult(STATUS_UNAVAILABLE, Collections.emptyList(),
						java.util.Collections.singletonList("patient_context_unavailable"));
			}
		});
	}

	private static PatientChart injectedChart() {
		return DrugReferenceChartTestSupport.injectedSafetyFindingChart(
				"is it safe to give clarithromycin?", "simvastatin", "C10AA01");
	}

	private static Patient patient() {
		Patient p = new Patient();
		p.setPatientId(1);
		p.setUuid("uuid-1");
		return p;
	}

	/** What the production derivation says about the chart the seam returns — the expected value,
	 *  read through the same entry point production reads it through rather than re-summed here. */
	private ChartSearchAiUtils.ReferenceSlice expected() {
		return ChartSearchAiUtils.referenceSlice(injected.getMappings());
	}

	@Test
	public void search_statesTheSliceOfTheChartTheModelWasGiven() {
		assertTrue(expected().getRecords() > 0,
				"the arrangement must inject reference material or this case asserts nothing");
		assertEquals(0, ChartSearchAiUtils
				.referenceSlice(new StubStrategy().buildChart(patient(), "q").getMappings()).getRecords(),
				"the pre-inject chart must carry none, so a slice resolved too early reads zero");

		ChartAnswer answer = service.search(patient(), "is it safe to give clarithromycin?");

		assertFalse(answer.isAnsweredByTheModule(), "the premise: the MODEL wrote this answer");
		assertEquals(expected().getRecords(), answer.getReferenceSlice().getRecords());
		assertEquals(expected().getCharacters(), answer.getReferenceSlice().getCharacters());
	}

	@Test
	public void searchStreaming_statesTheSliceOnTheUngroundedAndFinalAnswersIdentically() {
		final List<ChartSearchAiUtils.ReferenceSlice> ungrounded =
				new ArrayList<ChartSearchAiUtils.ReferenceSlice>();

		ChartAnswer answer = service.searchStreaming(patient(), "is it safe to give clarithromycin?",
				token -> { }, reasoning -> { }, citations -> { },
				early -> ungrounded.add(early.getReferenceSlice()));

		assertEquals(1, ungrounded.size(), "the early-done consumer must have fired");
		assertFalse(answer.isAnsweredByTheModule(), "the premise: the MODEL wrote this answer");
		assertEquals(expected().getRecords(), answer.getReferenceSlice().getRecords());
		assertEquals(expected().getRecords(), ungrounded.get(0).getRecords(),
				"the early-done audit row and the classic one must state the same slice");
		assertSame(answer.getReferenceSlice(), ungrounded.get(0),
				"one resolution reaches both answers; equal numbers from two resolutions pass an "
						+ "equality check and leave the mechanism unpinned");
	}

	/**
	 * The module's own answer states the same slice, on both methods and on both of the streaming
	 * path's answers — the path this arrangement's question takes by default since #562.
	 */
	@Test
	public void theModulesOwnAnswerStatesTheSliceOnBothMethodsAndBothStreamedAnswers() {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
		injected = injectedChart();
		assertNotNull(injected.getModuleAnswer(),
				"the premise: with the property on, the real injector composed an answer for this chart");

		ChartAnswer searched = service.search(patient(), "is it safe to give clarithromycin?");

		assertTrue(searched.isAnsweredByTheModule(), "the premise: the MODULE wrote this answer");
		assertEquals(expected().getRecords(), searched.getReferenceSlice().getRecords());
		assertEquals(expected().getCharacters(), searched.getReferenceSlice().getCharacters());

		final List<ChartSearchAiUtils.ReferenceSlice> ungrounded =
				new ArrayList<ChartSearchAiUtils.ReferenceSlice>();
		ChartAnswer streamed = service.searchStreaming(patient(), "is it safe to give clarithromycin?",
				token -> { }, reasoning -> { }, citations -> { },
				early -> ungrounded.add(early.getReferenceSlice()));

		assertTrue(streamed.isAnsweredByTheModule(), "the premise: the MODULE wrote this answer");
		assertEquals(1, ungrounded.size(), "the early-done consumer must have fired");
		assertEquals(expected().getRecords(), streamed.getReferenceSlice().getRecords());
		assertSame(streamed.getReferenceSlice(), ungrounded.get(0),
				"one resolution reaches both of the module path's answers too");
	}

	@Test
	public void chartAnswer_statesNoSliceRatherThanZero_whenTheProducerStatedNone() {
		// Zero and "not stated" are different readings and the column must be able to tell them
		// apart: zero is a real and common measurement (a question matching no entry), while an
		// answer built by something that never saw a chart has measured nothing at all. This is the
		// distinction getSearchMode() makes for its own field with SEARCH_MODE_UNKNOWN.
		ChartAnswer unstated = new ChartAnswer("A [1].", Collections.<RecordReference> emptyList());

		assertNull(unstated.getReferenceSlice());
	}

	/** Context-free service: GP-backed resolvers overridden so no OpenMRS Context is needed. */
	private static final class TestableService extends LlmInferenceService {

		@Override
		protected boolean resolveWarmupEnabled() {
			return false;
		}

		@Override
		protected boolean resolveGroundingEnabled() {
			return false;
		}

		@Override
		protected boolean resolveProgressiveReasoningEnabled() {
			return false;
		}

		@Override
		protected boolean resolveQueryScopedMode() {
			return false;
		}
	}

	/**
	 * Builds a chart with no reference material, so the ordering cases above cannot pass on a
	 * pre-{@code inject()} chart.
	 *
	 * <p>It does NOT guard the whole file, and the difference matters to anyone swapping this for the
	 * pass-through injector seam every other test in this package installs. The identity guard
	 * ({@code assertSame}) and the null-versus-zero case are both satisfied on a pre-inject chart, so
	 * replacing this stub unguards them silently rather than reddening. Move the resolution above
	 * {@code inject()} and read which assertions fail rather than trusting a tally here.
	 */
	private static final class StubStrategy extends ChartBuildingStrategy {

		@Override
		PatientChart buildChart(Patient patient, String question) {
			List<RecordMapping> mappings = Arrays.asList(
					new RecordMapping(1, "obs", "00000000-0000-0000-0000-000000000001", null, "BP 120/80"));
			return new PatientChart("[1] BP 120/80", mappings, Collections.<Integer> emptyList());
		}

		@Override
		boolean usePreFilter() {
			return false;
		}
	}

	private static final class StubProvider extends LlmProvider {

		@Override
		public LlmResponse search(String numberedRecords, List<Integer> focusIndices,
				String question, String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			return new LlmResponse("No interaction is expected.", Collections.<Integer> emptyList());
		}

		@Override
		public LlmResponse searchStreaming(String numberedRecords, List<Integer> focusIndices,
				String question, Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
				String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			return new LlmResponse("No interaction is expected.", Collections.<Integer> emptyList());
		}
	}
}
