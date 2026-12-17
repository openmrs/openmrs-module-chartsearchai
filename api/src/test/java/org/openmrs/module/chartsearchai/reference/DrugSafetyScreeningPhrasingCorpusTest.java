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
import static org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest.reading;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The screening trigger's phrasing corpus: many ways a clinician asks for a reading of the drugs a
 * patient is already on, each put to the real validator over the real shipped knowledge base.
 *
 * <p><b>Why a corpus rather than more cases beside the ones that found the defect.</b> The gap this
 * exists to close is not a bug in a line of code — it is that
 * {@code QueryScopeRouter.isInteractionScreening} answers a question about NATURAL LANGUAGE, and a
 * vocabulary is never finished. Measured live on 2026-09-10 over sixteen DDI questions on eight
 * patients: <em>"Should I stop any of the medications he is on?"</em> screened nothing on a patient
 * whose <em>"Are any of his current medications interacting?"</em> reported a <b>Major</b> pair.
 * Fixing that one phrasing fixes one phrasing. What stops the next one reaching a clinician first is
 * this list — a miss is added HERE, as a red case, and the trigger is widened until it passes.
 *
 * <p><b>Both directions are load-bearing and neither list may be grown alone.</b> The positives say
 * the screen is reachable by the words clinicians actually use; the negatives say it is still tied
 * to what was asked, which is the constraint {@code DrugSafetyValidator.SubjectMatter}'s rules put
 * on this whole area — a screen on every medication-domain question is issue #143's over-reach, and
 * an ENUMERATION request is the shape that separates the two. Widening the trigger to pass a new
 * positive is only correct while every negative stays green.
 *
 * <p>This is not a duplicate of {@code DrugSafetyInteractionScreeningTest}, which pins the ARM's
 * behaviour — capping, pair keying, standing down from the drug-in-play arm. This class pins only
 * which QUESTIONS reach it, and deliberately holds one chart fixed so a failure is never about the
 * data.
 */
public class DrugSafetyScreeningPhrasingCorpusTest extends DrugSafetyScreeningPhrasingCorpusTestSupport {

	/** The pre-ANSWER production shape, exactly as {@code DrugReferenceInjector.preAnswerFindings}
	 *  calls the validator: the empty answer means only the question can put a drug in play. */
	private static List<SafetyWarning> screen(String question) {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService())
				.validate("", reading(question), interactingPairContext());
	}

	@ParameterizedTest(name = "screens: {0}")
	@MethodSource("asksForAReading")
	public void aQuestionAskingForAReadingOfTheDrugsIsScreened(String question) {
		List<SafetyWarning> warnings = screen(question);

		assertTrue(DrugReferenceTestSupport.detailContains(warnings, SafetyWarning.TYPE_INTERACTION,
				"Simvastatin", "clarithromycin", "Major"),
				"this question asks for a reading of the drugs the patient is on, so the real Major "
				+ "pair among her own active orders must be raised. A red case here is a phrasing "
				+ "the trigger does not recognise — widen it, and keep every asksForNoReading case "
				+ "green while you do. Was: " + warnings);
	}

	@ParameterizedTest(name = "GAP, screens nothing today: {0}")
	@MethodSource("knownToBeMissed")
	public void aQuestionNamingTheDrugsAnotherWayIsNotScreenedYet(String question) {
		List<SafetyWarning> warnings = screen(question);

		assertTrue(warnings.isEmpty(),
				"THIS IS A CHARACTERISATION OF A DEFECT, NOT A REQUIREMENT. This question asks for a "
				+ "reading of the drugs the patient is on and the module does not give one, because it "
				+ "names them by something other than the six words MEDICATIONS_CUES matches. If this "
				+ "case has gone RED, the vocabulary was widened and that is the fix landing — move "
				+ "this string into asksForAReading and prove asksForNoReading is still green in the "
				+ "same change. Was: " + warnings);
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
