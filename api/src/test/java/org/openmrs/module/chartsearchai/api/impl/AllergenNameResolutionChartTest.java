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

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.AllergenNameResolutionTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code AllergenNameResolutionTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class AllergenNameResolutionChartTest extends AllergenNameResolutionTestSupport {

	/**
	 * The reading case of
	 * {@code AllergenNameResolutionTest.theLocalizedNameIsCheckedAgainstTheChartWithNoDrugInTheQuestion}
	 * (ADR Decision 844).
	 */
	@Test
	public void theLocalizedNameIsCheckedAgainstTheChartWithNoDrugInTheQuestion() throws IOException {
		validator().validate("Her current medications are listed above.",
				KeptRequests.keep(reading("What are her active medications?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Clarithromycine Co 500mg"), null,
						DrugReferenceTestSupport.set("Clarithromycine"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).coversHerActiveOrders());
	}

	/**
	 * The reading case of {@code AllergenNameResolutionTest.proseMatchingIsNotWidenedWithTheAllergenSide}
	 * (ADR Decision 844).
	 */
	@Test
	public void proseMatchingIsNotWidenedWithTheAllergenSide() throws IOException {
		DrugSafetyValidator validator = validator();
		PatientClinicalContext onOrder = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Clarithromycine Co 500mg"), null, null, null);

		validator.validate("", KeptRequests.keep(reading("Is simvastatin safe with her medication?")),
				onOrder);

		validator.validate("",
				KeptRequests.keep(reading("La simvastatine est-elle sans danger avec ses medicaments?")), onOrder);

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
	}
}
