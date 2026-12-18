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
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.PenicillinCrossReactivityGroupTestSupport;

/**
 * chartsearchai's reading cases of {@code PenicillinCrossReactivityGroupTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class PenicillinCrossReactivityGroupChartTest extends PenicillinCrossReactivityGroupTestSupport {

	/**
	 * A copy of {@code PenicillinCrossReactivityGroupTest.contraindicationsOf} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<String> contraindicationsOf(String question, String allergen) throws IOException {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null, DrugReferenceTestSupport.set(), null,
			DrugReferenceTestSupport.set(allergen), null, Collections.<PatientClinicalContext.ActiveDrugOrder> emptyList());
		return DrugReferenceTestSupport.details(DrugReferenceTestSupport.contraindications(
			DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
					.validate("", KeptRequests.keep(reading(question)), context)));
	}

	/**
	 * The reading case of {@code PenicillinCrossReactivityGroupTest.aPenicillinGAllergyIsCrossReactiveWithAmoxicillin}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPenicillinGAllergyIsCrossReactiveWithAmoxicillin() throws IOException {
		contraindicationsOf("Can I give him amoxicillin?", "penicillin g");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code PenicillinCrossReactivityGroupTest.aPenicillinGAllergyIsCrossReactiveWithCloxacillin}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPenicillinGAllergyIsCrossReactiveWithCloxacillin() throws IOException {
		contraindicationsOf("Can I give him cloxacillin?", "penicillin g");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code PenicillinCrossReactivityGroupTest.aPenicillinAllergyIsNotCrossReactiveWithACephalosporin}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPenicillinAllergyIsNotCrossReactiveWithACephalosporin() throws IOException {
		contraindicationsOf("Can I give him ceftriaxone?", "penicillin g");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
