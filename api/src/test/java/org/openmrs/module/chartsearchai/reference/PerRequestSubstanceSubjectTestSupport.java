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
 * The constants and helpers {@link PerRequestSubstanceSubjectTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class PerRequestSubstanceSubjectTestSupport {

	protected static final String FIXTURE =
			"chartsearchai-test/drug-reference-answer-named-substance-row.json";

	/** The row the QUESTION's own word resolves, and the only one carrying the bare {@code estrone}. */
	protected static final String QUALIFIED = "Estrone sulfate (topical)";

	/** Names the qualified row alone — it carries the bare alias and the unqualified row does not. */
	protected static final String QUESTION = "Can I give her estrone?";

	/** Names the unqualified row, spelling the alias only that row publishes. No dose, so the dose arm
	 *  reads the answer and finds nothing to compare. */
	protected static final String ANSWER = "Estrone sulfate can be given.";

	protected static DrugReferenceService service() throws Exception {
		return DrugReferenceTestSupport.serviceWith(DrugReferenceTestSupport.fixtureEntries(FIXTURE));
	}

	/** The patient is on warfarin and on nothing else, so no recorded name claims either estrone row and
	 *  the fold alone decides which one names the substance. */
	protected static PatientClinicalContext onWarfarin(DrugReferenceService service) {
		return DrugReferenceTestSupport.contextNaming(service, 40, null, "Warfarin");
	}
}
