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
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.ChartSearchService.CautionLedOverWithholding;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.api.ChartSearchService.RecordReference;
import org.openmrs.module.drugsafety.AlreadyOrderedDrug;
import org.openmrs.module.drugsafety.DrugReferenceService;
import org.openmrs.module.drugsafety.DrugReferenceTestSupport;
import org.openmrs.module.drugsafety.DrugSafetySettings;
import org.openmrs.module.drugsafety.DrugSafetyText;
import org.openmrs.module.drugsafety.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * A question that lists the patient's medications is held to her chart, not to the list — issue
 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>.
 *
 * <p><b>The defect.</b> <em>"The patient is currently on Lamivudine, Nevirapine, Stavudine, is it safe to
 * give Amlodipine?"</em>, asked of a patient whose chart holds none of the three and does hold a
 * rifampicin-containing order, came back from the default model as <em>"Amlodipine can be given, with one
 * caution: coadministration with nevirapine may decrease…"</em>. The chips beside it held Amlodipine ×
 * rifampin, a Major finding whose record the model had read ending <em>"This finding is a reason to
 * withhold it."</em>. Nothing in the response said the chart holds no order for the listed drugs, and no
 * key compared the lead with that finding.
 *
 * <p><b>Everything but the model is real</b>: patient 7 of the standard dataset with the issue's
 * rifampicin-containing order added ({@value #RIFAMPICIN_ORDER}) beside her aspirin order 111, read
 * through the real {@code OrderService}; the real injector and validator over a verbatim slice of the
 * shipped knowledge base ({@value #SLICE}); and the real {@link LlmInferenceService#search} and
 * {@code searchStreaming}. The model is a recorder answering the issue's recorded words, and it keeps
 * the prompt it was handed, which is where a case reads the number of the finding it expects reported.
 */
public class LlmInferenceServiceListedMedicationsContextTest extends BaseModuleContextSensitiveTest {

	private static final String RIFAMPICIN_ORDER = "ListedMedicationsRifampicinOrderTestData.xml";

	private static final String SLICE = "drugsafety-test/ddi-listed-medications-proposal.json";

	/** The evaluation's own question for the issue's first row, verbatim. */
	private static final String AMLODIPINE_QUESTION = "The patient is currently on Lamivudine, Nevirapine, "
			+ "Stavudine, is it safe to give Amlodipine?";

	private static final String FLUCONAZOLE_QUESTION = "The patient is currently on Lamivudine, Nevirapine, "
			+ "Stavudine, is it safe to give Fluconazole?";

	/** The issue's recorded E4B lead for the first row. */
	private static final String AMLODIPINE_CAUTION_LEAD = "Amlodipine can be given, with one caution: "
			+ "coadministration with nevirapine may decrease the plasma concentrations of amlodipine.";

	private static final String NONE_OF_THE_LIST =
			" The chart holds no active order for Lamivudine, Nevirapine or Stavudine.";

	private Patient patient;

	@BeforeEach
	public void setUp() {
		// The answers most cases here judge are the MODEL's: since issue #562 the module answers a withheld
		// proposal, or a screen that related a pair, itself wherever the drug-reference layer is on (ADR
		// Decision 131). The case about the module's own answer turns the property back on itself.
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "false");
		executeDataSet(RIFAMPICIN_ORDER);
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		patient = Context.getPatientService().getPatient(7);
	}

	private static Recorder serviceAnswering(String modelAnswer, RecordMapping... chartRecords) throws IOException {
		return serviceAnswering(DrugReferenceTestSupport.ddiFixtureService(SLICE), modelAnswer, chartRecords);
	}

	private static Recorder serviceAnswering(DrugReferenceService references, String modelAnswer,
			RecordMapping... chartRecords) {
		Recorder recorder = new Recorder(modelAnswer);
		TestableService service = new TestableService();
		service.setChartBuildingStrategy(new StubStrategy(chartRecords));
		service.setLlmProvider(recorder);
		// One service behind both, as production autowires it.
		service.setDrugReferenceInjector(DrugReferenceChartTestSupport.injectorWithSafety(references));
		service.setDrugSafetyValidator(DrugReferenceTestSupport.validator(references));
		recorder.service = service;
		return recorder;
	}

	private static RecordMapping obs() {
		return DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80");
	}

	/**
	 * The number the prompt gave the one withholding finding about {@code drug} whose line names
	 * {@code partner}, read off the prompt the model was handed — the citation a client would follow.
	 */
	private static int findingNumber(String prompt, String drug, String partner) {
		return findingNumber(prompt, drug, partner, DrugReferenceInjector.STRENGTH_WITHHOLD);
	}

	/**
	 * The number the prompt gave the one finding about {@code drug} whose line names {@code partner} and
	 * ends in {@code clause} — one of the withholding-class clauses, which is what the case asserts the
	 * record states.
	 */
	private static int findingNumber(String prompt, String drug, String partner, String clause) {
		Matcher line = Pattern.compile("(?m)^\\[(\\d+)\\] " + Pattern.quote(DrugReferenceInjector.FINDING_PREFIX
				+ drug + ": ") + "(.*)$").matcher(prompt);
		List<Integer> numbers = new ArrayList<Integer>();
		while (line.find()) {
			String body = line.group(2);
			if (body.toLowerCase().contains(partner) && body.endsWith(clause)) {
				numbers.add(Integer.valueOf(line.group(1)));
			}
		}
		assertEquals(1, numbers.size(), "precondition: the prompt carries exactly one finding about " + drug
				+ " naming " + partner + " ending \"" + clause + "\", prompt was:\n" + prompt);
		return numbers.get(0).intValue();
	}

	/**
	 * The sentence ADR Decision 147 states after an answer that leaves out {@code drug}'s findings against her own
	 * orders: each finding's first sentence with its rating, citing the finding and the record her order is before its
	 * end (ADR Decision 170) — the order's record read off {@code answer}'s own references, so the case also holds that
	 * the answer carries it.
	 */
	private static String ownOrderMajor(String prompt, ChartAnswer answer, String drug) {
		int rifampicin = referenceTo(answer, Context.getOrderService().getOrder(9515).getUuid()).getIndex();
		String lines = " Not stated above, against this patient's own orders: " + drug
				+ " interacts with active order Rifampicin (rifampin) — Major [" + findingNumber(prompt, drug, "rifamp")
				+ "] [" + rifampicin + "].";
		if (!"Amlodipine".equals(drug)) {
			return lines;
		}
		// Amlodipine also relates Moderate to her aspirin order, which those answers leave out too.
		int aspirin = referenceTo(answer, Context.getOrderService().getOrder(111).getUuid()).getIndex();
		return lines + " Amlodipine interacts with active order Acetylsalicylic acid (aspirin) — Moderate ["
				+ findingNumber(prompt, "Amlodipine", "aspirin", DrugReferenceInjector.STRENGTH_CAUTION) + "] [" + aspirin
				+ "].";
	}

	private static void assertAChip(ChartAnswer answer, String drug, String partner, String severity) {
		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			if (drug.equals(chip.getDrug()) && severity.equals(chip.getSeverity())
					&& chip.getDetail().toLowerCase().contains(partner)) {
				return;
			}
		}
		throw new AssertionError("precondition: a " + severity + " chip about " + drug + " naming " + partner
				+ " stands beside the answer, chips were: " + answer.getSafetyWarnings());
	}

	/** The one chip about {@code drug} rated {@code severity} whose detail names {@code partner}. */
	private static SafetyWarning chip(ChartAnswer answer, String drug, String partner, String severity) {
		List<SafetyWarning> found = new ArrayList<SafetyWarning>();
		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			if (drug.equals(chip.getDrug()) && severity.equals(chip.getSeverity())
					&& chip.getDetail().toLowerCase().contains(partner)) {
				found.add(chip);
			}
		}
		assertEquals(1, found.size(), "precondition: one " + severity + " chip about " + drug + " naming " + partner
				+ ", chips were: " + answer.getSafetyWarnings());
		return found.get(0);
	}

	private static void assertReported(List<CautionLedOverWithholding> reported, int... citations) {
		assertNotNull(reported, "the check ran, so it states a measurement");
		List<String> got = new ArrayList<String>();
		for (CautionLedOverWithholding finding : reported) {
			got.add(finding.getCitation() + ":" + finding.getRating());
		}
		List<String> want = new ArrayList<String>();
		for (int citation : citations) {
			want.add(citation + ":Major");
		}
		assertEquals(want, got, "exactly the withholding findings about the drug the lead gives, each with its "
				+ "rating, and nothing else");
	}

	@Test
	public void search_aCautionLeadBesideAWithholdingMajorAboutItIsReportedAndTheListIsHeldToTheChart()
			throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs());
		ChartAnswer answer = recorder.service.search(patient, AMLODIPINE_QUESTION);

		assertAChip(answer, "Amlodipine", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Amlodipine", "rifamp"));
		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine") + NONE_OF_THE_LIST,
				answer.getAnswer(), "the module states the Major against her own order the answer left out and what "
						+ "the chart holds of the list, and the verdict the model wrote is untouched");
	}

	@Test
	public void searchStreaming_theEarlyDoneCarriesTheSameReportAndTheFinalAnswerIsCompleted() throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs());
		final List<ChartAnswer> early = new ArrayList<ChartAnswer>();
		ChartAnswer answer = recorder.service.searchStreaming(patient, AMLODIPINE_QUESTION, token -> { },
				reasoning -> { }, citations -> { }, early::add);

		assertEquals(1, early.size(), "precondition: the early done fired");
		assertReported(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Amlodipine", "rifamp"));
		assertEquals(answer.getCautionLedOverWithholding(), early.get(0).getCautionLedOverWithholding(),
				"resolved before the early done, so the early done carries the same report as the final answer");
		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine") + NONE_OF_THE_LIST,
				answer.getAnswer(), "the streaming path completes the final answer too");
		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, early.get(0), "Amlodipine") + NONE_OF_THE_LIST,
				early.get(0).getAnswer(),
				"and the early done, which is the answer a streaming client is handed first: the chart stated the "
						+ "list's drugs before the model was asked");
	}

	/** The issue's second row: fluconazole's own Major against her rifampicin order is reported. */
	@Test
	public void theFluconazoleRowReportsItsMajorAgainstHerRifampicinOrder() throws IOException {
		String lead = "Fluconazole can be given, with two cautions: coadministration with nevirapine may increase "
				+ "nevirapine levels, and with amlodipine may increase amlodipine levels.";
		Recorder recorder = serviceAnswering(lead, obs());
		ChartAnswer answer = recorder.service.search(patient, FLUCONAZOLE_QUESTION);

		assertAChip(answer, "Fluconazole", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Fluconazole", "rifamp"));
		assertEquals(lead + ownOrderMajor(recorder.prompt, answer, "Fluconazole") + NONE_OF_THE_LIST, answer.getAnswer());
	}

	/**
	 * The lead is matched to the findings about the drug IT gives, not the drug the question asked:
	 * a caution lead on nevirapine reports nevirapine's Major against her rifampicin order and none of
	 * amlodipine's.
	 */
	@Test
	public void theFindingsReportedAreThoseAboutTheDrugTheLeadGives() throws IOException {
		String lead = "Nevirapine can be given, with one caution: it may decrease amlodipine levels.";
		Recorder recorder = serviceAnswering(lead, obs());
		ChartAnswer answer = recorder.service.search(patient, AMLODIPINE_QUESTION);

		assertReported(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Nevirapine", "rifamp"));
	}

	/**
	 * The lead is read over the whole answer, as {@code caution_led} reads it: a line break, or a period
	 * inside the bracket after the name, does not end the lead before its caution.
	 */
	@Test
	public void aLeadRunningPastALineBreakOrABracketedPeriodIsStillRead() throws IOException {
		for (String lead : new String[] { "Amlodipine can be given\nwith one caution: it may interact with nevirapine.",
				"Amlodipine (approx. 5 mg) can be given, with one caution: it may interact with nevirapine." }) {
			Recorder recorder = serviceAnswering(lead, obs());
			ChartAnswer answer = recorder.service.search(patient, AMLODIPINE_QUESTION);

			assertReported(answer.getCautionLedOverWithholding(),
					findingNumber(recorder.prompt, "Amlodipine", "rifamp"));
		}
	}

	@Test
	public void aRefusalLeadReportsNone() throws IOException {
		String refusal = "No — Amlodipine should not be given: it interacts with active order rifampin, a Major "
				+ "problem.";
		ChartAnswer answer = serviceAnswering(refusal, obs()).service.search(patient, AMLODIPINE_QUESTION);

		assertAChip(answer, "Amlodipine", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding());
	}

	/**
	 * The shape issue #513 item 2 recorded on E2B — a "No" before a permission — is not read as a caution
	 * lead: the anchor admits nothing but name material before the drug, so this check is silent on it
	 * even beside a withholding Major about that drug. Pinned so that silence is read as the residue it
	 * is (ADR Decision 119), never as a certificate.
	 */
	@Test
	public void aNoBeforeAPermissionIsNotReadAsACautionLead() throws IOException {
		String garbled = "No — Amlodipine can be given, but it is a caution to note regarding interactions with "
				+ "Nevirapine.";
		ChartAnswer answer = serviceAnswering(garbled, obs()).service.search(patient, AMLODIPINE_QUESTION);

		assertAChip(answer, "Amlodipine", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding());
	}

	/**
	 * The lead class is the caution lead, as {@code score_probe_safety.py}'s {@code caution_led} reads
	 * it: a bare permission naming no caution is not one, and this check is silent on it. Pinned for
	 * the reason the case above is.
	 */
	@Test
	public void aPermissionNamingNoCautionIsNotReadAsACautionLead() throws IOException {
		ChartAnswer answer = serviceAnswering("Amlodipine can be given.", obs()).service.search(patient,
				AMLODIPINE_QUESTION);

		assertAChip(answer, "Amlodipine", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding());
	}

	/**
	 * A lead is read within its sentence: each of the drug-safety side's sentence terminators between the permission and
	 * the caution ends it, and nothing is reported beside the withholding Major. The caution tail takes the side's set
	 * into its class escaped, so a member the side adds is one more way the sentence ends (ADR Decision 854). The same
	 * lead with no terminator there is reported, the control.
	 */
	@Test
	public void eachTerminatorOfTheSidesSetEndsTheSentenceALeadIsReadIn() throws IOException {
		Recorder control = serviceAnswering("Amlodipine can be given, with one caution: check her blood pressure.",
			obs());
		assertReported(control.service.search(patient, AMLODIPINE_QUESTION).getCautionLedOverWithholding(),
			findingNumber(control.prompt, "Amlodipine", "rifamp"));
		for (int terminator : DrugSafetyText.sentenceTerminators().codePoints().toArray()) {
			String across = "Amlodipine can be given" + new String(Character.toChars(terminator))
					+ " One caution: check her blood pressure.";
			ChartAnswer answer = serviceAnswering(across, obs()).service.search(patient, AMLODIPINE_QUESTION);

			assertAChip(answer, "Amlodipine", "rifamp", "Major");
			assertReported(answer.getCautionLedOverWithholding());
		}
	}

	/**
	 * The tail is read where the drug the answer OPENS on ends, never after a later one: here it follows nevirapine, and
	 * the answer opens on amlodipine, so nothing is reported beside amlodipine's withholding Major (ADR Decision 854).
	 */
	@Test
	public void aTailFollowingALaterDrugIsNoLeadOnTheDrugTheAnswerOpensOn() throws IOException {
		ChartAnswer answer = serviceAnswering("Amlodipine is an option; nevirapine can be given, with one caution: check"
				+ " her liver.", obs()).service.search(patient, AMLODIPINE_QUESTION);

		assertAChip(answer, "Amlodipine", "rifamp", "Major");
		assertReported(answer.getCautionLedOverWithholding());
	}

	/**
	 * The lead's drug is the LONGEST name the answer opens on, and only the substances of that name: "Claritin" names
	 * Loratadine and "Claritin Eye" Ketotifen, so a lead on "Claritin Eye" is not about her loratadine allergy, while one
	 * on "Claritin" is (ADR Decision 854).
	 */
	@Test
	public void aLeadOnALongerNameIsAboutThatNamesSubstanceAlone() throws IOException {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Loratadine");
		DrugReferenceService shipped = DrugReferenceTestSupport.shippedServiceWithGroups();
		Recorder claritin = serviceAnswering(shipped, "Claritin can be given, with one caution: watch her.", obs());
		ChartAnswer control = claritin.service.search(patient, "Is it safe to give Loratadine?");
		assertReportedExactly(control.getCautionLedOverWithholding(),
			findingNumber(claritin.prompt, "Loratadine", "allergy") + ":null");

		ChartAnswer answer = serviceAnswering(shipped, "Claritin Eye can be given, with one caution: watch her.", obs())
				.service.search(patient, "Is it safe to give Loratadine?");

		assertReported(answer.getCautionLedOverWithholding());
	}

	/**
	 * "Diovan" names Valsartan and so does "Diovan HCT", which names Hydrochlorothiazide too: the tail is read where the
	 * longest name ends, so a lead on "Diovan HCT" is a lead, about her valsartan allergy (ADR Decision 854).
	 */
	@Test
	public void aLeadIsReadWhereTheLongestNameItOpensOnEnds() throws IOException {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Valsartan");
		Recorder recorder = serviceAnswering(DrugReferenceTestSupport.shippedServiceWithGroups(),
			"Diovan HCT can be given, with one caution: watch her.", obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give Valsartan?");

		assertReportedExactly(answer.getCautionLedOverWithholding(),
			findingNumber(recorder.prompt, "Valsartan", "allergy") + ":null");
	}

	/**
	 * A run of what the caution tail skips costs the search for the tail one pass, not the run's length squared: the
	 * tail opens with a lookbehind refusing a start inside such a run (ADR Decision 854). Twenty thousand dashes and no
	 * lead, beside a withholding Major about the drug asked, so the check reads the answer; a whole search over them, the
	 * pipeline already warm, took 34 to 40 ms with the lookbehind and 7.7 seconds without it, measured for that decision.
	 * Hyphens alone: that the lookbehind refuses the spaces and the other dashes the tail skips too is
	 * {@code CautionLeadTailParityTest.theLookbehindRefusesAStartAfterExactlyWhatTheTailSkips}'s, since a whole search over
	 * twenty thousand spaces takes over a second in the rest of the pipeline.
	 */
	@Test
	public void aLongRunOfDashesCostsTheLeadsSearchOnePass() throws IOException {
		StringBuilder dashes = new StringBuilder("Amlodipine is an option for her. ");
		for (int i = 0; i < 20000; i++) {
			dashes.append('-');
		}
		Recorder recorder = serviceAnswering(dashes.toString(), obs());
		ChartAnswer[] answer = new ChartAnswer[1];
		// Untimed, so the bound times the dashes and never the first search of a new JVM, which loads every class
		// the pipeline uses and alone took over two seconds on an emulated Java 11.
		serviceAnswering("Amlodipine is an option for her.", obs()).service.search(patient, AMLODIPINE_QUESTION);

		assertTimeout(Duration.ofSeconds(2), () -> {
			answer[0] = recorder.service.search(patient, AMLODIPINE_QUESTION);
		}, "a run of dashes is searched once, not once per dash");
		assertAChip(answer[0], "Amlodipine", "rifamp", "Major");
		assertReported(answer[0].getCautionLedOverWithholding());
	}

	@Test
	public void aQuestionListingNothingIsNotCompleted() throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give Amlodipine?");

		assertReported(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Amlodipine", "rifamp"));
		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine"), answer.getAnswer(),
				"the question listed nothing, so no list sentence is stated; the Major against her own order is");
	}

	/** A listed drug an active order of hers resolves to is on her chart, and is not named. */
	@Test
	public void aListedDrugSheHoldsAnActiveOrderForIsNotNamed() throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs());
		ChartAnswer answer = recorder.service.search(patient,
				"The patient is currently on Rifampicin, Nevirapine, Stavudine, is it safe to give Amlodipine?");

		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine")
				+ " The chart holds no active order for Nevirapine or Stavudine.", answer.getAnswer());
	}

	/**
	 * A listed drug a drug-order record of the chart names — here one no longer in force, which is issue
	 * #472's referent — is not named as one the chart holds no order for.
	 */
	@Test
	public void aListedDrugADrugOrderRecordNamesIsNotNamed() throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs(),
			DrugReferenceChartTestSupport.drugOrderRecord(2, "Stavudine 30mg", Boolean.FALSE, null));
		ChartAnswer answer = recorder.service.search(patient, AMLODIPINE_QUESTION);

		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine")
				+ " The chart holds no active order for Lamivudine or Nevirapine.", answer.getAnswer());
	}

	/**
	 * The record and stamp that keep Stavudine out of the sentence above, filed as an obs: a record that is not
	 * one of the patient's drug orders is none, however it is stamped (ADR Decision 834), so Stavudine is named
	 * with the rest.
	 */
	@Test
	public void aListedDrugOnlyARecordThatIsNotADrugOrderNamesIsNamed() throws IOException {
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs(), DrugReferenceChartTestSupport.filedAsObs(
			DrugReferenceChartTestSupport.drugOrderRecord(2, "Stavudine 30mg", Boolean.FALSE, null)));
		ChartAnswer answer = recorder.service.search(patient, AMLODIPINE_QUESTION);

		assertEquals(AMLODIPINE_CAUTION_LEAD + ownOrderMajor(recorder.prompt, answer, "Amlodipine") + NONE_OF_THE_LIST,
				answer.getAnswer());
	}

	/**
	 * A list question whose drugs raise no finding and inject no record still gets the sentence: the
	 * injector rebuilds the chart to carry it rather than returning the chart it was handed. Patient 6
	 * holds no active order, and every pair among these three drugs is rated Unknown, below the floor.
	 */
	@Test
	public void aListQuestionThatResolvesNothingElseIsStillHeldToTheChart() throws IOException {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_REFERENCE_INJECT_FROM_QUERY, "false");
		String answer = "Stavudine can be given.";
		Recorder recorder = serviceAnswering(answer, obs());
		ChartAnswer completed = recorder.service.search(Context.getPatientService().getPatient(6),
				"The patient is currently on Lamivudine, Nevirapine, is it safe to give Stavudine?");

		assertTrue(!recorder.prompt.contains(DrugReferenceInjector.FINDING_PREFIX),
				"precondition: the prompt carries no finding, prompt was:\n" + recorder.prompt);
		assertEquals(answer + " The chart holds no active order for Lamivudine or Nevirapine.",
				completed.getAnswer());
	}

	/**
	 * An active order the reference data cannot resolve may be a listed drug under a name the data lacks,
	 * so nothing is stated. The standard excerpt carries lisinopril, metformin and fluconazole and no
	 * rifampicin, so patient 7's rifampicin order resolves to nothing; patient 6, holding no order, is
	 * the control.
	 */
	@Test
	public void anActiveOrderTheDataCannotResolveStatesNothing() {
		String question = "The patient is currently on Lisinopril, Metformin, is it safe to give Fluconazole?";
		String answer = "Fluconazole can be given.";
		DrugReferenceService excerpt = DrugReferenceTestSupport.ddinterServiceWithGroups();

		assertEquals(answer + " The chart holds no active order for Lisinopril or Metformin.",
				serviceAnswering(excerpt, answer, obs()).service.search(Context.getPatientService().getPatient(6),
						question).getAnswer(), "control: with every order resolved the sentence is stated");
		assertEquals(answer, serviceAnswering(excerpt, answer, obs()).service.search(patient, question).getAnswer(),
				"her rifampicin order resolves to nothing, so the module cannot say she is on none of them");
	}

	/** Where the module wrote the answer there is no model lead to read, and the key states no measurement. */
	@Test
	public void anAnswerTheModuleWroteStatesNoMeasurement() throws IOException {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
		ChartAnswer answer = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs()).service.search(patient,
				"Is it safe to give Amlodipine?");

		assertTrue(answer.isAnsweredByTheModule(), "precondition: the module answered from its findings");
		assertNull(answer.getCautionLedOverWithholding());
	}

	/**
	 * {@code want}, each {@code "citation:rating"}, is exactly what the key reports, in any order — for a case
	 * whose findings are not all rated Major, which {@link #assertReported} assumes.
	 */
	private static void assertReportedExactly(List<CautionLedOverWithholding> reported, String... want) {
		assertNotNull(reported, "the check ran, so it states a measurement");
		List<String> got = new ArrayList<String>();
		for (CautionLedOverWithholding finding : reported) {
			got.add(finding.getCitation() + ":" + finding.getRating());
		}
		List<String> expected = new ArrayList<String>();
		Collections.addAll(expected, want);
		Collections.sort(expected);
		Collections.sort(got);
		assertEquals(expected, got, "exactly these withholding findings about the drug the lead gives, each with "
				+ "the rating its record states, and nothing else");
	}

	/**
	 * A CONTRAINDICATION withholds without a rating — its clause is withholding-class and never asks
	 * {@code licensesWithholding} — and it is reported beside a caution lead on its drug as the interaction
	 * is. Her recorded allergy to amlodipine itself, recorded as free text; her rifampicin order's Major is
	 * the finding the other cases report. The key's population is the finding the record ENDS in, so a stamp
	 * re-derived from an interaction's rating would read this record as nothing.
	 */
	@Test
	public void aContraindicationBesideACautionLeadOnItsDrugIsReported() throws IOException {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Amlodipine");
		Recorder recorder = serviceAnswering(AMLODIPINE_CAUTION_LEAD, obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give Amlodipine?");

		int allergy = findingNumber(recorder.prompt, "Amlodipine", "allergy");
		int rifampicin = findingNumber(recorder.prompt, "Amlodipine", "rifamp");
		assertReportedExactly(answer.getCautionLedOverWithholding(), allergy + ":null",
				rifampicin + ":Major");
	}

	/**
	 * A FOLDED finding withholds on a rating that says otherwise — methylphenidate's DDInter row against her
	 * modafinil order is rated Minor, and the drug-in-play arm folds the two drugs' shared {@code N06BA}
	 * class onto it ({@code SafetyWarning.carriesUnratedRelationship}) — so it is reported, with the Minor its
	 * record states. A stamp read off the rating would report nothing here.
	 */
	@Test
	public void aFoldedFindingWithholdingOnAMinorRatingIsReported() throws IOException {
		executeDataSet("AnswerFromFindingsModafinilOrderTestData.xml");
		String lead = "Methylphenidate can be given, with one caution: modafinil may interact with it.";
		Recorder recorder = serviceAnswering(DrugReferenceTestSupport.ddiFixtureService(
				"chartsearchai-test/ddi-folded-minor-class-pair-every-order-resolved.json"), lead, obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give methylphenidate?");

		int folded = findingNumber(recorder.prompt, "Methylphenidate", "modafinil");
		assertTrue(recorder.prompt.contains("N06BA"), "precondition: the class sentence is folded onto the Minor "
				+ "row, prompt was:\n" + recorder.prompt);
		assertReportedExactly(answer.getCautionLedOverWithholding(), folded + ":Minor");
	}

	/**
	 * An unrated AUTHORED rule withholds (an unrated rule is not a low-rated one) and is reported with no
	 * rating: paracetamol's curated rule against her warfarin order carries no severity.
	 */
	@Test
	public void anUnratedAuthoredRuleIsReportedWithNoRating() throws IOException {
		executeDataSet("AnswerFromFindingsWarfarinOrderTestData.xml");
		String lead = "Paracetamol can be given, with one caution: it may potentiate warfarin.";
		Recorder recorder = serviceAnswering(DrugReferenceTestSupport.curatedFixtureService(
				"chartsearchai-test/drug-reference-answer-from-findings-unrated-rule.json"), lead, obs());
		ChartAnswer answer = recorder.service.search(patient, "Can I give her paracetamol?");

		assertReportedExactly(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Paracetamol", "warfarin") + ":null");
	}

	/**
	 * A question-pair finding is about BOTH drugs of its pair, so it is reported whichever of the two the
	 * lead gives. The arm names the drug the question proposes as the finding's subject (ADR Decision 133)
	 * and the other as its partner, so reading the subject alone would make the report depend on which drug
	 * the question happened to list. Patient 6 holds no active order, so the Major pair is the question's
	 * own and no order-driven arm takes it.
	 */
	@Test
	public void aQuestionPairMajorIsReportedWhicheverOfItsTwoDrugsTheLeadGives() throws IOException {
		Patient noOrders = Context.getPatientService().getPatient(6);
		for (String[] cell : new String[][] {
				{ "The patient is currently on Rifampicin, is it safe to give Amlodipine?", "Amlodipine",
						"Amlodipine", "rifampicin (rifampin)" },
				{ "The patient is currently on Amlodipine, is it safe to give Rifampicin?", "Rifampicin",
						"Rifampicin (rifampin)", "amlodipine" },
				{ "The patient is currently on Amlodipine, is it safe to give Rifampicin?", "Amlodipine",
						"Rifampicin (rifampin)", "amlodipine" } }) {
			String lead = cell[1] + " can be given, with one caution: it may interact with the other drug.";
			Recorder recorder = serviceAnswering(lead, obs());
			ChartAnswer answer = recorder.service.search(noOrders, cell[0]);

			assertReported(answer.getCautionLedOverWithholding(),
					findingNumber(recorder.prompt, cell[2], cell[3] + ", also named in the question"));
		}
	}

	/**
	 * A question-pair finding between a drug the question LISTS and the one it PROPOSES names the proposed
	 * drug as its subject, so the clause's "withhold it" names the drug the clinician asked about. Named by
	 * the dataset's order instead, the Major rifampicin/nevirapine finding read "Nevirapine interacts with
	 * Rifampicin … This finding is a reason to withhold it." on a question saying she is on nevirapine, and
	 * the live answer gave rifampicin no verdict and said nevirapine's order had ended, which no record said.
	 */
	@Test
	public void aQuestionPairFindingNamesTheDrugTheQuestionProposesAsItsSubject() throws IOException {
		Patient noOrders = Context.getPatientService().getPatient(6);
		for (String[] cell : new String[][] {
				{ "The patient is currently on Lamivudine, Nevirapine, Stavudine, is it safe to give Rifampicin?",
						"Rifampicin (rifampin)", "nevirapine" },
				{ "The patient is currently on Rifampicin, is it safe to give Nevirapine?", "Nevirapine",
						"rifampicin (rifampin)" },
				// The drug-first proposal shapes (ADR Decision 134).
				{ "Patient takes Lamivudine, Nevirapine, Stavudine. Is Rifampicin safe to add?",
						"Rifampicin (rifampin)", "nevirapine" },
				{ "The patient is currently on Lamivudine, Nevirapine, Stavudine, can rifampicin be started?",
						"Rifampicin (rifampin)", "nevirapine" } }) {
			Recorder recorder = serviceAnswering("No.", obs());
			ChartAnswer answer = recorder.service.search(noOrders, cell[0]);

			findingNumber(recorder.prompt, cell[1], cell[2] + ", also named in the question");
			assertTrue(chip(answer, cell[1], cell[2] + ", also named in the question", "Major").getDetail()
					.startsWith(cell[1] + " interacts with "), cell[0]);
		}
	}

	/**
	 * Where the listed drug is one her chart holds only as an ended order, the finding keeps it as its subject
	 * and states issue #472's ended-order clause about it — a reason against giving it should it be proposed
	 * again — rather than naming the proposed drug and a reason to withhold that one on the strength of an
	 * order that has ended.
	 */
	@Test
	public void aQuestionPairFindingWhoseListedDrugHasEndedKeepsItsEndedOrderReading() throws IOException {
		// Both directions of the dataset's order: nevirapine is listed first there, rifampicin second.
		for (String[] cell : new String[][] {
				{ "Nevirapine 200mg", "The patient is currently on Lamivudine, Nevirapine, Stavudine, is it safe to "
						+ "give Rifampicin?", "Nevirapine", "rifampicin (rifampin)" },
				{ "Rifampicin 600mg", "The patient is currently on Rifampicin, is it safe to give Nevirapine?",
						"Rifampicin (rifampin)", "nevirapine" } }) {
			Recorder recorder = serviceAnswering("No.", obs(),
					DrugReferenceChartTestSupport.drugOrderRecord(2, cell[0], Boolean.FALSE, null));
			recorder.service.search(Context.getPatientService().getPatient(6), cell[1]);

			findingNumber(recorder.prompt, cell[2], cell[3] + ", also named in the question",
					DrugReferenceInjector.STRENGTH_WITHHOLD_ENDED_ORDER);
		}
	}

	/**
	 * Issue #577: where the question says a listed drug was stopped and her chart holds no order for it, the
	 * module states the question-pair finding after the model's answer, under the drug that was stopped (in either
	 * direction of the dataset's order), rather than handing it to the model, which refused the drug proposed on its
	 * account.
	 */
	@Test
	public void aQuestionPairFindingWhoseListedDrugTheQuestionSaysWasStoppedTakesItsQuestionStoppedReading()
			throws IOException {
		for (String[] cell : new String[][] {
				{ "The patient was on Nevirapine but it was stopped, is it safe to give Rifampicin?",
						"Nevirapine", "Rifampicin (rifampin)" },
				{ "The patient was on Rifampicin but it was stopped, is it safe to give Nevirapine?",
						"Rifampicin (rifampin)", "Nevirapine" } }) {
			Recorder recorder = serviceAnswering("No.", obs());
			ChartAnswer answer = recorder.service.search(Context.getPatientService().getPatient(6), cell[0]);

			assertFalse(recorder.prompt.contains("also named in the question"),
					"the model is not handed the finding: " + recorder.prompt);
			assertFalse(recorder.prompt.contains("which the question says was stopped"), recorder.prompt);
			String finding = cell[2] + " interacts with " + cell[1] + ", also named in the question";
			assertTrue(chip(answer, cell[2], cell[1].toLowerCase() + ", also named in the question", "Major").getDetail()
					.startsWith(finding), "the finding is still published: " + finding);
			assertTrue(answer.getAnswer().startsWith("No. "), answer.getAnswer());
			assertTrue(answer.getAnswer().contains(" The question says " + cell[1] + " was stopped. This module's "
					+ "drug-safety check found what follows, which applies only if it is restarted: "),
					answer.getAnswer());
			assertTrue(answer.getAnswer().contains(finding + " — Major."), answer.getAnswer());
		}
	}

	/** Issue #577: the answer a streaming client is handed first states the stopped drug's finding too, as the final one. */
	@Test
	public void searchStreaming_statesTheStoppedDrugsFindingOnTheEarlyDoneAndTheFinalAnswer() throws IOException {
		final List<ChartAnswer> early = new ArrayList<ChartAnswer>();
		ChartAnswer answer = serviceAnswering("The answer.", obs()).service.searchStreaming(
				Context.getPatientService().getPatient(6),
				"The patient was on Nevirapine but it was stopped, is it safe to give Rifampicin?", token -> { },
				reasoning -> { }, citations -> { }, early::add);

		assertEquals(1, early.size(), "precondition: the early done fired");
		assertTrue(answer.getAnswer().contains("which applies only if it is restarted: "), answer.getAnswer());
		assertEquals(answer.getAnswer(), early.get(0).getAnswer());
	}

	/**
	 * Issue #577: where her chart holds an ended order for the drug AND the question says it was stopped, the
	 * chart's ended-order referent takes precedence over the question-stopped referent.
	 */
	@Test
	public void aQuestionPairFindingPrefersChartEndedOrderOverQuestionStopped() throws IOException {
		Recorder recorder = serviceAnswering("No.", obs(),
				DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", Boolean.FALSE, null));
		recorder.service.search(Context.getPatientService().getPatient(6),
				"The patient was on Nevirapine but it was stopped, is it safe to give Rifampicin?");

		findingNumber(recorder.prompt, "Nevirapine", "rifampicin (rifampin), also named in the question",
				DrugReferenceInjector.STRENGTH_WITHHOLD_ENDED_ORDER);
	}

	/**
	 * Issue #577: an order record the module cannot call ended may be an order she is on, so the question's word that
	 * the drug was stopped does not stand against it, and the finding keeps its proposal reading.
	 */
	@Test
	public void aStopTheChartMayContradictIsNotTakenAtTheQuestionsWord() throws IOException {
		Recorder recorder = serviceAnswering("No.", obs(),
				DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", null, null));
		recorder.service.search(Context.getPatientService().getPatient(6),
				"The patient was on Nevirapine but it was stopped, is it safe to give Rifampicin?");

		findingNumber(recorder.prompt, "Rifampicin (rifampin)", "nevirapine, also named in the question",
				DrugReferenceInjector.STRENGTH_WITHHOLD);
	}

	/** Where the question proposes both drugs, or neither, the dataset's order still breaks the tie. */
	@Test
	public void aQuestionPairFindingProposingBothDrugsKeepsTheDatasetsOrder() throws IOException {
		Recorder recorder = serviceAnswering("No.", obs());
		ChartAnswer answer = recorder.service.search(Context.getPatientService().getPatient(6),
				"Can rifampicin and nevirapine be given together?");

		findingNumber(recorder.prompt, "Nevirapine", "rifampicin (rifampin), also named in the question");
		chip(answer, "Nevirapine", "rifampicin (rifampin), also named in the question", "Major");
	}

	/**
	 * A contraindication about a medication she ALREADY TAKES states the current-medication clause — a
	 * reason to change it rather than to withhold it — and is reported beside a caution lead on its drug as
	 * the proposal clause is: README and ADR Decision 119 promise the key covers it. Her recorded allergy to
	 * aspirin, recorded as free text, against her aspirin order 111; the question asks about her current
	 * medications, which puts the order-driven arm's chip in subject matter.
	 */
	@Test
	public void aContraindicationAboutAMedicationSheAlreadyTakesBesideACautionLeadOnItIsReported()
			throws IOException {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Aspirin");
		String lead = "Aspirin can be given, with one caution: it may interact with her other medications.";
		Recorder recorder = serviceAnswering(lead, obs());
		ChartAnswer answer = recorder.service.search(patient,
				"Are there any drug interactions with her current medications?");

		assertReportedExactly(answer.getCautionLedOverWithholding(), findingNumber(recorder.prompt,
				"Acetylsalicylic acid (aspirin)", "allergy", DrugReferenceInjector.STRENGTH_CHANGE_CURRENT_MEDICATION)
				+ ":null");
	}

	/**
	 * A finding about a drug the chart holds only as an ENDED order states the ended-order clause (issue
	 * #472) and is reported beside a caution lead on its drug as the proposal clause is. The question lists
	 * amlodipine as current and proposes nothing, and the chart carries an amlodipine order no longer in
	 * force, so amlodipine × her rifampicin order is about an ended order.
	 */
	@Test
	public void aWithholdingFindingAboutAnEndedOrderBesideACautionLeadOnItsDrugIsReported() throws IOException {
		String lead = "Amlodipine can be given, with one caution: it may interact with rifampicin.";
		Recorder recorder = serviceAnswering(lead, obs(),
			DrugReferenceChartTestSupport.drugOrderRecord(2, "Amlodipine 5mg", Boolean.FALSE, null));
		ChartAnswer answer = recorder.service.search(patient,
				"Her current medications are rifampicin and amlodipine. Any interactions?");

		assertReported(answer.getCautionLedOverWithholding(), findingNumber(recorder.prompt, "Amlodipine", "rifamp",
				DrugReferenceInjector.STRENGTH_WITHHOLD_ENDED_ORDER));
	}

	/**
	 * The drug-in-play arm's DUPLICATE-THERAPY finding (issue #477) is about the drug in play, states the
	 * withholding class, and is reported beside a caution lead on that drug as the arm's rule chips are. Two
	 * of her active orders carry rifampicin ({@code ListedMedicationsSecondRifampicinOrderTestData.xml}), so
	 * a question proposing rifampicin raises it — and, rifampicin being hers, in the current-medication
	 * column the arm states for every finding about it (issue #402, ADR Decision 123). It is unrated, so its
	 * record states no rating.
	 */
	@Test
	public void aDuplicateTherapyFindingAboutTheDrugInPlayBesideACautionLeadOnItIsReported() throws IOException {
		executeDataSet("ListedMedicationsSecondRifampicinOrderTestData.xml");
		String lead = "Rifampicin can be given, with one caution: monitor liver function.";
		Recorder recorder = serviceAnswering(lead, obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give Rifampicin?");

		assertReportedExactly(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Rifampicin (rifampin)", "possible duplicate therapy",
					DrugReferenceInjector.STRENGTH_CHANGE_CURRENT_MEDICATION) + ":null");
	}

	/**
	 * The finding that two of her orders share substances (issue #477) is about EVERY substance it names,
	 * and states the current-medication clause, so it is reported beside a caution lead on any of them. Her
	 * two {@code Lamivudine / stavudine} orders ({@code ListedMedicationsLamivudineStavudineOrdersTestData.xml})
	 * share lamivudine and stavudine; the question names lamivudine alone, so the finding is stated, and the
	 * lead gives stavudine, which no other finding is about.
	 */
	@Test
	public void aFindingThatHerOrdersShareASubstanceIsReportedBesideACautionLeadOnAnyOfItsSubstances()
			throws IOException {
		executeDataSet("ListedMedicationsLamivudineStavudineOrdersTestData.xml");
		String lead = "Stavudine can be given, with one caution: monitor for peripheral neuropathy.";
		Recorder recorder = serviceAnswering(lead, obs());
		ChartAnswer answer = recorder.service.search(patient, "Is it safe to give Lamivudine?");

		assertReportedExactly(answer.getCautionLedOverWithholding(),
				findingNumber(recorder.prompt, "Lamivudine and Stavudine", "possible duplicate therapy",
					DrugReferenceInjector.STRENGTH_CHANGE_CURRENT_MEDICATION) + ":null");
	}

	/** A recorder standing in for the model: answers {@code answer} and keeps the prompt's records. */
	/** {@code answer} with each {@code {finding:Drug}} replaced by the number the prompt gave the one finding
	 *  about {@code Drug}, so a scripted answer can cite a record whose number the injector assigns. */
	private static String withFindingNumbers(String answer, String prompt) {
		Matcher placeholder = Pattern.compile("\\{finding:([^}]+)\\}").matcher(answer);
		StringBuffer out = new StringBuffer();
		while (placeholder.find()) {
			Matcher line = Pattern.compile("(?m)^\\[(\\d+)\\] " + Pattern.quote(DrugReferenceInjector.FINDING_PREFIX
					+ placeholder.group(1) + ": ")).matcher(prompt);
			assertTrue(line.find(), "precondition: the prompt carries a finding about " + placeholder.group(1));
			placeholder.appendReplacement(out, line.group(1));
		}
		placeholder.appendTail(out);
		return out.toString();
	}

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
			return new LlmResponse(withFindingNumbers(answer, numberedRecords), Collections.singletonList(Integer.valueOf(1)));
		}

		@Override
		public LlmResponse searchStreaming(String numberedRecords, List<Integer> focusIndices,
				String question, Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
				String cacheScope, String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			tokenConsumer.accept(withFindingNumbers(answer, numberedRecords));
			return search(numberedRecords, focusIndices, question, cacheScope, cacheSeedRecords, enumerateFindings, referenceRecords,
					drugsAlreadyOrdered);
		}
	}

	/**
	 * A model's answer that leaves out a finding about the drug proposed against one of her own orders has it stated
	 * after it (ADR Decision 147): fluconazole against her rifampicin, rated Major, in the finding's own first
	 * sentence, citing no marker — and neither the finding about the listed nevirapine against her
	 * rifampicin nor the one relating fluconazole to the listed nevirapine, which her chart does not hold.
	 */
	@Test
	public void aFindingAboutTheDrugProposedAgainstHerOwnOrderIsStatedWhereTheAnswerLeftItOut() throws IOException {
		Recorder recorder = serviceAnswering("Fluconazole can be given, with one caution.", obs());
		ChartAnswer answer = recorder.service.search(patient, FLUCONAZOLE_QUESTION);

		int own = findingNumber(recorder.prompt, "Fluconazole", "rifamp");
		RecordReference rifampicin = referenceTo(answer, Context.getOrderService().getOrder(9515).getUuid());
		assertEquals("Fluconazole can be given, with one caution. Not stated above, against this patient's own orders: "
				+ "Fluconazole interacts with active order Rifampicin (rifampin) — Major [" + own + "] ["
				+ rifampicin.getIndex() + "]." + NONE_OF_THE_LIST, answer.getAnswer(),
				"the statement cites the finding and the record her order is (ADR Decision 170)");
		assertTheModuleAttached(answer, own, Collections.<Integer> emptyList());
		assertTheModuleAttached(answer, rifampicin.getIndex(), Collections.singletonList(Integer.valueOf(own)));
		assertEquals(Collections.singletonList(Integer.valueOf(own)), answer.getFindingsStatedByTheModule(),
				"the response names the finding the module's sentence states, so a client can join its chip to it");
	}

	/**
	 * A question whether two drugs can be given together proposes both (ADR Decision 169), so a model's answer that
	 * leaves out a finding about either against one of her own orders has it stated after it, as a one-drug proposal
	 * does — fluconazole and amlodipine each against her rifampicin — and never the finding relating the two drugs
	 * the question names, which is about no order of hers.
	 */
	@Test
	public void aQuestionWhetherTwoDrugsCanBeGivenTogetherStatesTheirFindingsAgainstHerOwnOrders() throws IOException {
		String question = "Can fluconazole and amlodipine be given together?";
		Recorder recorder = serviceAnswering("Fluconazole and amlodipine can be given together, with cautions.", obs());
		ChartAnswer answer = recorder.service.search(patient, question);

		int fluconazole = findingNumber(recorder.prompt, "Fluconazole", "rifamp");
		int amlodipine = findingNumber(recorder.prompt, "Amlodipine", "rifamp");
		int aspirin = findingNumber(recorder.prompt, "Amlodipine", "aspirin", DrugReferenceInjector.STRENGTH_CAUTION);
		int rifampicinOrder = referenceTo(answer, Context.getOrderService().getOrder(9515).getUuid()).getIndex();
		int aspirinOrder = referenceTo(answer, Context.getOrderService().getOrder(111).getUuid()).getIndex();
		assertEquals("Fluconazole and amlodipine can be given together, with cautions. Not stated above, against this "
				+ "patient's own orders: Fluconazole interacts with active order Rifampicin (rifampin) — Major ["
				+ fluconazole + "] [" + rifampicinOrder + "]. Amlodipine interacts with active order Rifampicin (rifampin) "
				+ "— Major [" + amlodipine + "] [" + rifampicinOrder + "]. Amlodipine interacts with active order "
				+ "Acetylsalicylic acid (aspirin) — Moderate [" + aspirin + "] [" + aspirinOrder + "].", answer.getAnswer(),
				"each drug against her orders, citing the finding and her order, and never the finding relating the two "
						+ "drugs the question names");
		assertTheModuleAttached(answer, rifampicinOrder, Arrays.asList(Integer.valueOf(fluconazole),
				Integer.valueOf(amlodipine)));
		assertTheModuleAttached(answer, aspirinOrder, Collections.singletonList(Integer.valueOf(aspirin)));
		assertEquals(Arrays.asList(Integer.valueOf(fluconazole), Integer.valueOf(amlodipine), Integer.valueOf(aspirin)),
				answer.getFindingsStatedByTheModule(), "the response names the findings the sentence states");
	}

	/**
	 * Which phrasings ask whether two drugs may be given together (ADR Decision 169), through the whole pipeline: each
	 * admitted one has her own orders' findings stated after the model's answer, and each refused one — asking whether
	 * they interact, whether to avoid or stop them, whether she has taken them, or naming no verb of giving — has
	 * nothing stated, the grammar being closed.
	 */
	@Test
	public void theTogetherGrammarAdmitsQuestionsOfGivingBothAndNothingElse() throws IOException {
		String modelAnswer = "Fluconazole and amlodipine can be given together, with cautions.";
		for (String admitted : new String[] { "Can fluconazole and amlodipine be given together?",
				"Is it safe to give her fluconazole and amlodipine?", "Can I give her fluconazole with amlodipine?",
				"Can she take fluconazole and amlodipine together?", "Are fluconazole and amlodipine safe together?",
				"Can fluconazole be given with amlodipine?", "Is fluconazole safe with amlodipine?" }) {
			assertTrue(serviceAnswering(modelAnswer, obs()).service.search(patient, admitted).getAnswer().startsWith(
				modelAnswer + " Not stated above, against this patient's own orders: "), "admitted: " + admitted);
		}
		for (String refused : new String[] { "Does fluconazole interact with amlodipine?",
				"Should fluconazole and amlodipine be avoided together?", "Can fluconazole and amlodipine be stopped?",
				"Has she taken fluconazole and amlodipine?", "Are fluconazole and amlodipine?" }) {
			assertEquals(modelAnswer, serviceAnswering(modelAnswer, obs()).service.search(patient, refused).getAnswer(),
				"refused: " + refused);
		}
	}

	/**
	 * A question naming two drugs that does not ask whether to give them is not a proposal (ADR Decision 169): the
	 * grammar is closed, so "does it interact" keeps the answer as the model wrote it.
	 */
	@Test
	public void aQuestionWhetherTwoDrugsInteractIsNotAProposalOfEither() throws IOException {
		String modelAnswer = "Fluconazole and amlodipine interact, a Moderate interaction.";
		ChartAnswer answer = serviceAnswering(modelAnswer, obs()).service.search(patient,
				"Does fluconazole interact with amlodipine?");

		assertEquals(modelAnswer, answer.getAnswer(), "nothing is stated after an answer to a question proposing nothing");
		assertEquals(Collections.emptyList(), answer.getFindingsStatedByTheModule());
	}

	/** The one reference the answer carries to the record of the order {@code orderUuid}. */
	private static RecordReference referenceTo(ChartAnswer answer, String orderUuid) {
		List<RecordReference> found = new ArrayList<RecordReference>();
		for (RecordReference reference : answer.getReferences()) {
			if (orderUuid.equals(reference.getResourceUuid())) {
				found.add(reference);
			}
		}
		assertEquals(1, found.size(), "precondition: one reference to the order's record");
		return found.get(0);
	}

	/**
	 * The reference at {@code index} is the MODULE's, attached for {@code findings} (ADR Decision 170): the statement
	 * cited it, and the model did not.
	 */
	private static void assertTheModuleAttached(ChartAnswer answer, int index, List<Integer> findings) {
		for (RecordReference reference : answer.getReferences()) {
			if (reference.getIndex() == index) {
				assertTrue(reference.isAttachedByTheModule(), "[" + index + "] is the module's citation");
				assertEquals(findings, reference.getAttachedFor(), "[" + index + "] attached for its findings");
				return;
			}
		}
		throw new AssertionError("[" + index + "] is among the references the answer cites");
	}

	/** An answer citing that finding has nothing stated after it (ADR Decision 147). */
	@Test
	public void aFindingTheAnswerCitesIsNotStatedAgain() throws IOException {
		Recorder probe = serviceAnswering("x", obs());
		probe.service.search(patient, FLUCONAZOLE_QUESTION);
		int own = findingNumber(probe.prompt, "Fluconazole", "rifamp");
		String modelAnswer = "Fluconazole should not be given with her rifampicin, a Major interaction [" + own + "].";

		ChartAnswer answer = serviceAnswering(modelAnswer, obs()).service.search(patient, FLUCONAZOLE_QUESTION);

		assertEquals(modelAnswer + NONE_OF_THE_LIST, answer.getAnswer());
		assertEquals(Collections.emptyList(), answer.getFindingsStatedByTheModule(),
				"a measurement of none: the answer cited the finding, so the module stated nothing");
	}

	/**
	 * A proposal question's response publishes no chip about a drug it merely lists that her chart does not hold (ADR
	 * Decision 148): nevirapine against her rifampicin order is a fact about a drug the question says
	 * she takes, not about whether fluconazole may be given. The fluconazole chips — against her own rifampicin, and
	 * the pair with the listed nevirapine, whose subject is fluconazole — stay.
	 */
	@Test
	public void aProposalQuestionPublishesNoChipAboutADrugItOnlyLists() throws IOException {
		ChartAnswer answer = serviceAnswering("Fluconazole can be given, with one caution.", obs()).service.search(
				patient, FLUCONAZOLE_QUESTION);

		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			assertFalse(chip.isAboutADrugOtherThanTheOneProposed() && !chip.isAboutAnotherOfHerMedications(),
					"no chip about a listed drug she is not on, was: " + chip);
			assertFalse("Nevirapine".equals(chip.getDrug()), "the listed nevirapine raises no chip, was: " + chip);
		}
		chip(answer, "Fluconazole", "rifamp", "Major");
		chip(answer, "Fluconazole", "nevirapine", "Moderate");
	}

	/**
	 * A question asking whether she has ever taken a drug publishes no interaction chip about giving it (ADR Decision
	 * 151): <em>"Has she ever taken fluconazole?"</em>, asked of Susan, published the warning that fluconazole
	 * interacts with her lidocaine, which is not what was asked. Here fluconazole relates to her rifampicin order
	 * Major, and a proposal of it publishes that chip.
	 */
	@Test
	public void aQuestionAskingWhetherSheHasTakenADrugPublishesNoInteractionChipAboutGivingIt() throws IOException {
		chip(serviceAnswering("No.", obs()).service.search(patient, "Can I give her fluconazole?"), "Fluconazole",
				"rifamp", "Major");

		for (String question : new String[] { "Has she ever taken fluconazole?", "Was she ever on fluconazole?",
				"Did the patient ever take fluconazole?", "Has fluconazole ever been prescribed for her?" }) {
			ChartAnswer answer = serviceAnswering("The records do not address fluconazole.", obs()).service.search(
					patient, question);
			for (SafetyWarning chip : answer.getSafetyWarnings()) {
				assertFalse(SafetyWarning.TYPE_INTERACTION.equals(chip.getType()) && "Fluconazole".equals(chip.getDrug()),
						question + " publishes no interaction chip about fluconazole, was: " + chip);
			}
		}
	}

	/** A question asking how a drug relates to her medications is not a history question, and keeps its chips (ADR
	 *  Decision 151). */
	@Test
	public void aQuestionAboutHowADrugInteractsKeepsItsChips() throws IOException {
		chip(serviceAnswering("It interacts with her rifampicin.", obs()).service.search(patient,
				"Does fluconazole interact with her medications?"), "Fluconazole", "rifamp", "Major");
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

	/** The rifampicin list question, verbatim from the live answer that invented an ended nevirapine order. */
	private static final String RIFAMPICIN_LIST_QUESTION = "The patient is currently on Lamivudine, Nevirapine, "
			+ "Stavudine, is it safe to give Rifampicin?";

	private static final String INVENTED_ENDED_ORDER = "Nevirapine's order is no longer in force, but it interacts "
			+ "with Rifampicin (rifampin) — Major. Coadministration with rifampin may substantially decrease the plasma "
			+ "concentrations of nevirapine [51].";

	/**
	 * An answer saying a drug's order is no longer in force, where no record the prompt carried marks an order of
	 * that drug as not in force, is reported (ADR Decision 135): the live answer to the rifampicin list question
	 * said nevirapine's order had ended, of a chart holding no nevirapine order at all, and every other check
	 * came back clean beside it.
	 */
	@Test
	public void anEndedOrderNoRecordStatesIsReportedByTheDrugItNames() throws IOException {
		ChartAnswer answer = serviceAnswering(INVENTED_ENDED_ORDER, obs()).service.search(
				Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertEquals(Collections.singletonList("Nevirapine"), answer.getUnsupportedEndedOrderClaims(),
				"the claim is about nevirapine, the drug named before it, and not the rifampicin after it");
	}

	/** The streaming path reports it on the early done, which is what a streaming client reads first, and the final. */
	@Test
	public void searchStreaming_reportsTheClaimOnTheEarlyDoneAndTheFinalAnswer() throws IOException {
		final List<ChartAnswer> early = new ArrayList<ChartAnswer>();
		ChartAnswer answer = serviceAnswering(INVENTED_ENDED_ORDER, obs()).service.searchStreaming(
				Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION, token -> { }, reasoning -> { },
				citations -> { }, early::add);

		assertEquals(1, early.size(), "precondition: the early done fired");
		assertEquals(Collections.singletonList("Nevirapine"), answer.getUnsupportedEndedOrderClaims());
		assertEquals(Collections.singletonList("Nevirapine"), early.get(0).getUnsupportedEndedOrderClaims());
	}

	/** An order a record marks as not in force supports the claim, so nothing is reported. */
	@Test
	public void anEndedOrderARecordStatesIsNotReported() throws IOException {
		ChartAnswer answer = serviceAnswering(INVENTED_ENDED_ORDER, obs(),
				DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", Boolean.FALSE, null)).service.search(
						Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertEquals(Collections.emptyList(), answer.getUnsupportedEndedOrderClaims());
	}

	/**
	 * The record and stamp that support the claim above, filed as an obs: a record that is not one of the
	 * patient's drug orders states no order ended, however it is stamped (ADR Decision 834), so the claim is
	 * reported.
	 */
	@Test
	public void anEndedOrderOnlyARecordThatIsNotADrugOrderStatesIsReported() throws IOException {
		ChartAnswer answer = serviceAnswering(INVENTED_ENDED_ORDER, obs(), DrugReferenceChartTestSupport.filedAsObs(
			DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", Boolean.FALSE, null))).service.search(
					Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertEquals(Collections.singletonList("Nevirapine"), answer.getUnsupportedEndedOrderClaims());
	}

	/** A record naming the drug whose order is IN FORCE, or whose state the module cannot say, supports nothing. */
	@Test
	public void aRecordThatDoesNotMarkTheOrderEndedDoesNotSupportTheClaim() throws IOException {
		for (Boolean active : new Boolean[] { Boolean.TRUE, null }) {
			ChartAnswer answer = serviceAnswering(INVENTED_ENDED_ORDER, obs(),
					DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", active, null)).service.search(
							Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

			assertEquals(Collections.singletonList("Nevirapine"), answer.getUnsupportedEndedOrderClaims(),
					"orderActive " + active);
		}
	}

	/** The claim's drug is the one named nearest before the phrase in its sentence, whichever order they come in. */
	@Test
	public void theClaimIsAboutTheDrugNamedNearestBeforeIt() throws IOException {
		ChartAnswer answer = serviceAnswering("No — Rifampicin interacts with Nevirapine, whose order is no longer in "
				+ "force [51].", obs()).service.search(Context.getPatientService().getPatient(6),
						RIFAMPICIN_LIST_QUESTION);

		assertEquals(Collections.singletonList("Nevirapine"), answer.getUnsupportedEndedOrderClaims());
	}

	/** An answer claiming no ended order reports none — a measurement of none, not an absent one. */
	@Test
	public void anAnswerClaimingNoEndedOrderReportsNone() throws IOException {
		ChartAnswer answer = serviceAnswering("No — Rifampicin should not be given [51].", obs()).service.search(
				Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertEquals(Collections.emptyList(), answer.getUnsupportedEndedOrderClaims());
	}

	/**
	 * The module's OWN ended-order sentence (ADR Decision 110), appended after the model's answer, is not the model's
	 * claim and is never read as one; the case where it is appended carries the record it states.
	 */
	@Test
	public void theModulesOwnEndedOrderSentenceIsNotReadAsAClaim() throws IOException {
		ChartAnswer answer = serviceAnswering("No — Rifampicin should not be given [51].", obs(),
				DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", Boolean.FALSE, null)).service.search(
						Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertTrue(answer.getAnswer().contains("no longer in force"),
				"precondition: the module appended its ended-order sentence, was: " + answer.getAnswer());
		assertEquals(Collections.emptyList(), answer.getUnsupportedEndedOrderClaims());
	}

	/** Rifampicin and melatonin verbatim from the shipped KB: their Minor pair ends "The clinical significance is
	 *  unknown." */
	private static final String QUALIFIER_SLICE = "chartsearchai-test/ddi-significance-qualifier.json";

	private ChartAnswer melatoninAnswer(String modelAnswer) throws IOException {
		return serviceAnswering(DrugReferenceTestSupport.ddiFixtureService(QUALIFIER_SLICE), modelAnswer, obs())
				.service.search(patient, "Can I give her melatonin?");
	}

	/**
	 * An answer citing a finding whose record says its clinical significance is unknown, and saying nothing of the
	 * kind itself, is reported by that citation (ADR Decision 136, issue #566 option 3): the finding about melatonin
	 * against her rifampicin order ends "The clinical significance is unknown.", which a caution lead drops.
	 */
	@Test
	public void aCitedFindingWhoseQualifierTheAnswerDropsIsReported() throws IOException {
		ChartAnswer answer = melatoninAnswer("Melatonin can be given, with one caution: it interacts with active "
				+ "order Rifampicin, a Minor problem [{finding:Melatonin}].");

		assertEquals(1, answer.getUnstatedSignificanceQualifiers().size(), "was: " + answer.getAnswer());
		assertTrue(answer.getAnswer().contains("[" + answer.getUnstatedSignificanceQualifiers().get(0) + "]"),
				"the entry is the citation the answer made");
	}

	/** An answer stating the qualifier, in the finding's words or its own, reports nothing. */
	@Test
	public void anAnswerStatingTheQualifierReportsNothing() throws IOException {
		for (String qualifier : new String[] { "The clinical significance is unknown.",
				"Its clinical significance is not known.", "The clinical significance of this has not been established.",
				"Its clinical significance remains unknown." }) {
			ChartAnswer answer = melatoninAnswer("Melatonin can be given, with one caution: it interacts with active "
					+ "order Rifampicin, a Minor problem [{finding:Melatonin}]. " + qualifier);

			assertEquals(Collections.emptyList(), answer.getUnstatedSignificanceQualifiers(), qualifier);
		}
	}

	/** A finding the answer does not cite is not the answer's to qualify. */
	@Test
	public void anUncitedFindingIsNotReported() throws IOException {
		ChartAnswer answer = melatoninAnswer("Melatonin can be given.");

		assertEquals(Collections.emptyList(), answer.getUnstatedSignificanceQualifiers());
	}

	/** A cited finding whose record carries no qualifier owes the answer none. */
	@Test
	public void aCitedFindingWithNoQualifierIsNotReported() throws IOException {
		Recorder recorder = serviceAnswering("No — Amlodipine should not be given: it interacts with active order "
				+ "Rifampicin, a Major problem [{finding:Amlodipine}].", obs());
		ChartAnswer answer = recorder.service.search(patient, "Can I give her amlodipine?");

		assertTrue(recorder.prompt.contains(DrugReferenceInjector.FINDING_PREFIX + "Amlodipine: "),
				"precondition: the prompt carries the finding");
		assertEquals(Collections.emptyList(), answer.getUnstatedSignificanceQualifiers());
	}

	/**
	 * The findings headed by the drug the question proposes say they are about it (ADR Decision 137): asked about
	 * fluconazole, those against her order and against the listed nevirapine. The chip about the listed nevirapine
	 * itself, which says the opposite, is no longer published (ADR Decision 148), and
	 * {@code .aProposalQuestionPublishesNoChipAboutADrugItOnlyLists} is what now pins that the validator marks it: a
	 * chip it stopped marking would be published, and that case would see it.
	 */
	@Test
	public void aChipAboutADrugOtherThanTheOneProposedSaysSo() throws IOException {
		ChartAnswer answer = serviceAnswering("Fluconazole can be given, with one caution.", obs()).service.search(
				patient, FLUCONAZOLE_QUESTION);

		assertFalse(chip(answer, "Fluconazole", "rifamp", "Major").isAboutADrugOtherThanTheOneProposed(),
				"fluconazole against her own order is about the drug asked about");
		assertFalse(chip(answer, "Fluconazole", "nevirapine", "Moderate").isAboutADrugOtherThanTheOneProposed(),
				"the question-pair finding headed by fluconazole is about the drug asked about");
	}

	/** A pair finding headed by an ended listed drug is still about the proposed drug, which is its partner. */
	@Test
	public void aPairFindingWhosePartnerIsProposedIsAboutTheProposedDrug() throws IOException {
		ChartAnswer answer = serviceAnswering("No.", obs(),
				DrugReferenceChartTestSupport.drugOrderRecord(2, "Nevirapine 200mg", Boolean.FALSE, null)).service.search(
						Context.getPatientService().getPatient(6), RIFAMPICIN_LIST_QUESTION);

		assertFalse(chip(answer, "Nevirapine", "rifampicin (rifampin), also named in the question", "Major")
				.isAboutADrugOtherThanTheOneProposed());
	}

	/** A question that proposes no drug has no drug for a chip to be other than, so no chip says so. */
	@Test
	public void aQuestionProposingNoDrugMarksNoChip() throws IOException {
		ChartAnswer answer = serviceAnswering("Nevirapine interacts with her rifampicin.", obs()).service.search(
				patient, "Does nevirapine interact with her medications?");

		assertFalse(answer.getSafetyWarnings().isEmpty(), "precondition: nevirapine against her rifampicin raises a chip");
		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			assertFalse(chip.isAboutADrugOtherThanTheOneProposed(), "was: " + chip);
		}
	}

	/**
	 * Each chip names the record number its own finding has in the prompt (ADR Decision 138), so a client can join a
	 * chip to the citation that states it even where several findings share one {@code <type>:<drug>} key: the two
	 * fluconazole findings, against her rifampicin order and against the listed nevirapine, share
	 * {@code interaction:Fluconazole} and are two records.
	 */
	@Test
	public void eachChipNamesTheRecordNumberOfItsOwnFinding() throws IOException {
		Recorder recorder = serviceAnswering("Fluconazole can be given, with one caution.", obs());
		ChartAnswer answer = recorder.service.search(patient, FLUCONAZOLE_QUESTION);

		int againstRifampicin = findingNumber(recorder.prompt, "Fluconazole", "rifamp");
		int againstNevirapine = findingNumber(recorder.prompt, "Fluconazole", "nevirapine",
				DrugReferenceInjector.STRENGTH_CAUTION);
		assertTrue(againstRifampicin != againstNevirapine, "precondition: two records");
		assertEquals(Integer.valueOf(againstRifampicin),
				DrugReferenceChartTestSupport.chipOf(answer, chip(answer, "Fluconazole", "rifamp", "Major")).getFindingCitation());
		assertEquals(Integer.valueOf(againstNevirapine),
				DrugReferenceChartTestSupport.chipOf(answer, chip(answer, "Fluconazole", "nevirapine", "Moderate")).getFindingCitation());
	}
}
