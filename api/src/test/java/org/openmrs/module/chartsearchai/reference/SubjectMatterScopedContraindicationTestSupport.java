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

import java.util.ArrayList;
import java.util.List;

/**
 * The fixtures {@link SubjectMatterScopedContraindicationTest} shares with
 * {@code SubjectMatterScopedContraindicationChartTest}, chartsearchai's reading cases of its tests, each declared once
 * (ADR Decision 844).
 */
public abstract class SubjectMatterScopedContraindicationTestSupport {

	/** The order name as a chart carries it — the shared one, so the tests that read it and the standing surface
	 *  cannot come to measure two charts spelled alike. */
	protected static final String IBUPROFEN_ORDER = DrugReferenceTestSupport.IBUPROFEN_ORDER;

	protected static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	/**
	 * The DDInter excerpt plus the curated cross-reactivity groups: the curated four carry no
	 * two entries sharing a class, so a finding-side case needs a dataset where the allergen and the
	 * order are genuinely different substances the data still relates.
	 */
	protected static DrugSafetyValidator nsaidValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
	}

	protected static PatientClinicalContext ctx(java.util.Set<String> allergies,
			java.util.Set<String> conditions) {
		return DrugReferenceTestSupport.prescribedIbuprofenChart(allergies, conditions);
	}

	/**
	 * A chart with TWO contraindicated prescriptions, her findings split across both chart lists:
	 * {@code docs/drug-kb-demo.md}'s Margaret Holloway reduced to what this arm reads. The single-order
	 * {@link #ctx} above cannot separate "the arm is scoped" from "the arm found its only subject" —
	 * with one prescription there is no second chip for a scoping failure to leak.
	 */
	protected static PatientClinicalContext twoPrescriptionsCtx() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Amoxicillin 500mg", "Gentamicin 80mg"), null,
				DrugReferenceTestSupport.set("Penicillin drug class", "Aminoglycoside"),
				DrugReferenceTestSupport.set("Significant renal impairment"));
	}

	protected static List<String> detailsOf(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			out.add(warning.getDetail());
		}
		return out;
	}

	protected static List<SafetyWarning> contraindications(List<SafetyWarning> warnings) {
		return DrugReferenceTestSupport.contraindications(warnings);
	}
}
