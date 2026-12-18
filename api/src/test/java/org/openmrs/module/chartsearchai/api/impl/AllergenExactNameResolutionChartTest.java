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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.AllergenExactNameResolutionTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's reading cases of {@code AllergenExactNameResolutionTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class AllergenExactNameResolutionChartTest extends AllergenExactNameResolutionTestSupport {

	/**
	 * The reading case of
	 * {@code AllergenExactNameResolutionTest.anAllergyToOneOfTwoSubstancesUnderOneNameIsNotAttributedToTheOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void anAllergyToOneOfTwoSubstancesUnderOneNameIsNotAttributedToTheOther() throws IOException {
		fixtureValidator(PPI_FIXTURE)
				.validate("", KeptRequests.keep(reading("Is it safe to give esomeprazole?")), DrugReferenceTestSupport.ctx(60, null,
						null, null, DrugReferenceTestSupport.set("Esomeprazole"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code AllergenExactNameResolutionTest.aRecordedNameNoEntryIsNamedStillResolvesToTheEarliestMatchingEntry}
	 * (ADR Decision 844).
	 */
	@Test
	public void aRecordedNameNoEntryIsNamedStillResolvesToTheEarliestMatchingEntry() throws IOException {

		fixtureValidator(PPI_FIXTURE)
				.validate("", KeptRequests.keep(reading("Is it safe to give esomeprazole?")), DrugReferenceTestSupport.ctx(60, null,
						null, null, DrugReferenceTestSupport.set("Pantoprazole Co 40mg"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
