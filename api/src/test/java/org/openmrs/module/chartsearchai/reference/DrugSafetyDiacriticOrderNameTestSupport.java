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
 * The constant and helper {@link DrugSafetyDiacriticOrderNameTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class DrugSafetyDiacriticOrderNameTestSupport {

	/**
	 * A slice of the full DDInter KB (2283 drugs / 295,184 rows): four subject drugs whose
	 * rule lists carry, between them, every token of the #128 kill set above the {@code minor} floor,
	 * plus the partners the accented names must resolve to. The 16-drug DDInter excerpt contains none
	 * of them, and {@code ddi-order-name-collisions.json} carries only the two collisions #128
	 * reproduced live — same reason {@code ddi-severity-floor-pair.json} exists.
	 */
	private static final String DIACRITIC_SLICE = "chartsearchai-test/ddi-diacritic-order-names.json";

	/** The slice behind a service, through the shared DDInter fixture loader. */
	protected static DrugReferenceService diacriticService() throws IOException {
		return DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.ddiFixtureEntries(DIACRITIC_SLICE));
	}

	protected DrugSafetyValidator validator() throws IOException {
		return DrugReferenceTestSupport.validator(diacriticService());
	}

	/**
	 * The context shape the production builder assembles for the live probe patients: active-order
	 * display names, no ATC codes. Deliberately no ATC — the name arm is what diacritics break, and an
	 * ATC-fed context would let the class arm mask it.
	 */
	protected PatientClinicalContext onOrders(String... orderNames) {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(orderNames), null,
				null, null);
	}
}
