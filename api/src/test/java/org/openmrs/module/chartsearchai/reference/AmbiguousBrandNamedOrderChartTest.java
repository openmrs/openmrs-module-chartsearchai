/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's case of the defect {@code AmbiguousBrandNamedOrderTest} describes: what reaches the prompt as a
 * citable record.
 *
 * <p>Every case drives the real {@code DrugSafetyValidator.validate} and the real
 * {@code DrugReferenceInjector.injectRecords} over the dataset the module SHIPS, because the
 * population is the shipped knowledge base's own brand table. Nothing driven over the shipped file
 * asserts rendered chip or record TEXT for that reason ({@code DrugReferenceTestSupport.shippedEntries()}'
 * own rule): those assertions are emptiness and non-emptiness.
 */
public class AmbiguousBrandNamedOrderChartTest extends AmbiguousBrandNamedOrderTestSupport {

	@Test
	public void noSuchFindingReachesThePromptAsCitableEvidence() {
		// The cost of the defect, and why a redundant chip is not all it was: renderFinding copies the
		// chip's sentence into a safety_finding record carrying the withholding clause, so the model
		// reads a prescription the chart does not record as this module's own established fact.
		DrugReferenceService service = shippedService();
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), unmappedOrder(AMBIGUOUS_BRANDS[0][0]),
				AMBIGUOUS_BRANDS[0][1]);

		assertEquals(Collections.<String> emptyList(), DrugReferenceChartTestSupport.findingTexts(chart),
				"no finding may be injected for a drug the patient's one prescription may itself be");
		assertFalse(DrugReferenceChartTestSupport.injectedReferences(chart).isEmpty(),
				"while the asked-about drug's own reference record is still injected");
	}
}
