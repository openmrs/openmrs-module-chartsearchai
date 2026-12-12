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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.api.impl.LlmProvider.LlmResponse;
import org.openmrs.module.chartsearchai.reference.AlreadyOrderedDrug;
import org.openmrs.module.chartsearchai.reference.ChartReadStatus;
import org.openmrs.module.chartsearchai.reference.ChartRecord;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjector;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceChartTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.OrderStart;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.SafetyCheckRequest;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Issue #354's statement travelling from the chart the model was given to the answer the REST layer
 * publishes it from.
 *
 * <p><b>Why the answer carries it at all.</b> The deterministic half of #354 is one injected
 * {@code drug_class_note} record, and an injected record reaches a client only if the model CITES
 * it: the {@code /search} response returns cited references and nothing else. On the issue's own
 * reproduction the model cited nothing and answered that the records did not address the question,
 * so the whole change was invisible to a {@code /search} consumer — the same "the module is silent
 * about what it did" failure issue #336 answered with a deterministic response key. These cases pin
 * the module's own statement, which no answer wording can withhold.
 *
 * <p>What they do NOT pin is the wire shape; that is
 * {@code ChartSearchAiUnresolvedDrugClassTest} in the omod module, which drives the controller.
 * Here the subject is the CARRYING — the step #178 and #229 each record as their own root cause,
 * where the number existed inside the pipeline and nothing brought it out.
 */
public class LlmInferenceServiceUnresolvedDrugClassTest extends BaseModuleContextSensitiveTest {

	/** What the module states after an answer that does not cite the class note (ADR Decision 166). */
	private static final String CLASS_STATEMENT = "The question names the drug class \"oral contraceptive\". Reference "
			+ "entries are indexed by individual substance name, so the class was not resolved to any substance. Ask "
			+ "about a specific drug by name.";

	/** The issue's headline question, verbatim. */
	private static final String CLASS_QUESTION = "Can I start this patient on an oral contraceptive?";

