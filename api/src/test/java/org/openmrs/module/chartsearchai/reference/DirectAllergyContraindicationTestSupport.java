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
 * The constants and helper {@link DirectAllergyContraindicationTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class DirectAllergyContraindicationTestSupport {

	private static final String FIXTURE = DrugReferenceTestSupport.DDI_UNCLASSIFIED_ALLERGEN;

	/** The ATC-less entry the patient is allergic to; {@code Leucovorin} is the second one. */
	protected static final String UNCLASSIFIED = "Ledipasvir";

	/** The real fixture entries behind a service carrying the real curated cross-reactivity groups —
	 *  {@code DrugReferenceTestSupport.ddiFixtureService}, whose javadoc says why the two steps may
	 *  not be taken apart. */
	protected static DrugReferenceService fixtureService() throws IOException {
		return DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
	}

	protected static DrugSafetyValidator fixtureValidator() throws IOException {
		return DrugReferenceTestSupport.validator(fixtureService());
	}
}
