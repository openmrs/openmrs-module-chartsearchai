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

import java.util.List;
import java.util.Set;

/**
 * The constant and helpers {@link ActiveOrderContraindicationTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class ActiveOrderContraindicationTestSupport {

	/** A question that resolves NO reference drug and is not an interaction screen, so neither
	 *  question-driven arm nor the screen has an anchor — the shape the defect needs. */
	protected static final String NO_DRUG_QUESTION = "What are her current medications?";

	/** Context: one active ibuprofen order, plus whatever allergy/condition tokens a case needs. */
	protected static PatientClinicalContext ctx(Set<String> allergies, Set<String> conditions) {
		return DrugReferenceTestSupport.prescribedIbuprofenChart(allergies, conditions);
	}

	protected static List<SafetyWarning> contraindications(List<SafetyWarning> warnings) {
		return DrugReferenceTestSupport.contraindications(warnings);
	}

	/** The order name as a chart carries it, and what {@code getActiveDrugNames} holds — the shared
	 *  one, so the tests that read it and the standing surface cannot come to measure two charts spelled alike. */
	protected static final String IBUPROFEN_ORDER = DrugReferenceTestSupport.IBUPROFEN_ORDER;

	/** The question that opens the interaction screen's gate (issue #113) — it resolves no reference
	 *  drug, which is exactly what that arm requires, so it is the one question shape under which the
	 *  new arm and the screen both run. See {@code ActiveOrderContraindicationTest.thePatientsOwnContraindicationsLeadTheScreensPairChips}. */
	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	protected static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}
}
