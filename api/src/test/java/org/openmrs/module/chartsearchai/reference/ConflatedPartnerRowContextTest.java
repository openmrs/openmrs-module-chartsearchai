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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * Two rules of one drug about one of her orders are decided by the rule ABOUT that order's own row where they tie on
 * severity (ADR Decision 238). The shipped knowledge base files Omeprazole under esomeprazole's rxnorm_name and ATC
 * code, so diazepam carries two Moderate rules that both reach an omeprazole order — one about the Omeprazole row, one
 * about the Esomeprazole row — and the longer note won: on the 3.7.1 standalone Brian Lopez, on diazepam and
 * omeprazole, read "Diazepam interacts with active order esomeprazole — Moderate", a drug he does not take. Over the
 * real load of a verbatim slice, so the load's check names the Omeprazole row and its rules print its own name (ADR
 * Decision 234).
 */
public class ConflatedPartnerRowContextTest extends ConflatedPartnerRowContextTestSupport {

	@Test
	public void aScreenNamesHisOmeprazoleByItsOwnName() throws IOException {
		assertNamesOmeprazoleAndNeverEsomeprazole(DrugReferenceTestSupport.details(loaded().validate("",
			asked("Does he have any drug interactions?").screeningHerOrders().onlyAboutHerInteractions(), context(
				DrugReferenceTestSupport.activeOrder("order-diazepam", "Diazepam 5mg", "Diazepam"),
				DrugReferenceTestSupport.activeOrder("order-omeprazole", "Omeprazole 20mg", "Omeprazole")))));
	}

	@Test
	public void aProposalNamesHisOmeprazoleByItsOwnName() throws IOException {
		assertNamesOmeprazoleAndNeverEsomeprazole(DrugReferenceTestSupport.details(loaded().validate("",
			asked("Can I give him diazepam?").proposing(), context(
				DrugReferenceTestSupport.activeOrder("order-omeprazole", "Omeprazole 20mg", "Omeprazole")))));
	}

	private static void assertNamesOmeprazoleAndNeverEsomeprazole(List<String> details) {
		assertTrue(details.stream().anyMatch(d -> d.startsWith("Diazepam interacts with active order Omeprazole — Moderate.")),
			"was: " + details);
		assertFalse(details.stream().anyMatch(d -> d.toLowerCase(Locale.ROOT).contains("esomeprazole")), "was: " + details);
	}
}
