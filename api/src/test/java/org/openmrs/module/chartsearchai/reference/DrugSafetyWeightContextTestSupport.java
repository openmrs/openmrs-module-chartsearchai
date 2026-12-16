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
 * The constant, fields and lifecycle {@link DrugSafetyWeightContextTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class DrugSafetyWeightContextTestSupport extends BaseModuleContextSensitiveTest {

	/** WEIGHT (KG) in the standard test dataset (concept 5089). */
	protected static final String WEIGHT_CONCEPT_UUID = "c607c80f-1ea9-4da3-bb88-6276ce8868dd";

	protected DrugSafetyValidator validator;

	protected Patient patient;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID, WEIGHT_CONCEPT_UUID);
		validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
		patient = Context.getPatientService().getPatient(7);
	}
}
