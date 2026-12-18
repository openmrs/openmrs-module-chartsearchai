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
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.QuestionPairRuleScanPerPassTestSupport;

/**
 * chartsearchai's reading cases of {@code QuestionPairRuleScanPerPassTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class QuestionPairRuleScanPerPassChartTest extends QuestionPairRuleScanPerPassTestSupport {

	/**
	 * A copy of {@code QuestionPairRuleScanPerPassTest.walksByDrugCount} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<Integer> walksByDrugCount(List<DrugReference> entries, List<String> drugs) {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(counting(entries));
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(service);
		PatientClinicalContext noOrders = DrugReferenceTestSupport.ctx(60, null, null, null, null, null);

		List<Integer> walks = new ArrayList<Integer>();
		for (int count = 2; count <= drugs.size(); count++) {
			String question = DrugReferenceTestSupport.questionNaming(drugs, count);

			CountingRules.walks = 0;
			validator.validate("", KeptRequests.measure(reading(question), () -> CountingRules.walks), noOrders);
			walks.add(CountingRules.walks);
		}
		return walks;
	}

	/**
	 * The reading case of
	 * {@code QuestionPairRuleScanPerPassTest.eachDrugAQuestionNamesCostsTheSameRuleListWalksHoweverManyItAlreadyNamed}
	 * (ADR Decision 844).
	 */
	@Test
	public void eachDrugAQuestionNamesCostsTheSameRuleListWalksHoweverManyItAlreadyNamed() {
		walksByDrugCount(DrugReferenceTestSupport.ddinterEntries(), EXCERPT_DRUGS);

		KeptRequests.assertMade(7);
		// Over the reader's own share of the rule-list walks, the host's relation: each drug the question names costs
		// it what the one before cost (issue #447). When this case was written the reader walked the rule list in none
		// of these passes, so each drug cost it none.
		int readerShareOfTheThirdDrug = KeptRequests.share(1) - KeptRequests.share(0);
		for (int pass = 2; pass < 7; pass++) {
			assertEquals(readerShareOfTheThirdDrug, KeptRequests.share(pass) - KeptRequests.share(pass - 1),
				"the reader's rule-list walks grew with the drugs the question names (issue #447)");
		}
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(2).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(3).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(4).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(5).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(6).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code QuestionPairRuleScanPerPassTest.aQuestionNamingDrugsThatRelateNothingCostsTheSamePerDrugToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionNamingDrugsThatRelateNothingCostsTheSamePerDrugToo() throws IOException {
		walksByDrugCount(
				DrugReferenceTestSupport.fixtureEntries(UNRELATED_FIXTURE), UNRELATED_DRUGS);

		KeptRequests.assertMade(7);
		// Over the reader's own share of the rule-list walks, the host's relation: each drug the question names costs
		// it what the one before cost (issue #447). When this case was written the reader walked the rule list in none
		// of these passes, so each drug cost it none.
		int readerShareOfTheThirdDrug = KeptRequests.share(1) - KeptRequests.share(0);
		for (int pass = 2; pass < 7; pass++) {
			assertEquals(readerShareOfTheThirdDrug, KeptRequests.share(pass) - KeptRequests.share(pass - 1),
				"the reader's rule-list walks grew with the drugs the question names (issue #447)");
		}
	}
}
