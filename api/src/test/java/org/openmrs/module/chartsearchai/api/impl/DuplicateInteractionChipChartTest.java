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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DuplicateInteractionChipTestSupport;

/**
 * chartsearchai's reading cases of {@code DuplicateInteractionChipTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DuplicateInteractionChipChartTest extends DuplicateInteractionChipTestSupport {

	/**
	 * The reading case of
	 * {@code DuplicateInteractionChipTest.aClassRelatedOrderWithNoRuleKeepsItsOwnChipBesideAFoldedOne}
	 * (ADR Decision 844).
	 */
	@Test
	public void aClassRelatedOrderWithNoRuleKeepsItsOwnChipBesideAFoldedOne() throws Exception {
		foldValidator().validate("Ibuprofen could help with the pain.",
				KeptRequests.keep(reading("Can I give ibuprofen?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("aspirin 81mg", "naproxen 500mg"),
						DrugReferenceTestSupport.set("N02BA01", "M01AE02"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DuplicateInteractionChipTest.aFoldedChipStillSuppressesTheScreeningArmsPlainChipForTheSamePair}
	 * (ADR Decision 844).
	 */
	@Test
	public void aFoldedChipStillSuppressesTheScreeningArmsPlainChipForTheSamePair() throws Exception {
		foldValidator().validate("Ibuprofen is on the list.",
				KeptRequests.keep(reading(DrugReferenceTestSupport.SCREENING_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("ibuprofen 400mg", "aspirin 81mg"),
						DrugReferenceTestSupport.set("M01AE01", "N02BA01"), null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
