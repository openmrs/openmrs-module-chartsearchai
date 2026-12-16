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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

/**
 * The constants and helpers {@link CurrentMedicationOrdersTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class CurrentMedicationOrdersTestSupport {

	protected static final PatientClinicalContext.ActiveDrugOrder ADVIL =
			DrugReferenceTestSupport.activeOrder("uuid-advil", "Advil 400mg", "advil");

	/** Two prescriptions under ONE display — so a key de-duplicated on the display would list one. */
	protected static final PatientClinicalContext.ActiveDrugOrder NUROFEN_MORNING =
			DrugReferenceTestSupport.activeOrder("uuid-nurofen-morning", "Nurofen 200mg", "nurofen");

	protected static final PatientClinicalContext.ActiveDrugOrder NUROFEN_EVENING =
			DrugReferenceTestSupport.activeOrder("uuid-nurofen-evening", "Nurofen 200mg", "nurofen");

	/** An order the module could read no name for, known by its code alone — PatientClinicalContextBuilder's
	 *  own stand-in display, {@code codeOnlyDisplay}. */
	protected static final PatientClinicalContext.ActiveDrugOrder CODED_ONLY =
			PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly("uuid-coded-only",
				PatientClinicalContextBuilder.codeOnlyDisplay(DrugReferenceTestSupport.set("M01AE01")),
				DrugReferenceTestSupport.set("M01AE01"));

	/** An order of another substance, which no ibuprofen chip is about. */
	protected static final PatientClinicalContext.ActiveDrugOrder METFORMIN =
			DrugReferenceTestSupport.activeOrder("uuid-metformin", "Metformin 500mg", "metformin");

	protected static DrugSafetyValidator curatedValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	protected static List<SafetyWarning> standingAlerts(PatientClinicalContext chart) {
		DrugSafetyValidator.StandingChartAlerts standing = curatedValidator().standingChartAlerts(chart);
		assertTrue(standing.isScreened(), "precondition: the chart must have been screened");
		return standing.getAlerts();
	}
}
