/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.serializer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.util.ConceptNameUtil;
import org.openmrs.module.chartsearchai.util.DateFormatUtil;
import org.springframework.stereotype.Component;

/**
 * Serializes an entire patient chart into numbered records for direct LLM inference.
 * Each record is prefixed with a sequential number (e.g. [1]) to minimize
 * token usage. The mapping from number back to resource type and ID is returned
 * alongside the text.
 *
 * <p>This class adds record timestamps as parenthetical citation labels
 * (e.g. {@code "(2024-01-15)"}) to the record text supplied by the caller
 * (querystore's serialized documents) — metadata for the LLM to reason about
 * chronology. Every dated record carries its own date on its own line, by default (issue #528).
 * Run-length compression — the date rendered on the first record of each consecutive same-date
 * run and dropped on the rest (#66) — is still available through
 * {@link #serialize(Patient, List, Set, boolean, boolean)}, but no production path asks for it:
 * a same-date follow-on line looks exactly like a record that has no date, and the model reads
 * it that way (ADR Decision 122). The {@link RecordMapping} text always retains the inline date
 * either way, so the grounding verifier can still resolve a cited date.
 *
 * <p>It also states, on a drug-order record whose order the chart builder could resolve, whether
 * that order is in force ({@link #ACTIVE_ORDER_LABEL} / {@link #INACTIVE_ORDER_LABEL}, issue #317).
 * querystore's rendered text cannot say: it renders no marker at all for an order that lapsed by its
 * {@code auto_expire_date}, so such a prescription would otherwise reach the model byte-shaped
 * exactly like one still being taken.
 *
 * <p>It also appends an obs-group label (e.g. {@code "(part of: Basic metabolic panel)"})
 * after the body of any record that carries obs-group metadata, so the LLM can cluster
 * the atomic members of a lab panel / vital-signs set — see {@link #groupMembershipLabel}.
 *
 * <p>Finally, the trailing {@code ".0"} OpenMRS adds to whole-number obs values is trimmed
 * (e.g. {@code "988.0"} → {@code "988"}) to save further prompt tokens — value-lossless and
 * scoped so a {@code ".0"} inside a code or version (e.g. ICD-10 {@code "E11.0"},
 * {@code "1.0.0"}) is preserved. See {@link #trimTrailingZeroDecimals}.
 */
@Component
public class PatientChartSerializer {

	/** querystore's resource type for the patient demographics document (see its PatientRecordSerializer). */
	private static final String PATIENT_RESOURCE_TYPE = "patient";

	/**
	 * Matches a standalone whole-number value rendered with a trailing {@code ".0"} (OpenMRS formats
	 * whole-number obs values that way, e.g. {@code "988.0"}, {@code "18.0"}) so it can be dropped to save
	 * prompt tokens — the {@code ".0"} is formatting noise, not precision, so removing it is value-lossless.
	 * The {@code (?<![\w.])} / {@code (?![\w.])} guards keep it standalone: a {@code ".0"} embedded in a code
	 * or version is preserved (e.g. ICD-10 {@code "E11.0"}, where {@code "E11"} is a DIFFERENT diagnosis, and
	 * {@code "1.0.0"}), so the trim can never silently change clinical meaning.
	 */
	private static final Pattern TRAILING_ZERO_DECIMAL = Pattern.compile("(?<![\\w.])(\\d+)\\.0(?![\\w.])");

	/**
	 * What a drug-order record's line says when the module has read the patient's orders and this
	 * one is among the active ones, and when it is not (issue #317).
	 *
	 * <p><strong>The wording is a measured decision, and the measurement is why these two strings and
	 * not the obvious ones.</strong> Five wordings were run on the host standalone
	 * ({@code chartMode=fullChart}, drug reference on), n=3 per cell, each sample separated by a
	 * question on another patient so it re-prefills instead of measuring llama's KV prefix cache
	 * (issue #315's methodology finding). The cell: patient {@code a7090f70}, whose Simvastatin order
	 * lapsed by its {@code auto_expire_date} while a Bupivacaine and a Lidocaine order are live,
	 * asked <em>"what medications is the patient taking?"</em>. Every arm was stable 3/3.
	 *
	 * <p>{@code ". Active order: yes/no"} (this feature's first wording), {@code ". Active: yes/no"},
	 * {@code ". Status: active/inactive"} and {@code ". Order status: active/not active"} all answered
	 * <em>"No active medications are recorded"</em> — a denial of two live prescriptions, which is a
	 * false negative in the dangerous direction and the issue #118 self-contradiction sentence
	 * verbatim, since the same payload carries two safety chips naming those very two drugs. These
	 * two strings answered <em>"The patient is currently taking Bupivacaine [3] and Lidocaine [4]"</em>,
	 * citing both.
	 *
	 * <p><strong>The last two arms are the discriminator, and they are why this is a diagnosis rather
	 * than a lucky string.</strong> They share the field name, the frame and the position, and differ
	 * only in the value token — and it is the arm whose value is "active" that denies. The negative
	 * mark's own word was being lifted into the model's absent-data sentence, whose template
	 * ({@code LlmProvider}: "name what is missing", "No alcohol use is recorded.") has nothing to
	 * borrow from "not in force". That is issue #110's failure class reaching a FIELD, which is what
	 * this javadoc used to argue a field was safe from. What the wording does NOT decide is whether
	 * the model reads the two live records at all: base — no mark anywhere — answers this same cell
	 * <em>"The patient is taking Simvastatin Co 20mg [8]"</em> 3/3, naming the lapsed drug and citing
	 * neither live one. The model overlooks those two records on this question shape either way; the
	 * wording decides what it then says about the record it does read.
	 *
	 * <p>What did not move across the five, and what this wording costs. <em>"is he currently taking
	 * any medications?"</em> on the same patient is answered correctly by every one of them
	 * (Bupivacaine and Lidocaine, the lapsed Simvastatin excluded, 3/3 each) where base includes the
	 * lapsed drug — so no arm was chosen at that cell's expense. The cost is on the
	 * one-stopped-order patient ({@code 21580018}) asked the same "what medications" question:
	 * {@code ". Active order: no"} answered <em>"No active medications are recorded. The record for
	 * Nevirapine shows it was stopped on 2026-08-24 [1]"</em> and this wording answers <em>"No active
	 * medications are recorded."</em> — the same verdict, without the cited record behind it.
	 *
	 * <p><strong>Since issue #315 the negative string has a SECOND consumer: the system prompt.</strong>
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT} composes {@link #INACTIVE_ORDER_LABEL} into the rule
	 * telling the model that an answer naming a drug from such a record must say the order is no
	 * longer in force. It composes the CONSTANT, so a rename carries into the prompt automatically and
	 * cannot leave it teaching a token no record carries. A rename is NOT silent — the case named
	 * below reddens on it — but what that case shows is a changed MARK, not a changed prompt rule, and
	 * nothing can show the latter: both sides of {@code prompt.contains(INACTIVE_ORDER_LABEL)} are the
	 * same inlined constant and move together. So the red is the signal to re-run BOTH A/Bs; the one
	 * in this javadoc and Decision 47's are separate ledgers and neither transfers to the other.
	 *
	 * <p>A change to either string is a change to what every chart says to the model, and needs its
	 * own interleaved A/B before it ships; the measurement above is what one looks like, and issue
	 * #315's five-wording attempt at a prompt rule is the other reason to expect one word to matter.
	 * {@code DrugOrderCurrencyMarkTest.theTwoMarksAreSpelledExactlyAsMeasured} pins both as literals,
	 * so such a change has to redden a test rather than being made by accident; every other assertion
	 * compares the constant to itself and cannot see a rename. ADR Decision 46 carries this same
	 * ledger in the durable record, beside what the mark costs the {@code fullChart} KV-reuse
	 * invariant and the one end-to-end effect nobody has measured.
	 *
	 * <p>Three things it says on purpose. It reports {@code Order.isActive()} and nothing more — the
	 * module's own authoritative predicate, and the same question the drug-safety layer asks of the
	 * same data — except for an order that has not started, which since issue #553 carries
	 * {@link #SCHEDULED_ORDER_LABEL} instead of either value. Not, however, through the same call: the safety layer screens on
	 * {@code getActiveOrders}, which evaluates the predicate in SQL. They agree on every leg checked
	 * and differ where {@code Order.isActive()} throws and the SQL answers, which
	 * {@code QueryStoreChartBuilder.readingOf} handles per order — so "the chart and the chips cannot
	 * disagree" is a claim about the two predicates, and it is not enforced by their sharing a call
	 * site, because they do not share one. It is enforced by a case:
	 * {@code DrugOrderCurrencyMarkTest.theTwoPredicatesTheModuleAsksAgreeOnEveryOrderEitherCanEvaluate}
	 * drives both over one patient's whole drug-order list and asserts they classify each order
	 * alike, excluding — and asserting — the throwing row. It says "not in force"
	 * rather than "ended" or "stopped", because absence from the active set is not a claim about a
	 * stop date — an order whose {@code dateActivated} is in the future is not in force either — and
	 * is not a claim about whether the patient is taking anything. It deliberately does NOT borrow the
	 * noun {@code DrugReferenceInjector.renderActiveOrder} uses ("Active drug order:"), which the
	 * first wording did, on the reasoning that one vocabulary per axis beats two. That reasoning is
	 * still sound and it lost to the measurement above. So the model can see a trailing
	 * {@code ". Order status: not in force"} field on one record and a leading "Active drug order:"
	 * record type on another, and nothing here makes the prompt uniform on that axis. And it is a
	 * plain field in querystore's own
	 * {@code ". Label: value"} idiom rather than a sentence, because issue #110 measured that prose
	 * inside a record gets recited into the answer as though it were clinical content — necessary,
	 * and now known not to be sufficient: a field's VALUE gets recited too.
	 *
	 * <p>Being recited is the POINT here, which is what separates this from issue #117 and the rule
	 * {@code README} draws from it — that a field belongs beside the citation rather than inside the
	 * record, because everything in a record's text is quotable. What #117 forbids in the text is the
	 * module's own BOOKKEEPING (a truncation counter, a dataset attribution), which a clinician-facing
	 * answer should never carry. Whether a prescription is in force is a fact about the patient's
	 * record, and an answer that repeats it is doing the right thing — repeating it about the record it
	 * is on. What the measurement above adds is that the same readability lets a negative value be
	 * repeated about the WHOLE chart, which is why the value's own words are part of the decision and
	 * not only the field's. The same answer also rides
	 * structurally on {@link RecordMapping#getOrderActive()}, for the consumer that needs to branch on
	 * it rather than read it. That field is deliberately not published on the wire — not because a
	 * client could derive it (the wire carries no record text at all, only the citation's index, type,
	 * uuid, date, grounding verdict, group, source and withheld count), but because a client
	 * navigates to the order itself by {@code resourceUuid} and reads its status from the chart, which
	 * is authoritative and current in a way a copy taken at answer time would not be.
	 */
	public static final String ACTIVE_ORDER_LABEL = ". Order status: in force";

	/** The negative half of {@link #ACTIVE_ORDER_LABEL}; see there for the wording's reasons. */
	public static final String INACTIVE_ORDER_LABEL = ". Order status: not in force";

	/** The words ahead of a not-started order's date, which a safety finding naming it shares with
	 *  {@link #SCHEDULED_ORDER_LABEL} — see {@link #scheduledToStart} — and which
	 *  {@code FindingPartnerCoverageCheck} puts before a date a finding carries already spelled. */
	public static final String SCHEDULED_TO_START_WORDS = "scheduled to start ";

	/**
	 * The order-status field for an order that has not STARTED, ahead of its date (issue #553). The same
	 * field in the same idiom as {@link #ACTIVE_ORDER_LABEL}, so it is read as that record's status, and
	 * neither of that label's two values: "in force" is false of an order due to start next month, and
	 * "not in force" is the value the system prompt teaches as ended. Spelled through
	 * {@link #scheduledOrderStatus} and nowhere else.
	 */
	public static final String SCHEDULED_ORDER_LABEL = ". Order status: " + SCHEDULED_TO_START_WORDS;

