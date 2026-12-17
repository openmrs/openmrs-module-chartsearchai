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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The screening phrasing corpus: many ways a clinician asks for a reading of the drugs a patient is
 * already on, each asked as its request states it (ADR Decision 845) and put to the real validator over
 * the real shipped knowledge base. It pins what the check does with each: a request asking for her
 * orders screened raises the Major pair among them, and one that does not raises nothing. As a request
 * naming a drug never asks for a screen, it also pins that the lookup names no drug in the words of those
 * that ask for one.
 *
 * <p><b>Why a corpus rather than more cases beside the ones that found the defect.</b> Measured live on
 * 2026-09-10 over sixteen DDI questions on eight patients: <em>"Should I stop any of the medications he
 * is on?"</em> screened nothing on a patient whose <em>"Are any of his current medications
 * interacting?"</em> reported a <b>Major</b> pair, as those words were not read as asking for a screen.
 * Which words ask for one is a question about NATURAL LANGUAGE, and a vocabulary is never finished, so a
 * phrasing found in the wild is added to these lists, as the request it should make.
 *
 * <p><b>Both directions are load-bearing and neither list may be grown alone.</b> The positives say
 * a request for the screen, in the words clinicians actually use, is screened; the negatives say it is
 * still tied to what was asked, which is the constraint {@code DrugSafetyValidator.SubjectMatter}'s
 * rules put on this whole area — a screen on every medication-domain question is issue #143's
 * over-reach, and an ENUMERATION request is the shape that separates the two.
 *
 * <p>This is not a duplicate of {@code DrugSafetyInteractionScreeningTest}, which pins the ARM's
 * behaviour — capping, pair keying, standing down from the drug-in-play arm. This class pins the
 * check's answer to each of the corpus's questions, and deliberately holds one chart fixed so a failure
 * is never about the data.
 */
public class DrugSafetyScreeningPhrasingCorpusTest extends DrugSafetyScreeningPhrasingCorpusTestSupport {

	/** The pre-ANSWER production shape, exactly as {@code DrugReferenceInjector.preAnswerFindings}
	 *  calls the validator: the empty answer means only the question can put a drug in play. */
	private static List<SafetyWarning> screen(String question) {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService())
				.validate("", requestFor(question), interactingPairContext());
	}

	@ParameterizedTest(name = "screens: {0}")
	@MethodSource("asksForAReading")
	public void aQuestionAskingForAReadingOfTheDrugsIsScreened(String question) {
		List<SafetyWarning> warnings = screen(question);

		assertTrue(DrugReferenceTestSupport.detailContains(warnings, SafetyWarning.TYPE_INTERACTION,
				"Simvastatin", "clarithromycin", "Major"),
				"this question asks for a reading of the drugs the patient is on, and its request asks "
				+ "for her orders screened, so the real Major pair among her own active orders must be "
				+ "raised. Was: " + warnings);
	}

	@ParameterizedTest(name = "GAP, screens nothing today: {0}")
	@MethodSource("knownToBeMissed")
	public void aQuestionNamingTheDrugsAnotherWayIsNotScreenedYet(String question) {
		List<SafetyWarning> warnings = screen(question);

		assertTrue(warnings.isEmpty(),
				"This question asks for a reading of the drugs the patient is on, and its request, as the "
				+ "corpus states it, asks for no screen: the defect this list records, which this case "
				+ "characterizes. RED here is not that defect fixed but the check raising a chip for a "
				+ "request that asks for no screen. Was: " + warnings);
	}

	@ParameterizedTest(name = "screens nothing: {0}")
	@MethodSource("asksForNoReading")
	public void aQuestionAskingForSomethingElseScreensNothing(String question) {
		List<SafetyWarning> warnings = screen(question);

		assertTrue(warnings.isEmpty(),
				"this question asks to be told what she is on, or is not about medications at all, "
				+ "so the chips must stay tied to what was asked and nothing may be screened. A red "
				+ "case here is issue #143's over-reach returning. Was: " + warnings);
	}
}
