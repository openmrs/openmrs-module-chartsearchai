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

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The constants, fields, helpers and lifecycle {@link NamelessActiveOrderPartnerTest} shares with the other
 * tests that extend this class, each declared once.
 */
public abstract class NamelessActiveOrderPartnerTestSupport extends BaseModuleContextSensitiveTest {

	/** Concept 88 (ASPIRIN) — the concept behind patient 7's single active drug order, order 111. */
	private static final int ORDERED_CONCEPT = 88;

	/** Patient 7's single active drug order, whose drug is "ASPIRIN" and whose concept is
	 *  {@link #ORDERED_CONCEPT}. */
	private static final int ORDER = 111;

	/** Two codes in ONE ATC subgroup, neither carried by the curated seed, so both are unnameable and
	 *  both share subgroup {@code M01AE} with the seed's ibuprofen entry ({@code M01AE01}). */
	protected static final String NAPROXEN_ATC = "M01AE02";

	protected static final String KETOPROFEN_ATC = "M01AE04";

	protected DrugSafetyValidator validator;

	protected Patient patient;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
		patient = Context.getPatientService().getPatient(7);
	}

	protected void mapOrderedConceptToAtc(String... codes) {
		DrugReferenceTestSupport.mapConceptToAtc(ORDERED_CONCEPT, codes);
	}

	/**
	 * Makes order 111 unnameable, through the shared helper. Why all three name sources must be
	 * cleared rather than only the concept's names, and why it has to be done by SQL after the ATC
	 * mapping, is {@link DrugReferenceTestSupport#makeOrderNameless}'s own javadoc — one home, since
	 * issue #294's grounding measurement builds the same arrangement from another package.
	 */
	protected void makeTheOrderNameless() {
		DrugReferenceTestSupport.makeOrderNameless(ORDER, ORDERED_CONCEPT);
	}

	/** Aspirin's {@code N02BA01} — covered by the bundled DDInter sample — beside an uncovered code in
	 *  the same subgroup, which is the partly-covered shape. Both fall under the curated NSAID group's
	 *  {@code N02BA} prefix, and the subject ibuprofen under its {@code M01AE}. */
	protected static final String ASPIRIN_ATC = "N02BA01";

	protected static final String UNCOVERED_NSAID_ATC = "N02BA99";

	protected static final String QUESTION = "Can I give ibuprofen?";
}
