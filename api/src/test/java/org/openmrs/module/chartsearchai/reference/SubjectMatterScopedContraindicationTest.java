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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest.reading;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * The active-order contraindication arm is scoped to what the RESPONSE IS ABOUT.
 *
 * <p><b>Why this exists.</b> chartsearchai is a question-answering module — its README opens "lets
 * clinicians ask natural language questions about a patient's chart and get answers with source
 * citations" — and {@link DrugSafetyValidator}'s own contract is a check that "runs after the answer
 * is generated and <em>annotates</em> it". Issue #143 widened one arm past that contract: it walked
 * every active order against every recorded allergy and condition <em>whatever the question and the
 * answer named</em>, so the identical chips rode every response. Measured live on the 3.7.1
 * standalone against patient {@code a7090f70}: "any allergies?", "are there any drug interactions
 * with her current medications?", "does she have cancer?" and "what is her date of birth?" all
 * returned the same two contraindication chips, byte for byte. An alert with no acknowledgement
 * state, repeated on a channel that only opens when someone asks something else, is the shape that
 * trains a clinician to stop reading it.
 *
 * <p><b>What replaces it.</b> A chip is raised when either side of it is in the response's subject
 * matter — the question, the answer, or a record the answer cited. Both sides count because a
 * contraindication relates two things and either can be what was asked about: the DRUG side keeps
 * the case issue #143 was really built for (a prescribed drug named only by a cited
 * {@code drug_order} record, which issue #105's echo rule removes from the in-play set), and the
 * FINDING side keeps a chip whose drug is never mentioned but whose allergy or condition is what the
 * response is about. A question in the medication, allergy or condition domain widens its own side
 * wholesale, because there the patient's list IS the topic even when no individual name is written
 * out.
 *
 * <p><b>What this deliberately gives up</b>, recorded so it is not rediscovered as a bug: a
 * prescribing error nobody ever asks a drug-shaped question about is no longer announced. That is
 * not a safety net this module can honestly carry — it has no subscription, no acknowledgement and
 * no delivery path that opens unprompted — and since issue #280 the finding is served by a surface
 * that does not need them, {@code GET /chartsearchai/chartalerts}, which a client ASKS for rather
 * than one that opens on its own ({@link StandingChartAlertsTest}). Acknowledgement state is still
 * elsewhere (order entry, a chart banner, CDS hooks). See the rewritten case in
 * {@link ActiveOrderContraindicationTest}, which is where this reverses a documented decision.
 *
 * <p>Every case drives the real {@code DrugSafetyValidator.validate} with real querystore-shaped chart
 * records, over the real bundled curated dataset ({@code sourceFormat=json}, whose ibuprofen entry
 * carries both an identity-resolvable name and curated allergy and condition rules) — except the two
 * CROSS-REACTIVITY cases ({@link #anAllergyTheResponseCitesReachesADrugItCrossReactsWith} and its
 * control), which need the DDInter excerpt plus the curated cross-reactivity groups
 * ({@link #nsaidValidator()}) because the curated four carry no two entries the data relates, and only
 * where the allergen and the order are DIFFERENT substances does the finding side run on its own — with
 * one substance the drug side is satisfied by the same words and the leg never executes.
 */
public class SubjectMatterScopedContraindicationTest {

	/** The order name as a chart carries it — the shared one, so this class and the standing surface
	 *  cannot come to measure two charts spelled alike. */
	private static final String IBUPROFEN_ORDER = DrugReferenceTestSupport.IBUPROFEN_ORDER;

	/** The order record the patient's chart carries, and the one an answer about her medications cites. */
	private static final RecordMapping ORDER_RECORD =
			DrugReferenceChartTestSupport.drugOrderRecord(2, "order-uuid-1", IBUPROFEN_ORDER);

	/** A chart record about something else entirely — the shape of the cancer question that prompted this. */
	private static final RecordMapping TUMOUR_RECORD = new RecordMapping(1,
			ChartSearchAiConstants.RESOURCE_TYPE_CONDITION, "condition-uuid-1", null,
			"Condition: Malignant tumor of base of tongue");

	/**
	 * The condition one of ibuprofen's curated rules fires on, as a chart record an answer can cite.
	 * Deliberately in TITLE CASE, as a clinician's chart writes it: {@code containsFolded} folds the
	 * haystack but does not lower-case it, so the normalisation {@link SubjectMatter} applies on the way
	 * in is load-bearing here. With all-lower-case prose, removing it changed no test — measured.
	 */
	private static final RecordMapping ULCER_RECORD = new RecordMapping(3,
			ChartSearchAiConstants.RESOURCE_TYPE_CONDITION, "condition-uuid-3", null,
			"Condition: Peptic Ulcer Disease");

	/**
	 * A charted allergy record naming a DIFFERENT substance from the order — aspirin against an
	 * ibuprofen order — so a case citing it exercises the finding side alone. The two are linked by
	 * the shipped curated NSAID group ({@code M01AE} + {@code N02BA}), which is cross-branch and so
	 * unreachable through ATC subgroups.
	 */
	private static final RecordMapping ASPIRIN_ALLERGY_RECORD = new RecordMapping(4,
			ChartSearchAiConstants.RESOURCE_TYPE_ALLERGY, "allergy-uuid-4", null,
			"Allergy: Aspirin. Reaction: rash");

	private static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	/**
	 * The DDInter excerpt plus the curated cross-reactivity groups: the curated four carry no
	 * two entries sharing a class, so a finding-side case needs a dataset where the allergen and the
	 * order are genuinely different substances the data still relates.
	 */
	private static DrugSafetyValidator nsaidValidator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
	}

	private static PatientClinicalContext ctx(java.util.Set<String> allergies,
			java.util.Set<String> conditions) {
		return DrugReferenceTestSupport.prescribedIbuprofenChart(allergies, conditions);
	}

	/**
	 * A chart with TWO contraindicated prescriptions, her findings split across both chart lists:
	 * {@code docs/drug-kb-demo.md}'s Margaret Holloway reduced to what this arm reads. The single-order
	 * {@link #ctx} above cannot separate "the arm is scoped" from "the arm found its only subject" —
	 * with one prescription there is no second chip for a scoping failure to leak.
	 */
	private static PatientClinicalContext twoPrescriptionsCtx() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Amoxicillin 500mg", "Gentamicin 80mg"), null,
				DrugReferenceTestSupport.set("Penicillin drug class", "Aminoglycoside"),
				DrugReferenceTestSupport.set("Significant renal impairment"));
	}

	private static PatientChart chart(RecordMapping... records) {
		return DrugReferenceChartTestSupport.chartOf(records);
	}

	private static List<String> detailsOf(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			out.add(warning.getDetail());
		}
		return out;
	}

	/** The contraindication chips {@code question} raises for {@code context}, by detail — the
	 *  pre-answer production shape, so the only thing varying between calls is the question. */
	private static List<String> contraindicationDetails(String question,
			PatientClinicalContext context) {
		return detailsOf(contraindications(validator().validate("", reading(question), context, null)));
	}

	private static List<SafetyWarning> contraindications(List<SafetyWarning> warnings) {
		return DrugReferenceTestSupport.contraindications(warnings);
	}

	@Test
	public void aResponseAboutSomethingElseRaisesNoChipAboutHerPrescriptions() {
		// The reported case, reduced: she is on ibuprofen and allergic to ibuprofen, and the clinician
		// asked about her cancer. The order record is IN the chart and simply not what the answer is
		// about — nothing here is a drug question, an allergy question, or a citation naming either.
		List<SafetyWarning> warnings = validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading("Does she have cancer?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		assertEquals(0, contraindications(warnings).size(),
				"a question about her cancer must not carry chips about her prescriptions, was: "
						+ warnings);
	}

	@Test
	public void anUncitedReferenceRecordNamingHerPrescriptionIsNotSubjectMatter() {
		// aResponseAboutSomethingElseRaisesNoChipAboutHerPrescriptions, with one thing added: an UNCITED drug_reference record whose text names the
		// drug she is on. Issue #360 widened the ECHO test's attribution corpus to take in every
		// reference-group record whether or not the answer cited it; this arm's corpus was deliberately
		// left where it was. Handing this arm the wider list widens issue #143's gate, and this is the
		// case that says so: the record is the only thing naming the drug, the
		// question is about her cancer, and a chip would mean the module's own injected material had
		// become what the response is about.
		RecordMapping uncitedReference = new RecordMapping(5,
				ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE, "ibuprofen", null,
				"Drug reference — Ibuprofen (ATC M01AE01). Interactions: aspirin (Major).");

		List<SafetyWarning> warnings = validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading("Does she have cancer?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, uncitedReference).getMappings());

		assertEquals(0, contraindications(warnings).size(),
				"an injected reference record the answer never cited must not put her prescription in "
						+ "subject matter, was: " + warnings);
	}

	@Test
	public void theDrugSideStillFiresWhenTheAnswerCitesTheOrderRecord() {
		// Issue #143's real case, preserved: the answer names the drug only by reciting the cited
		// drug_order record, so #105's echo rule keeps it out of the in-play set and this arm is the
		// only one that can check it. Here the drug IS the subject matter.
		List<SafetyWarning> warnings = validator().validate(
				"Her only active medication is " + IBUPROFEN_ORDER + " [2].", reading("What is she taking?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		assertEquals(1, contraindications(warnings).size(),
				"the prescribed drug the answer is about must still be checked, was: " + warnings);
		// The curated rule outranks the identity check where it carries the deployment's own note
		// (issue #146), which is unchanged by this scoping and pinned here so a later change to the
		// FOLD cannot pass by silently renaming the chip this case is about.
		assertEquals("Ibuprofen is contraindicated by an active allergy: documented ibuprofen allergy",
				contraindications(warnings).get(0).getDetail(),
				"in the curated rule's own wording, was: " + warnings);
	}

	@Test
	public void theFindingSideFiresForADrugTheResponseNeverMentions() {
		// The other half of "either side": the answer is about her peptic ulcer and never writes the
		// word ibuprofen, but the drug that ulcer contraindicates is one she is on. Scoping the arm to
		// the drug side alone would lose this, which is why the rule is two-sided rather than an echo test.
		// The ANSWER is the only carrier: it names the ulcer and cites the tumour record, so the ulcer
		// record sitting uncited in the same chart cannot be what put the chip in scope.
		//
		// The QUESTION is deliberately cue-free — no medication, allergy or CONDITION cue — because a
		// conditions-domain question ("what is on her problem list?", which this case used to ask) is
		// itself a widening since aConditionsQuestionPutsHerRecordedConditionsInSubjectMatter below, and
		// it would satisfy the gate on its own. This case would still pass, for a reason that is not the
		// one it is named for, and the answer-carrier leg would go unpinned.
		List<SafetyWarning> warnings = validator().validate(
				"Her problems include Peptic Ulcer Disease, and a tumour of the tongue [1].",
				reading("What should I know about her?"),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		assertEquals(1, contraindications(warnings).size(),
				"the finding the response is about must still reach the drug it contraindicates, was: "
						+ warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen", "active condition"),
				"worded as the in-play arm words it, was: " + warnings);
	}

	@Test
	public void aFindingNamedOnlyByTheQuestionIsSubjectMatterToo() {
		// The third carrier. Subject matter is question + answer + cited records, and each has to be
		// able to carry a finding on its own or the set is really only two of them. Here the clinician
		// names the ulcer and the answer does not, in the case the LLM answers about something else.
		List<SafetyWarning> warnings = validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].",
				reading("Does her Peptic Ulcer Disease rule out an anti-inflammatory?"),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		assertEquals(1, contraindications(warnings).size(),
				"a finding the question names must reach the drug it contraindicates, was: " + warnings);
	}

	@Test
	public void aFindingTheResponseIsNotAboutStaysSilent() {
		// The finding side is per-finding and not "she has some condition somewhere". The answer cites a
		// condition record, so a gate reading "is any recorded finding in subject matter" would pass —
		// and the finding it passes on is not the one the rule fired on. This is the cancer case again
		// at token granularity, and the reason the gate is asked of the rule's own token.
		List<SafetyWarning> warnings = validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading("Does she have cancer?"),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		assertEquals(0, contraindications(warnings).size(),
				"a rule may only speak for the finding the response is actually about, was: " + warnings);
	}

	@Test
	public void anAllergyTheResponseCitesReachesADrugItCrossReactsWith() {
		// The finding side through a CITATION and nothing else, which the identity case cannot show:
		// there the allergen IS the drug, so the drug side is satisfied by the same words and this leg
		// never runs. Here they are different substances — an aspirin allergy against an ibuprofen
		// order, linked by the shipped curated NSAID group across ATC branches — the question carries
		// no allergy cue, and the word "ibuprofen" appears nowhere in the response. What puts the chip
		// in scope is that the answer cited the allergy record.
		List<SafetyWarning> warnings = nsaidValidator().validate(
				"The reaction documented at that visit is recorded here [4].",
				reading("What happened at her last visit?"),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		assertEquals(1, contraindications(warnings).size(),
				"an allergy the response cites must still reach the drug it cross-reacts with, was: "
						+ warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen", "cross-reactivity group"),
				"through the curated group, was: " + warnings);
	}

	@Test
	public void aQuestionNamingAnAllergenDoesNotChipAboutTheOrdersThatAllergyCrossReactsWith() {
		// The finding side's half of the same defect, measured on the same chart and the same day as
		// anAnswerRecitingThisModulesOwnFindingDoesNotChipAboutThePartnerItNames: "Is hydrocortisone
		// safe for her?" raised SIX contraindication chips, and only two were about hydrocortisone. The
		// other four were about her prednisone, budesonide, dexamethasone and methylprednisolone orders,
		// because the question named a drug that is ALSO one of her allergens, that reading made the
		// allergy subject matter, and every order cross-reacting with it then chipped.
		//
		// Same shape here in the fixture the cross-reactivity cases already use: aspirin is her ALLERGEN
		// and ibuprofen is her order, related by the shipped curated NSAID group. A question naming a
		// DRUG is a question about that drug. What says a question is about her ALLERGIES is
		// QueryScopeRouter.asksAboutAllergies, which still widens, and a clinician's own citation of the
		// allergy record still opens it — anAllergyTheResponseCitesReachesADrugItCrossReactsWith above
		// is that case and must stay green beside this one.
		List<SafetyWarning> warnings = nsaidValidator().validate(
				"No \u2014 the patient has a recorded allergy to aspirin.", reading("Is aspirin safe for her?"),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		assertFalse(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen", "cross-reactivity group"),
				"her ibuprofen order is not what an aspirin question asked about, was: " + warnings);
	}

	@Test
	public void theSameAllergyStaysSilentWhereTheResponseDoesNotCiteIt() {
		// The control that makes the case above about the citation rather than about the chart: same
		// patient, same order, same allergy, same chart — only the record the answer cites differs.
		List<SafetyWarning> warnings = nsaidValidator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading("Does she have cancer?"),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		assertEquals(0, contraindications(warnings).size(),
				"an allergy the response never mentions must not chip her prescriptions, was: "
						+ warnings);
	}

	@Test
	public void theInjectorsPreAnswerFindingsAreASubsetOfTheChipsBesideTheAnswer() {
		// The property DrugReferenceInjector's javadoc rests on, which this scoping changed from an
		// equality into a subset and therefore has to pin. The pre-answer pass calls validate with an
		// EMPTY answer (its subject matter is the question alone); the chips pass adds the answer and
		// the records it cited. Every test SubjectMatter applies is monotone in those texts, so a
		// finding can appear beside the answer that was not in the prompt — never the reverse, which is
		// the direction that would assert a record nothing chips.
		//
		// The arrangement has to leave the pre-answer pass with something to promote or the comparison
		// below is over an empty list and pins nothing — which is what a first version of this case did,
		// asserting 0 pre-answer findings and then iterating them. A MEDICATION-domain question is what
		// gives it a finding with no answer yet, and it is also the leg most likely to break monotonicity,
		// since the drug side is satisfied by the question-derived widening rather than by a text the
		// chips pass would only ever add to. The answer is about her tumour, so it names neither side and
		// contributes nothing of its own: the chip beside it has to come from the same widening.
		PatientClinicalContext context = ctx(DrugReferenceTestSupport.set("ibuprofen"), null);
		String question = "What are her current medications?";

		List<SafetyWarning> preAnswer = validator().validate("", reading(question), context, null);
		List<SafetyWarning> chips = validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading(question), context,
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		// The anti-vacuity guard, asserted rather than assumed: without it a later change that emptied
		// the pre-answer pass would turn the loop below back into a no-op and this case would stay green
		// while checking nothing at all.
		assertEquals(1, contraindications(preAnswer).size(),
				"the pre-answer pass must promote something here or the comparison below is vacuous, was: "
						+ preAnswer);
		for (SafetyWarning finding : contraindications(preAnswer)) {
			assertTrue(detailsOf(chips).contains(finding.getDetail()),
					"every pre-answer finding must have a chip beside the answer, missing: "
							+ finding.getDetail() + ", chips were: " + chips);
		}
	}

	@Test
	public void theQuestionAloneCanLeaveThePreAnswerPassWithNothingToPromote() {
		// The other side of the pair above, and the reason the subset is a subset rather than an
		// equality: this question names neither side and carries no widening cue, so the prompt gets no
		// finding, while the answer citing the drug_order record puts the drug in subject matter and the
		// chip appears beside the answer. A finding in the chips that was not in the prompt is the
		// direction that has always been allowed — a drug only the ANSWER names cannot be known before
		// there is an answer.
		PatientClinicalContext context = ctx(DrugReferenceTestSupport.set("ibuprofen"), null);
		String question = "What is she taking?";

		List<SafetyWarning> preAnswer = validator().validate("", reading(question), context, null);
		List<SafetyWarning> chips = validator().validate(
				"Her only active medication is " + IBUPROFEN_ORDER + " [2].", reading(question), context,
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		assertEquals(0, contraindications(preAnswer).size(),
				"the question alone names neither side here, was: " + preAnswer);
		assertEquals(1, contraindications(chips).size(),
				"the answer citing the order record does, was: " + chips);
	}

	@Test
	public void aMedicationQuestionPutsHerWholeActiveListInSubjectMatter() {
		// The widening, drug side: "what is she on" makes her medication list the topic even though no
		// individual drug name is written anywhere. Without it the arm would depend on the LLM happening
		// to write a name, which is the sort of prose-shaped gate issue #143 was right to distrust.
		List<SafetyWarning> warnings = validator().validate("", reading("What are her current medications?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null), null);

		assertEquals(1, contraindications(warnings).size(),
				"a medication question keeps her own prescriptions in scope, was: " + warnings);
	}

	@Test
	public void anAllergyQuestionPutsHerRecordedAllergiesInSubjectMatter() {
		// The widening, finding side, and the shape the reported "any allergies?" case takes: the
		// question is about her allergies, so a drug one of them contraindicates is worth a chip even
		// when the answer names neither.
		List<SafetyWarning> warnings = validator().validate("", reading("Does she have any allergies?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null), null);

		assertEquals(1, contraindications(warnings).size(),
				"an allergy question keeps her own allergy records in scope, was: " + warnings);
	}

	@Test
	public void aConditionsQuestionPutsHerRecordedConditionsInSubjectMatter() {
		// The third widening, and the one the first version of this change left out. A contraindication
		// relates a drug to a recorded finding, and a recorded finding is an allergy OR a condition, so
		// the argument the other two rest on — a question about that LIST makes the list the topic even
		// where the prose writes no individual name — reads identically here. Left out, the gate was
		// asymmetric for no reason anyone could state: "does she have any allergies?" promoted a finding
		// into the prompt and "what conditions does she have?" did not, though the ulcer rule is as much
		// the topic in the second as the allergy is in the first.
		//
		// The empty answer is the pre-answer production shape (DrugReferenceInjector.preAnswerFindings),
		// which is where the asymmetry actually bit: with an answer, an enumeration usually spells the
		// condition out and containsToken reaches it without any widening at all.
		List<SafetyWarning> warnings = validator().validate("", reading("What conditions does she have?"),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")), null);

		assertEquals(1, contraindications(warnings).size(),
				"a conditions question keeps her own condition records in scope, was: " + warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen", "active condition"),
				"worded as the in-play arm words it, was: " + warnings);
	}

	@Test
	public void aQuestionNamingOnePrescriptionDoesNotChipAboutAnother() {
		// The reported defect's own shape, which no other case here has: a patient on SEVERAL orders,
		// each contraindicated by her own records. Every case above puts her on one drug, so none of
		// them can tell "the arm is scoped" from "the arm found its only subject" — the chip that has to
		// disappear is the one about the order the response is NOT about, and with one order there is no
		// such chip to miss. This is Margaret Holloway's chart from docs/drug-kb-demo.md, reduced: the
		// amoxicillin question must carry her penicillin chip and neither of the gentamicin ones.
		List<SafetyWarning> warnings = validator().validate("", reading("Is amoxicillin safe for this patient?"),
				twoPrescriptionsCtx(), null);

		assertEquals(1, contraindications(warnings).size(),
				"the question's own drug, and nothing about the other prescription, was: " + warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Amoxicillin", "penicillin-class"),
				"and it is the amoxicillin one, was: " + warnings);
	}

	@Test
	public void anAnswerRecitingThisModulesOwnFindingDoesNotChipAboutThePartnerItNames() {
		// The case above passes an EMPTY answer, so the only thing that could have opened the arm is the
		// question, and it is correctly scoped to it. With an answer the picture changes, and the shape
		// below is the one measured live on the 3.7.1 standalone (patient Sarah Taylor
		// dc8560c9-6d2b-45bf-861c-8fcf562ec9b1, 2026-09-14): "Is aspirin safe for her?" raised TEN
		// contraindication chips about her five corticosteroid orders and her steroid allergies, none of
		// which the clinician asked about.
		//
		// No widening opened them — QueryScopeRouter.asksAboutMedications is false for that question,
		// driven against the built jar. The ANSWER opened them: aspirin interacts with every one of her
		// nine active orders, so the answer named every one as an interaction PARTNER, and that naming was
		// read as the response being ABOUT those drugs. The same question about a drug interacting with
		// nothing she was on ("Is amoxicillin safe for her?") raised none, so the off-question noise
		// scaled with how well the interaction screen worked.
		//
		// The partner is named in an injected safety_finding, which is why the record below is one: a name
		// the answer carries only because this module put it there is not what the clinician asked about.
		// Both sides have to be vetoed, not just the drug side — the arm reads the drug OR the finding, and
		// "Gentamicin" in the answer reaches the allergen leg as readily as the order leg.
		RecordMapping finding = new RecordMapping(1,
				ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING, "finding-uuid-1", null,
				"Amoxicillin interacts with active order Gentamicin \u2014 Moderate.");

		List<SafetyWarning> warnings = validator().validate(
				"Amoxicillin interacts with active order Gentamicin [1].",
				reading("Is amoxicillin safe for this patient?"), twoPrescriptionsCtx(),
				chart(finding).getMappings());

		assertEquals(1, contraindications(warnings).size(),
				"the question's own drug, and nothing about the partner the answer named, was: " + warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Amoxicillin", "penicillin-class"),
				"and it is the amoxicillin one, was: " + warnings);
	}

	@Test
	public void eachWideningBringsBackItsOwnListAndNoOther() {
		// The three widenings over that same multi-order chart, which is where they are separable: her
		// three findings split two-to-one across the allergy and condition lists, so a widening that
		// reached the wrong list shows up as a count. Asserted together rather than as three cases
		// because what is being pinned is the PARTITION — that the medication widening is the union and
		// the other two are disjoint halves of it — and three separate assertions of a size cannot say
		// that. These are the counts docs/drug-kb-demo.md promises an operator running the demo.
		PatientClinicalContext context = twoPrescriptionsCtx();

		List<String> onMedications =
				contraindicationDetails("What are her current medications?", context);
		List<String> onAllergies = contraindicationDetails("Does she have any allergies?", context);
		List<String> onConditions = contraindicationDetails("What conditions does she have?", context);

		assertEquals(3, onMedications.size(),
				"the medication widening is her whole active-order list, was: " + onMedications);
		assertEquals(2, onAllergies.size(),
				"the allergy widening is the two findings on her allergy list, was: " + onAllergies);
		assertEquals(1, onConditions.size(),
				"the condition widening is the one on her problem list, was: " + onConditions);
		assertTrue(onMedications.containsAll(onAllergies) && onMedications.containsAll(onConditions),
				"and each finding-side widening is a subset of the drug-side one, was: " + onAllergies
						+ " / " + onConditions + " against " + onMedications);
		for (String allergyChip : onAllergies) {
			assertFalse(onConditions.contains(allergyChip),
					"the two finding-side widenings must not overlap, shared: " + allergyChip);
		}
	}

	@Test
	public void aConditionsQuestionWidensConditionsAndNotHerAllergiesAsWell() {
		// The widening is per LIST, not "the question is about her chart". An allergy rule matched on
		// her allergy list is not what a conditions question asked about, so it stays out — the same
		// separation aFindingTheResponseIsNotAboutStaysSilent holds at token granularity, held here
		// between the widenings themselves. Without it the three collapse into one "asks about her
		// chart", and a question naming any record domain would carry chips about every other.
		List<SafetyWarning> warnings = validator().validate("", reading("What conditions does she have?"),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null), null);

		assertEquals(0, contraindications(warnings).size(),
				"a conditions question must not reach her allergy records, was: " + warnings);
	}
}
