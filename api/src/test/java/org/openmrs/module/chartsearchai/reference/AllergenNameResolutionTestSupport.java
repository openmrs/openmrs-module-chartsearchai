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
 * The fixtures {@link AllergenNameResolutionTest} shares with {@code AllergenNameResolutionChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class AllergenNameResolutionTestSupport {

	/** Warfarin, aspirin, clarithromycin, simvastatin and four nested-name pairs — see the fixture's
	 *  own {@code metadata.note}. Shared with {@link RuleTokenAliasOrderMatchingTest}, which pins the
	 *  order-name half of the same asymmetry. */
	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_ALIAS_DRUG_NAMES;

	protected DrugSafetyValidator validator() throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.ddiFixtureEntries(FIXTURE)));
	}
}
