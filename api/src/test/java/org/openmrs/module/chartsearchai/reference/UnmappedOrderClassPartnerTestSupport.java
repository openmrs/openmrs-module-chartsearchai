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
import java.util.Set;

/**
 * The fixtures {@link UnmappedOrderClassPartnerTest} shares with {@code UnmappedOrderClassPartnerChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class UnmappedOrderClassPartnerTestSupport {

	/** KB rows, brand_names omitted and not in KB order. Dexamethasone {@code H02AB02} and Hydrocortisone {@code H02AB09} are the
	 *  issue's own measured pair, and hydrocortisone is filed as four rows spanning two substances, so
	 *  naming its partner is a real choice among rows rather than reading one row's name. */
	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_CONTRA_ROUTE_VARIANTS;

	/** The nitroimidazole fixture issue #186's grouping cases use, reached by the tests that read it through its
	 *  never-mapped shape: their combination assertions are the SAME assertions that file makes
	 *  about a mapped combination order, so the two rungs cannot come to disagree. */
	protected static final String NITROIMIDAZOLES = DrugReferenceTestSupport.PARTIAL_ORDER_COVERAGE;

	protected static final String HYDROCORTISONE_QUESTION = "Is it safe to give hydrocortisone?";

	/** Dexamethasone's own WHO ATC code — what a dictionary that maps the concept supplies, and what
	 *  the 27 of 43 active orders on the 3.7.1 standalone measured for issue #228 do not have. */
	protected static final String DEXAMETHASONE_CODE = "H02AB02";

	/** An unmapped order for omeprazole. Its substance's only KB row publishes ESOMEPRAZOLE's
	 *  {@code A02BC05} and omeprazole's own code appears nowhere, which is what makes the two halves of
	 *  {@code UnmappedOrderClassPartnerTest.aDifferentSubstanceSharingTheRESOLVEDRowsCodeStillRaisesTheChip} a
	 *  test of the skip rather than of the class comparison. */
	protected static PatientClinicalContext unmappedOmeprazoleOrder() {
		Set<String> names = DrugReferenceTestSupport.set("Omeprazole 20mg");
		return DrugReferenceTestSupport.ctx(60, null, names, null, null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-228-i", "Omeprazole 20mg",
						names, null)));
	}

	/** ONE order naming two substances the nitroimidazole fixture carries, mapped to nothing. */
	protected static PatientClinicalContext unmappedCombination() {
		Set<String> names = DrugReferenceTestSupport.set("Metronidazole and secnidazole");
		return DrugReferenceTestSupport.ctx(60, null, names, null, null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-228-d",
						"Metronidazole and secnidazole", names, null)));
	}
}
