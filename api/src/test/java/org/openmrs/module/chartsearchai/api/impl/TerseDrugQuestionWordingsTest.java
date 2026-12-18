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
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Terse wordings of three questions the module answers, each answered as its fuller form is (ADR Decision 350). On the
 * 3.7.1 standalone each fitted no shape and the model answered all 45 patients: "Check interactions for amoxicillin"
 * listed, for patients on no medication, amoxicillin's Major rows against drugs they do not take; "Any contraindications
 * to giving her metformin?" told Karen Sanchez "Metformin can be given, with one caution"; and "Safe to give
 * ceftriaxone?" told Brian Lopez "Ceftriaxone can be given, with one caution". Over the shipped knowledge base.
 */
public class TerseDrugQuestionWordingsTest extends BaseModuleContextSensitiveTest {

	private static final List<List<PatientClinicalContext.ActiveDrugOrder>> PATIENTS = Arrays.asList(
		Arrays.asList(DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin")),
		Arrays.asList(DrugReferenceTestSupport.activeOrder("order-war", "Warfarin 5mg", "Warfarin")),
		Arrays.<PatientClinicalContext.ActiveDrugOrder> asList());

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void checkInteractionsForADrugIsWhetherItInteracts() {
		same("Does ibuprofen interact with her medications?", "Check interactions for ibuprofen",
			"Check for drug interactions with ibuprofen", "Please check interactions for ibuprofen");
	}

	@Test
	public void anyContraindicationsToGivingItIsWhetherThereIsOne() {
		same("Is there a contraindication to giving her ibuprofen?", "Any contraindications to giving her ibuprofen?",
			"Are there any contraindications to giving her ibuprofen?");
	}

	@Test
	public void safeToGiveItIsWhetherItIsSafeToGiveIt() {
		same("Is it safe to give ibuprofen?", "Safe to give ibuprofen?", "Safe to start ibuprofen?");
	}

	/**
	 * A drug given "to a patient on" another is the two given together (ADR Decision 352): on the 3.7.1 standalone "Can I
	 * give clarithromycin to a patient on simvastatin?" fitted no shape, and the model told Joshua Johnson "No — Simvastatin
	 * should not be given", the other drug's verdict.
	 */
	@Test
	public void aDrugGivenToAPatientOnAnotherIsTheTwoTogether() {
		same("Can I give her clarithromycin with simvastatin?", "Can I give clarithromycin to a patient on simvastatin?",
			"Can I give clarithromycin to a patient taking simvastatin?");
	}

	/**
	 * A drug safe "in combination with" her medications is one safe with them (ADR Decision 353): on the 3.7.1 standalone
	 * "Is clarithromycin safe in combination with her current regimen?" fitted no shape, and the model told Karen Sanchez
	 * "Clarithromycin can be given, with one caution", a clearance.
	 */
	@Test
	public void aDrugSafeInCombinationWithHerMedicationsIsOneSafeWithThem() {
		same("Is ibuprofen safe with her current medications?", "Is ibuprofen safe in combination with her current regimen?",
			"Is ibuprofen safe together with her current medications?");
	}

	/**
	 * A drug "as well as" one of hers is the two given together (ADR Decision 355): on the 3.7.1 standalone "Can he have
	 * ibuprofen as well as his warfarin?" fitted no shape, and the model answered every patient.
	 */
	@Test
	public void aDrugAsWellAsHersIsTheTwoTogether() {
		same("Can he have ibuprofen with his warfarin?", "Can he have ibuprofen as well as his warfarin?",
			"Can I give him ibuprofen as well as his warfarin?");
	}

	/**
	 * Drugs listed with commas are the drugs listed with "and" (ADR Decision 356): on the 3.7.1 standalone "Can I give her
	 * ibuprofen, naproxen and aspirin?" fitted no shape — the tokenizer drops the comma — and the model answered every
	 * patient with its own verdict.
	 */
	@Test
	public void drugsListedWithCommasAreTheDrugsListedWithAnd() {
		same("Can I give her ibuprofen and naproxen and aspirin?", "Can I give her ibuprofen, naproxen and aspirin?",
			"Can I give her ibuprofen, naproxen, and aspirin together?");
	}

	/**
	 * "Fine" and "alright" ask what "safe" asks of a proposal (ADR Decision 357): on the 3.7.1 standalone "Is it fine to
	 * give him paracetamol for a fever?" fitted no shape, and the model answered every patient "The records do not address".
	 */
	@Test
	public void fineToGiveItIsSafeToGiveIt() {
		same("Is it safe to give him paracetamol for a fever?", "Is it fine to give him paracetamol for a fever?",
			"Is it alright to give him paracetamol for a fever?");
	}

	/**
	 * Whether one drug will interfere with another asks what whether it changes the other's effect asks (ADR Decision 360):
	 * on the 3.7.1 standalone "Will clarithromycin interfere with her simvastatin?" fitted no shape, and the model told 13
	 * patients "No — Simvastatin should not be given", a "No" that reads as "it will not interfere".
	 */
	@Test
	public void whetherOneDrugInterferesWithTheOtherIsWhetherItChangesIt() {
		same("Will clarithromycin increase her simvastatin levels?", "Will clarithromycin interfere with her simvastatin?",
			"Does clarithromycin interfere with simvastatin?");
	}

	/** "Advisable" and "wise" ask what "safe" asks of a proposal (ADR Decision 361): on the 3.7.1 standalone "Is it advisable
	 *  to give her clarithromycin?" fitted no shape, and the model answered every patient asked. */
	@Test
	public void advisableToGiveItIsSafeToGiveIt() {
		same("Is it safe to give her ibuprofen?", "Is it advisable to give her ibuprofen?", "Is it wise to give her ibuprofen?");
	}

	/**
	 * "Suitable" asks what "safe" asks of a proposal, and the words "safe" admits in a proposal are admitted beside two
	 * drugs too (ADR Decision 362): on the 3.7.1 standalone "Is clarithromycin suitable for her?" and "Is it wise to add
	 * fluconazole to his warfarin?" fitted no shape, and the model answered all 45 patients of each.
	 */
	@Test
	public void suitableAndTheSafeWordsBesideTwoDrugsAreTheirSafeForms() {
		same("Is ibuprofen safe for her?", "Is ibuprofen suitable for her?");
		same("Is it safe to add fluconazole to his warfarin?", "Is it wise to add fluconazole to his warfarin?",
			"Is it advisable to add fluconazole to his warfarin?", "Is it fine to give him fluconazole with his warfarin?");
	}

	/**
	 * A condition named by a substance — "for alcohol withdrawal" — is a purpose the proposal grammar sets aside, though the
	 * substance alone is a factor the findings do not weigh (ADR Decision 364): on the 3.7.1 standalone "Can I give him
	 * diazepam for alcohol withdrawal?" fitted no shape, and the model answered every patient — Mogan Kamwara "Diazepam can
	 * be given, with one caution", a clearance.
	 */
	@Test
	public void aConditionNamedByASubstanceIsAPurpose() {
		for (List<PatientClinicalContext.ActiveDrugOrder> orders : PATIENTS) {
			String forAnxiety = ask("Can I give him diazepam for anxiety?", orders);
			assertNotNull(forAnxiety, "precondition: the module answers " + orders);
			assertEquals(forAnxiety.replace("(anxiety)", "(alcohol withdrawal)"),
				ask("Can I give him diazepam for alcohol withdrawal?", orders), String.valueOf(orders));
		}
	}

	/**
	 * A question whose "No" would read backwards, about a drug only an unrated contraindication relates to her, is answered
	 * with what the check found and no verdict, as its proposal is (ADR Decision 351): on the 3.7.1 standalone "Is there a
	 * problem with giving aspirin to this patient?" went to the model for the four patients recorded allergic to aspirin
	 * or to its group, which answered "No — aspirin should not be given", a "No" that reads as "no problem".
	 */
	@Test
	public void aNegatedQuestionAboutAnUnratedContraindicationStatesWhatTheCheckFound() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-lis", "Lisinopril 10 mg", "Lisinopril"));
		LinkedHashSet<String> names = new LinkedHashSet<String>(orders.get(0).getNames());
		String expected = askAllergic("Can I give her aspirin?", names, orders);
		assertNotNull(expected, "precondition: the module answers the proposal");
		org.junit.jupiter.api.Assertions.assertTrue(expected.startsWith(DrugReferenceInjector.FOUND_LEAD_OPENING),
			"precondition: with no verdict — " + expected);
		for (String question : Arrays.asList("Is there a problem with giving aspirin to this patient?",
				"Is there any harm in giving her aspirin?", "Is aspirin dangerous for her?")) {
			assertEquals(expected, askAllergic(question, names, orders), question);
		}
	}

