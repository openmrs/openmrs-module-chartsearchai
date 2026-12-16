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

import java.io.IOException;

/**
 * The constant and helper {@link SelfNamedAllergyRuleRankTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class SelfNamedAllergyRuleRankTestSupport {

	/** The shapes in which an accidental match and a genuine identity chip can meet on one key —
	 *  described in the fixture's own {@code description} field. */
	private static final String MID_WORD_TOKEN =
			"chartsearchai-test/drug-reference-mid-word-allergy-token.json";

	protected static DrugReferenceService fixtureService() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(MID_WORD_TOKEN));
		// The fixture really parsed: a curated file whose entries the parser dropped (a blank id, a
		// missing name) loads as FEWER entries and every case built on it then passes vacuously, which is
		// issue #242's failure mode arriving through the fixture rather than through the document.
		assertEquals(6, service.getAll().size(),
				"precondition: the real parser must load all six fixture entries, was: "
						+ DrugReferenceTestSupport.names(service.getAll()));
		return service;
	}
}
