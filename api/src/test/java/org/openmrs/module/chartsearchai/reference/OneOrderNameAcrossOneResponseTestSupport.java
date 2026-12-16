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

/**
 * The constants and helper {@link OneOrderNameAcrossOneResponseTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class OneOrderNameAcrossOneResponseTestSupport {

	/** A verbatim shipped-KB slice in which ONE combination prescription's TWO constituents each carry
	 *  a rule against one subject, rated alike and carrying the same class-level mechanism sentence —
	 *  see the fixture's own note. */
	protected static final String TWO_RULES_ONE_NOTE_FIXTURE =
			"chartsearchai-test/ddi-combination-two-rules-one-note.json";

	/** That slice's prescription: the marketed fixed-dose product, and the combination ATC code a
	 *  dictionary maps it to, which the data covers no entry for. */
	protected static final String TWO_CONSTITUENT_DISPLAY = "Emtricitabine / Tenofovir disoproxil";

	/**
	 * The chart review round 12's finding was measured on: ONE order for the marketed fixed-dose
	 * product, mapped to the combination ATC code alone — which the data covers no entry for, so the
	 * co-medication ladder reaches it on the ORDER rung and names it by its own display. Its match
	 * tokens are the display lowercased, which is what {@code PatientClinicalContextBuilder} writes for
	 * an order whose drug concept publishes one name.
	 */
	protected static PatientClinicalContext truvadaChart() {
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J05AR03");
		return DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(TWO_CONSTITUENT_DISPLAY), codes, null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-truvada",
				TWO_CONSTITUENT_DISPLAY,
				DrugReferenceTestSupport.set(TWO_CONSTITUENT_DISPLAY.toLowerCase(java.util.Locale.ROOT)),
				codes)));
	}
}
