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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.api.impl.LlmProvider.LlmResponse;
import org.openmrs.module.chartsearchai.reference.AlreadyOrderedDrug;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceChartTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * A question the router's closed grammar finds no drug-safety reading in is read by the model, and a YES runs the
 * module's medication check (ADR Decision 489). On the public demo, "Any drugs that I should not give him?" ran no
 * check at all and the model answered "The records do not address any drug contraindications", beside two Major
 * interactions in his chart, while "What medications should he avoid?" ran one. The reading goes through the real
 * {@link LlmProvider#readMedicationSafetyQuestion}; only the engine underneath it is a stub answering YES or NO.
 */
public class LlmInferenceServiceModelReadQuestionContextTest extends BaseModuleContextSensitiveTest {

	/** Patient 7's warfarin order beside her aspirin order: a Major pair her screen relates. */
	private static final String WARFARIN_ORDER = "AnswerFromFindingsWarfarinOrderTestData.xml";

	/** The demo's own wording, which the router reads no drug-safety question in. */
	private static final String UNKNOWN_WORDING = "Any drugs that I should not give her?";

	private Patient patient;

	@BeforeEach
	public void setUp() throws Exception {
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
			"true");
		executeDataSet(WARFARIN_ORDER);
		patient = Context.getPatientService().getPatient(7);
	}

	@Test
	public void aWordingTheRouterDoesNotKnowIsCheckedWhereTheModelReadsItAsAskingAboutHerDrugs() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertEquals(1, provider.engine.readings, "the model was asked to read the question once");
		assertEquals(1, provider.engine.calls, "in one call, which names what the question asks (ADR Decision 607)");
		assertEquals(LlmProvider.MEDICATION_SAFETY_QUESTION_SYSTEM_PROMPT, provider.engine.readingPrompt);
		assertEquals("json_object", provider.engine.readingFormat.path("type").asText(),
			"a free JSON object, the format the reading was measured in: a schema enumerating the four answers was never "
					+ "answered OTHER (ADR Decision 607)");
		assertEquals(UNKNOWN_WORDING, provider.engine.readQuestion, "the model reads the question as typed");
		assertTrue(answer.isAnsweredByTheModule(), "the medication check answered it: " + answer.getAnswer());
		assertEquals(0, provider.answers, "no model answer was asked for");
		assertTrue(answer.getAnswer().contains(" interacts with active order "), "was: " + answer.getAnswer());
		assertFalse(answer.getSafetyWarnings().isEmpty(), "the check's findings are published");
	}

	/** Every wording that ran no screen on the demo's patient dd88589e, measured through the real injector on
	 *  2026-10-27 by the findings each put in the prompt. */
	@Test
	public void everyWordingThatRanNoCheckIsCheckedWhereTheModelReadsItAsOne() {
		for (String question : new String[] { "any drugs that i should not give her?",
				"Are there any drugs I should not give her?", "Any meds she can't take?",
				"Anything I should avoid giving this patient?", "Are any of her meds a bad combination?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertTrue(answer.isAnsweredByTheModule(), question + " was: " + answer.getAnswer());
			assertFalse(answer.getSafetyWarnings().isEmpty(), question);
		}
	}

	/** A question the model reads as asking which drugs not to give her is answered as the router's own such question,
	 *  which says first that the check lists no drug to avoid (ADR Decision 491). "What shouldn't I prescribe for this
	 *  patient?" was answered as a screen, with no such sentence. */
	@Test
	public void aQuestionReadAsAskingWhichDrugsToAvoidSaysTheCheckListsNone() {
		RecordingProvider provider = new RecordingProvider("AVOID");
		ChartAnswer answer = serviceWith(provider).search(patient, "What shouldn't I prescribe for this patient?");

		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertTrue(answer.getAnswer().split("\n")[0].endsWith("This check does not list other drugs to avoid."),
				"was: " + answer.getAnswer());
		assertTrue(answer.getAnswerSummary().endsWith("(this check does not list other drugs to avoid)."),
				"the sentence a client shows keeps it (ADR Decision 519): " + answer.getAnswerSummary());
		assertTrue(answer.getAnswer().contains(" interacts with active order "), "and states the findings: "
				+ answer.getAnswer());
	}

	/** The lead of the answer to a choice of drug asked of the module (ADR Decision 293). */
	private static final String CHOOSES_NO_DRUG = "This check does not choose a medication to give this patient, and states"
			+ " none as safe: it screens only the medications this patient is already taking.";

	/**
	 * A question the model reads as proposing a drug it does not name is answered as the router's own choice of drug, under
	 * the lead that the check chooses none (ADR Decision 605). On the demo replica "Can I give him any drug?" was read as
	 * asking about his medications and answered "No rated interactions; 3 possible duplicate therapies.", read as a yes.
	 */
	@Test
	public void aQuestionReadAsProposingADrugItDoesNotNameSaysTheCheckChoosesNone() {
		RecordingProvider provider = new RecordingProvider("GIVE");
		ChartAnswer answer = serviceWith(provider).search(patient, "Can I give her any drug?");

		assertEquals(1, provider.engine.readings, "the model read the question");
		assertEquals(1, provider.engine.calls, "in one call (ADR Decision 607)");
		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertEquals(CHOOSES_NO_DRUG, answer.getAnswer().split("\n")[0], "was: " + answer.getAnswer());
		assertTrue(answer.getAnswer().contains(" interacts with active order "), "and states the findings: "
				+ answer.getAnswer());
	}

	/**
	 * The same where the router's safety words alone admitted the screen: the model reads it, and a reading of a drug it does
	 * not name answers it as that choice (ADR Decisions 605, 607). "Is any drug safe for him?" was answered with the screen
	 * alone.
	 */
	@Test
	public void aScreenAdmittedByItsSafetyWordsAloneIsAnsweredAsAChoiceWhereTheModelReadsItSo() {
		RecordingProvider provider = new RecordingProvider("GIVE");
		ChartAnswer answer = serviceWith(provider).search(patient, "Is any drug safe for her?");

		assertEquals(1, provider.engine.readings, "the model read it");
		assertEquals(1, provider.engine.calls, "in one call (ADR Decision 607)");
		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertEquals(CHOOSES_NO_DRUG, answer.getAnswer().split("\n")[0], "was: " + answer.getAnswer());
	}

	/** And a no keeps the screen's own answer. */
	@Test
	public void aScreenAdmittedByItsSafetyWordsAloneKeepsItsAnswerWhereTheModelReadsNoDrugProposed() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, "Is any drug safe for her?");

		assertEquals(1, provider.engine.readings);
		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertFalse(answer.getAnswer().contains(CHOOSES_NO_DRUG), "was: " + answer.getAnswer());
	}

	/** A screen its grammar reads, not its safety words alone, is never read by the model (ADR Decision 605). */
	@Test
	public void aScreenItsGrammarReadsIsNotAskedWhetherItProposesADrug() {
		RecordingProvider provider = new RecordingProvider("GIVE");
		ChartAnswer answer = serviceWith(provider).search(patient, "Are her current medications safe to take together?");

		assertEquals(0, provider.engine.calls);
		assertFalse(answer.getAnswer().contains(CHOOSES_NO_DRUG), "was: " + answer.getAnswer());
	}

	/** And one it reads as asking about the drugs she takes keeps the screen's own lead. */
	@Test
	public void aQuestionReadAsAskingAboutHerDrugsKeepsTheScreensLead() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, "Are any of her meds a bad combination?");

		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertFalse(answer.getAnswer().contains("This check does not list other drugs to avoid."), "was: " + answer.getAnswer());
	}

	@Test
	public void theStreamingPathReadsTheQuestionTheSameWay() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).searchStreaming(patient, UNKNOWN_WORDING, token -> { });

		assertEquals(1, provider.engine.readings);
		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertEquals(0, provider.answers);
	}

	@Test
	public void aNoLeavesTheQuestionAsTheRouterReadIt() {
		RecordingProvider provider = new RecordingProvider("NO");
		ChartAnswer answer = serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertEquals(1, provider.engine.readings);
		assertEquals(1, provider.engine.calls, "and nothing after it (ADR Decision 607)");
		assertFalse(answer.isAnsweredByTheModule());
		assertEquals(1, provider.answers, "the model answered it, as before");
		assertTrue(answer.getSafetyWarnings().isEmpty(), "and no check ran: " + answer.getSafetyWarnings());
	}

	@Test
	public void anUnreadableReplyLeavesTheQuestionAsTheRouterReadIt() {
		RecordingProvider provider = new RecordingProvider("not json");
		ChartAnswer answer = serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertFalse(answer.isAnsweredByTheModule());
		assertEquals(1, provider.answers);
	}

	@Test
	public void aFailedEngineLeavesTheQuestionAsTheRouterReadIt() {
		RecordingProvider provider = new RecordingProvider(null);
		ChartAnswer answer = serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertFalse(answer.isAnsweredByTheModule());
		assertEquals(1, provider.answers);
	}

	@Test
	public void aQuestionTheRouterReadsAsACheckIsNotReadByTheModel() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, "Are her current medications safe to take together?");

		assertEquals(0, provider.engine.readings);
		assertTrue(answer.isAnsweredByTheModule());
	}

	/** A question whose screen ran is not read again, though the module does not compose its answer: the model is handed
	 *  the screen's findings, and a second reading would only swap its answer for the module's. */
	@Test
	public void aQuestionWhoseScreenRanIsNotReadByTheModel() {
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, "What drugs are dangerous for her?");

		assertEquals(0, provider.engine.readings);
		assertFalse(answer.isAnsweredByTheModule(), "precondition: the module did not compose it");
		assertTrue(provider.lastRecords.contains("interacts with active order"), "the screen's findings reached the model");
	}

	/**
	 * A food, a drink or her diet asked beside her medications asks nothing of her medications' own safety, so the model is
	 * not asked to read it and no screen is run, whatever it would answer (ADR Decision 492). On the 3.7.1 standalone the
	 * model read "Is orange juice ok with her meds?" and "Oranges: any interactions with her meds?" as YES, and the screen
	 * of her orders answered each.
	 */
	@Test
	public void aFoodOrDrinkAskedBesideHerMedicationsIsNotReadByTheModel() {
		for (String question : new String[] { "Is orange juice ok with her meds?", "Oranges: any interactions with her meds?",
				"Can she eat oranges with her ARVs?", "Is coffee bad for her meds?", "Can she have tea with her pills?",
				"Is her diet ok with her medicines?", "Should she avoid any foods?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * A food or an activity asked beside one of her drugs, which the injector reads as a question of how she takes that drug
	 * and nothing of its safety (ADR Decisions 464, 478), is not read again by the model (ADR Decision 500): on the 3.7.1
	 * standalone the model read "Can she eat oranges with her nevirapine?" and "Can she drive on nevirapine?" as YES, and
	 * the screen of her orders answered each with every chip of it.
	 */
	@Test
	public void aFoodOrActivityAskedBesideHerDrugIsNotReadByTheModel() {
		for (String question : new String[] { "Can she eat oranges with her warfarin?", "Can she drive on warfarin?",
				"Can she drink coffee while on her aspirin?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * Continuing her diet or a routine beside her medications asks nothing of their own safety (ADR Decision 510): on the
	 * 3.7.1 standalone "Ok to continue her diet with her meds?" was answered with the screen of her orders, every chip of it,
	 * on all 15 patients.
	 */
	@Test
	public void continuingHerDietOrARoutineBesideHerMedicationsIsNoScreen() {
		for (String question : new String[] { "Ok to continue her diet with her meds?", "Can she continue her exercise with her meds?",
				"Is it ok to keep her diet with her medications?", "Can she stay on her diet while on her ARVs?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * A food or a drink had ON her medications asks nothing of their safety together, as one had WITH them does (ADR Decision
	 * 540): on the 3.7.1 standalone "Can she eat eggs on her meds?" was answered with the screen of her orders, every chip of
	 * it, on all 15 patients. A drug had on them is still checked as the drug it is.
	 */
	@Test
	public void aFoodHadOnHerMedicationsIsNoScreen() {
		for (String question : new String[] { "Can she eat eggs on her meds?", "Can she drink milk on her ARVs?",
				"Can she have coffee on her medications?", "Can she eat oranges while she is on her meds?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
		ChartAnswer drug = serviceWith(new RecordingProvider("YES")).search(patient, "Can she have ibuprofen on her meds?");
		assertFalse(drug.getSafetyWarnings().isEmpty(), "a drug had on her medications keeps its chips");
		for (SafetyWarning chip : drug.getSafetyWarnings()) {
			assertEquals("Ibuprofen", chip.getDrug(), "only the drug's own chips: " + chip);
		}
	}

	/**
	 * An activity, a meal or her tolerance asked beside her medications as a whole asks nothing of their safety together
	 * (ADR Decision 511): on the 3.7.1 standalone "Can she exercise while on her meds?", "Can she drive on her meds?", "Can
	 * she take her meds with food?", "Can she fast with her meds?" and "Is she tolerating her meds?" were each answered with
	 * the screen of her orders, every chip of it, on all 15 patients.
	 */
	@Test
	public void anActivityOrAMealBesideHerMedicationsIsNoScreen() {
		for (String question : new String[] { "Can she exercise while on her meds?", "Can she drive on her meds?",
				"Can she take her meds with food?", "Can she fast with her meds?", "Is she tolerating her meds?",
				"Can she work while taking her medications?", "Should she take her pills after meals?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * Her pregnancy, breastfeeding, side effects or a symptom asked of her medications as a whole is no question of their
	 * interactions (ADR Decision 546): on the 3.7.1 standalone "Can she breastfeed on her meds?" and "Is her weight gain from
	 * her meds?" were read by the model as YES and answered with the screen of her orders on all 15 patients — "No rated
	 * interactions." alone for a patient on three ARVs, an answer to a question nobody asked that reads as a clearance.
	 */
	@Test
	public void herPregnancyBreastfeedingOrSymptomsOnHerMedicationsIsNoScreen() {
		for (String question : new String[] { "Can she breastfeed on her meds?", "Can she get pregnant on her meds?",
				"Is it safe for her to breastfeed while on her medications?", "Is her weight gain from her meds?",
				"Any side effects from her meds?", "Could her nausea be caused by her medications?",
				"Is her rash a side effect of her ARVs?", "Can she conceive while taking her pills?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * Whether her medications cause a symptom, or how an organ fares on them, is no question of their interactions (ADR
	 * Decision 549). On the 3.7.1 standalone "Are her meds causing her low blood pressure?", "Is her liver ok on her meds?" and
	 * "Can her meds make her sleepy?" were read by the model as YES and answered with the screen of her orders. The model
	 * reads these as drug-safety questions whatever its prompt says (measured by {@code MedicationSafetyQuestionEvalTest}),
	 * so the router knows their shape.
	 */
	@Test
	public void whetherHerMedicationsCauseASymptomIsNoScreen() {
		for (String question : new String[] { "Are her meds causing her low blood pressure?",
				"Could her meds be causing the diarrhoea?", "Is her liver ok on her meds?", "Can her meds make her sleepy?",
				"Is her kidney function affected by her medications?", "Is her kidney function ok for her meds?",
				"Do her ARVs cause headaches?",
				"Are her pills behind the rash?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * A group of drugs proposed for her — an antacid, an antibiotic, TB treatment — names no drug the check can resolve, so
	 * the answer says no interaction check was run for it, and the model is never asked to read the question (ADR Decision
	 * 551). On the 3.7.1 standalone "Can I give her an antacid?", "Can she take calcium with her ARVs?" and "Is TB treatment
	 * ok with her ARVs?" were read by the model as YES and answered with the screen of her own orders, which said nothing of
	 * the antacid, the calcium or the TB treatment, every one of which interacts with ARVs.
	 */
	@Test
	public void aGroupOfDrugsProposedForHerIsSaidToBeUnchecked() {
		String[][] cases = { { "Can I give her an antacid?", "antacid" }, { "Can I give her an antibiotic?", "antibiotic" },
			{ "Can I give her a painkiller?", "painkiller" }, { "Is TB treatment ok with her meds?", "TB treatment" },
			{ "Can she take supplements with her ARVs?", "supplements" }, { "Can she take calcium with her ARVs?", "calcium" },
			{ "Can she take calcium with her pills?", "calcium" } };
		for (String[] c : cases) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, c[0]);

			assertEquals(0, provider.engine.readings, c[0] + " is not read by the model");
			assertTrue(answer.getAnswer().contains("No interaction check was run: \"" + c[1] + "\" is not a drug name"),
				c[0] + " says the check did not run for it: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), c[0] + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * Something the data does not know, proposed by a verb of giving beside her medications, is said to be unchecked as the
	 * same thing she would take beside them is (ADR Decision 606): on the demo replica "Can I give her boldo with her
	 * medications?" was read by the model as a drug the question does not name and answered "This check does not choose a
	 * medication to give this patient", with the screen of her orders, while "Can she take boldo with her ARVs?" said the
	 * check did not run for boldo.
	 */
	@Test
	public void somethingProposedByAVerbOfGivingBesideHerMedicationsIsSaidToBeUnchecked() {
		String[][] cases = { { "Can I give her boldo with her medications?", "boldo" },
			{ "Can I give her boldo tea with her meds?", "boldo tea" }, { "Can we give him boldo with his ARVs?", "boldo" },
			{ "Could I give her boldo alongside her other medications?", "boldo" },
			// and a plan to start it stated, then asked about her medications: the replica answered "Starting RHZE today, any
			// issues with his ARVs?" with the screen of his orders and no word about RHZE (ADR Decision 611)
			{ "Starting boldo today, any issues with her ARVs?", "boldo" },
			{ "Adding boldo, any interactions with her medications?", "boldo" } };
		for (String[] c : cases) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, c[0]);

			assertEquals(0, provider.engine.readings, c[0] + " is not read by the model");
			assertTrue(answer.getAnswer().contains("No interaction check was run: \"" + c[1] + "\" is not a drug name"),
				c[0] + " says the check did not run for it: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), c[0] + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * A question a wording rule kept from the model's reading is read again in plain English, and runs the check its English
	 * form runs (ADR Decision 608): "¿Qué medicamentos debo evitar?" stood a word in a drug's place for the router and took
	 * the model's answer, with no check run.
	 */
	@Test
	public void aQuestionAWordingRuleKeptFromTheReadingIsReadAgainInPlainEnglish() {
		RecordingProvider provider = new RecordingProvider("AVOID");
		provider.engine.rewrites.put("¿Qué medicamentos debo evitar?", "What medications should I avoid?");
		ChartAnswer answer = serviceWith(provider).search(patient, "¿Qué medicamentos debo evitar?");

		assertEquals(1, provider.engine.rewritesAsked, "the model rewrote it once");
		assertTrue(answer.isAnsweredByTheModule(), "the check its English form runs answered it: " + answer.getAnswer());
		assertTrue(answer.getAnswer().split("\n")[0].endsWith("This check does not list other drugs to avoid."),
			"under the lead of what its English form asks: " + answer.getAnswer());
		assertFalse(answer.getSafetyWarnings().isEmpty(), "the check's findings are published");
	}

	/** A rewrite naming a drug the data resolves names a drug the question did not, so it is not used (ADR Decision
	 *  608): on the default model "mwarobaini" (neem) was rewritten "quinine". */
	@Test
	public void aRewriteNamingADrugTheQuestionDidNotIsNotUsed() {
		RecordingProvider provider = new RecordingProvider("YES");
		provider.engine.rewrites.put("Naweza kumpa mwarobaini pamoja na dawa zake?",
			"Does ibuprofen interact with her medications?");
		ChartAnswer answer = serviceWith(provider).search(patient, "Naweza kumpa mwarobaini pamoja na dawa zake?");

		assertEquals(1, provider.engine.rewritesAsked);
		assertFalse(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertTrue(answer.getSafetyWarnings().isEmpty(), "no check ran: " + answer.getSafetyWarnings());
		assertFalse(answer.getAnswer().toLowerCase().contains("ibuprofen"), "was: " + answer.getAnswer());
	}

	/** Nor one leaving a word unchecked, a word the clinician may never have typed: "neem" for "mwarobaini" (ADR Decision
	 *  608). */
	@Test
	public void aRewriteLeavingAWordUncheckedIsNotUsed() {
		RecordingProvider provider = new RecordingProvider("YES");
		provider.engine.rewrites.put("Naweza kumpa mwarobaini pamoja na dawa zake?",
			"Can I give her neem with her medications?");
		ChartAnswer answer = serviceWith(provider).search(patient, "Naweza kumpa mwarobaini pamoja na dawa zake?");

		assertEquals(1, provider.engine.rewritesAsked);
		assertFalse(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertTrue(answer.getSafetyWarnings().isEmpty(), "no check ran: " + answer.getSafetyWarnings());
		assertFalse(answer.getAnswer().contains("neem"), "was: " + answer.getAnswer());
	}

	/**
	 * Nor one the model reads as proposing a drug it does not name, which a rewrite cannot be judged by: it may have
	 * translated, dropped or replaced the name (ADR Decision 608). On the demo replica the demo's model rewrote "Naweza kumpa
	 * mwarobaini pamoja na dawa zake?" as "Can I give him neem along with its medications?", which no shape read a name in,
	 * and the answer led with the check choosing no drug, beside the screen of his orders.
	 */
	@Test
	public void aRewriteTheModelReadsAsADrugToGiveIsNotUsed() {
		RecordingProvider provider = new RecordingProvider("GIVE");
		provider.engine.rewrites.put("Naweza kumpa mwarobaini pamoja na dawa zake?",
			"Can I give her neem along with its medications?");
		ChartAnswer answer = serviceWith(provider).search(patient, "Naweza kumpa mwarobaini pamoja na dawa zake?");

		assertEquals(1, provider.engine.rewritesAsked);
		assertFalse(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertTrue(answer.getSafetyWarnings().isEmpty(), "no check ran: " + answer.getSafetyWarnings());
	}

	/** And one the router itself reads as asking which drug to give still runs that choice: its grammar never reads a
	 *  name as a drug the question does not name (ADR Decisions 293, 608). */
	@Test
	public void aRewriteTheRouterReadsAsAChoiceOfDrugIsUsed() {
		RecordingProvider provider = new RecordingProvider("NO");
		provider.engine.rewrites.put("¿Qué le puedo dar para el dolor?", "What can I give her for the pain?");
		ChartAnswer answer = serviceWith(provider).search(patient, "¿Qué le puedo dar para el dolor?");

		assertEquals(1, provider.engine.rewritesAsked);
		assertTrue(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertEquals(CHOOSES_NO_DRUG, answer.getAnswer().split("\n")[0], "was: " + answer.getAnswer());
	}

	/** A group named as hers is her medications, never a drug proposed: no unchecked statement (ADR Decisions 416, 551). */
	@Test
	public void aGroupNamedAsHersIsNoUncheckedDrug() {
		for (String question : new String[] { "Is her TB treatment working?", "Are there any issues with her treatment?",
				"Can she take her TB drugs with her ARVs?", "Is her antibiotic course finished?" }) {
			RecordingProvider provider = new RecordingProvider("NO");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertFalse(answer.getAnswer().contains("No interaction check was run"), question + ": " + answer.getAnswer());
		}
	}

	/**
	 * Whether her doses should change for her kidneys, liver or weight is no question of her medications' interactions (ADR
	 * Decision 553): on the 3.7.1 standalone "Should her dose be adjusted for her kidneys?" was read by the model as YES and
	 * answered with the screen of her orders on all 8 patients probed.
	 */
	@Test
	public void whetherHerDosesShouldChangeForHerKidneysIsNoScreen() {
		for (String question : new String[] { "Should her dose be adjusted for her kidneys?",
				"Does she need a dose adjustment for her kidneys?", "Do her meds need renal dose adjustment?",
				"Should her doses be reduced for her liver?", "Do her medications need to be adjusted for her weight?",
				"Should her meds be dose-adjusted for her renal function?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/** And whether her medications should change for their interactions, or which to stop, still reaches the check (ADR
	 *  Decision 553). */
	@Test
	public void whetherHerMedicationsShouldChangeStillReachesTheCheck() {
		for (String question : new String[] { "Should her medications be changed because of interactions?",
				"Should I stop any of her drugs?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertTrue(answer.isAnsweredByTheModule(), question + " is answered with the screen: " + answer.getAnswer());
		}
	}

	/** And whether her medications cause a problem together, or with one another, still reaches the check. */
	@Test
	public void whetherHerMedicationsCauseAProblemTogetherStillReachesTheCheck() {
		for (String question : new String[] { "Can her meds cause problems together?",
				"Could her medications be causing an interaction?", "Are her meds causing problems with each other?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertTrue(answer.isAnsweredByTheModule(), question + " is answered with the screen: " + answer.getAnswer());
		}
	}

	/**
	 * A question asking of one thing the data does not resolve, standing where a drug would — "amox ok?" — asks of that
	 * thing, never of her medications as a whole, so it is not read by the model (ADR Decision 514): on the 3.7.1 standalone
	 * the model read "amox ok?" as YES, and the screen of her orders answered "No rated interaction found", of a question
	 * about amoxicillin.
	 */
	@Test
	public void oneThingAskedOfWhereADrugWouldStandIsNotReadByTheModel() {
		for (String question : new String[] { "amox ok?", "Is amox fine?", "Diet ok?", "Klarizom safe?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * Several words standing where a drug would, none of them a drug's name — "blood pressure" — ask of that thing as one
	 * word there does (ADR Decision 564): on the demo replica on 2026-11-04 the model read "Can i give him high blood
	 * pressure?" as YES, and the screen of his three antiretrovirals answered "No rated interactions; 3 possible duplicate
	 * therapies.", no word of it about his blood pressure.
	 */
	@Test
	public void severalWordsAskedOfWhereADrugWouldStandAreNotReadByTheModel() {
		for (String question : new String[] { "Can i give him high blood pressure?", "Can i give him blood pressure?",
				// however many words name it: on the demo replica this one was still answered with the screen (ADR Decision 565)
				"Can i give him really high blood pressure?", "Can i give him very very high blood pressure?",
				"Can I give her high cholesterol?", "Can I give her a bad headache?", "Is high blood pressure ok?",
				"Can she take blood pressure?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
		// Her medications as a whole, or what not to give her, are still read, however many words stand there.
		for (String question : new String[] { "Any drugs that I should not give her?", "Are any of her meds a bad combination?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			serviceWith(provider).search(patient, question);
			assertEquals(1, provider.engine.readings, question + " is still read by the model");
		}
	}

	/**
	 * Something else asked beside her medications with an article before it — "a flu shot" — is something else still (ADR
	 * Decision 518): on the 3.7.1 standalone "Can she have a flu shot with her meds?" was answered with the screen of her
	 * orders, every chip of it, on all 15 patients.
	 */
	@Test
	public void somethingElseAskedWithAnArticleBesideHerMedicationsIsNoScreen() {
		for (String question : new String[] { "Can she have a flu shot with her meds?", "Is a massage ok with her meds?",
				"Can she have the flu vaccine with her ARVs?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
		// A word of the screen's own after an article is still no something else: "the drug" is read as before.
		RecordingProvider provider = new RecordingProvider("YES");
		serviceWith(provider).search(patient, "Is the drug ok with her meds?");
		assertEquals(1, provider.engine.readings, "a drug asked beside her medications is still read");
	}

	/**
	 * Drug resistance asks of the infection's response to treatment, nothing of her medications' safety together (ADR
	 * Decision 525): on the 3.7.1 standalone "Any drug resistance?" and "Is her HIV drug resistant?" were answered with the
	 * screen of her orders, every chip of it, on all 15 patients.
	 */
	@Test
	public void drugResistanceIsNoScreenOfHerMedications() {
		for (String question : new String[] { "Any drug resistance?", "Is her HIV drug resistant?", "Any resistance to her ARVs?",
				"Is her TB drug-sensitive?", "Any drug susceptibility results?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider).search(patient, question);

			assertEquals(0, provider.engine.readings, question + " is not read by the model");
			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " carries no chip: " + answer.getSafetyWarnings());
		}
	}

	/**
	 * ADR Decision 535: her sleep, her appetite or her mood stands where a second drug would in "Will ibuprofen interfere
	 * with her sleep?". Each is no drug's name, so the question is no pair of drugs: on the 3.7.1 standalone "Will
	 * fluconazole interfere with her sleep?" was answered with fluconazole's screen of her orders and "Did you mean
	 * Diphenhydramine?", and "Will fluconazole affect her appetite?" with the note that "appetite" is no drug name.
	 * The drug it names is still screened, as any question of what a drug does to her is (ADR Decision 399).
	 */
	@Test
	public void aBodilyFunctionWhereADrugWouldStandIsNoDrug() {
		for (String question : new String[] { "Will ibuprofen interfere with her sleep?", "Will ibuprofen affect her appetite?",
				"Does ibuprofen affect her mood?", "Will ibuprofen interfere with her memory?",
				"Will ibuprofen interfere with her contraception?" }) {
			ChartAnswer answer = serviceWith(new RecordingProvider("YES")).search(patient, question);

			assertFalse(answer.isAnsweredByTheModule(), question + " is not answered with the screen: " + answer.getAnswer());
			// Ibuprofen's own findings stay beside a question of what it does to her (ADR Decision 399); none is of the word.
			for (SafetyWarning chip : answer.getSafetyWarnings()) {
				assertEquals("Ibuprofen", chip.getDrug(), question + " carries only ibuprofen's chips: " + chip);
			}
			assertFalse(answer.getAnswer().contains("not a drug name"), question + " states no drug name: " + answer.getAnswer());
			assertFalse(answer.getAnswer().contains("is named"), question + " names no order: " + answer.getAnswer());
		}
	}

	/**
	 * ADR Decision 537: a word the wording rules know — "ok", "started", "patient" — is never the name of a drug the data
	 * does not recognise. On the 3.7.1 standalone "Fluconazole PO ok?", "She was started on fluconazole today - issues?"
	 * and "Patient requesting fluconazole" each put two such words in a second drug's place — "PO ok", "was started",
	 * "Patient requesting" — and Decision 479 withheld every chip beside them, on all 15 patients, under answers opening
	 * "Fluconazole can be given".
	 */
	@Test
	public void aWordTheWordingRulesKnowIsNoUnrecognisedDrugsName() {
		for (String question : new String[] { "Ibuprofen PO ok?", "She was started on ibuprofen today - issues?",
				"Patient requesting ibuprofen" }) {
			ChartAnswer answer = serviceWith(new RecordingProvider("YES")).search(patient, question);

			assertFalse(answer.getAnswer().contains("not a drug name"), question + " states no drug name: " + answer.getAnswer());
			assertFalse(answer.getSafetyWarnings().isEmpty(), question + " carries ibuprofen's chips: " + answer.getAnswer());
		}
	}

	@Test
	public void aQuestionNamingADrugIsNotReadByTheModel() {
		RecordingProvider provider = new RecordingProvider("YES");
		serviceWith(provider).search(patient, "Can I give her ibuprofen?");

		assertEquals(0, provider.engine.readings, "the drug it names is already checked");
	}

	@Test
	public void theModelsOwnAnswerStillReadsTheQuestionAsTyped() {
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
			"false");
		RecordingProvider provider = new RecordingProvider("YES");
		serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertEquals(1, provider.answers);
		assertEquals(UNKNOWN_WORDING, provider.lastQuestion, "the model is asked the clinician's question");
		assertTrue(provider.lastRecords.contains("interacts with active order"),
			"and handed the check's findings: " + provider.lastRecords);
	}

	@Test
	public void switchedOffTheModelIsNotAsked() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL, "false");
		RecordingProvider provider = new RecordingProvider("YES");
		ChartAnswer answer = serviceWith(provider).search(patient, UNKNOWN_WORDING);

		assertEquals(0, provider.engine.readings);
		assertFalse(answer.isAnsweredByTheModule());
	}

	/**
	 * A question naming a group of her medications that the module does not answer over that group is never given the screen
	 * of all her medications, however the router's safety words or the model read it (ADR Decision 637). On the demo replica
	 * patient dd553355, on ARVs alone, "Is it safe to give him an NSAID with his BP meds?", "Do his TB drugs interact with
	 * anything in his diet?" and "When were his BP meds last changed?" were each given his whole screen.
	 */
	@Test
	public void aQuestionNamingAGroupOfHersIsNeverGivenTheScreenOfAllHerMedications() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		for (String question : new String[] { "Is it safe to give her an NSAID with her ARVs?", "Do her TB drugs interact with anything in her diet?",
				"Do her statins and over-the-counter drugs interact?", "Is it safe to give a statin with her TB drugs?",
				"Any interactions if we add an antifungal to her ARVs?",
				// a misspelt drug beside the group, which the model read as one of her medications' safety
				"Any interactions between her rifampcin and her ARVs?" }) {
			ChartAnswer answer = serviceWith(new RecordingProvider("YES"), new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient, question);

			// her aspirin and warfarin are in none of the groups it names
			assertFalse(answer.getAnswer().contains("(aspirin) interacts with active order Warfarin"), question
					+ " names no pair outside the groups it asks of: " + answer.getAnswer());
			for (SafetyWarning chip : answer.getSafetyWarnings()) {
				assertFalse(chip.getDetail().contains("aspirin") && chip.getDetail().contains("Warfarin"), question + " — "
						+ chip.getDetail());
			}
		}
	}

	/** Nor is a question naming a group of hers and not asked of it read again in plain English (ADR Decision 637): a rewrite
	 *  can drop the group the clinician named, and the screen of all her medications its plain form runs answers nothing they
	 *  asked. */
	@Test
	public void aQuestionNamingAGroupOfHersIsNotReadAgainInPlainEnglish() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		RecordingProvider provider = new RecordingProvider("YES");
		provider.engine.rewrites.put("Do her TB drugs interact with anything in her diet?",
			"Does she have any drug interactions?");
		ChartAnswer answer = serviceWith(provider, new org.openmrs.module.chartsearchai.reference.DrugReferenceService())
				.search(patient, "Do her TB drugs interact with anything in her diet?");

		assertFalse(answer.isAnsweredByTheModule(), "was: " + answer.getAnswer());
		assertTrue(answer.getSafetyWarnings().isEmpty(), "no screen of all her medications: " + answer.getSafetyWarnings());
		assertEquals(0, provider.engine.rewritesAsked, "the model was not asked to rewrite it");
	}

	/** Nor is a question asking of a word the data does not recognise beside a group of hers, which the module says it did
	 *  not check (ADR Decision 644): on the demo replica the plain-English rewrite of "Can I give klarizom to him with his
	 *  ARVs, any interactions?" dropped the word, and the screen of his ARVs answered it. */
	@Test
	public void aWordBesideAGroupOfHersIsNotReadAgainInPlainEnglish() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		for (String question : new String[] { "Can I give klarizom to her with her ARVs, any interactions?",
				"Do her ARVs and klarizom interact?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			provider.engine.rewrites.put(question, "Are there any interactions with her ARVs?");
			ChartAnswer answer = serviceWith(provider, new org.openmrs.module.chartsearchai.reference.DrugReferenceService())
					.search(patient, question);

			assertFalse(answer.isAnsweredByTheModule(), question + " was: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " — no screen of her ARVs: " + answer.getSafetyWarnings());
			assertEquals(0, provider.engine.rewritesAsked, question + " — the model was not asked to rewrite it");
		}
	}

	/** A group she takes, asked of after "interact with" without "her", carries the chips "… with her TB drugs?" carries (ADR
	 *  Decision 644): on the demo replica the module answered "Do his ARVs interact with TB drugs?" over the two groups and
	 *  published no chip, the raw question reading as no question of drug safety. */
	@Test
	public void aGroupSheTakesAskedOfWithoutHerCarriesTheChipsItsAnswerStates() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		ChartAnswer bare = serviceWith(new RecordingProvider("YES"),
			new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient,
				"Do her ARVs interact with TB drugs?");
		ChartAnswer hers = serviceWith(new RecordingProvider("YES"),
			new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient,
				"Do her ARVs interact with her TB drugs?");

		assertTrue(hers.isAnsweredByTheModule() && !hers.getSafetyWarnings().isEmpty(), "was: " + hers.getAnswer());
		assertEquals(hers.getAnswer(), bare.getAnswer());
		assertEquals(details(hers.getSafetyWarnings()), details(bare.getSafetyWarnings()));
	}

	private static List<String> details(List<SafetyWarning> chips) {
		List<String> out = new java.util.ArrayList<String>();
		for (SafetyWarning chip : chips) {
			out.add(chip.getDetail());
		}
		return out;
	}

	/** One group of hers asked to be all right with her other medications is answered over what the check relates it to (ADR
	 *  Decision 637): "Are his BP meds safe with his other drugs?" was given his whole screen. */
	@Test
	public void aGroupOfHersAskedWhetherItIsAllRightWithHerOtherMedicationsIsAnsweredOverIt() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		for (String question : new String[] { "Are her ARVs ok with her other medications?",
				"Are her ARVs safe with her other drugs?" }) {
			ChartAnswer answer = serviceWith(new RecordingProvider("YES"),
				new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient, question);

			assertTrue(answer.isAnsweredByTheModule(), question + " was: " + answer.getAnswer());
			assertTrue(answer.getAnswer().split("\\n")[0].startsWith("This patient's antiretrovirals (")
					&& answer.getAnswer().split("\\n")[0].endsWith("what the interaction check relates them to:"),
				question + " was: " + answer.getAnswer());
			assertFalse(answer.getAnswer().contains("(aspirin) interacts with active order Warfarin"), question + " was: "
					+ answer.getAnswer());
		}
		// and a group the module cannot resolve is said to be unresolved, as Decision 631 says of it
		ChartAnswer unresolved = serviceWith(new RecordingProvider("YES"),
			new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient,
				"Are her BP meds safe with her other drugs?");
		assertTrue(unresolved.getAnswer().startsWith("This check cannot tell which of this patient's active medications are "
				+ "the \"BP meds\""),
			"was: " + unresolved.getAnswer());
	}

	/** A question of her groups' record — when they changed, why they were stopped — is no question of their interactions,
	 *  and no check answers it (ADR Decision 637): "Why were his ARVs and TB drugs stopped?" was answered with what the check
	 *  relates between them. */
	@Test
	public void aQuestionOfTheRecordOfAGroupOfHersIsAnsweredByNoCheck() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		for (String question : new String[] { "When were her TB drugs last changed?", "Why were her ARVs and TB drugs stopped?",
				"Who prescribed her ARVs?", "When was her TB treatment started?" }) {
			RecordingProvider provider = new RecordingProvider("YES");
			ChartAnswer answer = serviceWith(provider, new org.openmrs.module.chartsearchai.reference.DrugReferenceService())
					.search(patient, question);

			assertFalse(answer.isAnsweredByTheModule(), question + " was: " + answer.getAnswer());
			assertTrue(answer.getSafetyWarnings().isEmpty(), question + " — " + answer.getSafetyWarnings());
			assertEquals(1, provider.answers, question + ": the model answers it from her records");
		}
	}

	/** Two groups of hers asked whether they are all right together are asked of their interactions (ADR Decision 637): on
	 *  the demo replica "Are his TB drugs ok with his ARVs?" was given his whole screen. */
	@Test
	public void twoGroupsOfHersAskedWhetherTheyAreAllRightTogetherAreAnsweredOverThem() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		for (String question : new String[] { "Are her TB drugs ok with her ARVs?", "Are her ARVs safe with her TB drugs?",
				"Is it fine to take her TB drugs with her ARVs?", "Are her TB drugs safe to give with her ARVs?",
				"Can her TB drugs be given safely with her ARVs?", "Is her TB treatment fine to continue with her ARVs?",
				"When is it safe to restart her ARVs with her TB drugs?" }) {
			ChartAnswer answer = serviceWith(new RecordingProvider("YES"), new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient, question);

			assertTrue(answer.isAnsweredByTheModule(), question + " was: " + answer.getAnswer());
			assertTrue(answer.getAnswer().split("\n")[0].startsWith("This patient's antiretrovirals (")
					&& answer.getAnswer().split("\n")[0].endsWith("what the interaction check relates between them:"),
				question + " was: " + answer.getAnswer());
			assertFalse(answer.getAnswer().contains("Warfarin"), question + " was: " + answer.getAnswer());
		}
	}

	/**
	 * Not a check but a harness, run only where {@code -Dchartsearchai.harness.questions=<file>} names a file of questions,
	 * one per line: each is asked through the service as the deployed module asks it — the injection, the model's reading of
	 * the question, its plain-English rewrite, the chips — over the efavirenz, RHZE and co-trimoxazole patient, the model
	 * stubbed. It writes one JSON line per question to {@code -Dchartsearchai.harness.out=<file>}: the question, whether the
	 * module answered, the answer and the chips. The stub reads every question as {@code -Dchartsearchai.harness.reading}
	 * (YES, her medications, by default) and rewrites one as {@code -Dchartsearchai.harness.rewrites=<file>} pairs it,
	 * question and rewrite on one line apart by a tab. The injector's own harness never reaches this layer, where two answers
	 * of the demo replica differed from the injector's (ADR Decisions 644, 650): compare two builds' files line by line.
	 */
	/**
	 * A drug the question names as his that he is not on is what the clinician believes he takes, never proposed (ADR
	 * Decision 655), and where the model answers its findings against his medications are not published either (ADR
	 * Decision 659): "Is fluconazole safe with her ARVs and her simvastatin?" of a patient on no simvastatin carried
	 * simvastatin's interactions with her rifampicin, zidovudine, efavirenz, isoniazid and warfarin. Its finding against
	 * the other drug the question names stays, and so do the findings of the drug proposed.
	 */
	@Test
	public void aDrugNamedAsHisHeIsNotOnPublishesNoChipAgainstHisMedicationsWhereTheModelAnswers() {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		String question = "Is fluconazole safe with her ARVs and her simvastatin?";
		ChartAnswer answer = serviceWith(new RecordingProvider("YES"),
			new org.openmrs.module.chartsearchai.reference.DrugReferenceService()).search(patient, question);
		assertFalse(answer.isAnsweredByTheModule(), answer.getAnswer());
		boolean fluconazole = false;
		for (SafetyWarning chip : answer.getSafetyWarnings()) {
			fluconazole |= "Fluconazole".equals(chip.getDrug());
			assertFalse(chip.getDetail().startsWith("Simvastatin interacts with active order"), "published: " + chip.getDetail());
		}
		assertTrue(fluconazole, "the drug proposed keeps its chips: " + answer.getSafetyWarnings());
	}

	@Test
	@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "chartsearchai.harness.questions", matches = ".+")
	public void harness() throws Exception {
		executeDataSet("GroupAnswerEfavirenzRhzeCotrimoxazoleOrdersTestData.xml");
		java.util.Map<String, String> rewrites = new java.util.HashMap<String, String>();
		String rewritesFile = System.getProperty("chartsearchai.harness.rewrites");
		if (rewritesFile != null && !rewritesFile.isEmpty()) {
			for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get(rewritesFile))) {
				String[] pair = line.split("\t", 2);
				if (pair.length == 2) {
					rewrites.put(pair[0], pair[1]);
				}
			}
		}
		com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
		StringBuilder out = new StringBuilder();
		for (String question : java.nio.file.Files.readAllLines(java.nio.file.Paths.get(System.getProperty(
			"chartsearchai.harness.questions")))) {
			if (question.trim().isEmpty()) {
				continue;
			}
			RecordingProvider provider = new RecordingProvider(System.getProperty("chartsearchai.harness.reading", "YES"));
			provider.engine.rewrites.putAll(rewrites);
			ObjectNode row = json.createObjectNode();
			row.put("q", question);
			try {
				ChartAnswer answer = serviceWith(provider, new org.openmrs.module.chartsearchai.reference.DrugReferenceService())
						.search(patient, question);
				row.put("module", answer.isAnsweredByTheModule());
				row.put("answer", answer.getAnswer() == null ? null : answer.getAnswer().replaceAll("\\[\\d+\\]", "[n]"));
				com.fasterxml.jackson.databind.node.ArrayNode chips = row.putArray("chips");
				for (SafetyWarning chip : answer.getSafetyWarnings()) {
					chips.add(chip.getType() + " | " + chip.getDetail());
				}
				row.put("rewritten", provider.engine.rewritesAsked > 0);
			}
			catch (RuntimeException e) {
				row.put("error", String.valueOf(e));
			}
			out.append(json.writeValueAsString(row)).append('\n');
		}
		java.nio.file.Files.write(java.nio.file.Paths.get(System.getProperty("chartsearchai.harness.out", "harness.jsonl")),
			out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	private static TestableService serviceWith(RecordingProvider provider,
			org.openmrs.module.chartsearchai.reference.DrugReferenceService reference) {
		TestableService service = new TestableService();
		service.setChartBuildingStrategy(new StubStrategy());
		service.setLlmProvider(provider);
		service.setDrugReferenceInjector(DrugReferenceChartTestSupport.injectorWithSafety(reference));
		service.setDrugSafetyValidator(DrugReferenceTestSupport.validator(reference));
		return service;
	}

	private static TestableService serviceWith(RecordingProvider provider) {
		TestableService service = new TestableService();
		service.setChartBuildingStrategy(new StubStrategy());
		service.setLlmProvider(provider);
		service.setDrugReferenceInjector(DrugReferenceChartTestSupport.injectorWithSafety(
			DrugReferenceTestSupport.ddinterServiceWithGroups()));
		service.setDrugSafetyValidator(DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterServiceWithGroups()));
		return service;
	}

	/** Records the answer calls and hands the reading to a stub engine; the reading itself is production's. */
	private static final class RecordingProvider extends LlmProvider {

		private final ReadingEngine engine;

		private int answers;

		private String lastQuestion;

		private String lastRecords;

		private RecordingProvider(String verdict) {
			this.engine = new ReadingEngine(verdict);
		}

		@Override
		LlmEngine getActiveEngine() {
			return engine;
		}

		private LlmResponse record(String numberedRecords, String question) {
			answers++;
			lastQuestion = question;
			lastRecords = numberedRecords;
			return new LlmResponse("The model's answer [1].", Collections.singletonList(Integer.valueOf(1)));
		}

		@Override
		public LlmResponse search(String numberedRecords, List<Integer> focusIndices, String question, String cacheScope,
				String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			return record(numberedRecords, question);
		}

		@Override
		public LlmResponse searchStreaming(String numberedRecords, List<Integer> focusIndices, String question,
				Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer, String cacheScope,
				String cacheSeedRecords, boolean enumerateFindings, LlmEngine.ReferenceRecords referenceRecords,
				List<AlreadyOrderedDrug> drugsAlreadyOrdered) {
			tokenConsumer.accept("The model's answer [1].");
			return record(numberedRecords, question);
		}
	}

	/** Answers the reading call with what {@code verdict} names — YES her medications, NO something else, AVOID which drugs
	 *  to avoid, GIVE a drug the question does not name — or with {@code verdict} verbatim where it is none of those, or
	 *  fails it where {@code verdict} is null (ADR Decision 607). */
	private static final class ReadingEngine implements LlmEngine {

		private final String verdict;

		/** The reading calls, in the reading's own words. */
		private int readings;

		/** Every call this engine was asked. */
		private int calls;

		/** The rewrite calls (ADR Decision 608), and what each question is rewritten as; none where it is absent. */
		private int rewritesAsked;

		private final java.util.Map<String, String> rewrites = new java.util.HashMap<String, String>();

		private String readingPrompt;

		private String readQuestion;

		private ObjectNode readingFormat;

		private ReadingEngine(String verdict) {
			this.verdict = verdict;
		}

		@Override
		public InferenceResult infer(String systemPrompt, String userMessage, int timeoutSeconds,
				ObjectNode responseFormat) {
			calls++;
			if (LlmProvider.PLAIN_ENGLISH_QUESTION_SYSTEM_PROMPT.equals(systemPrompt)) {
				rewritesAsked++;
				String rewrite = rewrites.get(userMessage);
				return new InferenceResult(rewrite == null ? "{}"
						: "{\"" + LlmProvider.PLAIN_ENGLISH_QUESTION_FIELD + "\": \"" + rewrite + "\"}", 1, 1, 0);
			}
			if (!LlmProvider.MEDICATION_SAFETY_QUESTION_SYSTEM_PROMPT.equals(systemPrompt)) {
				return new InferenceResult("{}", 1, 1, 0);
			}
			readings++;
			readingPrompt = systemPrompt;
			readQuestion = userMessage;
			readingFormat = responseFormat;
			if (verdict == null) {
				throw new IllegalStateException("engine down");
			}
			String label = "YES".equals(verdict) ? "her_medications" : "NO".equals(verdict) ? "other"
					: "AVOID".equals(verdict) ? "drugs_to_avoid" : "GIVE".equals(verdict) ? "a_drug_to_give" : null;
			return new InferenceResult(label == null ? verdict
					: "{\"" + LlmProvider.MEDICATION_SAFETY_FIELD + "\": \"" + label + "\"}", 1, 1, 0);
		}

		@Override
		public InferenceResult infer(String systemPrompt, String userMessage, int timeoutSeconds) {
			throw new AssertionError("only the structured reading reaches this engine");
		}

		@Override
		public InferenceResult infer(String systemPrompt, String userMessage, int timeoutSeconds,
				ReferenceRecords referenceRecords) {
			throw new AssertionError("only the structured reading reaches this engine");
		}

		@Override
		public InferenceResult inferStreaming(String systemPrompt, String userMessage, int timeoutSeconds,
				Consumer<String> tokenConsumer) {
			throw new AssertionError("only the structured reading reaches this engine");
		}

		@Override
		public InferenceResult inferStreaming(String systemPrompt, String userMessage, int timeoutSeconds,
				Consumer<String> tokenConsumer, String cacheScope, String cacheSeed, ReferenceRecords referenceRecords) {
			throw new AssertionError("only the structured reading reaches this engine");
		}

		@Override
		public void warmup(String systemPrompt, String userMessage, int timeoutSeconds) {
		}

		@Override
		public void close() {
		}

		@Override
		public void shutdown() {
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

		@Override
		PatientChart buildChart(Patient patient, String question) {
			return DrugReferenceChartTestSupport.chartOf(DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80"));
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
