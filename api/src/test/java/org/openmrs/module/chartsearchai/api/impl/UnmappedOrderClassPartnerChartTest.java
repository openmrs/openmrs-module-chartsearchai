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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.UnmappedOrderClassPartnerTestSupport;

/**
 * chartsearchai's reading cases of {@code UnmappedOrderClassPartnerTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class UnmappedOrderClassPartnerChartTest extends UnmappedOrderClassPartnerTestSupport {

	/** A copy of {@code UnmappedOrderClassPartnerTest.chips} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> chips(String question, PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport.besideTheProposedDrugAlreadyOrdered(
				DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
						.validate("", KeptRequests.keep(reading(question)), context));
	}

	/**
	 * A copy of {@code UnmappedOrderClassPartnerTest.nitroimidazoleChips} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<SafetyWarning> nitroimidazoleChips(String question, PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport
						.serviceWith(DrugReferenceTestSupport.fixtureEntries(NITROIMIDAZOLES)))
				.validate("", KeptRequests.keep(reading(question)), context);
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.aSubstanceOrderedTwiceIsStillOneCoMedicationWhenOnlyOneOrderIsMapped}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSubstanceOrderedTwiceIsStillOneCoMedicationWhenOnlyOneOrderIsMapped() throws IOException {
		Set<String> unmappedNames = DrugReferenceTestSupport.set("Dexamethasone 4mg tablet");
		Set<String> mappedNames = DrugReferenceTestSupport.set("Dexamethasone injection 4mg/ml");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Dexamethasone 4mg tablet", "Dexamethasone injection 4mg/ml"),
				DrugReferenceTestSupport.set(DEXAMETHASONE_CODE), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-228-a", "Dexamethasone 4mg tablet",
								unmappedNames, null),
						DrugReferenceTestSupport.activeOrder("order-228-b",
								"Dexamethasone injection 4mg/ml", mappedNames,
								DrugReferenceTestSupport.set(DEXAMETHASONE_CODE))));

		chips(HYDROCORTISONE_QUESTION, context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.aDifferentSubstanceSharingTheRESOLVEDRowsCodeStillRaisesTheChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDifferentSubstanceSharingTheRESOLVEDRowsCodeStillRaisesTheChip() throws IOException {
		PatientClinicalContext context = unmappedOmeprazoleOrder();

		chips("Is it safe to give esomeprazole?", context);

		chips("Is it safe to give omeprazole?", context);

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.anUnmappedOrderIsNotASECONDCoMedicationBesideAnOrderTheWalkCouldNotNAME}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnmappedOrderIsNotASECONDCoMedicationBesideAnOrderTheWalkCouldNotNAME() throws IOException {
		Set<String> mappedNames = DrugReferenceTestSupport.set("Omeprazole 20mg");
		Set<String> unmappedNames = DrugReferenceTestSupport.set("Omeprazole capsule");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Omeprazole 20mg", "Omeprazole capsule"),
				DrugReferenceTestSupport.set("A02BC01"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-228-k", "Omeprazole 20mg",
								mappedNames, DrugReferenceTestSupport.set("A02BC01")),
						DrugReferenceTestSupport.activeOrder("order-228-l", "Omeprazole capsule",
								unmappedNames, null)));

		chips("Is it safe to give pantoprazole?", context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.anUnmappedOrderDoesNotRENAMEACoMedicationTheDictionaryAlreadyAttributed}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnmappedOrderDoesNotRENAMEACoMedicationTheDictionaryAlreadyAttributed() throws IOException {
		Set<String> mappedNames = DrugReferenceTestSupport.set("Metronidazole 500mg");
		Set<String> unmappedNames = DrugReferenceTestSupport.set("Metronidazole gel");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Metronidazole 500mg", "Metronidazole gel"),
				DrugReferenceTestSupport.set("P01AB01", "J01XD01"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-228-g", "Metronidazole 500mg",
								mappedNames, DrugReferenceTestSupport.set("P01AB01", "J01XD01")),
						DrugReferenceTestSupport.activeOrder("order-228-h", "Metronidazole gel",
								unmappedNames, null)));

		nitroimidazoleChips("Is it safe to give tinidazole?", context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.anUnmappedCombinationOrderIsAsManyCoMedicationsAsItHasSubstances}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnmappedCombinationOrderIsAsManyCoMedicationsAsItHasSubstances() throws IOException {
		nitroimidazoleChips("Is it safe to give tinidazole?", unmappedCombination());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderClassPartnerTest.askingAboutOneConstituentOfThatCombinationStillReportsTheOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void askingAboutOneConstituentOfThatCombinationStillReportsTheOther() throws IOException {
		nitroimidazoleChips("Is it safe to give metronidazole?", unmappedCombination());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