	/**
	 * A drug proposed beside one of hers, whose findings make no verdict — an unrated contraindication among them — is
	 * answered as its proposal alone is, after her drug is named (ADR Decision 354): on the 3.7.1 standalone "Can I
	 * prescribe ibuprofen alongside her lisinopril?" went to the model for Joshua Johnson, on lisinopril and recorded
	 * allergic to aspirin, which answered "No, Ibuprofen should not be prescribed".
	 */
	@Test
	public void aDrugBesideHersWhoseFindingsMakeNoVerdictIsAnsweredAsItsProposal() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-lis", "Lisinopril 10 mg", "Lisinopril"));
		LinkedHashSet<String> names = new LinkedHashSet<String>(orders.get(0).getNames());
		String alone = askAllergic("Can I give her ibuprofen?", names, orders);
		assertNotNull(alone, "precondition: the module answers the proposal alone");
		for (String question : Arrays.asList("Can I prescribe ibuprofen alongside her lisinopril?",
				"Can I give her ibuprofen with her lisinopril?")) {
			assertEquals("Lisinopril is one of this patient's active medications.\n" + alone,
				askAllergic(question, names, orders), question);
		}
	}

	/**
	 * Several drugs asked about together, one of them hers, where a finding is about her own drug — a contraindication to
	 * the aspirin she takes — answer for the drugs proposed and do not state it (ADR Decisions 358, 619 — the owner's
	 * direction that an answer carries nothing the question did not ask): on the 3.7.1 standalone "Can I give her ibuprofen,
	 * naproxen and aspirin?" went to the model for Agnes Adams and Dorothy Odinga, on aspirin and recorded allergic to the
	 * NSAID group or to ibuprofen, which answered "No — Ibuprofen and Naproxen should not be given". Its chips are those the
	 * answer states.
	 */
	@Test
	public void severalDrugsTogetherStateNoFindingAboutHerOwnDrugAlone() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"));
		LinkedHashSet<String> names = new LinkedHashSet<String>(orders.get(0).getNames());
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(45, null, names, null,
					DrugReferenceTestSupport.set("ibuprofen"), null, orders), "Can I give her ibuprofen, naproxen and aspirin?");
		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals("Acetylsalicylic acid (aspirin) is one of this patient's active medications; Ibuprofen and Naproxen are "
				+ "not.", lines[0], "was: " + answer);
		assertTrue(answer.contains("For Ibuprofen:") && answer.contains("For Naproxen:"), "was: " + answer);
		assertFalse(answer.contains(DrugReferenceInjector.ABOUT_HER_OTHER_MEDICATIONS_LEAD) || answer.contains("Acetylsalicylic acid (aspirin) is in the same "
				+ "cross-reactivity group"), "nothing about her aspirin alone: " + answer);
		assertChipsAreTheAnswersOwn(chart, "Acetylsalicylic acid (aspirin) is in the same cross-reactivity group");
	}

	/**
	 * Several drugs asked about together do not state that one of hers is already in several of her orders (ADR Decisions
	 * 495, 619): on the 3.7.1 standalone a patient whose two TB combination orders both carry rifampicin, asked "Is it ok to
	 * give fluconazole with rifampicin and nevirapine?", got the model's answer, which stated findings "Not stated above";
	 * the module then stated her rifampicin duplicate apart, which the question never asked.
	 */
	@Test
	public void severalDrugsTogetherDoNotStateThatOneOfHersIsAlreadyInSeveralOrders() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-efv", "Efavirenz 600mg", "Efavirenz"),
			DrugReferenceTestSupport.activeOrder("order-hzr", "Isoniazid / pyrazinamide / rifampin 75/400/150mg",
				"Isoniazid / pyrazinamide / rifampin"),
			DrugReferenceTestSupport.activeOrder("order-rhze", "Rifampicin isoniazid pyrazinamide and ethambutol 150/75/400/275mg",
				"Rifampicin isoniazid pyrazinamide and ethambutol"));
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		for (String question : new String[] { "Is it ok to give fluconazole with rifampicin and nevirapine?",
				"Fluconazole, rifampicin and nevirapine together?" }) {
			PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
					.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(45, null, names, null, null, null, orders), question);
			String answer = chart.getModuleAnswer();
			assertNotNull(answer, "the module answers " + question);
			String[] lines = answer.split("\n");
			assertEquals("Rifampicin (rifampin) is one of this patient's active medications; Fluconazole and Nevirapine are not.",
				lines[0], "was: " + answer);
			assertTrue(answer.contains("For Fluconazole:") && answer.contains("For Nevirapine:"), "was: " + answer);
			assertFalse(answer.contains(DrugReferenceInjector.ABOUT_HER_OTHER_MEDICATIONS_LEAD) || answer.contains("Rifampicin (rifampin) is already in active orders"),
				question + " — nothing about her rifampicin alone: " + answer);
			assertChipsAreTheAnswersOwn(chart, "Rifampicin (rifampin) is already in active orders");
		}
	}

	/** The chips published are the findings the answer states, and none starting {@code unstated} (ADR Decisions 615, 619). */
	private static void assertChipsAreTheAnswersOwn(PatientChart chart, String unstated) {
		java.util.Set<String> bearing = chart.getFindingsBearingOnTheQuestion();
		assertNotNull(bearing, "the chips follow the answer: " + chart.getModuleAnswer());
		assertFalse(bearing.isEmpty(), "the answer states findings: " + chart.getModuleAnswer());
		for (String detail : bearing) {
			assertFalse(detail.startsWith(unstated), "a chip the answer does not state: " + detail);
		}
	}

	/**
	 * Whether a drug is contraindicated with one of hers, its findings making no verdict, is answered as it given with hers
	 * is (ADR Decision 359): on the 3.7.1 standalone "Is naproxen contraindicated with her aspirin?" went to the model for
	 * the three patients on aspirin recorded allergic to the NSAID group or to ibuprofen, which answered "No — Naproxen
	 * should not be given" — a "No" that reads as "not contraindicated".
	 */
	@Test
	public void whetherADrugIsContraindicatedWithHersMakingNoVerdictStatesWhatTheCheckFound() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"));
		LinkedHashSet<String> names = new LinkedHashSet<String>(orders.get(0).getNames());
		String expected = askAllergicTo("ibuprofen", "Can I give her naproxen with her aspirin?", names, orders);
		assertNotNull(expected, "precondition: the module answers the pair");
		assertEquals(expected, askAllergicTo("ibuprofen", "Is naproxen contraindicated with her aspirin?", names, orders));
	}

	private static String askAllergicTo(String allergen, String question, LinkedHashSet<String> names,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		String answer = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(45, null, names, null,
					DrugReferenceTestSupport.set(allergen), null, orders), question).getModuleAnswer();
		return answer == null ? null : answer.replaceAll("\\[\\d+\\]", "[n]");
	}

	private static String askAllergic(String question, LinkedHashSet<String> names,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		String answer = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(45, null, names, null,
					DrugReferenceTestSupport.set("aspirin"), null, orders), question).getModuleAnswer();
		return answer == null ? null : answer.replaceAll("\\[\\d+\\]", "[n]");
	}

	private static void same(String fuller, String... terse) {
		for (List<PatientClinicalContext.ActiveDrugOrder> orders : PATIENTS) {
			String expected = ask(fuller, orders);
			assertNotNull(expected, "precondition: the module answers " + fuller + " / " + orders);
			for (String question : terse) {
				assertEquals(expected, ask(question, orders), question + " / " + orders);
			}
		}
	}

	private static String ask(String question, List<PatientClinicalContext.ActiveDrugOrder> orders) {
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		String answer = DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
					DrugReferenceTestSupport.ctx(45, null, names, null, null, null, orders), question).getModuleAnswer();
		return answer == null ? null : answer.replaceAll("\\[\\d+\\]", "[n]");
	}
}
