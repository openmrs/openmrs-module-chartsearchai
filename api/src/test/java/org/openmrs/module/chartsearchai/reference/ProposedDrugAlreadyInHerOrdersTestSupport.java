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

import java.util.ArrayList;
import java.util.List;

/**
 * The constants and helpers {@link ProposedDrugAlreadyInHerOrdersTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class ProposedDrugAlreadyInHerOrdersTestSupport {

	protected static final DrugReferenceService SHIPPED = DrugReferenceTestSupport.serviceWithGroups(
			DrugReferenceTestSupport.shippedEntries());

	/** The issue's order, verbatim. */
	protected static final String PREDNISONE_ORDER = "Prednisone Co 5mg";

	/** A second order of hers the question does not name, so the chart is not the drug alone. */
	protected static final String WARFARIN_ORDER = "Warfarin 5mg";

	/** The finding this issue adds for the issue's chart — the full detail, so a reword is a decision. It
	 *  states the proposal's consequence in the words the clause after the question uses (review round 2 of
	 *  PR #554): the record's caution clause is what the model restated, so the record has to carry it. */
	protected static final String PREDNISONE_ALREADY_IN = "Prednisone is already in active order "
			+ PREDNISONE_ORDER + " — adding it would duplicate that order";

	/** The phrase the finding is recognised by where a case asserts its ABSENCE, cut from the sentence
	 *  above so a reword of the one cannot leave the other asserting a string production never emits. */
	private static final String ALREADY_IN = PREDNISONE_ALREADY_IN.substring("Prednisone ".length(),
			"Prednisone is already in active order".length());

	protected static PatientClinicalContext prednisoneChart() {
		return DrugReferenceTestSupport.contextNaming(SHIPPED, 60, null, PREDNISONE_ORDER, WARFARIN_ORDER);
	}

	protected static void assertNoneAlreadyIn(List<SafetyWarning> warnings) {
		assertEquals(0, alreadyIn(warnings).size(), "was: " + DrugReferenceTestSupport.details(warnings));
	}

	protected static List<SafetyWarning> alreadyIn(List<SafetyWarning> warnings) {
		List<SafetyWarning> found = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (warning.getDetail().contains(ALREADY_IN)) {
				found.add(warning);
			}
		}
		return found;
	}
}
