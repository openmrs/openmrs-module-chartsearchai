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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.ScreeningSubjectLabelTestSupport;

/**
 * chartsearchai's reading cases of {@code ScreeningSubjectLabelTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ScreeningSubjectLabelChartTest extends ScreeningSubjectLabelTestSupport {

	/**
	 * The reading case of {@code ScreeningSubjectLabelTest.bothArmsCallOneSubstanceTheSameThingInOneBuild}
	 * (ADR Decision 844).
	 */
	@Test
	public void bothArmsCallOneSubstanceTheSameThingInOneBuild() throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(service);
		PatientClinicalContext context = bothOrders();

		validator.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)), context);

		validator.validate("", KeptRequests.keep(reading("Is it safe to give her chloroprocaine?")),
				context);

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}
}
