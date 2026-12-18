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

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PartialOrderCoveragePartnerTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code PartialOrderCoveragePartnerTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class PartialOrderCoveragePartnerChartTest extends PartialOrderCoveragePartnerTestSupport {

	/**
	 * The reading case of {@code PartialOrderCoveragePartnerTest.anOrderTheDatasetCoversOnlyPartlyIsOneCoMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderTheDatasetCoversOnlyPartlyIsOneCoMedication() throws Exception {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Metronidazole 500mg"),
				DrugReferenceTestSupport.set("P01AB01", "J01XD01"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1", "Metronidazole 500mg",
						DrugReferenceTestSupport.set("Metronidazole 500mg"),
						DrugReferenceTestSupport.set("P01AB01", "J01XD01"))));

		validator().validate("", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code PartialOrderCoveragePartnerTest.theMergedPartnerIsNotNamedAfterHalfOfACombination}
	 * (ADR Decision 844).
	 */
	@Test
	public void theMergedPartnerIsNotNamedAfterHalfOfACombination() throws Exception {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Secnidazole and ornidazole"),
				DrugReferenceTestSupport.set("P01AB07", "J01XD01"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1",
						"Secnidazole and ornidazole",
						DrugReferenceTestSupport.set("Secnidazole and ornidazole"),
						DrugReferenceTestSupport.set("P01AB07", "J01XD01"))));

		validator().validate("", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code PartialOrderCoveragePartnerTest.twoOrdersOfOneSubstanceAreStillOneCoMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoOrdersOfOneSubstanceAreStillOneCoMedication() throws Exception {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Metronidazole 500mg", "Metronidazole gel"),
				DrugReferenceTestSupport.set("P01AB01", "P01AB09"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-1", "Metronidazole 500mg",
								DrugReferenceTestSupport.set("Metronidazole 500mg"),
								DrugReferenceTestSupport.set("P01AB01")),
						DrugReferenceTestSupport.activeOrder("order-2", "Metronidazole gel",
								DrugReferenceTestSupport.set("Metronidazole gel"),
								DrugReferenceTestSupport.set("P01AB09"))));

		validator().validate("", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PartialOrderCoveragePartnerTest.aCombinationOrderCoveringTwoSubstancesIsStillTwoCoMedications}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCombinationOrderCoveringTwoSubstancesIsStillTwoCoMedications() throws Exception {
		validator().validate("", KeptRequests.keep(reading(QUESTION)), combinationOfTwoCoveredSubstances());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code PartialOrderCoveragePartnerTest.askingAboutOneConstituentOfThatCombinationStillReportsTheOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void askingAboutOneConstituentOfThatCombinationStillReportsTheOther() throws Exception {
		validator().validate("",
				KeptRequests.keep(reading("Is it safe to give metronidazole?")), combinationOfTwoCoveredSubstances());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code PartialOrderCoveragePartnerTest.anOrderTheDatasetDoesNotCoverAtAllIsStillOneCoMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderTheDatasetDoesNotCoverAtAllIsStillOneCoMedication() throws Exception {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Ornidazole 500mg"),
				DrugReferenceTestSupport.set("J01XD03", "P01AB03"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1", "Ornidazole 500mg",
						DrugReferenceTestSupport.set("Ornidazole 500mg"),
						DrugReferenceTestSupport.set("J01XD03", "P01AB03"))));

		validator().validate("", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
