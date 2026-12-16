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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

/**
 * chartsearchai's case of the defect {@code SelfInteractionTest} describes: the drug listed as its own partner
 * inside its own injected reference record.
 */
public class SelfInteractionChartTest extends SelfInteractionTestSupport {

	@Test
	public void theInjectedReferenceRecordDoesNotListTheDrugAsItsOwnPartner() throws IOException {
		// The other prompt surface. render() writes every interaction row as "label (note)", so a
		// self-pair put the drug's own name in its own Interactions: list — a reference record telling
		// the model that lidocaine interacts with lidocaine.
		String text = DrugReferenceChartTestSupport
				.injectedReference(DrugReferenceChartTestSupport
						.injector(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
						.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
								DrugReferenceTestSupport.ctx(60, null, null, null, null, null),
								"Is it safe to give lidocaine?"))
				.getText();

		assertTrue(text.startsWith("Drug reference — Lidocaine"), "was: " + text);
		String interactions = text.substring(text.indexOf("Interactions:"));
		assertFalse(interactions.contains("lidocaine ("),
				"the record must not list the drug as its own interaction partner, was: " + interactions);
	}
}
