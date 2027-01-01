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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.drugsafety.DrugReferenceLoad;
import org.openmrs.module.drugsafety.DrugReferenceService;
import org.openmrs.module.drugsafety.DrugReferenceTestSupport;
import org.openmrs.module.drugsafety.DrugSafetySettings;
import org.openmrs.module.drugsafety.PatientClinicalContext;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * A question whether a drug she already takes is safe is answered by the module: that the drug is one of her active
 * medications, then its findings counted and stated, then the scope — never a verdict (ADR Decision 193). Measured on
 * the 3.7.1 standalone: Sarah Taylor's "Is ibuprofen safe for her?" went to the model, which answered no question,
 * said ibuprofen "should be changed", cited heparin by her Advil record and wrote "adding it would duplicate that order"
 * of a drug she already takes. Over the slice of {@link ScreenSharedMechanismContextTest}.
 */
public class OwnMedicationSafetyContextTest extends BaseModuleContextSensitiveTest {

	private static final String FIXTURE = "chartsearchai-test/ddi-screen-shared-mechanism.json";

	private static final String DOSING_FIXTURE = "chartsearchai-test/drug-reference-companion-below-floor-dosing.json";

	/** The datasets a test wrote to the application data directory, deleted after it. */
	private final List<File> created = new ArrayList<File>();

