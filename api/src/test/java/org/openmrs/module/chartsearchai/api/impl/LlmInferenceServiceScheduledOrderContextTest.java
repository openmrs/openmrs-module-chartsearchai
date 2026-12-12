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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergy;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.ChartSearchService;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.reference.AlreadyOrderedDrug;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjector;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceChartTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Issue #553 through the whole answer: the words the MODULE itself writes about an order scheduled to
 * start in the future — the stand-in record for an order the chart carries no record of, the sentence
 * naming a cited finding's partner the answer left unnamed, the allergy answer's statement of her
 * conflicting orders, and the line a module-composed answer states a contraindication about her order
 * in. The patient's orders are read from the database ({@code ScheduledDrugOrderTestData.xml}:
 * a started Nevirapine and a scheduled Rifampicin), through the real injector and validator over the
 * verbatim DDInter slice that relates them; only the model and the chart retrieval are stood in for.
 */
public class LlmInferenceServiceScheduledOrderContextTest extends BaseModuleContextSensitiveTest {

	private static final String SLICE = "chartsearchai-test/ddi-listed-medications-proposal.json";

	private static final String AMLODIPINE_QUESTION = "Can I give her amlodipine?";

	private static final String STARTS = "scheduled to start 2099-01-01";

	private Patient patient;

