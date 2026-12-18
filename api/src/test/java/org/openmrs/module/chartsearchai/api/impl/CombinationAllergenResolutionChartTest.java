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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.CombinationAllergenResolutionTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code CombinationAllergenResolutionTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class CombinationAllergenResolutionChartTest extends CombinationAllergenResolutionTestSupport {

	/**
	 * A copy of {@code CombinationAllergenResolutionTest.warningsFor} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<SafetyWarning> warningsFor(String question, String allergy) throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.validate("", KeptRequests.keep(reading(question)), DrugReferenceTestSupport.ctx(60, null, null, null,
						DrugReferenceTestSupport.set(allergy), null));
	}

	/**
	 * The reading case of
	 * {@code CombinationAllergenResolutionTest.aCombinationAllergyIsADirectAllergyRatherThanCrossReactivityWithItsOtherConstituent}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCombinationAllergyIsADirectAllergyRatherThanCrossReactivityWithItsOtherConstituent()
			throws IOException {
		warningsFor("Is it safe to give lamivudine?", ABACAVIR_LAMIVUDINE);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code CombinationAllergenResolutionTest.aCombinationNamingSeveralSubstancesStillRaisesOneChipPerClinicalFact}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCombinationNamingSeveralSubstancesStillRaisesOneChipPerClinicalFact() throws IOException {
		warningsFor("Is it safe to give zidovudine?", ABACAVIR_LAMIVUDINE);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
