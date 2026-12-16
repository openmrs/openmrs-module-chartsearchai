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
 * The helpers {@link DrugSafetyValidatorEchoScopingTest} shares with the other tests that extend this class,
 * each declared once.
 */
public abstract class DrugSafetyValidatorEchoScopingTestSupport {

	/** Context: active order Aspirin (level-5 code), nothing else. */
	protected static PatientClinicalContext aspirinOrderCtx() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin"),
				DrugReferenceTestSupport.set("B01AC06"), null, null);
	}

	/** Context: active order Simvastatin plus a recorded aspirin allergy (the panadol shape). */
	protected static PatientClinicalContext simvastatinWithAspirinAllergyCtx() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Simvastatin"),
				DrugReferenceTestSupport.set("C10AA01"), DrugReferenceTestSupport.set("aspirin"), null);
	}

	/** The thin file-shaped delegates DrugReferenceTestSupport's javadoc prescribes. */
	protected static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
	}
}