	@BeforeEach
	public void setUp() {
		// The answers most cases here judge are the MODEL's: since issue #562 the module answers a withheld
		// proposal, or a screen that related a pair, itself wherever the drug-reference layer is on (ADR
		// Decision 131). The case about the module's own answer turns the property back on itself.
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "false");
		executeDataSet("ScheduledDrugOrderTestData.xml");
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		patient = Context.getPatientService().getPatient(7);
	}

	private static Recorder serviceAnswering(String modelAnswer) throws IOException {
		DrugReferenceService references = DrugReferenceTestSupport.ddiFixtureService(SLICE);
		Recorder recorder = new Recorder(modelAnswer);
		TestableService service = new TestableService();
		service.setChartBuildingStrategy(new StubStrategy(DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80")));
		service.setLlmProvider(recorder);
		service.setDrugReferenceInjector(DrugReferenceChartTestSupport.injectorWithSafety(references));
		service.setDrugSafetyValidator(DrugReferenceTestSupport.validator(references));
		recorder.service = service;
		return recorder;
	}

	/** The number of the one finding about {@code drug} naming Rifampicin in the prompt the model read. */
	private static int rifampicinFindingAbout(String prompt, String drug) {
		Matcher line = Pattern.compile("(?m)^\\[(\\d+)\\] " + Pattern.quote(DrugReferenceInjector.FINDING_PREFIX
				+ drug + ": ") + "(.*)$").matcher(prompt);
		List<Integer> numbers = new ArrayList<Integer>();
		while (line.find()) {
			if (line.group(2).toLowerCase(Locale.ROOT).contains("rifamp")) {
				numbers.add(Integer.valueOf(line.group(1)));
			}
		}
		assertEquals(1, numbers.size(), "precondition: one finding about " + drug + " naming Rifampicin, prompt was:\n"
				+ prompt);
		return numbers.get(0).intValue();
	}

	@Test
	public void theStandInRecordForHerScheduledOrderSaysItIsScheduledAndWhen() throws IOException {
		// The chart stood in for carries no record of either order, so the module appends one per order
		// (issue #118's reconciliation) — and it called the scheduled one an "Active drug order".
		Recorder recorder = serviceAnswering("Amlodipine can be given.");
		recorder.service.search(patient, AMLODIPINE_QUESTION);

		assertTrue(recorder.prompt.contains("] Scheduled drug order: Rifampicin. Order status: " + STARTS + ".\n"),
				"the stand-in says what the order is and when it starts, prompt was:\n" + recorder.prompt);
		assertFalse(recorder.prompt.contains("Active drug order: Rifampicin"),
				"and never that it is an active drug order, prompt was:\n" + recorder.prompt);
		assertTrue(recorder.prompt.contains("] Active drug order: Nevirapine.\n"),
				"the started order beside it is unchanged, prompt was:\n" + recorder.prompt);
	}

	@Test
	public void aScheduledPartnerTheAnswerLeftUnnamedIsNamedByTheModuleAsScheduled() throws IOException {
		// ADR Decision 100's completion names the orders of a cited finding the prose left out, in the
		// module's own words — which said "active order Rifampicin" of a drug she has not started.
		int finding = rifampicinFindingAbout(prompt(), "Amlodipine");
		String modelAnswer = "No — Amlodipine should not be given: it has a Major interaction [" + finding + "].";

		ChartAnswer answer = serviceAnswering(modelAnswer).service.search(patient, AMLODIPINE_QUESTION);

		assertEquals(modelAnswer + " Also covered by those findings and not named above: scheduled order "
				+ "Rifampicin (rifampin) (" + STARTS + ").", OwnOrderFindingStatementTestSupport.withoutTheOwnOrderStatement(answer.getAnswer()),
				"the module names the partner as a scheduled order, with its date");
	}

	@Test
	public void anAllergyQuestionStatesHerScheduledOrderWithTheDateItStarts() throws IOException {
		// ADR Decision 124 states, in an allergy answer, the orders of hers a recorded allergy conflicts
		// with — since Decision 173 as an item "- <display>: recorded allergy to this drug." per order. Her
		// Rifampicin is prescribed and has not started, so the statement says when it starts rather than
		// reading as a drug she is taking.
		recordAspirinAndRifampicinAllergies();
		String modelAnswer = "Yes — the patient has a recorded allergy to Rifampicin [1].";

		ChartAnswer answer = serviceAnswering(modelAnswer).service.search(patient, "any allergies?");

		// Her aspirin allergy conflicts with her started aspirin order, so the answer states that order as well; this
		// case is about the Rifampicin statement.
		// Each order cites the record it is (ADR Decision 168) — the one reference carrying its uuid.
		assertEquals(modelAnswer + "\n\nCurrent orders that directly conflict with the patient's records:\n- ASPIRIN ["
				+ orderRecordOf(answer, "ASPIRIN") + "]: recorded allergy to this drug.\n- Rifampicin (" + STARTS + ") ["
				+ orderRecordOf(answer, "Rifampicin") + "]: recorded allergy to this drug.", answer.getAnswer(),
				"the order is stated with its start date");
	}

	/**
	 * Her recorded allergies to aspirin, coded on its concept (88), and to rifampicin, as free text on another placeholder
	 * concept (5089, WEIGHT, which no drug resolves from). The placeholder a free-text allergen is saved on names no
	 * allergen (ADR Decision 227), so the aspirin allergy these cases state beside the rifampicin one is recorded as itself
	 * — it used to come from the placeholder's own name, ASPIRIN.
	 */
	private void recordAspirinAndRifampicinAllergies() {
		Context.getPatientService().saveAllergy(new Allergy(patient,
				new Allergen(AllergenType.DRUG, Context.getConceptService().getConcept(88), null), null, null, null));
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 5089, "Rifampicin");
	}

	/** The index of the one reference to the record of the order a chip names by {@code display}. */
	private static int orderRecordOf(ChartAnswer answer, String display) {
		String uuid = null;
		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			for (SafetyWarning.CurrentMedicationOrder order : chip.currentMedicationOrders()) {
				if (display.equals(order.getOrderDisplay())) {
					uuid = order.getOrderUuid();
				}
			}
		}
		List<Integer> found = new ArrayList<Integer>();
		for (ChartSearchService.RecordReference reference : answer.getReferences()) {
			if (uuid != null && uuid.equals(reference.getResourceUuid())) {
				found.add(reference.getIndex());
			}
		}
		assertEquals(1, found.size(), "precondition: one reference to the record of " + display + " (" + uuid + ")");
		return found.get(0);
	}

	@Test
	public void theModulesOwnAnswerNeverSaysSheIsAlreadyTakingHerScheduledOrder() throws IOException {
		// Review round 2 of PR #559: a module-composed answer (ADR Decision 113) follows a contraindication
		// about her own medication with the referent "This finding is about a medication this patient is
		// already taking." — said of the Rifampicin she has not started, one sentence after its chip says
		// so. The started order's line beside it is the other value, and keeps the referent. Neither says "No severity is
		// rated": a recorded allergy to the drug itself has none to rate (ADR Decision 192).
		recordAspirinAndRifampicinAllergies();
		Context.getAdministrationService()
				.setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");

		ChartAnswer answer = serviceAnswering("The model was called.").service.search(patient,
				"Are her current medications safe to take together?");

		List<String> lines = Arrays.asList(answer.getAnswer().split("\n"));
		assertTrue(lines.stream().anyMatch(l -> l.matches(Pattern.quote("The patient has a recorded allergy to "
				+ "Rifampicin (rifampin). Her order for Rifampicin (rifampin) has not started: it is " + STARTS
				+ ".") + " \\[\\d+\\]")),
				"the scheduled order's line says it has not started and no more: " + answer.getAnswer());
		assertTrue(lines.stream().anyMatch(l -> l.matches(Pattern.quote("The patient has a recorded allergy to "
				+ "Acetylsalicylic acid (aspirin). This finding is about a "
				+ "medication this patient is already taking.") + " \\[\\d+\\]")),
				"the started order's line keeps its referent: " + answer.getAnswer());
	}

	@Test
	public void aDuplicateTherapyScreenNamesEachUnnamedOrderAsItStands() throws IOException {
		// Review round 4 of PR #559: issue #477's screening finding names her started Rifampicin 300mg and
		// her scheduled Rifampicin, and the sentence the module appends for an answer naming neither called
		// both "active order" — its wording read one date per finding, which only the interaction arm wrote.
		// The started order is the other value, and keeps "active order".
		assertDuplicateTherapyPartnersNamedAsTheyStand("Are there any drug interactions among her current medications?");
	}

	@Test
	public void aDuplicateTherapyFindingAboutTheDrugInPlayNamesEachUnnamedOrderAsItStands() throws IOException {
		// The same, for #477's finding about the drug the question puts in play.
		assertDuplicateTherapyPartnersNamedAsTheyStand("Can I give her rifampicin?");
	}

	private void assertDuplicateTherapyPartnersNamedAsTheyStand(String question) throws IOException {
		executeDataSet("StartedRifampicinOrderTestData.xml");
		Recorder reader = serviceAnswering("The model was called.");
		reader.service.search(patient, question);
		Matcher line = Pattern.compile("(?m)^\\[(\\d+)\\] " + Pattern.quote(DrugReferenceInjector.FINDING_PREFIX)
				+ ".*possible duplicate therapy.*$").matcher(reader.prompt);
		assertTrue(line.find(), "precondition: a duplicate-therapy finding, prompt was:\n" + reader.prompt);
		String modelAnswer = "Yes — there is a possible duplicate therapy [" + line.group(1) + "].";

		ChartAnswer answer = serviceAnswering(modelAnswer).service.search(patient, question);

		assertEquals(modelAnswer + " Also covered by those findings and not named above: scheduled order Rifampicin ("
				+ STARTS + ") and active order Rifampicin 300mg.", answer.getAnswer(),
				"each order the answer left unnamed is named as it stands, prompt was:\n" + reader.prompt);
	}

	/** The prompt the module builds for the amlodipine question, read once through the real pipeline. */
	private String prompt() throws IOException {
		Recorder recorder = serviceAnswering("Amlodipine can be given.");
		recorder.service.search(patient, AMLODIPINE_QUESTION);
		return recorder.prompt;
	}

	/** A recorder standing in for the model: answers {@code answer} and keeps the prompt's records. */
	private static final class Recorder extends LlmProvider {

		private final String answer;

		private String prompt;

		private TestableService service;

		private Recorder(String answer) {
			this.answer = answer;
		}

		@Override
		public LlmResponse search(String numberedRecords, List<Integer> focusIndices, String question,
				String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			prompt = numberedRecords;
			return new LlmResponse(answer, Collections.singletonList(Integer.valueOf(1)));
		}

		@Override
		public LlmResponse searchStreaming(String numberedRecords, List<Integer> focusIndices,
				String question, Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
				String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			tokenConsumer.accept(answer);
			return search(numberedRecords, focusIndices, question, cacheScope, cacheSeedRecords, enumerateFindings, referenceRecords,
				drugsAlreadyOrdered);
		}
	}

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
	}

	private static final class StubStrategy extends ChartBuildingStrategy {

		private final RecordMapping[] records;

		private StubStrategy(RecordMapping... records) {
			this.records = records;
		}

		@Override
		PatientChart buildChart(Patient patient, String question) {
			return DrugReferenceChartTestSupport.chartOf(records);
		}

		@Override
		PatientChart buildFocusedChart(Patient patient, String question) {
			return buildChart(patient, question);
		}

		@Override
		boolean usePreFilter() {
			return false;
		}
	}
}
