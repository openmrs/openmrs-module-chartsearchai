/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety;

import org.openmrs.module.drugsafety.util.DateFormatUtil;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.openmrs.Order;
import org.openmrs.api.context.Context;

/**
 * The helpers the drug-safety screen shares with the module answering a question: the ONE inline-citation pattern and
 * its decode step, the ONE sentence-terminator set and its two prose questions, the setting readers, the blank-string
 * and coalescing predicates, the one reading of when an order started, and the data-file path guard. Each was
 * {@code ChartSearchAiUtils}' and moved here with the screen (ADR Decision 800) because both modules must answer it
 * one way; chartsearchai's {@code ChartSearchAiUtils} keeps its names and delegates here, so there is still one
 * definition of each.
 */
public final class DrugSafetyUtils {

	private DrugSafetyUtils() {
	}

	/**
	 * Matches an inline {@code [N]} citation marker. Answer prose is where they are READ, and since
	 * issue #379 a record's own prose can carry one too: {@code DrugReferenceInjector.chartOrderClause}
	 * WRITES the spelling into a chart-order attribution, and
	 * {@code ReferenceProseFidelityCheck.wordsWithoutMarkers} strips it from a record as well as an
	 * answer so the two operands of its comparison are produced alike. The writer holds no reference to
	 * this constant — it builds the spelling as a literal — so a change to either side is caught by
	 * {@code InteractionFindingChartOrderBridgeTest}, whose cases assert the rendered clause and whose
	 * {@code .theNumbersTheClauseWritesAreReadableByTheSharedCitationPattern} is the one that asks the
	 * decode step rather than the words. The
	 * single source of truth for citation-marker parsing, shared by every consumer
	 * {@link #citedIndexes} names — citation extraction ({@code LlmInferenceService}),
	 * grounding ({@code CitationGroundingVerifier}), safety echo-scoping
	 * ({@code DrugSafetyValidator}), the class-code parenthetical check
	 * ({@code ClassCodeFidelityCheck}) and the active-order citation check
	 * ({@code ActiveOrderCitationFidelityCheck}) — so they cannot drift apart.
	 *
	 * <p>Deliberately single-index. Small local models also emit compact shorthand —
	 * {@code [6, 7]} (measured on the rc.2 standalone, 2026-07-21: the #76 guard read such
	 * an answer as citing nothing inline and dropped every reference) and {@code [6/7]} —
	 * but that shorthand is rewritten into single-index markers UPSTREAM by
	 * {@code LlmAnswerExtractor.normalizeSlashCitations}, and only when the structured
	 * citations array corroborates the group. Matching compact forms here instead would
	 * turn bracketed numeric VALUES ({@code [120, 80]}) into phantom citations in
	 * extraction and strip them from grounding claim text before entailment.
	 */
	public static final Pattern INLINE_CITATION = Pattern.compile("\\[(\\d{1,9})\\]");

	/**
	 * The characters this module reads as the end of a sentence. One home, because
	 * {@link #SENTENCE_BOUNDARY}, {@link #mayEndASentence} and
	 * {@code DrugSafetyValidator.endSentence} are three QUESTIONS over one set and a second spelling
	 * of the set would let them disagree about what a sentence is — which is not hypothetical here:
	 * {@code ReferenceProseFidelityCheck}'s record-sentence exit is only safe while the character
	 * {@code endSentence} appends is one this set contains, and that check's own javadoc rests on it.
	 *
	 * <p>Public for that third consumer, in another package. A caller does not test a character
	 * against a literal of its own.
	 *
	 * <p>It is interpolated into {@link #SENTENCE_BOUNDARY}'s character class through
	 * {@link Pattern#quote}, so a member with meaning inside a class — {@code ]}, {@code ^},
	 * {@code \} or a {@code -} in range position — is a literal rather than a syntax change. Unquoted
	 * it changes the PATTERN rather than the set: appending {@code ]} makes the lookbehind read
	 * "a terminator followed by {@code ]}", so the splitter stops splitting on punctuation while
	 * {@link #mayEndASentence}, which reads this by {@code indexOf}, carries on. That is the
	 * divergence one set exists to prevent, and it is LOUD rather than silent — that arrangement
	 * reddens the grounding verifier's own suite wholesale. No count of it is published here: one was,
	 * and it went stale in the very commit that wrote it, because the case added beside it in that
	 * commit adds a failure of its own. Append a character and read the failures. The quoting is here
	 * so the set can be edited as a set, not because the alternative hides.
	 */
	public static final String SENTENCE_TERMINATORS = ".!?";

