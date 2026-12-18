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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.ScheduledOrderInteractionContextTestSupport;

/**
 * chartsearchai's reading cases of {@code ScheduledOrderInteractionContextTest}: each runs one of its tests as that
 * test runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ScheduledOrderInteractionContextChartTest extends ScheduledOrderInteractionContextTestSupport {

	/**
	 * A copy of {@code ScheduledOrderInteractionContextTest.chips} for this class's reading cases (ADR Decision 844).
	 */
	private List<SafetyWarning> chips(String question) {
		return validator.validate("", KeptRequests.keep(reading(question)), patient);
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.theScreenStatesThePairButNeverCallsTheScheduledOrderAMedicationSheIsTaking}
	 * (ADR Decision 844).
	 */
	@Test
	public void theScreenStatesThePairButNeverCallsTheScheduledOrderAMedicationSheIsTaking() {
		chips("Are there any drug interactions among her current medications?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aQuestionAboutHerScheduledDrugDoesNotCallItOneSheIsTaking}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionAboutHerScheduledDrugDoesNotCallItOneSheIsTaking() {
		chips("Can I give her rifampicin?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aCoMedicationAStartedOrderAlsoCarriesIsStillAnActiveOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCoMedicationAStartedOrderAlsoCarriesIsStillAnActiveOrder() {
		executeDataSet("ScheduledStavudineOrderTestData.xml");
		executeDataSet("StartedStavudineOrderTestData.xml");
		DrugReferenceTestSupport.mapConceptToAtc(9555, "J05AF04");
		chips("Can I give her lamivudine?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aScreenedPairOfAStartedAndAScheduledOrderIsStatedFromTheStartedSide}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenedPairOfAStartedAndAScheduledOrderIsStatedFromTheStartedSide() {
		executeDataSet("StartedAmlodipineOrderTestData.xml");
		chips("Are there any drug interactions among her current medications?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aScreenedPairOfTwoScheduledOrdersNamesBothAsScheduledAndStaysAboutHerMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenedPairOfTwoScheduledOrdersNamesBothAsScheduledAndStaysAboutHerMedication() {
		executeDataSet("ScheduledAmlodipineOrderTestData.xml");
		chips("Are there any drug interactions among her current medications?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aContraindicationAboutHerScheduledOrderSaysItHasNotStartedWithItsDate}
	 * (ADR Decision 844).
	 */
	@Test
	public void aContraindicationAboutHerScheduledOrderSaysItHasNotStartedWithItsDate() {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Rifampicin");
		for (String question : new String[] { "Are there any drug interactions among her current medications?",
				"Her current medications are nevirapine and rifampicin. Any interactions?" }) {
			chips(question);
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).coversHerActiveOrders());
		assertTrue(KeptRequests.made(0).namedDrugsListedAsHers().isEmpty());
		assertFalse(KeptRequests.made(0).proposesTheNamedDrugs());
		assertTrue(KeptRequests.made(1).namedDrugsListedAsHers().isEmpty());
		assertFalse(KeptRequests.made(1).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aQuestionListingHerScheduledDrugAsCurrentKeepsItsReferentAndStatesItsDate}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionListingHerScheduledDrugAsCurrentKeepsItsReferentAndStatesItsDate() {
		for (String question : new String[] { "Her current medications are nevirapine and rifampicin. Any interactions?",
				"She is on nevirapine and rifampicin. Can I give her amlodipine?" }) {
			chips(question);
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).namedDrugsListedAsHers().isEmpty());
		assertFalse(KeptRequests.made(0).proposesTheNamedDrugs());
		assertEquals(Arrays.asList("Nevirapine", "Rifampicin"), KeptRequests.namesOf(KeptRequests.made(1).namedDrugsListedAsHers()));
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aListingQuestionProposingHerScheduledDrugStatesTheProposal}
	 * (ADR Decision 844).
	 */
	@Test
	public void aListingQuestionProposingHerScheduledDrugStatesTheProposal() {
		chips("She is on nevirapine. Can I give her rifampicin?");

		KeptRequests.assertMade(1);
		assertEquals(Arrays.asList("Nevirapine"), KeptRequests.namesOf(KeptRequests.made(0).namedDrugsListedAsHers()));
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aDuplicateTherapyFindingNamesHerScheduledOrderAsScheduledWithItsDate}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDuplicateTherapyFindingNamesHerScheduledOrderAsScheduledWithItsDate() {
		executeDataSet("StartedRifampicinOrderTestData.xml");

		for (String question : new String[] { "Are there any drug interactions among her current medications?",
				"Can I give her amlodipine?" }) {
			chips(question);
		}
		chips("Can I give her rifampicin?");

		KeptRequests.assertMade(3);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code ScheduledOrderInteractionContextTest.aDuplicateTherapyFindingAboutTwoScheduledOrdersCallsNeitherActiveNorAlreadyHers}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDuplicateTherapyFindingAboutTwoScheduledOrdersCallsNeitherActiveNorAlreadyHers() {
		executeDataSet("ScheduledRifampicinOrderTestData.xml");

		for (String question : new String[] { "Are there any drug interactions among her current medications?",
				"Can I give her rifampicin?" }) {
			chips(question);
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
