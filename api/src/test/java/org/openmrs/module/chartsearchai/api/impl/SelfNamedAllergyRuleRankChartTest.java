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
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SelfNamedAllergyRuleRankTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code SelfNamedAllergyRuleRankTest} describes: what reaches the prompt as a
 * citable record.
 *
 * <p>Its case drives the real {@code injectRecords}, with the real {@code validate} set on the injector, over a
 * dataset parsed by the real production parser.
 *
 * <p>Its reading cases each run a test of {@code SelfNamedAllergyRuleRankTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class SelfNamedAllergyRuleRankChartTest extends SelfNamedAllergyRuleRankTestSupport {

	@Test
	public void thePromptCarriesTheSurvivingChipAndNotTheRuleItOutranked() throws IOException {
		// The other half of a chip (issue #110): every chip is injected as a numbered, citable
		// safety-finding record, so a rank that moved and a safety_finding that did not would put the
		// demoted rule's wording into the context window as a finding with no chip behind it. Real
		// injector wired to the real validator, so the record follows the chips rather than being
		// asserted separately — the same arrangement
		// SelfNamedAllergyRuleFoldChartTest.theFoldedChipReachesThePromptAsOneCitableRecord makes for the rank
		// this one demotes FROM, which proves that sibling and not this variant.
		//
		// SCOPE, because injectedFindings sees only the safety_finding records: the drug_reference record
		// injected beside them is a separate surface, and its own patient-specific reading is now scoped
		// by whether anything CORROBORATES the match (issue #269 — it used to read "Recorded for this
		// patient: documented opium allergy" even for a patient whose ONLY allergy was the accidental
		// one). InjectedContraindicationCorroborationTest owns that half; asserting it here would assert
		// another decision's fix. The MATCH itself is still untightened, which is what SelfNamedAllergyRuleRankTest's
		// javadoc records.
		DrugReferenceService service = fixtureService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(
				injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Papaveretum", "Tiotropium"), null),
						"Is it safe to give her opium?"));

		assertEquals(1, findings.size(), "one fact is one citable record, was: " + findings);
		// Plus the strength clause a contraindication record states since #283, from the constant —
		// its literal is pinned in SafetyFindingSeverityStrengthChartTest. Which chip survives, the thing
		// this case is about, is unchanged.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Opium: The patient has a recorded allergy to Opium."
				+ DrugReferenceInjector.FINDING_NO_SEVERITY + DrugReferenceInjector.STRENGTH_WITHHOLD, findings.get(0).getText(),
				"carrying the SURVIVING chip's detail verbatim, was: " + findings);
	}

	/**
	 * The reading case of {@code SelfNamedAllergyRuleRankTest.theOrderDrivenJoinRanksTheSameWay} (ADR Decision 844).
	 */
	@Test
	public void theOrderDrivenJoinRanksTheSameWay() throws IOException {
		DrugReferenceService service = fixtureService();
		DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("Are there any problems with her medications?")),
				service.withReferenceNames(DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Opium"), null,
						DrugReferenceTestSupport.set("Papaveretum", "Tiotropium"), null,
						java.util.Collections.singletonList(
								DrugReferenceTestSupport.activeOrder("order-opium", "Opium", "opium")))));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).coversHerActiveOrders());
	}
}