	/**
	 * @return {@link #SCHEDULED_ORDER_LABEL} and the date — the ONE spelling of a not-started order's
	 *         status, read by the chart line here and by the stand-in record {@code DrugReferenceInjector}
	 *         writes for an order the chart has no record of
	 */
	public static String scheduledOrderStatus(Date startDate) {
		return SCHEDULED_ORDER_LABEL + DateFormatUtil.formatDate(startDate);
	}

	/**
	 * @return {@code "scheduled to start <date>"}, the date spelled as every date this module publishes
	 *         ({@code DateFormatUtil.formatDate}) — the words the chart line's status field and a safety
	 *         finding naming a not-started order share (issue #553), so the two cannot come apart
	 */
	public static String scheduledToStart(Date startDate) {
		return SCHEDULED_TO_START_WORDS + DateFormatUtil.formatDate(startDate);
	}

	/** What {@link #startedOn} opens with. */
	static final String STARTED_WORDS = "started ";

	/**
	 * What {@link #startedOn} writes, found in a text: the words and each {@code yyyy-MM-dd} date
	 * {@code DateFormatUtil.formatDate} spells — read by an answer's summary, which keeps it (ADR Decision 621).
	 */
	public static final Pattern STARTED_ON = Pattern.compile(Pattern.quote(STARTED_WORDS)
			+ "\\d{4}-\\d{2}-\\d{2}(?:(?:, | and )\\d{4}-\\d{2}-\\d{2})*");

	/**
	 * @return {@code "started <date>"} — {@code "started <date> and <date>"} of several — each date spelled as every date this module publishes
	 *         ({@code DateFormatUtil.formatDate}) — what a module answer naming a started order as one of her active
	 *         medications says of it (ADR Decision 621), the counterpart of {@link #scheduledToStart}
	 */
	public static String startedOn(List<Date> startDates) {
		StringBuilder words = new StringBuilder(STARTED_WORDS);
		for (int i = 0; i < startDates.size(); i++) {
			if (i > 0) {
				words.append(i == startDates.size() - 1 ? " and " : ", ");
			}
			words.append(DateFormatUtil.formatDate(startDates.get(i)));
		}
		return words.toString();
	}

	/**
	 * Serialize a pre-filtered list of records into numbered text lines.
	 *
	 * @param patient the patient whose demographics to include
	 * @param records the records to serialize
	 * @return the serialized chart with numbered records and index mapping
	 */
	public PatientChart serialize(Patient patient, List<SerializedRecord> records) {
		return serialize(patient, records, Collections.<String>emptySet());
	}

	/**
	 * Serialize a list of records and compute focus indices for the records whose resource
	 * UUID appears in {@code focusUuids}. The focus-hint mode of prefilter retrieval (where
	 * the LLM sees the full chart but is told which records rank highest by similarity to the
	 * query) uses this to attach 1-based indices alongside the chart text — the LLM prompt then
	 * carries a short "Records ranked by similarity to the query: 3, 7, 12" hint after the chart so
	 * the variable-bytes portion of the prompt is tiny while the chart prefix stays stable
	 * across queries for the same patient (the property llama-server's KV-cache reuse needs) —
	 * stable across QUESTIONS, that is; since issue #317 a drug-order record's line also states
	 * whether that order is in force, so the bytes move when an order's status does.
	 *
	 * @param patient the patient whose demographics to include
	 * @param records the records to serialize
	 * @param focusUuids resource UUIDs (no resourceType prefix) the retrieval ranked highest by
	 *                   similarity to the question; empty means no hint will be rendered
	 * @return the serialized chart with numbered records, index mapping, and focus indices
	 */
	public PatientChart serialize(Patient patient, List<SerializedRecord> records, Set<String> focusUuids) {
		return serialize(patient, records, focusUuids, false);
	}

	/**
	 * As {@link #serialize(Patient, List, Set)} but, when {@code dedupGroupLabels} is true, applies
	 * run-length de-dup to the obs-group membership label, the shape the opt-in date-run compression
	 * of {@link #serialize(Patient, List, Set, boolean, boolean)} has: a group member renders
	 * {@code " (part of: <group>)"} only when its group differs from the immediately-preceding record's
	 * group, so the label is dropped on consecutive same-group members (a non-member, or a different
	 * group, resets the run). The grounding {@link RecordMapping} text always
	 * carries the full label, so citation verification is unchanged. Default (false) keeps the legacy
	 * every-member labelling that the small-model clustering signal relies on. Gated in production by
	 * {@code chartsearchai.serializer.dedupGroupLabels}.
	 *
	 * @param dedupGroupLabels whether to run-length de-dup the obs-group label on consecutive same-group members
	 */
	public PatientChart serialize(Patient patient, List<SerializedRecord> records, Set<String> focusUuids,
			boolean dedupGroupLabels) {
		return serialize(patient, records, focusUuids, dedupGroupLabels, false);
	}

	/**
	 * As {@link #serialize(Patient, List, Set, boolean)} but with the date-run compression
	 * switchable. {@code compressDateRuns=false} — what every shorter overload passes — renders every
	 * dated record's {@code "(date)"} label. {@code true} renders it on the first record of each
	 * same-date run only, which saves prompt tokens on charts clustering many records per date (#66)
	 * and costs the answer to a temporal question: a follow-on line reads exactly like an undated one
	 * (measured on the query-scoped slice, #74, and on the whole chart, issue #528 and ADR
	 * Decision 122). No production caller passes {@code true}; it is kept so the cost can be
	 * re-measured against a form that makes a follow-on distinguishable. The grounding
	 * {@link RecordMapping} text is identical either way (it always carries the date).
	 */
	public PatientChart serialize(Patient patient, List<SerializedRecord> records, Set<String> focusUuids,
			boolean dedupGroupLabels, boolean compressDateRuns) {
		StringBuilder sb = new StringBuilder();
		List<RecordMapping> mappings = new ArrayList<RecordMapping>();
		List<Integer> focusIndices = new ArrayList<Integer>();

		// querystore indexes the patient itself as a citable "patient" record (name, sex, birthdate,
		// identifiers — see querystore's PatientRecordSerializer), so when one is present the demographics
		// already live in a numbered, citable record. Prepending the computed header too would duplicate
		// them and, worse, place an un-numbered "Patient: ..." line directly above [1], where small models
		// misattribute it to record [1] (e.g. citing an allergy for the patient's sex). Fall back to the
		// computed header only when no patient record is present — e.g. a nameless patient, which
		// PatientRecordSerializer skips, yielding no querystore document.
		if (!hasPatientRecord(records)) {
			appendDemographics(sb, patient);
		}

		// Date-run compression, when a caller opts in: render a record's "(date)" only when it differs
		// from the immediately preceding record's date. It saves ~7 tokens per same-date follow-on, and it
		// LOSES information for the model: a follow-on looks exactly like an undated record, nothing in
		// DEFAULT_SYSTEM_PROMPT says a dateless line inherits a date, and the model reads it as having
		// none (issue #528). So every production path renders every date; see the overload's javadoc.
		String previousDateLabel = null;
		String previousGroupUuid = null;
		for (int i = 0; i < records.size(); i++) {
			SerializedRecord record = records.get(i);
			int index = i + 1;
			String dateLabel = record.getDate() != null ? DateFormatUtil.formatDate(record.getDate()) : null;

			// Body = synonym-stripped text + live age. The obs-group (panel) label is computed SEPARATELY
			// below (not appended here) so the chart line can drop a repeated label while the grounding
			// mapping keeps it — everything after "[N] " EXCEPT the leading date and the trailing group label.
			StringBuilder body = new StringBuilder();
			body.append(trimTrailingZeroDecimals(ConceptNameUtil.stripSynonyms(record.getText())));
			// Age is the one demographic that must be computed live: baking it into querystore's
			// indexed patient record would go stale as the patient ages (the index carries only
			// birthdate). Merge the current age into that same citable line so "how old is the
			// patient?" answers directly instead of echoing a birthdate. No-op for non-patient records,
			// which never co-occur with a group label (a group member is never the patient record).
			appendLiveAge(body, record, patient);
			// The order-currency mark, for a drug-order record whose order the module could resolve.
			// Part of the BODY rather than a separate label so it reaches the chart line and the
			// grounding mapping by construction: they must not be able to disagree about whether the
			// model was told this prescription is in force.
			//
			// That is a statement about those two AGREEING, and it settles nothing about grounding.
			// RecordMapping.getText() is the citation verifier's embedding input and its Tier-2
			// entailment premise, so every drug-order record's premise is now ~5 tokens longer. The
			// effect on cosine has NOT been measured here, and the margin it would sit inside is
			// narrow — ChartSearchAiConstants records ~0.03 between supported and unrelated pairs on
			// the e5 embedder this deployment shape recommends. Treated as an open question rather
			// than a closed one; the PR records what was and was not measured end to end.
			body.append(orderCurrencyLabel(record));
			String bodyBase = body.toString();
			// Obs-group (e.g. lab-panel / vital-signs-set) membership label, " (part of: <panel>)" or "",
			// surfaced inline so the LLM can cluster atomic members of the same group. querystore carries
			// the group identity only in metadata, never in the doc text (ADR Decision 6).
			String groupLabel = groupMembershipLabel(record);

			// The RecordMapping the grounding verifier compares cited records against ALWAYS carries the
			// inline date AND the group label, even when the chart line below drops either as a run repeat:
			// the model can cite a date/panel it read from an earlier record in the run, so the verifier's
			// per-record view must still contain it. Grounding behaviour is therefore unchanged.
			String renderedText = dateLabelPrefix(dateLabel) + bodyBase + groupLabel;
			mappings.add(new RecordMapping(index, record.getResourceType(), record.getResourceUuid(),
					record.getDate(), renderedText, null, 0, record.getOrderActive(),
					record.getOrderStopDate()));

			// Chart line: show the date on every dated record, or, with compressDateRuns, only on the
			// first record of a same-date run (an undated record resets the run). With
			// dedupGroupLabels, run-length de-dup the group label the same way: render it only when this
			// record's group differs from the previous line's group (a non-member or a different group
			// resets the run), so every member's panel stays visible on its own line or the line directly
			// above. Measured saving is only ~2% of prompt tokens, and safe ONLY on E4B+ (the small E2B
			// model fails to cluster the thinned-label members — see GP_SERIALIZER_DEDUP_GROUP_LABELS).
			String currentGroupUuid = record.getObsGroupUuid();
			boolean dropGroupLabel = dedupGroupLabels && !groupLabel.isEmpty()
					&& currentGroupUuid != null && currentGroupUuid.equals(previousGroupUuid);
			sb.append("[").append(index).append("] ");
			if (dateLabel != null && (!compressDateRuns || !dateLabel.equals(previousDateLabel))) {
				sb.append(dateLabelPrefix(dateLabel));
			}
			sb.append(bodyBase);
			if (!dropGroupLabel) {
				sb.append(groupLabel);
			}
			sb.append("\n");
			previousDateLabel = dateLabel;
			previousGroupUuid = currentGroupUuid;

			if (focusUuids != null && focusUuids.contains(record.getResourceUuid())) {
				focusIndices.add(index);
			}
		}

		return new PatientChart(sb.toString(), Collections.unmodifiableList(mappings),
				Collections.unmodifiableList(focusIndices));
	}

	/**
	 * The {@code "(date) "} citation-label prefix for a record (or {@code ""} when undated). Single-sourced
	 * so the chart line and the grounding verifier's {@link RecordMapping} text can never diverge on date
	 * format: the mapping text uses it on every dated record, and so does the chart line unless a caller
	 * opts into date-run compression (see serialize) — but both render the date the same way.
	 */
	private static String dateLabelPrefix(String dateLabel) {
		return dateLabel == null ? "" : "(" + dateLabel + ") ";
	}

	/**
	 * Drops the value-lossless trailing {@code ".0"} OpenMRS adds to whole-number obs values, to save
	 * prompt tokens. Scoped by {@link #TRAILING_ZERO_DECIMAL} so only standalone numeric values are
	 * trimmed ({@code "988.0 cells" -> "988 cells"}); a {@code ".0"} inside a code or version is never
	 * touched, so the trim cannot change clinical meaning.
	 */
	private static String trimTrailingZeroDecimals(String text) {
		return TRAILING_ZERO_DECIMAL.matcher(text).replaceAll("$1");
	}

