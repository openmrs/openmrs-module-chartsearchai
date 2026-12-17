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
 * The constant and helper {@link DrugSafetyInteractionScreeningTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class DrugSafetyInteractionScreeningTestSupport {

	/** The canonical screening question from the issue, verbatim. */
	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/** Two mutually interacting active orders: Simvastatin x Clarithromycin is Major in the real
	 *  DDInter excerpt, and the two share no ATC subgroup, so the rule arm is the only thing
	 *  that can produce a warning here. */
	protected static PatientClinicalContext interactingPairContext() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Simvastatin", "Clarithromycin"),
				DrugReferenceTestSupport.set("C10AA01", "J01FA09"), null, null);
	}

	protected static DrugSafetyValidator ddinterValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
	}

	protected static DrugSafetyValidator curatedValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	/** Validator over the substring-shape fixture, parsed by the real {@link DdiDrugReferenceSource}. */
	protected static DrugSafetyValidator selfWitnessValidator() throws Exception {
		return fixtureValidator("ddi-screening-self-witness.json");
	}

	/** Validator over a test-classpath DDInter-shaped fixture, parsed by the real
	 *  {@link DdiDrugReferenceSource} through the shared loader — no hand-built entries anywhere. */
	protected static DrugSafetyValidator fixtureValidator(String fixture) throws Exception {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.ddiFixtureEntries("chartsearchai-test/" + fixture)));
	}

	/**
	 * Verbatim KB slice in which the two arms name one substance DIFFERENTLY — see the fixture's own
	 * {@code metadata.note} for the three properties the shape needs at once.
	 */
	protected static final String CROSS_ARM_FIXTURE = "chartsearchai-test/ddi-crossarm-canonical-duplicate.json";
}
