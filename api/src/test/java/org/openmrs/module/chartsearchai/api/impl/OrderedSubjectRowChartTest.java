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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.OrderedSubjectRowTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code OrderedSubjectRowTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class OrderedSubjectRowChartTest extends OrderedSubjectRowTestSupport {

	/**
	 * The reading case of {@code OrderedSubjectRowTest.theScreenNamesTheRowThePatientsOwnOrderNames}
	 * (ADR Decision 844).
	 */
	@Test
	public void theScreenNamesTheRowThePatientsOwnOrderNames() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = bothSerotypes();

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code OrderedSubjectRowTest.theOrderNamedRowIsNamedWhereTheFoldCannotReachIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void theOrderNamedRowIsNamedWhereTheFoldCannotReachIt() throws Exception {

		DrugReferenceService service = DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_SUBSTANCE_IDENTITY);
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(COVID_ORDER, TYPHOID_ORDER), null, null, null);

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