	/**
	 * Returns the obs-group label (e.g. {@code " (part of: Basic metabolic panel)"}) so co-grouped
	 * atomic records (a lab panel, a vital-signs set, an exam) are clusterable by the LLM, or {@code ""}
	 * when the record is not a group member or the group concept has no preferred name (nothing
	 * LLM-meaningful to show). The group's concept name carries the clinical term verbatim — we
	 * deliberately do not inject a fixed word like "panel", since OpenMRS models these uniformly as obs
	 * groups and the grouping is not always a lab panel. {@link SerializedRecord#getObsGroupUuid()} is
	 * the authoritative membership flag; the concept name is the label. Returned (not appended) so the
	 * caller can place it in the grounding mapping unconditionally while dropping it from the chart line
	 * on consecutive same-group members (the {@code dedupGroupLabels} path in
	 * {@link #serialize(Patient, List, Set, boolean)}).
	 */
	private static String groupMembershipLabel(SerializedRecord record) {
		if (record == null || record.getObsGroupUuid() == null) {
			return "";
		}
		String groupName = record.getObsGroupConceptName() == null
				? "" : record.getObsGroupConceptName().trim();
		return groupName.isEmpty() ? "" : " (part of: " + groupName + ")";
	}

	/**
	 * The order-currency label for a record ({@link #ACTIVE_ORDER_LABEL} /
	 * {@link #INACTIVE_ORDER_LABEL}, or {@link #scheduledOrderStatus} for an order that has not started),
	 * or {@code ""} when the module cannot say.
	 *
	 * <p>Silence is the whole guard, and it is why this reads a three-valued answer rather than a
	 * boolean. Several unrelated situations arrive here as {@code null} — enumerated once, on
	 * {@link SerializedRecord#getOrderActive()}, and not restated here so this javadoc cannot go stale
	 * as that list grows. What they share is the only thing this method needs: nothing is known, and
	 * rendering any of them as "no" would tell a clinician a prescription had ended on the strength of
	 * the module not knowing.
	 * That is the fail-closed hazard issue #317 names, and
	 * {@code PatientClinicalContext.contraindicationRecordsRead()} is the same distinction one layer
	 * along: a chart the module could not read is not a chart that records nothing.
	 */
	private static String orderCurrencyLabel(SerializedRecord record) {
		// An order that has not started carries no order-active mark, and says so rather than nothing
		// (issue #553) — SerializedRecord.orderStartDate.
		if (record != null && record.getOrderStartDate() != null) {
			return scheduledOrderStatus(record.getOrderStartDate());
		}
		if (record == null || record.getOrderActive() == null) {
			return "";
		}
		return record.getOrderActive().booleanValue() ? ACTIVE_ORDER_LABEL : INACTIVE_ORDER_LABEL;
	}

	/**
	 * Appends the patient's <em>current</em> age to querystore's {@code patient} demographics record line.
	 * Computed live from the {@link Patient} rather than read from the indexed text, because age changes
	 * over time while the index stores only birthdate. No-op for non-patient records or when age is unknown.
	 */
	private static void appendLiveAge(StringBuilder rendered, SerializedRecord record, Patient patient) {
		if (patient == null || record == null || !PATIENT_RESOURCE_TYPE.equals(record.getResourceType())) {
			return;
		}
		Integer age = patient.getAge();
		if (age != null) {
			rendered.append(" (").append(age).append(age == 1 ? " year old)" : " years old)");
		}
	}

	/**
	 * True if the chart already carries querystore's citable {@code patient} demographics record. When
	 * it does, the separately-computed demographics header would be a redundant — and
	 * misattribution-prone — duplicate, so {@link #serialize} omits it.
	 */
	private static boolean hasPatientRecord(List<SerializedRecord> records) {
		if (records == null) {
			return false;
		}
		for (SerializedRecord record : records) {
			if (record != null && PATIENT_RESOURCE_TYPE.equals(record.getResourceType())) {
				return true;
			}
		}
		return false;
	}

	private void appendDemographics(StringBuilder sb, Patient patient) {
		if (patient == null) {
			return;
		}
		Integer age = patient.getAge();
		String gender = patient.getGender();
		if (age == null && gender == null) {
			return;
		}
		sb.append("Patient: ");
		if (age != null) {
			sb.append(age).append("-year-old ");
		}
		if (gender != null) {
			sb.append("M".equalsIgnoreCase(gender) ? "Male" : "F".equalsIgnoreCase(gender) ? "Female" : gender);
		}
		sb.append("\n\n");
	}

	/**
	 * The serialized patient chart with numbered records, index mapping, and (in focus-hint
	 * prefilter mode) the 1-based indices of records the retrieval ranked highest by similarity.
	 * The {@link #getText()} bytes do not vary with the question — the focus indices are
	 * the per-query payload that rides alongside and is rendered at the end of the LLM prompt
	 * by {@code LlmProvider.buildUserMessage}. Question-independent is not time-independent: the
	 * bytes are a function of the patient and of their order status as read when the chart was
	 * assembled (issue #317), as they already were of the patient's current age.
	 */
	public static class PatientChart {

		private final String text;

		private final List<RecordMapping> mappings;

		private final List<Integer> focusIndices;

		// THE STAMPS START HERE — queryScoped, preFiltered, completeResourceTypes. Each records what
		// the BUILDER decided, so a later consumer reads the chart that was actually assembled
		// instead of re-deriving it from a global property that may since have changed.
		//
		// Adding a fourth? It must also be carried across DrugReferenceInjector.injectRecords, which
		// rebuilds this object from scratch to append its records — a fresh PatientChart defaults
		// every stamp to "not set", so a stamp that is not copied there is silently lost on any
		// question that matches the drug reference, and lost in the fail-OPEN direction. That has
		// been the failure twice: once for queryScoped (a slice persisted under a patient's KV
		// scope) and once for preFiltered (a focus-hinted prompt filed in the audit log as a plain
		// full chart, issue #178). Each stamp has a regression test in DrugReferenceInjectorTest;
		// a fourth needs one too.

		/** Whether this chart is a question-dependent query-scoped slice (set by the scoped
		 *  builder via {@link #markQueryScoped}) rather than the stable full chart. Carried ON
		 *  the chart so downstream KV decisions are made against the chart that was actually
		 *  built: re-reading the chartMode GP later can disagree with the read that built this
		 *  chart (a transient GP-read failure, or an operator flip mid-request), and persisting
		 *  a slice prompt under a patient's KV scope would purge their real full-chart entry. */
		private boolean queryScoped;

		/** Whether this chart carries the similarity focus hint the {@code embedding.preFilter}
		 *  global property turns on — the second of the two full-chart shapes, and only ever set on
		 *  a chart that is not {@link #queryScoped}. Carried ON the chart for the same reason that
		 *  flag is: the audit row naming which mode assembled a prompt has to follow the chart that
		 *  was built, and a later re-read of the GP can disagree with the read that built it. */
		private boolean preFiltered;

		/** The resource types this chart carries COMPLETELY — every record querystore holds of
		 *  that type for this patient. Only a query-scoped slice needs to state this: the full
		 *  chart carries everything by construction, so {@link #isCompleteFor} answers from
		 *  {@link #queryScoped} unless a slice has declared its scope. Stamped by the scoped
		 *  builder, for the same reason the queryScoped flag is: a consumer deciding whether a
		 *  record's ABSENCE is meaningful must read the chart that was built, not re-derive the
		 *  routing from the question. */
		private Set<String> completeResourceTypes = Collections.emptySet();

		/** The answer the drug-reference layer composed from its own findings for the question this
		 *  chart was built for, or {@code null} where it composed none (issue #469). NOT a builder stamp
		 *  and never carried across a rebuild: {@code DrugReferenceInjector} is the only writer and it
		 *  sets this on the chart it builds, which is the last one. */
		private String moduleAnswer;

		/** @see #getModuleAnswerSummary() */
		private String moduleAnswerSummary;

		/** @see #getListedDrugsWithNoActiveOrder() */
		private List<String> listedDrugsWithNoActiveOrder = Collections.<String> emptyList();

		/** @see #statesADose() */
		private boolean statesADose;

		/** @see #getUncheckedWordStatement() */
		private String uncheckedWordStatement;

		/** @see #getQuestionSubstances() */
		private Set<Object> questionSubstances = Collections.emptySet();

		/** @see #asksOnlyAboutADrugsRecord() */
		private boolean asksOnlyAboutADrugsRecord;

		/** @see #namesAGroupOfHersNotAskedOf() */
		private boolean namesAGroupOfHersNotAskedOf;

		/** @see #getQuestionAsRead() */
		private String questionAsRead;

		/** @see #getFindingsBearingOnTheQuestion() */
		private Set<String> findingsBearingOnTheQuestion;

		/** @see #getFindingsAsStated() */
		private Map<String, Object> findingsAsStated = Collections.emptyMap();

		/** @see #asksWhatADrugDoesToHer() */
		private boolean asksWhatADrugDoesToHer;

		private boolean screenedHerOrders;

		/** @see #getNamedClassAtcGroup() */
		private String namedClassAtcGroup;

		/** @see #getWithheldTypes() */
		private Set<String> withheldTypes = Collections.emptySet();

		/** @see #getOrdersInTheNamedClass() */
		private List<String> ordersInTheNamedClass;

		/** @see #getNamedAsAsked() */
		private List<NamedAsAsked> namedAsAsked = Collections.<NamedAsAsked> emptyList();

		/** @see #getHistoryQuestionDrugRows() */
		private List<String> historyQuestionDrugRows = Collections.<String> emptyList();

		/** @see #getDrugsAlreadyOrdered() */
		private List<AlreadyOrderedDrug> drugsAlreadyOrdered = Collections.<AlreadyOrderedDrug> emptyList();

		/** @see #getProposalOwnOrderFindingLines() */
		private Map<Integer, String> proposalOwnOrderFindingLines = Collections.<Integer, String> emptyMap();

		/** @see #getOrderRecordNumbers() */
		private Map<String, Integer> orderRecordNumbers = Collections.<String, Integer> emptyMap();

		public PatientChart(String text, List<RecordMapping> mappings) {
			this(text, mappings, Collections.<Integer>emptyList());
		}

		public PatientChart(String text, List<RecordMapping> mappings, List<Integer> focusIndices) {
			this.text = text;
			this.mappings = mappings;
			this.focusIndices = focusIndices == null ? Collections.<Integer>emptyList() : focusIndices;
		}

		/**
		 * The chart as the model reads it. Where QueryStore withheld record types the asking user
		 * cannot read, the text opens by naming them, so the model says those records are not visible
		 * to this user rather than that the patient has none (ADR Decision 91's rule: a chart the module
		 * could not read is not a chart that records nothing).
		 */
		public String getText() {
			return getWithheldTypesNotice() + text;
		}

		/** The chart's records as rendered, without the withheld-types opening: what a rebuild extends. */
		public String getRecordsText() {
			return text;
		}

		/** The withheld-types opening {@link #getText()} carries, or an empty string when nothing was withheld. */
		public String getWithheldTypesNotice() {
			return withheldTypes.isEmpty() ? "" : withheldTypesNote(withheldTypes);
		}

		/** The opening line {@link #getText()} gives a chart with withheld types, the types in sorted order. */
		public static String withheldTypesNote(Set<String> types) {
			List<String> labels = new ArrayList<String>();
			for (String type : new java.util.TreeSet<String>(types)) {
				labels.add(type.replace('_', ' '));
			}
			return "Not visible to this user: their account cannot read " + String.join(", ", labels)
					+ " records, so this chart carries none of them. Do not say the patient has none; say they"
					+ " are not visible to this user.\n\n";
		}

		public List<RecordMapping> getMappings() {
			return mappings;
		}

		public List<Integer> getFocusIndices() {
			return focusIndices;
		}

		/** Marks this chart as a query-scoped slice. Called by the scoped chart builder, and again by
		 *  {@code DrugReferenceInjector} when it rebuilds the chart to append injected records —
		 *  a rebuild that dropped the stamp would silently turn a slice into something downstream
		 *  reads as a full chart. */
		public void markQueryScoped() {
			this.queryScoped = true;
		}

