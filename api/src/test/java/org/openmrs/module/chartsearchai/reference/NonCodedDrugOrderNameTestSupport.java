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
 * The constants, field, helpers and lifecycle {@link NonCodedDrugOrderNameTest} shares with the other tests that
 * extend this class, each declared once.
 */
public abstract class NonCodedDrugOrderNameTestSupport extends BaseModuleContextSensitiveTest {

	/** Concept 88 (ASPIRIN) — the concept behind patient 7's single active drug order, order 111. */
	protected static final int ORDERED_CONCEPT = 88;

	/** What a non-coded order's concept is named when it is the platform's own {@code drugOrder.drugOther}
	 *  placeholder: a generic label, and not the drug. Measured through the production accessor
	 *  {@code DrugReferenceService.findImpliedByDrugName} over the shipped 2283-row knowledge base
	 *  ({@code DrugReferenceTestSupport.shippedEntries()}), generic spellings of this shape — "Other",
	 *  "Other non-coded", "Drug other non coded", "Unknown drug", "Medication" among those tried — each
	 *  put NO reference entries in play. The name is inert, which is why keeping it beside the
	 *  clinician's text costs nothing; it is the ABSENCE of the drug's name that this issue is about. */
	protected static final String PLACEHOLDER_CONCEPT_NAME = "Other non-coded drug";

	protected static final String QUESTION = "Can I give ibuprofen?";

	protected Patient patient;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		patient = Context.getPatientService().getPatient(7);
	}

	/**
	 * Makes order 111 the shape a clinician's free-text prescription has: no coded {@code Drug}, and
	 * {@code drug_non_coded} carrying what they typed. The concept is untouched here — it is the second
	 * half of the arrangement and each case says which concept it wants.
	 */
	protected void recordTheOrderAsFreeText(String typed) {
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = '" + typed + "' where order_id = 111", false);
		Context.flushSession();
		Context.clearSession();
	}

	/**
	 * Renames the ordered concept's FULLY SPECIFIED name, which is what {@code Concept.getName()}
	 * yields here — concept 88 carries the FSN "ASPIRIN" and the synonym "ASA", and only the first is
	 * read by {@code addConceptName}. That pairing is this fixture's and is why the rename is enough
	 * to move what the builder reads; why the shared helper touches only the FSN row is stated where
	 * that helper lives.
	 */
	protected void nameTheConcept(String name) {
		DrugReferenceTestSupport.nameTheConcept(ORDERED_CONCEPT, name);
	}
}
