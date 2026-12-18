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

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.CrossReactivityGroupsTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's cases of the curated cross-reactivity groups {@code CrossReactivityGroupsTest} describes:
 * whether the real {@link DrugReferenceInjector}'s order-relevance scoping injects a cross-branch active order,
 * with the groups data and without it.
 */
public class CrossReactivityGroupsChartTest extends CrossReactivityGroupsTestSupport {

	private DrugReferenceInjector injector(DrugReferenceService svc) {
		return DrugReferenceChartTestSupport.injector(svc);
	}

	private PatientChart oneRecordChart() {
		return DrugReferenceChartTestSupport.oneRecordChart();
	}

	// --- Injector: order-relevance scoping gains the same reach ---

	@Test
	public void groupRelatedCrossBranchActiveOrderIsInjected() throws IOException {
		// The question is about aspirin (N02BA01); the active order is ibuprofen (M01AE01). With the
		// curated NSAID group loaded they are clinically related (duplicate-class / cross-reactivity
		// concern), so the active-order reference IS injected alongside the question's drug.
		PatientChart result = injector(atcService(true)).injectRecords(oneRecordChart(),
				ctx(40, set("M01AE01"), null), "is acetylsalicylic acid safe to prescribe?");
		assertTrue(result.getText().contains("Drug reference — Acetylsalicylic acid"),
				"the question's own drug should be injected");
		assertTrue(result.getText().contains("Drug reference — Ibuprofen"),
				"an active order in the same curated group as the question's drug should be injected");
	}

	@Test
	public void withoutGroupsDataCrossBranchActiveOrderIsNotInjected() throws IOException {
		// Without the groups data the same order is unrelated (different ATC class) and stays out.
		PatientChart result = injector(atcService(false)).injectRecords(oneRecordChart(),
				ctx(40, set("M01AE01"), null), "is acetylsalicylic acid safe to prescribe?");
		assertTrue(result.getText().contains("Drug reference — Acetylsalicylic acid"),
				"the question's own drug should still be injected");
		assertFalse(result.getText().contains("Drug reference — Ibuprofen"),
				"without the groups data, a cross-branch order must remain unrelated and uninjected");
	}
}
