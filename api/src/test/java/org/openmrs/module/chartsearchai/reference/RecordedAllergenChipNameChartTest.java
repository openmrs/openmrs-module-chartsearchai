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

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code RecordedAllergenChipNameTest} describes: the prompt carries the
 * corrected sentence too.
 *
 * <p>The fixture here is a shipped-KB slice read by the real {@code DdiDrugReferenceSource},
 * so the shape is the shipped data's rather than a fixture's invention, and no curated rule exists to
 * fold the identity chip away ({@code DdiDrugReferenceSource} emits no contraindications at all —
 * {@code SelfNamedAllergyRuleRankTest#aDdinterLoadCannotReachThisRankAtAll}).
 */
public class RecordedAllergenChipNameChartTest extends RecordedAllergenChipNameTestSupport {

	@Test
	public void thePromptCarriesTheCorrectedSentenceToo() throws IOException {
		// The other half of a chip (issue #110): every chip is injected as a numbered, citable
		// safety_finding, so a corrected chip and an uncorrected record would put the false sentence into
		// the context window with nothing on screen to contradict it.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(SHARED_CIEL_LIST);
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(
				injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set(KADCYLA), null),
						"Is it safe to give her trastuzumab deruxtecan?"));

		assertEquals(2, findings.size(), "one citable record per chip, was: " + findings);
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Trastuzumab deruxtecan: Trastuzumab deruxtecan is contraindicated by a recorded "
				+ "allergy to \"ado-trastuzumab emtansine\"." + DrugReferenceInjector.FINDING_NO_SEVERITY
				+ DrugReferenceInjector.STRENGTH_WITHHOLD,
				findings.get(1).getText(),
				"the record carries the chip's sentence verbatim, was: " + findings);
	}
}
