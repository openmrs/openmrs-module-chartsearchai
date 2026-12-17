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
 * The fixtures {@link DuplicateInteractionChipTest} shares with {@code DuplicateInteractionChipChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class DuplicateInteractionChipTestSupport {

	protected static final String FOLD_FIXTURE = "chartsearchai-test/drug-reference-crossarm-fold.json";

	/**
	 * A validator over {@link #FOLD_FIXTURE} WITH the real bundled cross-reactivity groups, which
	 * {@code setEntries} otherwise pins empty — ibuprofen and aspirin sit in different ATC branches,
	 * so the curated NSAID group is the only thing that class-links them.
	 */
	protected DrugSafetyValidator foldValidator() throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(FOLD_FIXTURE));
		service.setCrossReactivityGroups(DrugReferenceTestSupport.bundledGroups());
		return DrugReferenceTestSupport.validator(service);
	}
}