		/** True when this chart is a question-dependent query-scoped slice — the authoritative,
		 *  race-free signal for KV decisions (see the field note). */
		public boolean isQueryScoped() {
			return queryScoped;
		}

		/** Marks this chart as carrying the preFilter focus hint. Called by the full-chart builder
		 *  from the same {@code usePreFilter} it dispatched on, and again by
		 *  {@code DrugReferenceInjector} on its rebuilt chart — a rebuild that dropped the stamp
		 *  would file a focus-hinted prompt in the audit log as a plain full chart. */
		public void markPreFiltered() {
			this.preFiltered = true;
		}

		/** True when this chart carries the preFilter focus hint — the race-free signal for which of
		 *  the two full-chart shapes assembled it, and (with {@link #isQueryScoped()}) what
		 *  {@code ChartBuildingStrategy.searchModeLabel} names in the audit row. */
		public boolean isPreFiltered() {
			return preFiltered;
		}

		/** Declares the resource types this chart carries completely. Called by the scoped chart
		 *  builder with the typed scope it filtered on, and again by {@code DrugReferenceInjector}
		 *  on its rebuilt chart (via {@link #getCompleteResourceTypes}) for the same reason
		 *  {@link #markQueryScoped} is. A null/empty set declares nothing. */
		public void markCompleteFor(Set<String> resourceTypes) {
			this.completeResourceTypes = resourceTypes == null || resourceTypes.isEmpty()
					? Collections.<String>emptySet()
					: Collections.unmodifiableSet(new HashSet<String>(resourceTypes));
		}

		/**
		 * True when this chart carries every record of {@code resourceType} that was RETRIEVED for
		 * this patient — so a record's ABSENCE from it is informative (nothing here dropped it on
		 * purpose) rather than merely out of scope.
		 *
		 * <p>A statement about this chart, deliberately, not about the index. A scoped slice built at
		 * querystore's ES chart cap declares completeness even though the fetch itself dropped the
		 * older tail, so absence can mean "the retrieved chart lacks it" as well as "the index lacks
		 * it". That is the contract the consumers this exists for need — they repair the chart the
		 * ANSWER is grounded in, and at the cap it genuinely lacks the record — but it means a caller
		 * must not report absence as an indexing defect without hedging. See
		 * {@code QueryStoreChartBuilder.buildScoped}, which explains why suppressing the stamp there
		 * would be the wrong fix.
		 *
		 * <p>A full chart is complete for every type by construction, which is why only the scoped
		 * builder stamps anything: a mode that fetches the whole chart cannot forget to. A
		 * query-scoped slice is complete only for the types it declared via
		 * {@link #markCompleteFor} — a slice omits everything outside its typed scope by design, so
		 * absence there carries no information, and a consumer reading it as drift would fire on
		 * almost every query.
		 *
		 * <p>Ask this only of a chart from the chart-assembly entry point
		 * ({@code ChartBuildingStrategy.buildChart}). The progressive-reasoning preview's focused
		 * top-K chart is neither of those shapes and declares nothing, so it would answer as a full
		 * chart; nothing consults it, and nothing should.
		 */
		public boolean isCompleteFor(String resourceType) {
			return !queryScoped || completeResourceTypes.contains(resourceType);
		}

		/** Records the answer {@code DrugReferenceInjector} composed from its own findings — issue
		 *  #469, and that class is the only production caller. Test support clears it to stand for the property
		 *  being off ({@code DrugReferenceTestSupport.withTheModelAnswering}). */
		public void markModuleAnswer(String answer) {
			this.moduleAnswer = answer;
		}

		/**
		 * The answer the drug-reference layer composed from its own records, each cited by its record
		 * number in this chart, or {@code null} where the question is not one it resolved —
		 * issue <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/469">#469</a>.
		 * Which questions those are is {@code DrugReferenceInjector.answersFromFindings}'s, and it
		 * composes one only with {@code chartsearchai.drugSafety.answerFromFindings} on; where this is
		 * non-null, {@code LlmInferenceService} asks no model.
		 */
		public String getModuleAnswer() {
			return moduleAnswer;
		}

		/** Records the bottom line {@code DrugReferenceInjector} opened its composed answer with — ADR Decision 517, and
		 *  that class is the only production caller. */
		public void markModuleAnswerSummary(String summary) {
			this.moduleAnswerSummary = summary;
		}

		/**
		 * The one sentence the module's composed answer opens with that a client shows, the rest of the answer collapsed
		 * under it — ADR Decision 517 — or {@code null} where the answer opens with none, and is shown whole. Always the
		 * answer's own first line, written where the answer is composed and never read back off its words.
		 */
		public String getModuleAnswerSummary() {
			return moduleAnswerSummary;
		}

		/** @see #getModuleAnswerLinesStatedWhole() */
		private java.util.Set<String> moduleAnswerLinesStatedWhole = java.util.Collections.emptySet();

		/** Records the lines of the composed answer its summary states whole — ADR Decision 560, and {@code
		 *  DrugReferenceInjector} is the only production caller. */
		public void markModuleAnswerLinesStatedWhole(java.util.Set<String> lines) {
			this.moduleAnswerLinesStatedWhole = java.util.Collections.unmodifiableSet(
				new java.util.LinkedHashSet<String>(lines));
		}

		/**
		 * The lines of the composed answer that {@link #getModuleAnswerSummary()} states whole — every word, and every marker
		 * on the words it cited — so a client is not shown them again under it (ADR Decision 560). Written where the summary
		 * is composed and never read back off its words: whether a line is stated whole is decided by the code that states
		 * it. Empty where there is no summary, or it states no line whole.
		 */
		public java.util.Set<String> getModuleAnswerLinesStatedWhole() {
			return moduleAnswerLinesStatedWhole;
		}

		/** @see #moduleAnswerDetailsStateLimits() */
		private boolean moduleAnswerDetailsStateLimits;

		/** Records whether what is under the composed answer's first sentence says what the check did not cover — ADR
		 *  Decision 519, and {@code DrugReferenceInjector} is the only production caller. */
		public void markModuleAnswerDetailsStateLimits(boolean statesLimits) {
			this.moduleAnswerDetailsStateLimits = statesLimits;
		}

		/**
		 * Whether the lines under {@link #getModuleAnswerSummary()} include one saying what the check did not cover — ADR
		 * Decision 519 — so a client may label what it collapses as details and limits rather than details alone.
		 * {@code false} where there is no summary.
		 */
		public boolean moduleAnswerDetailsStateLimits() {
			return moduleAnswerDetailsStateLimits;
		}

		/** Records the drugs the question lists that her chart holds no active order for — issue #515, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markListedDrugsWithNoActiveOrder(List<String> names) {
			this.listedDrugsWithNoActiveOrder = names == null || names.isEmpty() ? Collections.<String> emptyList()
					: Collections.unmodifiableList(new ArrayList<String>(names));
		}

		/**
		 * The drugs a question listing the patient's medications named before the drug it proposes, that her
		 * chart holds no active order for, each as the drug-safety layer names it — issue
		 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>. Empty, never
		 * null, on every chart the injector did not state them on, which is every question not of that shape
		 * and every chart whose orders the module could not read or resolve in full; which ones those are is
		 * {@code DrugSafetyValidator.listedWithNoActiveOrder}'s. {@code LlmInferenceService} states them after
		 * the answer.
		 */
		public List<String> getListedDrugsWithNoActiveOrder() {
			return listedDrugsWithNoActiveOrder;
		}

		/** Records whether the question states a dose of the drug it asks about — ADR Decision 274, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markStatesADose(boolean statesADose) {
			this.statesADose = statesADose;
		}

		/** Records that no interaction check was run for a word in the question's drug place that the drug data neither
		 *  recognises nor finds a near name for — ADR Decision 384, and {@code DrugReferenceInjector} is the only caller. */
		public void markUncheckedWordStatement(String statement) {
			this.uncheckedWordStatement = statement;
		}

		/**
		 * The statement that no interaction check was run for a word standing in the question's drug place which the drug
		 * data neither recognises nor finds a near name for — ADR Decision 384 — or {@code null}. The question took the chart
		 * answer; {@code LlmInferenceService} states this after it.
		 */
		public String getUncheckedWordStatement() {
			return uncheckedWordStatement;
		}

		/** Records the substances the question names — ADR Decision 387, and {@code DrugReferenceInjector} is the only
		 *  caller. */
		public void markQuestionSubstances(Set<Object> substances) {
			this.questionSubstances = substances == null ? Collections.<Object> emptySet()
					: Collections.unmodifiableSet(new LinkedHashSet<Object>(substances));
		}

		/** Records whether the screen of her orders ran for the question — {@code QuestionSafetyCheckRequest.screensHerOrders}'s
		 *  own answer, ADR Decision 489, and {@code DrugReferenceInjector} is the only caller. */
		public void markScreenedHerOrders(boolean screened) {
			this.screenedHerOrders = screened;
		}

		/** Whether the screen of her orders ran for the question (ADR Decision 489): where it did not, and the question
		 *  names no drug, {@code LlmInferenceService} asks the model whether it asks about her drugs' safety. False on
		 *  every chart the injector returned without stamping, which is one that resolved nothing to state. */
		public boolean screenedHerOrders() {
			return screenedHerOrders;
		}

		/** Records that the question named a drug only to ask of its record in her chart — ADR Decision 399, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markAsksOnlyAboutADrugsRecord() {
			this.asksOnlyAboutADrugsRecord = true;
		}

		/** Whether the question named a drug only to ask of its record in her chart — when it was started, whether it was
		 *  stopped (ADR Decision 399): it asks nothing of drug safety, and no chip answers it. */
		public boolean asksOnlyAboutADrugsRecord() {
			return asksOnlyAboutADrugsRecord;
		}

		/** Records that the question names a group of her medications the module does not answer it over — ADR Decision 637,
		 *  and {@code DrugReferenceInjector} is the only caller. */
		public void markNamesAGroupOfHersNotAskedOf() {
			this.namesAGroupOfHersNotAskedOf = true;
		}

		/** Whether the question names a group of her medications — "his BP meds" — and asks of something the screen of all
		 *  her medications does not answer (ADR Decision 637): no reading of it runs that screen. */
		public boolean namesAGroupOfHersNotAskedOf() {
			return namesAGroupOfHersNotAskedOf;
		}

		/** Records the question as the drug-safety layer read it, where that differs from what was asked — ADR Decision 644,
		 *  and {@code DrugReferenceInjector} is the only caller. */
		public void markQuestionAsRead(String question) {
			this.questionAsRead = question;
		}

		/** The question as the drug-safety layer read it — "Do his ARVs interact with his TB drugs?" of "Do his ARVs interact
		 *  with TB drugs?" asked of a patient on TB drugs (ADR Decision 640) — or {@code null} where it read the question as
		 *  asked. What reads the question after the injection reads this one, so the chips of what the answer states are
		 *  published (ADR Decision 644). */
		public String getQuestionAsRead() {
			return questionAsRead;
		}

		/** Records that the question asks what one drug does to her — ADR Decision 613, and {@code DrugReferenceInjector} is
		 *  the only caller. */
		public void markAsksWhatADrugDoesToHer() {
			this.asksWhatADrugDoesToHer = true;
		}

		/** Whether the question names one drug and asks what it does to her — an effect it causes, a reason other than an
		 *  interaction to stop it (ADR Decision 613): its findings are then put to the model to judge which bear on it. */
		public boolean asksWhatADrugDoesToHer() {
			return asksWhatADrugDoesToHer;
		}

		/** Records the findings that bear on the question — those the model judged to bear on a question asking what one
		 *  drug does to her (ADR Decision 613), or those the module's answer about two drugs' interaction states (ADR
		 *  Decision 615); {@code DrugReferenceInjector} is the only caller. */
		public void markFindingsBearingOnTheQuestion(Set<String> details) {
			this.findingsBearingOnTheQuestion = Collections.unmodifiableSet(new HashSet<String>(details));
		}

		/**
		 * The details of the findings that bear on the question, which are the only chips published: those the model judged
		 * to bear on a question asking what one drug does to her, the only findings its prompt carries too (ADR Decision
		 * 613), or those the module's answer about two drugs' interaction states (ADR Decision 615). {@code null} where no
		 * such statement was made, and then every finding stands as before. An empty set is a judgement that none bears on
		 * it.
		 */
		public Set<String> getFindingsBearingOnTheQuestion() {
			return findingsBearingOnTheQuestion;
		}

