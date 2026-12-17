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

/**
 * The constants and helper {@link DdiDrugReferenceSourceTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class DdiDrugReferenceSourceTestSupport {

	private static final String MARKER_FIXTURE = "chartsearchai-test/ddi-field-marker-mechanism.json";

	/** The real mechanism text of KB group 2248, verbatim minus the {@code INTERVAL:} marker. */
	protected static final String DOLUTEGRAVIR_MECHANISM = "Coadministration with medications containing "
			+ "polyvalent cations such as aluminum, calcium, iron, or magnesium may decrease the oral "
			+ "bioavailability of dolutegravir. The mechanism of interaction has not been established.";
	protected static List<DrugReference> markerFixtureEntries() throws Exception {
		return DrugReferenceTestSupport.ddiFixtureEntries(MARKER_FIXTURE);
	}

	/**
	 * The real shared-{@code rxnorm_name} slices — the four Dexamethasone route variants, the two
	 * Sirolimus formulations, the two Iron products and their partners, with their own mechanism
	 * texts — parsed by the real production parser.
	 */
	protected static List<DrugReference> routeVariantEntries() throws Exception {
		return DrugReferenceTestSupport.ddiFixtureEntries(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS);
	}

	protected static DrugSafetyValidator routeVariantValidator() throws Exception {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.serviceWith(routeVariantEntries()));
	}
}
