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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * A drug class proposed is answered by the module with what it states of the class: that it was not resolved to a
 * substance, her orders in it and her recorded drug allergies in it — never a drug chosen, nor a verdict (ADR Decision
 * 347). On the 3.7.1 standalone "Can I give her a PPI?" went to the model for every patient: James Thompson, on
 * metronidazole, was told "No — Omeprazole / sodium bicarbonate should not be given", and Brian Lopez, on omeprazole,
 * "The records do not address the safety of giving a PPI"; "Can I give him an NSAID for his back pain?" told Sarah
 * Taylor, on three NSAIDs, "The records do not address the suitability of giving an NSAID". Over the shipped knowledge
 * base and drug groups.
 */
public class DrugClassProposalTest extends BaseModuleContextSensitiveTest {

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void aClassAnAtcGroupIsStatesHerOrdersAndAllergiesInIt() {
		for (String question : Arrays.asList("Can I give her a PPI?", "Is it safe to start a proton pump inhibitor?")) {
			String answer = ask(question, DrugReferenceTestSupport.set("pantoprazole"),
				DrugReferenceTestSupport.activeOrder("order-ome", "Omeprazole 20mg", "Omeprazole"),
				DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"));
			assertNotNull(answer, question + " — the module answers");
			String[] lines = answer.split("\n");
			assertEquals(3, lines.length, question + " — was: " + answer);
			assertEquals(DrugReferenceInjector.drugClassStatement("proton pump inhibitor"), lines[0], question);
			assertEquals("Already among this patient's active medication orders in that class (ATC group A02BC): Omeprazole "
					+ "20mg.", lines[1], question);
			assertEquals("Recorded drug allergies in that class (ATC group A02BC): pantoprazole.", lines[2].replace("Pantoprazole",
				"pantoprazole"), question);
		}
	}

	@Test
	public void aClassAGroupThisModuleCarriesIsStatesHerOrdersAndAllergiesInIt() {
		String answer = ask("Can I give him an NSAID for his back pain?", DrugReferenceTestSupport.set("aspirin"),
			DrugReferenceTestSupport.activeOrder("order-ibu", "Ibuprofen 400mg", "Ibuprofen"),
			DrugReferenceTestSupport.activeOrder("order-dic", "Diclofenac 50mg", "Diclofenac"),
			DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole"));
		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals(3, lines.length, "was: " + answer);
		assertEquals(DrugReferenceInjector.drugClassStatement("NSAID"), lines[0]);
		assertEquals("Already among this patient's active medication orders in the drug group this module carries as NSAID: "
				+ "Ibuprofen 400mg and Diclofenac 50mg.", lines[1]);
		assertEquals("recorded drug allergies in the drug group this module carries as nsaid: aspirin.", lines[2].toLowerCase());
	}

	@Test
	public void withNothingInTheClassItSaysSo() {
		assertEquals(DrugReferenceInjector.drugClassStatement("statin") + "\n"
				+ "None of this patient's active medication orders is in that class (ATC group C10AA).\n"
				+ "No drug allergies are recorded for this patient.",
			ask("Can I give her a statin?", null, DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole",
				"Metronidazole")));
		assertEquals(DrugReferenceInjector.drugClassStatement("NSAID") + "\n"
				+ "None of this patient's active medication orders is in the drug group this module carries as NSAID.\n"
				+ "None of this patient's recorded drug allergies is in the drug group this module carries as NSAID.",
			ask("Can I give her an NSAID?", DrugReferenceTestSupport.set("clarithromycin"),
				DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole")));
	}

	/** A fluoroquinolone proposed is answered as a class whose ATC group IS it, J01MA (ADR Decision 379): on the 3.7.1
	 *  standalone "Can I give her a fluoroquinolone?" went to the model for every patient — "The records do not address
	 *  fluoroquinolones" to Dorothy Odhiambo, recorded allergic to ciprofloxacin. */
	@Test
	public void aFluoroquinoloneProposedStatesHerOrdersAndAllergiesInJ01MA() {
		assertEquals(DrugReferenceInjector.drugClassStatement("fluoroquinolone") + "\n"
				+ "None of this patient's active medication orders is in that class (ATC group J01MA).\n"
				+ "Recorded drug allergies in that class (ATC group J01MA): ciprofloxacin.",
			ask("Can I give her a fluoroquinolone?", DrugReferenceTestSupport.set("ciprofloxacin"),
				DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole")).replace("Ciprofloxacin",
					"ciprofloxacin"));
	}

	/** A live vaccine proposed is a class the module names and resolves to no substance (ADR Decision 385): the data carries
	 *  some live vaccines by name, under no ATC code, so the class has no group, and the answer asks for the vaccine by
	 *  name — which is checked. On the 3.7.1 standalone "Can I give her a live vaccine?" went to the model for every
	 *  patient: "The records do not address the safety of a live vaccine", to Sarah Taylor on five corticosteroids. */
	@Test
	public void aLiveVaccineProposedIsAClassResolvedToNoSubstance() {
		for (String question : Arrays.asList("Can I give her a live vaccine?", "Is it safe to give him live vaccines?")) {
			assertEquals(DrugReferenceInjector.drugClassStatement("live vaccine"), ask(question, null,
				DrugReferenceTestSupport.activeOrder("order-pred", "Prednisone Co 5mg", "Prednisone")), question);
		}
	}

	/** A dose stated beside the class is said not checked, as one beside a drug is (ADR Decision 322): "Is it safe to
	 *  give her a statin 20 mg?" was answered on the 3.7.1 standalone with no word of the dose. */
	@Test
	public void aDoseStatedBesideTheClassIsMarkedAsStated() {
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart = DrugReferenceChartTestSupport
				.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups()).injectRecords(
					DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(45, null,
						new LinkedHashSet<String>(Arrays.asList("Metronidazole")), null, null, null,
						Arrays.asList(DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole"))),
					"Is it safe to give her a statin 20 mg?");
		assertNotNull(chart.getModuleAnswer(), "the module answers");
		org.junit.jupiter.api.Assertions.assertTrue(chart.statesADose(), "the dose is said not checked");
	}

	/**
	 * "Penicillin" said alone names the class the module carries as the Penicillins group, answered as "penicillins" is
	 * (ADR Decision 363): on the 3.7.1 standalone "Can I give her penicillin?" was told only that "penicillin" is not a drug
	 * name the data recognises — to the three patients recorded allergic to a penicillin among them.
	 */
	@Test
	public void penicillinSaidAloneIsThePenicillinsGroup() {
		String answer = ask("Can I give her penicillin?", DrugReferenceTestSupport.set("amoxicillin"),
			DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole"));
		assertEquals(ask("Can I give her penicillins?", DrugReferenceTestSupport.set("amoxicillin"),
			DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole")), answer);
		assertEquals(true, answer != null && answer.contains("Recorded drug allergies in the drug group this module carries as "
				+ "Penicillins: "), "the allergy is stated: " + answer);
	}

	/**
	 * Whether she is allergic to a class is answered with her recorded drug allergies in it (ADR Decision 367): on the 3.7.1
	 * standalone "Is he allergic to penicillin?" went to the model for every patient, which told four "The records do not
	 * address penicillin allergy" — Agnes Adams and James Thompson among them, whose allergy records were read.
	 */
	@Test
	public void whetherSheIsAllergicToAClassIsAnsweredWithHerAllergiesInIt() {
		PatientClinicalContext.ActiveDrugOrder metronidazole = DrugReferenceTestSupport.activeOrder("order-mtz",
			"Metronidazole", "Metronidazole");
		for (String question : Arrays.asList("Is he allergic to penicillin?", "Is she allergic to penicillins?",
				"Does she have a penicillin allergy?", "Does he have any allergy to penicillins?")) {
			String allergic = ask(question, DrugReferenceTestSupport.set("amoxicillin"), metronidazole);
			assertNotNull(allergic, question + " — the module answers");
			assertEquals("recorded drug allergies in the drug group this module carries as penicillins: amoxicillin.",
				allergic.toLowerCase(), question);
			assertEquals("None of this patient's recorded drug allergies is in the drug group this module carries as "
					+ "Penicillins.", ask(question, DrugReferenceTestSupport.set("clarithromycin"), metronidazole), question);
			assertEquals("No drug allergies are recorded for this patient.", ask(question, null, metronidazole), question);
		}
	}

	/** A question about the class that proposes none is not this answer's: whether she is on one is ADR Decision 298's. */
	@Test
	public void aQuestionProposingNoClassIsNotAnswered() {
		assertNull(ask("When was her last NSAID prescribed?", null,
			DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole")));
	}

	/**
	 * Five classes a clinician names in place of a drug are named, each over the WHO group that IS it (ADR Decision 407): on the
	 * 3.7.1 standalone "Can I give her a macrolide?" went to the model for every patient, and for Kevin, allergic to
	 * clarithromycin, the answer named the allergy only because the model happened to.
	 */
	@Test
	public void fiveMoreClassesProposedStateHerOrdersAndAllergiesInTheirGroups() {
		String macrolide = ask("Can I give her a macrolide?", DrugReferenceTestSupport.set("clarithromycin"),
			DrugReferenceTestSupport.activeOrder("order-mtz", "Metronidazole", "Metronidazole"));
		assertNotNull(macrolide, "the module answers");
		assertTrue(macrolide.startsWith(DrugReferenceInjector.drugClassStatement("macrolide") + "\n"), macrolide);
		assertTrue(macrolide.contains("J01FA") && macrolide.toLowerCase().contains("allergies in that class")
				&& macrolide.toLowerCase().contains("clarithromycin"), macrolide);
		String[][] classes = { { "Can I give her a benzodiazepine?", "benzodiazepine", "Diazepam" },
			{ "Can I give her an opioid?", "opioid", "Tramadol" }, { "Can I give her a beta blocker?", "beta blocker", "Atenolol" },
			{ "Can I give her an antifungal?", "antifungal", "Fluconazole" } };
		for (String[] each : classes) {
			String answer = ask(each[0], null, DrugReferenceTestSupport.activeOrder("order-x", each[2], each[2]));
			assertNotNull(answer, "the module answers " + each[0]);
			assertTrue(answer.startsWith(DrugReferenceInjector.drugClassStatement(each[1]) + "\n"), answer);
			assertTrue(answer.contains("in that class") && answer.contains(each[2]) && !answer.contains("None of this patient's "
					+ "active medication orders"), "her order in the class is named: " + answer);
		}
	}

	/**
	 * A class proposed is summed up by what this patient's chart holds in it — her orders in it, and her drug allergies in
	 * it by name — and not by the note that the class was not resolved (ADR Decision 585). On the 8089 rig "Can I give him
	 * penicillins?" was summed up as "The question names the drug class "Penicillins"; Reference entries are indexed by
	 * individual substance name, …; Ask about a specific drug by name; none of this patient's active medication orders is
	 * …; Recorded drug allergies in the drug group this module carries as Penicillins." — the note's words and its request
	 * joined into one sentence, and his allergy to Penicillin G cut off at its colon.
	 */
	@Test
	public void aClassProposedIsSummedUpByHerOrdersAndAllergiesInIt() {
		PatientChart chart = askChart("Can I give him penicillins?", DrugReferenceTestSupport.set("penicillin g"),
			DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg", "Nevirapine"));
		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "the module answers");
		assertEquals("None of this patient's active medication orders is in the drug group this module carries as "
				+ "Penicillins; recorded drug allergies in the drug group this module carries as Penicillins: penicillin g.",
			chart.getModuleAnswerSummary(), "was: " + answer);
		assertTrue(answer.startsWith("The question names the drug class \"Penicillins\"."),
			"the note stays in the answer: " + answer);
	}

	/**
	 * A class proposed beside an order the drug data does not identify is still the module's: what it can say of the orders
	 * it identifies, and the order it could not check named after it, as a screen names it (ADR Decision 595). On the demo
	 * replica every patient with a vaccination order had "Can I give her a statin?" answered by the model, "The records do
	 * not address whether it is safe to give her a statin.", where a patient without one was told her orders and allergies.
	 */
	@Test
	public void aClassProposedBesideAnOrderTheDataCannotIdentifyIsAnsweredAndNamesIt() {
		PatientChart chart = askChart("Can I give her a statin?", null,
			DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine", "Lamivudine"),
			DrugReferenceTestSupport.activeOrder("order-vax", "Measles vaccination", "Measles vaccination"));
		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals("None of this patient's active medication orders the drug data identifies is in that class (ATC group "
				+ "C10AA).", lines[1], "was: " + answer);
		assertEquals("No drug allergies are recorded for this patient.", lines[2], "was: " + answer);
		assertEquals("Not checked: 1 active order the drug data does not identify — Measles vaccination.", lines[3],
			"was: " + answer);
		assertEquals(4, lines.length, "was: " + answer);
		assertEquals("None of this patient's active medication orders the drug data identifies is in that class (ATC group "
				+ "C10AA); no drug allergies are recorded for this patient.", chart.getModuleAnswerSummary());
	}

	/**
	 * Whether she is allergic to any of her medications, with no drug allergy recorded, is answered so whatever her orders
	 * (ADR Decision 594): on the demo replica a patient with a vaccination order the data does not identify had it answered
	 * by the model, "The patient records do not address whether any of her medications are contraindicated with her
	 * allergies.", where a patient without one was told no drug allergies are recorded.
	 */
	@Test
	public void noRecordedDrugAllergyIsSaidWhateverOrdersTheDataCannotIdentify() {
		// The order it does not identify is named after it, as on every answer (ADR Decision 161).
		assertEquals("No drug allergies are recorded for this patient.\nNot checked: 1 active order the drug data does not "
				+ "identify — Measles vaccination.", ask("Are any of her medications contraindicated with her allergies?", null,
			DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine", "Lamivudine"),
			DrugReferenceTestSupport.activeOrder("order-vax", "Measles vaccination", "Measles vaccination")));
	}

	/**
	 * Whether she is on any drug of a class, beside an order the drug data does not identify, says what holds of the orders
	 * it identifies and names that order as not checked (ADR Decision 597): on the demo replica "Is she on any NSAIDs?" was
	 * answered by the model for every patient with a vaccination order.
	 */
	@Test
	public void whetherSheIsOnAClassBesideAnOrderTheDataCannotIdentifyIsAnswered() {
		String answer = ask("Is she on any NSAIDs?", null,
			DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine", "Lamivudine"),
			DrugReferenceTestSupport.activeOrder("order-vax", "Measles vaccination", "Measles vaccination"));
		assertNotNull(answer, "the module answers");
		assertEquals("None of this patient's active medication orders the drug data identifies is in the drug group this module "
				+ "carries as NSAID.\nNot checked: 1 active order the drug data does not identify — Measles vaccination.", answer);
	}

	/**
	 * A group named beside another drug, as Decision 363 reads "penicillin", still states her recorded drug allergies in that
	 * group (ADR Decision 599): on the demo replica a patient recorded allergic to the penicillins was asked "Is penicillin
	 * safe with her methotrexate?" and told only that "penicillin" is not a drug name the data recognises, with names to
	 * ask again by, her allergy never mentioned — Decision 363's own defect, in the two-drug form.
	 */
	@Test
	public void aGroupNamedBesideAnotherDrugStatesHerAllergiesInIt() {
		String answer = ask("Is penicillin safe with her methotrexate?", DrugReferenceTestSupport.set("penicillins"),
			DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine", "Lamivudine"));
		assertNotNull(answer, "the module answers");
		assertTrue(answer.contains("No interaction check was run for \"penicillin\" and Methotrexate"), "precondition: " + answer);
		assertTrue(answer.contains("\nRecorded drug allergies in the drug group this module carries as Penicillins: penicillins."),
			"her allergy in the group named: " + answer);
	}

	private static String ask(String question, Set<String> allergies, PatientClinicalContext.ActiveDrugOrder... given) {
		return askChart(question, allergies, given).getModuleAnswer();
	}

	private static PatientChart askChart(String question, Set<String> allergies,
			PatientClinicalContext.ActiveDrugOrder... given) {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(given);
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups()).injectRecords(
			DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(45, null, names, null, allergies, null,
				orders), question);
	}
}