	/**
	 * The terminator an ASCII elision is a run of. <b>A MEMBER of {@link #SENTENCE_TERMINATORS} and
	 * not a second set</b> — nothing here adds a character this module reads as ending a sentence.
	 * It is spelled as a character because the rule {@link #mayEndASentence} applies it in is about a
	 * RUN of one member, which set membership cannot express; ask that method, never this field.
	 */
	private static final char ELISION_DOT = '.';

	/**
	 * How many consecutive {@link #ELISION_DOT}s spell a cut the writer MARKED rather than a sentence
	 * end. Three, because three is the established ASCII spelling of the character {@code …}; two is
	 * a slip, and reading a slip as a marked cut would spend {@link #mayEndASentence}'s caller's
	 * precision on it. The boundary fails toward silence, which is the direction that caller needs —
	 * {@code ReferenceProseFidelityTest.aTwoDotGapIsATerminatorAndNotACutTheAnswerMarked} is what
	 * stops the rule being widened to any dot run without the widening being seen.
	 *
	 * <p><b>It is a MINIMUM, and that half needed pinning of its own.</b> A longer run is a marked
	 * cut too, and so is one that fills its whole gap; both of those readings live in the {@code >=}
	 * and in the absence of an end-of-gap test, and neither is expressible as a value of this
	 * constant.
	 * {@code ReferenceProseFidelityTest.aCutTheAnswerMarkedIsReportedWhicheverGlyphItMarkedItWith}
	 * carries a row for each — mutate the comparison and read which row reddens.
	 */
	private static final int MIN_ELISION_DOTS = 3;

	/**
	 * Where one sentence of an answer or a record ends and the next begins: a {@code .}, {@code !}
	 * or {@code ?} followed by whitespace, or a line break. The SPLITTING question over
	 * {@link #SENTENCE_TERMINATORS}: {@code CitationGroundingVerifier} cuts a text into the units it
	 * grades on it, and it is strict because a splitter that cut at every dot would halve a sentence
	 * at {@code Q12H.} or at an abbreviation. {@link #mayEndASentence} is the other question over the
	 * same set — could a sentence have ended in this GAP — and is deliberately weaker, except where
	 * its caller asks it to read a run of three or more dots as a marked cut (issue #337's fourth
	 * round). This pattern splits on such a run wherever whitespace follows it, so on that one gap
	 * the two can answer OPPOSITELY rather than one merely admitting more. Read its javadoc
	 * before reaching for either; they are
	 * not interchangeable in either direction.
	 *
	 * <p>Two spellings of one terminator set is the shape issue #260 records the cost of: the two
	 * disagreed in both directions and both silently. So a consumer takes one of these two entry
	 * points, and never a regex of its own.
	 *
	 * <p>The line-break arm is not decoration: the system prompt instructs the model to "use numbered
	 * lines or simple newlines to structure lists", so a multi-item answer often carries no
	 * sentence-ending punctuation at all.
	 */
	public static final Pattern SENTENCE_BOUNDARY = Pattern.compile(
			"(?<=[" + Pattern.quote(SENTENCE_TERMINATORS) + "])\\s+|[\\r\\n]+");

