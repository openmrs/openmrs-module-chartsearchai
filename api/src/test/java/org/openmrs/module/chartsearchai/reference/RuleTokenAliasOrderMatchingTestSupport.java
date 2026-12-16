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
 * The constant and helpers {@link RuleTokenAliasOrderMatchingTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class RuleTokenAliasOrderMatchingTestSupport {

	protected static final String WARFARIN_QUESTION = "Is it safe to start warfarin?";

	protected DrugReferenceService service() throws IOException {
		return DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.ddiFixtureEntries(AllergenNameResolutionTest.FIXTURE));
	}

	protected PatientClinicalContext onOrders(String... orderNames) {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(orderNames), null,
				null, null);
	}
}
