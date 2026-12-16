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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * chartsearchai's case of the defect {@code OneOrderNameAcrossOneResponseTest} describes: one combination
 * prescription reaching the prompt as one citable {@code safety_finding} record.
 */
public class OneOrderNameAcrossOneResponseChartTest extends OneOrderNameAcrossOneResponseTestSupport {

	/**
	 * The same restatement, at the surface that costs most: the prompt.
	 *
	 * <p>A chip reaches the model verbatim as a numbered, citable {@code safety_finding} record
	 * ({@code DrugReferenceInjector.renderFinding}), and two of them keyed alike
	 * ({@code ChartSearchAiUtils.resourceKey} over the same type and drug) is one piece of evidence
	 * counted twice by whatever reads them. Driven through the real {@code injectRecords} with the
	 * real validator behind it, because {@code preAnswerFindings} is the path the record is built on
	 * and nothing shorter holds both the chip and the record.
	 *
	 * <p>What this case deliberately does NOT assert is that the constituents are gone from the
	 * prompt: the injected {@code drug_reference} record still lists each partner under the rule's own
	 * token, which is the prompt-level residue issue #339 records, so both {@code emtricitabine} and
	 * {@code tenofovir disoproxil} are still named to the model.
	 */
	@Test
	public void oneCombinationPrescriptionInjectsOneCitableFinding() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
			DrugReferenceTestSupport.ddiFixtureEntries(TWO_RULES_ONE_NOTE_FIXTURE));
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart =
				DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
					DrugReferenceChartTestSupport.oneRecordChart(), truvadaChart(),
					"Can I give her bedaquiline?");

		List<String> findings = DrugReferenceChartTestSupport.findingTexts(chart);
		assertEquals(1, findings.size(),
			"one relationship, one citable safety_finding: two records the model cannot tell apart are"
					+ " one piece of evidence counted twice (issue #339 review round 12), was: "
					+ findings);
		assertTrue(findings.get(0).contains("active order " + TWO_CONSTITUENT_DISPLAY),
			"precondition: the injected finding must be the reconciled chip, was: " + findings);
	}
}