		/** Records, by each finding's detail, the finding as the module's answer stated it, over fewer of her orders than it
		 *  names (ADR Decision 633); {@code DrugReferenceInjector} is the only caller. Untyped here so this package names no
		 *  drug-safety type: {@code DrugReferenceInjector.asStated} is its one reader. */
		public void markFindingsAsStated(Map<String, Object> stated) {
			this.findingsAsStated = Collections.unmodifiableMap(new HashMap<String, Object>(stated));
		}

		/** @see #markFindingsAsStated; never null */
		public Map<String, Object> getFindingsAsStated() {
			return findingsAsStated;
		}

		/** The substances the question names, as the drug data keys them — ADR Decision 387 — or empty where it names none:
		 *  a chip about none of them answers nothing it asks, and is not published. */
		public Set<Object> getQuestionSubstances() {
			return questionSubstances;
		}

		/**
		 * Whether the question states a dose beside the drug it asks about ({@code QueryScopeRouter.statesADose}) — ADR
		 * Decision 274. {@code LlmInferenceService} says after the answer that the dose was not checked where the
		 * dataset publishes no dose ceiling. False on every chart the injector did not stamp.
		 */
		public boolean statesADose() {
			return statesADose;
		}

		/** Records the ATC group of the class the question names, where that group IS the class, and which of her orders
		 *  the data files there — ADR Decision 275, and {@code DrugReferenceInjector} is the only caller. */
		public void markOrdersInTheNamedClass(String atcGroup, List<String> orders) {
			this.namedClassAtcGroup = atcGroup;
			this.ordersInTheNamedClass = atcGroup == null || orders == null ? null
					: Collections.unmodifiableList(new ArrayList<String>(orders));
		}

		/** The ATC group of the drug class the question names, where that group IS the class (statins {@code C10AA}, ACE
		 *  inhibitors {@code C09AA}, proton pump inhibitors {@code A02BC}) — ADR Decision 275 — or {@code null}. */
		public String getNamedClassAtcGroup() {
			return namedClassAtcGroup;
		}

		/**
		 * Her active orders the data files under {@link #getNamedClassAtcGroup()}, each as the statement names it — ADR
		 * Decision 275. Empty is a statement that none of hers is, made only where every order was read and identified;
		 * {@code null} is no statement. {@code LlmInferenceService} states it after the answer.
		 */
		public List<String> getOrdersInTheNamedClass() {
			return ordersInTheNamedClass;
		}

		/** Records the drugs the question names by a name the label the module prints for them is not built from — ADR
		 *  Decision 277, and {@code DrugReferenceInjector} is the only caller. */
		public void markNamedAsAsked(List<NamedAsAsked> named) {
			this.namedAsAsked = named == null || named.isEmpty() ? Collections.<NamedAsAsked> emptyList()
					: Collections.unmodifiableList(new ArrayList<NamedAsAsked>(named));
		}

		/**
		 * The drugs the question names by a name the label the module prints for them is not built from — "glibenclamide",
		 * which the knowledge base labels Glyburide — ADR Decision 277. {@code LlmInferenceService} says after an answer
		 * using the data's name which drug it is. Empty on every chart the injector did not stamp.
		 */
		public List<NamedAsAsked> getNamedAsAsked() {
			return namedAsAsked;
		}

		/** Records the reference rows of the drug a question asks whether she has ever taken — ADR Decision 151, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markHistoryQuestionDrugRows(List<String> rowIds) {
			this.historyQuestionDrugRows = rowIds == null || rowIds.isEmpty() ? Collections.<String> emptyList()
					: Collections.unmodifiableList(new ArrayList<String>(rowIds));
		}

		/**
		 * The ids of every reference row of the drug the question asks whether she has ever taken
		 * ({@code QueryScopeRouter.asksWhetherSheHasTakenADrug}) — ADR Decision 151. Empty, never null, on every
		 * other question. {@code LlmInferenceService} publishes no interaction chip about giving that drug beside
		 * such a question; {@code DrugReferenceInjector.isAboutGivingTheDrugAHistoryQuestionNames} is the test.
		 */
		public List<String> getHistoryQuestionDrugRows() {
			return historyQuestionDrugRows;
		}

		/** Records the line each finding about the drug the question proposes against one of her orders states —
		 *  ADR Decision 147, and {@code DrugReferenceInjector} is the only caller. */
		public void markProposalOwnOrderFindingLines(Map<Integer, String> lines) {
			this.proposalOwnOrderFindingLines = lines == null || lines.isEmpty() ? Collections.<Integer, String> emptyMap()
					: Collections.unmodifiableMap(new LinkedHashMap<Integer, String>(lines));
		}

		/**
		 * The injected findings about the drug the question proposes against one of this patient's own active
		 * orders, each by its record number, in chart order, with the line a client reads for it: the finding's
		 * first sentence and any sentence saying its significance is unknown — ADR Decision 147. Empty, never
		 * null, on every chart the injector stated none on. {@code LlmInferenceService} states, after a model's
		 * answer, those the answer does not cite.
		 */
		public Map<Integer, String> getProposalOwnOrderFindingLines() {
			return proposalOwnOrderFindingLines;
		}

		/** Records the record number each of her active orders' displays IS — ADR Decision 168, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markOrderRecordNumbers(Map<String, Integer> numbers) {
			this.orderRecordNumbers = numbers == null || numbers.isEmpty() ? Collections.<String, Integer> emptyMap()
					: Collections.unmodifiableMap(new LinkedHashMap<String, Integer>(numbers));
		}

		/**
		 * The record number of each of this patient's active orders, keyed by the order's display, where one
		 * record is unambiguously that order — {@code DrugReferenceInjector.orderRecordNumbers}' rule, which
		 * numbers no display two orders share or a record two orders could be. Empty, never null, on every chart
		 * the injector numbered none on. {@code ConflictingOrderStatement} cites them after a model's answer (ADR
		 * Decision 168), which no model reads, so {@code chartsearchai.drugSafety.citeOrderRecords} does not gate
		 * them — that flag decides what the MODEL reads (ADR Decision 77).
		 */
		public Map<String, Integer> getOrderRecordNumbers() {
			return orderRecordNumbers;
		}

		/** Records the drugs the question proposes that her active orders already carry — issue #548, and
		 *  {@code DrugReferenceInjector} is the only caller. */
		public void markDrugsAlreadyOrdered(List<AlreadyOrderedDrug> drugs) {
			this.drugsAlreadyOrdered = drugs == null || drugs.isEmpty() ? Collections.<AlreadyOrderedDrug> emptyList()
					: Collections.unmodifiableList(new ArrayList<AlreadyOrderedDrug>(drugs));
		}

		/**
		 * The drugs the question PROPOSES that the patient's own active orders already carry, each with the
		 * orders it is in — issue
		 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/548">#548</a>. One entry per
		 * finding the drug-safety layer raised to say so on this chart's question, and nothing else: which
		 * findings those are is {@code DrugSafetyValidator.alreadyInSeveralOrders}'. Empty, never null, on
		 * every other chart. {@code LlmInferenceService} hands it to {@code LlmProvider}, which states it in
		 * a clause after the question.
		 */
		public List<AlreadyOrderedDrug> getDrugsAlreadyOrdered() {
			return drugsAlreadyOrdered;
		}

		/** The types declared via {@link #markCompleteFor}, so a caller rebuilding this chart can
		 *  carry the declaration across; empty on a full chart, which needs none. */
		public Set<String> getCompleteResourceTypes() {
			return completeResourceTypes;
		}

		/** Records the resource types QueryStore withheld because the asking user holds no read
		 *  privilege for them. Called by the chart builder off the chart read or slice, and again by
		 *  {@code DrugReferenceInjector} on its rebuilt chart, for the reason {@link #markQueryScoped}
		 *  is. A null or empty set withholds nothing. */
		public void markWithheldTypes(Set<String> types) {
			this.withheldTypes = types == null || types.isEmpty() ? Collections.<String>emptySet()
					: Collections.unmodifiableSet(new java.util.TreeSet<String>(types));
		}

		/** The resource types withheld from the asking user, sorted; empty when none were. */
		public Set<String> getWithheldTypes() {
			return withheldTypes;
		}
	}

	/**
	 * A drug the question names by a name the label the module prints for it is not built from —
	 * {@link PatientChart#getNamedAsAsked()} (ADR Decision 277).
	 */
	public static final class NamedAsAsked {

		private final String asAsked;

		private final String dataLabel;

		private final String dataName;

		/**
		 * @param asAsked the name as the question writes it
		 * @param dataLabel the label the module prints for the drug — its chips' and its own answers'
		 * @param dataName the knowledge base's own name for it, which that label opens with
		 */
		public NamedAsAsked(String asAsked, String dataLabel, String dataName) {
			this.asAsked = asAsked;
			this.dataLabel = dataLabel;
			this.dataName = dataName;
		}

		public String getAsAsked() {
			return asAsked;
		}

		public String getDataLabel() {
			return dataLabel;
		}

		public String getDataName() {
			return dataName;
		}
	}

	/**
	 * A drug the question proposes and the active orders it is already in, as the drug-safety finding
	 * saying so names them — {@link PatientChart#getDrugsAlreadyOrdered()} (issue #548).
	 */
	public static final class AlreadyOrderedDrug {

		private final String drug;

		private final List<String> orders;

		private final int orderCount;

		private final int prescriptionCount;

		private final String consequence;

		/**
		 * @param drug the drug as the finding names it
		 * @param orders the orders as the finding names them, in its order: each display once, followed by
		 *        the count of orders carrying it where that is more than one
		 * @param orderCount how many active orders those labels stand for
		 * @param consequence what adding the drug would duplicate, in the words the clause after the question
		 *        states and a one-order finding's sentence ends with ({@code DrugSafetyValidator.consequenceOfAdding})
		 */
		public AlreadyOrderedDrug(String drug, List<String> orders, int orderCount, String consequence) {
			this(drug, orders, orderCount, orderCount, consequence);
		}

		/**
		 * As {@link #AlreadyOrderedDrug(String, List, int, String)}, where those orders are fewer prescriptions (ADR
		 * Decision 663).
		 *
		 * @param prescriptionCount how many prescriptions those orders are — fewer than {@code orderCount} where some are
		 *        repeat orders of one ({@code DrugSafetyValidator.prescriptionCount})
		 */
		public AlreadyOrderedDrug(String drug, List<String> orders, int orderCount, int prescriptionCount,
				String consequence) {
			this.drug = drug;
			this.orders = Collections.unmodifiableList(new ArrayList<String>(orders));
			this.orderCount = orderCount;
			this.prescriptionCount = prescriptionCount;
			this.consequence = consequence;
		}

		public String getDrug() {
			return drug;
		}

		public List<String> getOrders() {
			return orders;
		}

		/** How many active orders {@link #getOrders()} stands for — more than its size where two orders
		 *  share one display. */
		public int getOrderCount() {
			return orderCount;
		}

		/** How many prescriptions those orders are (ADR Decision 663). One where the orders are repeat orders of one
		 *  prescription, which only the proposal would duplicate. */
		public int getPrescriptionCount() {
			return prescriptionCount;
		}

		/** What adding the drug would duplicate — the orders, or where one of them may carry another
		 *  substance, the drug they carry (review round 3 of PR #554). Written beside the finding's sentence,
		 *  so the clause after the question and a one-order finding cannot state two consequences. */
		public String getConsequence() {
			return consequence;
		}

		@Override
		public boolean equals(Object other) {
			if (!(other instanceof AlreadyOrderedDrug)) {
				return false;
			}
			AlreadyOrderedDrug that = (AlreadyOrderedDrug) other;
			return drug.equals(that.drug) && orders.equals(that.orders) && orderCount == that.orderCount
					&& prescriptionCount == that.prescriptionCount && consequence.equals(that.consequence);
		}

		@Override
		public int hashCode() {
			return 31 * (31 * (31 * drug.hashCode() + orders.hashCode()) + orderCount) + consequence.hashCode();
		}

		// No toString: it would render the names of this patient's medications, and a diagnostic log line
		// may carry none (issue #439).
	}

