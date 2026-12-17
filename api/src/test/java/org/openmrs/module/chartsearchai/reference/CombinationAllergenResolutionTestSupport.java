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
 * The fixtures {@link CombinationAllergenResolutionTest} shares with {@code CombinationAllergenResolutionChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class CombinationAllergenResolutionTestSupport {

	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_COMBINATION_ALLERGEN;

	/** A combination name BOTH of whose constituents claim it equally — the 1367-name population. */
	protected static final String ABACAVIR_LAMIVUDINE = "abacavir / lamivudine";
}
