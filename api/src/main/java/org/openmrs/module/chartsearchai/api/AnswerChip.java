/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * One of the drug-safety check's warnings as an answer of chartsearchai's carries it: the warning, and what the answer
 * set on it after the check ran — whether the answer states it in its own words, and the record number its finding has
 * in the prompt. Both are chartsearchai's: the check neither writes nor reads them (ADR Decisions 827, 835, 839).
 *
 * <p>Like the warning, a chip has no value equality: two chips are two even where they carry one warning and the same
 * states, which a set of the chips a statement states relies on. Its writers take an argument, so that every accessor
 * taking none but {@link #getWarning()}, the warning itself, is one a client receives as a key (the wire guard's rule
 * for the warning, held here too).
 */
public final class AnswerChip {

	private final SafetyWarning warning;

	private final boolean statedInTheAnswer;

	private final Integer findingCitation;

	/** {@code warning} as a chip no answer has marked: not stated, and naming no record. */
	public AnswerChip(SafetyWarning warning) {
		this(warning, false, null);
	}

	private AnswerChip(SafetyWarning warning, boolean statedInTheAnswer, Integer findingCitation) {
		this.warning = warning;
		this.statedInTheAnswer = statedInTheAnswer;
		this.findingCitation = findingCitation;
	}

	/** Each of {@code warnings} as a chip no answer has marked, in order; {@code null} for {@code null}. */
	public static List<AnswerChip> of(List<SafetyWarning> warnings) {
		if (warnings == null) {
			return null;
		}
		List<AnswerChip> chips = new ArrayList<AnswerChip>(warnings.size());
		for (SafetyWarning warning : warnings) {
			chips.add(new AnswerChip(warning));
		}
		return Collections.unmodifiableList(chips);
	}

	/** The warning each of {@code chips} carries, in order; {@code null} for {@code null}. */
	public static List<SafetyWarning> warningsOf(List<AnswerChip> chips) {
		if (chips == null) {
			return null;
		}
		List<SafetyWarning> warnings = new ArrayList<SafetyWarning>(chips.size());
		for (AnswerChip chip : chips) {
			warnings.add(chip.getWarning());
		}
		return Collections.unmodifiableList(warnings);
	}

	/** The check's warning this chip carries. Not a key on the wire: the chip IS the warning there. */
	public SafetyWarning getWarning() {
		return warning;
	}

	/**
	 * Whether the module has stated this finding in the ANSWER itself — {@code ConflictingOrderStatement}, which names
	 * the order it is about on a question asking only for the patient's allergies, carrying the warning's own
	 * {@link SafetyWarning#getDetail()} verbatim except where the finding is an allergy to the order's own drug
	 * ({@link SafetyWarning#isARecordedAllergyToItsOwnDrug()}, ADR Decision 167), and {@code ModuleAnswerStatement}, for
	 * an answer the module composed from its own findings, carrying it verbatim, or, on an answer about a drug she
	 * already takes, the chip saying that drug is already in her orders, which the answer's opening sentence states in
	 * words of its own (ADR Decision 194); the swap, {@code DrugReferenceInjector.asStated}, carries it to the finding
	 * as the answer stated it. Published VERBATIM as each chip's {@code statedInTheAnswer} wire key, so this accessor's
	 * name IS the key. The chip is published either way: {@code true} tells a client the clinician has already read this
	 * finding in the answer, so rendering it again beside a list the clinician asked for repeats it. {@code false} says
	 * nothing about the answer's prose, which may mention the drug in words of its own.
	 */
	public boolean isStatedInTheAnswer() {
		return statedInTheAnswer;
	}

	/**
	 * The record number this finding has in the prompt or, where it restates a finding over fewer orders, the one the
	 * finding it restates has (ADR Decision 840) — the {@code index} of the {@code safety_finding} record the module
	 * injected for that finding, which an answer's {@code [n]} marker cites — or {@code null} where no single record is
	 * it (ADR Decision 138). Published VERBATIM as each chip's {@code findingCitation} wire key, so this accessor's name
	 * IS the key.
	 *
	 * <p>It travels because a finding's {@code resourceUuid} is {@code <type>:<drug>}, which several findings of one type
	 * about one drug share: two fluconazole interactions are two records under one key, and nothing else on the chip
	 * said which record was its own. Joined by {@code DrugReferenceInjector.withFindingCitations} to each finding as the
	 * pass raised it, by the record's own opening — the finding's prefix, drug and detail, which the record is written
	 * from — and only where exactly one record opens that way. <b>{@code null} is not a claim the finding has no
	 * record</b>: it is every chip a pass raised for a drug only the answer named, a chip whose words two records open
	 * with, and every standing alert. A finding the module's answer restates names the record of the finding it restates,
	 * which the line restating it cites: its own where every order is kept, the wider finding's where only the orders a
	 * question asked about are. It names it too where that answer is withdrawn and the model answers, and none where the
	 * chip it replaces named none (ADR Decision 840).
	 */
	public Integer getFindingCitation() {
		return findingCitation;
	}

	/** This chip, stated or not as one the answer states in its own words — see {@link #isStatedInTheAnswer()}. */
	public AnswerChip withStatedInTheAnswer(boolean stated) {
		return new AnswerChip(warning, stated, findingCitation);
	}

	/** This chip, naming {@code citation} as its finding's record number — see {@link #getFindingCitation()}. */
	public AnswerChip withFindingCitation(Integer citation) {
		return new AnswerChip(warning, statedInTheAnswer, citation);
	}

	/**
	 * {@code other} in this chip's warning's place, with what the answer set on this one: a statement redrawing a chip it
	 * has already been handed, as one about another of her medications, and the swap showing a finding as the answer
	 * stated it (ADR Decision 840), leave its states as they were.
	 */
	public AnswerChip withWarning(SafetyWarning other) {
		return new AnswerChip(other, statedInTheAnswer, findingCitation);
	}
}
