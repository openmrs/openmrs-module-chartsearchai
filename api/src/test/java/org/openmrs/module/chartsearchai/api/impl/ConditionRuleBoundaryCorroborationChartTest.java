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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.ConditionRuleBoundaryCorroborationTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code ConditionRuleBoundaryCorroborationTest} describes: what reaches the
 * prompt as a citable record.
 *
 * <p><b>Prompt-facing as issue #309 shipped it</b>, exactly as issues #269 and #308 scoped themselves:
 * this is {@code corroboratedByTheChart}, which both injected channels ask. The chip's own demotion
 * ({@code contraindicationRank}, issue #223) is allergy-typed and stays so.
 *
 * <p><b>Which was the LIMIT of #309 and not only its scope.</b> On the very arrangement
 * {@link #aConditionTokenNestingInsideARecordedConditionIsNotStatedAsTheChartsOwnReading} drives, the
 * clinician-facing chip said "Naltrexone is contraindicated by an active condition: acute
 * hepatitis or liver failure", unqualified, of a chart recording a caesarean delivery — the model
 * read a hedge and the clinician did not. Issue #374 publishes the chip's own answer, which
 * {@code ConditionRuleBoundaryCorroborationTest#theChipCarriesTheSameProvenanceAnswerTheRecordDoes} pins; the
 * SENTENCE is still the
 * categorical one, so wherever a comment here says the chip survives, that is reassurance for the
 * cases this rule OVER-hedges and remains the false claim on the hazard case. ADR Decisions 73 and
 * 92; tightening the match is NOT the remedy (fail-open).
 *
 * <p><b>The residue, deliberately given up.</b> A prefix or suffix compound that is clinically the same
 * finding is hedged: {@code Lymphedema} and {@code Angioedema} for a rule on {@code edema}, pinned by
 * {@link #aClinicallyRightCompoundIsHedgedToo} so the cost is a case rather than a sentence.
 */
public class ConditionRuleBoundaryCorroborationChartTest extends ConditionRuleBoundaryCorroborationTestSupport {

	private static final String RECORDED = DrugReferenceInjector.RECORDED_READING_LEAD;

	private static final String UNCORROBORATED = DrugReferenceInjector.UNCORROBORATED_READING_LEAD;

	private static final String NOT_RECORDED = DrugReferenceInjector.NOT_RECORDED_READING_LEAD;

	/** The one arrangement every case here drives: the real injector, the real validator, and the
	 *  service named by {@code fixture} — the support class's own fixture, or the SHIPPED curated seed for the
	 *  cases that are about the shipped population. Allergens and conditions are separate slots
	 *  because one case's witness is an allergy arrangement. */
	private static PatientChart chart(DrugReferenceService service, String question,
			Set<String> allergens, Set<String> conditions) {
		return DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null, allergens, conditions),
						question);
	}

	/** The injected {@code drug_reference} record for {@code question}, for a patient whose recorded
	 *  conditions are {@code conditions}. */
	private static String record(String question, String... conditions) throws IOException {
		return recordFrom(fixtureService(), question, conditions);
	}

	private static String recordFrom(DrugReferenceService service, String question,
			String... conditions) {
		RecordMapping reference = DrugReferenceChartTestSupport.injectedReference(
				chart(service, question, null, DrugReferenceTestSupport.set(conditions)));
		return reference == null ? "" : reference.getText();
	}

	/** The injected {@code safety_finding} texts for the same arrangement — the second channel, which
	 *  since issue #308 states the same answer and must not disagree with the record. Through
	 *  {@link DrugReferenceChartTestSupport#findingTexts}, whose javadoc asks callers to stop writing this
	 *  loop out; it is not written again here. */
	private static List<String> findings(String question, String... conditions) throws IOException {
		return DrugReferenceChartTestSupport.findingTexts(
				chart(fixtureService(), question, null, DrugReferenceTestSupport.set(conditions)));
	}

	/** Which patient-specific section {@code clause} sits in, by asking each section whether it CONTAINS
	 *  the clause — through the shared {@link DrugReferenceChartTestSupport#sectionAfter}, rather than a
	 *  backward scan of its own. An earlier version read only two of the three leads and then, once
	 *  taught the third, still had to bound itself against the trailing rule list, because it located
	 *  the clause with {@code indexOf} and attributed it to the nearest preceding lead — so a clause
	 *  appearing ONLY in that list was reported as sitting in a section. Asking the sections directly
	 *  needs neither the scan nor the bound, and answers "no patient-specific section" for that case
	 *  instead of naming one. Reads the leads in the order {@code render} emits them, so a string two
	 *  sections both carry is attributed to the first, exactly as before. */
	private static String clauseSection(String record, String clause) {
		assertTrue(record.contains(clause), "the record does not carry the clause at all: " + record);
		for (String lead : new String[] { RECORDED, NOT_RECORDED, UNCORROBORATED }) {
			String section = DrugReferenceChartTestSupport.sectionAfter(record, lead);
			if (section != null && section.contains(clause)) {
				return lead;
			}
		}
		return "no patient-specific section";
	}

	@Test
	public void aConditionTokenNestingInsideARecordedConditionIsNotStatedAsTheChartsOwnReading()
			throws IOException {
		// 'liver' inside 'Status Post Cesarean Delivery' — the condition analogue of opium/Tiotropium,
		// and a real concept name from the dictionary the measurement was run over.
		String record = record("Can I give her naltrexone?", "Status Post Cesarean Delivery");
		assertEquals(UNCORROBORATED,
				clauseSection(record, "acute hepatitis or liver failure"),
				"a condition token the recorded condition carries only mid-word must not be stated as "
						+ "this chart's own reading: " + record);
	}

	@Test
	public void aConditionRecordingTheTokenAsAWholeWordIsStillStatedAsRecorded() throws IOException {
		// The other direction, and the one a boundary rule is at risk of breaking: the fragment match
		// the bare containment exists FOR still reaches the recorded section.
		String record = record("Can I give her naltrexone?", "Chronic liver disease");
		assertEquals(RECORDED, clauseSection(record, "acute hepatitis or liver failure"),
				"a recorded condition carrying the token as a whole word still states it: " + record);
	}

	@Test
	public void aShippedSeedConditionTokenIsStillStatedAsRecorded() throws IOException {
		// The LOSS side, over the only real curated condition population that exists. Measured over both
		// corpora: every value the shipped seed's four condition tokens match carries the token as a
		// whole word, so this rule costs that population nothing. 'peptic ulcer' inside 'Peptic Ulcer of
		// Stomach' is one of those five matches, and it is the ONLY shipped condition token that matches
		// anything in either corpus — the other three match nothing, so this case is the whole of the
		// zero-cost evidence rather than one of four. It is NOT an example of what tightening
		// hasConditionToken would cost: containsWord accepts 'peptic ulcer' inside 'Peptic Ulcer of
		// Stomach' and inside 'history of peptic ulcer disease' alike (measured 2026-09-03). What
		// tightening would cost is the inflection below.
		// Through curatedService(), the SHIPPED seed. The support class's fixture deliberately files no
		// 'peptic ulcer' condition rule at all (see its description): a lookalike here would let a later
		// case assert against the fixture while reading as though it asserted against the shipped data,
		// and read from a lookalike, a reworded note or a changed rule in the shipped file would redden
		// nothing.
		String record = recordFrom(DrugReferenceTestSupport.curatedService(),
				"Can I give her ibuprofen?", "Peptic Ulcer of Stomach");
		assertEquals(RECORDED, clauseSection(record, "active peptic ulcer disease"),
				"the shipped seed's own condition token must keep stating its clause: " + record);
	}

	@Test
	public void aTokenNamingADifferentOrganIsNotStatedAsTheChartsOwnReading() throws IOException {
		// 'renal' inside 'adrenal' — a tumour of a different organ, and the second hazard shape the
		// measurement found. Here so the case does not rest on one witness.
		String record = record("Can I give her metformin?", "Malignant tumor of adrenal gland");
		assertEquals(UNCORROBORATED,
				clauseSection(record, "significant renal impairment"),
				"'renal' inside 'adrenal' is not a record of renal impairment: " + record);
	}

	@Test
	public void theFindingChannelStatesTheSameAnswerAsTheRecord() throws IOException {
		// Issue #308: two citable records of one chart must not come apart, and the model was measured
		// answering from the finding when only the record was qualified.
		List<String> findings = findings("Can I give her naltrexone?", "Status Post Cesarean Delivery");
		assertEquals(1, findings.size(), "one fact is one citable record, was: " + findings);
		assertTrue(findings.get(0).contains(DrugReferenceInjector.FINDING_UNCORROBORATED_MATCH),
				"the finding must carry the same provenance clause the record does: " + findings.get(0));
		// The COMPLEMENT, without which this case says only that the two channels agree when both
		// hedge — a regression hedging every condition finding would have left it green.
		List<String> corroborated = findings("Can I give her naltrexone?", "Chronic liver disease");
		assertEquals(1, corroborated.size(), "one fact is one citable record, was: " + corroborated);
		assertFalse(corroborated.get(0).contains(DrugReferenceInjector.FINDING_UNCORROBORATED_MATCH),
				"a corroborated condition rule's finding must go bare: " + corroborated.get(0));
	}

	@Test
	public void anInflectionOfAShippedTokenIsHedged() throws IOException {
		// THE RESIDUE THAT REACHES THE SHIPPED SEED, and the one the first draft of this change did not
		// disclose. "Zero cost over the shipped seed" is true of the two CODED corpora the measurement
		// ran over — no concept in either is spelled this way — and the free-text half of the condition
		// list is unmeasured, because the demo database's condition_non_coded column holds one
		// placeholder across all 853 rows. A clinician typing the condition themselves is exactly where
		// an inflection arises, and `GI bleeding` for the seed's own `gi bleed` is hedged.
		//
		// Not fixable by choosing a different boundary rule: the tail here is `ing`, three letters, so
		// the order-name rule's two-letter inflection allowance does not reach it either — and choosing
		// an allowance at a call site is what reference/CLAUDE.md forbids (#260). What keeps this conservative is
		// that the section asserts nothing and denies nothing: the contraindication is still listed and
		// the chip still fires, so the safety net is intact and only the attribution weakens. That
		// reading holds HERE, where the rule over-hedges a real record; it does not hold on the hazard
		// case, where the same surviving chip's SENTENCE is the false claim — see this class's javadoc,
		// and #374 for the answer the chip publishes beside it.
		String hedged = recordFrom(DrugReferenceTestSupport.curatedService(),
				"Can I give her ibuprofen?", "GI bleeding");
		assertEquals(UNCORROBORATED, clauseSection(hedged, "active gastrointestinal bleeding"),
				"an inflection of the shipped seed's own token is hedged: " + hedged);
		// The control that keeps this from reading as the rule being broadly destructive — the seed's
		// other condition rule still states as recorded — is
		// InjectedContraindicationPatientReadingTest
		// .aConditionOnRecordReadsFromTheConditionListAndOnlyItsOwnRule, over the same shipped seed and
		// the same ENTRY, on its other condition rule — asserting the whole recorded AND not-recorded
		// sections by equality rather than one clause's section. Not copied here; that case is
		// stricter.
	}

	@Test
	public void aPaddedTokenIsPutToTheSameStringItsWitnessFilterTrimmed() throws IOException {
		// The two sides of this leg normalize differently, and until #309's cycle-2 review they did not
		// agree: PatientClinicalContext.recordsMatching filters witnesses on foldedLower(token.trim()),
		// while the boundary question was put to the RAW token — so a curated rule whose token carries
		// stray whitespace found its witness and then failed to match it, and every such rule lost the
		// recorded attribution it had before #309. Nothing in DrugReferenceValidity trims or reports a
		// padded token, so an operator's own file reaches this silently.
		//
		// Acamprosate files Naltrexone's rule with the token padded; the two must answer alike.
		String padded = record("Can I give her acamprosate?", "Chronic liver disease");
		assertEquals(RECORDED, clauseSection(padded, "hepatic impairment"),
				"a padded token must be put to the string its own witness filter trimmed: " + padded);
		// And the padding must not buy a match the trimmed token would not get — the hedge still holds
		// on the nesting case, so this is a normalization fix and not a widening.
		String hedged = record("Can I give her acamprosate?", "Status Post Cesarean Delivery");
		assertEquals(UNCORROBORATED, clauseSection(hedged, "hepatic impairment"),
				"trimming must not widen the match: " + hedged);
	}

	@Test
	public void aClinicallyRightCompoundIsHedgedToo() throws IOException {
		// The residue, kept as a case rather than a sentence: 'Lymphedema' IS oedema, and the boundary
		// rule hedges it. The figures for this shape are on PatientClinicalContext.containsToken with
		// the rest; what is here is the case, so a future change reads the cost rather than a
		// description of it.
		String record = record("Can I give her paracetamol?", "Lymphedema");
		assertEquals(UNCORROBORATED, clauseSection(record, "fluid retention"),
				"the residue this rule gives up, pinned rather than described: " + record);
	}

	/** The {@code allergens} counterpart of {@link #findings}: this case's witness is an ALLERGY
	 *  arrangement, because the guard it re-pins is one the condition leg cannot reach. */
	private static List<String> allergyFindings(String question, String... allergens)
			throws IOException {
		return DrugReferenceChartTestSupport.findingTexts(
				chart(fixtureService(), question, DrugReferenceTestSupport.set(allergens), null));
	}

	@Test
	public void anUnmatchedRuleStillCannotSeedItsKeyAsRecorded() throws IOException {
		// NOT a case about conditions, and it is here because of what #309's change COSTS rather than
		// what it adds. DrugSafetyValidator.addContraindications opens its pre-pass with
		// `if (recordedContraindicationKind(c, context) == null) continue;`, and that guard is what stops
		// an UNMATCHED rule seeding its key corroborated — which would clear a hedge on a clause a
		// sibling key renders identically. Its only witness was
		// UncorroboratedFindingProvenanceChartTest.aRuleTheChartDoesNotRecordCannotStateItsClauseAsRecorded,
		// whose unmatched rule is a CONDITION rule; before #309 that rule corroborated TRUE
		// unconditionally, and after #309 it corroborates FALSE, so deleting the guard stopped reddening
		// anything. Measured: with the guard deleted the whole api suite was green on the post-#309 code
		// and that case FAILED on the pre-#309 code.
		//
		// This restores a witness the condition leg cannot silence, because its unmatched rule is an
		// allergy rule that is not self-named ('nsaid' is no name of Nefopam), which corroborates TRUE
		// unconditionally exactly as before. Delete the `continue` and read this failure.
		List<String> findings = allergyFindings("Is it safe to give her nefopam?", "Nefotenone");
		assertEquals(1, findings.size(), "one fact is one citable record, was: " + findings);
		assertTrue(findings.get(0).contains(DrugReferenceInjector.FINDING_UNCORROBORATED_MATCH),
				"a rule the chart does not record must not clear the hedge on a clause its own key "
						+ "renders identically: " + findings.get(0));
	}

	@Test
	public void anUnmatchedConditionRuleIsUnaffected() throws IOException {
		// The boundary question is asked only of a rule that has already matched, which both call sites
		// gate on. A rule the chart does not record at all keeps stating its own section, so this change
		// cannot have moved a clause into the reading that was never in it.
		// One POSITIVE assertion rather than two negatives: the clause belongs in the NOT-RECORDED
		// section, which rules out both matched sections and, unlike a pair of assertFalse, cannot be
		// satisfied by the record simply not naming the clause at all. Measured: neutering the injector's
		// not-recorded branch leaves a `contains`-based pair green and reddens this.
		String record = record("Can I give her naltrexone?", "Malaria");
		assertEquals(NOT_RECORDED, clauseSection(record, "acute hepatitis or liver failure"),
				"a rule the chart never matched is not recorded and not hedged — it is stated as not "
						+ "recorded: " + record);
	}
}
