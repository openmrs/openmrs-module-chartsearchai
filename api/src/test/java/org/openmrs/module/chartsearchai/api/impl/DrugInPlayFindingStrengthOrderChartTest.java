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

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugInPlayFindingStrengthOrderTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code DrugInPlayFindingStrengthOrderTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugInPlayFindingStrengthOrderChartTest extends DrugInPlayFindingStrengthOrderTestSupport {

	/** A copy of {@code DrugInPlayFindingStrengthOrderTest.chips} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> chips() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService()).validate("",
			KeptRequests.keep(reading(QUESTION)),
			DrugReferenceTestSupport.ctx(60, 70.0,
				DrugReferenceTestSupport.set("Metformin 500mg", "Methotrexate 2.5mg", "Fluconazole 150mg",
					"Amiodarone 200mg", "Ibuprofen 400mg"),
				null, null, null));
	}

	/**
	 * The reading case of {@code DrugInPlayFindingStrengthOrderTest.theArmStatesItsMostSevereFindingFirst}
	 * (ADR Decision 844).
	 */
	@Test
	public void theArmStatesItsMostSevereFindingFirst() {
		chips();

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
