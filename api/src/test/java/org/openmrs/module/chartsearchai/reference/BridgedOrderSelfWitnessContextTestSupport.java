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

import java.util.Arrays;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The fixtures {@link BridgedOrderSelfWitnessContextTest} shares with {@code BridgedOrderSelfWitnessContextChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class BridgedOrderSelfWitnessContextTestSupport extends BaseModuleContextSensitiveTest {

	/** The uuid the shipped bridge records for CIEL 103166, {@code Abacavir / lamivudine} — filed on
	 *  Abacavir AND Lamivudine, and the fixture carries the KB's own {@code Unknown} rule between
	 *  them. */
	protected static final String ABACAVIR_LAMIVUDINE_CONCEPT = "103166AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/** How a francophone dictionary spells that combination — a string the fixture carries in no field
	 *  of any entry, so the concept key is provably the only thing that can reach either substance. */
	protected static final String KIVEXA_ORDER = "Kivexa 600/300";

	protected DrugReferenceService service;

	@BeforeEach
	public void loadTheFixtureAndLowerTheFloor() throws Exception {
		// Unknown is what DDInter rates two constituents of one tablet against each other, so nothing
		// below this floor can show either suppression at all.
		Context.getAdministrationService().setGlobalProperty(
			DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "unknown");
		service = DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_COMBINATION_ALLERGEN);
	}

	protected static PatientClinicalContext.ActiveDrugOrder kivexaOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-kivexa", KIVEXA_ORDER,
			DrugReferenceTestSupport.set(KIVEXA_ORDER), null, null, ABACAVIR_LAMIVUDINE_CONCEPT);
	}

	protected static PatientClinicalContext.ActiveDrugOrder lamivudineOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-lamivudine", "Lamivudine 150mg",
			DrugReferenceTestSupport.set("Lamivudine 150mg", "lamivudine"), null, null, null);
	}

	protected static PatientClinicalContext chart(PatientClinicalContext.ActiveDrugOrder... orders) {
		Set<String> names = DrugReferenceTestSupport.set();
		Set<String> codes = DrugReferenceTestSupport.set();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
			codes.addAll(order.getAtcCodes());
		}
		return DrugReferenceTestSupport.ctx(38, null, names, codes, null, null, Arrays.asList(orders));
	}
}
