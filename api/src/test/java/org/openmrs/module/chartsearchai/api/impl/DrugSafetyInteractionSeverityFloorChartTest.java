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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;

/**
 * chartsearchai's reading cases of {@code DrugSafetyInteractionSeverityFloorTest}: each runs one of its tests as that
 * test runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyInteractionSeverityFloorChartTest {

	/**
	 * The reading case of {@code DrugSafetyInteractionSeverityFloorTest.curatedRuleWithoutSeverityIsNeverFiltered}
	 * (ADR Decision 844).
	 */
	@Test
	public void curatedRuleWithoutSeverityIsNeverFiltered() {
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.curatedService());
		validator.validate(
				"Ibuprofen would be a reasonable choice.", KeptRequests.keep(reading("What can we give for pain?")),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Warfarin"),
						DrugReferenceTestSupport.set("B01AA03"), null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}
}
