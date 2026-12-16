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
import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * chartsearchai's case of the defect {@code ConflatedPartnerRowContextTest} describes: the record the model reads
 * beside the chip.
 *
 * <p>Over the real load of a verbatim slice, so the load's check names the Omeprazole row and its rules print its
 * own name (ADR Decision 234).
 */
public class ConflatedPartnerRowContextChartTest extends ConflatedPartnerRowContextTestSupport {

	/** The record the model reads keeps the same rule as the chip, so its note names the drug he takes as well. */
	@Test
	public void theRecordBesideTheChipNamesHisOmeprazoleByItsOwnName() throws IOException {
		loaded();
		String prompt = DrugReferenceChartTestSupport.injectorWithSafety(new DrugReferenceService()).injectRecords(
			DrugReferenceChartTestSupport.oneRecordChart(), context(
				DrugReferenceTestSupport.activeOrder("order-omeprazole", "Omeprazole 20mg", "Omeprazole")),
			"Can I give him diazepam?").getText();

		assertTrue(prompt.contains(" Interactions: Omeprazole ("), "the prompt was:\n" + prompt);
		assertFalse(prompt.toLowerCase(Locale.ROOT).contains("esomeprazole"), "the prompt was:\n" + prompt);
	}
}
