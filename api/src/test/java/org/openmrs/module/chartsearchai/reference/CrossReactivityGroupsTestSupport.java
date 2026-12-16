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
import java.util.Set;

/**
 * The helpers {@link CrossReactivityGroupsTest} shares with the other tests that extend this class, each
 * declared once.
 */
public abstract class CrossReactivityGroupsTestSupport {

	protected DrugReferenceService atcService(boolean withGroups) throws IOException {
		return DrugReferenceTestSupport.atcService(withGroups);
	}

	protected PatientClinicalContext ctx(Integer age, Set<String> activeAtc, Set<String> allergies) {
		return DrugReferenceTestSupport.ctx(age, null, null, activeAtc, allergies, null);
	}

	protected Set<String> set(String... values) {
		return DrugReferenceTestSupport.set(values);
	}
}
