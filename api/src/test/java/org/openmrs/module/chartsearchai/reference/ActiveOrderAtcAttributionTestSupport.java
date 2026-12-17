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
 * The fixtures {@link ActiveOrderAtcAttributionTest} shares with {@code ActiveOrderAtcAttributionChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class ActiveOrderAtcAttributionTestSupport {

	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/** Simvastatin's code in the DDInter excerpt; Clarithromycin's is the partner code its rule names. */
	protected static final String SIMVASTATIN_ATC = "C10AA01";

	protected static final String CLARITHROMYCIN_ATC = "J01FA09";

	/** A name no alias in the dataset matches, so name attribution cannot identify the subject — the
	 *  first of the three conditions that must coincide to reach this defect. */
	protected static final String UNRECOGNISED_ORDER = "Zolvimix 20mg";
}
