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
 * The constants and helper {@link DrugSafetyQuestionPairInteractionTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class DrugSafetyQuestionPairInteractionTestSupport {

	protected static final String PAIR_QUESTION = "Does warfarin interact with aspirin?";

	/** A patient on nothing at all: no active order can contribute, so only the pair arm can. */
	protected static PatientClinicalContext patientOnNeitherDrug() {
		return DrugReferenceTestSupport.ctx(60, null, null, null, null, null);
	}

	/** Every drug in the DDInter excerpt, named in one question — the polypharmacy-review shape
	 *  a clinician can type in one line, and the arm's worst case, since pairs grow as N²/2. */
	protected static final String POLYPHARMACY_QUESTION = DrugReferenceTestSupport.POLYPHARMACY_QUESTION;
}
