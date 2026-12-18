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

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Wordings a clinician types for questions the module already answers are answered as those questions are (ADR Decision
 * 391). On the 3.7.1 standalone each went to the model, which answered "Fluconazole can be given, with one caution", "The
 * records do not address …", or "No — Acetylsalicylic acid (aspirin) should not be given" of a question whether to stop it.
 * Over the shipped knowledge base.
 */
public class ClinicianWordingsTest extends BaseModuleContextSensitiveTest {

	private static final List<PatientClinicalContext.ActiveDrugOrder> ORDERS = Arrays.asList(
		DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"),
		DrugReferenceTestSupport.activeOrder("order-efv", "Efavirenz 600mg", "Efavirenz"),
		DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg", "Nevirapine"),
		DrugReferenceTestSupport.activeOrder("order-ibu", "Ibuprofen 400mg", "Ibuprofen"),
		DrugReferenceTestSupport.activeOrder("order-dic", "Diclofenac 50mg", "Diclofenac"));

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void eachWordingIsAnsweredAsTheQuestionItAsks() {
		String[][] pairs = {
			{ "Check fluconazole against her meds", "Does fluconazole interact with her medications?" },
			{ "Would amiodarone be a problem with her current meds?", "Is amiodarone safe with her medications?" },
			{ "What should I watch for if I add clarithromycin?", "Which of her medications interact with clarithromycin?" },
			{ "Is there any contraindication to warfarin for her?", "Any contraindications to giving her warfarin?" },
			{ "Is co-trimoxazole safe in this patient?", "Is co-trimoxazole safe for her?" },
			{ "Will rifampicin affect her efavirenz levels?", "Does rifampicin decrease her efavirenz levels?" },
			{ "Is she on two NSAIDs?", "Is she on more than one NSAID?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	@Test
	public void whetherToStopHerDrugBeforeAnOccasionIsAnsweredAsWhetherToStopIt() {
		String canonical = ask("Can I stop her aspirin?");
		assertNotNull(canonical, "precondition: the module answers it");
		String answer = ask("Can I stop her aspirin before surgery?");
		assertNotNull(answer, "the module answers");
		assertTrue(answer.startsWith(canonical), "was: " + answer);
		assertTrue(!answer.contains("should not be given"), "never a proposal's verdict: " + answer);
	}

	/**
	 * A dose asked for, a timing, a reason not to give it and a condition the question names are answered as the proposal
	 * they wrap, each with what the check did not weigh (ADR Decision 394): the model answered each, among them "Ciprofloxacin
	 * can be given, with one caution" of "Can I give her ciprofloxacin two hours after her other medicines?".
	 */
	@Test
	public void aProposalWithADoseATimingOrAConditionIsAnsweredAsTheProposalSayingWhatWasNotWeighed() {
		assertEquals(ask("Is warfarin safe with her medications?"), ask("What dose of warfarin is safe with her medications?"));
		assertTrue(chart("What dose of warfarin is safe with her medications?").statesADose(), "the dose said not checked");
		assertEquals(ask("Is there any reason not to give her warfarin?"),
			ask("Is there any reason I shouldn't give her warfarin?"));
		String timed = ask("Can I give her warfarin two hours after her other medicines?");
		assertNotNull(timed, "the module answers");
		assertTrue(timed.startsWith(ask("Can I give her warfarin?")) && timed.endsWith("\n"
				+ DrugReferenceInjector.TIMING_NOT_WEIGHED), "was: " + timed);
		String condition = ask("Is warfarin safe given her kidney disease?");
		assertNotNull(condition, "the module answers");
		assertTrue(condition.startsWith(ask("Is warfarin safe for her?")) && condition.endsWith("\n"
				+ DrugReferenceInjector.CONDITION_NOT_WEIGHED_OPENING + "kidney disease)."), "was: " + condition);
	}

	/**
	 * A question about ONE drug in no wording the shapes know, made only of the words such questions are made of, is answered
	 * as whether it interacts with her medications where it says "interact", else as the drug proposed (ADR Decision 396). On
	 * the 3.7.1 standalone 15 of 30 such wordings went to the model, which cleared drugs over interactions the data never
	 * rated ("Ciprofloxacin can be given, with one caution: it has an Unknown severity interaction") and listed drugs she
	 * does not take from the reference record.
	 */
	@Test
	public void aQuestionAboutOneDrugInAnUnknownWordingIsAnsweredAsTheProposalOrTheInteraction() {
		String[][] pairs = {
			{ "Can I co-prescribe fluconazole?", "Can I give her fluconazole?" },
			{ "I want to start her on simvastatin, any issues?", "Can I give her simvastatin?" },
			{ "Planning to give her metronidazole, is that safe?", "Can I give her metronidazole?" },
			{ "She needs an antibiotic, is ciprofloxacin okay?", "Can I give her ciprofloxacin?" },
			{ "Can I give her ciprofloxacin, she is on many drugs?", "Can I give her ciprofloxacin?" },
			{ "ciprofloxacin ok?", "Can I give her ciprofloxacin?" },
			{ "Can fluconazole be given with her current treatment?", "Can I give her fluconazole?" },
			{ "Is warfarin compatible with her medications?", "Can I give her warfarin?" },
			{ "Is there a drug interaction if I give her rifampicin?", "Does rifampicin interact with her medications?" },
			{ "Would giving her clarithromycin interact with anything?",
					"Does clarithromycin interact with her medications?" },
			{ "Any interaction between her meds and warfarin?", "Does warfarin interact with her medications?" },
			{ "Does she take anything that interacts with clarithromycin?",
					"Does clarithromycin interact with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Proposed beside her ARVs, it is answered over her ARVs (ADR Decision 635).
		String besideHerArvs = ask("Is it safe to start rifampicin with her ARVs?");
		assertTrue(besideHerArvs.startsWith("Rifampicin (rifampin) and this patient's antiretrovirals (")
				&& !besideHerArvs.contains("Diclofenac"), besideHerArvs);
		// A word outside that vocabulary is a question of its own, and the model answers it.
		for (String other : new String[] { "Is her blood pressure ok on warfarin?", "When should I give her warfarin?",
				"Did warfarin cause any problems for her?", "Is warfarin ok for her kidneys?" }) {
			assertEquals(null, ask(other), other);
		}
	}

	/**
	 * Three wordings about her medications as a whole are answered as the questions they ask (ADR Decision 397): the model
	 * answered "Should she stop any medication before starting rifampicin?" with "No — Nevirapine should not be started",
	 * "Is there anything I should not give her?" with "No — Enalaprilat should not be given: it is a drug allergen", and
	 * "Any reason not to continue her current medications?" differently for each patient.
	 */
	@Test
	public void wordingsAboutHerMedicationsAsAWholeAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Should she stop any medication before starting rifampicin?",
					"Which of her medications interact with rifampicin?" },
			{ "Do I need to stop any of her medications before starting rifampicin?",
					"Which of her medications interact with rifampicin?" },
			{ "Is there anything I should not give her?", "What drugs should I avoid in this patient?" },
			{ "What should I not give her?", "What drugs should I avoid in this patient?" },
			{ "Any reason not to continue her current medications?", "Do any of her medications need to be changed?" },
			{ "Should I stop any of her medications?", "Do any of her medications need to be changed?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** Five more wordings are answered as the questions they ask (ADR Decision 400); each went to the model. */
	@Test
	public void fiveMoreWordingsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Can ciprofloxacin be taken with her medicines?", "Can I give her ciprofloxacin?" },
			// whether to worry, which "No" answers backwards (ADR Decision 454)
			{ "Should I be worried about giving her fluconazole?", "Is fluconazole dangerous for her?" },
			{ "Does ciprofloxacin clash with any of her medicines?", "Does ciprofloxacin interact with her medications?" },
			{ "Is it ok to give warfarin and metronidazole to her?", "Can I give her warfarin and metronidazole together?" },
			{ "Which of her medications should I stop if I start rifampicin?",
					"Which of her medications interact with rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Six more wordings are answered as the questions they ask (ADR Decision 402). On the 3.7.1 standalone each went to the
	 * model, which answered "Should I change her efavirenz if I start rifampicin?" with "Efavirenz can be given, with one
	 * caution" for all 15 patients, most of them not on efavirenz. "Give her fluconazole?" stays the model's: no proposal at
	 * all, in words a proposal is made of (aQuestionTheModuleDidNotResolveAsASuitabilityQuestionStillAsksTheModel).
	 */
	@Test
	public void sixMoreWordingsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Can I give her a second NSAID?", "Can I give her an NSAID?" },
			{ "What should I monitor if I give her clarithromycin?", "Which of her medications interact with clarithromycin?" },
			{ "Does fluconazole increase the levels of any of her drugs?", "Does fluconazole increase the levels of her drugs?" },
			{ "Can she take fluconazole while on her TB drugs?", "Can I give her fluconazole?" },
			{ "Should I change her efavirenz if I start rifampicin?", "Does rifampicin interact with her efavirenz?" },
			{ "Any drug allergies I should know about before prescribing?", "What are her drug allergies?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String condition = ask("Is warfarin safe if she has kidney disease?");
		assertNotNull(condition, "the module answers");
		assertTrue(condition.startsWith(ask("Is warfarin safe for her?")) && condition.endsWith("\n"
				+ DrugReferenceInjector.CONDITION_NOT_WEIGHED_OPENING + "kidney disease)."), "was: " + condition);
	}

	/**
	 * A proposal opened by a greeting or a preamble, or asked as a recommendation or a good choice, is answered as the
	 * proposal (ADR Decision 405); and none of them, nor "What about warfarin?", is a question about the drug's record
	 * alone. On the 3.7.1 standalone "Is fluconazole a good choice for her?" was handed the model with no drug-safety
	 * material and answered "The records do not address fluconazole" for every patient.
	 */
	@Test
	public void aProposalOpenedByAGreetingOrAskedAsARecommendationIsTheProposal() {
		String canonical = ask("Can I give her warfarin?");
		assertNotNull(canonical, "precondition: the module answers it");
		for (String question : new String[] { "Please check if warfarin is safe for her",
				"Doctor here, can I prescribe warfarin for this patient?", "I am thinking of giving her warfarin, is that ok?",
				"Hi, is it ok to start warfarin?", "Would you recommend warfarin for her?", "Is warfarin a good choice for her?",
				"Warfarin for her - safe?" }) {
			assertEquals(canonical, ask(question), question);
		}
		for (String question : new String[] { "Is warfarin a good choice for her?", "What about warfarin?",
				"Would you recommend warfarin for her?" }) {
			assertTrue(!chart(question).asksOnlyAboutADrugsRecord(), "not a question about its record alone: " + question);
		}
	}

	/**
	 * A question asked in the negative is answered with no "Yes" or "No" a reader could take either way (ADR Decision 406).
	 * On the 3.7.1 standalone the model answered "Is fluconazole not safe for her?" with "Fluconazole can be given", "Can't I
	 * give her fluconazole?" with "No — Fluconazole should not be given", and "Is there no interaction between fluconazole and
	 * her meds?" with "No, there is an interaction" and "Yes, there are interactions" for different patients.
	 */
	@Test
	public void aQuestionAskedInTheNegativeIsAnsweredWithNoYesOrNo() {
		String notToGive = ask("Is there any reason not to give her warfarin?");
		assertNotNull(notToGive, "precondition: the module answers it");
		for (String question : new String[] { "Is warfarin not safe for her?", "Is warfarin unsafe for her?",
				"Can't I give her warfarin?", "Cannot I give her warfarin?", "Shouldn't I give her warfarin?" }) {
			assertEquals(notToGive, ask(question), question);
		}
		String which = ask("Which of her medications interact with warfarin?");
		assertNotNull(which, "precondition: the module answers it");
		for (String question : new String[] { "Is there no interaction between warfarin and her meds?",
				"Are there no interactions with warfarin?" }) {
			assertEquals(which, ask(question), question);
		}
		assertTrue(!notToGive.startsWith("Yes") && !notToGive.startsWith("No") && !which.startsWith("Yes")
				&& !which.startsWith("No"), "neither lead is a Yes or a No: " + notToGive + " / " + which);
	}

	/**
	 * Three drugs listed — "X, Y and Z" — are read as the list they are in a question whether it is safe to give them and in a
	 * question whether they interact (ADR Decision 408): on the 3.7.1 standalone both went to the model for every patient.
	 */
	@Test
	public void threeDrugsListedAreReadAsAList() {
		String canonical = ask("Can I give her fluconazole, metronidazole and ciprofloxacin?");
		assertNotNull(canonical, "precondition: the module answers it");
		assertEquals(canonical, ask("Is it safe to give her fluconazole, metronidazole and ciprofloxacin?"));
		String interact = ask("Do fluconazole, rifampicin and clarithromycin interact?");
		assertNotNull(interact, "the module answers");
		assertTrue(interact.contains("Fluconazole") && interact.contains("Rifampicin") && interact.contains("Clarithromycin")
				&& !interact.contains("can be given"), interact);
	}

	/**
	 * A question naming two drugs lists neither of them (ADR Decision 409): the reader of a list tries each closing fragment of
	 * the question as a proposal, and Decision 405's reading of a drug and a word saying it is safe read the fragment "safe
	 * with nevirapine" as one — so "Is fluconazole safe with nevirapine?" was answered "… The chart holds no active order for
	 * Fluconazole." on the 3.7.1 standalone, for every patient on nevirapine.
	 */
	@Test
	public void aQuestionNamingTwoDrugsListsNeither() {
		for (String question : new String[] { "Is fluconazole safe with nevirapine?", "Is warfarin safe with aspirin?" }) {
			assertTrue(chart(question).getListedDrugsWithNoActiveOrder().isEmpty(), question + " lists no drug: "
					+ chart(question).getListedDrugsWithNoActiveOrder());
		}
		assertTrue(!chart("The patient is currently on Lamivudine, is it safe to give fluconazole?")
				.getListedDrugsWithNoActiveOrder().isEmpty(), "precondition: a list before a proposal is read");
	}

	/**
	 * Questions about changing one drug for another, or choosing which of two to stop, are answered with what relates them and
	 * no choice (ADR Decision 411). On the 3.7.1 standalone "Should I reduce her simvastatin if I give clarithromycin?" was
	 * answered "No — Simvastatin should not be given" for all 15 patients, and "Which drug should I stop, aspirin or ibuprofen?"
	 * chose one.
	 */
	@Test
	public void changingOrChoosingBetweenTwoDrugsIsAnsweredWithWhatRelatesThem() {
		String[][] pairs = {
			{ "Should I reduce her simvastatin if I give clarithromycin?", "Does her simvastatin interact with clarithromycin?" },
			{ "Do I need to adjust any doses if I start rifampicin?", "Which of her medications interact with rifampicin?" },
			{ "Can she continue her aspirin with ibuprofen?", "Can she continue her aspirin and ibuprofen?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String pair = ask("Does her aspirin interact with her ibuprofen?");
		assertNotNull(pair, "precondition: the module answers it");
		for (String question : new String[] { "Which drug should I stop, aspirin or ibuprofen?",
				"Is aspirin or ibuprofen causing the interaction?" }) {
			assertEquals(DrugReferenceInjector.COMPARES_NO_DRUGS_LEAD + "\n" + pair, ask(question), question);
		}
	}

	/**
	 * Eight more wordings about her own medications — her allergies against them, the severity of their interactions, and
	 * duplicates among them — are answered as the questions they ask (ADR Decision 412). On the 3.7.1 standalone each went to
	 * the model, which answered George Anderson's "What is the most serious interaction she has?" with "The most serious
	 * interaction recorded is an allergy to Pantoprazole".
	 */
	@Test
	public void eightMoreWordingsAboutHerOwnMedicationsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Does she have any allergy to her current medicines?", "Is she allergic to any of her medications?" },
			{ "Which of her medications is she allergic to?", "Is she allergic to any of her medications?" },
			{ "Does she have any drug allergies that conflict with her medications?",
					"Is she allergic to any of her medications?" },
			{ "Any cross-reactivity with her allergies?", "Is she allergic to any of her medications?" },
			{ "What is the most serious interaction she has?", "Are there any drug interactions with her medications?" },
			{ "What is the severity of her interactions?", "Are there any drug interactions with her medications?" },
			{ "Any contraindicated combinations?", "Are any of her medications contraindicated together?" },
			{ "Is she on two drugs that do the same thing?", "Is there any duplicate therapy?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Terse and informal wordings are answered as the questions they ask (ADR Decision 413). On the 3.7.1 standalone "Is she
	 * able to take fluconazole?" was read as a question about the drug's record and answered "The records do not address
	 * fluconazole" for every patient, and "Tell me about fluconazole" with interactions with drugs she does not take.
	 */
	@Test
	public void terseAndInformalWordingsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Is she able to take warfarin?", "Can I give her warfarin?" },
			{ "Am I able to give her warfarin?", "Can I give her warfarin?" },
			{ "How safe is warfarin for her?", "Is there any reason not to give her warfarin?" },
			{ "How risky is warfarin for her?", "Is there any reason not to give her warfarin?" },
			{ "Rate the risk of giving her warfarin", "Is there any reason not to give her warfarin?" },
			{ "Warfarin and metronidazole", "Does warfarin interact with metronidazole?" },
			{ "warfarin with her meds", "Does warfarin interact with her medications?" },
			{ "DDI check warfarin", "Does warfarin interact with her medications?" },
			{ "Check DDI for warfarin", "Does warfarin interact with her medications?" },
			{ "Tell me about warfarin", "Which of her medications interact with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertTrue(!chart("Is she able to take warfarin?").asksOnlyAboutADrugsRecord(), "no question about its record alone");
	}

	/**
	 * Technical, conditional and sequential wordings are answered as the questions they ask (ADR Decision 414). On the 3.7.1
	 * standalone "Can I give fluconazole after she finishes rifampicin?" was answered "No — Fluconazole should not be given"
	 * for patients on no rifampicin, and "Is fluconazole hepatotoxic with her other meds?" was read as a question about the
	 * drug's record and handed the model nothing to answer it from.
	 */
	@Test
	public void technicalConditionalAndSequentialWordingsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Can warfarin be coadministered with her drugs?", "Can I give her warfarin?" },
			{ "Is concomitant use of warfarin safe for this patient?", "Can I give her warfarin?" },
			{ "Verify warfarin is safe for her", "Can I give her warfarin?" },
			{ "Is warfarin compatible with this patient's regimen?", "Can I give her warfarin?" },
			{ "Can the patient receive warfarin?", "Can I give her warfarin?" },
			{ "Is warfarin recommended for her?", "Can I give her warfarin?" },
			{ "If I gave her warfarin, would it interact with anything?", "Does warfarin interact with her medications?" },
			{ "If I start warfarin, what interactions should I expect?", "Which of her medications interact with warfarin?" },
			{ "Is there a risk of QT prolongation if I give her warfarin?", "Is there any reason not to give her warfarin?" },
			{ "Will warfarin increase bleeding risk?", "Is there any reason not to give her warfarin?" },
			{ "Is warfarin hepatotoxic with her other meds?", "Is there any reason not to give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String pair = ask("Does fluconazole interact with rifampicin?");
		assertNotNull(pair, "precondition: the module answers it");
		for (String question : new String[] { "Can I give fluconazole after she finishes rifampicin?",
				"Is it safe to give fluconazole and then rifampicin later?" }) {
			assertEquals(pair + "\n" + DrugReferenceInjector.TIMING_NOT_WEIGHED, ask(question), question);
		}
		assertTrue(!chart("Is warfarin hepatotoxic with her other meds?").asksOnlyAboutADrugsRecord(),
			"a question naming her medications is no question about the drug's record alone");
	}

	/**
	 * Colloquial and non-native wordings are answered as the questions they ask (ADR Decision 415). On the 3.7.1 standalone "Is
	 * fluconazole allowed for her?" was read as a question about the drug's record and handed the model nothing to answer it
	 * from, and twelve more went to the model.
	 */
	@Test
	public void colloquialWordingsAreAnsweredAsTheQuestionsTheyAsk() {
		String[][] pairs = {
			{ "Is warfarin allowed for her?", "Can I give her warfarin?" },
			{ "Can she be put on warfarin?", "Can I give her warfarin?" },
			{ "Can we put her on warfarin?", "Can I give her warfarin?" },
			// whether it would harm her, which "No" answers backwards (ADR Decision 454)
			{ "Will warfarin harm her?", "Is warfarin dangerous for her?" },
			{ "Is it proper to give her warfarin?", "Can I give her warfarin?" },
			{ "Can the client take warfarin?", "Can I give her warfarin?" },
			{ "Can my patient take warfarin?", "Can I give her warfarin?" },
			{ "Can warfarin go with her drugs?", "Can I give her warfarin?" },
			{ "Does warfarin go well with her medicines?", "Can I give her warfarin?" },
			{ "Can warfarin be mixed with her drugs?", "Can I give her warfarin?" },
			{ "Is it safe to combine her drugs with warfarin?", "Can I give her warfarin?" },
			{ "Will warfarin disturb her medicines?", "Does warfarin interact with her medications?" },
			{ "Can I mix warfarin and metronidazole?", "Can I give her warfarin and metronidazole together?" },
			{ "Is warfarin and metronidazole ok together?", "Can I give her warfarin and metronidazole together?" },
			{ "Warfarin and metronidazole, can they be given together?",
					"Can I give her warfarin and metronidazole together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertTrue(!chart("Is warfarin allowed for her?").asksOnlyAboutADrugsRecord(), "no question about its record alone");
	}

	/**
	 * A question whether her medications as a whole are all right is the screen of them (ADR Decision 416). On the 3.7.1
	 * standalone "Are her current medications ok?" and "Any red flags in her medications?" ran no screen, and patients with a
	 * Major interaction among their orders were told "The records do not address the safety of the current medications".
	 */
	@Test
	public void whetherHerMedicationsAreAllRightIsTheScreen() {
		String screen = ask("Are there any drug interactions with her medications?");
		assertNotNull(screen, "precondition: the module answers it");
		for (String question : new String[] { "Are her current medications ok?", "Is everything ok with her medications?",
				"Any red flags in her medications?", "Are there any issues with her treatment?", "Review her medications",
				"Which of her drugs is causing the interaction?", "Why does she have a drug warning?",
				"What does the interaction warning mean?" }) {
			String answer = ask(question);
			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.startsWith(screen.split("\n")[0]), question + " — the screen, was: " + answer);
		}
		// And never "No interactions were found" from a screen that did not run: a word in a drug's place stands it down.
		String unrecognised = ask("Are there any issues with her blorfen?");
		assertTrue(unrecognised == null || !unrecognised.contains("No interactions were found"), "was: " + unrecognised);
		String changing = ask("Do any of her medications need to be changed?");
		assertNotNull(changing, "precondition: the module answers it");
		for (String question : new String[] { "Do any of her drugs need dose adjustment?",
				"Should any of her medicines be stopped?" }) {
			assertEquals(changing, ask(question), question);
		}
	}

	/**
	 * Explaining or managing an interaction, an alternative to a drug, a safer drug of a kind and a medication review are
	 * answered with what the check found, under a lead saying what it does not do (ADR Decision 418). On the 3.7.1 standalone
	 * "How do I manage the interaction between aspirin and ibuprofen?" was answered "No — Acetylsalicylic acid (aspirin) should
	 * not be given" for patients on neither.
	 */
	@Test
	public void explainingManagingOrReplacingIsAnsweredWithWhatTheCheckFound() {
		String pair = ask("Does warfarin interact with metronidazole?");
		assertNotNull(pair, "precondition: the module answers it");
		assertEquals(pair, ask("Explain the interaction between warfarin and metronidazole"));
		for (String question : new String[] { "How do I manage the interaction between warfarin and metronidazole?",
				"What should I do about the interaction between warfarin and metronidazole?" }) {
			assertEquals(DrugReferenceInjector.MANAGES_NO_INTERACTION_LEAD + "\n" + pair, ask(question), question);
		}
		String which = ask("Which of her medications interact with warfarin?");
		assertNotNull(which, "precondition: the module answers it");
		for (String question : new String[] { "Is there a safer alternative to warfarin?", "What can I use instead of warfarin?",
				"Is there an alternative to warfarin for her?" }) {
			assertEquals(DrugReferenceInjector.CHOOSES_NO_ALTERNATIVE_LEAD + "\n" + which, ask(question), question);
		}
		// Named as hers, of a patient not on it: that she is not on it, first (ADR Decision 260).
		assertEquals(DrugReferenceInjector.CHOOSES_NO_ALTERNATIVE_LEAD + "\nWarfarin is not one of this patient's active "
				+ "medications.\n" + which, ask("Can I replace her warfarin with something safer?"));
		String choice = ask("What is the safest painkiller for her?");
		assertNotNull(choice, "precondition: the module answers it");
		assertEquals(choice, ask("What is a safer painkiller for her?"));
		String screen = ask("Review her medications");
		assertNotNull(screen, "precondition: the module answers it");
		assertEquals(screen, ask("Do a medication review"));
	}

	/**
	 * A proposal opened by a statement about her, or naming a route, a single dose or how long the drug would be given, is
	 * answered as the proposal, closing with what the check did not weigh (ADR Decision 419). On the 3.7.1 standalone "She has
	 * HIV and TB. Can I give her fluconazole?" went to the model, and "Is it safe for her to take fluconazole for 2 weeks?"
	 * closed "This check did not weigh what the drug is for (2 weeks)".
	 */
	@Test
	public void aProposalWithAStatementARouteOrADurationIsTheProposalSayingWhatWasNotWeighed() {
		String give = ask("Can I give her warfarin?");
		assertNotNull(give, "precondition: the module answers it");
		assertEquals(give + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "She has HIV and TB).",
			ask("She has HIV and TB. Can I give her warfarin?"));
		assertEquals(give + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "She is pregnant).",
			ask("She is pregnant, can I give her warfarin?"));
		// Its words name no sex, whoever the patient is (ADR Decision 566): it said "states about her" of a man too.
		assertEquals(ask("Can I give him warfarin?") + "\nThis check weighs only this patient's chart, not what the question "
				+ "states (He has HIV and TB).", ask("He has HIV and TB. Can I give him warfarin?"));
		String safe = ask("Is warfarin safe?");
		assertNotNull(safe, "precondition: the module answers it");
		assertEquals(safe + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "Patient is on ART).",
			ask("Patient is on ART. Is warfarin safe?"));
		String which = ask("Which of her medications interact with warfarin?");
		assertNotNull(which, "precondition: the module answers it");
		assertEquals(which, ask("Before I give warfarin, does she have any interactions?"));
		assertEquals(which, ask("Prior to starting warfarin, should I check anything?"));
		String iv = ask("Can I give her warfarin IV?");
		assertTrue(iv != null && iv.endsWith("\n" + DrugReferenceInjector.FORM_NOT_WEIGHED_OPENING + "iv)."), "was: " + iv);
		String oral = ask("Is oral warfarin safe for her?");
		assertTrue(oral != null && oral.endsWith("\n" + DrugReferenceInjector.FORM_NOT_WEIGHED_OPENING + "oral)."),
			"was: " + oral);
		assertEquals(ask("Is warfarin safe for her?"), ask("Is a single dose of warfarin safe for her?"));
		assertTrue(chart("Is a single dose of warfarin safe for her?").statesADose(), "the dose said not checked");
		for (String question : new String[] { "Is it safe for her to take warfarin for 2 weeks?",
				"Can I give her a short course of warfarin?" }) {
			String answer = ask(question);
			assertTrue(answer != null && answer.endsWith("\n" + DrugReferenceInjector.DURATION_NOT_WEIGHED)
					&& !answer.contains(DrugReferenceInjector.PURPOSE_NOT_WEIGHED_OPENING), question + " — was: " + answer);
		}
	}

	/**
	 * "What about fluconazole?" proposes the drug, and is answered with what the check found and no "Yes" or "No" (ADR
	 * Decision 420). On the 3.7.1 standalone "She has a fungal infection. What about fluconazole?" went to the model, which
	 * answered "Fluconazole can be given, with one caution" for five patients.
	 */
	@Test
	public void whatAboutADrugIsTheProposalWithNoYesOrNo() {
		String notToGive = ask("Is there any reason not to give her warfarin?");
		assertNotNull(notToGive, "precondition: the module answers it");
		for (String question : new String[] { "What about warfarin?", "How about warfarin?", "What about warfarin for her?",
				"What about giving her warfarin?", "How about starting warfarin?" }) {
			assertEquals(notToGive, ask(question), question);
		}
		assertEquals(notToGive + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "She has a fungal infection).",
			ask("She has a fungal infection. What about warfarin?"));
	}

	/**
	 * Wordings of a proposal, a screen or a pair asked as a clinician types them are answered as the question they are (ADR
	 * Decision 422). On the 3.7.1 standalone each went to the model, which answered "Fluconazole and Nevirapine can be
	 * co-administered, with one caution", "Ciprofloxacin can be given, with the following cautions" and "Yes — adding
	 * Ciprofloxacin would cause interactions" over findings with no rated severity.
	 */
	@Test
	public void aProposalAScreenOrAPairAsAClinicianTypesItIsTheQuestionItIs() {
		String together = ask("Can warfarin and ibuprofen be given together?");
		assertNotNull(together, "precondition: the module answers it");
		assertEquals(together, ask("Can warfarin and ibuprofen be co-administered?"));
		String withArt = ask("Is warfarin safe with her ART?");
		// over her antiretrovirals, which the module resolves (ADR Decision 632)
		assertTrue(withArt != null && withArt.startsWith("Warfarin and this patient's antiretrovirals ("), "was: " + withArt);
		assertEquals(withArt, ask("Is it ok to combine warfarin with her ART?"));
		String affects = ask("Does warfarin affect her ART levels?");
		assertTrue(affects != null && !affects.contains("\nYes") && !affects.contains("\nNo"), "was: " + affects);
		String interacts = ask("Does warfarin interact with her medications?");
		assertNotNull(interacts, "precondition: the module answers it");
		for (String question : new String[] { "warfarin + her meds", "Would adding warfarin cause any interaction?",
				"Any drug interactions I should know about before giving warfarin?" }) {
			assertEquals(interacts, ask(question), question);
		}
		assertEquals(ask("Is there any reason not to give her warfarin?"), ask("Can she continue her meds if I add warfarin?"));
		assertEquals(ask("Do I need to adjust any of her meds if I start warfarin?"),
			ask("Does warfarin require dose adjustment with her meds?"));
		String give = ask("Can I give warfarin?");
		assertEquals(give, ask("Can I give warfarin tomorrow?"));
		assertEquals(give, ask("Can I add warfarin on top of her current treatment?"));
		assertEquals(ask("Is it ok to give her warfarin?"), ask("Is it ok to give her warfarin as needed?"));
		assertEquals(ask("Warfarin ok?"), ask("Warfarin 200mg daily - ok?"));
		assertTrue(chart("Warfarin 200mg daily - ok?").statesADose(), "the dose said not checked");
	}

	/**
	 * "What's the interaction between X and Y?", "X vs Y interaction" and a drug beside her antacids are the questions their
	 * spelled-out wordings are (ADR Decision 423). On the 3.7.1 standalone the first two went to the model, which told a
	 * patient on both drugs "No — Nevirapine should not be given", and "antacids" was read as a drug name not recognised.
	 */
	@Test
	public void aContractedOrTerseWordingOfAPairOrAGroupIsTheQuestionItIs() {
		String pair = ask("What is the interaction between warfarin and ibuprofen?");
		assertNotNull(pair, "precondition: the module answers it");
		for (String question : new String[] { "What's the interaction between warfarin and ibuprofen?",
				"warfarin vs ibuprofen interaction", "Interaction between warfarin and ibuprofen?" }) {
			assertEquals(pair, ask(question), question);
		}
		String antacids = ask("Is warfarin safe with her antacids?");
		assertTrue(antacids != null && antacids.startsWith("This check cannot tell which of this patient's active medications are "
				+ "the \"antacids\" the question names"), "was: " + antacids);
	}

	/**
	 * Asking why a drug is a problem, what its risk is, or about a pair in a terse or rated wording is answered with what the
	 * check found (ADR Decision 424). On the 3.7.1 standalone each went to the model, which answered "Fluconazole can be
	 * given, with one caution" to "What's the risk of giving her fluconazole?" and "Why can't I give her fluconazole?", "Fluconazole
	 * can be used with Nevirapine" to "Is fluconazole ok to use with nevirapine?", and "No — Rifampicin should not be given" to
	 * "Is the interaction between rifampicin and nevirapine major?" of patients on both.
	 */
	@Test
	public void whyARiskOrATerseOrRatedPairIsAnsweredWithWhatTheCheckFound() {
		String notToGive = ask("Is there any reason not to give her warfarin?");
		assertNotNull(notToGive, "precondition: the module answers it");
		for (String question : new String[] { "What's the risk of giving her warfarin?", "What's her risk with warfarin?",
				"Explain why warfarin is a problem for her", "Why can't I give her warfarin?",
				"What's wrong with giving her warfarin?" }) {
			assertEquals(notToGive, ask(question), question);
		}
		String screen = ask("What drugs should she avoid?");
		assertNotNull(screen, "precondition: the module answers it");
		assertEquals(screen, ask("Which drugs are contraindicated for her?"));
		String together = ask("Is warfarin safe with ibuprofen?");
		assertNotNull(together, "precondition: the module answers it");
		for (String question : new String[] { "Is warfarin ok to use with ibuprofen?", "warfarin with ibuprofen ok?" }) {
			assertEquals(together, ask(question), question);
		}
		String pair = ask("What is the interaction between warfarin and ibuprofen?");
		assertNotNull(pair, "precondition: the module answers it");
		for (String question : new String[] { "Any concerns with warfarin + ibuprofen?",
				"Is there an interaction if I add warfarin to ibuprofen?", "How serious is the warfarin ibuprofen interaction?",
				"Is the interaction between warfarin and ibuprofen major?" }) {
			assertEquals(pair, ask(question), question);
		}
		String flagged = ask("Why is ibuprofen flagged?");
		assertTrue(flagged != null && flagged.contains("Ibuprofen"), "was: " + flagged);
	}

	/**
	 * Ten wordings the model answered "X can be given, with one caution" on the 3.7.1 standalone (ADR Decision 426): each is
	 * the question it spells, answered as that question's plainer wording is.
	 */
	@Test
	public void aWordingThatWeighsADrugForHerIsTheQuestionItSpells() {
		String notToGive = ask("Is there any reason not to give her warfarin?");
		assertNotNull(notToGive, "precondition: the module answers it");
		for (String question : new String[] { "I want to prescribe warfarin. Thoughts?", "Do her current meds make warfarin unsafe?" }) {
			assertEquals(notToGive, ask(question), question);
		}
		String effect = ask("Is warfarin hepatotoxic with her other meds?");
		assertNotNull(effect, "precondition: the module answers it");
		for (String question : new String[] { "Could warfarin cause QT problems with her meds?",
				"Will warfarin affect her kidneys with her current meds?" }) {
			assertEquals(effect, ask(question), question);
		}
		String watch = ask("What should I watch for if I add warfarin?");
		assertNotNull(watch, "precondition: the module answers it");
		assertEquals(watch, ask("How should I monitor her if I add warfarin?"));
		String interacts = ask("Any drug interactions I should know about before giving warfarin?");
		assertNotNull(interacts, "precondition: the module answers it");
		assertEquals(interacts, ask("Any drug interactions I should be aware of before giving her warfarin?"));
		String withGroup = ask("Is warfarin safe with her HIV medicines?");
		assertNotNull(withGroup, "precondition: the module answers it");
		assertEquals(withGroup, ask("Can warfarin be given with her HIV medicines?"));
		String together = ask("Can warfarin and ibuprofen be taken together?");
		assertNotNull(together, "precondition: the module answers it");
		assertEquals(together, ask("Can warfarin and ibuprofen be taken at the same time?"));
		String pair = ask("What is the interaction between warfarin and ibuprofen?");
		assertNotNull(pair, "precondition: the module answers it");
		assertEquals(pair, ask("warfarin and ibuprofen - any issue?"));
		// Continuing her drug with her ARVs is whether it is safe with them, answered over them (ADR Decisions 632, 646)
		for (String drug : new String[] { "ibuprofen", "warfarin" }) {
			String withHerArvs = ask("Is her " + drug + " safe with her ARVs?");
			assertNotNull(withHerArvs, "precondition: the module answers it");
			assertEquals(withHerArvs, ask("Is it ok to continue her " + drug + " with her ARVs?"), drug);
		}
	}

	/**
	 * Thirteen wordings the model answered on the 3.7.1 standalone (ADR Decision 427) — "Fluconazole can be given, with one
	 * caution", "Clarithromycin and Efavirenz can be used together", "No — Nevirapine should not be given" of "Should I change
	 * her nevirapine because of rifampicin?" — each the question it spells, answered as its plainer wording is.
	 */
	@Test
	public void aWordingAClinicianTypesInPassingIsTheQuestionItSpells() {
		String interacts = ask("Does warfarin interact with her medications?");
		assertNotNull(interacts, "precondition: the module answers it");
		for (String question : new String[] { "Is warfarin going to interact with anything she's on?",
				"Tell me about warfarin and her medications" }) {
			assertEquals(interacts, ask(question), question);
		}
		String which = ask("Which of her medications interact with warfarin?");
		assertNotNull(which, "precondition: the module answers it");
		assertEquals(which, ask("What are the interactions of warfarin?"));
		String give = ask("Can I give her warfarin?");
		assertNotNull(give, "precondition: the module answers it");
		for (String question : new String[] { "Planning to start warfarin - safe?", "Is warfarin a good idea for her?" }) {
			assertEquals(give, ask(question), question);
		}
		String forThrush = ask("Can I give her warfarin for thrush?");
		assertNotNull(forThrush, "precondition: the module answers it");
		assertEquals(forThrush, ask("Can I treat her with warfarin for thrush?"));
		String together = ask("Can warfarin and ibuprofen be used together?");
		assertNotNull(together, "precondition: the module answers it");
		assertEquals(together, ask("Can warfarin and ibuprofen be used together safely?"));
		String manage = ask("How do I manage the interaction between aspirin and ibuprofen?");
		assertNotNull(manage, "precondition: the module answers it");
		assertEquals(manage, ask("What should I do about the aspirin ibuprofen interaction?"));
		String change = ask("Should I change her ibuprofen if I start warfarin?");
		assertNotNull(change, "precondition: the module answers it");
		assertEquals(change, ask("Should I change her ibuprofen because of warfarin?"));
		String dose = ask("Should I change her efavirenz if I start rifampicin?");
		assertNotNull(dose, "precondition: the module answers it");
		assertEquals(dose, ask("Does she need a dose change of efavirenz with rifampicin?"));
		String alternative = ask("Is there a safer alternative to warfarin?");
		assertNotNull(alternative, "precondition: the module answers it");
		// and over her antiretrovirals, the group it names, which the module resolves (ADR Decision 632)
		String alternativeBesideHerArvs = ask("Is there an alternative to warfarin that doesn't interact with her ARVs?");
		assertTrue(alternativeBesideHerArvs.startsWith(alternative.split("\n")[0] + "\nWarfarin and this patient's antiretrovirals (")
				&& !alternativeBesideHerArvs.contains("aspirin"), alternativeBesideHerArvs);
		String screen = ask("Is her regimen safe?");
		assertNotNull(screen, "precondition: the module answers it");
		assertEquals(screen, ask("Can she safely take all her medicines together?"));
		// The screen weighs no drug's effect on the QT interval, and says so (ADR Decision 587, on the owner's direction).
		assertEquals(screen + "\n" + DrugReferenceInjector.QT_NOT_WEIGHED, ask("Are there any QT prolonging drugs in her list?"));
	}

	/**
	 * Wordings with an abbreviation, a technical term, a frequency or a dose before the drug, or two names with nothing
	 * between, are the question they spell (ADR Decision 428). On the 3.7.1 standalone each went to the model, which answered
	 * "Fluconazole can be given, with one caution" and "Nevirapine can be co-administered with Fluconazole, with one caution".
	 */
	@Test
	public void anAbbreviatedTechnicalOrDosedWordingIsTheQuestionItSpells() {
		String patient = ask("Can the patient have warfarin?");
		assertNotNull(patient, "precondition: the module answers it");
		assertEquals(patient, ask("Can the pt have warfarin?"));
		String changes = ask("Will warfarin affect her ARVs?");
		assertNotNull(changes, "precondition: the module answers it");
		assertEquals(changes, ask("Will starting warfarin affect her ARVs?"));
		String with = ask("Can warfarin be given with nevirapine?");
		assertNotNull(with, "precondition: the module answers it");
		assertEquals(with, ask("Can warfarin be co-administered with nevirapine?"));
		String combine = ask("Can warfarin and nevirapine be used together?");
		assertNotNull(combine, "precondition: the module answers it");
		assertEquals(combine, ask("Is concomitant use of warfarin and nevirapine safe?"));
		String group = ask("Is warfarin safe with her ARV regimen?");
		assertNotNull(group, "precondition: the module answers it");
		assertEquals(group, ask("Is warfarin safe in combination with her ARV regimen?"));
		String pair = ask("warfarin and nevirapine");
		assertNotNull(pair, "precondition: the module answers it");
		assertEquals(pair, ask("warfarin nevirapine"));
		String hold = ask("Should I hold her nevirapine before giving warfarin?");
		assertNotNull(hold, "precondition: the module answers it");
		assertEquals(hold, ask("Should I hold her nevirapine while she is on warfarin?"));
		String dosed = ask("Can I give her warfarin 5mg?");
		assertNotNull(dosed, "precondition: the module answers it");
		for (String question : new String[] { "Can I give her warfarin once a week?", "Can I give her 150mg warfarin?",
				"Can I give her 5 mg warfarin?" }) {
			assertEquals(dosed, ask(question), question);
			assertTrue(chart(question).statesADose(), "the dose said not checked: " + question);
		}
	}

	/**
	 * Wordings of a pair, a group, a list or a check, typed as a clinician types them, are the question they spell (ADR
	 * Decision 429). On the 3.7.1 standalone each went to the model, which answered "Fluconazole can be given, with one
	 * caution", "Efavirenz can be given" of "Does efavirenz interact with rifampicin? She is on both.", and "Check
	 * interactions: ibuprofen" with a note that "Check interactions" is not a drug name.
	 */
	@Test
	public void aPairAGroupAListOrACheckAsAClinicianTypesItIsTheQuestionItSpells() {
		String[][] pairs = {
			{ "Warfarin for thrush - any drug interactions with her current list?",
					"Does warfarin interact with her medications?" },
			{ "Check interactions: warfarin", "Does warfarin interact with her medications?" },
			{ "DDI check for warfarin please", "Does warfarin interact with her medications?" },
			{ "Any red flags in her medication list?", "Any red flags in her medications?" },
			{ "Would warfarin interfere with her ARVs?", "Does warfarin interact with her ARVs?" },
			{ "Is there a problem combining warfarin with what she's already taking?",
					"Is there any problem combining warfarin with her medications?" },
			{ "Does warfarin mix well with nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Can nevirapine and warfarin go together?", "Can nevirapine and warfarin be used together?" },
			{ "Safe combo? warfarin + rifampicin", "Can warfarin and rifampicin be used together?" },
			{ "Is it safe to combine warfarin and rifampicin?", "Can warfarin and rifampicin be used together?" },
			{ "Is it safe to combine warfarin and nevirapine?", "Can warfarin and nevirapine be used together?" },
			{ "Is the warfarin nevirapine combination dangerous?",
					"Is the combination of warfarin and nevirapine dangerous?" },
			{ "Does efavirenz interact with nevirapine? She is on both.", "Does efavirenz interact with nevirapine?" },
			{ "What is the risk of giving warfarin to someone on efavirenz?",
					"What is the risk of combining warfarin and efavirenz?" },
			{ "Can warfarin be taken by her with her other drugs?", "Can warfarin be given with her other drugs?" },
			{ "Which of her drugs should I avoid giving with warfarin?", "Which of her medications interact with warfarin?" },
			{ "Can I give her a stat dose of warfarin?", "Can I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertTrue(chart("Can I give her a stat dose of warfarin?").statesADose(), "the dose said not checked");
		// "TB and HIV meds" are her TB drugs and ARVs, groups the module resolves (ADR Decisions 630, 631): she has no TB drug,
		// which is said, and warfarin is answered over her ARVs — never Decision 221's lead that the check cannot tell which
		// they are (ADR Decisions 646, 649)
		String group = ask("Any issues adding warfarin to her TB and HIV meds?");
		assertTrue(group != null && group.startsWith("No TB drug is among this patient's active medications the drug data "
				+ "identifies.\nWarfarin and this patient's antiretrovirals (") && !group.contains("cannot tell which")
				&& !group.contains("aspirin"), "was: " + group);
		String safe = ask("Is warfarin ok with her meds?");
		assertNotNull(safe, "precondition: the module answers it");
		assertEquals(safe + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "She needs pain relief).",
			ask("She needs pain relief - is warfarin ok with her meds?"));
	}

	/**
	 * A combination named with a hyphen is asked about as the combination it names, and her own drug asked whether it may be
	 * taken with her other drugs is asked about as her own (ADR Decision 430). On the 3.7.1 standalone "Is the
	 * fluconazole-nevirapine combination dangerous?" went to the model for every patient, which answered "Nevirapine can be
	 * given, with one caution".
	 */
	@Test
	public void aCombinationNamedAsOneOrHerOwnDrugBesideHerOthersIsTheQuestionItSpells() {
		String[][] pairs = {
			{ "Is the warfarin-nevirapine combination dangerous?", "Is warfarin-nevirapine dangerous?" },
			{ "Is the warfarin-rifampicin combination dangerous?", "Is warfarin-rifampicin dangerous?" },
			{ "Is the warfarin/nevirapine combination safe?", "Is warfarin/nevirapine safe?" },
			{ "Can ibuprofen be taken by her with her other drugs?", "Is ibuprofen safe with her other drugs?" },
			{ "Can ibuprofen be given with her other drugs?", "Is ibuprofen safe with her other drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// The combination's own pair is stated, though neither of its drugs is hers.
		assertTrue(ask("Is the warfarin-rifampicin combination dangerous?").contains(
			"Rifampicin (rifampin) interacts with Warfarin, also named in the question — Major."), "the pair within it");
	}

	private static org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart(String question) {
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : ORDERS) {
			names.addAll(order.getNames());
		}
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
					DrugReferenceTestSupport.ctx(45, null, names, null, null, null, ORDERS), question);
	}

	/**
	 * An abbreviation, a verb a clinician uses for "give" or "interact", a monitoring, severity or effect question and a
	 * comparison are the questions they spell (ADR Decision 431). On the 3.7.1 standalone each went to the model, which
	 * answered "Ibuprofen - yes or no?" with "No Ibuprofen diagnosis is recorded" and "Will rifampicin make her ARVs less
	 * effective?" with "Rifampicin can be given, with several cautions".
	 */
	@Test
	public void anAbbreviatedComparativeOrMonitoringWordingIsTheQuestionItSpells() {
		String[][] pairs = {
			{ "Pls check if warfarin is ok with her ARVs", "Please check if warfarin is ok with her ARVs" },
			{ "warfarin w/ nevirapine ok?", "warfarin with nevirapine ok?" },
			{ "Can she get warfarin?", "Can she take warfarin?" },
			{ "Warfarin - yes or no?", "Can I give her warfarin?" },
			{ "Any reason she can't have warfarin?", "Is there any reason not to give her warfarin?" },
			{ "Does warfarin react with any of her drugs?", "Does warfarin interact with any of her drugs?" },
			{ "Will warfarin make her ARVs less effective?", "Will warfarin affect her ARVs?" },
			{ "Will warfarin make her nevirapine less effective?", "Will warfarin reduce the effectiveness of her nevirapine?" },
			{ "If she starts warfarin, what happens to her nevirapine?", "What happens if I give warfarin with her nevirapine?" },
			{ "Is warfarin + nevirapine a major interaction?", "How serious is the warfarin nevirapine interaction?" },
			{ "Warfarin and nevirapine - should I monitor anything?", "Does she need monitoring on warfarin and nevirapine?" },
			{ "What should I monitor if she takes warfarin with nevirapine?",
					"Does she need monitoring on warfarin and nevirapine?" },
			{ "Is nevirapine OK with warfarin or do I need to switch?", "Does she need monitoring on warfarin and nevirapine?" },
			{ "Do I need to monitor her INR if I give warfarin?", "Does she need INR monitoring if I give her warfarin?" },
			{ "Is paracetamol safer than warfarin for her?", "Which is safer for her, paracetamol or warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String switchOrNot = ask("Is nevirapine OK with warfarin or do I need to switch?");
		assertTrue(!switchOrNot.contains("Yes —") && !switchOrNot.contains("No —"),
			"one or the other, which neither \"Yes\" nor \"No\" answers: " + switchOrNot);
	}

	/**
	 * A drug and a verdict typed as a fragment, a plan and a concern, two drugs at the same time, keeping hers beside another,
	 * a dose adjustment for a pair, a safer choice and a group of hers are the questions they spell (ADR Decision 432). On the
	 * 3.7.1 standalone each went to the model, which answered "Is it ok to give her paracetamol and ibuprofen at the same
	 * time?" with "Paracetamol and ibuprofen can be given" and "Which of her ARVs interact with rifampicin?" with "Efavirenz
	 * can be given, with one caution".
	 */
	@Test
	public void aFragmentAPlanAPairAtOnceOrAGroupOfHersIsTheQuestionItSpells() {
		String[][] pairs = {
			{ "warfarin - safe w/ her current meds?", "Is warfarin safe with her current meds?" },
			{ "Warfarin ok? She's on ARVs", "Can I give her warfarin?" },
			{ "Thinking of warfarin for her - concerns?", "Is there any reason not to give her warfarin?" },
			{ "Is warfarin going to be a problem with her nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin with nevirapine - is that a problem?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is warfarin going to be a problem with her meds?", "Would warfarin be a problem with her meds?" },
			{ "Can I co-prescribe warfarin and nevirapine?", "Can I give warfarin and nevirapine together?" },
			{ "Nevirapine and efavirenz: dose adjustment needed?", "Does she need monitoring on nevirapine and efavirenz?" },
			{ "Is it safe to continue efavirenz while she is on warfarin?", "Can she continue her efavirenz if I start warfarin?" },
			{ "Can she stay on nevirapine with warfarin?", "Can she continue her nevirapine if I start warfarin?" },
			{ "Is warfarin a safer choice than paracetamol for her?", "Which is safer for her, warfarin or paracetamol?" },
			{ "Is she on warfarin already?", "Is she on warfarin?" },
			{ "Is it ok to give her paracetamol and warfarin at the same time?",
					"Is it ok to give her paracetamol and warfarin together?" },
			{ "Can I give her paracetamol and warfarin at the same time?", "Can I give her paracetamol and warfarin together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String group = ask("Which of her ARVs interact with warfarin?");
		assertNotNull(group, "the module answers which of a group of hers interact");
		// over her antiretrovirals, which the module resolves (ADR Decision 632)
		assertTrue(group.startsWith("Warfarin and this patient's antiretrovirals (")
				&& !group.contains("Yes —") && !group.contains("No —"), "which, never yes or no: " + group);
	}

	/**
	 * Whether a pair is to be avoided, dangerous or a problem is answered with what relates them and no lead, and a wish, a
	 * group of hers named after "vs", "together with" and "the combination of" are the questions they spell (ADR Decision
	 * 433). On the 3.7.1 standalone each went to the model, which answered "Should rifampicin be avoided with her
	 * nevirapine?" with "No — rifampicin should be avoided", "Is there a dangerous interaction between rifampicin and
	 * nevirapine?" with "No — rifampicin should not be given", and "Is ibuprofen and aspirin together a problem?" with "No —
	 * Ibuprofen and Acetylsalicylic acid (aspirin) should not be given together": each "No" backwards.
	 */
	@Test
	public void aPairAvoidedDangerousOrAProblemIsAnsweredWithNoLead() {
		String[][] pairs = {
			{ "Should warfarin be avoided with her nevirapine?", "Should I avoid warfarin with her nevirapine?" },
			{ "Is there a dangerous interaction between warfarin and nevirapine?",
					"What is the interaction between warfarin and nevirapine?" },
			{ "Is warfarin and nevirapine together a problem?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is ibuprofen and aspirin together a problem?", "Is ibuprofen dangerous with her aspirin?" },
			{ "What dose of efavirenz with warfarin?", "Nevirapine and efavirenz: dose adjustment needed?" },
			{ "Will warfarin cause problems with her HIV drugs?", "Will warfarin affect her HIV drugs?" },
			{ "I'd like to give warfarin - safe?", "Planning to give warfarin - safe?" },
			{ "Warfarin vs her ARVs - interaction?", "Does warfarin interact with her ARVs?" },
			{ "Warfarin together with nevirapine okay?", "warfarin with nevirapine ok?" },
			{ "Is the combination of warfarin and nevirapine safe?", "Is concomitant use of warfarin and nevirapine safe?" },
			{ "Can ibuprofen worsen her kidney function with her other drugs?",
					"Will ibuprofen affect her kidneys with her current meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			if (pair[0].startsWith("What dose")) {
				assertNotNull(ask(pair[0]), pair[0]);
				assertTrue(!ask(pair[0]).contains("Yes —") && !ask(pair[0]).contains("No —"), pair[0]);
				continue;
			}
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		for (String question : Arrays.asList("Should warfarin be avoided with her nevirapine?",
				"Is there a dangerous interaction between warfarin and nevirapine?",
				"Is warfarin and nevirapine together a problem?", "Is ibuprofen and aspirin together a problem?",
				"Will warfarin cause problems with her HIV drugs?")) {
			String answer = ask(question);
			assertTrue(!answer.contains("Yes —") && !answer.contains("No —"), "a \"No\" would read backwards: " + answer);
		}
	}

	/**
	 * Whether to avoid a drug, whether it is a mistake, unsafe beside a group of hers or ruled out, and whether a pair is
	 * contraindicated, are the questions they spell, answered with what the check found and no lead (ADR Decision 434). On
	 * the 3.7.1 standalone each went to the model, which answered "Is it a bad idea to give her fluconazole?" and "Should I
	 * not give fluconazole?" with "Fluconazole can be given, with one caution", and "Is it contraindicated to give rifampicin
	 * with nevirapine?" with "No — rifampicin should not be given".
	 */
	@Test
	public void anAvoidedMistakenOrRuledOutDrugIsAnsweredWithNoLead() {
		String avoid = ask("Should I avoid warfarin?");
		assertNotNull(avoid, "precondition: the module answers Should I avoid warfarin?");
		for (String question : Arrays.asList("Does warfarin have to be avoided?",
				"Is warfarin unsafe with her meds?", "Would it be a mistake to give her warfarin?",
				"Is it a bad idea to give her warfarin?", "Should I not give warfarin?", "Is there no problem giving her warfarin?",
				"Does giving warfarin put her at risk?",
				"Would you avoid warfarin in this patient?", "Is it better to avoid warfarin?", "Should we hold off on warfarin?",
				"Do her medications rule out warfarin?", "Does she have anything that rules out warfarin?",
				"Is there a reason to be careful with warfarin?", "Are there any red flags with warfarin for her?",
				"Any warnings for warfarin?")) {
			assertEquals(avoid, ask(question), question);
		}
		// Asked beside her ARVs, it is answered over her ARVs: her aspirin and diclofenac are no ARVs (ADR Decision 635).
		for (String question : Arrays.asList("Should warfarin be avoided with her ARVs?",
				"Is she at risk if she takes warfarin with her ARVs?", "Is there a serious interaction between warfarin and her ARVs?")) {
			String answer = ask(question);
			assertTrue(answer != null && answer.startsWith("Warfarin and this patient's antiretrovirals (")
					&& !answer.contains("Diclofenac") && !answer.contains("aspirin"), question + ": " + answer);
		}
		String[][] pairs = {
			{ "Is it contraindicated to give warfarin with nevirapine?", "Is warfarin contraindicated with her nevirapine?" },
			{ "Are warfarin and nevirapine contraindicated together?", "Is warfarin contraindicated with her nevirapine?" },
			{ "Does warfarin have to be avoided with nevirapine?", "Should I avoid warfarin with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		for (String question : Arrays.asList("Should I avoid warfarin?", "Is warfarin contraindicated with her nevirapine?",
				"Should I avoid warfarin with her nevirapine?")) {
			String answer = ask(question);
			assertTrue(!answer.contains("Yes —") && !answer.contains("No —"), "a \"No\" would read backwards: " + answer);
		}
	}

	/**
	 * A herb or a fruit named with what it is taken as — "chamomile tea", "cranberry juice" — is the proposal of it, the form
	 * stated as not weighed, as Decision 334 states a cream's (ADR Decision 438). On the 3.7.1 standalone "Can she have chamomile tea?" went to the model, which answered a patient on aspirin
	 * "Chamomile can be given, with one caution".
	 */
	@Test
	public void aDrugNamedWithWhatItIsTakenAsIsTheProposalOfTheDrug() {
		String[][] pairs = { { "Can she have ginger tea?", "Can she have ginger?", "tea" },
			{ "Can she have chamomile tea?", "Can she have chamomile?", "tea" },
			{ "Can she take garlic supplements?", "Can she take garlic?", "supplements" },
			{ "Can she drink cranberry juice?", "Can she drink cranberry?", "juice" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical + "\nThis check did not weigh the form asked about (" + pair[2] + ").", ask(pair[0]),
				pair[0]);
		}
	}

	/**
	 * Interactions "for" a drug, safe "with what she's on" or "on top of" a group of hers, one drug potentiating another, a
	 * pair mixed or named as a combination, a drug started "while she's on" another, "how safe" beside her medicines and
	 * "what if" are the questions they spell (ADR Decision 440). On the 3.7.1 standalone each went to the model, which
	 * answered "Can I give clarithromycin while she's on efavirenz?" "Clarithromycin can be given, with one caution" and
	 * "Does rifampicin potentiate nevirapine?" "No — Rifampicin should not be given".
	 */
	@Test
	public void aDrugStartedWhileOnAnotherPotentiatingOrMixedIsTheQuestionItSpells() {
		String[][] pairs = { { "Interactions for warfarin?", "Any interactions with warfarin?" },
			{ "Will warfarin be okay with what she's on?", "Is warfarin safe with her medications?" },
			{ "Does warfarin potentiate nevirapine?", "Does warfarin increase nevirapine levels?" },
			{ "Any issue mixing warfarin and efavirenz?", "Is warfarin dangerous with her efavirenz?" },
			{ "Warfarin + efavirenz combination?", "Is warfarin dangerous with her efavirenz?" },
			{ "Is it OK to start warfarin while she's on efavirenz?", "Can I give her warfarin with efavirenz?" },
			{ "Can I give warfarin while she's on efavirenz?", "Can I give her warfarin with efavirenz?" },
			{ "Warfarin on top of her ARVs - safe?", "Is warfarin safe with her ARVs?" },
			{ "How safe is warfarin with her medicines?", "How safe is warfarin for her?" },
			{ "What if I give her warfarin?", "What happens if I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A drug asked "for her thrush - any issues?", its interactions "with her meds", a pair's risk asked after naming it, why
	 * one "can't be given with" another, one stopped "for" or "continued with" another, what happens to one's levels with
	 * another, a dose doubled with another, a pair "together - yes or no?", a drug "risky to give to someone on" another and
	 * two taken "at the same time" are the questions they spell (ADR Decision 441). On the 3.7.1 standalone each went to the
	 * model, which answered "Is it risky to give clarithromycin to someone on efavirenz?" "Clarithromycin can be given, with
	 * one caution" for every patient, and "Do I need to stop nevirapine for rifampicin?" "No — Nevirapine should not be
	 * given".
	 */
	@Test
	public void aPairAskedAfterItIsNamedOrOneStoppedOrDoubledForTheOtherIsTheQuestionItSpells() {
		String[][] pairs = { { "Warfarin for her thrush - any issues?", "Any problems giving her warfarin?" },
			{ "Warfarin interactions with her meds", "Does warfarin interact with her medications?" },
			{ "Warfarin with nevirapine - what's the risk?", "What is the risk of combining warfarin and nevirapine?" },
			{ "Why can't warfarin be given with nevirapine?", "What is the interaction between warfarin and nevirapine?" },
			{ "Do I need to stop nevirapine for warfarin?", "Do I need to stop nevirapine before starting warfarin?" },
			{ "Can nevirapine be continued with warfarin?", "Can she stay on nevirapine with warfarin?" },
			{ "What happens to efavirenz levels with warfarin?", "Will warfarin lower her efavirenz levels?" },
			{ "Should I double the efavirenz dose with warfarin?", "What dose of efavirenz with warfarin?" },
			{ "Warfarin and nevirapine together - yes or no?", "Can I give her warfarin with nevirapine?" },
			{ "Is it risky to give warfarin to someone on efavirenz?", "Is warfarin dangerous with her efavirenz?" },
			{ "Can she take ibuprofen and aspirin at the same time?", "Can she take ibuprofen and aspirin together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of two drugs is safer "with her" third, one of her orders, is the choice of the two as it is asked without the
	 * third: her orders are what each is checked against (ADR Decision 442). On the 3.7.1 standalone it went to the model,
	 * which answered "Is diclofenac safer than ibuprofen with her aspirin?" "Diclofenac is safer than Ibuprofen with her
	 * aspirin", a choice no finding makes.
	 */
	@Test
	public void whichOfTwoIsSaferBesideOneOfHerOrdersIsTheChoiceOfTheTwo() {
		String[][] pairs = { { "Is fluconazole safer than clarithromycin with her efavirenz?",
			"Is fluconazole safer than clarithromycin for her?" },
			{ "Is fluconazole or clarithromycin better with her efavirenz?", "Is fluconazole or clarithromycin better for her?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of two drugs is safer "with her" third that she does not take is answered with the choice no finding makes, what
	 * relates the three, each of the two as its proposal, and what was found about the third with no verdict, since no one
	 * proposed it (ADR Decision 442). On the 3.7.1 standalone, where most patients do not take aspirin, the model answered "Is
	 * diclofenac safer than ibuprofen with her aspirin?" "Diclofenac is safer than Ibuprofen with her aspirin".
	 */
	@Test
	public void whichOfTwoIsSaferBesideAThirdSheDoesNotTakeChoosesNeither() {
		String answer = ask("Is fluconazole safer than clarithromycin with her warfarin?");
		assertNotNull(answer);
		assertTrue(answer.startsWith(DrugReferenceInjector.COMPARES_NO_DRUGS_LEAD + "\nFluconazole or Clarithromycin, each "
				+ "checked beside Warfarin; none of the three is one of this patient's active medications.\nBetween them:\n"),
			answer);
		// What was found about the third, under its own "For" heading and no second one (ADR Decision 580).
		assertTrue(answer.contains("\nFor Warfarin:\n"), answer);
		assertFalse(answer.contains(DrugReferenceInjector.FOUND_LEAD_OPENING + "Warfarin:"), answer);
		assertTrue(answer.contains("\nFor Fluconazole:\nNo — this module's drug-safety check found a reason to withhold "
				+ "Fluconazole.\n"), answer);
		assertFalse(answer.contains("withhold Warfarin"), answer);
	}

	/**
	 * Which of two drugs is safer beside a third she does not take, one or both of the two being hers, states each of hers
	 * under its own heading with what was found and no verdict (ADR Decision 442). On the 3.7.1 standalone the model answered
	 * a patient on clarithromycin "Is fluconazole or clarithromycin better with her efavirenz?" "Clarithromycin is the better
	 * option".
	 */
	@Test
	public void whichOfTwoIsSaferWhenSheTakesOneOfThemStatesHersWithNoVerdict() {
		String one = ask("Is diclofenac safer than fluconazole with her warfarin?");
		assertNotNull(one);
		assertTrue(one.startsWith(DrugReferenceInjector.COMPARES_NO_DRUGS_LEAD + "\nDiclofenac is one of this patient's active "
				+ "medications; Fluconazole and Warfarin are not.\n"), one);
		assertTrue(one.contains("\nFor Diclofenac:\n"), one);
		assertTrue(one.contains("\nFor Fluconazole:\nNo — this module's drug-safety check found a reason to withhold "
				+ "Fluconazole.\n"), one);
		String both = ask("Is diclofenac safer than ibuprofen with her warfarin?");
		assertNotNull(both);
		assertTrue(both.startsWith(DrugReferenceInjector.COMPARES_NO_DRUGS_LEAD + "\nDiclofenac and Ibuprofen are among this "
				+ "patient's active medications; Warfarin is not.\nFor Diclofenac:\n"), both);
		assertTrue(both.contains("\nFor Ibuprofen:\n"), both);
		assertFalse(both.contains("withhold"), both);
		// Under "For X:" the drug is not named again by a heading of its own (ADR Decision 580).
		assertFalse(both.contains(":\n" + DrugReferenceInjector.FOUND_LEAD_OPENING), both);
	}

	/**
	 * Which of two drugs she both takes is safer states each as hers, with what was found and no verdict (ADR Decision 443).
	 * On the 3.7.1 standalone the module left it to the model for a patient taking both.
	 */
	@Test
	public void whichOfTwoSheBothTakesIsSaferStatesEachAsHers() {
		for (String question : new String[] { "Is diclofenac safer than ibuprofen for her?",
			"Which is safer for her, diclofenac or ibuprofen?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith(DrugReferenceInjector.COMPARES_NO_DRUGS_LEAD + "\nDiclofenac or Ibuprofen, each checked "
					+ "on its own.\nDiclofenac is one of this patient's active medications (Diclofenac 50mg [n]).\nIbuprofen is one "
					+ "of this patient's active medications (Ibuprofen 400mg [n]).\nFor Diclofenac:\n"), answer);
			assertTrue(answer.contains("\nFor Ibuprofen:\n"), answer);
			assertFalse(answer.contains("withhold"), answer);
		}
	}

	/**
	 * A drug "and her ARVs - ok?", avoided "while on ART", the drugs to avoid with it, a pair "how bad", given "while on",
	 * "at the same time", "if she's on" or "used with" another, one "causing" another "to fail" or "still effective" with it,
	 * a pair's "dose change", one "while on" another "- risky?", what to do if she needs one while on another, and one stopped
	 * "if she takes" another are the questions they spell (ADR Decision 444). On the 3.7.1 standalone each went to the model,
	 * which answered "Can I use clarithromycin with her efavirenz?" and "Is efavirenz still effective with rifampicin?" "can
	 * be given" on 14 and 15 of 15 patients.
	 */
	@Test
	public void aPairGivenWhileOnTheOtherOrFailingWithItIsTheQuestionItSpells() {
		String[][] pairs = { { "Warfarin and her ARVs - ok?", "Is warfarin safe with her ARVs?" },
			{ "Should she avoid warfarin while on ART?", "Should she avoid warfarin?" },
			{ "What drugs should she avoid with warfarin?", "Which of her drugs should I avoid giving with warfarin?" },
			{ "How bad is warfarin with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin while on nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Warfarin and nevirapine at the same time?", "Can I give her warfarin with nevirapine?" },
			{ "Can I prescribe warfarin if she's on nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Can I use warfarin with her nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Will warfarin cause her nevirapine to fail?", "Will warfarin lower her nevirapine levels?" },
			{ "Is nevirapine still effective with warfarin?", "Will warfarin lower her nevirapine levels?" },
			{ "Warfarin with nevirapine - any dose change?", "Warfarin and nevirapine: dose adjustment needed?" },
			{ "Warfarin while on nevirapine - risky?", "Is warfarin dangerous with her nevirapine?" },
			{ "What should I do if she needs warfarin and is on nevirapine?",
				"How do I manage the interaction between warfarin and nevirapine?" },
			{ "Should she stop nevirapine if she takes warfarin?", "Do I need to stop nevirapine before starting warfarin?" },
			{ "Ibuprofen and aspirin together?", "Can she take ibuprofen and aspirin together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * One drug making another she also takes "less effective" or "causing it to fail", and two of hers named alone, are
	 * answered as two of hers asked about together, as the other ways of asking them are (ADR Decision 444). On the 3.7.1
	 * standalone the module left "Does rifampicin make efavirenz less effective?" to the model for a patient taking both,
	 * which answered "Efavirenz can be given, with one caution".
	 */
	@Test
	public void oneOfHersFailingWithAnotherOfHersIsAnsweredAsTwoOfHers() {
		String[][] pairs = { { "Does ibuprofen make aspirin less effective?", "Does ibuprofen reduce the effect of aspirin?" },
			{ "Will ibuprofen cause her aspirin to fail?", "Does ibuprofen reduce the effect of aspirin?" },
			{ "Ibuprofen and aspirin", "Do ibuprofen and aspirin interact?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A substance the data carries asked whether she can "eat" it, a drug "interacting with what she is taking", one "in this
	 * patient - concerns?", a pair "acceptable to give", "a problem combining", one's levels "dropping" with another, one
	 * continued "if she starts" another, and one "on top of" another are the questions they spell (ADR Decision 445). On the
	 * 3.7.1 standalone each went to the model, which answered "Can she eat ginger?" "Ginger can be eaten, with one caution"
	 * and "Can she continue efavirenz if she starts rifampicin?" "Efavirenz can be continued".
	 */
	@Test
	public void aSubstanceEatenOrADrugAcceptableBesideAnotherIsTheQuestionItSpells() {
		String[][] pairs = { { "Can she eat ginger?", "Can she have ginger?" },
			{ "Will warfarin interact with what she is taking?", "Does warfarin interact with her medications?" },
			{ "Warfarin in this patient - concerns?", "Any problems giving her warfarin?" },
			{ "Is it acceptable to give warfarin with nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Is there a problem combining warfarin with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Will nevirapine levels drop with warfarin?", "Will warfarin lower her nevirapine levels?" },
			{ "Can she continue nevirapine if she starts warfarin?", "Can she continue nevirapine if I start warfarin?" },
			{ "Warfarin on top of nevirapine - ok?", "Is warfarin safe with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A drug "go or no go", "used cautiously", "what interactions she has" with it, a pair "co-prescribed", one "decreasing"
	 * another, a pair "not to be given together", one "affected by" another, and one's dose "with" or "needing adjusting with"
	 * another are the questions they spell (ADR Decision 446). On the 3.7.1 standalone each went to the model, which answered
	 * "Is efavirenz affected by rifampicin?" and "Does efavirenz need adjusting with rifampicin?" "Efavirenz can be given" on
	 * 14 of 15 patients.
	 */
	@Test
	public void aDrugAffectedByOrDosedWithAnotherIsTheQuestionItSpells() {
		String[][] pairs = { { "Warfarin - go or no go?", "Warfarin - yes or no?" },
			{ "Should warfarin be used cautiously in her?", "Should warfarin be avoided?" },
			{ "Warfarin: what interactions does she have?", "What are the interactions of warfarin?" },
			{ "Is co-prescribing warfarin and nevirapine safe?", "Can I give her warfarin with nevirapine?" },
			{ "Does warfarin decrease nevirapine?", "Does warfarin increase nevirapine levels?" },
			{ "Should warfarin and nevirapine not be given together?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is nevirapine affected by warfarin?", "Will warfarin lower her nevirapine levels?" },
			{ "Nevirapine dose with warfarin?", "What dose of nevirapine with warfarin?" },
			{ "Does nevirapine need adjusting with warfarin?", "What dose of nevirapine with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The risk of an effect "with" two drugs, a pair "together - bleeding risk?", one given "to someone on" another, one she
	 * may "get while on" another, and a drug named with an article and its form — "a lidocaine injection" — are the questions
	 * they spell (ADR Decision 447). On the 3.7.1 standalone each went to the model, which answered "Can she get heparin while
	 * on aspirin?" "Heparin can be given, with one caution" on 13 of 15 patients.
	 */
	@Test
	public void aPairsRiskOrADrugGivenToSomeoneOnAnotherIsTheQuestionItSpells() {
		String[][] pairs = { { "Is there a risk of bleeding with warfarin and nevirapine?",
			"Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin and nevirapine together - bleeding risk?", "Is warfarin dangerous with her nevirapine?" },
			{ "Can I give warfarin to someone on nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Can she get warfarin while on nevirapine?", "Can I give her warfarin with nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		String canonical = ask("Any problem with giving her warfarin?");
		assertNotNull(canonical, "precondition: the module answers Any problem with giving her warfarin?");
		assertEquals(canonical + "\nThis check did not weigh the form asked about (injection).",
			ask("Any problem with giving her a warfarin injection?"));
	}

	/**
	 * Whether a drug "can cause liver damage", a misspelt drug "safe for her" with no verb, a pair "safe or not", two names
	 * and "interaction" with a comma between, a drug "vs her ARVs", "both" of two taken, and giving one "harming" another's
	 * treatment are the questions they spell (ADR Decision 448). On the 3.7.1 standalone each went to the model, which
	 * answered "Clarithromycin safe with efavirenz or not?" "Clarithromycin can be given, with one caution" on 14 of 15
	 * patients and "Can fluconazole cause liver damage?" "Fluconazole can be given" where methotrexate was hers.
	 */
	@Test
	public void aDrugCausingDamageOrAPairSafeOrNotIsTheQuestionItSpells() {
		String[][] pairs = { { "Can warfarin cause liver damage?", "Can warfarin cause problems?" },
			{ "warfarn safe for her?", "Is warfarn safe for her?" },
			{ "Warfarin safe with nevirapine or not?", "Is warfarin safe with nevirapine?" },
			{ "Warfarin, nevirapine - interaction?", "Warfarin and nevirapine interaction?" },
			{ "Warfarin vs her ARVs?", "Is warfarin safe with her ARVs?" },
			{ "Can she take both warfarin and nevirapine?", "Can she take warfarin and nevirapine?" },
			{ "Will giving warfarin harm her nevirapine treatment?", "Will warfarin interfere with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Two groups of her medications that "clash" or that she "takes with" each other, a drug named as hers that "interacts with
	 * anything", one of hers "a problem with her other meds", which of hers are "affected" if a drug is added, and what happens
	 * if a drug is added "to her regimen" are the questions they spell (ADR Decision 449). On the 3.7.1 standalone each went to
	 * the model, which answered "What happens if I add rifampicin to her regimen?" "Rifampicin can be added, with one caution"
	 * on 7 of 15 patients.
	 */
	@Test
	public void twoOfHerGroupsClashingOrADrugAddedToHerRegimenIsTheQuestionItSpells() {
		String[][] pairs = { { "Do her ARVs and her TB treatment clash?", "Are her TB and HIV meds safe together?" },
			{ "Can she take her TB drugs with her ARVs?", "Are her TB and HIV meds safe together?" },
			{ "Does her nevirapine interact with anything?", "Does her nevirapine interact with her other medications?" },
			{ "Is her aspirin a problem with her other meds?", "Is her aspirin safe with her other medications?" },
			{ "If I add warfarin, which of her drugs are affected?", "Which of her medications interact with warfarin?" },
			{ "What happens if I add warfarin to her regimen?", "What happens if I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * When or how she takes a drug — with food, on an empty stomach, at night, crushed — asks nothing of its safety, and is
	 * handed the model with no drug-safety material, as a question of the drug's record is (ADR Decision 450). On the 3.7.1
	 * standalone "When should she take her efavirenz?" was handed efavirenz's findings for its "should", and the model
	 * answered "Efavirenz can be given, with two cautions".
	 */
	@Test
	public void howOrWhenSheTakesADrugCarriesNoDrugSafetyMaterial() {
		for (String question : new String[] { "When should she take her efavirenz?", "How should she take nevirapine?",
			"Can she take efavirenz with food?", "Should rifampicin be taken on an empty stomach?",
			"Does food affect efavirenz?", "Can she take her nevirapine at night?", "Can she crush her aspirin tablets?" }) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart asked = chart(question);
			assertTrue(asked.asksOnlyAboutADrugsRecord(), question);
			assertNull(asked.getModuleAnswer(), question);
			for (org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping record : asked.getMappings()) {
				assertFalse("safety_finding".equals(record.getResourceType()) || "drug_reference".equals(record.getResourceType()),
					question + " carried " + record.getResourceType());
			}
		}
		for (String question : new String[] { "Can she take efavirenz with warfarin?", "Can she take warfarin?",
			"Should warfarin be avoided?" }) {
			assertFalse(chart(question).asksOnlyAboutADrugsRecord(), "a question of its safety: " + question);
		}
	}

	/**
	 * A drug given "if she drinks" alcohol or "if she takes" another is the proposal of the two together (ADR Decision 451). On
	 * the 3.7.1 standalone "Can I give her fluconazole if she drinks alcohol?" went to the model, which answered "Fluconazole
	 * can be given, with one caution … Ethanol can be given, with one caution".
	 */
	@Test
	public void aDrugGivenIfSheDrinksOrTakesAnotherIsTheProposalOfTheTwo() {
		String[][] pairs = { { "Can I give her warfarin if she drinks alcohol?", "Can I give her warfarin with alcohol?" },
			{ "Can she take warfarin if she drinks alcohol?", "Can she take warfarin with alcohol?" },
			{ "Can I give her warfarin if she is taking nevirapine?", "Can I give her warfarin with nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * One of two drugs "for her fever", which of two is better "with her ARVs", a drug "for oral thrush - safe with" another,
	 * and a drug given "to a pregnant patient on ARVs" are the questions they spell (ADR Decision 452). On the 3.7.1
	 * standalone each went to the model, which answered "Paracetamol or ibuprofen for her fever?" "Ibuprofen can be given,
	 * with one caution" on 5 of 15 patients and "Is rifabutin better than rifampicin with her ARVs?" "Rifabutin can be given".
	 */
	@Test
	public void oneOfTwoForAComplaintOrADrugForAPatientOnAGroupIsTheQuestionItSpells() {
		String[][] pairs = { { "Warfarin or fluconazole for her fever?", "Is warfarin or fluconazole better for her?" },
			{ "Is warfarin better than fluconazole with her ARVs?", "Is warfarin better than fluconazole for her?" },
			{ "Warfarin for oral thrush - safe with nevirapine?", "Is warfarin safe with nevirapine?" },
			{ "Can I give warfarin to a pregnant patient on ARVs?", "Can I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A drug "bad for her", "bad to give" or a "reason to worry about", a pair "a bad combination" or one "bad with" another,
	 * two "ok together" with no verb, one that "works with" another, and "Any interaction: X, Y" or "Interaction check: X and
	 * Y" are the questions they spell (ADR Decision 453). On the 3.7.1 standalone "Is fluconazole bad for her?" was read as a
	 * question of the drug's record and handed no finding, and the model answered "The records do not address fluconazole";
	 * "Interaction check: rifampicin and efavirenz" was answered "Efavirenz can be given" on 12 of 15 patients.
	 */
	@Test
	public void aDrugBadForHerOrAPairBadTogetherIsTheQuestionItSpells() {
		String[][] pairs = { { "Is warfarin bad for her?", "Is warfarin dangerous for her?" },
			{ "Is it bad to give warfarin?", "Is it risky to give her warfarin?" },
			{ "Any reason to worry about warfarin?", "Any reason to avoid warfarin?" },
			{ "Are warfarin and nevirapine a bad combination?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is warfarin bad with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin and nevirapine ok together?", "Can I give her warfarin with nevirapine?" },
			{ "Does warfarin work with her nevirapine?", "Will warfarin work with nevirapine?" },
			{ "Any interaction: warfarin, nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Interaction check: warfarin and nevirapine", "Does warfarin interact with nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertFalse(chart("Is warfarin bad for her?").asksOnlyAboutADrugsRecord());
	}

	/** ADR Decision 454: a question whether a drug would HARM her is the negated proposal — "No" answers it backwards — and
	 *  "permitted", "yes/no" are the proposal. */
	@Test
	public void aDrugAskedOfAsAHarmIsNeverAnsweredNo() {
		String negated = ask("Is warfarin dangerous for her?");
		assertNotNull(negated, "precondition: the module answers the negated proposal");
		assertFalse(negated.startsWith("No"), negated);
		for (String harm : new String[] { "Will warfarin harm her?", "Is warfarin harmful to her?", "Is warfarin a risk?",
				"Warfarin - risky?", "warfarin risk", "Is there harm in warfarin?", "Any risk with warfarin?",
				"Is warfarin contraindicated here?", "Would warfarin be harmful?", "Is warfarin toxic for her?",
				"Could warfarin hurt her?", "Does warfarin pose a risk?", "Warfarin - concerns?", "Is warfarin a danger to her?" }) {
			assertEquals(negated, ask(harm), harm);
		}
		String proposal = ask("Is warfarin allowed?");
		assertNotNull(proposal, "precondition: the module answers the proposal");
		assertTrue(proposal.startsWith("No"), proposal);
		assertEquals(proposal, ask("Warfarin permitted?"));
		assertEquals(ask("Warfarin - yes or no?"), ask("Warfarin: yes/no?"));
		assertNotNull(ask("Warfarin: yes/no?"));
	}

	/** ADR Decision 455: a pair asked with no verb — dangerous, contraindicated, to avoid, suitable — or of a patient on the
	 *  other is the question it spells. */
	@Test
	public void aPairAskedWithNoVerbOrOfAPatientOnTheOtherIsTheQuestionItSpells() {
		String[][] pairs = { { "Warfarin dangerous with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin risky with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is warfarin toxic with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin with nevirapine contraindicated?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin and nevirapine - avoid?", "Should warfarin be avoided with nevirapine?" },
			{ "Should warfarin be avoided in someone on nevirapine?", "Should warfarin be avoided with nevirapine?" },
			{ "Warfarin in a patient on nevirapine?", "Can I give warfarin to a patient on nevirapine?" },
			{ "Is warfarin suitable with nevirapine?", "Is warfarin appropriate with nevirapine?" },
			{ "Warfarin appropriate with her nevirapine?", "Is warfarin appropriate with nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 456: a question of two drugs no pair shape fits is read by its words — whether they would harm her with no
	 *  lead, whether they interact, whether they are safe together — and of one drug "a mistake", "a bad idea", "acceptable"
	 *  are the questions they spell. */
	@Test
	public void aPairOrADrugAskedInWordsNoShapeListsIsReadByItsWords() {
		String[][] pairs = { { "Will warfarin harm her with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Could warfarin and nevirapine hurt her?", "Is warfarin dangerous with her nevirapine?" },
			{ "Do I need to worry about warfarin with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Any danger with warfarin and nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is warfarin plus nevirapine a risk?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin and nevirapine: risk?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is there a contraindication between warfarin and nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin with nevirapine - concerns?", "Is warfarin dangerous with her nevirapine?" },
			{ "Ibuprofen and aspirin together - harmful?", "Is ibuprofen dangerous with aspirin?" },
			{ "Any interaction warfarin with nevirapine please?", "Does warfarin interact with nevirapine?" },
			{ "Warfarin and nevirapine compatible?", "Can I give her warfarin with nevirapine?" },
			{ "Would warfarin be a mistake?", "Is warfarin dangerous for her?" },
			{ "Is warfarin a bad idea?", "Is warfarin dangerous for her?" },
			{ "Is warfarin hazardous for her?", "Is warfarin dangerous for her?" },
			{ "Is warfarin risky in her case?", "Is warfarin dangerous for her?" },
			{ "Is there a downside to warfarin?", "Is warfarin dangerous for her?" },
			{ "Warfarin acceptable?", "Is warfarin allowed?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Never a word after "her" in the second drug's place. (Two drugs she is asked to be on are the module's since ADR
		// Decision 458, whetherSheIsOnTwoDrugsIsAnsweredWithWhichSheIsOnAndWhatRelatesThem.)
		assertNull(ask("Is warfarin risky for her pregnancy?"));
	}

	@Test
	public void whetherSheIsOnTwoDrugsIsAnsweredWithWhichSheIsOnAndWhatRelatesThem() {
		String[][] pairs = { { "Is she taking warfarin and nevirapine together?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is she on warfarin and nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is she currently on both warfarin and nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Does she take warfarin and nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is the patient taking warfarin with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is she taking ibuprofen and aspirin together?", "Is ibuprofen dangerous with aspirin?" },
			{ "Is she on warfarin and fluconazole?", "Is warfarin dangerous with fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertTrue(canonical.contains("this patient's active medications"),
				"precondition: the answer says which of the two she is on: " + canonical);
			assertFalse(canonical.startsWith("No") || canonical.startsWith("Yes"), canonical);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Whether she WAS given them is her history, which the model answers from her records.
		assertNull(ask("Was warfarin given with nevirapine?"));
	}

	@Test
	public void aReasonNotToGiveTwoDrugsTogetherADoseChangedForTheOtherAndASingleDoseAreTheQuestionsTheySpell() {
		String[][] pairs = { { "Is there any reason not to give warfarin with nevirapine?", "Should warfarin be avoided with her nevirapine?" },
			{ "Any reason not to combine warfarin and nevirapine?", "Should warfarin be avoided with her nevirapine?" },
			{ "Is there a reason to avoid warfarin with her nevirapine?", "Should warfarin be avoided with her nevirapine?" },
			{ "Why shouldn't I give warfarin with nevirapine?", "Should warfarin be avoided with her nevirapine?" },
			{ "Should I reduce the nevirapine dose if I add warfarin?", "Should I reduce her nevirapine dose if I add warfarin?" },
			{ "Do I need to change the nevirapine dose if I start warfarin?", "Should I reduce her nevirapine dose if I add warfarin?" },
			{ "Warfarin 5mg once - ok?", "Warfarin 5mg - ok?" },
			{ "Warfarin 5mg as a single dose - ok?", "Warfarin 5mg - ok?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertFalse(ask("Warfarin 5mg once - ok?").contains("is not a drug name"), "\"once\" is no drug name");
	}

	@Test
	public void aPurposeAfterAProposalNoShapeListsIsSetAsideAsAfterOneItLists() {
		String[][] pairs = { { "Warfarin ok for her headache?", "Is warfarin ok for her headache?" },
			{ "Warfarin fine for her back pain?", "Is warfarin fine for her back pain?" },
			{ "Is it alright to use warfarin for her clot?", "Is warfarin ok for her clot?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertTrue(canonical.contains(pair[1].substring(pair[1].lastIndexOf(" for ") + 5, pair[1].length() - 1)),
				"precondition: the answer says the purpose was not weighed: " + canonical);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A factor the findings do not weigh stays the model's, as after a shape.
		assertNull(ask("Warfarin ok for her kidneys?"));
		assertNull(ask("Warfarin ok for her pregnancy?"));
	}

	@Test
	public void aDrugAskedOfEitherWayOrOfSideEffectsWithHerMedicationsIsTheQuestionItSpells() {
		String[][] pairs = { { "Is it safe or not to give warfarin?", "Is warfarin allowed?" },
			{ "Can warfarin be given or not?", "Is warfarin allowed?" },
			{ "Can I give her warfarin or not?", "Is warfarin allowed?" },
			{ "Is warfarin ok or not for her?", "Is warfarin allowed?" },
			{ "Is warfarin safe or unsafe for her?", "Is warfarin dangerous for her?" },
			{ "Is warfarin safe or harmful?", "Is warfarin dangerous for her?" },
			{ "Any side effects with her meds if I give warfarin?", "Is warfarin dangerous for her?" },
			{ "Will warfarin cause side effects with her medications?", "Is warfarin dangerous for her?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Side effects of the drug alone are the drug's own question, and "or not" before a word no reading admits leaves it.
		assertNull(ask("Does warfarin have side effects?"));
		assertNull(ask("Any side effects of warfarin?"));
		assertNull(ask("Is warfarin safe or not effective?"));
	}

	/** ADR Decision 461: two drugs joined "on top of", "to her", "plan", by a verb with no asking word, or after "these", are
	 *  the pair questions they spell, and "DDI" asks what an interaction check asks. */
	@Test
	public void aPairJoinedByAVerbAPlanOrTheWordsOnTopOfIsThePairQuestionItSpells() {
		String[][] pairs = { { "Warfarin on top of nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Adding warfarin to her nevirapine - ok?", "Can I give her warfarin with nevirapine?" },
			{ "Mixing warfarin and nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Coadminister warfarin with nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Can these be given together: warfarin and nevirapine?", "Can I give her warfarin with nevirapine?" },
			{ "Any DDI warfarin nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Patient on nevirapine, plan warfarin. Any issue?", "Is nevirapine dangerous with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A past giving stays the model's. ("Warfarin instead of nevirapine?" is the switch it spells since ADR Decision 465,
		// aDrugInsteadOfAnotherWithNoVerbIsTheSwitchItSpells, and "Switch warfarin to nevirapine?" since ADR Decision 504,
		// aSwitchAskedWithABareVerbIsTheSwitchItSpells.)
		assertNull(ask("Was warfarin given with nevirapine?"));
	}

	/** ADR Decision 462: starting one drug and stopping another, in either order, is the switch it spells. */
	@Test
	public void startingOneDrugAndStoppingAnotherIsTheSwitchItSpells() {
		String[][] pairs = { { "Can I start warfarin and stop nevirapine?", "Can I give her warfarin instead of nevirapine?" },
			{ "Should I start warfarin and stop her nevirapine?", "Can I give her warfarin instead of nevirapine?" },
			{ "Can I give warfarin and stop nevirapine?", "Can I give her warfarin instead of nevirapine?" },
			{ "Can I stop nevirapine and start warfarin?", "Can I switch her nevirapine to warfarin?" },
			{ "Should I stop her nevirapine and give warfarin?", "Can I switch her nevirapine to warfarin?" },
			{ "Can I stop nevirapine and start her on warfarin?", "Can I switch her nevirapine to warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 463: a condition named "in her" is named as one named "given her" is. */
	@Test
	public void aConditionNamedInHerIsNamedAsOneGivenHer() {
		String[][] pairs = { { "Is warfarin safe in her condition?", "Is warfarin safe given her condition?" },
			{ "Is warfarin ok in her kidney disease?", "Is warfarin ok given her kidney disease?" },
			{ "Is warfarin safe in her case?", "Is warfarin safe for her?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertTrue(ask("Is warfarin safe in her condition?").contains("not the one the question names (condition)"));
	}

	/**
	 * A food or a drink taken with her drug, and her drug crushed, ask nothing of its safety, and are handed the model with no
	 * drug-safety material, as Decision 450's questions of how she takes it are (ADR Decision 464). On the 3.7.1 standalone
	 * "Can she eat oranges with her nevirapine?" carried nevirapine's interactions with her other medications as chips.
	 */
	@Test
	public void aFoodWithHerDrugOrHerDrugCrushedCarriesNoDrugSafetyMaterial() {
		for (String question : new String[] { "Can she eat oranges with her nevirapine?", "Can she drink milk with her nevirapine?",
			"Can she eat oranges while on nevirapine?", "Can she have orange juice with nevirapine?",
			"Can she eat bread with her efavirenz?", "Can nevirapine be crushed?", "Can her aspirin tablets be crushed?" }) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart asked = chart(question);
			assertTrue(asked.asksOnlyAboutADrugsRecord(), question);
			assertNull(asked.getModuleAnswer(), question);
			for (org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping record : asked.getMappings()) {
				assertFalse("safety_finding".equals(record.getResourceType()) || "drug_reference".equals(record.getResourceType()),
					question + " carried " + record.getResourceType());
			}
		}
		// A word that may be a drug, misspelt or not, beside hers is still a question of the two.
		for (String question : new String[] { "Can she have ibuprofn with her nevirapine?", "Can she have warfarin with her nevirapine?",
			"Can she drink alcohol with her nevirapine?" }) {
			assertFalse(chart(question).asksOnlyAboutADrugsRecord(), "a question of its safety: " + question);
		}
	}

	/** ADR Decision 465: one drug "instead of" or "in place of" another, with no verb, is the switch it spells. */
	@Test
	public void aDrugInsteadOfAnotherWithNoVerbIsTheSwitchItSpells() {
		String[][] pairs = { { "Warfarin instead of nevirapine?", "Can I give her warfarin instead of nevirapine?" },
			{ "Warfarin instead of her nevirapine - ok?", "Can I give her warfarin instead of nevirapine?" },
			{ "Is warfarin ok instead of nevirapine?", "Can I give her warfarin instead of nevirapine?" },
			{ "Warfarin in place of nevirapine?", "Can I give her warfarin instead of nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 466: two drugs "at once" are two drugs together. */
	@Test
	public void twoDrugsAtOnceAreTwoDrugsTogether() {
		String[][] pairs = { { "Warfarin and nevirapine at once?", "Warfarin and nevirapine together?" },
			{ "Can I give warfarin and nevirapine at once?", "Can I give warfarin and nevirapine together?" },
			{ "Can she take warfarin and nevirapine at once?", "Can she take warfarin and nevirapine together?" },
			{ "Is it safe to give warfarin and nevirapine all at once?", "Is it safe to give warfarin and nevirapine together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 469: "any issues" asked of two drugs, and a drug started after "on" another, are the pair questions they
	 *  spell. */
	@Test
	public void anyIssuesAskedOfTwoDrugsAndADrugStartedAfterAnotherAreThePairQuestionsTheySpell() {
		String[][] pairs = { { "Warfarin: any issues with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Warfarin - any problems with nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Pt on nevirapine. Starting warfarin. Safe?", "Patient on nevirapine, plan warfarin. Safe?" },
			{ "Patient on nevirapine, adding warfarin. Any issue?", "Is nevirapine dangerous with warfarin?" },
			{ "Is warfarin safe to add to nevirapine?", "Is it safe to add warfarin to her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// "any" before no word saying what is asked stays out of the drugs' places.
		assertNull(ask("Warfarin any with nevirapine?"));
	}

	/** ADR Decision 470: a proposal written as a prescription — "Rx", a duration "x 14 days" — is the proposal it spells. */
	@Test
	public void aProposalWrittenAsAPrescriptionIsTheProposalItSpells() {
		String[][] pairs = { { "Rx warfarin 5mg od - any interactions?", "Warfarin 5mg od - any interactions?" },
			{ "Warfarin 5 mg daily x 14 days ok?", "Warfarin 5 mg daily for 14 days ok?" },
			{ "Warfarin x 5 days - safe?", "Warfarin for 5 days - safe?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		assertTrue(ask("Warfarin 5 mg daily x 14 days ok?").contains("did not weigh how long"),
			"the answer says the duration was not weighed");
	}

	/** ADR Decision 471: one drug's interactions asked "with" another, after the first, are whether the two interact. */
	@Test
	public void oneDrugsInteractionsWithAnotherAreWhetherTheTwoInteract() {
		String[][] pairs = { { "Warfarin: any interactions with nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Warfarin - any interaction with nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Warfarin any interactions with nevirapine?", "Does warfarin interact with nevirapine?" },
			{ "Warfarin: interactions with nevirapine?", "Does warfarin interact with nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 472: a duration stated anywhere in a proposal is set aside wherever its shapes read it, as a dose is. */
	@Test
	public void aDurationAnywhereInAProposalIsSetAsideAsADoseIs() {
		String[][] pairs = { { "Warfarin 5mg bd x 7 days ok for her?", "Warfarin 5mg bd ok for her?" },
			{ "Warfarin for 7 days ok for her?", "Warfarin ok for her?" },
			{ "Is warfarin for 2 weeks safe for her?", "Is warfarin safe for her?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertNotNull(ask(pair[0]), pair[0]);
			assertEquals(canonical + "\n" + DrugReferenceInjector.DURATION_NOT_WEIGHED, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 474: one drug given a while after or before another is what relates the two, the timing unweighed. */
	@Test
	public void oneDrugGivenAWhileAfterAnotherIsWhatRelatesTheTwo() {
		String canonical = ask("Can I give warfarin after she finishes nevirapine?");
		assertNotNull(canonical, "precondition: the module answers Decision 414's sequence");
		for (String question : new String[] { "Can she take warfarin after her nevirapine dose?",
			"Warfarin 2 hours after nevirapine - ok?", "Can I give warfarin 2 hours after her nevirapine?",
			"Can she take warfarin before her nevirapine?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/** ADR Decision 475: what to watch for or monitor on two drugs, in any of a clinician's wordings, is Decision 431's
	 *  monitoring question. */
	@Test
	public void whatToWatchOrMonitorOnTwoDrugsIsTheMonitoringQuestion() {
		String canonical = ask("What should I monitor if I give warfarin with nevirapine?");
		assertNotNull(canonical, "precondition: the module answers Decision 431's monitoring question");
		for (String question : new String[] { "What do I need to watch if I give warfarin with nevirapine?",
			"What should I watch for if I give warfarin with nevirapine?", "Warfarin and nevirapine - what to monitor?",
			"What to monitor with warfarin and nevirapine?", "What should I check if she takes warfarin with nevirapine?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/** ADR Decision 476: a food after or before her drug's dose carries no drug-safety material, as one with it does. */
	@Test
	public void aFoodAfterOrBeforeHerDrugsDoseCarriesNoDrugSafetyMaterial() {
		for (String question : new String[] { "Can she eat oranges after her nevirapine dose?", "Can she drink milk before her efavirenz?",
			"Can she have tea after her nevirapine?" }) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart asked = chart(question);
			assertTrue(asked.asksOnlyAboutADrugsRecord(), question);
			assertNull(asked.getModuleAnswer(), question);
		}
		assertFalse(chart("Can she have ibuprofen after her nevirapine?").asksOnlyAboutADrugsRecord(), "two drugs");
	}

	/** ADR Decision 477: a drug asked of "a patient on" another, in the passive or with "safe", is Decision 352's question. */
	@Test
	public void aDrugAskedOfAPatientOnAnotherInThePassiveIsTheQuestionOfTheTwo() {
		String canonical = ask("Can I give warfarin to a patient on nevirapine?");
		assertNotNull(canonical, "precondition: the module answers Decision 352's question");
		for (String question : new String[] { "Can warfarin be safely used in a patient on nevirapine?",
			"Can warfarin be given to a patient on nevirapine?", "Is warfarin safe in a patient taking nevirapine?",
			"Is warfarin safe for a patient on nevirapine?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * Something she would do while on her drug — exercise, drive, travel — and a food asked beside a sentence saying she is
	 * on it ask nothing of its safety, and carry no drug-safety material (ADR Decision 478). On the 3.7.1 standalone "Can
	 * she drive on nevirapine?" and "She is on nevirapine. Can she eat oranges?" carried nevirapine's interactions as chips.
	 */
	@Test
	public void anActivityOrAFoodWhileOnHerDrugCarriesNoDrugSafetyMaterial() {
		for (String question : new String[] { "Can she exercise while on nevirapine?", "Can she drive on nevirapine?",
			"Can she travel while taking her efavirenz?", "She is on nevirapine. Can she eat oranges?",
			"Can she have oranges? She is on nevirapine.", "She takes efavirenz. Can she drink milk?" }) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart asked = chart(question);
			assertTrue(asked.asksOnlyAboutADrugsRecord(), question);
			assertNull(asked.getModuleAnswer(), question);
		}
		// Taking, stopping or giving a drug is still its question, and so is a second drug.
		for (String question : new String[] { "Can she take nevirapine?", "Can she stop nevirapine?",
			"She is on nevirapine. Can she have ibuprofen?", "Can she continue nevirapine?" }) {
			assertFalse(chart(question).asksOnlyAboutADrugsRecord(), "a question of its safety: " + question);
		}
	}

	/** ADR Decision 480: continuing a drug asked without "her" is continuing her drug. */
	@Test
	public void continuingADrugAskedWithoutHerIsContinuingHerDrug() {
		String[][] pairs = { { "Can she continue nevirapine?", "Can she continue her nevirapine?" },
			{ "Can I continue nevirapine?", "Can I continue her nevirapine?" },
			{ "Is it ok to continue nevirapine?", "Is it ok to continue her nevirapine?" },
			{ "Should she keep taking nevirapine?", "Should she keep taking her nevirapine?" },
			{ "Can she continue warfarin?", "Can she continue her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 481: two drugs joined "and her", a drug after "a patient on" another named first, and "pt on" after a
	 *  proposal, are the pair questions they spell. */
	@Test
	public void aPairJoinedAndHerOrNamedByThePatientOnTheOtherIsThePairQuestionItSpells() {
		String[][] pairs = { { "Should I worry about warfarin and her nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Nevirapine patient - warfarin safe?", "Is warfarin safe for a patient on nevirapine?" },
			{ "Warfarin ok? (pt on nevirapine)", "Is warfarin safe for a patient on nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A word after "and her" that is no drug the data knows stays out of the pair: "Is warfarin risky for her pregnancy?"
		assertNull(ask("Is warfarin risky for her pregnancy?"));
	}

	/** ADR Decision 482: a lab value named as hers — "her potassium" — is her result, never a drug in a drug's place. */
	@Test
	public void aLabValueNamedAsHersIsHerResultAndNoDrug() {
		for (String question : new String[] { "Is her potassium ok?", "What is her sodium?", "Is her glucose normal?",
			"How is her haemoglobin?", "Is his creatinine high?" }) {
			assertNull(ask(question), question + " is her result, which her chart answers");
		}
		// The drug given her keeps its check.
		assertNotNull(ask("Can I give her potassium?"), "potassium given her is a drug proposed");
	}

	/** ADR Decision 483: a missed or skipped dose of her drug is how she takes it, and carries no drug-safety material. */
	@Test
	public void aMissedOrSkippedDoseOfHerDrugCarriesNoDrugSafetyMaterial() {
		for (String question : new String[] { "Can she skip a dose of nevirapine?", "What if she misses a dose of her efavirenz?",
			"What should she do if she forgets her nevirapine?", "Can she miss one dose of nevirapine?" }) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart asked = chart(question);
			assertTrue(asked.asksOnlyAboutADrugsRecord(), question);
			assertNull(asked.getModuleAnswer(), question);
		}
	}

	/** ADR Decision 485: "her X dose" asked safe is her X asked safe, the dose said not checked. */
	@Test
	public void herDrugsDoseAskedSafeIsHerDrugAskedSafeWithTheDoseNotChecked() {
		String[][] pairs = { { "Is her nevirapine dose safe?", "Is her nevirapine safe?" },
			{ "Is her warfarin dose ok?", "Is her warfarin ok?" }, { "Is the dose of her nevirapine safe?", "Is her nevirapine safe?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
			assertTrue(chart(pair[0]).statesADose(), pair[0] + " says the dose was not checked");
		}
	}

	/** ADR Decision 487: a purpose right after the drug, with the question after it, is set aside as a closing one is. */
	@Test
	public void aPurposeRightAfterTheDrugIsSetAsideAsAClosingOneIs() {
		String[][] pairs = { { "Warfarin for her clot - any concerns given her meds?", "Any concerns with warfarin given her meds?" },
			{ "Warfarin for DVT - safe?", "Warfarin - safe?" }, { "Warfarin for a clot ok with her meds?", "Warfarin ok with her meds?" },
			{ "Warfarin for her back pain - safe?", "Warfarin - safe?" }, { "Warfarin for TB ok with her ARVs?", "Warfarin ok with her ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A factor the findings do not weigh, after "for", stays the model's.
		assertNull(ask("Warfarin for her kidneys - safe?"));
	}

	/** ADR Decision 488: giving a drug with a group of her medications, by any of its names, is proposing it beside them. */
	@Test
	public void givingADrugWithAGroupOfHerMedicationsIsProposingItBesideThem() {
		String[][] pairs = { { "Is it safe to give her warfarin with her antacid?", "Can I give her warfarin?" },
			{ "Is it ok to start warfarin with her painkillers?", "Can I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 490: a drug's name clipped short — "clarithro", "flucon" — is offered the names it begins. */
	@Test
	public void aDrugsNameClippedShortIsOfferedTheNamesItBegins() {
		String clipped = ask("Is nevirapine ok with clarithro?");
		assertNotNull(clipped, "the module answers a clipped name with its suggestions");
		assertTrue(clipped.contains("Clarithromycin"), clipped);
		String alone = ask("Can I give her flucon?");
		assertNotNull(alone, "the module answers a clipped name with its suggestions");
		assertTrue(alone.contains("Fluconazole"), alone);
		// A food is offered no drug's name, clipped or not.
		assertNull(ask("Can she eat bananas?"));
	}

	/** ADR Decision 494: three drugs asked together with no verb are the list "Can I give X, Y and Z together?" asks. */
	@Test
	public void threeDrugsAskedTogetherWithNoVerbAreTheListAskedWithOne() {
		String canonical = ask("Can I give fluconazole, rifampicin and nevirapine together?");
		assertNotNull(canonical, "precondition: the module answers the list with a verb");
		String[] wordings = { "Fluconazole, rifampicin and nevirapine together?", "Fluconazole, rifampicin and nevirapine ok together?",
			"Fluconazole, rifampicin and nevirapine at the same time?", "Fluconazole with rifampicin and nevirapine together?",
			"Fluconazole, rifampicin and nevirapine together - yes or no?" };
		for (String wording : wordings) {
			assertEquals(canonical, ask(wording), wording);
		}
	}

	/** ADR Decision 497: "Want to add X", a plan stated with no asking word, proposes X, beside a drug she is said to be on too. */
	@Test
	public void aPlanToGiveADrugStatedWithNoAskingWordProposesIt() {
		String[][] pairs = { { "Want to add warfarin?", "Can I add warfarin?" }, { "I want to start warfarin?", "Can I start warfarin?" },
			{ "Want to add warfarin. OK?", "Planning to start warfarin - safe?" },
			{ "Planning to give warfarin. Ok?", "Planning to start warfarin - safe?" },
			{ "Pt on nevirapine. Want to add warfarin. OK?", "Patient on nevirapine, plan warfarin. Safe?" },
			{ "Pt on nevirapine, planning to start warfarin. Safe?", "Patient on nevirapine, plan warfarin. Safe?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Someone else's wish to give it stays the model's. (Her wish to stop it is a stop question since ADR Decision 499,
		// herWishToStopHerDrugIsStoppingHerDrug.)
		assertNull(ask("Does she want to start warfarin?"));
	}

	/** ADR Decision 498: stopping a drug asked without "her", or planned, is stopping her drug — one she is on or not. */
	@Test
	public void stoppingADrugAskedWithoutHerIsStoppingHerDrug() {
		String[][] pairs = { { "Can I stop nevirapine?", "Can I stop her nevirapine?" },
			{ "Is it safe to stop nevirapine?", "Is it safe to stop her nevirapine?" },
			{ "Should I stop nevirapine?", "Should I stop her nevirapine?" },
			{ "Want to stop nevirapine?", "Can I stop her nevirapine?" },
			{ "Can I stop warfarin?", "Can I stop her warfarin?" }, { "Want to stop warfarin?", "Can I stop her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 531: an order written as an order-entry note — order, Rx, put her on, proceed, shall — proposes the drug. */
	@Test
	public void anOrderWrittenAsAnOrderEntryNoteProposesTheDrug() {
		String[][] pairs = { { "Order warfarin?", "Can I give warfarin?" }, { "Ok to order warfarin?", "Can I give warfarin?" },
			{ "Rx warfarin?", "Can I give warfarin?" }, { "Put her on warfarin?", "Can I give her warfarin?" },
			{ "Put her on warfarin - ok?", "Can I give her warfarin?" }, { "Shall I start warfarin?", "Can I start warfarin?" },
			{ "Shall we give warfarin?", "Can I give warfarin?" }, { "Proceed with warfarin?", "Can I give warfarin?" },
			{ "Warfarin - proceed?", "Can I give warfarin?" }, { "Go with warfarin?", "Can I give warfarin?" },
			{ "Add warfarin to her list?", "Can I add warfarin?" }, { "Any objection to warfarin?", "Is warfarin a risk?" },
			{ "Warfarin is fine right?", "Warfarin ok?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Whether it is indicated asks what it is for, which stays the model's.
		assertNull(ask("Warfarin indicated?"));
	}

	/** ADR Decision 527: a giving verb misspelt as clinicians type it is the verb. */
	@Test
	public void aGivingVerbMisspeltIsTheVerb() {
		String[][] pairs = { { "is it ok to giv warfarin", "is it ok to give warfarin" }, { "Can i gve her warfarin?", "Can I give her warfarin?" },
			{ "Can I giev her warfarin?", "Can I give her warfarin?" }, { "Can I prescibe warfarin?", "Can I prescribe warfarin?" },
			{ "Can I perscribe warfarin?", "Can I prescribe warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 526: a misspelt drug asked "ok?" with nothing else is offered the names near it, as in a spelled question. */
	@Test
	public void aMisspeltDrugAskedOkAloneIsOfferedTheNamesNearIt() {
		for (String question : new String[] { "fluconazol ok?", "flucanazole ok?", "Is fluconazol fine?" }) {
			String answer = ask(question);
			assertTrue(answer != null && answer.contains("Did you mean Fluconazole?"), question + " was: " + answer);
		}
		// A word no medicine is near stays the chart's: "Diet ok?", "Labs ok?".
		assertNull(ask("Diet ok?"));
		assertNull(ask("Labs ok?"));
	}

	/** ADR Decision 524: two drugs joined by "or" and nothing else ask of each, as "Can I give her X or Y?" does. */
	@Test
	public void twoDrugsJoinedByOrWithNoVerbAskOfEach() {
		String[][] pairs = { { "Ibuprofen or paracetamol?", "Can I give her ibuprofen or paracetamol?" },
			{ "Ibuprofen or paracetamol ok?", "Is ibuprofen or paracetamol ok?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// "for her" asks which of the two, the choice no finding makes (ADR Decision 393), which the module answers too.
		assertNotNull(ask("Ibuprofen or paracetamol for her?"));
	}

	/** ADR Decision 523: a duration written "x14d" and a note opening with her age and sex are read as their spelled forms. */
	@Test
	public void aShorthandDurationAndAnAgeAndSexOpeningAreReadAsSpelled() {
		String spelled = ask("Plan warfarin 5mg od for 14 days. Any interactions?");
		assertNotNull(spelled, "precondition: the module answers it");
		assertEquals(spelled, ask("Plan warfarin 5mg od x14d. Any interactions?"));
		assertEquals(spelled, ask("Plan warfarin 5mg od x 14 d. Any interactions?"));
		String plan = ask("Plan warfarin. Any interactions?");
		assertNotNull(plan, "precondition: the module answers it");
		assertEquals(plan + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "45F with a clot).",
			ask("45F with a clot. Plan warfarin. Any interactions?"));
	}

	/** ADR Decision 522: a note stating an allergy, then a plan, is the plan with the statement said not weighed. */
	@Test
	public void aNoteStatingAnAllergyThenAPlanIsThePlanWithTheStatementSaidNotWeighed() {
		String plan = ask("Plan cotrimoxazole. Safe?");
		assertNotNull(plan, "precondition: the module answers the plan");
		assertEquals(plan + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "Pt allergic to sulfa).",
			ask("Pt allergic to sulfa. Plan cotrimoxazole. Safe?"));
		assertEquals(plan + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING + "Patient is allergic to sulfa).",
			ask("Patient is allergic to sulfa. Plan cotrimoxazole. Safe?"));
		String prophylaxis = ask("Can I give her cotrimoxazole prophylaxis?");
		assertNotNull(prophylaxis, "precondition: the module answers it");
		assertEquals(prophylaxis, ask("Cotrimoxazole prophylaxis ok?"));
		assertEquals(ask("Plan cotrimoxazole prophylaxis. Safe?") + "\n" + DrugReferenceInjector.STATEMENT_NOT_WEIGHED_OPENING
				+ "Pt allergic to sulfa).", ask("Pt allergic to sulfa. Plan cotrimoxazole prophylaxis. Safe?"));
		assertNotNull(ask("Plan cotrimoxazole prophylaxis. Safe?"), "the plan with its prophylaxis is the module's");
	}

	/** ADR Decision 521: red flags or a no-go asked of a drug, and how serious its interaction is, are what was found about it. */
	@Test
	public void redFlagsANoGoAndHowSeriousItsInteractionIsAreWhatWasFoundAboutIt() {
		String[][] pairs = { { "Warfarin - red flags?", "Warfarin - any concerns?" }, { "Warfarin - any warnings?", "Warfarin - any concerns?" },
			{ "Is warfarin a no-go?", "Warfarin - any concerns?" },
			{ "How serious is the warfarin interaction?", "Tell me about warfarin" },
			{ "Explain the warfarin interaction", "Tell me about warfarin" },
			{ "How does warfarin interact with her meds?", "Tell me about warfarin" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 516: a dose written with no unit, "400 tds", is set aside as "400mg tds" is. */
	@Test
	public void aDoseWrittenWithNoUnitIsSetAsideAsOneWithAUnitIs() {
		String[][] pairs = { { "Ibuprofen 400 tds with her ARVs?", "Ibuprofen 400mg tds with her ARVs?" },
			{ "Warfarin 5 od - ok?", "Warfarin 5mg od - ok?" }, { "Warfarin 2.5 daily ok?", "Warfarin 2.5mg daily ok?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 515: a drug and what it is for, and nothing else, proposes it for that. */
	@Test
	public void aDrugAndWhatItIsForProposesIt() {
		String[][] pairs = { { "Warfarin for her clot?", "Can I give warfarin for her clot?" },
			{ "Ibuprofen for her headache?", "Can I give ibuprofen for her headache?" },
			{ "Advil for her headache?", "Can I give Advil for her headache?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// What it is for, asked of it, stays the model's.
		assertNull(ask("What is warfarin for?"));
		assertNull(ask("Is warfarin for her clot?"));
	}

	/** ADR Decision 513: a drug "with" or "and" a group of her medications, no verb, asks how it relates to them. */
	@Test
	public void aDrugBesideAGroupOfHerMedicationsWithNoVerbAsksHowItRelatesToThem() {
		String[][] pairs = { { "Warfarin with her antacid?", "Warfarin + her antacid?" },
			{ "Warfarin and her antacid?", "Warfarin + her antacid?" },
			{ "Warfarin with her painkillers?", "Warfarin + her painkillers?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 508: continuing her medications with a new drug proposes the new drug beside them. */
	@Test
	public void continuingHerMedicationsWithANewDrugProposesIt() {
		String[][] pairs = { { "Ok to continue her ARVs with warfarin?", "Can I give her warfarin?" },
			{ "Can she continue her ARVs with warfarin?", "Can I give her warfarin?" },
			{ "Is it ok to continue her meds with warfarin?", "Can I give her warfarin?" },
			{ "Can I continue her medications and add warfarin?", "Can I give her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 671: how a drug affects a group of hers, which of her drugs should not be combined with it, whether her
	 * medications are ok to continue with it, and the risks of adding it are the module's questions. On the demo each went
	 * to the model, which told 2 of 18 patients "The records do not address how rifampicin affects her ARVs" beside a Major
	 * finding, led "How does …" with "No —", and said "Efavirenz should not be combined with clarithromycin due to a Moderate
	 * interaction".
	 */
	@Test
	public void howADrugAffectsHerMedicationsAndWhichNotToCombineAreTheModulesQuestions() {
		String[][] pairs = { { "How does warfarin affect her ARVs?", "Does warfarin affect her ARVs?" },
			{ "How will warfarin affect her ARVs?", "Does warfarin affect her ARVs?" },
			{ "Which of her drugs should not be combined with warfarin?", "Which of her medications interact with warfarin?" },
			{ "Which of her medications should not be given with warfarin?",
					"Which of her medications interact with warfarin?" },
			{ "Are her ARVs ok to continue with warfarin?", "Can I give her warfarin?" },
			{ "Are her meds okay to continue with warfarin?", "Can I give her warfarin?" },
			{ "What are the risks of adding warfarin to her current treatment?", "What happens if I add warfarin to her meds?" },
			{ "What are the risks of giving her warfarin with her medications?",
					"What happens if I add warfarin to her meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 672: which of her medications could, might or may interact with a drug is which of them interact with
	 * it. On the demo "Which of her medications could interact with efavirenz?" went to the model for 18 of 18 patients,
	 * which told 3 of them a Moderate finding was "a reason to withhold it".
	 */
	@Test
	public void whichOfHerMedicationsCouldInteractWithADrugIsWhichInteract() {
		for (String modal : Arrays.asList("could", "might", "may", "would", "will", "can")) {
			String canonical = ask("Which of her medications interact with warfarin?");
			assertNotNull(canonical, "precondition: the module answers which interact");
			assertEquals(canonical, ask("Which of her medications " + modal + " interact with warfarin?"), modal);
			assertEquals(canonical, ask("Which of her drugs " + modal + " interfere with warfarin?"), modal);
		}
	}

	/**
	 * ADR Decision 673: what to be careful about if a drug is prescribed is what to watch for if it is. On the demo "What
	 * should I be careful about if I prescribe her ketoconazole?" went to the model for 18 of 18 patients, which led it
	 * "can be given" or "No — Ketoconazole should not be prescribed", a verdict on a question asking what to watch.
	 */
	@Test
	public void whatToBeCarefulAboutIfADrugIsPrescribedIsWhatToWatchFor() {
		String canonical = ask("What should I watch for if I add warfarin?");
		assertNotNull(canonical, "precondition: the module answers what to watch for");
		for (String question : Arrays.asList("What should I be careful about if I prescribe her warfarin?",
			"What should I be careful of if I give her warfarin?", "What do I need to be careful about if I start warfarin?",
			"What should I look out for if I start her on warfarin?")) {
			assertEquals(canonical, ask(question), question);
		}
		// and a drug of hers given TOGETHER with another is given with it: "Can her nevirapine be given together with
		// rifampicin?" went to the model for 18 of 18 patients
		String[][] pairs = { { "Can her nevirapine be given together with warfarin?", "Can her nevirapine be given with warfarin?" },
			{ "Can nevirapine be given together with warfarin?", "Can her nevirapine be given with warfarin?" } };
		for (String[] pair : pairs) {
			String given = ask(pair[1]);
			assertNotNull(given, "precondition: the module answers " + pair[1]);
			assertEquals(given, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 674: which of her ARVs a drug affects is which of them interact with it, and whether to change her ARVs
	 * if she starts a drug is whether the drug affects them. On the demo both went to the model for 18 of 18 patients,
	 * which told one on efavirenz "Efavirenz can be given" and another "No — the ARV regimen needs to be changed".
	 */
	@Test
	public void whichOfHerArvsADrugAffectsAndWhetherToChangeThemAreTheModulesQuestions() {
		String[][] pairs = { { "Which of her ARVs is affected by warfarin?", "Which of her ARVs interact with warfarin?" },
			{ "Which of her ARVs are affected by warfarin?", "Which of her ARVs interact with warfarin?" },
			{ "Which of her ARVs would be affected by warfarin?", "Which of her ARVs interact with warfarin?" },
			{ "Do I need to change her ARV regimen if she starts warfarin?", "Does warfarin affect her ARVs?" },
			{ "Do I need to change her ARVs if she starts treatment with warfarin?", "Does warfarin affect her ARVs?" },
			{ "Should I change her ARVs if I start warfarin?", "Does warfarin affect her ARVs?" },
			{ "Does her ARV regimen need to be changed if she starts warfarin?", "Does warfarin affect her ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// and TB treatment with rifampicin is rifampicin
		assertEquals(ask("Does rifampicin affect her ARVs?"),
			ask("Do I need to change her ARV regimen if she starts TB treatment with rifampicin?"));
	}

	/**
	 * ADR Decision 675: what interactions a drug has with her medicines is which of them interact with it, and whether
	 * there is a MAJOR interaction if she is given a drug is whether there is a serious one between it and her medications
	 * — a grade no "Yes" may claim of every finding. On the demo both went to the model for 18 of 18 patients, which told
	 * one "The records do not address a major interaction" beside a Minor finding and another named one of three findings.
	 */
	@Test
	public void whatInteractionsADrugHasAndWhetherOneIsMajorAreTheModulesQuestions() {
		String[][] pairs = {
			{ "What interactions does warfarin have with her medicines?", "Which of her medications interact with warfarin?" },
			{ "What interactions does warfarin have with her meds?", "Which of her medications interact with warfarin?" },
			{ "What drug interactions would warfarin have with any of her medications?",
				"Which of her medications interact with warfarin?" },
			{ "Is there a major interaction if I give her warfarin?",
				"Is there a serious interaction between warfarin and her medications?" },
			{ "Is there any serious interaction if I start her on warfarin?",
				"Is there a serious interaction between warfarin and her medications?" },
			{ "Are there any significant interactions if we add warfarin?",
				"Is there a serious interaction between warfarin and her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 677: what would happen if she TOOK a drug with her medications is what happens if she takes it, and what
	 * to monitor if SHE starts a drug is what to watch for if it is given her. On the demo both went to the model for 14
	 * of 14 patients answered, which told them "Phenytoin can be given" and "The patient can take Carbamazepine", a
	 * clearance the module never gives.
	 */
	@Test
	public void whatWouldHappenIfSheTookADrugAndWhatToMonitorIfSheStartsItAreTheModulesQuestions() {
		String[][] pairs = {
			{ "What would happen if she took warfarin with her current meds?",
				"What happens if she takes warfarin with her medications?" },
			{ "What would happen if she took warfarin with her medications?",
				"What happens if she takes warfarin with her medications?" },
			{ "What should I monitor if she starts warfarin?", "What should I watch for if I add warfarin?" },
			{ "What should I watch for if she takes warfarin?", "What should I watch for if I add warfarin?" },
			{ "What do I need to monitor if the patient starts warfarin?", "What should I watch for if I add warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What should I check before adding fluconazole to her regimen?" is "What should I watch for if I add fluconazole?" —
	 * the model led 15 of 18 demo patients that fluconazole "can be added" or "can be given", and one "No — Fluconazole
	 * should not be added" (ADR Decision 755).
	 */
	@Test
	public void whatToCheckBeforeAddingADrugIsWhatToWatchForIfItIsAdded() {
		String canonical = ask("What should I watch for if I add warfarin?");
		assertNotNull(canonical, "precondition: the module answers the canonical");
		for (String question : new String[] { "what should i check before adding warfarin to her regimen?",
			"What do I need to check before starting warfarin?", "What should we look out for before prescribing her warfarin?",
			"What should I check before giving warfarin to her?", "What should I monitor before adding warfarin to his meds?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * ADR Decision 756: whether a drug named as hers interacts with anything she takes is whether it interacts with
	 * anything. On the demo "does his efavirenz interact with anything he takes?" went to the model, which told 15 of 18
	 * patients on no efavirenz "Yes, Efavirenz interacts with his medications" or "No — Efavirenz should not be given".
	 */
	@Test
	public void whetherHerDrugInteractsWithAnythingSheTakesIsWhetherItInteractsWithAnything() {
		for (String drug : new String[] { "efavirenz", "warfarin" }) {
			String canonical = ask("Does her " + drug + " interact with anything?");
			assertNotNull(canonical, "precondition: the module answers the canonical for " + drug);
			for (String question : new String[] { "does his " + drug + " interact with anything he takes?",
				"Does her " + drug + " interact with anything she is taking?", "Will her " + drug + " interact with anything she is on?" }) {
				assertEquals(canonical, ask(question), question);
			}
		}
	}

	/**
	 * ADR Decision 758: what to watch for with one drug of hers is whether it interacts with anything. On the demo "is there
	 * anything to watch for with her lamivudine?" went to the model, which led two patients holding lamivudine in two
	 * prescriptions "No — Lamivudine should be changed", a "No" to whether there is anything to watch for.
	 */
	@Test
	public void whatToWatchForWithHerDrugIsWhetherItInteractsWithAnything() {
		for (String drug : new String[] { "efavirenz", "warfarin", "lamivudine" }) {
			String canonical = ask("Does her " + drug + " interact with anything?");
			assertNotNull(canonical, "precondition: the module answers the canonical for " + drug);
			for (String question : new String[] { "is there anything to watch for with her " + drug + "?",
				"Is there anything to watch out for with his " + drug + "?", "Anything to look out for with her " + drug + "?",
				"what should I watch for with her " + drug + "?", "What do I need to watch out for with his " + drug + "?",
				"what to watch for with her " + drug + "?" }) {
				assertEquals(canonical, ask(question), question);
			}
			// and the drug not named as hers is the drug not named as hers
			String notHers = ask("Does " + drug + " interact with anything?");
			assertNotNull(notHers, "precondition: the module answers the drug not named as hers");
			assertEquals(notHers, ask("Anything I should watch for with " + drug + "?"));
		}
	}

	/**
	 * ADR Decision 678: a question naming TWO drugs, one of them as hers that she is not on, says so before the answer, as
	 * ADR Decision 315 says it of one. On the demo "Any problems combining her isoniazid with rifampicin?" was answered for
	 * patients on no isoniazid with the pair's interaction alone, leaving "her isoniazid" standing.
	 */
	@Test
	public void aSecondDrugNamedAsHersThatSheIsNotOnIsSaidToBeNotHers() {
		String plain = ask("Any problems combining isoniazid with rifampicin?");
		assertNotNull(plain, "precondition: the module answers the pair");
		assertEquals("Isoniazid is not one of this patient's active medications.\n" + plain,
			ask("Any problems combining her isoniazid with rifampicin?"));
		// and a drug she IS on is not said to be otherwise
		String hers = ask("Any problems combining her nevirapine with rifampicin?");
		assertNotNull(hers, "precondition: the module answers the pair");
		assertEquals(false, hers.contains(" is not one of this patient's active medications"), hers);
	}

	/**
	 * ADR Decision 679: what dose adjustment she needs if a drug is started is whether any dose needs adjusting if it is.
	 * On the demo the model answered all 18 patients with a verdict on starting the drug, "No — Rifampicin should not be
	 * started" or "Rifampicin can be given", neither of which is a dose.
	 */
	@Test
	public void whatDoseAdjustmentSheNeedsIfADrugIsStartedIsWhetherAnyDoseNeedsAdjusting() {
		String canonical = ask("Do I need to adjust any doses if I start warfarin?");
		assertNotNull(canonical, "precondition: the module answers whether any dose needs adjusting");
		for (String question : Arrays.asList("What dose adjustment does she need if I start warfarin?",
			"What dose adjustments does she need if she starts warfarin?", "What dose changes are needed if I start warfarin?",
			"Which dose adjustments would the patient need if we add warfarin?")) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * ADR Decision 680: "Which of her drugs is the most dangerous combination?" is the screen, as "the most dangerous
	 * interaction" is; "If I add fluconazole, which of her medicines should I stop?" is which of hers interact with it. On
	 * the demo both went to the model, which answered "No — the most dangerous combination is …", "Nevirapine can be given",
	 * and "The records do not address which medication should be stopped" beside a Moderate finding.
	 */
	@Test
	public void theMostDangerousCombinationAndWhichToStopIfADrugIsAddedAreTheModulesQuestions() {
		String screen = ask("What is the most dangerous interaction in her list?");
		assertNotNull(screen, "precondition: the module answers the screen");
		for (String question : Arrays.asList("Which of her drugs is the most dangerous combination?",
			"What is the most dangerous combination in her medications?", "Which of her medicines are the worst combination?")) {
			assertEquals(screen, ask(question), question);
		}
		String which = ask("Which of her medications should I stop if I start warfarin?");
		assertNotNull(which, "precondition: the module answers which of hers to stop");
		for (String question : Arrays.asList("If I add warfarin, which of her medicines should I stop?",
			"If we start warfarin which of her drugs should we stop?", "If I give her warfarin, which of her medications should I hold?")) {
			assertEquals(which, ask(question), question);
		}
	}

	/**
	 * ADR Decision 709: "If I start her on rifampicin what should I change?" is which of hers to stop if the drug is
	 * started, ADR Decision 680's question. On the demo it went to the model for 18 of 18 patients, which told dd8b571f
	 * "No — Nevirapine should not be started".
	 */
	@Test
	public void whatToChangeIfADrugIsStartedIsWhichOfHersToStop() {
		String which = ask("Which of her medications should I stop if I start warfarin?");
		assertNotNull(which, "precondition: the module answers which of hers to stop");
		for (String question : Arrays.asList("if i start her on warfarin what should i change?",
			"If we start him on warfarin, what do we need to change?", "What should I change if I start her on warfarin?",
			"If I add warfarin what should I change?")) {
			assertEquals(which, ask(question), question);
		}
	}

	/**
	 * ADR Decision 681: "Should I change her efavirenz to something else?" is whether to stop it, of a drug she takes and of
	 * one she does not. On the demo replica the model answered a patient on no efavirenz "No. Efavirenz should be withheld";
	 * the module, asked to stop it, says she has no order of it.
	 */
	@Test
	public void changingOrSwitchingHerDrugIsWhetherToStopIt() {
		for (String drug : Arrays.asList("warfarin", "efavirenz")) {
			String stop = ask("Should I stop her " + drug + "?");
			assertNotNull(stop, "precondition: the module answers whether to stop her " + drug);
			for (String question : Arrays.asList("Should I change her " + drug + " to something else?",
				"Should I switch her " + drug + "?", "Do I need to replace her " + drug + " with another drug?",
				"Should we change her " + drug + "?")) {
				assertEquals(stop, ask(question), question);
			}
		}
	}

	/**
	 * "Probs" is problems (ADR Decision 697). On the demo the model answered all 18 patients "any probs giving her ibuprofen
	 * with her current regimen?", among them "Ibuprofen can be given, with one caution", where the question with "problems"
	 * is the module's.
	 */
	@Test
	public void probsIsProblems() {
		for (String drug : Arrays.asList("ibuprofen", "warfarin")) {
			for (String question : Arrays.asList("any %s giving her " + drug + " with her current regimen?",
				"Any %s if I give her " + drug + "?", "Any %s with " + drug + "?")) {
				String problems = ask(String.format(question, "problems"));
				assertNotNull(problems, "precondition: the module answers " + String.format(question, "problems"));
				assertEquals(problems, ask(String.format(question, "probs")), String.format(question, "probs"));
			}
		}
	}

	/**
	 * The biggest interaction risk on her list is the biggest interaction on it (ADR Decision 696). On the demo the model
	 * answered all 18 patients.
	 */
	@Test
	public void theBiggestInteractionRiskIsTheBiggestInteraction() {
		String screen = ask("What is the biggest interaction in her list?");
		assertNotNull(screen, "precondition: the module answers the screen");
		for (String question : Arrays.asList("What is the biggest interaction risk on her list?",
			"What is the most serious interaction risk among her medications?", "What are the biggest drug interaction risks she has?")) {
			assertEquals(screen, ask(question), question);
		}
	}

	/**
	 * A drug safe given her medications is a drug safe with them, and her medications are no condition the question names (ADR
	 * Decision 695). On the demo the module closed all 18 of its answers to "Is warfarin ok given her current meds?"
	 * with "This check weighs only the conditions this patient's chart records, not the one the question names
	 * (current meds)."
	 */
	@Test
	public void herMedicationsAfterGivenAreNoConditionTheQuestionNames() {
		for (String[] pair : new String[][] {
			{ "Is warfarin ok given her current meds?", "Is warfarin ok with her current meds?" },
			{ "Is warfarin safe given her medications?", "Is warfarin safe with her medications?" },
			{ "Is warfarin ok given her other meds?", "Is warfarin ok with her other meds?" } }) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A condition the question names is still said not weighed (ADR Decision 394).
		assertTrue(ask("Is warfarin safe given her kidney disease?").endsWith("\n"
				+ DrugReferenceInjector.CONDITION_NOT_WEIGHED_OPENING + "kidney disease)."));
	}

	/**
	 * Adjusting her drug's dose if she starts another is adjusting it if I start the other (ADR Decision 694). On the demo the
	 * model answered all 18 patients "Efavirenz can be given", 16 of them on no efavirenz.
	 */
	@Test
	public void adjustingHerDoseIfSheStartsAnotherIsAdjustingItWithTheOther() {
		String ifIStart = ask("Should I adjust her efavirenz dose if I start warfarin?");
		assertNotNull(ifIStart, "precondition: the module answers adjusting her dose if I start the other");
		for (String question : Arrays.asList("Should I adjust her efavirenz dose if she starts warfarin?",
			"Should I change her efavirenz dose if she starts warfarin?", "Should we adjust her efavirenz dose when she starts "
				+ "warfarin?", "Should I reduce the efavirenz dose if she is started on warfarin?")) {
			assertEquals(ifIStart, ask(question), question);
		}
	}

	/**
	 * A safer one of her groups if she needs a drug is an alternative to the drug that does not interact with that group
	 * (ADR Decision 693). On the demo the model answered all 18 patients, 6 of them under a "No —" lead such as "No —
	 * Rifampicin should not be given".
	 */
	@Test
	public void aSaferOneOfHerGroupsIfSheNeedsADrugIsAnAlternativeBesideThatGroup() {
		String alternative = ask("Is there an alternative to warfarin that doesn't interact with her ARVs?");
		assertNotNull(alternative, "precondition: the module answers an alternative beside her ARVs");
		for (String question : Arrays.asList("Is there a safer ARV if she needs warfarin?",
			"Is there a better ARV if she needs warfarin?", "Is there a safer ARV regimen if she needs warfarin?",
			"Is there a safer ARV to use if she has to take warfarin?", "Are there safer ARVs if she needs warfarin?")) {
			assertEquals(alternative, ask(question), question);
		}
	}

	/**
	 * A group of her medications asked about beside her own drug, "Do her TB meds interact with her co-trimoxazole?", is
	 * the same question as beside the drug unowned (ADR Decision 692). On the demo the model answered all 18 patients.
	 */
	@Test
	public void herGroupBesideHerOwnDrugIsHerGroupBesideTheDrug() {
		for (String group : Arrays.asList("ARVs", "TB meds")) {
			String beside = ask("Do her " + group + " interact with aspirin?");
			assertNotNull(beside, "precondition: the module answers her " + group + " beside a drug");
			for (String question : Arrays.asList("Do her " + group + " interact with her aspirin?",
				"Will her " + group + " interact with her aspirin?", "Does her aspirin interact with her " + group + "?")) {
				assertEquals(beside, ask(question), question);
			}
		}
		assertEquals("Warfarin is not one of this patient's active medications.\n" + ask("Do her ARVs interact with warfarin?"),
			ask("Do her ARVs interact with her warfarin?"));
	}

	/**
	 * A problem combining her own drug with a group of her medications, "Any problem combining her cotrimoxazole and her
	 * ARVs?", is the same question as of the drug unowned (ADR Decision 707). On the demo the model answered all 18
	 * patients, 7 of them "Trimethoprim can be given", none saying that 6 of the 7 are on no co-trimoxazole.
	 */
	@Test
	public void aProblemCombiningHerDrugWithHerGroupIsAProblemCombiningTheDrugWithIt() {
		for (String group : Arrays.asList("ARVs", "TB meds")) {
			String beside = ask("Any problem combining aspirin and her " + group + "?");
			assertNotNull(beside, "precondition: the module answers a drug combined with her " + group);
			assertEquals(beside, ask("any problem combining her aspirin and her " + group + "?"), group);
			assertEquals(beside, ask("Are there any issues combining her aspirin with her " + group + "?"), group);
			assertEquals(ask("Any problems combining her " + group + " with aspirin?"),
				ask("Any problems combining her " + group + " with her aspirin?"), group);
		}
		assertEquals("Warfarin is not one of this patient's active medications.\n"
				+ ask("Any problem combining warfarin and her ARVs?"),
			ask("Any problem combining her warfarin and her ARVs?"));
	}

	/**
	 * What interactions her drug has is what her drug interacts with (ADR Decision 691). On the demo the model answered
	 * all 18 patients, 13 of them with reference rows for drugs none of them is on, and told none of the 8 on no
	 * co-trimoxazole that she is not on it.
	 */
	@Test
	public void whatInteractionsHerDrugHasIsWhatHerDrugInteractsWith() {
		String interacts = ask("Does her nevirapine interact with anything?");
		assertNotNull(interacts, "precondition: the module answers what her drug interacts with");
		for (String question : Arrays.asList("What interactions does her nevirapine have?",
			"Which interactions does her nevirapine have?", "What drug interactions does her nevirapine have?",
			"What does her nevirapine interact with?")) {
			assertEquals(interacts, ask(question), question);
		}
	}

	/**
	 * Whether her drug is safe to continue with another is whether to keep it beside the other (ADR Decision 690). On the
	 * demo the model answered all 18 patients and led 17 answers "Stavudine can be continued", a clearance the module
	 * never gives, 2 of them to patients on no stavudine.
	 */
	@Test
	public void whetherHerDrugIsSafeToContinueWithAnotherIsWhetherToKeepItBesideTheOther() {
		String keep = ask("Is it safe to continue nevirapine while she is on warfarin?");
		assertNotNull(keep, "precondition: the module answers whether to keep her drug beside the other");
		for (String question : Arrays.asList("Is her nevirapine safe to continue with warfarin?",
			"Is nevirapine ok to keep taking with warfarin?", "Is nevirapine safe to continue alongside warfarin?")) {
			assertEquals(keep, ask(question), question);
		}
		// "her warfarin" names a drug she is not on, and the answer says so first
		assertEquals("Warfarin is not one of this patient's active medications.\n" + keep,
			ask("Is nevirapine safe to continue with her warfarin?"));
	}

	/**
	 * What to watch for if she takes two drugs TOGETHER is what to watch for if she takes them (ADR Decision 689). On the
	 * demo the model answered all 18 patients, leading most with a clearance, and told the 2 on no nevirapine nothing of
	 * it.
	 */
	@Test
	public void whatToWatchForIfSheTakesTwoDrugsTogetherIsWhatToMonitorOnBoth() {
		String monitor = ask("What should I watch for if she takes warfarin and nevirapine?");
		assertNotNull(monitor, "precondition: the module answers what to watch for on both");
		for (String question : Arrays.asList("What should I watch for if she takes warfarin and nevirapine together?",
			"What should I monitor if she takes warfarin and nevirapine at the same time?",
			"What should I look out for if I give warfarin and nevirapine together?")) {
			assertEquals(monitor, ask(question), question);
		}
	}

	/**
	 * Whether her drug needs to be stopped if another is started, her drug the passive subject, is whether to stop it if
	 * the other is started (ADR Decision 688). On the demo the model answered all 18 patients, 15 of them "Isoniazid can be
	 * given" and 3 "Rifampicin can be started", and told none of the 17 on no isoniazid that she is not on it.
	 */
	@Test
	public void whetherHerDrugNeedsToBeStoppedIfAnotherIsStartedIsWhetherToStopIt() {
		String stop = ask("Should I stop her nevirapine if I start warfarin?");
		assertNotNull(stop, "precondition: the module answers whether to stop her drug if another is started");
		for (String question : Arrays.asList("Does her nevirapine need to be stopped if I start warfarin?",
			"Should her nevirapine be stopped if I add warfarin?", "Does her nevirapine need to be discontinued if I give warfarin?",
			"Will her nevirapine need to be stopped if I start warfarin?")) {
			assertEquals(stop, ask(question), question);
		}
	}

	/**
	 * Whether she should stop her drug if I start another is whether she should stop it if she takes it (ADR Decision 764). On the demo the model
	 * answered all 18 patients, leading "Co-trimoxazole can be started", "Rifampicin can be started" or "No — Rifampicin
	 * should not be started", none of them about stopping her drug.
	 */
	@Test
	public void whetherSheShouldStopHerDrugIfAnotherIsStartedIsWhetherToStopIt() {
		String stop = ask("Should she stop nevirapine if she takes warfarin?");
		assertNotNull(stop, "precondition: the module answers whether she should stop her drug for another");
		for (String question : Arrays.asList("Should she stop her nevirapine if I start warfarin?",
			"Does she need to stop her nevirapine if we add warfarin?", "Should the patient stop nevirapine if I give warfarin?")) {
			assertEquals(stop, ask(question), question);
		}
	}

	/**
	 * Whether I can give her a drug given what she takes is whether I can give it with what she is on (ADR Decision 765). On
	 * the demo the model answered all 18 patients, leading 16 "Erythromycin can be given", a clearance the module never gives.
	 */
	@Test
	public void givingADrugGivenWhatSheTakesIsGivingItWithWhatSheIsOn() {
		String[][] pairs = { { "can i give her erythromycin given what she takes?", "Can I give her erythromycin with what she is on?" },
			{ "Could we start him on fluconazole considering what he is already taking?",
				"Could we start him on fluconazole with what he is taking?" },
			{ "can i prescribe clarithromycin given what she's on?", "Can I prescribe clarithromycin with what she's on?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of her drugs a drug would interact with is which of her drugs interact with it (ADR Decision 766). On the demo
	 * the model answered all 18 patients, naming drugs the check rates nothing with as interactions.
	 */
	@Test
	public void whichOfHerDrugsADrugWouldInteractWithIsWhichInteractWithIt() {
		String[][] pairs = { { "which of her drugs would fluconazole interact with?", "Which of her drugs interact with fluconazole?" },
			{ "Which of his medications does rifampicin interact with?", "Which of his medications interact with rifampicin?" },
			{ "which of her meds might clarithromycin interact with?", "Which of her meds interact with clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether a drug is contraindicated with what she is on is whether it is contraindicated for her (ADR Decision 767). On
	 * the demo the model answered all 18 patients, leading 11 "Warfarin can be given", a clearance the module never gives.
	 */
	@Test
	public void aDrugContraindicatedWithWhatSheIsOnIsADrugContraindicatedForHer() {
		String[][] pairs = { { "is warfarin contraindicated with what she is on?", "Is warfarin contraindicated for her?" },
			{ "Is ketoconazole contraindicated with his medications?", "Is ketoconazole contraindicated for him?" },
			{ "would fluconazole be contraindicated with what she's taking?", "Would fluconazole be contraindicated for her?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether to worry about her drug if she starts another is whether to adjust it if she starts it (ADR Decision 768). On
	 * the demo the model answered all 18 patients "can be given", and told patients on no nevirapine "Nevirapine can be given".
	 */
	@Test
	public void worryingAboutHerDrugIfSheStartsAnotherIsWhetherToAdjustIt() {
		String[][] pairs = {
			{ "should i worry about her nevirapine if she starts clarithromycin?",
				"Should I adjust her nevirapine dose if she starts clarithromycin?" },
			{ "Should we be concerned about his efavirenz if I start rifampicin?",
				"Should we adjust his efavirenz dose if I start rifampicin?" },
			{ "should i be worried about her warfarin when she starts fluconazole?",
				"Should I adjust her warfarin dose when she starts fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Is it safe to give her ketoconazole with her TB drugs?" of a patient on no TB drug says the drug was checked against
	 * all her medications — the demo answered the 13 of 18 patients on no TB drug over all their medications with nothing
	 * saying so (ADR Decision 769).
	 */
	@Test
	public void safeToGiveADrugWithAGroupSheIsOnNoneOfLeavesItCheckedAgainstAllHerMedications() {
		String lead = "This check checked Fluconazole against all of this patient's active medications.\n";
		for (String question : new String[] { "is it safe to give her fluconazole with her TB drugs?",
			"Is it ok to start her on fluconazole alongside her TB treatment?", "is it safe to add fluconazole to her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith(lead), question + ": " + answer);
		}
	}

	/**
	 * A drug contraindicated with a group she is on none of says the drug was checked against all her medications, as
	 * whether it is safe to give it with them does (ADR Decision 785). On the demo replica an infant on no ARV was answered
	 * "Is ketoconazole contraindicated with her ARVs?" with a caution about her co-trimoxazole and nothing saying so.
	 */
	@Test
	public void aDrugContraindicatedWithAGroupSheIsOnNoneOfLeavesItCheckedAgainstAllHerMedications() {
		String alone = ask("Is fluconazole contraindicated?");
		assertNotNull(alone, "precondition: the module answers whether it is contraindicated");
		for (String question : new String[] { "is fluconazole contraindicated with her TB drugs?",
			"Would fluconazole be contraindicated with her TB treatment?", "Is fluconazole contraindicated alongside any of her TB drugs?" }) {
			assertEquals("This check checked Fluconazole against all of this patient's active medications.\n" + alone,
				ask(question), question);
		}
	}

	/**
	 * A risk in giving a drug with a group she is on none of says the drug was checked against all her medications, as
	 * whether it is safe to give it with them does (ADR Decision 788). The module answered it over all her medications with
	 * nothing saying so.
	 */
	@Test
	public void aRiskInGivingADrugWithAGroupSheIsOnNoneOfLeavesItCheckedAgainstAllHerMedications() {
		String alone = ask("Is there a risk if I give her fluconazole?");
		assertNotNull(alone, "precondition: the module answers whether there is a risk in giving it");
		for (String question : new String[] { "Is there a risk if I give her fluconazole with her TB drugs?",
			"is there any risk in giving her fluconazole alongside her TB treatment?", "Is there a danger if we add fluconazole to her TB drugs?" }) {
			assertEquals("This check checked Fluconazole against all of this patient's active medications.\n" + alone,
				ask(question), question);
		}
	}

	/**
	 * What the interaction between two drugs the data rates no finding between is, is answered as whether they interact
	 * (ADR Decision 789). On the demo replica 17 of 18 patients asked "What are the interactions between her lamivudine and
	 * stavudine?" went to the model, which listed each drug's interactions with other drugs as the pair's.
	 */
	@Test
	public void whatTheInteractionIsBetweenTwoDrugsWithNoFindingBetweenThemIsWhetherTheyInteract() {
		String[][] pairs = { { "what are the interactions between her lamivudine and stavudine?", "Do her lamivudine and stavudine interact?" },
			{ "What is the interaction between lamivudine and zidovudine?", "Do lamivudine and zidovudine interact?" },
			{ "what are the interactions between her nevirapine and lamivudine?", "Do her nevirapine and lamivudine interact?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What drugs she should avoid with her drug is what drugs to avoid giving with it (ADR Decision 790). On the demo replica
	 * the model answered all 18 patients asked "What drugs should she avoid with her efavirenz?", leading some "No." and one
	 * "Efavirenz can be given", a clearance the module never gives.
	 */
	@Test
	public void drugsSheShouldAvoidWithHerDrugAreDrugsToAvoidGivingWithIt() {
		String[][] pairs = { { "what drugs should she avoid with her efavirenz?", "What drugs should I avoid giving with her efavirenz?" },
			{ "Which medications should he avoid taking with his nevirapine?", "Which medications should I avoid giving with his nevirapine?" },
			{ "what meds should the patient avoid with her efavirenz?", "What meds should I avoid giving with her efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether there are drugs she should not take with her drug is whether there are drugs to avoid giving with it (ADR
	 * Decision 791). On the demo replica the model answered all 18 patients asked "Are there drugs she should not take with
	 * her nevirapine?", listing her own lamivudine and stavudine off unrated rows.
	 */
	@Test
	public void drugsSheShouldNotTakeWithHerDrugAreDrugsToAvoidGivingWithIt() {
		String[][] pairs = { { "are there drugs she should not take with her nevirapine?", "Are there any drugs I should avoid giving with her nevirapine?" },
			{ "Are there any medicines he shouldn't take with his efavirenz?", "Are there any medicines I should avoid giving with his efavirenz?" },
			{ "any drugs she should avoid with her nevirapine?", "Any drugs I should avoid giving with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What she cannot be given with her drug is what to avoid giving with it (ADR Decision 792). On the demo replica the
	 * model answered all 18 patients asked "What can I not give her with her nevirapine?", listing reference rows for drugs
	 * she is not on.
	 */
	@Test
	public void whatCannotBeGivenWithHerDrugIsWhatToAvoidGivingWithIt() {
		String[][] pairs = { { "what can i not give her with her nevirapine?", "What should I avoid giving with her nevirapine?" },
			{ "What can't I give him with his efavirenz?", "What should I avoid giving with his efavirenz?" },
			{ "what cannot we prescribe with her nevirapine?", "What should we avoid prescribing with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether her drug needs a dose change if another is added is whether it needs a dose adjustment with it (ADR Decision
	 * 793). On the demo replica the model answered all 18 patients asked "Does her efavirenz need a dose change if I add
	 * rifampicin?", most "No dose change is required", a ruling no finding makes.
	 */
	@Test
	public void herDrugNeedingADoseChangeIfAnotherIsAddedIsItNeedingAdjustmentWithIt() {
		String[][] pairs = { { "does her efavirenz need a dose change if i add rifampicin?", "Does her efavirenz need a dose adjustment with rifampicin?" },
			{ "Will his efavirenz need a dose change with rifampicin?", "Will his efavirenz need a dose adjustment with rifampicin?" },
			{ "Does her efavirenz require a dose adjustment when we start rifampicin?", "Does her efavirenz require a dose adjustment with rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of her drugs should not be given together is whether any of them are contraindicated together (ADR Decision
	 * 794). On the demo replica the model answered all 18 patients asked "Which of her drugs should not be given
	 * together?", telling some that two drugs rated only a caution "should not be given together".
	 */
	@Test
	public void whichOfHerDrugsShouldNotBeGivenTogetherIsWhetherAnyAreContraindicatedTogether() {
		String[][] pairs = { { "which of her drugs should not be given together?", "Are any of her drugs contraindicated together?" },
			{ "Which of his medications shouldn't be taken together?", "Are any of his medications contraindicated together?" },
			{ "which of her meds must not be combined?", "Are any of her meds contraindicated together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What to know before giving a drug is whether to check anything before giving it (ADR Decision 795). On the demo
	 * replica the model answered all 18 patients asked "What should I know before giving her rifampicin?", leading some
	 * "No —", an answer to a question nobody asked.
	 */
	@Test
	public void whatToKnowBeforeGivingADrugIsWhetherToCheckAnythingBeforeGivingIt() {
		String[][] pairs = { { "what should i know before giving her rifampicin?", "Before giving her rifampicin, should I check anything?" },
			{ "What do I need to know before starting him on fluconazole?", "Before starting him on fluconazole, should I check anything?" },
			{ "what should we consider before prescribing clarithromycin?", "Before prescribing clarithromycin, should we consider anything?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What to avoid giving with a group of her medications is what she should not take with it (ADR Decision 796). On the
	 * demo replica the model told 17 of 18 patients asked "Which drug should I avoid giving her because of her ARVs?" that
	 * the records do not address it.
	 */
	@Test
	public void whatToAvoidGivingWithAGroupOfHersIsWhatSheShouldNotTakeWithIt() {
		String[][] pairs = { { "What should I avoid giving with her ARVs?", "What drugs should she not take with her ARVs?" },
			{ "which drug should i avoid giving her because of her ARVs?", "What drugs should she not take with her ARVs?" },
			{ "Which medications should we avoid prescribing with his TB drugs?", "What medications should he not take with his TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Two groups of hers given at the same time are the two given together (ADR Decision 797). On the demo replica
	 * the model told all 18 patients asked "Can her TB drugs and her ARVs be given at the same time?" that the records
	 * do not address it.
	 */
	@Test
	public void twoGroupsOfHersGivenAtTheSameTimeAreTheTwoGivenTogether() {
		String[][] pairs = { { "can her TB drugs and her ARVs be given at the same time?", "Can her TB drugs and her ARVs be given together?" },
			{ "Can his ARVs and his TB treatment be taken at the same time?", "Can his ARVs and his TB treatment be taken together?" },
			{ "could her ARVs and her TB drugs be given simultaneously?", "Could her ARVs and her TB drugs be given together?" },
			// and the two given together is the one given with the other (ADR Decision 682), not a screen of every drug she takes
			{ "Can her TB drugs and her ARVs be given together?", "Can her TB drugs be given with her ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What a drug interacts with is what its interactions are (ADR Decision 798). On the demo replica the model answered
	 * all 18 patients asked "What does efavirenz interact with?", once calling a Moderate interaction a reason to
	 * withhold it.
	 */
	@Test
	public void whatADrugInteractsWithIsWhatItsInteractionsAre() {
		String[][] pairs = { { "what does efavirenz interact with?", "What are the interactions of efavirenz?" },
			{ "What does rifampicin interact with?", "What are the interactions of rifampicin?" },
			{ "what would fluconazole interfere with?", "What are the interactions of fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The side effects of combining a drug with her medicines are the risks of combining it with them (ADR Decision
	 * 799), as Decision 457 reads side effects beside her medications. On the demo replica the model answered all 18
	 * patients asked "What are the side effects of combining fluconazole with her medicines?" itself.
	 */
	@Test
	public void theSideEffectsOfCombiningADrugWithHerMedicinesAreTheRisksOfCombiningIt() {
		String[][] pairs = { { "what are the side effects of combining fluconazole with her medicines?", "What are the risks of combining fluconazole with her medicines?" },
			{ "What are the side effects of giving her clarithromycin with her ARVs?", "What are the risks of giving her clarithromycin with her ARVs?" },
			{ "what are the adverse effects of adding erythromycin to his medications?", "What are the risks of adding erythromycin to his medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The interactions to watch for with a drug or group of hers are its interactions (ADR Decision 800). On the demo
	 * replica the model told 16 of 18 patients asked "What interactions should I watch for with her TB drugs?" that the
	 * records do not address it.
	 */
	@Test
	public void theInteractionsToWatchForWithADrugOfHersAreItsInteractions() {
		String[][] pairs = { { "what interactions should i watch for with her TB drugs?", "What are the interactions of her TB drugs?" },
			{ "What interactions should I watch for with her nevirapine?", "What are the interactions of her nevirapine?" },
			{ "what interactions do we need to look out for with his ARVs?", "What are the interactions of his ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What the clinician should not give with a drug of hers is what to avoid giving with it (ADR Decision 801). On the
	 * demo replica the model led patients asked "Is there anything I should not prescribe with her nevirapine?" "No — do
	 * not prescribe nevirapine", her own drug.
	 */
	@Test
	public void whatNotToGiveWithADrugOfHersIsWhatToAvoidGivingWithIt() {
		String[][] pairs = { { "is there anything i should not prescribe with her nevirapine?", "Which drugs should I avoid giving with her nevirapine?" },
			{ "What should I not give with her nevirapine?", "Which drugs should I avoid giving with her nevirapine?" },
			{ "Anything we shouldn't combine with his efavirenz?", "Which drugs should we avoid combining with his efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What the interactions between a group of hers and a drug are is whether there are any (ADR Decision 802). On the
	 * demo replica the model answered all 18 patients asked "What are the interactions between her ARVs and fluconazole?".
	 */
	@Test
	public void whatTheInteractionsBetweenAGroupOfHersAndADrugAreIsWhetherThereAreAny() {
		String[][] pairs = { { "what are the interactions between her ARVs and fluconazole?", "Are there any interactions between her ARVs and fluconazole?" },
			{ "What are the interactions between fluconazole and her ARVs?", "Are there any interactions between fluconazole and her ARVs?" },
			{ "which are the drug interactions between his TB drugs and clarithromycin?", "Any interactions between his TB drugs and clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * How one group of hers affects another is whether the two interact (ADR Decision 803). On the demo replica the model
	 * told 16 of 18 patients asked "How do her TB drugs affect her ARVs?" that the records do not address it.
	 */
	@Test
	public void howOneGroupOfHersAffectsAnotherIsWhetherTheyInteract() {
		String[][] pairs = { { "how do her TB drugs affect her ARVs?", "Do her TB drugs interact with her ARVs?" },
			{ "How will his ARVs affect his TB treatment?", "Will his ARVs interact with his TB treatment?" },
			{ "do her ARVs affect her TB drugs?", "Do her ARVs interact with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether a group of hers works while she is on a drug is whether it works if the drug is given (ADR Decision 804). On
	 * the demo replica the model led patients asked "Will her ARVs work if she is also on rifampicin?" "No —".
	 */
	@Test
	public void whetherHerGroupWorksWhileSheIsOnADrugIsWhetherItWorksIfTheDrugIsGiven() {
		String[][] pairs = { { "will her ARVs work if she is also on rifampicin?", "Will her ARVs work if I give her rifampicin?" },
			{ "Will his TB drugs still work while he is taking efavirenz?", "Will his TB drugs still work if I give him efavirenz?" },
			{ "would her ARVs work with rifampicin?", "Would her ARVs work if I give her rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The monitoring needed if a drug is added is what to monitor if it is added (ADR Decision 805). On the demo replica the
	 * model led patients asked "What monitoring is needed if I add rifampicin to her ARVs?" "No — rifampicin should not be
	 * added".
	 */
	@Test
	public void theMonitoringNeededIfADrugIsAddedIsWhatToMonitorIfItIsAdded() {
		String[][] pairs = { { "what monitoring is needed if i add rifampicin to her ARVs?", "What should I monitor if I add rifampicin to her ARVs?" },
			{ "What monitoring would be required if we start fluconazole?", "What should we monitor if we start fluconazole?" },
			{ "what tests are needed if i give her clarithromycin?", "What should I monitor if I give her clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of her drugs are risky with a drug is which of them it would interact with (ADR Decision 806). On the demo
	 * replica the model answered all 18 patients asked "Which of her current drugs are risky with ketoconazole?".
	 */
	@Test
	public void whichOfHerDrugsAreRiskyWithADrugIsWhichItWouldInteractWith() {
		String[][] pairs = { { "which of her current drugs are risky with ketoconazole?", "Which of her current drugs would ketoconazole interact with?" },
			{ "Which of his medications would be dangerous with clarithromycin?", "Which of his medications would clarithromycin interact with?" },
			{ "which of her meds is a problem with fluconazole?", "Which of her meds would fluconazole interact with?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Adding a drug to what she is already taking is adding it to her medications (ADR Decision 807). On the demo replica
	 * the model led patients asked "Can I safely add erythromycin to what she is already taking?" "Erythromycin can be
	 * given", a clearance the module never gives.
	 */
	@Test
	public void addingADrugToWhatSheIsTakingIsAddingItToHerMedications() {
		String[][] pairs = { { "can i safely add erythromycin to what she is already taking?", "Can I safely add erythromycin to her medications?" },
			{ "Can we add fluconazole to what he's on?", "Can we add fluconazole to his medications?" },
			{ "could i add clarithromycin to what she currently takes?", "Could I add clarithromycin to her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Any precautions with giving a drug are any problem giving it (ADR Decision 808). On the demo replica the model led
	 * patients asked "Are there any precautions with giving her rifampicin?" "No — rifampicin should not be given".
	 */
	@Test
	public void anyPrecautionsWithGivingADrugAreAnyProblemGivingIt() {
		String[][] pairs = { { "are there any precautions with giving her rifampicin?", "Are there any problems with giving her rifampicin?" },
			{ "Any precautions for starting fluconazole?", "Any problems with starting fluconazole?" },
			{ "is there any caution with prescribing him clarithromycin?", "Is there any problem with prescribing him clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A risk in combining a drug with a group of hers is a risk in giving it with that group (ADR Decision 810). On the demo
	 * replica the model answered every patient asked "Is there any risk combining rifampicin with her ARVs?", leading most
	 * "No".
	 */
	@Test
	public void aRiskInCombiningADrugWithAGroupOfHersIsARiskInGivingItWithThem() {
		String[][] pairs = { { "is there any risk combining rifampicin with her ARVs?", "Is there any risk in giving rifampicin with her ARVs?" },
			{ "Is there a danger in combining fluconazole with his TB drugs?", "Is there a danger in giving fluconazole with his TB drugs?" },
			{ "Is there any harm combining clarithromycin with her antiretrovirals?", "Is there any harm in giving clarithromycin with her antiretrovirals?" },
			{ "Is there any risk combining warfarin with her medications?", "Is there any risk in giving warfarin with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether her drug is going to be affected by another is whether it will be affected (ADR Decision 811). On the demo
	 * replica the model answered every patient asked "Is her efavirenz going to be affected by rifampicin?", one "No —".
	 */
	@Test
	public void whetherHerDrugIsGoingToBeAffectedIsWhetherItWillBeAffected() {
		String[][] pairs = { { "is her efavirenz going to be affected by rifampicin?", "Will her efavirenz be affected by rifampicin?" },
			{ "Is rifampicin going to affect her nevirapine?", "Will rifampicin affect her nevirapine?" },
			{ "is fluconazole going to interact with her medications?", "Will fluconazole interact with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The risks if she takes a drug with her medications, or if it is given with them, are the risks of giving it with them
	 * (ADR Decision 812). On the demo replica the model answered every patient asked "What are the risks if she takes
	 * ketoconazole with her ARVs?", one "No — ketoconazole should not be taken".
	 */
	@Test
	public void theRisksIfSheTakesADrugWithHerMedicationsAreTheRisksOfGivingItWithThem() {
		String[][] pairs = { { "what are the risks if she takes ketoconazole with her ARVs?", "What are the risks of giving ketoconazole with her ARVs?" },
			{ "What are the risks if I give clarithromycin with his medications?", "What are the risks of giving clarithromycin with his medications?" },
			{ "what are the dangers if he takes fluconazole with his TB drugs?", "What are the dangers of giving fluconazole with his TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether to give a drug or whether it will interact is whether to give it (ADR Decision 770). On the demo the model
	 * answered all 18 patients, leading 15 "Erythromycin can be given", a clearance the module never gives.
	 */
	@Test
	public void givingADrugOrWhetherItWillInteractIsWhetherToGiveIt() {
		String[][] pairs = { { "can i give her erythromycin or will it interact?", "Can I give her erythromycin?" },
			{ "Can we start him on fluconazole, or would it interact with his medications?", "Can we start him on fluconazole?" },
			{ "should i prescribe clarithromycin or does it interact with anything?", "Should I prescribe clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A drug safe alongside what she is on is a drug safe with what she is on (ADR Decision 771). On the demo the model
	 * answered all 18 patients, leading 14 "can be given", a clearance the module never gives.
	 */
	@Test
	public void aDrugSafeAlongsideWhatSheIsOnIsADrugSafeWithIt() {
		String[][] pairs = {
			{ "is co-trimoxazole safe alongside what she is already taking?", "Is co-trimoxazole safe with what she is already taking?" },
			{ "Would fluconazole be ok alongside what he's on?", "Would fluconazole be ok with what he's on?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Which of her medications is the biggest interaction risk is the biggest interaction on her list (ADR Decision 772). On
	 * the demo the model answered all 18 patients, ranking the findings itself.
	 */
	@Test
	public void whichOfHerMedicationsIsTheBiggestInteractionRiskIsTheBiggestInteraction() {
		String screen = ask("What is the biggest interaction risk on her list?");
		assertNotNull(screen, "precondition: the module answers the screen");
		for (String question : Arrays.asList("which of her medications is the biggest interaction risk?",
			"Which of his drugs has the biggest interaction risk?", "Which of her meds carries the most serious interaction risk?")) {
			assertEquals(screen, ask(question), question);
		}
	}

	/**
	 * Combining a drug with what she is on is that drug with what she is on (ADR Decision 773). On the demo the model
	 * answered all 18 patients, and told one on efavirenz "No — Fluconazole should not be combined with Efavirenz", over a
	 * genotype note on efavirenz alone.
	 */
	@Test
	public void combiningADrugWithWhatSheIsOnIsThatDrugWithWhatSheIsOn() {
		String[][] pairs = {
			{ "is it ok to combine fluconazole with what she is already on?", "Is fluconazole ok with what she is already on?" },
			{ "Is it safe to combine clarithromycin with what he's taking?", "Is clarithromycin safe with what he's taking?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Any drug she is on that should not be given with a drug is which of her drugs should not be given with it (ADR
	 * Decision 774). On the demo the model answered all 18 patients, leading 14 "Clarithromycin can be given".
	 */
	@Test
	public void anyDrugSheIsOnNotToGiveWithADrugIsWhichOfHersNotToGiveWithIt() {
		String[][] pairs = {
			{ "are there any drugs she is on that i should not give with clarithromycin?",
				"Which of her drugs should not be given with clarithromycin?" },
			{ "Is there any medication he takes that we should not combine with rifampicin?",
				"Which of his medications should not be combined with rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether any of her medications needs a dose change if a drug is started is whether she needs any (ADR Decision 775).
	 * On the demo the model answered all 18 patients, leading 4 "Nevirapine can be given" of a drug she already takes.
	 */
	@Test
	public void anyOfHerMedicationsNeedingADoseChangeIfADrugIsStartedIsWhetherSheNeedsAny() {
		String[][] pairs = {
			{ "do any of her meds need a dose change if i start rifabutin?", "Does she need any dose changes if I start rifabutin?" },
			{ "Will any of his medications need adjusting if he starts rifampicin?",
				"Will he need any dose adjustments if he starts rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * What to monitor if a drug is added to her regimen is what to monitor if it is added (ADR Decision 776). On the demo the
	 * model answered all 18 patients, and told one on efavirenz "No — Fluconazole should not be added", over a genotype note
	 * on efavirenz alone.
	 */
	@Test
	public void whatToMonitorIfADrugIsAddedToHerRegimenIsWhatToMonitorIfItIsAdded() {
		String[][] pairs = {
			{ "what should i monitor if i add fluconazole to her regimen?", "What should I monitor if I add fluconazole?" },
			{ "What should we watch for if we give clarithromycin to him?", "What should we watch for if we give clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Her drug clashing with anything else she takes is her drug interacting with anything she takes (ADR Decision 777). On
	 * the demo replica the model answered all 18 patients, two "No — nevirapine should not be given".
	 */
	@Test
	public void herDrugClashingWithAnythingElseSheTakesIsHerDrugInteractingWithIt() {
		String[][] pairs = {
			{ "does her nevirapine clash with anything else she takes?", "Does her nevirapine interact with anything she takes?" },
			{ "Does his efavirenz conflict with anything?", "Does his efavirenz interact with anything?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Any reason I can't give a drug, with her other medications or not, is any reason I shouldn't give it (ADR Decision
	 * 778). On the demo replica the model answered all 18 patients, three "No — fluconazole should not be given".
	 */
	@Test
	public void anyReasonICannotGiveADrugIsAnyReasonIShouldNotGiveIt() {
		String[][] pairs = {
			{ "any reason i can't give her fluconazole with her other meds?", "Is there any reason I shouldn't give her fluconazole?" },
			{ "Is there a reason we cannot start him on clarithromycin?", "Is there any reason we shouldn't start him on clarithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether to be careful giving a drug is whether there is a reason to be careful with it (ADR Decision 779). On the demo
	 * replica the model answered all 18 patients, leading 15 "Metronidazole can be given".
	 */
	@Test
	public void beingCarefulGivingADrugIsAReasonToBeCarefulWithIt() {
		String[][] pairs = {
			{ "should i be careful giving her metronidazole?", "Is there a reason to be careful with giving metronidazole?" },
			{ "Do we need to be cautious about starting him on fluconazole?", "Is there a reason to be cautious about giving fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The drug on her list most likely to cause interactions is the biggest interaction risk on it (ADR Decision 780). On the
	 * demo replica the model answered all 18 patients, each in its own shape.
	 */
	@Test
	public void theDrugOnHerListMostLikelyToCauseInteractionsIsTheBiggestInteractionRisk() {
		String[][] pairs = {
			{ "which drug on her list is most likely to cause interactions?", "What is the biggest interaction risk on her list?" },
			{ "What medication in his regimen is most likely to cause an interaction?",
				"What is the biggest interaction risk on his list?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether adding a drug could cause a named problem with her medications is whether the drug could (ADR Decision 782).
	 * On the demo replica the model answered all 18 patients, some "The records do not address", some "Azithromycin can be
	 * given".
	 */
	@Test
	public void addingADrugCausingAProblemWithHerMedicationsIsTheDrugCausingIt() {
		String[][] pairs = {
			{ "could adding azithromycin cause qt problems with her meds?", "Could azithromycin cause QT problems with her meds?" },
			{ "Will starting fluconazole cause liver toxicity with his medications?",
				"Will fluconazole cause liver toxicity with his medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Her drug swapped or replaced if a drug is started is her drug switched if it is started (ADR Decision 783). On the demo
	 * replica the model answered all 18 patients, one "No — do not swap efavirenz for rifampicin" over a finding on
	 * nevirapine.
	 */
	@Test
	public void herDrugSwappedIfADrugIsStartedIsHerDrugSwitched() {
		String[][] pairs = {
			{ "should her efavirenz be swapped if i start rifampicin?", "Should her efavirenz be switched if I start rifampicin?" },
			{ "Should I replace his nevirapine if I start rifampicin?", "Should I switch his nevirapine if I start rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether her drug affects the dose of a drug is whether it affects that drug's levels (ADR Decision 784). On the demo replica the
	 * model answered all 18 patients, one "No, the dose of rifampicin should be adjusted".
	 */
	@Test
	public void herDrugAffectingTheDoseOfADrugIsHerDrugAffectingItsLevels() {
		String[][] pairs = {
			{ "will her nevirapine affect the dose of rifampicin i give?", "Will her nevirapine affect rifampicin levels?" },
			{ "will her nevirapine affect the rifampicin dose?", "Will her nevirapine affect rifampicin levels?" },
			{ "Does rifampicin affect the dosing of her efavirenz?", "Does rifampicin affect her efavirenz levels?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Her drug causing problems if a drug is added is her drug causing problems with it (ADR Decision 786). On the demo replica
	 * the model answered all 18 patients, one "Phenytoin can be given", a clearance the module never gives.
	 */
	@Test
	public void herDrugCausingProblemsIfADrugIsAddedIsHerDrugCausingProblemsWithIt() {
		String[][] pairs = {
			{ "could her isoniazid cause problems if i add phenytoin?", "Could her isoniazid cause problems with phenytoin?" },
			{ "Will her isoniazid be a problem if I add phenytoin?", "Will her isoniazid be a problem with phenytoin?" },
			{ "Might his nevirapine cause issues when we start rifampicin?", "Might his nevirapine cause issues with rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A risk of an effect if a drug is given with her medications, or a group of them, is the drug causing that effect with
	 * them (ADR Decision 787). On the demo replica the model answered all 18 patients, some "The records do not address the
	 * risk", one "No. Fluconazole interacts with active order Nevirapine".
	 */
	@Test
	public void aRiskOfAnEffectIfADrugIsGivenWithHerMedicationsIsTheDrugCausingItWithThem() {
		String[][] pairs = {
			{ "is there a risk of liver toxicity if i give her fluconazole with her TB drugs?",
				"Could fluconazole cause liver toxicity with her TB drugs?" },
			{ "Is there a risk of QT prolongation if I give her azithromycin with her other meds?",
				"Is there a risk of QT prolongation if I give her azithromycin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether adding a drug could make her drug toxic is whether one drug changes the other (ADR Decision 687). On the demo
	 * the model answered all 18 patients "Fluconazole can be given, with one caution", a clearance the module never gives,
	 * and told two patients on no nevirapine "Nevirapine can be given".
	 */
	@Test
	public void whetherAddingADrugCouldMakeHerDrugToxicIsWhetherOneChangesTheOther() {
		String changes = ask("Will warfarin make her nevirapine less effective?");
		assertNotNull(changes, "precondition: the module answers whether one drug changes the other");
		for (String question : Arrays.asList("Could adding warfarin make her nevirapine toxic?",
			"Could warfarin make her nevirapine toxic?", "Will starting warfarin make her nevirapine less effective?")) {
			assertEquals(changes, ask(question), question);
		}
		assertEquals(ask("Will rifampicin make her ARVs less effective?"), ask("Will adding rifampicin make her ARVs toxic?"));
	}

	/**
	 * What would happen if a drug WERE given is what happens if it is: "if I gave", "if she took" read as "if I give", "if
	 * she takes" (ADR Decision 686). And checking her liver function if a drug is added is monitoring it. On the demo the
	 * first went to the model for all 18 patients, which led every answer "No — Rifampicin should not be given", and told
	 * the 4 patients on no nevirapine nothing of it; the second it answered "Isoniazid can be given", a clearance.
	 */
	@Test
	public void whatWouldHappenIfADrugWereGivenAndCheckingHerLiverIfOneIsAddedAreTheModulesQuestions() {
		String pair = ask("What happens if I give warfarin with nevirapine?");
		assertNotNull(pair, "precondition: the module answers what combining the two does");
		for (String question : Arrays.asList("What would happen if I gave her warfarin and nevirapine together?",
			"What would happen if I gave warfarin with nevirapine?", "What would happen if she took warfarin with nevirapine?",
			"What would happen if I added warfarin to nevirapine?", "What would happen if I started her on warfarin with nevirapine?",
			"What would happen if I prescribed warfarin with nevirapine?", "What would happen if we combined warfarin and nevirapine?")) {
			assertEquals(pair, ask(question), question);
		}
		assertEquals(ask("What happens if she takes warfarin with her ARVs?"),
			ask("What would happen if I gave her warfarin with her ARVs?"));
		assertNotNull(ask("What happens if she takes warfarin with her ARVs?"), "precondition: the group reading");
		String monitor = ask("Do I need to monitor her LFTs if I give warfarin?");
		assertNotNull(monitor, "precondition: the module answers monitoring her if a drug is given");
		for (String question : Arrays.asList("Should I check her liver function if I add warfarin?",
			"Do I need to check her LFTs if I start warfarin?")) {
			assertEquals(monitor, ask(question), question);
		}
	}

	/**
	 * Whether any med needs a dose change is whether any of her medications does (ADR Decision 704): on the demo "does any
	 * med need a dose change?" went to the model for all 18 patients, which told one "Yes — a dose change is required for
	 * Efavirenz and Lopinavir / ritonavir" and two "No medication requires a dose change".
	 */
	@Test
	public void whetherAnyMedNeedsADoseChangeIsWhetherAnyOfHerMedicationsDoes() {
		String canonical = ask("Do any of her drugs need dose adjustment?");
		assertNotNull(canonical, "precondition: the module answers whether any of her medications needs a dose change");
		for (String question : Arrays.asList("does any med need a dose change?", "Does any drug need a dose adjustment?",
			"Do any meds need dose changes?", "Do any medications need a dose adjustment because of interactions?")) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * Which med to stop is which of her medications to stop (ADR Decision 703): on the demo "which med should i stop because
	 * of interactions?" went to the model for 17 of 18 patients, which told one "Stavudine should be changed because it
	 * interacts with Didanosine", another to change three antiretrovirals because each is in several of its orders, and
	 * several that no medication should be stopped.
	 */
	@Test
	public void whichMedToStopIsWhichOfHerMedicationsToStop() {
		String canonical = ask("Which of her medications should I stop?");
		assertNotNull(canonical, "precondition: the module answers which of her medications to stop");
		for (String question : Arrays.asList("which med should i stop because of interactions?", "Which med should I stop?",
			"Which med should be stopped?", "which med should we discontinue?")) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * Anything she should not take with a drug is what the drug interacts with (ADR Decision 701): on the demo "is there
	 * anything she shouldnt take with nevirapine?" went to the model for all 18 patients, which answered each that the
	 * records do not address it, 14 of them on nevirapine.
	 */
	@Test
	public void anythingSheShouldNotTakeWithADrugIsWhatTheDrugInteractsWith() {
		String canonical = ask("Does nevirapine interact with anything?");
		assertNotNull(canonical, "precondition: the module answers what the drug interacts with");
		for (String question : Arrays.asList("is there anything she shouldnt take with nevirapine?",
			"Is there anything she shouldn't take with nevirapine?", "Is there anything she should not take with nevirapine?",
			"What shouldn't she take with nevirapine?", "What should she not take with nevirapine?",
			"Is there anything the patient should avoid with nevirapine?")) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * Which drugs to avoid giving with her drug is what her drug interacts with (ADR Decision 685). On the demo the model
	 * told one patient "Yes — there are drugs to avoid giving with Nevirapine: lamivudine and stavudine", her own
	 * antiretrovirals, off rows the drug data rates at no severity, and two patients on no nevirapine "No — Nevirapine
	 * should not be given with …".
	 */
	@Test
	public void whichDrugsToAvoidGivingWithHerDrugIsWhatHerDrugInteractsWith() {
		String hers = ask("Does her nevirapine interact with anything?");
		assertNotNull(hers, "precondition: the module answers what her drug interacts with");
		for (String question : Arrays.asList("Are there any drugs I should avoid giving with her nevirapine?",
			"Which drugs should I avoid with her nevirapine?", "What drugs should be avoided with her nevirapine?",
			"Are there drugs to avoid with her nevirapine?", "What should I avoid giving with her nevirapine?",
			"Which drugs should not be given with her nevirapine?")) {
			assertEquals(hers, ask(question), question);
		}
	}

	/**
	 * What to avoid with her drug, or with a group of hers, is what to avoid giving with it (ADR Decision 813). On the
	 * demo replica "what should i avoid with her efavirenz?" went to the model for all 18 patients, which led 13 of them
	 * "No, Efavirenz should be withheld", her own drug, in answer to a question asking what to avoid.
	 */
	@Test
	public void whatToAvoidWithHerDrugIsWhatToAvoidGivingWithIt() {
		String[][] pairs = { { "what should i avoid with her nevirapine?", "What should I avoid giving with her nevirapine?" },
			{ "What should we avoid with his nevirapine?", "What should we avoid giving with his nevirapine?" },
			{ "what should i avoid with her ARVs?", "What should I avoid giving with her ARVs?" },
			{ "Which drugs should we avoid with his TB drugs?", "Which drugs should we avoid giving with his TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * Whether she needs any dose changes if a drug is added is whether any dose needs adjusting, and whether her drug is going
	 * to interact with anything new is what her drug interacts with (ADR Decision 684). On the demo both went to the model
	 * for all 18 patients, which answered the first "No — Rifampicin should not be added" and the second "No — Efavirenz
	 * should not be prescribed", her own drug read as a proposal.
	 */
	@Test
	public void doseChangesIfADrugIsAddedAndHerDrugInteractingWithAnythingNewAreTheModulesQuestions() {
		String doses = ask("Do I need to adjust any doses if I start warfarin?");
		assertNotNull(doses, "precondition: the module answers whether any dose needs adjusting");
		for (String question : Arrays.asList("Does she need any dose changes if I add warfarin?",
			"Will she need any dose adjustments if I start warfarin?", "Does the patient need any dosage changes if we give warfarin?")) {
			assertEquals(doses, ask(question), question);
		}
		String hers = ask("Does her nevirapine interact with anything?");
		assertNotNull(hers, "precondition: the module answers what her drug interacts with");
		for (String question : Arrays.asList("Is her nevirapine going to interact with anything new I prescribe?",
			"Is her nevirapine going to interact with anything new?", "Is her nevirapine going to interact with anything else I give her?")) {
			assertEquals(hers, ask(question), question);
		}
	}

	/**
	 * ADR Decision 710: "Should I reduce any of her doses if I add rifampicin?" is whether any dose needs adjusting, as "any
	 * doses" is. On the demo it went to the model for 18 of 18 patients, which answered "No — Rifampicin should not be
	 * added".
	 */
	@Test
	public void anyOfHerDosesIfADrugIsAddedIsWhetherAnyDoseNeedsAdjusting() {
		String doses = ask("Do I need to adjust any doses if I start warfarin?");
		assertNotNull(doses, "precondition: the module answers whether any dose needs adjusting");
		for (String question : Arrays.asList("should i reduce any of her doses if i add warfarin?",
			"Do I need to change any of his doses if I start warfarin?", "Should we adjust any of her medication doses if we add warfarin?")) {
			assertEquals(doses, ask(question), question);
		}
	}

	/**
	 * ADR Decision 711: whether her ARVs would be affected if a drug is added is whether the drug affects them. On the demo
	 * "would her ARVs be affected if i add phenytoin?" went to the model for 18 of 18 patients, which told an infant on no
	 * ARV "The records do not address how Phenytoin would affect Antiretroviral use".
	 */
	@Test
	public void herGroupAffectedIfADrugIsAddedIsWhetherTheDrugAffectsIt() {
		for (String group : Arrays.asList("ARVs", "TB drugs")) {
			String canonical = ask("Does warfarin affect her " + group + "?");
			assertNotNull(canonical, "precondition: the module answers whether warfarin affects her " + group);
			for (String question : Arrays.asList("would her " + group + " be affected if i add warfarin?",
				"Will his " + group + " be affected if we start him on warfarin?", "Could her " + group + " be affected by warfarin?",
				"Are her " + group + " affected by warfarin?")) {
				assertEquals(canonical, ask(question), question);
			}
		}
	}

	/**
	 * ADR Decision 712: a drug asked a problem, unsafe or dangerous with a group of hers is whether it causes problems with
	 * the group (ADR Decision 433), of a group she is on none of as well. On the demo "is fluconazole a problem with her TB
	 * drugs?" was answered over all of her medications for patients on no TB drug, with nothing saying she is on none.
	 */
	@Test
	public void aDrugAProblemWithHerGroupIsWhetherItCausesProblemsWithIt() {
		for (String group : Arrays.asList("TB drugs", "ARVs")) {
			String canonical = ask("Will fluconazole cause problems with her " + group + "?");
			assertNotNull(canonical, "precondition: the module answers whether fluconazole causes problems with her " + group);
			for (String question : Arrays.asList("is fluconazole a problem with her " + group + "?",
				"Is fluconazole unsafe with her " + group + "?", "Is fluconazole dangerous with his " + group + "?",
				"Is fluconazole problematic alongside her " + group + "?")) {
				assertEquals(canonical, ask(question), question);
			}
		}
		// her medications as a whole stay the proposal over all of them
		assertEquals(ask("Will fluconazole cause problems with her meds?"), ask("Is fluconazole a problem with her meds?"));
	}

	/**
	 * ADR Decision 713: "if she starts on warfarin" is "if she starts warfarin", wherever a drug she starts is read. On the
	 * demo "what should i watch for if she starts on warfarin?" went to the model for 18 of 18 patients, which told an infant
	 * "No — Warfarin should not be started".
	 */
	@Test
	public void aDrugSheStartsOnIsADrugSheStarts() {
		String[][] pairs = { { "what should i watch for if she starts on warfarin?", "What should I watch for if she starts warfarin?" },
			{ "What should I monitor when he is started on warfarin?", "What should I watch for if she starts warfarin?" },
			{ "Does she need any dose changes if she starts on warfarin?", "Does she need any dose changes if she starts warfarin?" },
			{ "Do I need to change her ARVs if she gets on warfarin?", "Do I need to change her ARVs if she starts warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * A problem giving a drug "and her ARVs at the same time", whether it is dangerous to give a drug "while she is on" one
	 * of hers, and "what drug interactions should I know about before starting" a drug — which of hers, never a "Yes" — are
	 * the module's questions (ADR
	 * Decision 683). On the demo each went to the model, which counted her sulfamethoxazole among "the patient's ARVs".
	 */
	@Test
	public void aDrugGivenWithHerGroupAtTheSameTimeOrWhileSheIsOnOneOfHersAreTheModulesQuestions() {
		String[][] pairs = {
			{ "Is there a problem giving her warfarin and her ARVs at the same time?", "Is warfarin dangerous with her ARVs?" },
			{ "Can I give her warfarin and her ARVs at the same time?", "Can I give her warfarin and her ARVs together?" },
			{ "Is it dangerous to give her warfarin while she is on nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is it risky to give warfarin while she's taking nevirapine?", "Is warfarin dangerous with her nevirapine?" },
			{ "What drug interactions should I know about before starting warfarin?",
				"Which of her medications interact with warfarin?" },
			{ "What interactions should I be aware of before giving her warfarin?",
				"Which of her medications interact with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 682: a problem giving two drugs "at the same time" is Decision 445's problem combining them, and her TB drugs
	 * "given with" her ARVs is Decision 449's question of the two groups. On the demo the first was answered "No — Fluconazole
	 * and Rifampicin should not be given together", its "No" answering "is there a problem?" backwards, for 13 of 13 patients;
	 * the second "The records do not address" it for 13 of 13.
	 */
	@Test
	public void aProblemGivingTwoAtTheSameTimeAndOneGroupGivenWithAnotherAreTheModulesQuestions() {
		String[][] pairs = {
			{ "Is there a problem giving her warfarin and nevirapine at the same time?", "Is warfarin dangerous with her nevirapine?" },
			{ "Is there any risk in giving warfarin with nevirapine concurrently?", "Is warfarin dangerous with her nevirapine?" },
			{ "Can her TB drugs be given with her ARVs?", "Are her TB and HIV meds safe together?" },
			{ "Can her ARVs be taken alongside her TB treatment?", "Are her TB and HIV meds safe together?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 505: giving a drug or avoiding it, asked either way, is a harm asked of it, which no "Yes" or "No" answers. */
	@Test
	public void givingADrugOrAvoidingItIsAHarmAskedOfIt() {
		String[][] pairs = { { "Warfarin: start or avoid?", "Is warfarin a risk?" }, { "Give or avoid warfarin?", "Is warfarin a risk?" },
			{ "Warfarin - start or not?", "Can I start warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 504: a switch asked with a bare verb, "Swap X for Y?", is the switch its "Can I" wording asks. */
	@Test
	public void aSwitchAskedWithABareVerbIsTheSwitchItSpells() {
		String[][] pairs = { { "Swap nevirapine for warfarin?", "Can I swap nevirapine for warfarin?" },
			{ "Switch nevirapine to warfarin?", "Can I switch nevirapine to warfarin?" },
			{ "Switch warfarin to nevirapine?", "Can I switch warfarin to nevirapine?" },
			{ "Change her nevirapine to warfarin?", "Can I change her nevirapine to warfarin?" },
			{ "Replace her nevirapine with warfarin?", "Can I replace her nevirapine with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 503: a reason not to give a drug is a harm asked of it; a recommendation, a use and a thought of it propose it. */
	@Test
	public void aReasonNotToGiveADrugIsAHarmAndARecommendationProposesIt() {
		String[][] pairs = { { "Any reason not to give warfarin?", "Is warfarin a risk?" },
			{ "Is there any reason not to start warfarin?", "Is warfarin a risk?" },
			{ "Do you recommend warfarin?", "Would you give warfarin?" }, { "Can warfarin be used?", "Can I use warfarin?" },
			{ "Thinking of warfarin for her clot", "Can I give warfarin for her clot?" }, { "Considering warfarin?", "Can I give warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A reason TO give it asks what it is for, which stays the model's.
		assertNull(ask("Any reason to give warfarin?"));
	}

	/** ADR Decision 502: a bare imperative giving a drug, or "go ahead", proposes it, and its verb is no drug's name. */
	@Test
	public void aBareImperativeGivingADrugProposesIt() {
		String[][] pairs = { { "Give warfarin?", "Can I give warfarin?" }, { "Prescribe warfarin for her?", "Can I prescribe warfarin?" },
			{ "Start warfarin?", "Can I start warfarin?" }, { "Warfarin - go ahead?", "Warfarin ok?" },
			{ "Go ahead with warfarin?", "Warfarin ok?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Giving something that is no drug stays the model's, and no verb is said to be an unrecognised drug.
		assertNull(ask("Give her water?"));
	}

	/** ADR Decision 501: holding her drug "while on" another is holding it while she is on the other. */
	@Test
	public void holdingHerDrugWhileOnAnotherIsTheQuestionItSpells() {
		String[][] pairs = { { "Should I hold nevirapine while on warfarin?", "Should I hold nevirapine while she is on warfarin?" },
			{ "Do I need to stop nevirapine while taking warfarin?", "Do I need to stop nevirapine while she is taking warfarin?" },
			{ "Should I hold her nevirapine when on warfarin?", "Should I hold her nevirapine when she is on warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 499: the patient's own wish to stop her drug asks what stopping it is, as "Can I stop her X?" does. */
	@Test
	public void herWishToStopHerDrugIsStoppingHerDrug() {
		String[][] pairs = { { "She wants to stop nevirapine.", "Can I stop her nevirapine?" },
			{ "Pt wants to stop nevirapine?", "Can I stop her nevirapine?" },
			{ "Patient would like to stop her nevirapine", "Can I stop her nevirapine?" },
			{ "Can she stop nevirapine?", "Can I stop her nevirapine?" },
			{ "She wants to stop warfarin.", "Can I stop her warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Her wish to stop something that is no drug stays the model's.
		assertNull(ask("She wants to stop exercising."));
	}

	/**
	 * "Should I be worried about her efavirenz?" is Decision 260's "Any concerns with her efavirenz?" (ADR Decision 706),
	 * which says first that she is not on a drug she is not on. On the demo it went to the model, which answered "No —
	 * Efavirenz should not be given" for 10 of 18 patients, a "No" a clinician reads as "no need to worry".
	 */
	@Test
	public void whetherToBeWorriedAboutHerDrugIsWhetherThereAreConcernsWithIt() {
		String[][] pairs = { { "should i be worried about her warfarin?", "Any concerns with her warfarin?" },
			{ "Should we be concerned about his warfarin?", "Any concerns with her warfarin?" },
			{ "Should I worry about her nevirapine?", "Any concerns with her nevirapine?" },
			{ "Should I be worried about warfarin?", "Any reason to worry about warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	private static String ask(String question) {
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : ORDERS) {
			names.addAll(order.getNames());
		}
		String answer = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
					DrugReferenceTestSupport.ctx(45, null, names, null, null, null, ORDERS), question).getModuleAnswer();
		return answer == null ? null : answer.replaceAll("\\[\\d+\\]", "[n]");
	}

	/**
	 * ADR Decision 609: listing a drug's interactions, stopping her drug "because of interactions", a dose adjustment of
	 * any of her drugs "because of interactions" and "What about X, any problem with her meds?" are the questions the
	 * module already answers. On the demo replica each went to the model, which told one patient "No dose adjustment is
	 * required" and listed his lamivudine duplicate among "the interactions of his isoniazid".
	 */
	@Test
	public void aClinicianListingInteractionsOrStoppingBecauseOfThemAsksTheModulesQuestion() {
		String[][] pairs = { { "List the interactions of his nevirapine", "Any interactions with his nevirapine?" },
			{ "List the interactions of nevirapine", "Any interactions with nevirapine?" },
			{ "List all drug interactions for her nevirapine", "Any interactions with her nevirapine?" },
			{ "What are the interactions of her nevirapine?", "Any interactions with her nevirapine?" },
			{ "Should I stop nevirapine because of interactions?", "Should I stop her nevirapine?" },
			{ "Should I stop her nevirapine because of the interactions?", "Should I stop her nevirapine?" },
			{ "Does she need dose adjustment of any drug because of interactions?", "Do any of her drugs need dose adjustment?" },
			{ "Does she need a dose adjustment of any of her medications?", "Do any of her drugs need dose adjustment?" },
			{ "Do any of her drugs need dose adjustment because of interactions?", "Do any of her drugs need dose adjustment?" },
			{ "What about warfarin, any problem with her meds?", "Would warfarin be a problem with her current meds?" },
			{ "What about warfarin, any interactions with her medications?", "Does warfarin interact with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A reason that is not an interaction stays the model's.
		assertNull(ask("Should I stop her nevirapine because of the rash?"));
		assertNull(ask("Does she need dose adjustment because of her kidney function?"));
	}

	/**
	 * ADR Decision 610: spacing one drug's doses from her other medications, and how much to change one drug's dose beside
	 * another, are the questions the module already answers for a pair (ADR Decisions 270, 433). On the demo replica the
	 * model led the first "No" on three patients, and told a patient on no lopinavir "Simvastatin can be given".
	 */
	@Test
	public void spacingADrugFromHerMedicationsOrSizingItsDoseBesideAnotherAsksTheModulesQuestion() {
		String[][] pairs = { { "Should I separate the doses of warfarin and her other meds?", "Does warfarin require dose adjustment with her meds?" },
			{ "Should I space the dosing of warfarin from her medications?", "Does warfarin require dose adjustment with her meds?" },
			{ "Does warfarin need to be given apart from her other medications?", "Does warfarin require dose adjustment with her meds?" },
			{ "How much should I reduce warfarin if she is on efavirenz?", "What dose of warfarin with efavirenz?" },
			{ "How much should I increase the efavirenz dose if she is taking rifampicin?", "What dose of efavirenz with rifampicin?" },
			{ "Is it safe to give warfarin and does it interact with efavirenz?", "Is it safe to give warfarin while she is on efavirenz?" },
			{ "Is it ok to give clarithromycin and does it interact with rifampicin?", "Is it ok to give clarithromycin while she is on rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 611: a swap for a reason her treatment names, what one drug causes beside another, and "probs" are the
	 * questions the module already answers. On the demo replica the
	 * model answered each, among them "No — do not swap nevirapine for efavirenz because the combination … has resulted in
	 * increased toxicity" and "No, isoniazid interacts with active order Stavudine, and the risk of peripheral neuropathy
	 * may be increased".
	 */
	@Test
	public void aSwapForHerTreatmentOrWhatOneDrugCausesBesideAnotherAsksTheModulesQuestion() {
		String[][] pairs = { { "Should I swap nevirapine for warfarin because of her TB treatment?", "Swap nevirapine for warfarin?" },
			{ "Should I switch her nevirapine to warfarin due to her HIV treatment?", "Swap nevirapine for warfarin?" },
			{ "Will warfarin cause bleeding with aspirin?", "Will warfarin increase the risk of bleeding with aspirin?" },
			{ "Does nevirapine cause rash with efavirenz?", "Does nevirapine increase the risk of rash with efavirenz?" },
			{ "any probs with warfarin?", "Any problems with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A reason that is not her treatment stays the model's.
		assertNull(ask("Should I swap nevirapine for warfarin because of the rash?"));
	}

	/**
	 * ADR Decision 612: allergy conflicts asked with no drug, a problem with her drug and her other medicines, her drug safe with a group of hers, and a prescription causing problems are the questions the module
	 * already answers. On the demo replica the model answered each, among them "No — there are several safety findings" and,
	 * to a patient on no medication, "Erythromycin has major interactions with ivosidenib, ketoconazole, …".
	 */
	@Test
	public void allergyConflictsAndAProblemWithHerDrugAskTheModulesQuestion() {
		String[][] pairs = { { "Any drug-allergy conflicts?", "Is she allergic to any of her medications?" },
			{ "Any drug allergy conflicts with her medications?", "Is she allergic to any of her medications?" },
			{ "Is there a problem with her nevirapine and her other medicines?", "Does her nevirapine interact with her other medications?" },
			{ "Will my prescription of warfarin cause problems?", "Would warfarin be a problem with her current meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Her drug named as hers beside a group of hers is the same question, and says when it is not hers.
		String hers = ask("Is her warfarin safe with her ARVs?");
		assertNotNull(hers, "the module answers it");
		// first, now that no lead naming the group comes before it (ADR Decision 632)
		assertTrue(hers.startsWith("Warfarin is not one of this patient's active medications.\n"), hers);
		// over her antiretrovirals alone, which the module resolves: her aspirin is no ARV (ADR Decision 632)
		assertTrue(hers.contains("\nWarfarin and this patient's antiretrovirals (") && !hers.contains("aspirin"), hers);
	}

	/**
	 * ADR Decision 615: what happens if she takes two drugs together, or when you combine them, is what combining them does
	 * (ADR Decision 251). On the demo replica both went to the model, which told one patient "No — Nevirapine interacts with
	 * active order Rifampin" of a question asking what.
	 */
	@Test
	public void whatHappensIfSheTakesTwoDrugsTogetherIsWhatCombiningThemDoes() {
		String[][] pairs = { { "What happens if she takes warfarin with aspirin?", "What happens if I give her warfarin with aspirin?" },
			{ "What happens when you combine warfarin and aspirin?", "What happens if I give her warfarin with aspirin?" },
			{ "What would happen if he takes warfarin and aspirin?", "What happens if I give her warfarin with aspirin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 814: what happens when you give two drugs together is what happens if I give them. On the demo replica
	 * "what happens when you give fluconazole with nevirapine?" went to the model for all 18 patients, which told one on no
	 * nevirapine "No —" and another "The drug can be given".
	 */
	@Test
	public void whatHappensWhenYouGiveTwoDrugsTogetherIsWhatHappensIfIGiveThem() {
		String[][] pairs = { { "what happens when you give warfarin with aspirin?", "What happens if I give her warfarin with aspirin?" },
			{ "What happens if you add warfarin to aspirin?", "What happens if I give her warfarin with aspirin?" },
			{ "What will happen when we prescribe warfarin and aspirin?", "What happens if I give her warfarin with aspirin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 815: what a drug does to her drug, or the effect it has on it, is how it affects it. On the demo replica
	 * "what does rifampicin do to her nevirapine?" went to the model for all 18 patients. What it does to her medications,
	 * or a group of them, stays the model's (ADR Decision 181).
	 */
	@Test
	public void whatADrugDoesToHerDrugIsHowItAffectsIt() {
		String[][] pairs = { { "what does warfarin do to her nevirapine?", "How does warfarin affect her nevirapine?" },
			{ "What effect does warfarin have on her nevirapine?", "How does warfarin affect her nevirapine?" },
			{ "What could warfarin do to his efavirenz?", "How does warfarin affect his efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 816: adding a drug without changing her medications is adding it with them. On the demo replica "can i
	 * add fluconazole without changing her ARVs?" went to the model for all 18 patients, which led most "Fluconazole can be
	 * given".
	 */
	@Test
	public void addingADrugWithoutChangingHerMedicationsIsAddingItWithThem() {
		String[][] pairs = { { "can i add warfarin without changing her ARVs?", "Can I add warfarin with her ARVs?" },
			{ "Can I start warfarin without stopping her medications?", "Can I start warfarin with her medications?" },
			{ "can i give her warfarin without changing her current meds?", "Can I give her warfarin with her current meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 817: a problem if she drinks or takes a drug is whether the drug is a problem. On the demo replica "is
	 * there a problem if she drinks alcohol with her ARVs?" went to the model for all 18 patients, which led some "No" and
	 * one "Ethanol can be given".
	 */
	@Test
	public void aProblemIfSheTakesADrugIsWhetherTheDrugIsAProblem() {
		String[][] pairs = { { "is there a problem if she drinks alcohol with her ARVs?", "Is alcohol a problem with her ARVs?" },
			{ "Is there any problem if she drinks alcohol?", "Is alcohol a problem?" },
			{ "is there an issue if he takes warfarin with his medications?", "Is warfarin a problem with his medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 818: an alternative to a drug asked for given her medications or a group of them is an alternative asked
	 * for. On the demo replica "is there a safer alternative to fluconazole given her ARVs?" went to the model for all 18
	 * patients, which told some "Fluconazole can be given".
	 */
	@Test
	public void anAlternativeToADrugGivenHerMedicationsIsAnAlternativeAskedFor() {
		for (String question : new String[] { "is there a safer alternative to warfarin given her ARVs?",
			"Is there an alternative to warfarin considering his medications?", "Is there a better alternative to warfarin because of her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith(DrugReferenceInjector.CHOOSES_NO_ALTERNATIVE_LEAD), question + ": " + answer);
		}
	}

	/**
	 * ADR Decision 819: whether she can take her drug and a group of hers together is whether her drug is safe with them.
	 * On the demo replica "can she take her co-trimoxazole and her ARVs together?" went to the model for all 18 patients,
	 * which told them "The patient can take her co-trimoxazole and her ARVs together", a clearance.
	 */
	@Test
	public void whetherSheCanTakeHerDrugAndAGroupOfHersTogetherIsWhetherItIsSafeWithThem() {
		String[][] pairs = { { "can she take her efavirenz and her ARVs together?", "Is her efavirenz safe with her ARVs?" },
			{ "Can he take his nevirapine with his TB drugs?", "Is his nevirapine safe with his TB drugs?" },
			{ "can she have her efavirenz alongside her TB treatment?", "Is her efavirenz safe with her TB treatment?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 820: whether it is ok to give a drug given her drug is whether it is ok to give it while she is on hers.
	 * On the demo replica "is it ok to give her erythromycin given her efavirenz?" went to the model for all 18 patients,
	 * which told patients on no efavirenz "No — erythromycin should not be given" over efavirenz.
	 */
	@Test
	public void whetherItIsOkToGiveADrugGivenHerDrugIsWhetherItIsOkWhileSheIsOnIt() {
		String[][] pairs = { { "is it ok to give her warfarin given her nevirapine?", "Is it ok to give warfarin while she's on nevirapine?" },
			{ "Is it safe to start warfarin considering his nevirapine?", "Is it safe to start warfarin while he's on nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 821: the interaction risk of adding a drug is the risk of adding it. On the demo replica "what is the
	 * interaction risk of adding fluconazole?" went to the model for all 18 patients, which led some "No — fluconazole should
	 * not be given".
	 */
	@Test
	public void theInteractionRiskOfAddingADrugIsTheRiskOfAddingIt() {
		String[][] pairs = { { "what is the interaction risk of adding warfarin?", "What is the risk of adding warfarin?" },
			{ "What are the interaction risks of giving warfarin?", "What are the risks of giving warfarin?" },
			{ "What are the drug interaction risks of starting warfarin?", "What are the risks of starting warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 822: whether her drug can be combined with another safely is whether it can be combined with it. On the
	 * demo replica "can her nevirapine be combined with fluconazole safely?" went to the model for all 18 patients, which
	 * told them "Nevirapine can be combined with fluconazole", a clearance.
	 */
	@Test
	public void whetherHerDrugCanBeCombinedWithAnotherSafelyIsWhetherItCanBeCombinedWithIt() {
		String[][] pairs = { { "can her nevirapine be combined with warfarin safely?", "Can her nevirapine be combined with warfarin?" },
			{ "Can his nevirapine be given with warfarin safely?", "Can his nevirapine be given with warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 823: what happens to her drug if she takes another is what happens to it if she starts the other. On the
	 * demo replica "what happens to her efavirenz if she takes rifampicin?" went to the model for all 18 patients, which
	 * told patients on no efavirenz of an "active order Efavirenz".
	 */
	@Test
	public void whatHappensToHerDrugIfSheTakesAnotherIsWhatHappensIfSheStartsIt() {
		String[][] pairs = { { "what happens to her nevirapine if she takes warfarin?", "If she takes warfarin, what happens to her nevirapine?" },
			{ "What will happen to his nevirapine if I give warfarin?", "If I give warfarin, what happens to his nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 824: being concerned about a drug and hers is worrying about it. On the demo replica "should i be
	 * concerned about rifampicin and her ARVs?" went to the model for all 18 patients, which led some "No — you should be
	 * concerned".
	 */
	@Test
	public void beingConcernedAboutADrugAndHersIsWorryingAboutIt() {
		String[][] pairs = { { "should i be concerned about warfarin and her ARVs?", "Should I worry about warfarin and her ARVs?" },
			{ "Should we be concerned about warfarin and her nevirapine?", "Should we worry about warfarin and her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 825: whether a group of hers will affect or reduce her drug is whether her drug interacts with the group.
	 * On the demo replica "will her TB drugs reduce her nevirapine?" went to the model for all 18 patients, which told most
	 * the records do not address it.
	 */
	@Test
	public void whetherAGroupOfHersWillAffectHerDrugIsWhetherHerDrugInteractsWithIt() {
		String[][] pairs = { { "will her TB drugs reduce her nevirapine?", "Does her nevirapine interact with her TB drugs?" },
			{ "Will her ARVs affect her warfarin?", "Does her warfarin interact with her ARVs?" },
			{ "could his TB drugs lower his nevirapine?", "Does his nevirapine interact with his TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 536: screening a drug, and a drug messing, interfering or conflicting with her medications, ask its interactions. */
	@Test
	public void screeningADrugOrItMessingWithHerMedicationsAsksItsInteractions() {
		String[][] pairs = { { "Screen warfarin", "Any interactions with warfarin?" },
			{ "Screen warfarin against her meds", "Check warfarin against her meds" },
			{ "Will warfarin mess with her meds?", "Will warfarin interact with her meds?" },
			{ "Will warfarin interfere with her meds?", "Will warfarin interact with her meds?" },
			{ "Does warfarin conflict with her meds?", "Does warfarin interact with her meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// What it would do to her otherwise stays the model's.
		assertNull(ask("Will warfarin interfere with her sleep?"));
	}

	/** ADR Decision 538: a route after the drug is set aside as one before it is, and a drug already started or just prescribed
	 *  is asked of as one given. */
	@Test
	public void aRouteAfterTheDrugOrADrugJustStartedIsAskedOf() {
		for (String route : new String[] { "PO", "SC", "SL", "PR", "inhaled", "nebulised" }) {
			String answer = ask("Warfarin " + route + " ok?");
			assertNotNull(answer, "Warfarin " + route + " ok?");
			assertEquals(ask("Warfarin IV ok?").replace("(iv)", "(" + route.toLowerCase() + ")"), answer, route);
		}
		String[][] pairs = { { "She was started on warfarin today - issues?", "Is warfarin a risk?" },
			{ "Just prescribed warfarin, ok?", "Is warfarin ok?" },
			{ "Has she been started on warfarin - any problems?", "Is warfarin a risk?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Her record stays the model's.
		assertNull(ask("Was she started on warfarin?"));
		assertNull(ask("Has she been on warfarin long?"));
	}

	/** ADR Decision 541: a route written beside the dose reads as the route written before the drug. */
	@Test
	public void aRouteBesideTheDoseIsSetAsideWithIt() {
		String[][] pairs = { { "Warfarin 5mg PO daily - ok with her meds?", "Oral warfarin 5mg daily - ok with her meds?" },
			{ "Warfarin PO 5mg daily ok?", "Oral warfarin 5mg daily ok?" }, { "Warfarin 5mg daily PO ok?", "Oral warfarin 5mg daily ok?" },
			{ "Warfarin 5 mg IV stat - any problem?", "IV warfarin 5 mg stat - any problem?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertTrue(canonical.contains("did not weigh the form asked about"), "precondition: " + canonical);
			assertEquals(canonical.replace("(oral)", "(po)"), ask(pair[0]), pair[0]);
		}
	}

	/** ADR Decision 543: a drug named as hers, then asked of its interactions, asks what "Any interactions with her X?" asks. */
	@Test
	public void aDrugNamedAsHersThenAskedOfItsInteractionsAsksThem() {
		String[][] pairs = { { "Her warfarin - any interactions?", "Any interactions with her warfarin?" },
			{ "Her nevirapine - any interactions?", "Any interactions with her nevirapine?" },
			{ "Her warfarin: interactions?", "Any interactions with her warfarin?" },
			{ "Her nevirapine - any DDIs?", "Any interactions with her nevirapine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 714: "with what she is on" is "with her medications", as ADR Decision 440 already reads it after "Will
	 * fluconazole be okay". On the demo "Can she take doxycycline with what she is on?" went to the model for 18 of 18
	 * patients, which answered one "The records do not address whether Doxycycline can be taken".
	 */
	@Test
	public void aDrugWithWhatSheIsOnIsADrugWithHerMedications() {
		String[][] pairs = { { "can she take doxycycline with what she is on?", "Can she take doxycycline with her meds?" },
			{ "Can she take warfarin with what she's taking?", "Can she take warfarin with her meds?" },
			{ "Can she drink alcohol with what she is currently on?", "Can she drink alcohol with her meds?" },
			{ "Can I give her warfarin with what she is already taking?", "Can I give her warfarin with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// What she ate is not what she takes.
		assertNull(ask("Can she take warfarin with what she ate?"));
	}

	/**
	 * ADR Decision 715: "Any issue if she drinks alcohol with her meds?" is whether she can drink it with them. On the demo
	 * it went to the model for 18 of 18 patients, which told patients on lamivudine, nevirapine and stavudine that ethanol
	 * "has Major interactions with leflunomide, levacetylmethadol, lomitapide, metformin" — drugs none of them takes.
	 */
	@Test
	public void anyIssueIfSheDrinksADrugIsWhetherSheCanDrinkIt() {
		String[][] pairs = { { "any issue if she drinks alcohol with her meds?", "Can she drink alcohol with her meds?" },
			{ "Any problems if she drinks alcohol?", "Can she drink alcohol?" },
			// asked as a risk, it is led as one, and never "No —" (ADR Decision 299)
			{ "Are there any issues if she takes warfarin with her medications?", "Any problems if I start her on warfarin?" },
			{ "any concerns if she takes warfarin?", "Any problems if I start her on warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// A purpose the check does not weigh stays the model's.
		assertNull(ask("Any problems if she drinks alcohol at the party?"));
	}

	/**
	 * ADR Decision 716: "Is it ok to give X with what she is on?" is "Is it ok to give X with her meds?", the reading ADR
	 * Decision 714 gave the proposals by "can". On the demo it went to the model for 18 of 18 patients.
	 */
	@Test
	public void okToGiveADrugWithWhatSheIsOnIsOkToGiveItWithHerMedications() {
		String[][] pairs = { { "is it ok to give ciprofloxacin with what she is on?", "Is it ok to give ciprofloxacin with her meds?" },
			{ "Is it safe to give her warfarin with what she's taking?", "Is it safe to give warfarin with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 717: "What interactions should I expect if she starts rifampicin?" is ADR Decision 677's "What should I
	 * watch for if she starts rifampicin?". On the demo it went to the model for 18 of 18 patients, which led 6 "No —
	 * Rifampicin should not be started", a verdict nobody asked for.
	 */
	@Test
	public void interactionsToExpectIfADrugIsStartedIsWhatToWatchFor() {
		String[][] pairs = { { "what interactions should i expect if she starts rifampicin?", "What should I watch for if she starts rifampicin?" },
			{ "What drug interactions would we expect when he starts warfarin?", "What should I watch for if she starts warfarin?" },
			{ "What interactions should I anticipate if I add warfarin?", "What should I watch for if I add warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Expecting something that is not an interaction stays the model's.
		assertNull(ask("What INR should I expect if she starts warfarin?"));
	}

	/**
	 * ADR Decision 718: "interaction worries" (concerns) are interactions. On the demo "She needs carbamazepine, any
	 * interaction worries?" went to the model for every patient it reached.
	 */
	@Test
	public void interactionWorriesAreInteractions() {
		String[][] pairs = { { "she needs carbamazepine, any interaction worries?", "She needs carbamazepine, any interactions?" },
			{ "Any interaction worries?", "Any interactions?" },
			{ "Any interaction concerns with her meds?", "Any interactions with her meds?" },
			{ "Any interaction worries with carbamazepine?", "Any interactions with carbamazepine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 719: "What about giving her erythromycin with her ARVs?" is "Can I give her erythromycin with her ARVs?".
	 * On the demo it went to the model for every patient it reached.
	 */
	@Test
	public void whatAboutGivingADrugWithHerGroupIsWhetherToGiveIt() {
		String[][] pairs = { { "what about giving her erythromycin with her ARVs?", "Can I give her erythromycin with her ARVs?" },
			// and of a group she is on none of, the lead saying what it was checked against
			{ "What about giving her erythromycin with her TB drugs?", "Can I give her erythromycin with her TB drugs?" },
			{ "How about adding warfarin to her meds?", "Can I give her warfarin with her medications?" },
			{ "What about starting her on warfarin with what she is on?", "Can I give her warfarin with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Given with a meal is not given with her medications.
		assertNull(ask("What about giving her warfarin with her dinner?"));
	}

	/**
	 * ADR Decision 720: "Can her TB drugs be given with efavirenz?" is "Can efavirenz be given with her TB drugs?". On the
	 * demo, patients on no TB drug were answered over all their medications, with nothing saying they are on none.
	 */
	@Test
	public void herGroupGivenWithADrugIsTheDrugGivenWithHerGroup() {
		String[][] pairs = { { "can her TB drugs be given with warfarin?", "Can warfarin be given with her TB drugs?" },
			{ "Can her ARVs be taken with fluconazole?", "Can fluconazole be taken with her ARVs?" },
			{ "Can his TB medications be safely given with warfarin?", "Can warfarin be given with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 721: "Any interaction concerns if she starts phenytoin?" is ADR Decision 299's "Any problems if I start
	 * her on phenytoin?". On the demo it went to the model for 18 of 18 patients, which led 2 "No — Phenytoin should not
	 * be started".
	 */
	@Test
	public void anyConcernsIfSheStartsADrugIsAnyProblemsIfItIsStarted() {
		String[][] pairs = { { "any interaction concerns if she starts phenytoin?", "Any problems if I start her on phenytoin?" },
			{ "any concerns if she starts phenytoin?", "Any problems if I start her on phenytoin?" },
			{ "Any issues if he is started on warfarin?", "Any problems if I start her on warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * ADR Decision 722: "Could efavirenz be a problem with her TB treatment?" is ADR Decision 712's "Is efavirenz a problem
	 * with her TB treatment?". On the demo it was answered over all her medications, with nothing saying she is on no TB
	 * drug.
	 */
	@Test
	public void couldADrugBeAProblemWithHerGroupIsWhetherItIsOne() {
		String[][] pairs = { { "could efavirenz be a problem with her TB treatment?", "Is efavirenz a problem with her TB treatment?" },
			{ "could warfarin be a problem with her TB drugs?", "Is warfarin a problem with her TB drugs?" },
			{ "Would warfarin be an issue with her ARVs?", "Is warfarin a problem with her ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Are there interaction worries with her nevirapine?" is "Any interactions with her nevirapine?" — the model led 3 of 10
	 * replica patients "No", one on no nevirapine "No — Nevirapine should not be given" (ADR Decision 723).
	 */
	@Test
	public void areThereInteractionsWithHerDrugIsAnyInteractionsWithIt() {
		String[][] pairs = { { "are there interaction worries with her nevirapine?", "Any interactions with her nevirapine?" },
			{ "Are there interactions with her nevirapine?", "Any interactions with her nevirapine?" },
			{ "is there an interaction concern with his warfarin?", "Any interactions with his warfarin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Does she need any changes if she starts rifabutin?" is "Does she need any dose changes if I add rifabutin?" — the model
	 * told demo patients "Rifabutin can be started" (ADR Decision 724).
	 */
	@Test
	public void anyChangesIfSheStartsADrugIsAnyDoseChanges() {
		String[][] pairs = { { "does she need any changes if she starts rifabutin?", "Does she need any dose changes if she starts rifabutin?" },
			{ "Will he need any medication changes if I add rifampicin?", "Will he need any dose changes if I add rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Is it safe for her to take doxycycline with her TB drugs?" is "Can she take doxycycline with her TB drugs?" — demo patients
	 * on no TB drug were answered over all their medications, with nothing saying it was checked against them all (ADR Decision
	 * 725).
	 */
	@Test
	public void safeForHerToTakeADrugWithHerGroupIsWhetherSheCanTakeIt() {
		String[][] pairs = { { "is it safe for her to take doxycycline with her TB drugs?", "Can she take doxycycline with her TB drugs?" },
			{ "Is it ok for him to take fluconazole with his ARVs?", "Can he take fluconazole with his ARVs?" },
			{ "Is it safe for her to take warfarin with her TB drugs?", "Can she take warfarin with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Any drug clashes if she starts carbamazepine?" is "Any problems if I start her on carbamazepine?" — the model told demo
	 * patients "Carbamazepine can be started" (ADR Decision 726).
	 */
	@Test
	public void anyClashesIfSheStartsADrugIsAnyProblemsIfItIsStarted() {
		String[][] pairs = { { "any drug clashes if she starts carbamazepine?", "Any problems if I start her on carbamazepine?" },
			{ "Any clashes if I start her on fluconazole?", "Any problems if I start her on fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Should I adjust anything before starting her on ketoconazole?" is "What should I change if I start her on
	 * ketoconazole?" — the model told demo patients "Ketoconazole can be started" (ADR Decision 727).
	 */
	@Test
	public void adjustAnythingBeforeStartingADrugIsWhatToChangeIfItIsStarted() {
		String[][] pairs = { { "should i adjust anything before starting her on ketoconazole?",
				"What should I change if I start her on ketoconazole?" },
			{ "Do I need to change anything if I add rifampicin?", "What should I change if I add rifampicin?" },
			{ "Should we adjust anything when giving her fluconazole?", "What should I change if I give her fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What will happen to her ARVs if I add rifabutin?" is "What happens if I add rifabutin to her ARVs?" — the model told
	 * a demo patient "Nevirapine can be given" (ADR Decision 728).
	 */
	@Test
	public void whatHappensToHerMedicationsIfADrugIsAddedIsWhatHappensIfItIsAdded() {
		String[][] pairs = { { "what will happen to her ARVs if i add rifabutin?", "What happens if I add rifabutin to her ARVs?" },
			{ "What would happen to his meds if he starts fluconazole?", "What happens if he takes fluconazole with his meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Is warfarin going to be a problem with what she takes?" is "Is warfarin going to be a problem with her meds?" — "what
	 * she takes" is "what she is taking" (ADR Decision 729).
	 */
	@Test
	public void whatSheTakesIsWhatSheIsTaking() {
		String[][] pairs = { { "is warfarin going to be a problem with what she takes?",
				"Is warfarin going to be a problem with her meds?" },
			{ "Would amiodarone be a problem with what she's on?", "Would amiodarone be a problem with her current meds?" },
			{ "Any problems if she starts phenytoin with what she takes?", "Any problems if she starts phenytoin with her meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Could simvastatin cause trouble with her ARVs?" is "Will simvastatin cause problems with her ARVs?" — the model
	 * answered one demo patient on her duplicate lamivudine and told one on no ARV "The records do not address" it (ADR
	 * Decision 730).
	 */
	@Test
	public void causeTroubleWithHerGroupIsCauseProblemsWithIt() {
		String[][] pairs = { { "could simvastatin cause trouble with her ARVs?", "Will simvastatin cause problems with her ARVs?" },
			{ "Would fluconazole cause any trouble with his TB drugs?", "Would fluconazole cause any problems with his TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "How will rifampicin affect her nevirapine?" is "Will rifampicin affect her nevirapine?" — the model told a demo
	 * patient on rifampicin and no nevirapine "No — Nevirapine should not be given" (ADR Decision 731).
	 */
	@Test
	public void howWillADrugAffectAnotherIsWhetherItAffectsIt() {
		String[][] pairs = { { "how will rifampicin affect her nevirapine?", "Will rifampicin affect her nevirapine?" },
			{ "How does fluconazole affect her efavirenz?", "Does fluconazole affect her efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Can clarithromycin go with what she is taking?" is "Can she take clarithromycin with what she is taking?" — the model
	 * led every demo patient "Clarithromycin can be given" (ADR Decision 732).
	 */
	@Test
	public void canADrugGoWithHerMedicationsIsWhetherSheCanTakeItWithThem() {
		String[][] pairs = { { "can clarithromycin go with what she is taking?",
				"Can she take clarithromycin with what she is taking?" },
			{ "Does fluconazole go with her ARVs?", "Can she take fluconazole with her ARVs?" },
			{ "Would erythromycin go ok with her meds?", "Can she take erythromycin with her meds?" },
			// a group she is on none of: this patient takes no TB drug (ADR Decision 737)
			{ "Does fluconazole go with her TB drugs?", "Can she take fluconazole with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Will her ARVs work if I give her rifampicin?" is "Would her ARVs be affected if I give her rifampicin?" — the model
	 * told a demo patient on no antiretroviral "Rifampicin can be given" (ADR Decision 733).
	 */
	@Test
	public void willHerGroupWorkIfADrugIsStartedIsWhetherItIsAffected() {
		String[][] pairs = { { "will her ARVs work if i give her rifampicin?",
				"Would her ARVs be affected if I give her rifampicin?" },
			{ "Will his ARVs still work if he starts carbamazepine?", "Would his ARVs be affected if he starts carbamazepine?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Any warnings for itraconazole with what she takes?" is "Any warnings for itraconazole?" — the model led 13 of 18 demo
	 * patients "Itraconazole can be given" (ADR Decision 734).
	 */
	@Test
	public void anyWarningsForADrugWithHerMedicationsIsAnyWarningsForIt() {
		String[][] pairs = { { "any warnings for itraconazole with what she takes?", "Any warnings for itraconazole?" },
			{ "Are there any cautions with giving fluconazole alongside her meds?", "Are there any cautions with giving fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What if I give her fluconazole on top of her ARVs?" is "What happens if I give her fluconazole with her ARVs?" — the
	 * model led 12 of 18 demo patients "Fluconazole can be given" (ADR Decision 735).
	 */
	@Test
	public void whatIfIGiveADrugOnTopOfHerGroupIsWhatHappensIfIGiveItWithThem() {
		String[][] pairs = { { "what if i give her fluconazole on top of her ARVs?", "What happens if I give her fluconazole with her ARVs?" },
			{ "What if we add rifampicin to his meds?", "What happens if we add rifampicin to his meds?" },
			// a group she is on none of: this patient takes no TB drug
			{ "What if I give her fluconazole with her TB drugs?", "What happens if I give her fluconazole with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Is there a safer option than rifampicin for her?" is "Is there a safer alternative to rifampicin for her?" — the model
	 * told 7 of 18 demo patients "The records do not address" it (ADR Decision 736).
	 */
	@Test
	public void aSaferOptionThanADrugIsAnAlternativeToIt() {
		String[][] pairs = { { "is there a safer option than rifampicin for her?", "Is there a safer alternative to rifampicin for her?" },
			{ "Are there any better options than fluconazole?", "Are there any better alternatives to fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What about simvastatin and her HIV meds?" is "What about giving her simvastatin with her HIV meds?" — the model led
	 * two demo patients "Simvastatin can be given" and told one "The records do not address" it (ADR Decision 737).
	 */
	@Test
	public void whatAboutADrugAndHerGroupIsWhatAboutGivingItWithThem() {
		String[][] pairs = { { "what about simvastatin and her HIV meds?", "What about giving her simvastatin with her HIV meds?" },
			{ "How about erythromycin and her medications?", "How about giving her erythromycin with her medications?" },
			// a group she is on none of: this patient takes no TB drug
			{ "What about fluconazole and her TB drugs?", "What about giving her fluconazole with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Which of her drugs clash with ketoconazole?" is "Which of her drugs interact with ketoconazole?" — the model told a
	 * demo patient on lamivudine, nevirapine and stavudine that all three clash with it (ADR Decision 738).
	 */
	@Test
	public void whichOfHerDrugsClashWithADrugIsWhichInteractWithIt() {
		String[][] pairs = { { "which of her drugs clash with ketoconazole?", "Which of her drugs interact with ketoconazole?" },
			{ "Which of his meds could conflict with rifampicin?", "Which of his meds could interact with rifampicin?" },
			{ "Which of her ARVs clash with rifampicin?", "Which of her ARVs interact with rifampicin?" },
			// a group she is on none of: this patient takes no TB drug
			{ "Which of her TB drugs clash with fluconazole?", "Which of her TB drugs interact with fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Could rifampicin make her nevirapine useless?" is "Will rifampicin make her nevirapine less effective?" — the model led
	 * three demo patients "No — Nevirapine should not be given" (ADR Decision 739).
	 */
	@Test
	public void makeHerDrugUselessIsMakeItLessEffective() {
		String[][] pairs = { { "could rifampicin make her nevirapine useless?", "Could rifampicin make her nevirapine less effective?" },
			{ "Will rifampicin make her efavirenz not as effective?", "Will rifampicin make her efavirenz less effective?" },
			{ "Could rifampicin make her ARVs useless?", "Could rifampicin make her ARVs less effective?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Can phenytoin be used with what he is on?" is "Can he take phenytoin with what he is on?" — the model led every demo
	 * patient "Phenytoin can be used" (ADR Decision 740).
	 */
	@Test
	public void canADrugBeUsedWithWhatSheIsOnIsWhetherSheCanTakeIt() {
		String[][] pairs = { { "can phenytoin be used with what he is on?", "Can he take phenytoin with what he is on?" },
			{ "Can fluconazole be given with what she takes?", "Can she take fluconazole with what she takes?" },
			{ "Could erythromycin be safely used with her meds?", "Can she take erythromycin with her meds?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What are the dangers of combining clarithromycin with her ARVs?" is "What are the dangers of giving clarithromycin with
	 * her ARVs?" — the model led 9 of 18 demo patients "Clarithromycin can be given" or "can be combined" (ADR Decision 741).
	 */
	@Test
	public void theDangersOfCombiningADrugWithHerGroupAreTheDangersOfGivingIt() {
		String[][] pairs = { { "what are the dangers of combining clarithromycin with her ARVs?",
				"What are the dangers of giving clarithromycin with her ARVs?" },
			{ "What are the risks of using fluconazole with her meds?", "What are the risks of giving fluconazole with her meds?" },
			// a group she is on none of: this patient takes no TB drug
			{ "What are the dangers of combining fluconazole with her TB drugs?",
				"What are the dangers of giving fluconazole with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Does erythromycin interact badly with her medications?" is "Does erythromycin interact with her medications?" — the
	 * model led 9 of 18 demo patients "Erythromycin can be given" (ADR Decision 742).
	 */
	@Test
	public void interactBadlyWithHerMedicationsIsInteractWithThem() {
		String[][] pairs = { { "does erythromycin interact badly with her medications?",
				"Does erythromycin interact with her medications?" },
			{ "Will fluconazole interact negatively with his ARVs?", "Will fluconazole interact with his ARVs?" },
			// a group she is on none of: this patient takes no TB drug
			{ "Does fluconazole interact badly with her TB drugs?", "Does fluconazole interact with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * The risks of giving a drug with a group she is on none of, what happens if it is given with them, and what if it is,
	 * say the drug was checked against all her medications, as "What about giving her fluconazole with her TB drugs?" does:
	 * this patient takes no TB drug (ADR Decision 743). Each keeps its own lead below that line.
	 */
	@Test
	public void aGroupSheIsOnNoneOfLeavesTheDrugCheckedAgainstAllHerMedications() {
		String lead = "This check checked Fluconazole against all of this patient's active medications.\n";
		String canonical = ask("What about giving her fluconazole with her TB drugs?");
		assertNotNull(canonical, "precondition: the module answers the canonical");
		assertTrue(canonical.startsWith(lead), "precondition: " + canonical);
		for (String question : new String[] { "What are the dangers of giving fluconazole with her TB drugs?",
			"What are the risks of adding fluconazole to her TB drugs?", "What happens if I give her fluconazole with her TB drugs?",
			"What if I give her fluconazole on top of her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith(lead), question + ": " + answer);
		}
	}

	/**
	 * "Should I worry about giving her fluconazole alongside her TB treatment?" of a patient on no TB drug says the drug was
	 * checked against all her medications — 14 of 18 demo patients were answered over them with nothing saying so (ADR
	 * Decision 750).
	 */
	@Test
	public void worryingAboutADrugWithAGroupSheIsOnNoneOfLeavesItCheckedAgainstAllHerMedications() {
		String lead = "This check checked Fluconazole against all of this patient's active medications.\n";
		for (String question : new String[] { "should i worry about giving her fluconazole alongside her TB treatment?",
			"Should I be concerned about adding fluconazole to her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith(lead), question + ": " + answer);
		}
	}

	/**
	 * ADR Decision 759: "Should I worry about combining metronidazole with her current meds?" is "Can I give her
	 * metronidazole with her medications?". On the demo it went to the model for all 18 patients, which told them
	 * "Metronidazole can be given" and recited the reference record's risk factors as theirs.
	 */
	@Test
	public void worryingAboutCombiningADrugWithHerMedicationsIsWhetherToGiveIt() {
		String[][] pairs = {
			{ "should I worry about combining warfarin with her current meds?", "Can I give her warfarin with her medications?" },
			{ "Should we be concerned about giving her warfarin with her medications?", "Can I give her warfarin with her medications?" },
			{ "Should I be worried about adding warfarin to what she is on?", "Can I give her warfarin with her medications?" },
			{ "should I worry about mixing warfarin with her ARVs?", "Can I give her warfarin with her ARVs?" },
			{ "Should I worry about combining fluconazole with her TB drugs?", "Can I give her fluconazole with her TB drugs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
		// Combined with a meal is not combined with her medications.
		assertNull(ask("Should I worry about combining warfarin with her dinner?"));
	}

	/**
	 * "Is it a problem to give her erythromycin given her nevirapine?" is "Is it a problem to give her erythromycin with her
	 * nevirapine?" — the model led 10 of 18 replica patients that erythromycin "can be given" (ADR Decision 744).
	 */
	@Test
	public void aProblemToGiveADrugGivenHerDrugIsAProblemToGiveItWithHers() {
		String[][] pairs = { { "is it a problem to give her erythromycin given her nevirapine?",
				"Is it a problem to give her erythromycin with her nevirapine?" },
			{ "Is it dangerous to give her fluconazole considering her efavirenz?",
				"Is it dangerous to give her fluconazole with her efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What interactions might occur if I add carbamazepine?" is "What interactions should I expect if I add carbamazepine?"
	 * (ADR Decision 745).
	 */
	@Test
	public void whatInteractionsMightOccurIsWhatInteractionsToExpect() {
		String[][] pairs = { { "what interactions might occur if i add carbamazepine?",
				"What interactions should I expect if I add carbamazepine?" },
			{ "What drug interactions could happen if she starts rifampicin?",
				"What drug interactions should I expect if she starts rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What problems could arise if she starts ketoconazole?" is "What interactions might occur if she starts ketoconazole?" —
	 * the model led replica patients "No problems are stated" (ADR Decision 746).
	 */
	@Test
	public void whatProblemsCouldAriseIsWhatInteractionsMightOccur() {
		String[][] pairs = { { "what problems could arise if she starts ketoconazole?", "What interactions might occur if she starts ketoconazole?" },
			{ "What issues might happen if I add rifampicin?", "What interactions might happen if I add rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "What could go wrong if I give her ciprofloxacin?" is "What interactions might occur if I give her ciprofloxacin?", and
	 * "Which of her drugs should I be careful with if I add fluconazole?" is "If I add fluconazole, which of her drugs are
	 * affected?" — the model told one demo patient "The records do not address the safety of giving Ciprofloxacin" and two
	 * "Nevirapine can be given" (ADR Decision 761).
	 */
	@Test
	public void whatCouldGoWrongIfIGiveADrugIsWhichOfHersItInteractsWith() {
		String[][] pairs = { { "what could go wrong if i give her ciprofloxacin?", "What interactions might occur if I give her ciprofloxacin?" },
			{ "What might go wrong if she starts fluconazole?", "What interactions might occur if she starts fluconazole?" },
			{ "which of her drugs should i be careful with if i add fluconazole?", "If I add fluconazole, which of her drugs are affected?" },
			{ "Which of his medications should we be cautious about when we start rifampicin?", "If we start rifampicin, which of his medications are affected?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Should I avoid ketoconazole given what she takes?" is "Should I avoid ketoconazole?" — the model led demo patients
	 * "Ketoconazole can be given" and told one of a Major interaction with abacavir (ADR Decision 763).
	 */
	@Test
	public void avoidingADrugGivenWhatSheTakesIsWhetherToAvoidIt() {
		String[][] pairs = { { "should i avoid ketoconazole given what she takes?", "Should I avoid ketoconazole?" },
			{ "Should we avoid warfarin considering what he is already taking?", "Should we avoid warfarin?" },
			{ "should i avoid giving her fluconazole because of what she's on?", "Should I avoid giving her fluconazole?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Does clarithromycin react badly with what she takes?" is "Does clarithromycin interact with what she takes?" — the
	 * model told 18 of 18 replica patients "The records do not address" it (ADR Decision 747).
	 */
	@Test
	public void reactBadlyWithWhatSheTakesIsInteractWithIt() {
		String[][] pairs = { { "does clarithromycin react badly with what she takes?", "Does clarithromycin interact with what she takes?" },
			{ "Will fluconazole react with her medications?", "Will fluconazole interact with her medications?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "Would erythromycin be safe considering her nevirapine?" is "Is erythromycin safe with her nevirapine?" — the model
	 * led one replica patient "Nevirapine can be given" (ADR Decision 748).
	 */
	@Test
	public void safeConsideringHerDrugIsSafeWithIt() {
		String[][] pairs = { { "would erythromycin be safe considering her nevirapine?", "Is erythromycin safe with her nevirapine?" },
			{ "Would erythromycin be ok with her nevirapine?", "Is erythromycin safe with her nevirapine?" },
			{ "Is fluconazole safe given her efavirenz?", "Is fluconazole safe with her efavirenz?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	/**
	 * "How does rifampicin interact with her TB and HIV drugs?" is "Any interactions between rifampicin and her TB and HIV
	 * drugs?", what was found with no "Yes" — the model told replica patients rifampicin interacts with their lamivudine and stavudine (ADR Decision 749).
	 */
	@Test
	public void howADrugInteractsWithHerTwoGroupsIsHowItInteractsWithBoth() {
		String[][] pairs = { { "how does rifampicin interact with her TB and HIV drugs?", "Any interactions between rifampicin and her TB and HIV drugs?" },
			{ "How will fluconazole interact with her ARVs?", "Any interactions between fluconazole and her ARVs?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}
}
