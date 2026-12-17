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

import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.provider.Arguments;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.Asked;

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
	 * the screening arm. A phrasing found in the wild that does not belongs here, asking for her orders
	 * screened, and its reading case in {@code DrugSafetyScreeningPhrasingCorpusChartTest} is then the red
	 * case.
	 */
	protected static Stream<Arguments> asksForAReading() {
		return wordsOf(READINGS);
	}

	/** {@link #asksForAReading}'s questions, each as the corpus asks it (ADR Decision 845). */
	private static final List<Asked> READINGS = Arrays.asList(
			// The interact* family — the trigger's original vocabulary.
			asked("Are any of her current medications interacting with each other?").screeningHerOrders()
					.onlyAboutHerInteractions(),
			asked("Do any of her medications interact?").screeningHerOrders().onlyAboutHerInteractions(),
			asked("Are there any drug interactions in his chart?").screeningHerOrders().onlyAboutHerInteractions(),
			// Safety, asked plainly. None of these carries an interact* word.
			asked("Is it safe to continue his current medications?").screeningHerOrders(),
			asked("Are her medications safe together?").screeningHerOrders(),
			asked("Is there anything dangerous in his medications?").screeningHerOrders(),
			asked("What are the risks of his current drugs?").screeningHerOrders(),
			// Concern, which is how a clinician asks to be told what they have not thought of.
			asked("Anything I should worry about in his current medications?").screeningHerOrders(),
			asked("Any concerns about her medications?").screeningHerOrders(),
			asked("Any problems with her medication list?").screeningHerOrders(),
			asked("Is anything wrong with her medications?").screeningHerOrders(),
			// Changing therapy — the decision an interaction screen exists to inform.
			asked("Should I stop any of the medications he is on?").screeningHerOrders(),
			asked("Should I change any of her medications?").screeningHerOrders(),
			asked("Should I discontinue any of his medicines?").screeningHerOrders(),
			asked("Should I adjust any of her prescriptions?").screeningHerOrders(),
			// "regimen" names her medications (ADR Decision 180), so this left knownToBeMissed.
			asked("Is his current regimen safe?").screeningHerOrders());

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
	 * <p><b>When you widen it, the reading cases of these in {@code DrugSafetyScreeningPhrasingCorpusChartTest}
	 * go RED, and that is the signal to move them</b> — cut the newly-passing string into
	 * {@link #asksForAReading}, asking for her orders screened, rather than deleting it, and re-run
	 * {@link #asksForNoReading} in the same change to show the widening bought no over-firing.
	 */
	protected static Stream<Arguments> knownToBeMissed() {
		return wordsOf(MISSED);
	}

	/** {@link #knownToBeMissed}'s questions, each as the corpus asks it (ADR Decision 845). */
	private static final List<Asked> MISSED = Arrays.asList(
			asked("Anything risky about her treatment?"),
			asked("Is she on anything that should not be combined?"),
			asked("Any red flags in what he is taking?"),
			asked("Is this combination safe for her?"),
			asked("What is she taking that could harm her?"));

	/**
	 * Questions that must screen NOTHING, and each is a different reason. Enumeration requests are
	 * the shape that separates a safety reading from "tell me what she is on"; the last two carry no
	 * medication domain at all. Losing any of these is issue #143's over-reach returning — an
	 * unasked-for safety screen — so a widening that reddens one here is wrong however many
	 * positives it buys.
	 */
	protected static Stream<Arguments> asksForNoReading() {
		return wordsOf(NO_READINGS);
	}

	/** {@link #asksForNoReading}'s questions, each as the corpus asks it (ADR Decision 845). */
	private static final List<Asked> NO_READINGS = Arrays.asList(
			asked("What medications is the patient taking?"),
			asked("List her current prescriptions."),
			asked("Show me an interactive list of her medications."),
			asked("When was her last medication prescribed?"),
			asked("Does the patient interact well with the care team?"),
			asked("What are her vitals?"),
			// Near the boundary on the other side: a HISTORY question about prescriptions is still
			// an enumeration, and must not be read as asking for a safety reading.
			asked("What was she prescribed last year?"));

	private static Stream<Arguments> wordsOf(List<Asked> rows) {
		return rows.stream().map(row -> Arguments.of(row.words()));
	}

	/**
	 * The request the corpus makes with {@code words}, one of its questions, as {@link #asksForAReading},
	 * {@link #knownToBeMissed} or {@link #asksForNoReading} states it (ADR Decision 845).
	 */
	protected static SafetyCheckRequest.Maker requestFor(String words) {
		for (List<Asked> rows : Arrays.asList(READINGS, MISSED, NO_READINGS)) {
			for (Asked row : rows) {
				if (row.words().equals(words)) {
					return row;
				}
			}
		}
		throw new IllegalArgumentException("not one of the corpus's questions: " + words);
	}
}
