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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;

/**
 * chartsearchai's reading cases of {@code BelowFloorOrderInteractionsTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class BelowFloorOrderInteractionsChartTest {

	/** A copy of {@code BelowFloorOrderInteractionsTest.stated} for this class's reading cases (ADR Decision 844). */
	private static PairChipExtent stated(DrugReferenceService service, String question, String... orders) {
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading(question)),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(orders), null, null, null),
				null, null, sink);

		return sink.stated();
	}

	/**
	 * The reading case of {@code BelowFloorOrderInteractionsTest.theReportedQuestionStatesHerFourUnratedPairs}
	 * (ADR Decision 844).
	 */
	@Test
	public void theReportedQuestionStatesHerFourUnratedPairs() {
		stated(DrugReferenceTestSupport.serviceWith(DrugReferenceTestSupport.shippedEntries()),
				"Is it safe to start her on clarithromycin?", "Lidocaine", "Metoclopramide", "Neomycin", "Tiotropium");

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code BelowFloorOrderInteractionsTest.aPartnerWhoseRuleClearsTheFloorIsAChipAndNotBelowIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerWhoseRuleClearsTheFloorIsAChipAndNotBelowIt() {
		stated(DrugReferenceTestSupport.ddinterService(), "is it safe to give metformin?",
				"Warfarin", "Fluconazole");

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code BelowFloorOrderInteractionsTest.aPartnerAnAboveFloorRuleChipsIsNotAlsoStatedBelowIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerAnAboveFloorRuleChipsIsNotAlsoStatedBelowIt() throws Exception {
		stated(DrugReferenceTestSupport.curatedFixtureService(
				"chartsearchai-test/drug-reference-partner-rated-and-unrated-rows.json"),
				"is it safe to give voriconazole?", "Warfarin", "Fluconazole");

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code BelowFloorOrderInteractionsTest.anExtentTheDrugInPlayArmDidNotStateCarriesNoSuchStatement}
	 * (ADR Decision 844).
	 */
	@Test
	public void anExtentTheDrugInPlayArmDidNotStateCarriesNoSuchStatement() {
		stated(DrugReferenceTestSupport.ddinterService(),
				"can I give warfarin and ibuprofen together?", "Fluconazole");

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
