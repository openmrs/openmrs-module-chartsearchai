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
 * The fixtures {@link UnmappedOrderAdministrationSiteTest} shares with
 * {@code UnmappedOrderAdministrationSiteChartTest}, chartsearchai's reading cases of its tests, each declared once
 * (ADR Decision 844).
 */
public abstract class UnmappedOrderAdministrationSiteTestSupport {

	/** The four hydrocortisone rows beside a dexamethasone row carrying its whole ATC list — the slice
	 *  {@code UnmappedOrderClassPartnerTest} already uses for this arm, so a chip's wording over it can be
	 *  compared with the one it pins. */
	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_CONTRA_ROUTE_VARIANTS;

	protected static final String DEXAMETHASONE_QUESTION = "Is it safe to give dexamethasone?";

	/** The ticket's own order name, verbatim. */
	protected static final String CREAM = "Hydrocortisone cream 1%";

	/** A recorded route that names the skin and nothing else. NOT {@code Topical}: see
	 *  {@code UnmappedOrderAdministrationSiteTest.aTermNamingMoreThanOneSiteNamesNone}, which is why that word is not a term. */
	protected static final String CUTANEOUS = "Cutaneous administration";

	/** One patient, two unmapped hydrocortisone orders — a cutaneous cream and an eye preparation — in
	 *  either sequence, which is the only thing that differs between the two contexts. */
	protected static PatientClinicalContext creamAndEyePreparation(boolean creamFirst) {
		Set<String> creamNames = DrugReferenceTestSupport.set(CREAM);
		Set<String> dropNames = DrugReferenceTestSupport.set("Hydrocortisone eye preparation");
		PatientClinicalContext.ActiveDrugOrder cream = DrugReferenceTestSupport.activeOrder(
				"order-234-cream", CREAM, creamNames, null, DrugReferenceTestSupport.set(CUTANEOUS));
		PatientClinicalContext.ActiveDrugOrder drop = DrugReferenceTestSupport.activeOrder(
				"order-234-drop", "Hydrocortisone eye preparation", dropNames, null,
				DrugReferenceTestSupport.set("Bilateral eye administration"));
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(CREAM, "Hydrocortisone eye preparation"), null, null, null,
				creamFirst ? Arrays.asList(cream, drop) : Arrays.asList(drop, cream));
	}

	/** One patient, two unmapped hydrocortisone orders — a topical cream and an oral tablet — in either
	 *  sequence, which is the only thing that differs between the two contexts. */
	protected static PatientClinicalContext twoPresentations(boolean creamFirst) {
		Set<String> creamNames = DrugReferenceTestSupport.set(CREAM);
		Set<String> tabletNames = DrugReferenceTestSupport.set("Hydrocortisone 20mg tablet");
		PatientClinicalContext.ActiveDrugOrder cream = DrugReferenceTestSupport
				.activeOrder("order-234-cream", CREAM, creamNames, null,
						DrugReferenceTestSupport.set(CUTANEOUS));
		PatientClinicalContext.ActiveDrugOrder tablet = DrugReferenceTestSupport
				.activeOrder("order-234-tablet", "Hydrocortisone 20mg tablet", tabletNames, null,
						DrugReferenceTestSupport.set("Oral administration"));
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(CREAM, "Hydrocortisone 20mg tablet"), null, null, null,
				creamFirst ? Arrays.asList(cream, tablet) : Arrays.asList(tablet, cream));
	}
}
