/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS, LLC.  All Rights Reserved.
 */
package org.openmrs.module.chartsearchai.reference;

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The constant, field, helpers and lifecycle {@link ConditionMediatedFindingTest} shares with the other tests
 * that extend this class, each declared once.
 */
public abstract class ConditionMediatedFindingTestSupport extends BaseModuleContextSensitiveTest {

	protected static final String DISCLAIMER = "not a DDInter pairwise rating";

	private static DrugReferenceService shipped;

	@BeforeEach
	public void setUp() {
		derivedFindings(DrugSafetySettings.DERIVED_FINDINGS_MAJOR);
	}

	protected static void derivedFindings(String value) {
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS,
			value);
	}

	protected static synchronized DrugReferenceService shippedService() {
		if (shipped == null) {
			shipped = DrugReferenceTestSupport.serviceWithGroups(DrugReferenceTestSupport.shippedEntries());
		}
		return shipped;
	}

	protected static PatientClinicalContext onOrders(String... displays) {
		return DrugReferenceTestSupport.rawContextNaming(60, null, displays);
	}

	protected static final String TYPE = "condition-mediated";
}
