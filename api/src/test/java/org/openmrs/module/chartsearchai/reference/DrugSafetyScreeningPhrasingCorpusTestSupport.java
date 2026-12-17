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

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.provider.Arguments;

/**
 * The fixtures {@link DrugSafetyScreeningPhrasingCorpusTest} shares with
 * {@code DrugSafetyScreeningPhrasingCorpusChartTest}, chartsearchai's reading cases of its tests, each declared once
 * (ADR Decision 844).
 */
public abstract class DrugSafetyScreeningPhrasingCorpusTestSupport {

	/**
	 * The chart every cell runs against: two active orders carrying a real Major DDInter pair, the
	 * same fixture {@code DrugSafetyInteractionScreeningTest} screens. Held constant on purpose —
	 * the corpus varies the QUESTION and nothing else, so a red case names a phrasing rather than a
	 * resolution.
	 */
	protected static PatientClinicalContext interactingPairContext() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Simvastatin", "Clarithromycin"),
				DrugReferenceTestSupport.set("C10AA01", "J01FA09"), null, null);
	}

	/**
	 * Questions that ask for a reading of the drugs the patient is on. Every one of these must reach
	 * the screening arm. A phrasing found in the wild that does not belongs here as a red case.
	 */
	protected static Stream<Arguments> asksForAReading() {
		return Stream.of(
				// The interact* family — the trigger's original vocabulary.
				Arguments.of("Are any of her current medications interacting with each other?"),
				Arguments.of("Do any of her medications interact?"),
				Arguments.of("Are there any drug interactions in his chart?"),
				// Safety, asked plainly. None of these carries an interact* word.
				Arguments.of("Is it safe to continue his current medications?"),
				Arguments.of("Are her medications safe together?"),
				Arguments.of("Is there anything dangerous in his medications?"),
				Arguments.of("What are the risks of his current drugs?"),
				// Concern, which is how a clinician asks to be told what they have not thought of.
				Arguments.of("Anything I should worry about in his current medications?"),
				Arguments.of("Any concerns about her medications?"),
				Arguments.of("Any problems with her medication list?"),
				Arguments.of("Is anything wrong with her medications?"),
				// Changing therapy — the decision an interaction screen exists to inform.
				Arguments.of("Should I stop any of the medications he is on?"),
				Arguments.of("Should I change any of her medications?"),
				Arguments.of("Should I discontinue any of his medicines?"),
				Arguments.of("Should I adjust any of her prescriptions?"),
				// "regimen" names her medications (ADR Decision 180), so this left knownToBeMissed.
				Arguments.of("Is his current regimen safe?"));
	}

	/**
	 * <b>Questions this module SHOULD screen and does not.</b> Every one is a clinician asking exactly
	 * what the screening arm answers, and every one names the drugs by something other than the six
	 * literal words {@code QueryScopeRouter.MEDICATIONS_CUES} matches
	 * ({@code medication(s)}, {@code medicine(s)}, {@code meds}, {@code drug(s)},
	 * {@code prescription(s)}, {@code prescribed}) — so the trigger's MEDICATIONS conjunct refuses
	 * them and nothing is screened.
	 *
	 * <p><b>These are DEFECTS, recorded rather than fixed, and the assertion over them is inverted on
	 * purpose.</b> Measured 2026-09-11: all six raise nothing on a chart holding a real Major pair.
	 * The fix is to widen that vocabulary, and it is not taken here because the vocabulary is SHARED:
	 * {@code asksAboutMedications} reads the same classification as one of
	 * {@code DrugSafetyValidator.SubjectMatter}'s three widenings, so a word added for this gate also
	 * widens which contraindication chips a question raises — the direction issue #143's over-reach
	 * came from. That needs its own measurement, and this list is what makes the gap a tracked case
	 * instead of something a clinician finds first.
	 *
	 * <p><b>When you widen it, these cases go RED, and that is the signal to move them</b> — cut the
	 * newly-passing string into {@link #asksForAReading} rather than deleting it, and re-run
	 * {@link #asksForNoReading} in the same change to show the widening bought no over-firing.
	 */
	protected static Stream<Arguments> knownToBeMissed() {
		return Stream.of(
				Arguments.of("Anything risky about her treatment?"),
				Arguments.of("Is she on anything that should not be combined?"),
				Arguments.of("Any red flags in what he is taking?"),
				Arguments.of("Is this combination safe for her?"),
				Arguments.of("What is she taking that could harm her?"));
	}

	/**
	 * Questions that must screen NOTHING, and each is a different reason. Enumeration requests are
	 * the shape that separates a safety reading from "tell me what she is on"; the last two carry no
	 * medication domain at all. Losing any of these is issue #143's over-reach returning — an
	 * unasked-for safety screen — so a widening that reddens one here is wrong however many
	 * positives it buys.
	 */
	protected static Stream<Arguments> asksForNoReading() {
		return Stream.of(
				Arguments.of("What medications is the patient taking?"),
				Arguments.of("List her current prescriptions."),
				Arguments.of("Show me an interactive list of her medications."),
				Arguments.of("When was her last medication prescribed?"),
				Arguments.of("Does the patient interact well with the care team?"),
				Arguments.of("What are her vitals?"),
				// Near the boundary on the other side: a HISTORY question about prescriptions is still
				// an enumeration, and must not be read as asking for a safety reading.
				Arguments.of("What was she prescribed last year?"));
	}
}
