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

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The fixtures {@link ScheduledOrderInteractionContextTest} shares with
 * {@code ScheduledOrderInteractionContextChartTest}, chartsearchai's reading cases of its tests, each declared once
 * (ADR Decision 844).
 */
public abstract class ScheduledOrderInteractionContextTestSupport extends BaseModuleContextSensitiveTest {

	protected static final String SLICE = "chartsearchai-test/ddi-listed-medications-proposal.json";

	protected DrugSafetyValidator validator;

	protected Patient patient;

	@BeforeEach
	public void setUp() throws IOException {
		executeDataSet("ScheduledDrugOrderTestData.xml");
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(SLICE));
		patient = Context.getPatientService().getPatient(7);
	}
}
