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
 * The fixtures {@link AllergenExactNameResolutionTest} shares with {@code AllergenExactNameResolutionChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class AllergenExactNameResolutionTestSupport {

	/** KB rows carrying the two PPIs filed under one substance name, and the four
	 *  hydrocortisone rows. */
	protected static final String PPI_FIXTURE = DrugReferenceTestSupport.DDI_CONTRA_ROUTE_VARIANTS;

	/** The file-shaped delegate the sibling tests in this package keep, so each case that calls it reads as its
	 *  question rather than as its arrangement. {@code ddiFixtureService} rather than
	 *  {@code serviceWith}, so the real curated cross-reactivity groups are loaded. */
	protected static DrugSafetyValidator fixtureValidator(String fixture) throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(fixture));
	}
}
