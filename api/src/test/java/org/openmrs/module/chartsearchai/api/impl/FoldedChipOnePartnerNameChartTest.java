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
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.FoldedChipOnePartnerNameTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code FoldedChipOnePartnerNameTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class FoldedChipOnePartnerNameChartTest extends FoldedChipOnePartnerNameTestSupport {

	/**
	 * The reading case of {@code FoldedChipOnePartnerNameTest.theOrdinaryFormulationCaseNamesTheOrderOnce}
	 * (ADR Decision 844).
	 */
	@Test
	public void theOrdinaryFormulationCaseNamesTheOrderOnce() {
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());

		validator.validate("", KeptRequests.keep(reading(QUESTION)),
			DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("aspirin 81mg"),
				DrugReferenceTestSupport.set("N02BA01"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code FoldedChipOnePartnerNameTest.aRuleTokenTheLaddersRowOutranksIsHandedToBothSentences}
	 * (ADR Decision 844).
	 */
	@Test
	public void aRuleTokenTheLaddersRowOutranksIsHandedToBothSentences() throws IOException {
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.serviceWith(
					DrugReferenceTestSupport.ddiFixtureEntries(OUTRANKED_TOKEN_FIXTURE)));

		validator.validate("", KeptRequests.keep(reading("Can she be given osilodrostat?")),
			DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("ketoconazole"),
				DrugReferenceTestSupport.set("H02CA03"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code FoldedChipOnePartnerNameTest.aBlankDisplayNeverDisplacesTheDatasetName}
	 * (ADR Decision 844).
	 */
	@Test
	public void aBlankDisplayNeverDisplacesTheDatasetName() {
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
		PatientClinicalContext.ActiveDrugOrder blankDisplay = new PatientClinicalContext.ActiveDrugOrder(
				"order-blank-display", "   ", DrugReferenceTestSupport.set("aspirin 81mg"),
				DrugReferenceTestSupport.set("N02BA01", "N02BA99"));

		validator.validate("", KeptRequests.keep(reading(QUESTION)),
			DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("aspirin 81mg"),
				DrugReferenceTestSupport.set("N02BA01", "N02BA99"), null, null,
				Arrays.asList(blankDisplay)));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
