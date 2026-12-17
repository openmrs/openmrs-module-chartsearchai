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
 * The fixtures {@link ScreeningSubjectLabelTest} shares with {@code ScreeningSubjectLabelChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class ScreeningSubjectLabelTestSupport {

	/** The canonical screening question, verbatim from issue #113. */
	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/**
	 * The verbatim slice whose {@code Chloroprocaine} family lists its OPHTHALMIC row first and
	 * carries lidocaine's rule on that row alone — so a first-row subject and a canonical-row
	 * subject are two different strings. Shared with
	 * {@code DrugSafetyInteractionScreeningTest}'s cross-arm cases, which assert the ledger this one
	 * does not exercise.
	 */
	protected static final String FIXTURE = "chartsearchai-test/ddi-crossarm-canonical-duplicate.json";

	protected static PatientClinicalContext bothOrders() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Chloroprocaine 20mg/mL", "Lidocaine 2%"), null, null, null);
	}
}