	/**
	 * Maps a sequential index used in the LLM prompt back to the OpenMRS resource.
	 *
	 * <p>{@link #getText()} is the record's content — the part the LLM reads and may quote. The other
	 * accessors are <em>about</em> the record rather than part of it, and {@link #getSource()},
	 * {@link #getWithheldInteractions()} and {@link #getDerivedFrom()} are deliberately kept off the
	 * text: anything inside it is quotable, and a model told to cite records recited the module's own
	 * truncation counter and dataset attribution into a clinician-facing answer (issue #117). Anything
	 * of that kind therefore travels as its own field, never as prose — whether a client renders it
	 * beside the citation (the first two) or the module reads it back to decide what to publish (the
	 * third).
	 *
	 * <p>{@link #getFindingSeverity()} is carried only where the rendered text states it too, since
	 * an answer cannot have dropped a word the record never gave it (issue #337). It is beside the
	 * record so a consumer need not parse for it — which is exactly {@link #getOrderActive()}'s rule
	 * (issue #317: never re-derive it, and in particular never from the rendered text), and that
	 * field is in both places as well, {@code orderCurrencyLabel} rendering it into the body. So is
	 * {@link #getDate()}. "Never as prose" is a rule about metadata the model has no business
	 * reciting, which none of those three is.
	 *
	 * <p>{@link #getDosingCeilings()} (issue #276) is the exception to "about the record rather than
	 * part of it": it is a COPY of numbers {@link #getText()} itself states, carried so that a
	 * post-answer check can compare the answer against them without parsing that text — the one
	 * field here that DUPLICATES part of the text rather than describing it or standing beside it.
	 * {@link #getOrderDrugNamed()} below is the one that describes it, and the two claims are about
	 * different things. It is never rendered FROM: the text is written first and this collected from
	 * what was written.
	 *
	 * <p>{@link #getOrderDrugNamed()} (issue #294) is a fourth of the kind the module reads back to
	 * decide what to publish, and the one that says something about {@link #getText()} rather than
	 * standing beside it: whether that text names the drug of the order it is about. It is never
	 * rendered, and a reader must not look for it in the prose — deciding it from the text is exactly
	 * what {@link #getOrderActive()}'s rule forbids, for the same reason.
	 *
	 * <p>{@link #getFindingPartners()} (issue #516) is carried beside the record for
	 * {@link #getFindingSeverity()}'s reason: the finding's text names those orders, and a consumer
	 * reads them here rather than parsing for them. {@link #getFindingBridgeNames()} (issue #514) is
	 * carried for the same reason.
	 */
	public static class RecordMapping {

		private final int index;

		private final String resourceType;

		private final String resourceUuid;

		private final Date date;

		private final String text;

		private final String source;

		private final int withheldInteractions;

		/**
		 * Whether the {@code Order} this record was serialized from is in force right now, or
		 * {@code null} when the module cannot say — the structural half of the label the chart line
		 * carries, and the form a consumer reads rather than re-deriving from prose (issue #317).
		 * See {@code SerializedRecord.getOrderActive()} for why the {@code null} cases are one answer.
		 */
		private final Boolean orderActive;

		/**
		 * When the {@code Order} this record was serialized from stopped being in force, or
		 * {@code null} where the module states no such date — the structural form a consumer reads
		 * rather than looking for a date in {@link #getText()} (issue #315).
		 *
		 * <p>Written in exactly ONE place, {@code QueryStoreChartBuilder.toSerializedRecords}, beside
		 * {@link #orderActive} and off the same one authoritative order read, and pinned there by
		 * {@code ArchitectureGuardTest.theOrderStopDateStampIsWrittenInOnePlace}. That guard is over
		 * {@code SerializedRecord}; what holds every other API-module class to a null here is
		 * {@code ArchitectureGuardTest.theOrderStopDateReachesAMappingFromTheSerializerAlone} (issue #432),
		 * within the limits its javadoc states.
		 * {@code SerializedRecord.orderStopDate} is canonical for what it is and for the asymmetry that
		 * is its contract; pointed at rather than restated, so this javadoc cannot go stale against it.
		 */
		private final Date orderStopDate;

		/**
		 * The rating an injected {@code safety_finding} states, where an answer stating that finding
		 * ought to state the rating too — {@code null} on every other record, and on a finding whose
		 * rating has no word worth requiring (issue #337). Written in exactly ONE place,
		 * {@code DrugReferenceInjector}'s finding mapping, off {@code SafetyWarning.getSeverity()}
		 * through {@code DrugSafetyValidator.statableRating}, which is canonical for which ratings
		 * answer null and why. Never re-derived from {@link #getText()}: a knowledge-base mechanism
		 * can itself contain a rating word.
		 */
		private final String findingSeverity;

		/**
		 * Whether an injected {@code safety_finding}'s strength clause states a reason to withhold the
		 * drug — or, for her own medication, to change it — rather than a caution: {@code TRUE} or
		 * {@code FALSE} on such a record, {@code null} on every other record and on a finding stating no
		 * clause (issue #515). Written in exactly ONE place, {@code DrugReferenceInjector}'s finding
		 * mapping, off the clause {@code renderFinding} appended to this very record, so it answers what
		 * the model READ. Never re-derived from {@link #getText()} or from {@link #getFindingSeverity()}:
		 * a folded or an unrated finding withholds on a rating that says otherwise or says nothing.
		 */
		private final Boolean findingWithholds;

		/**
		 * Whether an injected {@code safety_finding} carries NO rating of its own: {@code TRUE} where the
		 * finding has none — its record says so, in {@code DrugReferenceInjector.FINDING_NO_SEVERITY} ("No
		 * severity is rated for this finding.") or, for a condition-mediated finding, in its detail's own
		 * last clause — {@code FALSE} on a finding that carries a rating, {@code null} on every record that
		 * is not a finding (issue #560). Written in exactly ONE place, {@code DrugReferenceInjector}'s
		 * finding mapping, off {@code DrugReferenceInjector.carriesNoRating}. Never re-derived from
		 * {@link #getText()}, and never from {@link #getFindingSeverity()} being null — that also answers
		 * for a rating {@code DrugSafetyValidator.statableRating} declines and for a rating the record does
		 * not state, and a finding in either case does carry a rating.
		 */
		private final Boolean findingUnrated;

		/**
		 * The ids of every reference row of the substance an injected {@code safety_finding} is about —
		 * its SUBJECT as the arm that raised it named it, both drugs of a question-pair finding, and every
		 * substance a finding that her orders share substances names ({@code SafetyWarning.subjectRows()}) —
		 * empty on
		 * every other record and on a finding whose chip carries none (issue #515). Written in
		 * exactly ONE place, {@code DrugReferenceInjector}'s finding mapping. Never re-derived from the
		 * record's {@code resourceKey}, whose drug half is a printed label and not a substance name.
		 */
		private final List<String> findingSubjectRows;

		/**
		 * The active orders an injected {@code safety_finding} names, as its chip names them — empty on
		 * every other record, and on a finding that names no order (issue #516). Written in exactly ONE
		 * place, {@code DrugReferenceInjector}'s finding mapping, off {@code SafetyWarning.namedPartners()}
		 * of the very finding the record renders. Never re-derived from {@link #getText()}, which is the
		 * two-resolutions-that-agree shape issue #151 forbids.
		 *
		 * <p>Beside the record because a {@code resourceKey} is not unique — one question raises several
		 * findings of one type about one drug — so the chips cannot be joined back to the record a
		 * marker cites. {@code FindingPartnerCoverageCheck} reads it to scope ADR Decision 100's
		 * completion, and {@code findingPartners}, to the findings the answer cited.
		 */
		private final List<String> findingPartners;

		/**
		 * The names an injected {@code safety_finding}'s drugs go by through this patient's own
		 * prescriptions — {@code SafetyWarning.orderNamesOf} of the finding the record renders: every
		 * substance and order display of its {@code chartOrderBridges()}, then the display of every
		 * active order its arm matched a drug against, bridged or not, each with the knowledge base's label
		 * of every substance that order resolves. Empty on every other record and
		 * on a finding matched against no order (issue #514). Written in exactly ONE place,
		 * {@code DrugReferenceInjector}'s finding mapping, beside {@link #findingPartners} and for its
		 * reason: a marker reaches this record, never the chip, and the record's text is never parsed
		 * for it. Not rendered: a display here that the chart-order clause does not state is in no text.
		 *
		 * <p>Read by {@code InteractionClaimPairFidelityCheck}: a sentence naming the drug by the
		 * prescription a brand-named order is (#349), by her order's display where the finding prints
		 * the knowledge base's label (round 4 of #514's review), or by that label where the finding prints
		 * the display (round 4 of its fourth review), is still about the pair the finding relates.
		 */
		private final List<String> findingBridgeNames;

		/**
		 * The ids of the reference rows each of an injected {@code safety_finding}'s
		 * {@link #findingPartners} was resolved to where its chip was decided — {@code SafetyWarning.rowsOfPartner}
		 * of each, INDEX-ALIGNED with {@link #findingPartners}, an empty entry for a partner no row was
		 * resolved for (issue #555). Empty on every other record. Written in exactly ONE place,
		 * {@code DrugReferenceInjector}'s finding mapping, beside {@link #findingPartners} and for its
		 * reason; ids rather than rows for {@link #findingSubjectRows}' reason.
		 *
		 * <p>Read by {@code FindingPartnerCoverageCheck}, through {@code DrugSafetyValidator.namesThePartner}:
		 * an answer writing the name of one of those rows, as the prose rule reads a drug name, is naming
		 * the partner, where the finding prints it by a label the answer does not copy
		 * ({@code Rifampicin (rifampin)}).
		 */
		private final List<List<String>> findingPartnerRows;

		/**
		 * The numbers of the chart records this record was DERIVED from, empty where it was not
		 * derived from any — the provenance of a record this module injected, and the form a consumer
		 * reads rather than parsing it out of {@link #getText()} (issue #305).
		 *
		 * <p>See {@link #getDerivedFrom()} for what it is written for and by whom.
		 */
		private final List<Integer> derivedFrom;

		/**
		 * Whether the drug of the {@code Order} this record is about is NAMED in the record — {@code
		 * TRUE} it is, {@code FALSE} this module rendered the record for an active order whose display
		 * is not a drug name, and {@code null} the module cannot say, which is every record that is not
		 * one this module injected for an active order (issue #294).
		 *
		 * <p>Written in exactly ONE place, {@code DrugReferenceInjector}'s {@code active_drug_order}
		 * mapping, off {@code DrugSafetyValidator.displayNamesADrug} — canonical for that question, and
		 * asked of the ORDER. Never re-derived from {@link #getText()}: that is the rule
		 * {@link #orderActive} carries for the same reason (issue #317), and a bare
		 * {@code [ATC N02BA01]} is not something a text test can tell from a drug name a clinician
		 * typed.
		 *
		 * <p><b>The record and the display are one string by construction, which is what makes this a
		 * fact about the RECORD and not only about the order.</b>
		 * {@code DrugReferenceInjector.renderActiveOrder} is {@code "Active drug order: " +
		 * order.getDisplay() + "."} — or, for an order that has not started (issue #553),
		 * {@code "Scheduled drug order: " + display} followed by its scheduled status, which names no drug —
		 * so the display is the whole of what the record says the drug is.
		 * A richer rendering would leave the stamp {@code FALSE} for a record that had since gained a
		 * name — withholding a verdict it could then give, which is the fail-safe direction — so
		 * whoever changes that method re-decides this stamp with it.
		 *
		 * <p><b>{@code null} is not a certificate.</b> It says this producer stated no answer, never
		 * that the record names a drug; a querystore-retrieved {@code drug_order} for a nameless order
		 * is exactly that case and is graded as before.
		 */
		private final Boolean orderDrugNamed;

		/**
		 * For an injected {@code safety_finding}, each order among {@link #findingPartners} that has not
		 * started, keyed by that partner's name, mapped to when it is scheduled to start — spelled
		 * {@code yyyy-MM-dd}, off the finding in hand ({@code SafetyWarning.partnerScheduledStarts}) — and
		 * empty on every other record (issue #553). Per partner, because one finding may name a started
		 * order and a scheduled one (issue #477's duplicate therapy). Metadata beside the record and not a
		 * reading of its text, for the reason {@link #findingPartners} is: {@code FindingPartnerCoverageCheck}
		 * names each such partner as a scheduled order, never as an active one.
		 */
		private final Map<String, String> findingPartnerScheduledStarts;

