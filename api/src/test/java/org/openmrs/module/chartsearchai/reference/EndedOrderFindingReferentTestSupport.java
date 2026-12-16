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

import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The constant and helpers {@link EndedOrderFindingReferentTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class EndedOrderFindingReferentTestSupport extends BaseModuleContextSensitiveTest {

	/** Verbatim DDInter excerpt: Simvastatin × Clarithromycin is Major, Spironolactone × Salicylic
	 *  acid is Minor, so one fixture carries both strength classes. */
	private static final String FIXTURE = "chartsearchai-test/ddi-alias-drug-names.json";

	protected static PatientClinicalContext onlyOn(String activeDrug, String... allergies) {
		return DrugReferenceTestSupport.ctx(40, null, DrugReferenceTestSupport.set(activeDrug), null,
				allergies.length == 0 ? null : DrugReferenceTestSupport.set(allergies), null);
	}

	protected static DrugReferenceService ddi() throws IOException {
		return DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
	}
}
