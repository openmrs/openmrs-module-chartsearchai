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

import java.io.IOException;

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

	/** Shapes the DDInter excerpt cannot express — route variants sharing a match token, a
	 *  pair joined by two differently-tokened rules, an ATC-only rule — each a miniature of a shape
	 *  the full KB carries; see the fixture's own description. */
	protected static final String PAIR_FIXTURE = "chartsearchai-test/drug-reference-question-pairs.json";

	protected static DrugSafetyValidator ddinterValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
	}

	/** A service over {@link #PAIR_FIXTURE}, parsed by the real {@link JsonDrugReferenceSource}. */
	protected static DrugReferenceService pairFixtureService() throws IOException {
		return DrugReferenceTestSupport.serviceWith(DrugReferenceTestSupport.fixtureEntries(PAIR_FIXTURE));
	}
}
