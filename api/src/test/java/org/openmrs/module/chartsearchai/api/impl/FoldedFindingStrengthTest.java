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
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DdiDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * A FOLDED finding — one chip asserting a rated interaction AND an unrated class relationship — states
 * the stronger of the two strengths (issue #283).
 *
 * <p><b>Why this exists.</b> Issue #171's fold puts the class arm's duplicate-therapy sentence onto the
 * rated rule's chip when both arms are about the same co-medication, so one finding carries two claims
 * while {@link SafetyWarning#getSeverity()} keeps reporting the RULE's rating (deliberately — see
 * {@code interactionWarning}: folding must not raise or lower what the pair is rated). Grading the
 * strength clause off that rating alone made the fold LOWER the claim: a Minor-rated rule folded with a
 * duplicate-therapy relationship rendered "a caution to note", while the same relationship on its own
 * renders "a reason to withhold" because it is unrated. Same clinical facts, two strengths, decided by
 * whether a rated row happened to exist beside them.
 *
 * <p>It is also a behaviour change beyond what #283 set out to make. Before that issue every finding
 * produced a refusal, so a folded Minor pair refused; softening it was not measured and is not what the
 * report was about. The fold therefore takes the stronger claim, which leaves those pairs exactly where
 * they were and keeps #283 confined to findings whose only claim is the rated rule.
 *
 * <p><b>Not hypothetical.</b> Measured over the shipped knowledge base through the production
 * predicates — the real {@link DdiDrugReferenceSource#parse}, {@link DrugReference#atcSubgroups()} for
 * the subgroup test and {@link DrugReferenceService#lookupByToken} for the partner — <b>108 of the
 * 24,690</b> Minor-rated interaction ROWS the parsed model carries pair two drugs whose subgroups
 * intersect. The ROW is the honest unit here because a chip is raised per subject, so either
 * orientation can fold. The fixture is one of them, sliced verbatim (Methylphenidate × Modafinil,
 * rated Minor, both publishing {@code N06BA} — a subgroup named for a pharmacological action, so the
 * duplicate-therapy claim is licensed rather than vetoed by #183's bar).
 *
 * <p>This javadoc said "54 unordered pairs, each held by both entries", and review measured that
 * wrong — see {@code DrugSafetyValidator.licensesWithholding} for the full breakdown. Through the
 * same three predicates the 108 rows are <b>56</b> unordered display-name pairs, 18 of them held from
 * one side only, with multiplicities of 1, 2, 3 and 5 from the multi-row families. 54 was 108/2 and
 * not a second count, so the reconciliation with a raw-file scan that this paragraph claimed never
 * existed. The fixture pair itself is one of the 32 symmetric ones.
 */
public class FoldedFindingStrengthTest {

	private static final String FIXTURE = "chartsearchai-test/ddi-folded-minor-class-pair.json";

	/** Efavirenz and Nevirapine, rated Moderate and both filed under J05AG — see the file's own note. */
	private static final String MODERATE_FIXTURE = "chartsearchai-test/ddi-folded-moderate-class-pair.json";

	private static final String QUESTION = "Is it safe to give methylphenidate?";

	private static final String CO_MEDICATION = "Modafinil";

	/** The class arm's own sentence, shared by the case that requires it and the case that requires
	 *  its ABSENCE: apart, a reword would redden only the first and quietly make the second stop
	 *  discriminating. */
	private static final String CLASS_SENTENCE = "same ATC class (N06BA)";

	/** Pinned as literals here rather than taken from {@code DrugReferenceInjector}'s constants, and
	 *  deliberately alongside the copies in {@link SafetyFindingSeverityStrengthChartTest} rather than
	 *  hoisted into {@code DrugReferenceChartTestSupport}: the clause is the sentence a safety answer's
	 *  strength now rests on, and a test comparing that constant to itself would stay green through a
	 *  reword that changed what the model reads. Two files pinning it independently is the same
	 *  arrangement {@code LlmProviderTest} documents for the finding prefix. */
	private static final String WITHHOLD = "This finding is a reason to withhold it.";

	private static final String CAUTION = "This finding is a caution to note, not a reason to withhold it.";

	/** The SCREENING arm's caution since issue #348. The divergence this file is about is unchanged —
	 *  the screen still states the weaker claim for the identical pair — but the vocabulary it states
	 *  it in is the current-medication one, because both of a screened pair's drugs are the patient's
	 *  own prescriptions and nothing proposed either of them. */
	private static final String CAUTION_CURRENT = "This finding is a caution about a medication this "
			+ "patient is already taking, not a reason to change it.";

	private static String foldedFinding() throws IOException {
		// ddiFixtureService, not serviceWith(fixtureEntries(…)): the slice is DDInter-shaped, and the
		// curated parser reads a different schema — handed this file it yields no entries at all, so the
		// case passes its own preconditions vacuously and asserts nothing.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(40, null, DrugReferenceTestSupport.set(CO_MEDICATION),
						DrugReferenceTestSupport.set("N06BA07"), null, null),
				QUESTION);
		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(chart);
		assertEquals(1, findings.size(),
				"the fold is the arrangement under test: two arms about one co-medication must be ONE "
						+ "finding, was: " + chart.getText());
		return findings.get(0).getText();
	}

	@Test
	public void theFoldedFindingReallyCarriesBothClaims() throws IOException {
		String finding = foldedFinding();

		assertTrue(finding.toLowerCase().contains("minor"),
				"precondition: the rated half is the Minor rule: " + finding);
		assertTrue(finding.contains(CLASS_SENTENCE),
				"precondition: the unrated half is the duplicate-therapy sentence the fold appends — "
						+ "without it this case would be an ordinary Minor finding: " + finding);
	}

	/**
	 * A MODERATE rule folded with a class relationship withholds too (issue #471). #471 made Moderate a
	 * caution through the RATING alone and left the fold's class leg as it was; ADR Decision 86 kept that
	 * leg for a folded chip, which states the stronger of its two claims. So the Moderate half is a
	 * caution and the finding still withholds, as a folded Minor does. Efavirenz and Nevirapine are the
	 * shipped knowledge base's own rows, rated Moderate and both filed under J05AG. Grading a fold is a
	 * separate decision with its own evidence (ADR Decision 109).
	 */
	@Test
	public void aModerateRuleFoldedWithAClassRelationshipStillStatesTheStrongerClaim() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(MODERATE_FIXTURE);
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(40, null, DrugReferenceTestSupport.set("Nevirapine"),
						DrugReferenceTestSupport.set("J05AG01"), null, null),
				"Can I give this patient efavirenz?");
		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(chart);
		assertEquals(1, findings.size(),
				"the fold is the arrangement under test: two arms about one co-medication must be ONE "
						+ "finding, was: " + chart.getText());
		String finding = findings.get(0).getText();
		assertTrue(finding.contains("Moderate"), "precondition: the rated half is the Moderate rule: "
				+ finding);
		assertTrue(finding.contains("same ATC class (J05AG)"),
				"precondition: the unrated half is the duplicate-therapy sentence the fold appends: "
						+ finding);

		assertTrue(finding.contains(WITHHOLD),
				"a Moderate rule is a caution by its rating, but the fold states the stronger of its two "
						+ "claims (ADR Decision 86), and #471 left the class leg alone: " + finding);
		assertFalse(finding.contains(CAUTION), "and it must not read as a mere caution: " + finding);
	}

	@Test
	public void aFoldedFindingStatesTheStrongerClaimRatherThanTheRatedOne() throws IOException {
		String finding = foldedFinding();

		assertTrue(finding.contains(WITHHOLD),
				"a finding that also asserts an unrated class relationship licenses withholding, or the "
						+ "fold silently downgrades a claim the same relationship makes on its own: "
						+ finding);
		assertFalse(finding.contains(CAUTION),
				"and it must not read as a mere caution: " + finding);
	}

	/**
	 * A fold whose class relationship names only what the two drugs are FOR is the caution its rating is (ADR Decision
	 * 283), over the shipped knowledge base: on the 3.7.1 standalone "Can I give her clopidogrel?" of a patient on aspirin
	 * read "No — Clopidogrel should not be given: it interacts with active order Acetylsalicylic acid (aspirin) — Moderate,
	 * and Clopidogrel is in the same ATC class (B01AC) …" — dual antiplatelet therapy, given together on purpose, refused on
	 * a rating DDInter defines as a caution and a subgroup, platelet aggregation inhibitors, that names an effect members
	 * acting on at least five different targets share.
	 */
	@Test
	public void aRatedPairSharingOnlyAPurposeSubgroupIsTheCautionItsRatingIs() {
		String folded = foldedOverTheShippedData("Can I give her clopidogrel?", "Aspirin", "B01AC06", "same ATC class (B01AC)");
		assertTrue(folded.contains("— Moderate."), "precondition: the rule is rated Moderate: " + folded);
		assertTrue(folded.contains(CAUTION), "was: " + folded);
		assertFalse(folded.contains(WITHHOLD), "was: " + folded);
	}

	/**
	 * And one whose class relationship names what the two drugs ARE still withholds beside a Moderate rating, over the same
	 * data: two NSAIDs of one chemical family. Grading every fold by its rating alone was tried in ADR Decision 283's first
	 * draft, and the model then answered "Can I add naproxen to her ibuprofen?" with "Naproxen can be added to Ibuprofen,
	 * with one caution".
	 */
	@Test
	public void aRatedPairSharingAStructuralSubgroupStillWithholds() {
		String folded = foldedOverTheShippedData("Can I give her naproxen?", "Ibuprofen", "M01AE01", "same ATC class (M01AE)");
		assertTrue(folded.contains("— Moderate."), "precondition: the rule is rated Moderate: " + folded);
		assertTrue(folded.contains(WITHHOLD), "was: " + folded);
	}

	/**
	 * And where the one subgroup a pair shares names only what they are FOR while a curated cross-reactivity group says what
	 * they ARE, the fold still withholds (ADR Decision 283), over the same data: ibuprofen and diclofenac, two NSAIDs of
	 * different chemical families, share only M02AA, anti-inflammatory preparations for topical use. Graded by that
	 * subgroup alone the fold was a caution, and on the 3.7.1 standalone the model answered "Can I continue her Advil?", of a
	 * patient also on diclofenac, with "Ibuprofen can be continued, with several cautions". Her orders carry no ATC code
	 * there, as here, so the codes the pair is compared on are the knowledge base's.
	 */
	@Test
	public void aRatedPairSharingOnlyAPurposeSubgroupButACuratedGroupStillWithholds() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			DrugReferenceTestSupport.activeOrder("order-ibuprofen", "Ibuprofen 400mg"));
		String folded = foldedIn(DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(60, null,
					new LinkedHashSet<String>(orders.get(0).getNames()), null, null, null, orders), "Can I give her diclofenac?"),
			"same ATC class (M02AA)");
		assertTrue(folded.contains("— Moderate."), "precondition: the rule is rated Moderate: " + folded);
		assertTrue(folded.contains(WITHHOLD), "was: " + folded);
	}

	/** The injected finding over the shipped knowledge base that folds {@code classSentence}, for a patient on one order
	 *  named {@code order} and coded {@code code}. */
	private static String foldedOverTheShippedData(String question, String order, String code, String classSentence) {
		return foldedIn(DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(60, null,
					DrugReferenceTestSupport.set(order), DrugReferenceTestSupport.set(code), null, null), question),
			classSentence);
	}

	/** The injected finding of {@code chart} that folds {@code classSentence}. */
	private static String foldedIn(PatientChart chart, String classSentence) {
		String folded = null;
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			if (finding.getText().contains(classSentence)) {
				folded = finding.getText();
			}
		}
		assertTrue(folded != null, "precondition: the class relationship is folded onto the rated rule: " + chart.getText());
		return folded;
	}

	/**
	 * The same two drugs on the same chart, reached by the SCREENING arm instead, state the weaker
	 * claim. What differs is which arm asked, not anything in the data.
	 *
	 * <p>Why the two arms differ, and why that is left rather than closed, is argued once on
	 * {@link SafetyWarning#carriesUnratedRelationship()}. What this case adds is that it is CHECKED:
	 * before #283 neither record stated a strength and the prompt refused on either, so the arms
	 * differed only in detail text and nothing here could see it. Reddens on the mutation it is about
	 * — {@code carriesUnratedRelationship()} returning true unconditionally fails this case and
	 * neither of the two above it.
	 */
	@Test
	public void theScreeningArmStatesTheWeakerClaimForTheSamePairBecauseItRunsNoClassArm()
			throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(40, null,
						DrugReferenceTestSupport.set("Methylphenidate", CO_MEDICATION),
						DrugReferenceTestSupport.set("N06BA04", "N06BA07"), null, null),
				"are there any drug interactions with her current medications?");
		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(chart);

		assertEquals(1, findings.size(),
				"the screen must reach this one pair, or the comparison below is against nothing: "
						+ chart.getText());
		String screened = findings.get(0).getText();
		assertTrue(screened.toLowerCase().contains("minor"),
				"precondition: it is the same rated row the folded case is about: " + screened);
		assertFalse(screened.contains(CLASS_SENTENCE),
				"precondition: the screen raises no class sentence, which is WHY the strengths differ "
						+ "— if this ever fails, the fold reached this arm and the assertion below is "
						+ "the one to re-read: " + screened);

		assertTrue(screened.contains(CAUTION_CURRENT),
				"the screened finding carries the rating alone, so it states a caution — the screening "
						+ "arm's own, since issue #348: " + screened);
		assertFalse(screened.contains(CAUTION),
				"and never the PROPOSAL caution, whose prompt branch opens by stating that the drug "
						+ "can be given: " + screened);
		assertTrue(foldedFinding().contains(WITHHOLD),
				"while the drug-in-play arm states withholding for the identical pair — the divergence "
						+ "this case exists to keep visible");
	}
}
