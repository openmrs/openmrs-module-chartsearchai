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

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.OtherMedicationChipTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code OtherMedicationChipTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class OtherMedicationChipChartTest extends OtherMedicationChipTestSupport {

	/**
	 * A copy of {@code OtherMedicationChipTest.contraindications} for this class's reading cases (ADR Decision 844).
	 */
	private static List<SafetyWarning> contraindications(String answer, String question) {
		return DrugReferenceTestSupport.contraindications(
				curatedValidator().validate(answer, KeptRequests.keep(reading(question)), advilAndAnIbuprofenAllergy()));
	}

	/**
	 * The reading case of
	 * {@code OtherMedicationChipTest.aChipAboutHerOwnPrescriptionBesideAQuestionAboutAnotherDrugSaysSo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aChipAboutHerOwnPrescriptionBesideAQuestionAboutAnotherDrugSaysSo() {
		contraindications("", "Can I give her amoxicillin given her allergies?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).coversHerAllergyRecords());
	}

	/**
	 * The reading case of {@code OtherMedicationChipTest.aResponseThatPutsNoDrugInPlayHasNoOtherMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void aResponseThatPutsNoDrugInPlayHasNoOtherMedication() {
		contraindications("", "Is she allergic to any of her current medications?");

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksOnlyAboutHerInteractions());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