	/**
	 * @param between the text separating two adjacent words
	 * @param aMarkedCutEndsIt whether a run of {@link #MIN_ELISION_DOTS} or more
	 *            {@link #ELISION_DOT}s in that gap ends a sentence. TRUE is the reading this method
	 *            had before issue #337's fourth round and is what a caller wants of text it did not
	 *            write; FALSE reads such a run as a cut the WRITER marked, which is what a caller
	 *            wants of text whose cuts it is judging. Not a default and not a preference — the
	 *            two callers of {@code ReferenceProseFidelityCheck.wordsWithoutMarkers} pass
	 *            opposite values for the answer and for a record, and the paragraphs below say what
	 *            each buys.
	 * @return whether a sentence COULD have ended inside {@code between}, which is a deliberately
	 *         weaker question than {@link #SENTENCE_BOUNDARY} asks. Any terminator anywhere in the
	 *         gap answers yes, and so does a line break; nothing has to follow the terminator. Under
	 *         {@code aMarkedCutEndsIt == false} a dots run is stepped over instead.
	 *
	 *         <p><b>Weaker on purpose, and the weakness is the correctness.</b> Its caller
	 *         ({@code ReferenceProseFidelityCheck}) uses the answer only to STAY SILENT, so a gap
	 *         read as a sentence end suppresses a report rather than causing one — which is what
	 *         makes that check's "loses recall, never precision" property true everywhere but at the
	 *         one carve-out the next paragraph is about. Since issue #337's
	 *         second round that suppression is client-visible as well as log-local, the check's
	 *         answer being published: what it costs is an entry in
	 *         {@code ChartAnswer.getUnfaithfullyRenderedCitations()}, which is why that key's client
	 *         contract says an absent entry is not a certificate of faithfulness.
	 *
	 *         <p><b>The elision carve-out is where that direction is spent.</b> An ASCII elision is a
	 *         run of a member of this set, so where {@code aMarkedCutEndsIt} is FALSE a marked cut is
	 *         the one gap SHAPE whose answer this rule moved — from silence to a report. It is not
	 *         the only gap this predicate answers no for; a plain space is the ordinary case. What
	 *         that buys, what it costs and why one operand asks for it and the other does not are
	 *         {@code ReferenceProseFidelityCheck}'s to state, since that class passes both values:
	 *         read its class javadoc, and ADR Decision 95, which is canonical for the measurement.
	 *         The rule steps OVER the run rather than answering for the whole gap, so a line break or
	 *         a second terminator beside the cut still ends the sentence. Asking
	 *         {@code SENTENCE_BOUNDARY} instead spends that direction everywhere rather than at one
	 *         marked cut, and was measured rather than argued: it
	 *         requires the terminator to be followed IMMEDIATELY by whitespace, so a quotation the
	 *         model closed — {@code ."} or {@code .)} , and this module's own reference prose is full
	 *         of {@code (SSRIs)} and {@code (M1)} — is not a boundary, and a faithful quotation
	 *         followed by the model's own next sentence was reported as a substitution.
	 *
	 *         <p>It must not be used to SPLIT a text into units: {@code Q12H. }-shaped prose and an
	 *         abbreviation dot both answer yes here, and a splitter that believed them would cut a
	 *         sentence in half. That is {@link #SENTENCE_BOUNDARY}'s question, and the two are kept
	 *         apart for the reason issue #260 records — one rule, one terminator set, one named entry
	 *         point per question, never a second regex at a call site.
	 */
	public static boolean mayEndASentence(String between, boolean aMarkedCutEndsIt) {
		if (between == null) {
			return false;
		}
		for (int at = 0; at < between.length(); at++) {
			char c = between.charAt(at);
			if (c == ELISION_DOT && !aMarkedCutEndsIt) {
				int past = at;
				while (past < between.length() && between.charAt(past) == ELISION_DOT) {
					past++;
				}
				if (past - at >= MIN_ELISION_DOTS) {
					// A cut the writer marked, not a sentence end. Stepped over rather than answered
					// for; the javadoc above says what that buys.
					at = past - 1;
					continue;
				}
			}
			if (SENTENCE_TERMINATORS.indexOf(c) >= 0 || c == '\r' || c == '\n') {
				return true;
			}
		}
		return false;
	}

	/**
	 * Decodes every inline {@code [N]} citation marker in {@code text} to its record index,
	 * in first-appearance order. The shared decode step over {@link #INLINE_CITATION} for
	 * citation extraction ({@code LlmInferenceService}), grounding
	 * ({@code CitationGroundingVerifier}), safety echo-scoping ({@code DrugSafetyValidator}) and —
	 * since issue #338 — the check that asks whether a marker sits INSIDE a class-code parenthetical
	 * ({@code ClassCodeFidelityCheck}) and — since issue #377 — the active-order citation check
	 * ({@code ActiveOrderCitationFidelityCheck}) and — since issue #409 — the finding-citation extent
	 * ({@code SafetyFindingCitationExtentCheck}), so those consumers cannot drift. A caller matches
	 * {@link #INLINE_CITATION} directly only for what a set of indexes cannot carry — a marker's text
	 * offset, or the text with markers removed — which is the two-reason split CLAUDE.md's own
	 * inline-citation rule states. Returns an empty set for null/blank text.
	 */
	public static Set<Integer> citedIndexes(String text) {
		Set<Integer> indexes = new java.util.LinkedHashSet<Integer>();
		if (text == null || text.isEmpty()) {
			return indexes;
		}
		java.util.regex.Matcher marker = INLINE_CITATION.matcher(text);
		while (marker.find()) {
			indexes.add(Integer.valueOf(marker.group(1)));
		}
		return indexes;
	}

	/**
	 * Resolves a model path relative to the OpenMRS application data directory.
	 * Rejects paths containing ".." to prevent path traversal and verifies the
	 * resolved path stays within the application data directory.
	 *
	 * @param relativePath the relative path from the global property (e.g. "chartsearchai/model.gguf")
	 * @param globalPropertyName the global property name, used in error messages
	 * @return the absolute path to the model file
	 * @throws IllegalStateException if the path is invalid, traverses outside the data directory,
	 *         or the file does not exist
	 */
	public static String resolveModelPath(String relativePath, String globalPropertyName) {
		return ModelFileResolver.resolveModelPath(relativePath, globalPropertyName);
	}