		/**
		 * The daily dosing ceilings an injected {@code drug_reference} record's own text states for
		 * this patient's age — {@code null} on every other record, and on one whose text states none
		 * (issue #276). Each element is the ceiling as the record spells it, the bytes
		 * {@code DrugReferenceInjector.dosingNumbers} writes after {@code "maximum "} (for example
		 * {@code "4000 mg/day"}), and the list is STRICTEST FIRST and distinct.
		 *
		 * <p>Written in exactly ONE place, {@code DrugReferenceInjector}'s {@code drug_reference}
		 * mapping, collected from the clauses that method actually APPENDED rather than from the
		 * bands behind them — a band publishing no daily maximum contributes nothing, because the
		 * text states nothing, and a sibling row the section skipped is not in the record to be
		 * quoted. Never re-derived from {@link #getText()}: that is {@link #orderActive}'s rule
		 * (issue #317) and {@link #orderDrugNamed}'s (issue #294), and here it would parse numbers
		 * out of operator-authored free text that can pair anything with anything.
		 *
		 * <p>The ORDER is the load-bearing part and is decided where the numbers are doubles, in the
		 * writer; a consumer reads position 0 as "the strictest this record publishes" and never
		 * sorts the list itself, which as strings would order {@code "300"} before {@code "50"}.
		 */
		private final List<String> dosingCeilings;

		/**
		 * Backward-compatible constructor that carries no source text. Mappings
		 * built this way cannot be grounding-checked; the grounding verifier
		 * treats a null/blank text as "cannot verify" and leaves the citation
		 * unannotated.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date) {
			this(index, resourceType, resourceUuid, date, null);
		}

		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text) {
			this(index, resourceType, resourceUuid, date, text, null, 0);
		}

		/**
		 * The citation-metadata overload: it carries the two fields that must not live in
		 * {@code text} (see the class doc). A chart record has neither, so the shorter constructors
		 * default them to "no attribution, nothing withheld".
		 *
		 * <p>Not the full constructor — it defaults {@link #orderActive} to {@code null} ("the module
		 * cannot say") and, since issues #337, #305 and #294, {@link #findingSeverity},
		 * {@link #derivedFrom} and {@link #orderDrugNamed} as well. <b>The widest is the rung that takes
		 * {@link #orderDrugNamed}, several below this one</b>, and the distinction is worth the name
		 * because a caller reaching for "the full constructor" through this javadoc would silently drop
		 * a drug-order record's currency answer, when that order stopped, a finding's rating, an
		 * injected record's provenance or whether it names its drug. <b>Neither name the next rung as
		 * the full one nor count the rungs between</b>: this sentence did both, and each went stale.
		 * The ladder has grown under such a sentence repeatedly, most recently for issue #315 — which
		 * is the reason for the rule and not a tally to keep current.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions) {
			this(index, resourceType, resourceUuid, date, text, source, withheldInteractions, null);
		}

		/**
		 * The order-currency overload. Every shorter constructor defaults that answer to {@code null}
		 * — "the module cannot say" — which is right for an injected record (no {@code Order} behind
		 * it) and for every caller that has not read the patient's orders.
		 *
		 * <p>Not the full constructor since issue #337: it defaults {@link #findingSeverity} to
		 * {@code null}, which is right for every record that is not an injected safety finding, since
		 * issue #305 {@link #derivedFrom} to empty with it, since issue #294
		 * {@link #orderDrugNamed} to {@code null} as well, and since issue #315
		 * {@link #orderStopDate} — which is the rung immediately below. The rung below is not the full
		 * one either, so reaching through this javadoc for "the full constructor" means reading down to
		 * the one that takes every field rather than counting rungs from here.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions, Boolean orderActive) {
			// A bare null, deliberately: a (Date) cast compiles to a checkcast, which the frame analysis
			// in ArchitectureGuardTest.theOrderStopDateReachesAMappingFromTheSerializerAlone reads as a
			// date and reports (issue #432). There is one nine-argument rung, so nothing is ambiguous.
			this(index, resourceType, resourceUuid, date, text, source, withheldInteractions,
					orderActive, null);
		}

		/**
		 * The stop-date rung, carrying the other half of the one order read — see
		 * {@link #orderStopDate}. Every shorter constructor defaults it to {@code null}, "the module
		 * states no stop date", which is right for every record that is not a drug order and for
		 * every caller that has not read the patient's orders.
		 *
		 * <p>It sits immediately BELOW the order-currency rung rather than at the bottom of the ladder,
		 * and the two halves sit adjacent in every rung below it, because {@code ArchitectureGuardTest}
		 * tells two constructors from the rest by their descriptor TAILS. The widest constructor's own
		 * javadoc is canonical for that constraint and for what mutating a placement reddens; it is not
		 * restated here. Not the full constructor — the widest is the one taking
		 * {@link #orderDrugNamed}.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions, Boolean orderActive, Date orderStopDate) {
			this(index, resourceType, resourceUuid, date, text, source, withheldInteractions,
					orderActive, orderStopDate, null);
		}

		/**
		 * The finding-rating overload. Every shorter constructor defaults that answer to {@code null} —
		 * "this record states no rating an answer owes" — which is right for every record but an
		 * injected {@code safety_finding}, the one thing that has a rating at all.
		 *
		 * <p>Not the full constructor since issue #305: it defaults {@link #derivedFrom} to empty, which
		 * is right for every record that was not derived from a chart record of this patient's, and
		 * since issue #294 {@link #orderDrugNamed} to {@code null} with it. The rungs above this one
		 * each said "the full one is below" and were each overtaken by the next issue, this one
		 * included, which is why every rung names the widest by the parameter only it takes rather than
		 * by a count that the next insertion falsifies. Since issue #516 it defaults
		 * {@link #findingPartners} to empty as well, since issue #514 {@link #findingBridgeNames}, and since
		 * issue #555 {@link #findingPartnerRows}.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions, Boolean orderActive, Date orderStopDate,
				String findingSeverity) {
			this(index, resourceType, resourceUuid, date, text, source, withheldInteractions, orderActive,
					orderStopDate, findingSeverity, null, null, null, null, null, null, null, null);
		}

		/**
		 * The provenance overload, carrying the chart records an injected record was derived from — see
		 * {@link #getDerivedFrom()}. Every shorter constructor defaults it to empty, "derived from no
		 * chart record", which is right for a chart record (it IS the record) and for every injected
		 * record whose provenance the module could not resolve.
		 *
		 * <p>Not the full constructor since issue #294: it defaults {@link #orderDrugNamed} to {@code
		 * null}, "the module cannot say", which is right for every record but one this module injected
		 * for an active order. The widest is the rung that takes {@link #orderDrugNamed} — named and
		 * not located, because the ladder has repeatedly grown under a "the one below is the full one"
		 * sentence, which is what this javadoc used to say.
		 *
		 * <p>Since issue #516 it also takes {@link #findingPartners}, after
		 * {@link #findingSeverity}, and so does the widest rung — for the tail constraint the widest
		 * constructor's javadoc states: this rung keeps its list tail and the widest its list-then-Boolean
		 * one. The finding-rating rung above defaults it to empty. Since issue #514
		 * {@link #findingBridgeNames} follows it in both rungs, for the same constraint, and since issue
		 * #553 {@link #findingPartnerScheduledStarts} follows that.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions, Boolean orderActive, Date orderStopDate,
				String findingSeverity, Boolean findingWithholds, Boolean findingUnrated, List<String> findingSubjectRows,
				List<String> findingPartners, List<String> findingBridgeNames,
				List<List<String>> findingPartnerRows, Map<String, String> findingPartnerScheduledStarts,
				List<Integer> derivedFrom) {
			this(index, resourceType, resourceUuid, date, text, source, withheldInteractions, orderActive,
					orderStopDate, findingSeverity, findingWithholds, findingUnrated, findingSubjectRows, findingPartners,
					findingBridgeNames, findingPartnerRows, findingPartnerScheduledStarts, derivedFrom, null, null);
		}

		/**
		 * The widest constructor, including whether the record names the drug of the order it is about
		 * — see {@link #orderDrugNamed} — and the ceilings its text states, see
		 * {@link #dosingCeilings}. Every shorter constructor defaults both to {@code null}, "the
		 * module cannot say" and "this producer measured no ceilings".
		 *
		 * <p><b>Issue #276 inserted {@code dosingCeilings} BEFORE {@code orderDrugNamed} rather than
		 * appending it or giving it a rung of its own, and the placement is load-bearing.</b>
		 * {@code ArchitectureGuardTest} tells two constructors from the rest by their descriptor
		 * TAILS: the provenance rung is the only one ending in a list, and this one the only one
		 * ending in a list followed by a {@code Boolean}. Every other placement breaks one of those
		 * two tails — a second list changes which descriptors end how. Appended after
		 * {@code orderDrugNamed}, added as a rung below, or inserted here while KEEPING the old
		 * rung that preceded it: each was run and each reddens. Which case, and how many, differs
		 * between them, so mutate the placement and read the failures rather than trusting a list
		 * here. That is why the rung gained the parameter instead of being joined by a sibling.
		 *
		 * <p><b>Issue #315 met the same constraint and answered it the same way</b>, inserting
		 * {@link #orderStopDate} beside {@link #orderActive} in this rung and in every rung below the
		 * order-currency one. Appending it here, or giving it a rung beneath this one, breaks a tail
		 * and reddens that guard — so read the constraint as binding any future parameter, not as
		 * #276's own.
		 *
		 * <p><b>Issue #516 answered it the same way again</b>, inserting {@link #findingPartners} after
		 * {@link #findingSeverity} in this rung and in the provenance rung, which leaves every tail as it
		 * was — and issue #515 once more, with {@link #findingWithholds} and {@link #findingSubjectRows}
		 * before it, issue #514 with {@link #findingBridgeNames} after it, issue #555 with
		 * {@link #findingPartnerRows} after that, and issue #553 with {@link #findingPartnerScheduledStarts}
		 * after that, and issue #560 with {@link #findingUnrated} after {@link #findingWithholds}, in both.
		 */
		public RecordMapping(int index, String resourceType, String resourceUuid, Date date, String text,
				String source, int withheldInteractions, Boolean orderActive, Date orderStopDate,
				String findingSeverity, Boolean findingWithholds, Boolean findingUnrated, List<String> findingSubjectRows,
				List<String> findingPartners, List<String> findingBridgeNames,
				List<List<String>> findingPartnerRows, Map<String, String> findingPartnerScheduledStarts,
				List<Integer> derivedFrom, List<String> dosingCeilings, Boolean orderDrugNamed) {
			// Copied and wrapped, and never null, for the reason derivedFrom below is.
			this.findingPartnerScheduledStarts = findingPartnerScheduledStarts == null
					|| findingPartnerScheduledStarts.isEmpty() ? Collections.<String, String> emptyMap()
					: Collections.unmodifiableMap(new LinkedHashMap<String, String>(findingPartnerScheduledStarts));
			this.index = index;
			this.resourceType = resourceType;
			this.resourceUuid = resourceUuid;
			this.date = date;
			this.text = text;
			this.source = source;
			this.withheldInteractions = withheldInteractions;
			this.orderActive = orderActive;
			this.orderStopDate = orderStopDate;
			this.findingSeverity = findingSeverity;
			this.findingWithholds = findingWithholds;
			this.findingUnrated = findingUnrated;
			// Copied and wrapped, and never null, for the reason derivedFrom below is.
			this.findingSubjectRows = findingSubjectRows == null || findingSubjectRows.isEmpty()
					? Collections.<String> emptyList()
					: Collections.unmodifiableList(new ArrayList<String>(findingSubjectRows));
			// Copied and wrapped, and never null, for the reason derivedFrom below is.
			this.findingPartners = findingPartners == null || findingPartners.isEmpty()
					? Collections.<String> emptyList()
					: Collections.unmodifiableList(new ArrayList<String>(findingPartners));
			// Copied and wrapped, and never null, for the same reason.
			this.findingBridgeNames = findingBridgeNames == null || findingBridgeNames.isEmpty()
					? Collections.<String> emptyList()
					: Collections.unmodifiableList(new ArrayList<String>(findingBridgeNames));
			// Index-aligned with findingPartners, so padded or cut to its size here rather than trusted to
			// be: each entry copied and wrapped, and never null, for the same reason.
			List<List<String>> partnerRows = new ArrayList<List<String>>(this.findingPartners.size());
			for (int i = 0; i < this.findingPartners.size(); i++) {
				List<String> rows = findingPartnerRows == null || i >= findingPartnerRows.size() ? null
						: findingPartnerRows.get(i);
				partnerRows.add(rows == null || rows.isEmpty() ? Collections.<String> emptyList()
						: Collections.unmodifiableList(new ArrayList<String>(rows)));
			}
			this.findingPartnerRows = Collections.unmodifiableList(partnerRows);
			// Copied and wrapped rather than stored as handed, for the reason SafetyWarning gives of its
			// own list: this travels onto a PatientChart a caller keeps reasoning over. Never null, so no
			// reader branches on absence — empty is the honest answer wherever nothing was resolved.
			this.derivedFrom = derivedFrom == null || derivedFrom.isEmpty()
					? Collections.<Integer> emptyList()
					: Collections.unmodifiableList(new ArrayList<Integer>(derivedFrom));
			// Copied and wrapped for the reason derivedFrom is. Unlike it this stays NULLABLE and an
			// empty list collapses INTO that null, deliberately: the field has one consumer, whose
			// gate is "fewer than two ceilings to compare", and a record stating none and a record
			// stating one are the same answer to it as a record nobody measured. So the field states
			// the ceilings or it states nothing, and no reader is left deciding which kind of
			// nothing it holds — a distinction nothing would pin.
			this.dosingCeilings = dosingCeilings == null || dosingCeilings.isEmpty() ? null
					: Collections.unmodifiableList(new ArrayList<String>(dosingCeilings));
			this.orderDrugNamed = orderDrugNamed;
		}

