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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code SelfNamedAllergyRuleFoldTest} describes: the folded chip reaches the
 * prompt as one citable record.
 *
 * <p>Every case drives the real injector wired to the real validator over a dataset parsed by the real
 * production parser. Nothing here calls an internal or hand-builds a {@link DrugReference}.
 */
public class SelfNamedAllergyRuleFoldChartTest {

	@Test
	public void theFoldedChipReachesThePromptAsOneCitableRecord() {
		// The other half of a chip (issue #110): every chip is injected as a numbered, citable
		// safety-finding record, so two chips for one fact were also two near-identical records in the
		// context window. Real injector wired to the real validator, so the record count follows the
		// chips rather than being asserted separately.
		DrugReferenceService service = DrugReferenceTestSupport.curatedService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(
				injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("ibuprofen"), null),
						"Is it safe to give her ibuprofen?"));

		assertEquals(1, findings.size(), "one fact is one citable record, was: " + findings);
		// Plus the full stop and the strength clause a contraindication record states since #283, the
		// clause from the constant — its literal is pinned in SafetyFindingSeverityStrengthChartTest. The
		// property here, one fact as one record carrying the surviving chip's detail, is unchanged.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX + "Ibuprofen: Ibuprofen is contraindicated "
				+ "by an active allergy: documented ibuprofen allergy."
				+ DrugReferenceInjector.FINDING_NO_SEVERITY + DrugReferenceInjector.STRENGTH_WITHHOLD, findings.get(0).getText(),
				"carrying the surviving chip's own detail verbatim");
	}
}
