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

import java.util.List;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyScreeningPhrasingCorpusTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code DrugSafetyScreeningPhrasingCorpusTest}: each runs one of its tests as that
 * test runs, and asserts what the reader answered its passes (ADR Decision 844).
 *
 * <p>They are chartsearchai's half of the corpus: which of its phrasings the reader reads as asking for a reading of
 * her orders against each other, the screen, and which it does not. The corpus itself pins what the check does with
 * each.
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyScreeningPhrasingCorpusChartTest extends DrugSafetyScreeningPhrasingCorpusTestSupport {

	/**
	 * A copy of {@code DrugSafetyScreeningPhrasingCorpusTest.screen} for this class's reading cases (ADR Decision 844).
	 */
	private static List<SafetyWarning> screen(String question) {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService())
				.validate("", KeptRequests.keep(reading(question)), interactingPairContext());
	}

	/**
	 * The reading case of {@code DrugSafetyScreeningPhrasingCorpusTest.aQuestionAskingForAReadingOfTheDrugsIsScreened}
	 * (ADR Decision 844).
	 */
	@ParameterizedTest(name = "screens: {0}")
	@MethodSource("asksForAReading")
	public void aQuestionAskingForAReadingOfTheDrugsIsScreened(String question) {
		screen(question);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyScreeningPhrasingCorpusTest.aQuestionNamingTheDrugsAnotherWayIsNotScreenedYet}
	 * (ADR Decision 844).
	 */
	@ParameterizedTest(name = "GAP, screens nothing today: {0}")
	@MethodSource("knownToBeMissed")
	public void aQuestionNamingTheDrugsAnotherWayIsNotScreenedYet(String question) {
		screen(question);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyScreeningPhrasingCorpusTest.aQuestionAskingForSomethingElseScreensNothing}
	 * (ADR Decision 844).
	 */
	@ParameterizedTest(name = "screens nothing: {0}")
	@MethodSource("asksForNoReading")
	public void aQuestionAskingForSomethingElseScreensNothing(String question) {
		screen(question);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
