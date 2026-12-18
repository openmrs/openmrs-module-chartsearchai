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

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyWeightContextTestSupport;

/**
 * chartsearchai's case in the OpenMRS context {@code DrugSafetyWeightContextTest} describes: an injector whose
 * dataset source throws returns the chart unchanged and does not break the query.
 */
public class DrugSafetyWeightContextChartTest extends DrugSafetyWeightContextTestSupport {

	@Test
	public void injectorFailureNeverBreaksTheAnswerPath() {
		DrugReferenceService broken = DrugReferenceTestSupport.serviceOver(() -> {
			throw new RuntimeException("boom");
		});
		DrugReferenceInjector brokenInjector = DrugReferenceChartTestSupport.injector(broken);
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart =
				DrugReferenceChartTestSupport.oneRecordChart();
		assertTrue(brokenInjector.inject(chart, patient, "is ibuprofen safe?", null) == chart,
				"a throwing dataset source must return the chart unchanged, not break the query");
	}
}
