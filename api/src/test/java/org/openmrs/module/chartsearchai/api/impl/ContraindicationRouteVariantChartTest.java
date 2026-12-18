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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.ContraindicationRouteVariantTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's case of the defect {@code ContraindicationRouteVariantTest} describes: one chip is one citable
 * record in the prompt, not one per route variant.
 *
 * <p>Its reading cases each run a test of {@code ContraindicationRouteVariantTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ContraindicationRouteVariantChartTest extends ContraindicationRouteVariantTestSupport {

	@Test
	public void eachCollapsedChipIsInjectedIntoThePromptExactlyOnce() throws IOException {
		// The other half of a chip (issue #110): every chip is injected as a numbered, citable
		// safety-finding record, so N duplicate chips were N near-identical records in the context
		// window as well. Real injector wired to the real validator, so the record count follows the
		// chips rather than being asserted separately.
		DrugReferenceService service = DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS);
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<?> findings = DrugReferenceChartTestSupport.injectedFindings(injector.injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, null, null,
						DrugReferenceTestSupport.set("Dexamethasone"), null),
				"Is it safe to give dexamethasone?"));

		assertEquals(1, findings.size(),
				"one chip is one citable record, not one per route variant, was: " + findings);
	}

	/**
	 * The reading case of
	 * {@code ContraindicationRouteVariantTest.aPrescribedRouteVariantFamilyTheyAreAllergicToRaisesOneChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPrescribedRouteVariantFamilyTheyAreAllergicToRaisesOneChip() throws IOException {
		fixtureValidator(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS)
				.validate("", KeptRequests.keep(reading("Is it safe to give dexamethasone?")),
						DrugReferenceTestSupport.ctx(60, null,
								DrugReferenceTestSupport.set("Dexamethasone: 4.0 Milligram Oral Once daily"),
								null, DrugReferenceTestSupport.set("Dexamethasone"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
