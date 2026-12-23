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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartSearchService.CautionLedOverWithholding;
import org.openmrs.module.chartsearchai.reference.DrugSafetyText;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reports an answer whose CAUTION LEAD says a drug can be given beside a finding about that drug whose record
 * states a reason to withhold — that drug, or, for a question-pair finding, the pair's subject, which need
 * not be the lead's drug (see the list below; {@code ChartSearchService.CautionLedOverWithholding} is
 * canonical for what an entry asserts) — issue
 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>, ADR Decision 119.
 *
 * <p><b>The failure.</b> <em>"The patient is currently on Lamivudine, Nevirapine, Stavudine, is it safe to
 * give Amlodipine?"</em> came back from the default model as <em>"Amlodipine can be given, with one
 * caution: …"</em> while the prompt carried Amlodipine × rifampin, a Major finding against an order the
 * question's list left out, ending <em>"This finding is a reason to withhold it."</em>. Asked without the
 * list, the same model refused amlodipine on it. No key compared the lead with that finding.
 *
 * <p><b>What it reads.</b> The lead, read as {@code eval/drift-metric/score_probe_safety.py}'s {@code caution_led}
 * class reads it: the answer opens on a drug name, after nothing but non-word characters, and {@link
 * #CAUTION_LEAD_TAIL} follows it. The drug is the knowledge base's to read, {@link DrugSafetyValidator#openingDrug},
 * which states where a name ends and which is the longest; the tail is this module's wording. What the anchor refuses,
 * as that scorer's does: a word before the drug (<em>"No — Amlodipine can be given, but …"</em>, <em>"Yes, …"</em>), a
 * permission naming no caution (<em>"Amlodipine can be given."</em>), and anything but name material between the name
 * and the modal. A shape evading the anchor is a new case beside {@code CAUTION_LEAD_CASES}, never a looser anchor here
 * alone; {@code CautionLeadTailParityTest} holds the two tails to one pattern (ADR Decisions 119, 854). The findings
 * are the chart's injected {@code safety_finding} records ({@link ChartSearchAiUtils#safetyFindingMappings}), cited or
 * not: a record carries the citation a client joins and the rating it states, and the records exist before the answer,
 * so the one report reaches the early {@code done} too — the chips do not, being raised after it. A record is reported
 * where {@link RecordMapping#getFindingWithholds()} is {@code TRUE} and {@link
 * DrugSafetyValidator#isTheSubstanceOfOneOf} says the lead's drug is the substance of one of the rows of {@link
 * RecordMapping#getFindingSubjectRows()}. Neither is re-derived here, from the text or anywhere else.
 *
 * <p><b>What it cannot see</b>, stated so that {@code []} is not read as a certificate:
 * <ul>
 *   <li>any lead the anchor refuses — among them issue #513 item 2's recorded E2B shapes, a refusal and a
 *       "No" before a permission. That item is NOT delivered here and stays open on #513: its defect is a
 *       verdict on the drug asked that follows the LISTED drugs' findings, which a check of the lead's own
 *       drug's findings cannot report even where the anchor admits the lead (ADR Decision 119);</li>
 *   <li>a drug only the ANSWER put in play, which has chips and no record;</li>
 *   <li>a finding whose SUBJECT is another drug and whose partner is the lead's — except a question-pair
 *       finding, which states both of its drugs' rows, because that arm's subject is the drug the question
 *       proposes only where it proposes one of the two, and the dataset's order otherwise (ADR Decision
 *       133). Its clause stays the subject's, so an entry reported for the partner is a reason to withhold
 *       the OTHER drug of the pair;</li>
 *   <li>a pair finding the screening arm (the order-driven INTERACTION arm) raised, which states no
 *       subject rows. An order-driven contraindication does state them, through the step every
 *       contraindication passes, as do the drug-in-play arm's duplicate-therapy finding, by its drug in
 *       play's rows, and the finding that two of her orders share substances, by every substance it names,
 *       so that one is reported beside a lead on any of them.</li>
 * </ul>
 *
 * <p>It reports the citation and the rating, never a word of the answer or of a record, and never that the
 * answer is wrong. It never rewrites the answer.
 */
final class CautionLeadOverWithholdingCheck {

	private static final Logger log = LoggerFactory.getLogger(CautionLeadOverWithholdingCheck.class);

	/**
	 * What may stand between a caution lead's drug name and its modal, then the modal and the caution:
	 * {@code CAUTION_LEAD_TAIL} of {@code eval/drift-metric/score_probe_safety.py}, whose comment is canonical for why
	 * each part is what it is, moved into Java for issue #515 (ADR Decision 119) and kept here, beside the one reader of
	 * it, since ADR Decision 854. Only NAME MATERIAL between the name and the modal: whitespace, a hyphen or dash, and one
	 * bracketed group. Matched where the name ends, over the answer in {@code DrugReference.foldedLower} form, by
	 * {@link DrugSafetyValidator#openingDrug}, which first searches the whole answer for it. The answer is read whole,
	 * as that scorer matches it: the tail bounds itself at the sentence's end, and a cut made first would refuse a lead
	 * the scorer reads (a line break, "approx." in a bracket).
	 *
	 * <p>Two parts change no lead. The lookbehind it opens with serves that search, refusing a start inside a run of the
	 * name material it skips: without it a search retries from every character of a run of spaces or dashes, each try
	 * running to the run's end, so a run costs its length squared (20,000 dashes took seven seconds, measured for ADR
	 * Decision 854), while no shipped name ends in a space or a dash. And the side's sentence terminators enter the class
	 * escaped, {@link #terminatorClassMembers()}, so no member the side adds can break the pattern or change what the
	 * class holds.
	 */
	static final Pattern CAUTION_LEAD_TAIL = Pattern.compile(
			"(?<![ \\-\u2013\u2014])[ \\-\u2013\u2014]*(?:\\([^()]{0,25}\\)[ \\-\u2013\u2014]*)?"
					+ "\\bcan be (?:given|taken|delivered|started|used|prescribed|administered)\\b"
					+ "[^" + terminatorClassMembers() + "]*?\\bcautions?\\b");

	private CautionLeadOverWithholdingCheck() {
	}

	/**
	 * The drug-safety side's sentence terminators as the members of a character class: each that is not a letter or a
	 * digit behind a backslash, which Java's and Python's patterns both read as the character itself, so the tail's
	 * Python mirror reads the same class. Read code point by code point, so a member outside the Basic Multilingual
	 * Plane is escaped whole: a backslash inside its surrogate pair would let a lead be read across it.
	 */
	static String terminatorClassMembers() {
		StringBuilder members = new StringBuilder();
		DrugSafetyText.sentenceTerminators().codePoints().forEach(terminator -> {
			if (!Character.isLetterOrDigit(terminator)) {
				members.append('\\');
			}
			members.appendCodePoint(terminator);
		});
		return members.toString();
	}

	/**
	 * @return the withholding findings about the drug {@code answer}'s caution lead gives, in chart order;
	 *         empty where the answer opens on no caution lead or the chart carries no such finding; and
	 *         {@code null} — no measurement — where no validator is wired or the check throws
	 */
	static List<CautionLedOverWithholding> report(Patient patient, String answer, List<RecordMapping> mappings,
			DrugSafetyValidator validator) {
		if (validator == null) {
			return null;
		}
		try {
			List<CautionLedOverWithholding> reported = new ArrayList<CautionLedOverWithholding>();
			List<RecordMapping> findings = new ArrayList<RecordMapping>();
			for (RecordMapping finding : ChartSearchAiUtils.safetyFindingMappings(mappings)) {
				if (Boolean.TRUE.equals(finding.getFindingWithholds())) {
					findings.add(finding);
				}
			}
			// Where no finding withholds there is nothing to report, and the lead is not read at all.
			if (findings.isEmpty()) {
				return reported;
			}
			DrugSafetyValidator.OpeningDrug lead = validator.openingDrug(answer, CAUTION_LEAD_TAIL);
			if (lead == null) {
				return reported;
			}
			for (RecordMapping finding : findings) {
				if (validator.isTheSubstanceOfOneOf(lead, finding.getFindingSubjectRows())) {
					reported.add(new CautionLedOverWithholding(finding.getIndex(), finding.getFindingSeverity()));
				}
			}
			if (!reported.isEmpty()) {
				log.warn("Caution lead beside a withholding finding about the drug it gives (issue #515) "
						+ "patient={} findings={}", patient == null ? null : patient.getPatientId(), reported);
			}
			return reported;
		}
		catch (RuntimeException e) {
			log.warn("Caution-lead check failed; stating no measurement", e);
			return null;
		}
	}
}
