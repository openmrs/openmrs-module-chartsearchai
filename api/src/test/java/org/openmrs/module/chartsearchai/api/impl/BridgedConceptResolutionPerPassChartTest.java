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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.BridgedConceptResolutionPerPassTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code BridgedConceptResolutionPerPassTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class BridgedConceptResolutionPerPassChartTest extends BridgedConceptResolutionPerPassTestSupport {

	/**
	 * The reading case of
	 * {@code BridgedConceptResolutionPerPassTest.thePassResolvesTheLegOncePerOrderAndNeverPerComparison}
	 * (ADR Decision 844).
	 */
	@Test
	public void thePassResolvesTheLegOncePerOrderAndNeverPerComparison() throws Exception {
		LegCountingService service = service();
		PatientClinicalContext raw = chart();
		List<DrugReference> orderEntries = service.findForActiveOrders(raw);

		DrugReferenceTestSupport.validator(service).validate("",
			KeptRequests.measure(reading("Can I give this patient Lamivudine?"), () -> service.resolutions.size()), raw, null, orderEntries);

		KeptRequests.assertMade(1);
		// The host counts this pass's resolutions of the bridged concept; when this case was written the reader made
		// none of them.
		assertEquals(0, KeptRequests.share(0), "the reader resolved the bridged concept itself");
	}

	/**
	 * The reading case of
	 * {@code BridgedConceptResolutionPerPassTest.aPassThatReachesNoInteractionArmResolvesTheLegNotAtAll}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPassThatReachesNoInteractionArmResolvesTheLegNotAtAll() throws Exception {
		LegCountingService service = service();
		PatientClinicalContext raw = chart();
		List<DrugReference> orderEntries = service.findForActiveOrders(raw);

		DrugReferenceTestSupport.validator(service).validate("",
			KeptRequests.measure(reading("What was her last blood pressure?"), () -> service.resolutions.size()), raw, null, orderEntries);

		KeptRequests.assertMade(1);
		// The host counts this pass's resolutions of the bridged concept; when this case was written the reader made
		// none of them.
		assertEquals(0, KeptRequests.share(0), "the reader resolved the bridged concept itself");
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
