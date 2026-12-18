/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.impl;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.ActiveOrderAtcAttributionTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code ActiveOrderAtcAttributionTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ActiveOrderAtcAttributionChartTest extends ActiveOrderAtcAttributionTestSupport {

	/** A copy of {@code ActiveOrderAtcAttributionTest.screen} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> screen(PatientClinicalContext context) {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService())
				.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)), context);
	}

	/**
	 * The reading case of {@code ActiveOrderAtcAttributionTest.aSecondOrderCarryingOneOfThoseCodesStillMakesItAPair}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSecondOrderCarryingOneOfThoseCodesStillMakesItAPair() {
		screen(DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(UNRECOGNISED_ORDER, "Klarizom 500mg"),
				DrugReferenceTestSupport.set(SIMVASTATIN_ATC, CLARITHROMYCIN_ATC), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-1", UNRECOGNISED_ORDER,
								DrugReferenceTestSupport.set(UNRECOGNISED_ORDER),
								DrugReferenceTestSupport.set(SIMVASTATIN_ATC, CLARITHROMYCIN_ATC)),
						DrugReferenceTestSupport.activeOrder("order-2", "Klarizom 500mg",
								DrugReferenceTestSupport.set("Klarizom 500mg"),
								DrugReferenceTestSupport.set(CLARITHROMYCIN_ATC)))));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code ActiveOrderAtcAttributionTest.aCoFormulationOrderCarryingOnlyONEConstituentsCodeIsStillOneOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCoFormulationOrderCarryingOnlyONEConstituentsCodeIsStillOneOrder() {
		screen(DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Aspirin and omeprazole 325/40mg"),
				DrugReferenceTestSupport.set("N02BA01", "A02BC05"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1",
						"Aspirin and omeprazole 325/40mg",
						DrugReferenceTestSupport.set("Aspirin and omeprazole 325/40mg"),
						DrugReferenceTestSupport.set("N02BA01")))));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code ActiveOrderAtcAttributionTest.anOrderWithNoAttributedCodesStillCannotReportItsOwnConstituents}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderWithNoAttributedCodesStillCannotReportItsOwnConstituents() {
		screen(DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Aspirin and omeprazole 325/40mg"),
				DrugReferenceTestSupport.set("A02BC05"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-1",
						"Aspirin and omeprazole 325/40mg"))));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
