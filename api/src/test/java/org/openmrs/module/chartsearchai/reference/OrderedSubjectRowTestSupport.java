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
 * The fixtures {@link OrderedSubjectRowTest} shares with {@code OrderedSubjectRowChartTest}, chartsearchai's reading
 * cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class OrderedSubjectRowTestSupport {

	/** The canonical screening question, verbatim from issue #113 — it must name no drug. */
	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/** The order name the demo dictionary's concept 4259 carries, verbatim — no strength suffix, which
	 *  is what {@link PatientClinicalContextBuilder} attaches for an order with no drug row. */
	protected static final String BOTULINUM_A_ORDER = "Botulinum toxin type A";

	protected static PatientClinicalContext bothSerotypes() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(BOTULINUM_A_ORDER, "Botulinum Toxin Type B"),
				null, null, null);
	}

	protected static DrugReferenceService service() throws Exception {
		return DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_SUBSTANCE_IDENTITY);
	}

	/** The order name the CIEL-aliased second row of the COVID substance carries as its own display
	 *  name, verbatim from the shipped KB — the trap the fold cannot reach after issue #250. */
	protected static final String COVID_ORDER = "Pfizer-BioNTech Covid-19 Vaccine";

	/** The typhoid concept's own CIEL name, verbatim — the second order's name, and what makes the pair
	 *  reachable at all: the COVID rows' rule token IS this string, while neither row's rule carries an
	 *  ATC code, so a context naming that order any other way leaves the arm with no partner to match. */
	protected static final String TYPHOID_ORDER = "Salmonella typhi Ty21a live antigen";
}
