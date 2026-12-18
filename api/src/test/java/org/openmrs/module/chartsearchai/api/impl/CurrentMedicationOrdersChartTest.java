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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.reference.CurrentMedicationOrdersTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's case of the chip {@code CurrentMedicationOrdersTest} describes: the answer still names each
 * printable display of her orders once.
 *
 * <p>Every case drives the real validator over the bundled curated dataset, whose Ibuprofen entry carries
 * the brands {@code advil}, {@code brufen} and {@code nurofen} as aliases and {@code M01AE01} as its code, over a
 * chart carrying one {@code ActiveDrugOrder} per prescription — the shape production always builds.
 *
 * <p>Its reading cases each run a test of {@code CurrentMedicationOrdersTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class CurrentMedicationOrdersChartTest extends CurrentMedicationOrdersTestSupport {

	/** Her four ibuprofen prescriptions and a metformin one, and a recorded ibuprofen allergy. */
	private static PatientClinicalContext fourIbuprofenOrdersAndAnAllergy() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("advil 400mg", "nurofen 200mg", "metformin 500mg"),
				DrugReferenceTestSupport.set("M01AE01"), DrugReferenceTestSupport.set("ibuprofen"), null,
				Arrays.asList(ADVIL, METFORMIN, NUROFEN_MORNING, CODED_ONLY, NUROFEN_EVENING));
	}

	@Test
	public void theAnswerStillNamesEachPrintableDisplayOnce() {
		// The statement ConflictingOrderStatement appends reads the same stamp, and prints what her chart
		// DISPLAYS: an order known only by its code has no name to print, and two prescriptions under one
		// display are one name. Widening the published list must not change that sentence.
		List<SafetyWarning> alerts = standingAlerts(fourIbuprofenOrdersAndAnAllergy());

		ConflictingOrderStatement.Stated stated = ConflictingOrderStatement.state("any allergies?",
			"She is allergic to ibuprofen.", AnswerChip.of(alerts), Collections.<String, Integer> emptyMap(), null);

		assertTrue(stated.getAnswer().startsWith(
			"She is allergic to ibuprofen.\n\nCurrent orders that directly conflict with the patient's records:\n"
					+ "- Advil 400mg; Nurofen 200mg: "),
				"was: " + stated.getAnswer());
		assertFalse(stated.getAnswer().contains("ATC"), "was: " + stated.getAnswer());
		assertEquals(stated.getAnswer().indexOf("\n- "), stated.getAnswer().lastIndexOf("\n- "),
				"one statement of her orders, however many chips of the substance there are: " + stated.getAnswer());
	}

	/**
	 * The reading case of
	 * {@code CurrentMedicationOrdersTest.aDrugInPlayChipListsTheOrdersThatEstablishSheTakesItAndNotOneThatMerelyResolvesToIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugInPlayChipListsTheOrdersThatEstablishSheTakesItAndNotOneThatMerelyResolvesToIt()
			throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(DrugReferenceTestSupport
				.ddiFixtureEntries("chartsearchai-test/ddi-ppi-brand-code-bridge-shared.json"));
		PatientClinicalContext.ActiveDrugOrder omeprazole =
				DrugReferenceTestSupport.activeOrder("uuid-omeprazole", "Omeprazole 20mg", "omeprazole 20mg");
		PatientClinicalContext.ActiveDrugOrder nexium =
				DrugReferenceTestSupport.activeOrder("uuid-nexium", "Nexium 40mg", "nexium 40mg");
		PatientClinicalContext chart = service.withReferenceNames(DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("nexium 40mg", "omeprazole 20mg"), null,
				DrugReferenceTestSupport.set("omeprazole"), null, Arrays.asList(nexium, omeprazole)));
		String question = "Can I give her omeprazole?";

		DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading(question)), chart);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("can i give her omeprazole?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of {@code CurrentMedicationOrdersTest.aProposalChipOfASubstanceHerOrdersEstablishNamesNoOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aProposalChipOfASubstanceHerOrdersEstablishNamesNoOrder() throws java.io.IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
				DrugReferenceTestSupport.fixtureEntries(
					"chartsearchai-test/drug-reference-rule-rows-rank-crossing.json"));
		PatientClinicalContext.ActiveDrugOrder gel =
				DrugReferenceTestSupport.activeOrder("uuid-gel", "Levoketoconazole (gel)");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Levoketoconazole (gel)"), null,
				DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null, Collections.singletonList(gel));

		for (String question : Arrays.asList("Is it safe to give her levo, and what other medications is she on?",
				"Is it safe to give her levo? Does she have any allergies?")) {
			DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading(question)), chart);
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
	}
}
