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

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyEvalTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code DrugSafetyEvalTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyEvalChartTest extends DrugSafetyEvalTestSupport {

	/** The reading case of {@code DrugSafetyEvalTest.drugSafety_perCase} (ADR Decision 844). */
	@ParameterizedTest(name = "[{index}] {0}")
	@MethodSource("cases")
	public void drugSafety_perCase(String id, EvalCase c) {
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());

		PatientClinicalContext ctx = new PatientClinicalContext(c.ageYears, c.weightKg,
				toSet(c.activeDrugs), toSet(c.activeDrugAtcCodes),
				toSet(c.allergies), toSet(c.conditions));

		validator.validate(c.answer, KeptRequests.keep(reading(c.question)), ctx);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