	/**
	 * Reads a boolean global property, failing safe to {@code defaultValue} when
	 * the value is unset/blank or no admin service is available (e.g. context not
	 * started, or a unit test). Mirrors {@code ChartSearchAiUtils.isGroundingEnabled()} but
	 * parameterized so the drug-reference feature's several toggles share one
	 * reader instead of copy-pasting the try/catch each time.
	 */
	public static boolean getBooleanGlobalProperty(String property, boolean defaultValue) {
		try {
			String value = org.openmrs.api.context.Context.getAdministrationService()
					.getGlobalProperty(property, String.valueOf(defaultValue));
			if (value == null || value.trim().isEmpty()) {
				return defaultValue;
			}
			return "true".equalsIgnoreCase(value.trim());
		}
		catch (RuntimeException e) {
			return defaultValue;
		}
	}

	/**
	 * Reads a string global property, failing safe to {@code defaultValue} when the
	 * value is unset/blank or no admin service is available (context not started, or a
	 * unit test). The string counterpart of {@link #getBooleanGlobalProperty}.
	 */
	public static String getStringGlobalProperty(String property, String defaultValue) {
		try {
			String value = org.openmrs.api.context.Context.getAdministrationService()
					.getGlobalProperty(property, defaultValue);
			return (value == null || value.trim().isEmpty()) ? defaultValue : value.trim();
		}
		catch (RuntimeException e) {
			return defaultValue;
		}
	}

	/**
	 * Reads an integer global property, failing safe to {@code defaultValue} when the value is
	 * unset/blank/unparseable or no admin service is available. The int counterpart of
	 * {@link #getBooleanGlobalProperty}.
	 */
	public static int getIntGlobalProperty(String property, int defaultValue) {
		try {
			String value = org.openmrs.api.context.Context.getAdministrationService()
					.getGlobalProperty(property, String.valueOf(defaultValue));
			if (value == null || value.trim().isEmpty()) {
				return defaultValue;
			}
			return Integer.parseInt(value.trim());
		}
		catch (RuntimeException e) {
			return defaultValue;
		}
	}

	/** @return true when {@code value} is null or contains only whitespace — the one blank-string
	 *          predicate shared by the drug-reference parse boundaries and renderers. */
	public static boolean isBlank(String value) {
		return value == null || value.trim().isEmpty();
	}

	/**
	 * @return when {@code order} is scheduled to start, for an order that has NOT started — core's
	 *         {@code Order.getEffectiveStartDate()}, where core's {@code Order.isStarted()} answers false —
	 *         or {@code null} for one that has (issue #553). The one spelling of that decision, read by the
	 *         chart's order read ({@code QueryStoreChartBuilder}) and the safety layer's
	 *         ({@code PatientClinicalContextBuilder}), so the chart line and the chips cannot decide it two
	 *         ways; never a reading of {@code scheduledDate} here.
	 */
	public static Date scheduledStartOf(Order order) {
		return order.isStarted() ? null : order.getEffectiveStartDate();
	}

	/**
	 * @return when {@code order} started, for an order that HAS — core's {@code Order.getEffectiveStartDate()}, where
	 *         core's {@code Order.isStarted()} answers true — or {@code null} for one that has not: the other half of
	 *         {@link #scheduledStartOf}, decided by the same two calls (ADR Decision 621).
	 */
	public static Date startedOnOf(Order order) {
		return order.isStarted() ? order.getEffectiveStartDate() : null;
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
	 * @return true when the DrugReference resource type and the post-answer
	 *         drug-safety validator are enabled (the master switch). Default
	 *         {@code false} — additive and opt-in.
	 */
	public static boolean isDrugReferenceEnabled() {
		return getBooleanGlobalProperty(DrugSafetyConstants.GP_DRUG_REFERENCE_ENABLED,
				DrugSafetyConstants.DEFAULT_DRUG_REFERENCE_ENABLED);
	}

	/** The words ahead of a not-started order's date, which a safety finding naming it shares with
	 *  {@code PatientChartSerializer.SCHEDULED_ORDER_LABEL} — see {@link #scheduledToStart} — and which
	 *  {@code FindingPartnerCoverageCheck} puts before a date a finding carries already spelled. */
	public static final String SCHEDULED_TO_START_WORDS = "scheduled to start ";

	/**
	 * @return {@code "scheduled to start <date>"}, the date spelled as every date this module publishes
	 *         ({@code DateFormatUtil.formatDate}) — the words the chart line's status field and a safety
	 *         finding naming a not-started order share (issue #553), so the two cannot come apart
	 */
	public static String scheduledToStart(Date startDate) {
		return SCHEDULED_TO_START_WORDS + DateFormatUtil.formatDate(startDate);
	}
}