		public int getIndex() {
			return index;
		}

		public String getResourceType() {
			return resourceType;
		}

		public String getResourceUuid() {
			return resourceUuid;
		}

		public Date getDate() {
			return date;
		}

		/**
		 * The full per-record content for this index that the citation grounding
		 * verifier compares cited records against — the date parenthetical (if any),
		 * the synonym-stripped body, and (for an obs-group member) the trailing
		 * {@code "(part of: <group>)"} label. The date is ALWAYS included when the
		 * record has one, as it is on the chart line unless a caller opted into date-run
		 * compression (see the class doc). With the obs-group label left un-deduped this
		 * equals the chart line content after {@code "[N] "}; for a compressed follow-on,
		 * or a deduped group member, it is a superset of that line. May be
		 * {@code null} when the mapping was built without text.
		 */
		public String getText() {
			return text;
		}

		/**
		 * {@link #getText()} without its leading date parenthetical: what the record SAYS, so two records of one
		 * thing recorded on different dates read alike (ADR Decision 211). The prefix removed is the one
		 * {@code PatientChartSerializer.dateLabelPrefix} writes for this record's own {@link #getDate()}, never a
		 * pattern matched against the text, so a text that does not begin with it is returned whole. {@code null}
		 * where the text is.
		 */
		public String getUndatedText() {
			if (text == null || date == null) {
				return text;
			}
			String prefix = dateLabelPrefix(DateFormatUtil.formatDate(date));
			return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
		}

		/**
		 * Where this record's content came from, for a client to render as provenance beside the
		 * citation — the dataset attribution of an injected drug-reference record (e.g.
		 * {@code "DDInter 2.0 (via openmrs-ddi-knowledge-base)"}). {@code null} for a chart
		 * record, whose provenance is the patient's own record.
		 *
		 * <p>Structural rather than appended to {@link #getText()} on purpose: it used to be
		 * rendered into the citable text, and the model quoted it into the answer (issue #117).
		 */
		public String getSource() {
			return source;
		}

		/**
		 * How many of this record's interaction partners it does not show, so a client can be honest
		 * that the citation shows a subset. 0 when it shows them all, and for every record that has
		 * no interactions to withhold.
		 *
		 * <p>Three rules withhold, and the render budget is rarely the one that bites: the per-record
		 * render budget; once a partner the patient is actually on is shown, the remaining dataset
		 * being represented by one partner rather than rendered in full; and, when NO partner the
		 * patient is on is shown, the rest being represented by a bounded handful of them named with
		 * their severities ({@code DrugReferenceInjector.MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC}, issue
		 * #355). A large count therefore usually means "not relevant to this patient" rather than
		 * "did not fit", so it must not be presented to a clinician as an omission for length.
		 *
		 * <p>Structural for the same reason as {@link #getSource()}: as a text tail ("and 824 more
		 * interactions on file") the model recited it as though it were clinical content. The
		 * deterministic {@code DrugSafetyValidator} reads every interaction off the entry either
		 * way, so a withheld partner is withheld from the prompt only, never from safety checking.
		 */
		public int getWithheldInteractions() {
			return withheldInteractions;
		}

		/**
		 * @return {@code TRUE} when {@code Order.isActive()} holds for this record's order,
		 *         {@code FALSE} when the module read that order and it does not, {@code null} when
		 *         the module cannot say.
		 *
		 *         <p>Structural rather than re-read from {@link #getText()} for the reason the
		 *         active-order reconciliation records: keying a decision on another module's display
		 *         prose cannot see an end the prose does not carry, which is exactly the auto-expiry
		 *         gap issue #317 exists to close.
		 */
		public Boolean getOrderActive() {
			return orderActive;
		}

		/**
		 * @return when this record's order stopped being in force, or {@code null} where the module
		 *         states no such date. {@code SerializedRecord.orderStopDate} is canonical for why
		 *         {@code null} is not a claim that the order is still in force — {@link
		 *         #getOrderActive()} is the only thing that answers that — and for why the module
		 *         does not derive a date core did not give it.
		 */
		public Date getOrderStopDate() {
			return orderStopDate;
		}

		/**
		 * @return the numbers of the chart records this record was DERIVED from, most often empty.
		 *
		 *         <p>Written in exactly one place — {@code DrugReferenceInjector}, for the
		 *         {@code safety_finding} records it appends (issue #305) — and read in exactly one
		 *         place, {@code LlmInferenceService.extractCitedReferences}, which surfaces these
		 *         records as citations whenever the record carrying them is itself cited. A chart
		 *         record's own list is always empty: it IS the record, so there is nothing behind it.
		 *
		 *         <p><b>Empty is not a denial, and the situations it covers are enumerated HERE and
		 *         nowhere else</b> — the rule the nested drug-safety instructions state for
		 *         {@code SerializedRecord.orderActive}, for the reason that one records: the list grew
		 *         each time a refusal was added, and every other site went on stating the shorter one.
		 *         So the upstream carriers document their own layer and point here; do not restate this
		 *         list at any of them. A consumer must not read emptiness as "this claim rests on
		 *         nothing in the chart".
		 *
		 *         <p>For a CONTRAINDICATION finding, four situations, from the two layers above this one. From
		 *         {@code SafetyWarning.chartRecords()}: the context stated no provenance, which is every
		 *         context assembled by hand; or the module could read no allergy or condition rows for
		 *         this patient. From
		 *         {@code DrugReferenceInjector.chartRecordNumbers}: this chart carries no record for the
		 *         uuid — a query-scoped slice need not carry the patient's allergies at all — or it
		 *         carries more than one, which the citing reading refuses rather than guessing between.
		 *
		 *         <p>For an INTERACTION finding the list is the records of the active orders it is about
		 *         (ADR Decision 554), through {@code DrugReferenceInjector.orderRecordsOf}, and empty where
		 *         its arm matched no order of hers by its display, where the chart carries no record of
		 *         one, or where every record it does carry is one {@code DrugOrderRecords.citableNumberFor}
		 *         or the shared-display rule in {@code orderRecordNumbers} refuses — the refusals ADR
		 *         Decision 77 records, each of which leaves the module unable to say WHICH record the order is.
		 *
		 *         <p>Structural rather than appended to {@link #getText()}, like {@link #getSource()}
		 *         and {@link #getWithheldInteractions()} and for the same measured reason: anything
		 *         inside the text is quotable, and the model has recited the module's own bookkeeping
		 *         into a clinician-facing answer (issue #117).
		 */
		public List<Integer> getDerivedFrom() {
			return derivedFrom;
		}

		/**
		 * @return whether this record names the drug of the {@code Order} it is about — {@code TRUE} it
		 *         does, {@code FALSE} this module rendered it for an active order whose display is not
		 *         a drug name, {@code null} the module cannot say. See {@link #orderDrugNamed}, which
		 *         is canonical for the single writer, for why it is never re-derived from
		 *         {@link #getText()}, and for why {@code null} is not a certificate.
		 *
		 *         <p>Its one reader is the citation-grounding pass, which publishes NO verdict for a
		 *         citation of a record answering {@code FALSE}: a record that names no drug gives
		 *         neither tier a question that is the citation's own (issue #294).
		 */
		public Boolean getOrderDrugNamed() {
			return orderDrugNamed;
		}

		/** @return see {@link #findingPartnerScheduledStarts}; never null, and empty on every other record */
		public Map<String, String> getFindingPartnerScheduledStarts() {
			return findingPartnerScheduledStarts;
		}

		/**
		 * @return the daily dosing ceilings this record's own text states for the patient it was
		 *         built for, STRICTEST FIRST and distinct, each spelled as the record spells it
		 *         ({@code "4000 mg/day"}); {@code null} where this record states none — see
		 *         {@link #dosingCeilings}, which is canonical for what is carried and by whom.
		 *         Unmodifiable when non-null. Position 0 is the strictest; never sort it at a
		 *         consumer.
		 */
		public List<String> getDosingCeilings() {
			return dosingCeilings;
		}

		/**
		 * @return the rating this record states that an answer citing it ought to state too, or
		 *         {@code null} where there is none — every record that is not an injected
		 *         {@code safety_finding}, and a finding whose rating carries no word worth requiring.
		 *         {@code DrugSafetyValidator.statableRating} is canonical for that second case.
		 *
		 *         <p>Metadata ABOUT the record and deliberately not part of {@link #getText()}, the
		 *         discipline this class's own javadoc states — with the qualification that this field
		 *         is non-null only where the rendered text states the rating as well, which is not
		 *         every dataset. {@code DrugReferenceInjector.ratingThisRecordStates} is canonical for
		 *         that condition and for why it is a fact about the data rather than about this
		 *         module. What the field buys is that "which rating did this finding state" has one
		 *         answer rather than one per parse.
		 */
		public String getFindingSeverity() {
			return findingSeverity;
		}

		/** @return see {@link #findingUnrated}; {@code null} on every record that is not an injected finding */
		public Boolean getFindingUnrated() {
			return findingUnrated;
		}

		/** @return see {@link #findingWithholds}; {@code null} on every record that is not an injected finding */
		public Boolean getFindingWithholds() {
			return findingWithholds;
		}

		/** @return see {@link #findingSubjectRows}; never null */
		public List<String> getFindingSubjectRows() {
			return findingSubjectRows;
		}

		/**
		 * @return the active orders this injected finding names — see {@link #findingPartners} — never
		 *         null, and empty on every record that is not an injected {@code safety_finding}
		 */
		public List<String> getFindingPartners() {
			return findingPartners;
		}

		/**
		 * @return the names this injected finding's drugs go by through her prescriptions — see
		 *         {@link #findingBridgeNames} — never null, and empty on every record that is not an
		 *         injected {@code safety_finding} matched against one of her orders
		 */
		public List<String> getFindingBridgeNames() {
			return findingBridgeNames;
		}

		/**
		 * @return the row ids each of {@link #getFindingPartners()} was resolved to — see
		 *         {@link #findingPartnerRows} — never null, the same size as {@link #getFindingPartners()},
		 *         and an empty entry for a partner no row was resolved for
		 */
		public List<List<String>> getFindingPartnerRows() {
			return findingPartnerRows;
		}
	}
}