	/**
	 * The answers these cases carry the statement on are the MODEL's. The resolved-substance control
	 * asks a drug-safety question over a Major-interaction chart, which since issue #562 the module
	 * answers itself by default (ADR Decision 131), so it is stated off here, before any chart is
	 * injected, because that is where it is read.
	 */
	@BeforeEach
	public void theModelWritesTheAnswer() {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "false");
	}

	private static Patient patient() {
		Patient p = new Patient();
		p.setPatientId(1);
		p.setUuid("uuid-1");
		return p;
	}

	/**
	 * A service whose injector seam hands back {@code injected} — the real production chart in the
	 * cases that use one, so the statement under test is read off mappings the real injector wrote.
	 */
	private static TestableService serviceOver(final PatientChart injected) {
		TestableService service = new TestableService();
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
		return service;
	}

	/**
	 * Which of her orders are in the class the question names, where its ATC group IS that class, is stated after the answer
	 * (ADR Decision 275): on the 3.7.1 standalone "Is it safe to give her a statin?" was told the class was not resolved to
	 * any substance, of a patient already on simvastatin. A class whose group is not the class states nothing.
	 */
	@Test
	public void search_statesHerOrdersInTheNamedClassWhereItsAtcGroupIsTheClass() {
		String question = "Is it safe to give her a statin?";
		ChartAnswer onOne = serviceOver(DrugReferenceChartTestSupport.injectedChartOverOrders(question, "Simvastatin 20mg",
			"Lisinopril 10mg")).search(patient(), question);
		assertTrue(onOne.getAnswer().endsWith(" Already among this patient's active medication orders in that class (ATC group "
				+ "C10AA): Simvastatin 20mg."), onOne.getAnswer());

		ChartAnswer onNone = serviceOver(DrugReferenceChartTestSupport.injectedChartOverOrders(question, "Lisinopril 10mg"))
				.search(patient(), question);
		assertTrue(onNone.getAnswer().endsWith(" None of this patient's active medication orders is in that class (ATC group "
				+ "C10AA)."), onNone.getAnswer());

		ChartAnswer oral = serviceOver(DrugReferenceChartTestSupport.injectedChartOverOrders(CLASS_QUESTION, "Simvastatin 20mg"))
				.search(patient(), CLASS_QUESTION);
		assertTrue(!oral.getAnswer().contains("in that class (ATC group"), oral.getAnswer());
	}

	/**
	 * An order of hers in that class the module could read no name for, or that has not started, is still in it, so it is
	 * never told that none of hers is (ADR Decision 275): the first is named as recorded only by its codes, the second with
	 * the date it is scheduled to start.
	 */
	@Test
	public void search_namesAnOrderKnownOnlyByItsCodesAndOneNotYetStartedInTheNamedClass() {
		String question = "Is it safe to give her a statin?";
		ChartAnswer codesOnly = serviceOver(DrugReferenceChartTestSupport.injectedChartOverOrders(question, Arrays.asList(
			DrugReferenceTestSupport.namedOrder("order-0", "Lisinopril 10mg"),
			DrugReferenceTestSupport.codesOnlyOrder("order-1", "C10AA01")))).search(patient(), question);
		assertTrue(codesOnly.getAnswer().endsWith(" Already among this patient's active medication orders in that class (ATC "
				+ "group C10AA): an order recorded only by its codes [ATC C10AA01]."), codesOnly.getAnswer());

		Date start = new GregorianCalendar(2099, Calendar.MARCH, 1).getTime();
		ChartAnswer scheduled = serviceOver(DrugReferenceChartTestSupport.injectedChartOverOrders(question, Arrays.asList(
			DrugReferenceTestSupport.namedOrder("order-0", "Lisinopril 10mg"),
			DrugReferenceTestSupport.notStartedOrder("order-1", "Simvastatin 20mg", start)))).search(patient(), question);
		assertTrue(scheduled.getAnswer().endsWith(" Already among this patient's active medication orders in that class (ATC "
				+ "group C10AA): Simvastatin 20mg (" + OrderStart.scheduledToStart(start) + ")."),
			scheduled.getAnswer());
	}

	/**
	 * The reviewer's failure mode, as a case: the model relays nothing and cites nothing, and the
	 * class still reaches the answer.
	 */
	@Test
	public void search_statesTheClassEvenThoughTheAnswerCitesNothing() {
		PatientChart injected = DrugReferenceChartTestSupport.injectedDrugClassNoteChart(CLASS_QUESTION);
		assertNotNull(ChartSearchAiUtils.unresolvedDrugClass(injected.getMappings()),
				"the premise: the real injector put a class note in this chart");

		ChartAnswer answer = serviceOver(injected).search(patient(), CLASS_QUESTION);

		assertTrue(answer.getReferences().isEmpty(),
				"the premise: the answer cites nothing, so the injected note reaches a client through "
						+ "no reference of its own — which is the state the issue's live run measured");
		assertEquals("oral contraceptive", answer.getUnresolvedDrugClass(),
				"the module's own statement must survive an answer that relays none of it");
	}

	/**
	 * Both answers the streaming method produces state it. With {@code grounding.async} on, the
	 * {@code done} event a user actually sees is emitted from the UNGROUNDED answer, so a statement
	 * set only on the returned one is absent from the event that matters.
	 */
	@Test
	public void searchStreaming_statesTheClassOnTheUngroundedAnswerTooAndNotOnlyOnTheFinalOne() {
		PatientChart injected = DrugReferenceChartTestSupport.injectedDrugClassNoteChart(CLASS_QUESTION);
		final List<String> ungrounded = new ArrayList<String>();

		ChartAnswer answer = serviceOver(injected).searchStreaming(patient(), CLASS_QUESTION,
				token -> { }, reasoning -> { }, citations -> { },
				early -> ungrounded.add(early.getUnresolvedDrugClass()));

		assertEquals(1, ungrounded.size(), "the early-done consumer must have fired");
		assertEquals("oral contraceptive", ungrounded.get(0),
				"the early done event is emitted from this answer, so the statement has to be on it");
		assertEquals("oral contraceptive", answer.getUnresolvedDrugClass(),
				"and on the answer the classic shape emits");
	}

	/**
	 * The class reaches the answer's own words too (ADR Decision 166): the key above is drawn by no client yet, so on
	 * the demo (2026-10-07) "Can I give her an NSAID?" read "The records do not address whether an NSAID can be given."
	 * and nothing else, for every patient asked. The note's own sentence is stated after the model's answer.
	 */
	@Test
	public void search_statesTheClassNoteAfterAnAnswerThatDoesNotCiteIt() {
		ChartAnswer answer = serviceOver(DrugReferenceChartTestSupport.injectedDrugClassNoteChart(CLASS_QUESTION))
				.search(patient(), CLASS_QUESTION);

		assertEquals(StubProvider.ANSWER + " " + CLASS_STATEMENT, answer.getAnswer());
	}

	/** Both answers the streaming method hands back carry it: the early one is what the {@code done} event shows. */
	@Test
	public void searchStreaming_statesTheClassNoteOnTheUngroundedAnswerAndTheFinalOne() {
		final List<String> ungrounded = new ArrayList<String>();

		ChartAnswer answer = serviceOver(DrugReferenceChartTestSupport.injectedDrugClassNoteChart(CLASS_QUESTION))
				.searchStreaming(patient(), CLASS_QUESTION, token -> { }, reasoning -> { }, citations -> { },
						early -> ungrounded.add(early.getAnswer()));

		assertEquals(Collections.singletonList(StubProvider.ANSWER + " " + CLASS_STATEMENT), ungrounded);
		assertEquals(StubProvider.ANSWER + " " + CLASS_STATEMENT, answer.getAnswer());
	}

	/** An answer that cites the note already relays it, so nothing is stated twice. */
	@Test
	public void anAnswerCitingTheClassNoteIsLeftAsItIs() {
		PatientChart injected = DrugReferenceChartTestSupport.injectedDrugClassNoteChart(CLASS_QUESTION);
		Integer note = null;
		for (RecordMapping mapping : injected.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_CLASS_NOTE.equals(mapping.getResourceType())) {
				note = Integer.valueOf(mapping.getIndex());
			}
		}
		assertNotNull(note, "premise: the chart carries the class note");
		final String citing = "The question names a drug class rather than a drug [" + note + "].";
		final List<Integer> citations = Collections.singletonList(note);
		TestableService service = serviceOver(injected);
		service.setLlmProvider(new StubProvider() {

			@Override
			public LlmResponse search(String numberedRecords, List<Integer> focusIndices, String question,
					String cacheScope, String cacheSeedRecords, boolean enumerateFindings,
					LlmEngine.ReferenceRecords referenceRecords, List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
				return new LlmResponse(citing, citations);
			}
		});

		ChartAnswer answer = service.search(patient(), CLASS_QUESTION);

		assertEquals(citing, answer.getAnswer());
	}

	/**
	 * The statement is read off the CHART and never by asking the question again. This is the one
	 * arrangement that can tell those apart: the question names a recognised class, but the chart the
	 * model was given carries no note — which is what a resolved substance, or a question-driven
	 * injection that is switched off, actually produces. A consumer re-asking
	 * {@code DrugClassTerms.namedDrugClass(question, service)} answers {@code oral contraceptive} here
	 * and states a class the prompt says nothing about.
	 */
	@Test
	public void aChartWithNoClassNoteStatesNoClassEvenWhereTheQuestionNamesOne() {
		ChartAnswer answer = serviceOver(new StubStrategy().buildChart(patient(), CLASS_QUESTION))
				.search(patient(), CLASS_QUESTION);

		assertNull(answer.getUnresolvedDrugClass(),
				"a chart carrying no class note must state no class, whatever the question said");
		assertEquals(StubProvider.ANSWER, answer.getAnswer(), "and states no class in the answer either");
	}

	/**
	 * The issue's control: a question the reference data resolves a substance for injects its own
	 * records and states no class, so an ordinary drug question grows no new key value.
	 */
	@Test
	public void aQuestionTheReferenceDataResolvesStatesNoClass() {
		PatientChart injected = DrugReferenceChartTestSupport.injectedSafetyFindingChart(
				"is it safe to give clarithromycin?", "simvastatin", "C10AA01");
		assertTrue(ChartSearchAiUtils.referenceSlice(injected.getMappings()).getRecords() > 0,
				"the premise: this arrangement injects reference material of its own");

		ChartAnswer answer = serviceOver(injected).search(patient(), "is it safe to give clarithromycin?");

		assertFalse(answer.isAnsweredByTheModule(), "the premise: the MODEL wrote this answer");
		assertNull(answer.getUnresolvedDrugClass());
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

	/** A chart with no injected record of any kind — what a pre-inject chart looks like, and what
	 *  the "read it off the chart" case above serves as the whole chart. */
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

	/**
	 * Answers what the issue's live run measured, verbatim — an answer that relays no part of the
	 * note and emits no citation marker, which is the state these cases have to hold under.
	 */
	private static class StubProvider extends LlmProvider {

		private static final String ANSWER =
				"The records do not address starting an oral contraceptive for this patient.";

		@Override
		public LlmResponse search(String numberedRecords, List<Integer> focusIndices,
				String question, String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			return new LlmResponse(ANSWER, Collections.<Integer> emptyList());
		}

		@Override
		public LlmResponse searchStreaming(String numberedRecords, List<Integer> focusIndices,
				String question, Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
				String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			return new LlmResponse(ANSWER, Collections.<Integer> emptyList());
		}
	}
}
