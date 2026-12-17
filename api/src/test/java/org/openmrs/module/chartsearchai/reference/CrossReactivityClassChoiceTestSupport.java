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
 * The fixtures {@link CrossReactivityClassChoiceTest} shares with {@code CrossReactivityClassChoiceChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class CrossReactivityClassChoiceTestSupport {

	/** Rows copied from the shipped 19 MB KB with brand_names omitted, in KB order — the corticosteroid family
	 *  whose route codes outnumber its systemic one, a topical-only azole pair, the psoralens, and the
	 *  three pairs whose locally-applied class is not one of the anatomical main groups. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-shared-class-choice.json";

	/** The same azole pair, with the ALLERGEN's {@code atc} array written descending — the one
	 *  deviation from that file, because every KB array is ascending and the scan order is otherwise
	 *  unobservable. */
	protected static final String DESCENDING_FIXTURE =
			"chartsearchai-test/ddi-shared-class-descending-atc.json";

	protected static DrugSafetyValidator fixtureValidator(String fixture) throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(fixture));
	}
}
