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

import java.util.regex.Pattern;

/**
 * The drug-safety side's blank-string predicate and the coalescer built on it (ADR Decision 830), and where a sentence
 * ends (ADR Decision 836). Code outside the side that asks whether one of the side's entries or warnings holds a blank
 * value, or where a sentence of an answer or a record ends, asks these, as the side's own calls of them do.
 */
public final class DrugSafetyText {

	private DrugSafetyText() {
	}

	/** @return true when {@code value} is null or holds nothing but what {@link String#trim} removes */
	public static boolean isBlank(String value) {
		return value == null || value.trim().isEmpty();
	}

	/** @return the first non-blank of {@code values} (as given, untrimmed), or null when none —
	 *          the one note-or-token / label coalescer shared by the drug-reference renderer and
	 *          validator so blank-vs-null handling cannot drift between them. */
	public static String firstNonBlank(String... values) {
		for (String value : values) {
			if (!isBlank(value)) {
				return value;
			}
		}
		return null;
	}

	/**
	 * The characters read as the end of a sentence. One set, because where a text's sentences are split ({@link
	 * #SENTENCE_BOUNDARY}), whether a sentence could have ended in a gap, and whether a string the side writes already
	 * ends one ({@link #endSentence}) are questions over it, and a second spelling of the set would
	 * let them disagree about what a sentence is: issue #260 records two spellings disagreeing in both directions, and
	 * both silently.
	 *
	 * <p>Private, and read through {@link #sentenceTerminators()}: javac copies a constant field into each class that
	 * reads it, so a reader built apart from this class would keep the set it was compiled with (ADR Decision 832).
	 *
	 * <p>It is interpolated into {@link #SENTENCE_BOUNDARY}'s character class through {@link Pattern#quote}, so a
	 * member with meaning inside a class — {@code ]}, {@code ^}, {@code \} or a {@code -} in range position — is a
	 * literal rather than a syntax change. Unquoted it changes the PATTERN rather than the set: appending {@code ]}
	 * makes the lookbehind read "a terminator followed by {@code ]}", so the splitter stops splitting on punctuation
	 * while a reader of the set by {@code indexOf} carries on. So the splitter quotes it; not every reader can.
	 */
	private static final String SENTENCE_TERMINATORS = ".!?";

	/**
	 * @return the characters read as the end of a sentence, which a caller tests a character against rather than a
	 *         literal of its own. The validator's {@code CAUTION_LEAD_TAIL} puts them inside a character class as
	 *         they are, since a scorer written in Python mirrors that pattern and cannot read {@link Pattern#quote}'s
	 *         {@code \Q} and {@code \E}: so no member may mean something in a class, which
	 *         {@code SentenceTerminatorClassTest} holds.
	 */
	public static String sentenceTerminators() {
		return SENTENCE_TERMINATORS;
	}

	/**
	 * Where one sentence of an answer or a record ends and the next begins: a member of the set followed by
	 * whitespace, or a line break. The SPLITTING question over the set, strict because a splitter that cut
	 * at every dot would halve a sentence at {@code Q12H.} or at an abbreviation. Whether a sentence could have ended
	 * in a gap is a weaker question over the same set, asked elsewhere, and the two are not interchangeable in either
	 * direction. A consumer splits on this pattern, and never on a regex of its own.
	 *
	 * <p>The line-break arm is not decoration: an answer asked to use numbered lines or simple newlines to structure a
	 * list often carries no sentence-ending punctuation at all.
	 */
	public static final Pattern SENTENCE_BOUNDARY = Pattern.compile(
			"(?<=[" + Pattern.quote(SENTENCE_TERMINATORS) + "])\\s+|[\\r\\n]+");

	/**
	 * @return {@code detail} closed off as a sentence, so a folded second sentence does not run into
	 *         it. Needed because what a rule chip ends on is authored data: every DDInter note ends in
	 *         a full stop, a curated note need not, and a rule carrying no note at all ends on the
	 *         partner label. Trailing whitespace goes with it — a note padded in the source file would
	 *         otherwise put the gap inside the sentence rather than between the two.
	 *         <p>Public because a writer appending a clause to this same detail, as a rendered
	 *         finding appends its strength clause (#283), has to break the sentence the same way.
	 *         A second copy of the rule would leave the gap inside one renderer's sentence and
	 *         between the two in the other's, for one string the chip and the record share.
	 */
	public static String endSentence(String detail) {
		String trimmed = detail.trim();
		if (trimmed.isEmpty()) {
			return trimmed;
		}
		// The shared terminator set, not a literal of this method's own: a reader asking whether a
		// sentence ended reads that set, so the sentence this method closes reads as closed to it
		// only while the character appended here is a member, and two spellings of one set is what
		// lets them come apart silently (issue #260).
		char last = trimmed.charAt(trimmed.length() - 1);
		return SENTENCE_TERMINATORS.indexOf(last) >= 0 ? trimmed : trimmed + ".";
	}
}