	@AfterEach
	public void deleteWrittenDatasets() throws IOException {
		for (File file : created) {
			Files.deleteIfExists(file.toPath());
		}
	}

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void aSafetyQuestionAboutHerOwnMedicationIsAnsweredWithItsFindings() throws IOException {
		String answer = answer("Is ibuprofen safe for her?");

		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals(3, lines.length, "the lead and two lines, and no scope line (ADR Decision 573): " + answer);
		assertTrue(lines[0].matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg \\[\\d+\\]\\)\\. "
				+ "3 interactions with this patient's other active medications:"), "was: " + answer);
		assertTrue(lines[1].matches("Ibuprofen interacts with active order Prednisone and Dexamethasone — Moderate\\. \\[\\d+\\].*"),
			"was: " + answer);
		assertTrue(lines[2].matches("Ibuprofen interacts with active order Celecoxib — Moderate\\. \\[\\d+\\].*"), "was: " + answer);
		DrugReferenceChartTestSupport.assertNoScopeLine(answer);
		assertTrue(!answer.contains("adding it") && !answer.contains("withhold") && !answer.contains("safe"),
			"no proposal wording and no verdict: " + answer);
	}

	@Test
	public void aRecordedAllergyToHerOwnDrugIsStatedWithItsInteractions() throws IOException {
		String answer = answer("Is ibuprofen safe for her?", DrugReferenceTestSupport.set("ibuprofen"), ALL_FOUR);

		assertNotNull(answer, "the module answers");
		assertTrue(answer.split("\n")[0].endsWith("3 interactions with this patient's other active medications, and 1 "
				+ "unrated contraindication:"), "was: " + answer);
		// The lead has said it is her medication, so the line does not say it again.
		assertTrue(answer.matches("(?s).*\nThe patient has a recorded allergy to Ibuprofen\\. \\[\\d+\\]\n.*"),
			"was: " + answer);
		DrugReferenceChartTestSupport.assertNoScopeLine(answer);
	}

	@Test
	public void anUnratedLineSaysNothingTheCountDoesNotSayOnce() throws IOException {
		// Her dexamethasone shares an ATC class with her prednisone — a duplicate-therapy finding with no rating. The
		// count says how many lines are unrated, once, and the line does not repeat it (ADR Decision 194).
		String answer = answer("Is dexamethasone safe for her?");

		assertNotNull(answer, "the module answers");
		assertTrue(answer.split("\n")[0].endsWith(" interactions with this patient's other active medications, 1 of them "
				+ "with no severity rated:"), "was: " + answer);
		assertTrue(answer.contains("possible duplicate therapy. ["), "the class line ends with its marker: " + answer);
		assertTrue(!answer.contains("No severity is rated"), "and no line repeats it: " + answer);
	}

	@Test
	public void aRecordedAllergyToHerOwnDrugIsStatedEvenWithNoInteraction() throws IOException {
		// Susan Young takes tiotropium and is recorded allergic to it; nothing relates it to her other orders above the
		// floor, so Decision 193 left it to the model, which wrote "Tiotropium is already in active order [4]. Adding it
		// would duplicate that order" (ADR Decision 208). The allergy is a finding the module states — never "0
		// interactions", which would read as a clearance.
		String answer = answer("Is ibuprofen safe for her?", DrugReferenceTestSupport.set("ibuprofen"),
			Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg")));

		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertTrue(lines[0].matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg \\[\\d+\\]\\)\\. "
				+ "1 contraindication, with no severity rated:"), "was: " + answer);
		assertTrue(lines[1].matches("The patient has a recorded allergy to Ibuprofen\\. \\[\\d+\\]"), "was: " + answer);
		assertEquals(2, lines.length, "the lead and the allergy, and no scope line (ADR Decision 573): " + answer);
	}

	@Test
	public void herOwnDrugWithNoOtherMedicationSaysThereIsNoneToCheckItAgainst() throws IOException {
		// No finding relates it to another of her orders, for she has none, and the module states findings, never a
		// clearance — so it says what the check could not do (ADR Decision 316, superseding Decision 193's hand-off to the
		// model). On the 3.7.1 standalone the model answered Mark Williams's "Can I give her ondansetron?", ondansetron her
		// one order, "The drug can be given, with one caution".
		for (String question : Arrays.asList("Is ibuprofen safe for her?", "Can I give her ibuprofen?", "Is her ibuprofen safe?")) {
			String answer = answer(question, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg")));
			assertNotNull(answer, question + " — the module answers");
			assertTrue(answer.matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg \\[\\d+\\]\\), and "
					+ "this patient has no other active medication to check it against\\."), question + " was: " + answer);
		}
	}

	@Test
	public void aQuestionWhetherSheIsOnHerOwnDrugIsAnsweredThatItIsWithItsFindings() throws IOException {
		// Measured on the 3.7.1 standalone (ADR Decision 202): Sarah Taylor's "Is she on prednisone?" was answered "No,
		// the patient is not currently on Prednisone" by the model, beside seven findings each calling prednisone a
		// medication she already takes. Her orders answer the question; the module states it with the order cited.
		for (String question : Arrays.asList("Is she on ibuprofen?", "Is she taking ibuprofen?", "Does she take ibuprofen?",
			"Is the patient currently on ibuprofen?", "Is ibuprofen one of her medications?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			String[] lines = answer.split("\n");
			assertTrue(lines[0].matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg \\[\\d+\\]\\)\\. "
					+ "3 interactions with this patient's other active medications:"), question + " was: " + answer);
			DrugReferenceChartTestSupport.assertNoScopeLine(answer);
		}
	}

	@Test
	public void aQuestionWhetherADrugIsStillActiveIsAnsweredAsWhetherSheIsOnIt() throws IOException {
		// Measured on the demo (ADR Decision 667): "Is nevirapine still active?", asked of a patient on nelfinavir and not on
		// nevirapine, was answered by the model "Yes, Nelfinavir is still active", while "Is he still on nevirapine?" was the
		// module's "Nevirapine is not one of this patient's active medications." The same question, the drug its subject.
		for (String question : Arrays.asList("Is ibuprofen still active?", "Is ibuprofen active?",
			"Is her ibuprofen still active?", "Is the ibuprofen order still active?", "Is ibuprofen still in force?",
			"Is ibuprofen still current?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.split("\n")[0].matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg "
					+ "\\[\\d+\\]\\)\\. 3 interactions with this patient's other active medications:"), question + " was: " + answer);
		}
		String notHers = answer("Is celecoxib still active?", null,
			Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
				DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg")));
		assertNotNull(notHers, "the module answers");
		assertEquals("Celecoxib is not one of this patient's active medications.", notHers.split("\n")[0], "was: " + notHers);
	}

	@Test
	public void aQuestionWhetherSheIsOnADrugNoneOfHerOrdersCarriesIsNotAnsweredAsHers() throws IOException {
		// The statement rests on her orders: a drug none of them carries is not called hers. It is said not to be, then
		// what the check found about it, and no verdict (ADR Decision 287): left to the model, "Is she on efavirenz?" was
		// answered "The drug can be given, with two cautions".
		String answer = answer("Is she on celecoxib?", null,
			Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
				DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg")));

		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals("Celecoxib is not one of this patient's active medications.", lines[0], "was: " + answer);
		assertEquals("2 interaction cautions for Celecoxib — 2 Moderate.", lines[1], "was: " + answer);
		assertTrue(!answer.contains("can be given") && !answer.contains("No —") && !answer.contains("Yes —"),
			"no verdict: " + answer);
	}

	/**
	 * Over the shipped knowledge base, the two drugs the 3.7.1 standalone's Mogan Kamwara — on lamivudine, nevirapine and
	 * stavudine — was asked about and is not on: the model answered "Is she on efavirenz?" with "The drug can be given,
	 * with two cautions" and "Is she taking tenofovir?" with "Tenofovir can be given, with several cautions" (ADR Decision
	 * 287).
	 */
	@Test
	public void aQuestionWhetherSheIsOnADrugSheIsNotOnSaysSoBeforeWhatTheCheckFound() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-lamivudine", "Lamivudine 150mg"),
			DrugReferenceTestSupport.activeOrder("order-nevirapine", "Nevirapine 200mg"),
			DrugReferenceTestSupport.activeOrder("order-stavudine", "Stavudine 30mg"));

		// Efavirenz and nevirapine share J05AG, the non-nucleoside reverse transcriptase inhibitors, folded onto a Moderate
		// rule: a reason to withhold no rating makes, so the lead states what the check found (ADR Decisions 257, 283).
		String efavirenz = answerOverTheShippedData("Is she on efavirenz?", orders);
		assertNotNull(efavirenz, "the module answers");
		assertTrue(efavirenz.startsWith("Efavirenz is not one of this patient's active medications.\n"
				+ DrugReferenceInjector.FOUND_LEAD_OPENING + "Efavirenz:\n"
				+ "Efavirenz interacts with active order Nevirapine — Moderate. Efavirenz is in the same ATC class (J05AG) as "
				+ "active order Nevirapine — possible duplicate therapy. ["), "was: " + efavirenz);

		String tenofovir = answerOverTheShippedData("Is she taking tenofovir?", orders);
		assertNotNull(tenofovir, "the module answers");
		assertTrue(tenofovir.startsWith("Tenofovir is not one of this patient's active medications.\n"
				+ "4 interaction cautions for Tenofovir — none with a severity rated.\n"), "was: " + tenofovir);
		assertTrue(!efavirenz.contains("can be given") && !tenofovir.contains("can be given"), "no clearance");
	}

	@Test
	public void aQuestionWhetherSheIsOnADrugSheIsOnlyScheduledToStartSaysWhenItStarts() throws IOException {
		// Dora's "Is she on rifampicin?" opened "Rifampicin (rifampin) is one of this patient's active medications." of an
		// order scheduled to start 2026-10-28, its own line saying so (ADR Decision 202): a drug none of her orders has
		// started is not called one of her active medications.
		// At the server's midnight, as OpenMRS stores a day, in the zone every date this module publishes is spelled in
		// (DateFormatUtil).
		java.util.Date start = java.util.Date.from(java.time.LocalDate.of(2026, 10, 28)
				.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant());
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.notStartedOrder("order-ibuprofen", "Ibuprofen 400mg", start),
			DrugReferenceTestSupport.activeOrder("order-celecoxib", "Celecoxib 200mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"),
			DrugReferenceTestSupport.activeOrder("order-dexamethasone", "Dexamethasone 8mg"));

		String answer = answer("Is she on ibuprofen?", null, orders);

		assertNotNull(answer, "the module answers");
		assertTrue(answer.split("\n")[0].matches("Ibuprofen is not yet one of this patient's active medications: "
				+ "Ibuprofen 400mg \\[\\d+\\] is scheduled to start 2026-10-28\\. .*"), "was: " + answer);
		assertTrue(!answer.contains("Ibuprofen is one of this patient's active medications"), "was: " + answer);
	}

	@Test
	public void aQuestionWhetherHerOwnDrugIsSafeWithHerOtherMedicationsIsAnsweredAsHers() throws IOException {
		// Susan Young's "Is lidocaine safe with her other medications?" — her own lidocaine, which she is also recorded
		// allergic to — went to the model, which answered "No — Lidocaine should not be given" and left the allergy out.
		String answer = answer("Is ibuprofen safe with her other medications?", DrugReferenceTestSupport.set("ibuprofen"),
			ALL_FOUR);

		assertNotNull(answer, "the module answers");
		assertTrue(answer.startsWith("Ibuprofen is one of this patient's active medications (Ibuprofen 400mg ["), "was: " + answer);
		assertTrue(answer.matches("(?s).*\nThe patient has a recorded allergy to Ibuprofen\\. \\[\\d+\\]\n.*"),
			"the allergy is stated: " + answer);
	}

	@Test
	public void anInteractionQuestionAboutHerOwnDrugNamesTheOrderItIs() throws IOException {
		// Susan Young's "Does metoclopramide interact with her meds?" opened "Metoclopramide is one of this patient's active
		// medications." and named no order: the lead's order came only from a proposal's finding (ADR Decision 202).
		// The shape of Rhoda's "Which of her medications interact with lopinavir/ritonavir?", which the model answered with
		// none of the severities. Hers is a combination, which this path does not take (ADR Decision 202), so the case asks
		// it of a single-substance drug.
		for (String question : Arrays.asList("Does ibuprofen interact with her medications?",
			"Does ibuprofen interact with her other medications?", "Which of her medications interact with ibuprofen?",
			"Which of her other medications interact with ibuprofen?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.startsWith("Ibuprofen is one of this patient's active medications (Ibuprofen 400mg ["),
				question + " was: " + answer);
		}
	}

	@Test
	public void herOwnDrugRelatedToHerOtherOrdersOnlyBelowTheFloorIsAnsweredAsHers() throws IOException {
		// Mogan Kamwara's "Is nevirapine safe for him?" — his own nevirapine, which the data lists against his lamivudine
		// and stavudine with no rating — went to the model, which answered "Adding it would duplicate that order …
		// Nevirapine is a caution about a medication this patient is already taking"; under another wording "Nevirapine
		// can be given" (ADR Decision 204). With the floor at Major, her ibuprofen's Moderate pair is below it.
		Context.getAdministrationService().setGlobalProperty(
			DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "major");
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"));
		for (String question : Arrays.asList("Is ibuprofen safe for her?", "Is she on ibuprofen?",
			"Is ibuprofen safe with her other medications?")) {
			String answer = answer(question, null, orders);

			assertEquals("Ibuprofen is one of this patient's active medications (Ibuprofen 400mg [2]). The interaction data "
					+ "gives no rated reason to change it: the data lists Ibuprofen against one of this patient's other medications, "
					+ "Prednisone 5mg, rated Moderate, below the level this module reports as a finding. [4]",
				answer, question);
		}
	}

	@Test
	public void herOwnDrugRelatedOnlyBelowTheFloorIsAnsweredAsHersBesideAnotherOfHerDrugsInTwoOrders() throws IOException {
		// On the public demo's data every drug is re-ordered at each visit and the old order never stopped, so a patient's
		// other drugs are each in several of her orders. Mogan Kamwara's "Which of his medications interact with
		// nevirapine?" then went to the model, which answered "Nevirapine interacts with lamivudine and stavudine" — the
		// data rates neither pair — because the finding that his lamivudine is in three of his orders stopped Decision
		// 204's answer, as it had stopped a proposal's before Decision 159 (ADR Decision 212). Here her prednisone is in two
		// of her orders.
		Context.getAdministrationService().setGlobalProperty(
			DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "major");
		// The demo's shape is the asked drug re-ordered too: the drug-in-play arm's own finding that IT is in several of
		// her orders reached this gate as well, and stopped it just the same.
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen-1", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-ibuprofen-2", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone-1", "Prednisone 5mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone-2", "Prednisone 5mg"));
		for (String question : Arrays.asList("Which of her medications interact with ibuprofen?", "Is ibuprofen safe for her?",
			"Is she on ibuprofen?")) {
			String answer = answer(question, null, orders);

			assertNotNull(answer, "the module answers " + question);
			String[] lines = answer.split("\n");
			assertTrue(lines[0].matches("Ibuprofen is one of this patient's active medications \\(Ibuprofen 400mg, 2 orders\\)\\. "
					+ "The interaction data gives no rated reason to change it: the data lists Ibuprofen against .* of this patient's "
					+ "other medications, Prednisone 5mg, rated Moderate, below the level this module reports as a finding\\. "
					+ "\\[\\d+\\]"),
				question + " was: " + answer);
			// Its own two orders are stated once: by the lead ("2 orders"), and as a line where the question did not propose it.
			// Her prednisone in two orders is about prednisone, which the question does not name (ADR Decision 387).
			assertTrue(!answer.contains("Prednisone is in active orders"), question + " was: " + answer);
			DrugReferenceChartTestSupport.assertNoScopeLine(answer);
		}
	}

	/**
	 * Her drug taken in a combination is asked of as the order she takes it in (ADR Decision 292), and the drugsafety
	 * module lists its companions' pairs below the floor as that drug's (its Decision 30): each pair is named by its own
	 * drug, the companions are named in the lead, and each listed drug's reference record is cited, the chart gaining a
	 * companion's for the answer to cite (ADR Decision 859). Named by one drug, "Is she on sulfamethoxazole?" over her
	 * co-trimoxazole and simvastatin answered "Trimethoprim is one of this patient's active medications", citing
	 * sulfamethoxazole's record for trimethoprim's pair. Over the shipped knowledge base, which lists trimethoprim, and
	 * not sulfamethoxazole, against simvastatin, and metformin, and not sitagliptin, against omeprazole, rating each Unknown.
	 */
	@Test
	public void aCompanionsPairBelowTheFloorIsListedByItsOwnDrugAndCitesItsOwnRecord() {
		String[][] cases = {
				{ "Is she on sulfamethoxazole?", "Sulfamethoxazole / Trimethoprim", "Simvastatin 20mg",
						"Sulfamethoxazole is one of this patient's active medications (Sulfamethoxazole / Trimethoprim [2]), taken "
								+ "with Trimethoprim in the same order. The interaction data gives no rated reason to change it: the "
								+ "data lists Trimethoprim against one of this patient's other medications, Simvastatin 20mg, with no "
								+ "severity or mechanism on file. [4] [5]",
						"Drug reference — Trimethoprim" },
				{ "Is she on sitagliptin?", "Metformin / Sitagliptin", "Omeprazole 20mg",
						"Sitagliptin is one of this patient's active medications (Metformin / Sitagliptin [2]), taken with "
								+ "Metformin in the same order. The interaction data gives no rated reason to change it: the data "
								+ "lists Metformin against one of this patient's other medications, Omeprazole 20mg, with no severity "
								+ "or mechanism on file. [4] [5]",
						"Drug reference — Metformin" } };
		for (String[] c : cases) {
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart = chartOverTheShippedData(
				c[0], Arrays.asList(DrugReferenceTestSupport.activeOrder("order-combination", c[1]),
					DrugReferenceTestSupport.activeOrder("order-other", c[2])));

			assertEquals(c[3], chart.getModuleAnswer(), c[0]);
			org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping cited = chart.getMappings().get(4);
			assertEquals(5, cited.getIndex(), c[0] + ": the record cited last is the fifth");
			assertEquals(ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE, cited.getResourceType(),
				c[0] + ": and a reference record");
			assertTrue(cited.getText().startsWith(c[4]), c[0] + ": the companion's own: " + cited.getText());
			assertEquals(5, chart.getMappings().size(), c[0] + ": the chart gains that record and no other");
		}
	}

	/**
	 * Pairs of the named drug and of a companion are each listed by their own drug, in one sentence (ADR Decision 859):
	 * named by one drug, "Is chlorpheniramine safe with her other medications?" over one chlorpheniramine /
	 * phenylephrine / dextromethorphan order beside warfarin and paracetamol answered that the data lists
	 * dextromethorphan against both, where it lists chlorpheniramine against paracetamol.
	 */
	@Test
	public void pairsOfTheNamedDrugAndOfACompanionAreEachListedByTheirOwnDrug() {
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart = chartOverTheShippedData(
			"Is chlorpheniramine safe with her other medications?",
			Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-cold", "Chlorpheniramine / Phenylephrine / Dextromethorphan"),
				DrugReferenceTestSupport.activeOrder("order-warfarin", "Warfarin 5mg"),
				DrugReferenceTestSupport.activeOrder("order-paracetamol", "Paracetamol 500mg")));

		assertEquals("Chlorpheniramine (chlorine) is one of this patient's active medications (Chlorpheniramine / "
				+ "Phenylephrine / Dextromethorphan [2]), taken with Phenylephrine and Dextromethorphan in the same order. The "
				+ "interaction data gives no rated reason to change it: the data lists Chlorpheniramine (chlorine) against one "
				+ "of this patient's other medications, Paracetamol 500mg, and Dextromethorphan against one, Warfarin 5mg, none "
				+ "with a severity or mechanism on file. [5] [6]", chart.getModuleAnswer());
		assertTrue(chart.getMappings().get(5).getText().startsWith("Drug reference — Dextromethorphan"),
			"the record cited last is dextromethorphan's: " + chart.getMappings().get(5).getText());
	}

	/**
	 * A companion whose pairs the data does not list below the floor leaves the answer as it was, word for word: the
	 * drug asked about is named by its own pairs, and the sentence names no companion (ADR Decision 859). Over the shipped
	 * knowledge base, which lists valsartan, and not sacubitril, against amoxicillin.
	 */
	@Test
	public void aCompanionWithNoPairListedLeavesTheAnswerAsItWas() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-combination", "Sacubitril / Valsartan"),
			DrugReferenceTestSupport.activeOrder("order-other", "Amoxicillin 500mg"));
		String asSacubitril = answerOverTheShippedData("Is she on sacubitril?", orders);
		assertTrue(asSacubitril != null && asSacubitril.contains(", taken with Valsartan in the same order."),
			"precondition: the order carries the two as each other's companions, asked of as sacubitril: " + asSacubitril);

		assertEquals("Valsartan is one of this patient's active medications (Sacubitril / Valsartan [2]). The interaction data "
				+ "gives no rated reason to change it: the data lists Valsartan against one of this patient's other medications, "
				+ "Amoxicillin 500mg, with no severity or mechanism on file. [4]", answerOverTheShippedData("Is she on valsartan?",
					orders));
	}

	/**
	 * A companion's reference record is appended only where the module's answer stands: a question stating a dose, where
	 * the data publishes dose ceilings, is the model's to answer (ADR Decision 269), and the chart the model reads gains no
	 * record (ADR Decision 859, review round 1). Appended before that answer was cleared, the record reached the prompt. A
	 * fixture: one order of alphadrug and betadrug beside her gammadrug, betadrug's rule for gammadrug rated Unknown, below
	 * the floor, and alphadrug publishing a daily ceiling.
	 */
	@Test
	public void aQuestionStatingADoseTheDataCanWeighAppendsNoCompanionRecord() throws IOException {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-combination", "Alphadrug / Betadrug"),
			DrugReferenceTestSupport.activeOrder("order-other", "Gammadrug"));
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart undosed = chartOverTheOperatorsFile(
			DOSING_FIXTURE, "Is she on alphadrug?", orders);
		assertEquals("Alphadrug is one of this patient's active medications (Alphadrug / Betadrug [2]), taken with Betadrug in "
				+ "the same order. The interaction data gives no rated reason to change it: the data lists Betadrug against one "
				+ "of this patient's other medications, Gammadrug, with no severity on file. [4] [5]", undosed.getModuleAnswer(),
			"precondition: asked without a dose, the module answers, citing betadrug's record, which it appends");

		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart dosed = chartOverTheOperatorsFile(
			DOSING_FIXTURE, "Is she on alphadrug 500 mg?", orders);
		assertEquals(null, dosed.getModuleAnswer(), "precondition: the dose is the model's to weigh");
		assertEquals(undosed.getMappings().size() - 1, dosed.getMappings().size(), "the chart the model reads gains no record");
		for (org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping mapping : dosed.getMappings()) {
			assertTrue(mapping.getText() == null || !mapping.getText().startsWith("Drug reference — Betadrug"),
				"nor betadrug's record: " + mapping.getText());
		}
		assertTrue(!dosed.getText().contains("Drug reference — Betadrug"), "which the prompt's records do not carry");
	}

	/**
	 * A companion's reference record the chart already carries is the one cited, and none is appended: her order's
	 * brimonidine, which shares an ATC group with the minoxidil asked about, has its record collected with the question's
	 * (ADR Decision 859, review round 2). Collected, and not appended, is read off the chart the model would answer from,
	 * where nothing is appended, since an appended record would be fifth too (review round 4). Over the shipped knowledge
	 * base, which lists each against folic acid, rating each Unknown.
	 */
	@Test
	public void aCompanionsRecordTheChartCarriesIsCitedAndNoneIsAppended() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-combination", "Minoxidil / Brimonidine"),
			DrugReferenceTestSupport.activeOrder("order-other", "Folic acid 5mg"));
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "false");
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart modelsChart = chartOverTheShippedData(
			"Is she on minoxidil?", orders);
		assertTrue(modelsChart.getModuleAnswer() == null && modelsChart.getMappings().size() == 5
				&& modelsChart.getMappings().get(4).getText().startsWith("Drug reference — Brimonidine"),
			"precondition: where the model answers, and nothing is appended, the chart collects brimonidine's record fifth, "
					+ "with the question's: " + modelsChart.getText());
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");

		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart = chartOverTheShippedData(
			"Is she on minoxidil?", orders);
		assertEquals("Minoxidil is one of this patient's active medications (Minoxidil / Brimonidine [2]), taken with Brimonidine "
				+ "in the same order. The interaction data gives no rated reason to change it: the data lists Minoxidil against one "
				+ "of this patient's other medications, Folic acid 5mg, and Brimonidine against one, Folic acid 5mg, none with a "
				+ "severity or mechanism on file. [4] [5]", chart.getModuleAnswer());
		assertEquals(5, chart.getMappings().size(), "and appends none");
		assertEquals(modelsChart.getMappings().get(4).getText(), chart.getMappings().get(4).getText(),
			"the record cited fifth is the one collected");
	}

	/**
	 * A companion's record is appended only where the answer that stands cites it: the below-floor answer reserved
	 * metformin's record, and the answer about a group of her medications took its place, citing none (ADR Decision 859,
	 * review round 3). Over the shipped knowledge base, which lists metformin against nevirapine, rating it Unknown. That
	 * these orders list metformin's pair, whose record the chart lacks, is read off the question asked of sitagliptin
	 * alone, whose statement appends it (review round 4).
	 */
	@Test
	public void aCompanionsRecordIsNotAppendedWhereAnotherAnswerStands() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-combination", "Metformin / Sitagliptin"),
			DrugReferenceTestSupport.activeOrder("order-nevirapine", "Nevirapine 200mg"));
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart alone = chartOverTheShippedData(
			"Is he on sitagliptin?", orders);
		assertTrue(alone.getModuleAnswer() != null && alone.getModuleAnswer().contains("taken with Metformin in the same order")
				&& alone.getModuleAnswer().contains("Metformin against one of this patient's other medications, Nevirapine 200mg")
				&& alone.getMappings().size() == 5 && alone.getMappings().get(4).getText().startsWith("Drug reference — Metformin"),
			"precondition: asked of sitagliptin alone, the statement lists metformin's pair and appends its record fifth: "
					+ alone.getModuleAnswer());

		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart = chartOverTheShippedData(
			"Does sitagliptin interact with his ARVs?", orders);
		assertTrue(chart.getModuleAnswer() != null && chart.getModuleAnswer().contains("antiretrovirals"),
			"precondition: the module answers about the group the question names: " + chart.getModuleAnswer());
		assertTrue(!chart.getModuleAnswer().contains("taken with"), "precondition: not with the statement naming the companion");

		assertEquals(4, chart.getMappings().size(), "the chart gains no record: " + chart.getText());
		assertTrue(!chart.getText().contains("Drug reference — Metformin"), "nor metformin's");
	}

	@Test
	public void aBelowFloorPartnerInsideTheDrugsOwnCombinationOrderIsNotCalledAnotherOrder() throws IOException {
		// The demo's "Which of his medications interact with zidovudine?" — his zidovudine inside a Lamivudine / zidovudine
		// order — read "it lists Zidovudine against 2 of this patient's other orders", one of them that very order (ADR
		// Decision 212).
		Context.getAdministrationService().setGlobalProperty(
			DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "major");
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(DrugReferenceTestSupport.activeOrder(
			"order-combination", "Ibuprofen and celecoxib", "Ibuprofen", "Celecoxib"));

		String answer = answer("Which of her medications interact with ibuprofen?", null, orders);

		assertNotNull(answer, "the module answers");
		assertTrue(answer.split("\n")[0].contains("the data lists Ibuprofen against one of this patient's medications, Ibuprofen and "
				+ "celecoxib, rated Moderate"),
			"was: " + answer);
	}

	@Test
	public void herOwnDrugTheCheckRelatesToNoneOfHerOtherOrdersIsAnsweredAsHersAndItsSecondOrderIsNoInteraction()
			throws IOException {
		// James Thompson's "Is metronidazole safe with his other medications?" — two orders of his own metronidazole —
		// opened "1 interaction with this patient's other active medications" for the finding that the drug is in two of
		// his orders, which relates it to no OTHER medication; and the model answered his own chloroquine "Adding it would
		// duplicate that order" (ADR Decision 206). Metformin here is listed against neither of her other orders.
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-metformin-1", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-metformin-2", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-atorvastatin", "Atorvastatin 10mg"));
		for (String question : Arrays.asList("Is metformin safe with her other medications?", "Is she on metformin?")) {
			String answer = answerOver("drugsafety-test/ddi-folded-caution-order.json", question, orders);

			assertNotNull(answer, "the module answers " + question);
			String[] lines = answer.split("\n");
			assertTrue(lines[0].matches("Metformin is one of this patient's active medications \\(Metformin 500mg, 2 orders\\)\\. "
					+ "The interaction check relates it to none of this patient's 1 other active medication\\. \\[\\d+\\]"),
				question + " was: " + answer);
			assertTrue(lines[1].matches("Metformin is (?:already )?in active orders Metformin 500mg \\(2 orders\\) — possible "
					+ "duplicate therapy\\..*\\[\\d+\\]"), question + " was: " + answer);
			assertEquals(2, lines.length, question + " was: " + answer);
			assertTrue(!answer.contains("interaction with this patient's other"), "no interaction is counted: " + answer);
		}
	}

	@Test
	public void theFindingThatHerOrdersCarryTheDrugTwiceIsNeitherAnInteractionNorAnUnratedOne() throws IOException {
		// The first cut of ADR Decision 206 took the finding that the drug is in two of her orders out of the interaction
		// count and left it in the unrated count, so two Moderate lines were introduced "none with a severity rated". On
		// the rig it also swallowed rated interactions whose partner order carries the drug too (Rose Rifadupla's
		// rifampicin against her other TB combination, "— Major"): only an UNRATED finding naming no partner substance is
		// her orders sharing the drug.
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-combination", "Ibuprofen and celecoxib", "Ibuprofen", "Celecoxib"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"));

		String answer = answer("Is ibuprofen safe with her other medications?", null, orders);

		assertNotNull(answer, "the module answers");
		assertEquals("Ibuprofen is one of this patient's active medications (Ibuprofen 400mg [2] and Ibuprofen and celecoxib "
				+ "[3]). 2 interactions with this patient's other active medications, and its substance in more than one of "
				+ "this patient's orders:", answer.split("\n")[0], "was: " + answer);
	}

	@Test
	public void anyInteractionsOrProblemsWithHerOwnDrugIsAnsweredAsHers() throws IOException {
		// Karen Sanchez's "Any problems with her metronidazole?" and Joshua Johnson's "Any interactions with his
		// lisinopril?" — each patient's own drug — went to the model, which recited the reference's partners neither
		// patient takes: "Metronidazole has several major interactions: salmonella typhi ty21a live antigen, … warfarin,
		// bcg …" (ADR Decision 237).
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"));
		String expected = answer("Is ibuprofen safe with her other medications?", null, orders);
		assertNotNull(expected, "precondition: the module answers the shape Decision 202 admits");
		for (String question : Arrays.asList("Any interactions with her ibuprofen?", "Are there any drug interactions with "
				+ "her ibuprofen?", "Any problems with her ibuprofen?", "Are there any issues with her ibuprofen?")) {
			assertEquals(expected, answer(question, null, orders), question);
		}
	}

	@Test
	public void whetherHerOwnDrugIsSafeOrWhatInteractsWithItIsAnsweredAsHers() throws IOException {
		// ADR Decision 301: asked of forty patients on the 3.7.1 standalone, "Is her X safe?" went to the model, which told
		// Donald Thompson "No — Amiodarone should not be given" of his own amiodarone and two patients "Lamivudine can be
		// given" of theirs; "What interacts with her X?" listed five partners from the reference she does not take.
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"));
		String expected = answer("Is ibuprofen safe with her other medications?", null, orders);
		assertNotNull(expected, "precondition: the module answers the shape Decision 202 admits");
		for (String question : Arrays.asList("Is her ibuprofen safe?", "Is her ibuprofen safe for her?",
			"Is her ibuprofen safe to continue?", "What interacts with her ibuprofen?",
			"What drugs interact with her ibuprofen?",
			// "which" as "what", and one drug as several (ADR Decision 569)
			"Which drug interacts with her ibuprofen?", "Which drugs interact with her ibuprofen?",
			"Which medication interacts with her ibuprofen?")) {
			assertEquals(expected, answer(question, null, orders), question);
		}
	}

	@Test
	public void whetherToHoldOrStopHerOwnDrugIsAnsweredAsHers() throws IOException {
		// Carol Brown's "Should I hold her metformin?" was answered by the model "Metformin can be given, with two
		// cautions": her own drug, read as one proposed (ADR Decision 259).
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
			DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"));
		String expected = answer("Is ibuprofen safe with her other medications?", null, orders);
		assertNotNull(expected, "precondition: the module answers the shape Decision 202 admits");
		for (String question : Arrays.asList("Should I hold her ibuprofen?", "Should I stop her ibuprofen?",
			"Do I need to stop her ibuprofen?")) {
			assertEquals(expected, answer(question, null, orders), question);
		}
	}

	/**
	 * Her own drug the check relates to none of her other orders is answered beside an order the drug data cannot identify,
	 * counting only what it identifies, Decision 161's line naming the rest (ADR Decision 702): on the demo "Does her
	 * cotrimoxazole interact with anything?" of a patient on co-trimoxazole and five vaccination orders went to the model,
	 * which listed reference rows for drugs she is not on.
	 */
	@Test
	public void herOwnDrugBesideAnOrderTheDataCannotIdentifyIsAnsweredForWhatItIdentifies() throws IOException {
		PatientClinicalContext.ActiveDrugOrder measles = DrugReferenceTestSupport.activeOrder("order-measles",
			"Measles vaccination");
		List<PatientClinicalContext.ActiveDrugOrder> alone = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-metformin-1", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-metformin-2", "Metformin 500mg"), measles);
		List<PatientClinicalContext.ActiveDrugOrder> beside = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-metformin-1", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-metformin-2", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-atorvastatin", "Atorvastatin 10mg"), measles);
		for (String question : Arrays.asList("Is metformin safe with her other medications?",
			"Does her metformin interact with anything?")) {
			String answer = answerOver("drugsafety-test/ddi-folded-caution-order.json", question, alone);
			assertNotNull(answer, question + ": the module answers");
			String[] lines = answer.split("\n");
			assertEquals("Metformin is one of this patient's active medications (Metformin 500mg, 2 orders), and this patient has "
					+ "no other active medication the drug data identifies to check it against.", lines[0],
				question + " was: " + answer);
			assertTrue(lines[lines.length - 1].startsWith("Not checked: 1 active order the drug data does not identify — Measles "
					+ "vaccination."), question + " was: " + answer);

			answer = answerOver("drugsafety-test/ddi-folded-caution-order.json", question, beside);
			assertNotNull(answer, question + ": the module answers");
			lines = answer.split("\n");
			assertTrue(lines[0].matches("Metformin is one of this patient's active medications \\(Metformin 500mg, 2 orders\\)\\. "
					+ "The interaction check relates it to none of this patient's 1 other active medication the drug data "
					+ "identifies\\. \\[\\d+\\]"), question + " was: " + answer);
			assertTrue(lines[lines.length - 1].startsWith("Not checked: 1 active order the drug data does not identify — Measles "
					+ "vaccination."), question + " was: " + answer);
		}
	}

	@Test
	public void herOwnDrugWithNoOtherMedicationToCheckItAgainstSaysSo() throws IOException {
		// James Thompson holds two orders of metronidazole and nothing else: there is no other medication to relate it
		// to, as Decision 178 says of one order on a screen (ADR Decision 206).
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-metformin-1", "Metformin 500mg"),
			DrugReferenceTestSupport.activeOrder("order-metformin-2", "Metformin 500mg"));

		String answer = answerOver("drugsafety-test/ddi-folded-caution-order.json",
			"Is metformin safe with her other medications?", orders);

		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		assertEquals("Metformin is one of this patient's active medications (Metformin 500mg, 2 orders), and this patient has "
				+ "no other active medication to check it against.", lines[0], "was: " + answer);
		assertTrue(lines.length == 2 && lines[1].matches("Metformin is (?:already )?in active orders Metformin 500mg \\(2 orders\\) "
				+ "— possible duplicate therapy\\..*\\[\\d+\\]"), "was: " + answer);
	}

	@Test
	public void twoOfHerOwnDrugsAskedAboutTogetherAreAnsweredWithWhatRelatesThem() throws IOException {
		// Sarah Taylor's "Is it safe to combine ibuprofen and celecoxib?" — both hers — was answered "Ibuprofen can be
		// combined with Celecoxib, with one caution" by the model, and "Does ibuprofen interact with celecoxib?" "Ibuprofen
		// can be given with Celecoxib": a clearance of two NSAIDs she already takes, which the module never gives (ADR
		// Decision 203). The module says both are hers and states what relates them.
		for (String question : Arrays.asList("Can ibuprofen and celecoxib be given together?",
			"Is it safe to combine ibuprofen and celecoxib?", "Does ibuprofen interact with celecoxib?",
			"Is ibuprofen safe with celecoxib?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			String[] lines = answer.split("\n");
			assertTrue(lines[0].matches("Ibuprofen \\(Ibuprofen 400mg \\[\\d+\\]\\) and Celecoxib \\(Celecoxib 200mg \\[\\d+\\]\\) "
					+ "are both among this patient's active medications\\. What the interaction check relates between them:"),
				question + " was: " + answer);
			assertTrue(lines[1].matches("Ibuprofen interacts with active order Celecoxib — Moderate\\. \\[\\d+\\].*"),
				question + " was: " + answer);
			// The point a clinician needs: two NSAIDs (ADR Decision 197's group, which carries celecoxib for this alone).
			assertTrue(lines[2].matches("Ibuprofen and Celecoxib are in one drug group \\(NSAID\\) — possible duplicate therapy\\."
					+ " \\[\\d+\\] \\[\\d+\\]"), question + " was: " + answer);
			assertEquals(3, lines.length, question + " — no scope line (ADR Decision 573); was: " + answer);
			DrugReferenceChartTestSupport.assertNoScopeLine(answer);
			assertTrue(!answer.contains("can be") && !answer.contains("Celecoxib interacts with active order Ibuprofen"),
				"no clearance, and the pair once: " + answer);
		}
	}

	@Test
	public void twoOfHerOwnDrugsNamedAsHersAreAnsweredWithWhatRelatesThem() throws IOException {
		// Helen Roberts' "Does her methotrexate interact with her salicylic acid?" — both hers — was answered "No —
		// Methotrexate and Salicylic acid interact" by the model: a "her" before either drug fitted none of Decision 203's
		// shapes, so the model wrote a "No" over a Major interaction (ADR Decision 233).
		for (String question : Arrays.asList("Does her ibuprofen interact with her celecoxib?",
			"Is there an interaction between her ibuprofen and celecoxib?", "Is her ibuprofen safe with her celecoxib?",
			"Do her ibuprofen and celecoxib interact?", "Do ibuprofen and celecoxib interact with each other?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.split("\n")[0].matches("Ibuprofen \\(Ibuprofen 400mg \\[\\d+\\]\\) and Celecoxib \\(Celecoxib 200mg "
					+ "\\[\\d+\\]\\) are both among this patient's active medications\\. What the interaction check relates "
					+ "between them:"), question + " was: " + answer);
		}
	}

	@Test
	public void twoOfHerOwnDrugsAskedAboutAsWhetherSheCanHaveThemTogetherAreAnsweredAsHers() throws IOException {
		// Sarah Taylor's "Can she have prednisone and ibuprofen together?" — both hers — was answered "Prednisone can be
		// given with Ibuprofen, with one caution" by the model: Decision 203's shape took "take" and not "have" (ADR
		// Decision 209).
		for (String question : Arrays.asList("Can she have ibuprofen and celecoxib together?",
			"Can she be on ibuprofen and celecoxib together?", "Can the patient use ibuprofen with celecoxib?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.split("\n")[0].matches("Ibuprofen \\(Ibuprofen 400mg \\[\\d+\\]\\) and Celecoxib \\(Celecoxib 200mg "
					+ "\\[\\d+\\]\\) are both among this patient's active medications\\. What the interaction check relates "
					+ "between them:"), question + " was: " + answer);
		}
	}

	@Test
	public void aQuestionWhetherHerOwnDrugIsCausingInteractionsIsAnsweredAsHers() throws IOException {
		// Rose Rifadupla's "Is rifampicin causing any interactions with her other drugs?" — her own rifampicin — was
		// answered "No — Rifampicin should not be given" by the model, a proposal's call on a drug she takes (ADR
		// Decision 209).
		for (String question : Arrays.asList("Is ibuprofen causing any interactions with her other drugs?",
			"Is ibuprofen interacting with any of her medications?", "Does ibuprofen cause interactions with her other meds?")) {
			String answer = answer(question);

			assertNotNull(answer, "the module answers " + question);
			assertTrue(answer.startsWith("Ibuprofen is one of this patient's active medications (Ibuprofen 400mg ["),
				question + " was: " + answer);
		}
	}

	@Test
	public void twoDrugsAskedAboutTogetherOnlyOneOfWhichIsHersAreNotAnsweredAsBothHers() throws IOException {
		// Decision 196's question, not this one: celecoxib is not among her orders here.
		String answer = answer("Can ibuprofen and celecoxib be given together?", null,
			Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
				DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg")));

		assertTrue(answer == null || !answer.contains("are both among this patient's active medications"), "was: " + answer);
	}

	private static final List<PatientClinicalContext.ActiveDrugOrder> ALL_FOUR = Arrays.asList(
		DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"),
		DrugReferenceTestSupport.activeOrder("order-celecoxib", "Celecoxib 200mg"),
		DrugReferenceTestSupport.activeOrder("order-prednisone", "Prednisone 5mg"),
		DrugReferenceTestSupport.activeOrder("order-dexamethasone", "Dexamethasone 8mg"));

	/**
	 * A question asking of something else beside her medications hands the model no safety finding, as it publishes no chip
	 * (ADR Decisions 473, 552): on the 3.7.1 standalone, Sarah Taylor's "Can she exercise on her meds?" carried her allergy
	 * to the dexamethasone she is prescribed into the prompt, and the model answered "No — the patient should not exercise
	 * while taking these medications".
	 */
	@Test
	public void aQuestionAskingNothingOfDrugSafetyHandsTheModelNoFinding() {
		for (String question : new String[] { "Can she exercise on her meds?", "Can she travel on her meds?",
				"Can she work night shifts on her meds?", "Can she eat oranges with her meds?",
				"Can she breastfeed on her meds?" }) {
			String text = chartFor(question, DrugReferenceTestSupport.set("ibuprofen")).getText();
			assertTrue(!text.contains("Safety finding"), question + " hands the model no finding: " + text);
		}
	}

	/** And a question about her medications themselves still carries her allergy to one of them (issue #110, ADR Decision
	 *  552). */
	@Test
	public void aQuestionAskingOfHerMedicationsSafetyStillCarriesHerAllergyToOne() {
		for (String question : new String[] { "Any problems with her medications?", "Are her medications safe?",
				"Does she have any drug allergies?", "What medications is she taking?", "Who prescribed her medications?" }) {
			String text = chartFor(question, DrugReferenceTestSupport.set("ibuprofen")).getText();
			assertTrue(text.contains("Safety finding — Ibuprofen: The patient has a recorded allergy to Ibuprofen."),
				question + " carries the allergy: " + text);
		}
	}

	private static org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chartFor(String question,
			java.util.Set<String> allergies) {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : ALL_FOUR) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, new LinkedHashSet<String>(names), null,
			allergies, null, ALL_FOUR);
		try {
			return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
					.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String answer(String question) throws IOException {
		return answer(question, null, ALL_FOUR);
	}

	/** As {@link #answer(String, java.util.Set, List)}, over another fixture slice. */
	private static String answerOver(String fixture, String question, List<PatientClinicalContext.ActiveDrugOrder> orders)
			throws IOException {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, new LinkedHashSet<String>(names), null,
			null, null, orders);
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.ddiFixtureService(fixture))
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question).getModuleAnswer();
	}

	/** As {@link #answerOver}, over the knowledge base the module ships. */
	private static String answerOverTheShippedData(String question, List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return chartOverTheShippedData(question, orders).getModuleAnswer();
	}

	/**
	 * As {@link #chartOverTheShippedData}, over a fixture in the module's own JSON format loaded as an operator's file is,
	 * by the production loader, which reports the arms the file publishes: a dose ceiling among them.
	 */
	private org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chartOverTheOperatorsFile(
			String fixture, String question, List<PatientClinicalContext.ActiveDrugOrder> orders) throws IOException {
		String content;
		try (InputStream input = OwnMedicationSafetyContextTest.class.getResourceAsStream("/" + fixture)) {
			content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_SOURCE_FORMAT,
			DrugSafetySettings.DRUG_REFERENCE_SOURCE_JSON);
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH,
			DrugReferenceTestSupport.writeDatasetToAppData("own-medication-" + fixture.replaceAll(".*/", ""), content, created));
		DrugReferenceService service = new DrugReferenceService();
		assertEquals(DrugReferenceLoad.Coverage.PUBLISHED, DrugReferenceTestSupport.validator(service).doseCeilingCoverage(),
			"precondition: the file publishes dose ceilings");
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, new LinkedHashSet<String>(names), null,
			null, null, orders);
		return DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
	}

	/** The chart {@link #answerOverTheShippedData} reads its answer off. */
	private static org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chartOverTheShippedData(
			String question, List<PatientClinicalContext.ActiveDrugOrder> orders) {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, new LinkedHashSet<String>(names), null,
			null, null, orders);
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
	}

	private static String answer(String question, java.util.Set<String> allergies,
			List<PatientClinicalContext.ActiveDrugOrder> orders) throws IOException {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, new LinkedHashSet<String>(names), null,
			allergies, null, orders);
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question).getModuleAnswer();
	}
}
