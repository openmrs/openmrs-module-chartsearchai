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

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.UnmappedOrderAdministrationSiteTestSupport;

/**
 * chartsearchai's reading cases of {@code UnmappedOrderAdministrationSiteTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class UnmappedOrderAdministrationSiteChartTest extends UnmappedOrderAdministrationSiteTestSupport {

	/**
	 * A copy of {@code UnmappedOrderAdministrationSiteTest.chips} for this class's reading cases (ADR Decision 844).
	 */
	private static List<SafetyWarning> chips(String question, PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.validate("", KeptRequests.keep(reading(question)), context);
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderAdministrationSiteTest.anotherOrdersRouteDoesNotDecideThisSubstancesClassification}
	 * (ADR Decision 844).
	 */
	@Test
	public void anotherOrdersRouteDoesNotDecideThisSubstancesClassification() throws IOException {
		Set<String> creamNames = DrugReferenceTestSupport.set(CREAM);
		Set<String> otherNames = DrugReferenceTestSupport.set("Omeprazole 20mg capsule");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set(CREAM, "Omeprazole 20mg capsule"), null, null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-234-cream", CREAM, creamNames, null,
								DrugReferenceTestSupport.set(CUTANEOUS)),
						DrugReferenceTestSupport.activeOrder("order-234-other",
								"Omeprazole 20mg capsule", otherNames, null,
								DrugReferenceTestSupport.set("Oral administration"))));

		chips(DEXAMETHASONE_QUESTION, context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderAdministrationSiteTest.aSecondPresentationOfOneSubstanceIsNotSilencedByTheFirstInListOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSecondPresentationOfOneSubstanceIsNotSilencedByTheFirstInListOrder() throws IOException {
		chips(DEXAMETHASONE_QUESTION,
				twoPresentations(true));

		chips(DEXAMETHASONE_QUESTION,
				twoPresentations(false));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderAdministrationSiteTest.aPresentationTheModuleCannotPlaceDeclinesForTheWholeSubstance}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPresentationTheModuleCannotPlaceDeclinesForTheWholeSubstance() throws IOException {
		for (Set<String> tabletTerms : Arrays.asList(DrugReferenceTestSupport.set("Tablet"),
				Collections.<String> emptySet())) {
			Set<String> creamNames = DrugReferenceTestSupport.set(CREAM);
			Set<String> tabletNames = DrugReferenceTestSupport.set("Hydrocortisone 20mg tablet");
			PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
					DrugReferenceTestSupport.set(CREAM, "Hydrocortisone 20mg tablet"), null, null, null,
					Arrays.asList(
							DrugReferenceTestSupport.activeOrder("order-234-cream", CREAM, creamNames,
									null, DrugReferenceTestSupport.set(CUTANEOUS)),
							DrugReferenceTestSupport.activeOrder("order-234-tablet",
									"Hydrocortisone 20mg tablet", tabletNames, null, tabletTerms)));

			chips(DEXAMETHASONE_QUESTION, context);
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderAdministrationSiteTest.aPresentationAtASiteTheDatasetDoesNotFileDeclinesForTheWholeSubstanceToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPresentationAtASiteTheDatasetDoesNotFileDeclinesForTheWholeSubstanceToo() throws IOException {

		Set<String> nasalNames = DrugReferenceTestSupport.set("Hydrocortisone nasal preparation");
		Set<String> creamNames = DrugReferenceTestSupport.set(CREAM);
		PatientClinicalContext.ActiveDrugOrder nasal = DrugReferenceTestSupport.activeOrder(
				"order-234-nasal", "Hydrocortisone nasal preparation", nasalNames, null,
				DrugReferenceTestSupport.set("Nasal administration"));
		PatientClinicalContext.ActiveDrugOrder cream = DrugReferenceTestSupport.activeOrder(
				"order-234-cream", CREAM, creamNames, null, DrugReferenceTestSupport.set(CUTANEOUS));

		chips(DEXAMETHASONE_QUESTION,
				DrugReferenceTestSupport.ctx(60, null, nasalNames, null, null, null,
						Collections.singletonList(nasal)));

		chips(DEXAMETHASONE_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Hydrocortisone nasal preparation", CREAM),
						null, null, null, Arrays.asList(nasal, cream)));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code UnmappedOrderAdministrationSiteTest.twoPresentationsTheModuleCanBothPlaceNarrowToTheUnionOfTheirSites}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoPresentationsTheModuleCanBothPlaceNarrowToTheUnionOfTheirSites() throws IOException {

		chips(DEXAMETHASONE_QUESTION, creamAndEyePreparation(true));

		chips(DEXAMETHASONE_QUESTION, creamAndEyePreparation(false));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}
}
