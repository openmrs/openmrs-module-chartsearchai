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

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The fixtures {@link ActiveOrderAtcContextTest} shares with {@code ActiveOrderAtcContextChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class ActiveOrderAtcContextTestSupport extends BaseModuleContextSensitiveTest {

	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/** Concept 88 (ASPIRIN) — the concept behind patient 7's single active drug order. */
	protected static final int ORDERED_CONCEPT = 88;

	protected static final String SIMVASTATIN_ATC = "C10AA01";

	protected static final String CLARITHROMYCIN_ATC = "J01FA09";

	protected DrugSafetyValidator validator;

	protected Patient patient;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
		patient = Context.getPatientService().getPatient(7);
	}

	/**
	 * Maps {@code codes} onto the ordered concept through a source whose name carries "ATC" — the same
	 * shape the reference demo dictionary uses ({@code WHOATC}), which is what
	 * {@link PatientClinicalContextBuilder} recognises.
	 */
	protected void mapOrderedConceptToAtc(String... codes) {
		DrugReferenceTestSupport.mapConceptToAtc(ORDERED_CONCEPT, codes);
	}
}
