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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.AtcCrossReactivityLicensingTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's reading cases of {@code AtcCrossReactivityLicensingTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class AtcCrossReactivityLicensingChartTest extends AtcCrossReactivityLicensingTestSupport {

	/**
	 * The reading case of {@code AtcCrossReactivityLicensingTest.aPurposeHeadedSubgroupRaisesNoCrossReactivityChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPurposeHeadedSubgroupRaisesNoCrossReactivityChip() throws IOException {
		fixtureValidator().validate("",
				KeptRequests.keep(reading("Is it safe to give gentamicin?")), DrugReferenceTestSupport.ctx(60, null, null, null,
						DrugReferenceTestSupport.set("Chloramphenicol"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code AtcCrossReactivityLicensingTest.theTwoArmsMayNameDifferentClassesForOnePairAndBothAreTrue}
	 * (ADR Decision 844).
	 */
	@Test
	public void theTwoArmsMayNameDifferentClassesForOnePairAndBothAreTrue() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);

		DrugReferenceTestSupport.validator(service).validate(
				"", KeptRequests.keep(reading("Is it safe to give clotrimazole?")), DrugReferenceTestSupport.ctx(60, null,
						null, null, DrugReferenceTestSupport.set("Miconazole"), null));

		DrugReferenceTestSupport.validator(service).validate(
				"", KeptRequests.keep(reading("Is it safe to give clotrimazole?")),
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null,
						Collections.singletonList(DrugReferenceTestSupport.activeOrderFor(service, "Miconazole"))));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
	}
}
