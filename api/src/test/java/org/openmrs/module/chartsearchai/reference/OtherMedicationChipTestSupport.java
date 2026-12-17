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

import java.util.Arrays;

/**
 * The fixtures {@link OtherMedicationChipTest} shares with {@code OtherMedicationChipChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class OtherMedicationChipTestSupport {

	protected static final PatientClinicalContext.ActiveDrugOrder ADVIL =
			DrugReferenceTestSupport.activeOrder("uuid-advil", "Advil 400mg", "advil");

	protected static final PatientClinicalContext.ActiveDrugOrder METFORMIN =
			DrugReferenceTestSupport.activeOrder("uuid-metformin", "Metformin 500mg", "metformin");

	protected static DrugSafetyValidator curatedValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	/** Her Advil and metformin prescriptions, and a recorded ibuprofen allergy. */
	protected static PatientClinicalContext advilAndAnIbuprofenAllergy() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("advil 400mg", "metformin 500mg"), DrugReferenceTestSupport.set("M01AE01"),
				DrugReferenceTestSupport.set("ibuprofen"), null, Arrays.asList(ADVIL, METFORMIN));
	}
}
