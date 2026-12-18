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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.BridgedConceptOrderResolutionTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code BridgedConceptOrderResolutionTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class BridgedConceptOrderResolutionChartTest extends BridgedConceptOrderResolutionTestSupport {

	/**
	 * The reading case of
	 * {@code BridgedConceptOrderResolutionTest.theScreeningArmWithholdsTheBridgedOrderFromWitnessingItsOwnPair}
	 * (ADR Decision 844).
	 */
	@Test
	public void theScreeningArmWithholdsTheBridgedOrderFromWitnessingItsOwnPair() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext chart = chart(cotrimoxazoleOrder(), lamivudineOrder());

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Do any of her medications interact?")), service.withReferenceNames(chart));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code BridgedConceptOrderResolutionTest.aConceptBridgedToSeveralSubstancesNamesNoPrescriptionInTheFinding}
	 * (ADR Decision 844).
	 */
	@Test
	public void aConceptBridgedToSeveralSubstancesNamesNoPrescriptionInTheFinding() throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_BRIDGED_CONCEPT_TWO_SUBSTANCES);
		PatientClinicalContext chart = chart(inexiumOrder(null), clopidogrelOrder());

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give this patient omeprazole?")), service.withReferenceNames(chart));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code BridgedConceptOrderResolutionTest.aCombinationPrescriptionItsBridgeNameNamesIsStillAttributed}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCombinationPrescriptionItsBridgeNameNamesIsStillAttributed() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext chart = chart(kivexaOrder(), trimethoprimOrder());

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Do any of her medications interact?")), service.withReferenceNames(chart));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code BridgedConceptOrderResolutionTest.theSubstanceTheBridgesOwnNameNamesIsAttributedThoughItsSiblingIsNot}
	 * (ADR Decision 844).
	 */
	@Test
	public void theSubstanceTheBridgesOwnNameNamesIsAttributedThoughItsSiblingIsNot() throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport
				.ddiFixtureService(DrugReferenceTestSupport.DDI_BRIDGED_CONCEPT_TWO_SUBSTANCES);
		PatientClinicalContext chart = chart(inexiumOrder(null), clopidogrelOrder());

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give this patient esomeprazole?")), service.withReferenceNames(chart));

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give this patient omeprazole?")), service.withReferenceNames(chart));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code BridgedConceptOrderResolutionTest.theBridgedClauseIsAskedOfTheSubstanceAndNotOfTheDatasetsRowOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void theBridgedClauseIsAskedOfTheSubstanceAndNotOfTheDatasetsRowOrder() throws Exception {
		List<DrugReference> entries = DrugReferenceTestSupport
				.ddiFixtureEntries(DrugReferenceTestSupport.DDI_BRIDGED_CONCEPT_TWO_SUBSTANCES);

		List<DrugReference> esomeprazoleFirst = Arrays.asList(
			DrugReferenceTestSupport.row(entries, "Esomeprazole"),
			DrugReferenceTestSupport.row(entries, "Omeprazole"),
			DrugReferenceTestSupport.row(entries, "Clopidogrel"));

		for (List<DrugReference> rows : Arrays.asList(entries, esomeprazoleFirst)) {
			DrugReferenceService service = DrugReferenceTestSupport.serviceWith(rows);
			PatientClinicalContext chart = chart(inexiumOrder(null), clopidogrelOrder());

			DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading("Can I give this patient clopidogrel?")),
				service.withReferenceNames(chart));

			DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("Do any of her medications interact?")), service.withReferenceNames(chart));

			DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("Can I give this patient esomeprazole?")), service.withReferenceNames(chart));

			DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("Can I give this patient omeprazole?")), service.withReferenceNames(chart));
		}

		KeptRequests.assertMade(8);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
		assertFalse(KeptRequests.made(4).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(5).screensHerOrdersAgainstEachOther());
	}
}
