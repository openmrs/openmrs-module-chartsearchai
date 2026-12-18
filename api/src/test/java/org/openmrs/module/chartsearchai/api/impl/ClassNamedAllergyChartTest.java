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
import org.openmrs.module.chartsearchai.reference.ClassNamedAllergyTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's reading cases of {@code ClassNamedAllergyTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ClassNamedAllergyChartTest extends ClassNamedAllergyTestSupport {

	/**
	 * A copy of {@code ClassNamedAllergyTest.contraindicationsOf} for this class's reading cases (ADR Decision 844).
	 */
	private static List<String> contraindicationsOf(String fixture, String question, String allergen) throws IOException {
		return DrugReferenceTestSupport.details(DrugReferenceTestSupport.contraindications(
			DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(fixture))
					.validate("", KeptRequests.keep(reading(question)), context(allergen))));
	}

	/**
	 * The reading case of {@code ClassNamedAllergyTest.anAllergyRecordedAsPenicillinsIsAnAllergyToAmoxicillin}
	 * (ADR Decision 844).
	 */
	@Test
	public void anAllergyRecordedAsPenicillinsIsAnAllergyToAmoxicillin() throws IOException {
		contraindicationsOf(PENICILLINS, "Can I give her amoxicillin?", "Penicillins");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code ClassNamedAllergyTest.anAllergyRecordedAsPenicillinsSaysNothingOfACephalosporin}
	 * (ADR Decision 844).
	 */
	@Test
	public void anAllergyRecordedAsPenicillinsSaysNothingOfACephalosporin() throws IOException {
		contraindicationsOf(PENICILLINS, "Can I give her ceftriaxone?", "Penicillins");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
