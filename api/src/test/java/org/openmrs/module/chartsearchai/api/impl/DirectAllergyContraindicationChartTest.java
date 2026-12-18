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
import org.openmrs.module.chartsearchai.reference.DirectAllergyContraindicationTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code DirectAllergyContraindicationTest} describes: the direct-allergy
 * finding for an entry that carries no classification data reaching the prompt as a citable record.
 *
 * <p>The curated cross-reactivity groups are loaded in every case here, deliberately: the identity
 * chip has to appear for an entry the real curated data genuinely cannot classify, not merely for
 * one whose groups a test pinned empty.
 *
 * <p>Its reading cases each run a test of {@code DirectAllergyContraindicationTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DirectAllergyContraindicationChartTest extends DirectAllergyContraindicationTestSupport {

	@Test
	public void theDirectAllergyFindingAlsoReachesThePromptAsACitableRecord() throws IOException {
		// The other half of "it reaches the clinician" (issue #110): every chip is injected as a
		// numbered, citable safety-finding record, so the answer can ground a refusal on it instead of
		// having to notice the allergy record on its own. Real injector, real validator, real fixture.
		DrugReferenceService service = fixtureService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(
				injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set(UNCLASSIFIED), null),
						"Is it safe to give her ledipasvir?"));

		assertEquals(1, findings.size(), "the finding must be injected exactly once, was: " + findings);
		// Plus the strength clause a contraindication record states since #283, from the constant —
		// its literal is pinned in SafetyFindingSeverityStrengthChartTest, which is where a reword should
		// fail. What this case is about, the chip reaching the prompt as one citable record, is
		// unchanged.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Ledipasvir: The patient has a recorded allergy to Ledipasvir."
				+ DrugReferenceInjector.FINDING_NO_SEVERITY + DrugReferenceInjector.STRENGTH_WITHHOLD,
				findings.get(0).getText(), "the record carries the chip's own detail verbatim");
	}

	/**
	 * The reading case of
	 * {@code DirectAllergyContraindicationTest.anotherUnclassifiedDrugTheyAreNotAllergicToStaysSilent}
	 * (ADR Decision 844).
	 */
	@Test
	public void anotherUnclassifiedDrugTheyAreNotAllergicToStaysSilent() throws IOException {
		fixtureValidator().validate(
				"", KeptRequests.keep(reading("Is it safe to give her leucovorin?")),
				DrugReferenceTestSupport.ctx(60, null, null, null,
						DrugReferenceTestSupport.set(UNCLASSIFIED), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
