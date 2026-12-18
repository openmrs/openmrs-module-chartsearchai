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

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DdinterBrandNameAliasTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the brand-name aliases {@code DdinterBrandNameAliasTest} describes: a brand-name
 * question injecting the ingredient's reference record, through the real {@link DrugReferenceInjector}.
 */
public class DdinterBrandNameAliasChartTest extends DdinterBrandNameAliasTestSupport {

	@Test
	public void aBrandNameQuestionInjectsTheIngredientsReferenceRecord() throws IOException {
		// The whole point of resolving the brand: the drug the clinician asked about is injected as a citable
		// record, so the model grounds its answer in it and the safety arms have a subject to check.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		PatientClinicalContext onSimvastatin = DrugReferenceTestSupport.ctx(40, null,
				DrugReferenceTestSupport.set("Simvastatin"), DrugReferenceTestSupport.set("C10AA01"), null, null);
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), onSimvastatin, PANADOL_QUESTION);

		List<RecordMapping> injected = DrugReferenceChartTestSupport.injectedReferences(chart);
		assertTrue(!injected.isEmpty(), "the panadol question must inject a reference record; before schema 1.3 "
				+ "it injected nothing and the asked-about drug was never evaluated");
		boolean namesAcetaminophen = false;
		for (RecordMapping record : injected) {
			if (record.getText().contains("Acetaminophen")) {
				namesAcetaminophen = true;
			}
		}
		assertTrue(namesAcetaminophen, "the injected record must be acetaminophen's, not a partner's: "
				+ injected);
	}
}
