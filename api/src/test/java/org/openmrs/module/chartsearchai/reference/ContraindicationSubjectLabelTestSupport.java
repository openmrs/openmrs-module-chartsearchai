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
 * The fixtures {@link ContraindicationSubjectLabelTest} shares with {@code ContraindicationSubjectLabelChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class ContraindicationSubjectLabelTestSupport {

	/** Verbatim KB rows, in KB order: the two {@code chloroprocaine} rows the KB files
	 *  route-qualified-first, {@code Lorazepam} as the interaction partner (its rule sits on the
	 *  unqualified row only) and {@code Procaine} and {@code Tetracaine} as two class-related
	 *  allergens. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-contraindication-subject-label.json";

	/** A question that resolves no reference drug and is not an interaction screen, so the only arm that
	 *  can chip is the order-driven one ({@code addActiveOrderContraindications}). */
	protected static final String NO_DRUG_QUESTION = "What are her current medications?";

	protected static final String QUESTION = "Is it safe to give chloroprocaine?";

	protected static DrugSafetyValidator fixtureValidator() throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE));
	}
}
