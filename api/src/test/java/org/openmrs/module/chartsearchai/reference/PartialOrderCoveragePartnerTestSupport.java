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
 * The fixtures {@link PartialOrderCoveragePartnerTest} shares with {@code PartialOrderCoveragePartnerChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class PartialOrderCoveragePartnerTestSupport {

	/**
	 * Three nitroimidazoles. {@code Tinidazole} — the drug the questions ask about — is filed under
	 * {@code P01AB02} and {@code J01XD02}, so it shares a level-4 subgroup with a partner reached
	 * through EITHER family; the dataset carries {@code P01AB01}/{@code P01AB09}
	 * ({@code Metronidazole}) and {@code P01AB07} ({@code Secnidazole}) and no {@code J01XD} code at
	 * all, which is what makes an order mapped to {@code J01XD01} partly-covered.
	 */
	protected static final String FIXTURE = DrugReferenceTestSupport.PARTIAL_ORDER_COVERAGE;

	protected static final String QUESTION = "Is it safe to give tinidazole?";

	protected static DrugSafetyValidator validator() throws Exception {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(FIXTURE)));
	}

	/** ONE order whose concept maps to the codes of TWO substances the dataset carries — the shape the
	 *  two cases of {@code PartialOrderCoveragePartnerTest} share, so an edit to it cannot silently decouple them. */
	protected static PatientClinicalContext combinationOfTwoCoveredSubstances() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Metronidazole and secnidazole"),
				DrugReferenceTestSupport.set("P01AB01", "P01AB07"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1",
						"Metronidazole and secnidazole",
						DrugReferenceTestSupport.set("Metronidazole and secnidazole"),
						DrugReferenceTestSupport.set("P01AB01", "P01AB07"))));
	}
}
