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
 * The fixtures {@link OneSubstanceOneRuleTest} shares with {@code OneSubstanceOneRuleChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class OneSubstanceOneRuleTestSupport {

	/** The canonical screening question, verbatim from issue #113 — it must name no drug. */
	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/**
	 * A verbatim slice of the shipped KB whose {@code Insulin human} family reaches ONE partner
	 * substance ({@code fluticasone}) at two different ratings from two different rows: the family's
	 * FIRST row only through a Minor rule, its second row through a Moderate one. It is also the only
	 * family in the shipped KB where a single alias resolves the milder row ALONE while an order name
	 * resolves both, which is what makes issue #175's under-report reachable on shipped data.
	 */
	protected static final String ASYMMETRY = "chartsearchai-test/ddi-substance-rule-asymmetry.json";

	/** The order name that resolves BOTH insulin rows, and the only alias naming the second. */
	protected static final String INHALED_INSULIN_ORDER = "Insulin human (inhalation, rapid acting)";

	/** Both of the patient's own orders, insulin first so the insulin side reaches the pair first. */
	protected static PatientClinicalContext bothOrders() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(INHALED_INSULIN_ORDER, "Fluticasone"), null, null, null);
	}
}
