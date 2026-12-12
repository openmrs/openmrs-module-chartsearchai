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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * Echo scoping for the answer side of {@link DrugSafetyValidator} (issues #105 and #360): a drug the
 * ANSWER names while a record the mention is ATTRIBUTABLE to already names it (a recited reference
 * partner, an allergy the answer reports off the chart) is a mention, not a proposal — it must not be
 * validated against the patient as if someone suggested prescribing it. A drug the QUESTION names, or
 * that the answer introduces on its own authority (no attributable record contains it), keeps the
 * full safety check.
 *
 * <p>Attributable is the union of two things, and which half a case exercises is the point of the
 * case. A chart record must be CITED inline — it is the patient's own data, so the marker is the
 * evidence that the answer was reporting it rather than proposing. A reference-group record needs no
 * citation: this module put it in the prompt and does not need the model to say so. Requiring one was
 * issue #360 — an answer that emitted no bracket had the whole of #105's scoping skipped, and recited
 * partners raised Major chips about drugs neither charted nor asked about.
 *
 * <p>The reference half is TWO record types and each has its own case, because the membership test is
 * the GROUP rather than a type name and the drug_reference-only narrowing of it is what the
 * predicate's javadoc records as tried and reverted. The finding half is pinned on the SCREENING arm
 * deliberately: a screening question injects no {@code drug_reference} record at all, so there that
 * narrowing is not a partial loss but the reported defect back in full.
 *
 * <p>All scenarios run the real pipeline: entries parsed from the real DDInter excerpt,
 * charts built by the real injector, and the real {@code validate} overload that production
 * calls with the chart's mappings.
 */
public class DrugSafetyValidatorEchoScopingTest {

	private static final String QUESTION_IBUPROFEN = "Can she take ibuprofen for pain?";

	/** Context: active order Aspirin (level-5 code), nothing else. */
	private static PatientClinicalContext aspirinOrderCtx() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin"),
				DrugReferenceTestSupport.set("B01AC06"), null, null);
	}

	/** Context: one active Simvastatin order and nothing else — the typo control's patient. */
	private static PatientClinicalContext simvastatinOrderCtx() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Simvastatin"),
				DrugReferenceTestSupport.set("C10AA01"), null, null);
	}

	/** Context: active order Simvastatin plus a recorded aspirin allergy (the panadol shape). */
	private static PatientClinicalContext simvastatinWithAspirinAllergyCtx() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Simvastatin"),
				DrugReferenceTestSupport.set("C10AA01"), DrugReferenceTestSupport.set("aspirin"), null);
	}

	/** The thin file-shaped delegates DrugReferenceTestSupport's javadoc prescribes. */
	private static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
	}

	/** Real chart with the ibuprofen reference injected by the REAL injector for the shared question. */
	private static PatientChart injectedIbuprofenChart() {
		return DrugReferenceChartTestSupport.injector(DrugReferenceTestSupport.ddinterService())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), aspirinOrderCtx(), QUESTION_IBUPROFEN);
	}

	@Test
	public void echoedReferencePartnerIsNotValidatedAsAProposal() {
		// The erythromycin-cascade shape: the answer recites a partner (lisinopril) out of the
		// cited drug-reference record. Lisinopril x aspirin is a real row (Moderate), so before
		// echo scoping the recitation raised a Lisinopril chip against the aspirin order even
		// though nobody proposed lisinopril.
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(refMapping.getText().toLowerCase().contains("lisinopril"),
				"precondition: the real rendered ibuprofen record names lisinopril");

		String answer = "Ibuprofen interacts with lisinopril (Moderate. NSAIDs may attenuate the "
				+ "antihypertensive effects of ACE inhibitors) [" + refMapping.getIndex() + "].";
		List<SafetyWarning> warnings = validator().validate(answer, reading(QUESTION_IBUPROFEN),
				aspirinOrderCtx(), chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"the question-named drug keeps its safety check against the aspirin order");
		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "lisinopril"),
				"a partner recited out of the cited reference record must not chip as a proposal");
	}

	@Test
	public void uncitedRecitationOfAnInjectedRecordIsNotValidatedAsAProposal() {
		// Issue #360, the reported shape: echoedReferencePartnerIsNotValidatedAsAProposal's recitation
		// with the citation marker taken off. Live, one Metformin-interactions answer that emitted no bracket recited six
		// partner names out of the injected record and raised four chips — a Moderate and three Majors
		// — about drugs neither charted nor asked about, while the same question about another drug
		// happened to end in a marker and raised none. Whether a clinician saw three spurious Major
		// warnings was decided by whether the model wrote "[7]".
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(refMapping.getText().toLowerCase().contains("lisinopril"),
				"precondition: the real rendered ibuprofen record names lisinopril");

		String answer = "Ibuprofen interacts with lisinopril (Moderate. NSAIDs may attenuate the "
				+ "antihypertensive effects of ACE inhibitors).";
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");
		List<SafetyWarning> warnings = validator().validate(answer, reading(QUESTION_IBUPROFEN),
				aspirinOrderCtx(), chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"the question-named drug keeps its safety check against the aspirin order");
		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "lisinopril"),
				"a partner recited out of an injected reference record must not chip as a proposal "
						+ "merely because the answer emitted no bracket, was: " + warnings);
	}

	@Test
	public void anUncitedRecitationOfAnInjectedSafetyFindingIsNotValidatedAsAProposalEither() {
		// The other half of what "recitable" admits, and the half a type-name narrowing takes away.
		// RecordMapping answers isRecitableReferenceMaterial by the GROUP, so a safety_finding is
		// attributable uncited for the same reason a drug_reference is — this module rendered it into the
		// prompt. Narrowing that answer to RESOURCE_TYPE_DRUG_REFERENCE.equals(getResourceType()), the
		// alternative the validator's javadoc records as tried and reverted, is invisible in every other
		// case here: mutate that line and read THIS failure.
		//
		// The screening arm is where the narrowing is not marginal but the reported defect itself. A
		// screening question names no drug, so it injects no drug_reference record at all and every
		// recitable record in the chart is a finding — the corpus would collapse back to the cited one
		// and issue #360's fix would be a no-op for the whole arm.
		//
		// Real pipeline throughout: the shipped knowledge base, the shared six-order screening chart,
		// and the real injectorWithSafety, so the answer recites a record production actually rendered.
		// The finding it recites spells out lovastatin inside its mechanism prose (a statin this
		// patient is not on and nobody asked about), and lovastatin has above-floor rows against her
		// orders — so the chips are available and only attribution withholds them.
		DrugReferenceService shipped = DrugReferenceTestSupport.serviceWith(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext screened = DrugReferenceTestSupport.screenedSixOrderChart();
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shipped).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), screened,
				DrugReferenceTestSupport.SCREENING_QUESTION);
		assertTrue(DrugReferenceChartTestSupport.injectedReferences(chart).isEmpty(),
				"precondition: a screening question injects no drug_reference record, so a finding is "
						+ "the only recitable record this case can be attributed to, was: "
						+ DrugReferenceChartTestSupport.referenceTexts(chart));
		RecordMapping recited = null;
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			if (finding.getText().toLowerCase().contains("lovastatin")) {
				recited = finding;
				break;
			}
		}
		assertNotNull(recited, "precondition: the pre-answer pass must render a finding whose mechanism "
				+ "prose names lovastatin, or this case asserts nothing — findings were: "
				+ DrugReferenceChartTestSupport.findingTexts(chart));

		String answer = recited.getText();
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");
		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(shipped).validate(answer,
				reading(DrugReferenceTestSupport.SCREENING_QUESTION), screened, chart.getMappings());

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "lovastatin"),
				"a substance named only inside a recited safety_finding must not chip as a proposal — "
						+ "it is neither charted nor asked about, was: "
						+ DrugReferenceTestSupport.chipLeads(warnings));
		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "simvastatin"),
				"and the screening arm still chips the patient's own interacting orders, so the "
						+ "assertion above is not satisfied by an empty list, was: "
						+ DrugReferenceTestSupport.chipLeads(warnings));
	}

	@Test
	public void aDrugNoInjectedRecordNamesIsStillValidatedWhenTheAnswerProposesItUncited() {
		// The net issue #360's widening must not swallow, and the case that makes the assertion above
		// non-vacuous: the chart carries a REAL injected reference record, the answer cites nothing,
		// and the drug it proposes is one that record does not name. Sertraline x aspirin is a Moderate
		// row, so the chip is available; only attribution can withhold it, and nothing attributes this
		// mention to anything.
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertFalse(refMapping.getText().toLowerCase().contains("sertraline"),
				"precondition: the rendered ibuprofen record must NOT name sertraline, or this case "
						+ "asserts nothing — it was: " + refMapping.getText());

		List<SafetyWarning> warnings = validator().validate("Sertraline would be a reasonable choice.",
				reading(QUESTION_IBUPROFEN), aspirinOrderCtx(), chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "sertraline"),
				"a drug no attributable record names is the answer's own proposal and keeps its "
						+ "safety check, was: " + warnings);
	}

	@Test
	public void aQuestionMisspellingItsDrugStillValidatesTheSpellingTheAnswerGetsRight() {
		// Issue #105's own typo control, which issue #360 requires unchanged: the question misspells
		// the drug so it resolves to nothing and NOTHING reference-group is injected for it, the answer
		// spells it right and cites nothing, and the answer-side match is the only thing that can raise
		// the chip.
		//
		// Read it as the EMPTY-CORPUS base case rather than as a net under attribution generally, which
		// is what it used to claim to be. The precondition below asserts this chart carries no recitable
		// record at all, so the echo test here is answered by an empty corpus however it decides what a
		// corpus NAMES: widen isEchoOfAttributableRecord to return whether that corpus is non-empty —
		// attribution by a record's presence rather than by what it names — and this case stays green.
		// aQuestionMisspellingItsDrugStillValidatesItWhereARecitableRecordIsInTheCorpus is the same
		// rescue with a record in the corpus, and it reddens under that mutation.
		//
		// Clarithromycin x Simvastatin (Major) is the pinned excerpt's macrolide analogue of #105's own
		// erythromycin x simvastatin. Run through the injector WITH the validator behind it, so what
		// the pre-answer pass injects for a drug-less question is measured rather than assumed: with
		// the plain injector the validator is unset and preAnswerFindings returns empty whatever the
		// question is, so no safety_finding could exist in the fixture and the precondition below
		// would be structural.
		String question = "what other drugs are contraindicated with clarithromicin?";
		PatientChart chart = DrugReferenceChartTestSupport
				.injectorWithSafety(DrugReferenceTestSupport.ddinterService())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), simvastatinOrderCtx(), question);
		String answer = "Clarithromycin should be avoided.";
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");
		assertTrue(DrugReferenceChartTestSupport.injectedReferenceGroupRecords(chart).isEmpty(),
				"precondition: a question naming no drug must inject no RECITABLE record — neither a "
						+ "drug_reference nor a safety_finding — or the corpus would have something to "
						+ "attribute the answer's mention to, was: " + chart.getMappings());

		List<SafetyWarning> warnings = validator().validate(answer, reading(question), simvastatinOrderCtx(),
				chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION,
				"clarithromycin"), "the spelling the ANSWER got right must still be checked against "
						+ "her simvastatin order, was: " + warnings);
	}

	@Test
	public void aQuestionMisspellingItsDrugStillValidatesItWhereARecitableRecordIsInTheCorpus() {
		// Issue #105's typo rescue in the shape a WIDENING of attribution can reach, and the reason the
		// control above is not that shape: there the corpus is empty, so the echo test is decided before
		// it looks at any record. Here the question misspells one drug and names another correctly, so
		// the real injector renders a drug_reference record for the one it resolved and the attributable
		// corpus is NOT empty — the answer's corrected spelling survives only because no record in that
		// corpus NAMES it. Widen isEchoOfAttributableRecord to return whether the corpus is non-empty
		// and read this failure.
		//
		// Clarithromycin x Simvastatin (Major) is the row, as in the control. What keeps clarithromycin
		// out of the ibuprofen record is MAX_INTERACTION_RENDER_CHARS: the rendered partners and their
		// mechanism prose spend that budget before the macrolide is reached. Asserted rather than
		// assumed, because a KB or budget change that put the name in would silently turn this case into
		// a restatement of the residue aPartnerTheAnswerProposesRatherThanRecitesIsWithheldToo pins.
		String question = "Is clarithromicin safe with her ibuprofen?";
		PatientChart chart = DrugReferenceChartTestSupport
				.injectorWithSafety(DrugReferenceTestSupport.ddinterService())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), simvastatinOrderCtx(), question);
		List<RecordMapping> recitable = DrugReferenceChartTestSupport.injectedReferenceGroupRecords(chart);
		assertFalse(recitable.isEmpty(),
				"precondition: the correctly-spelled drug must put a recitable record in the corpus, or "
						+ "this case is the empty-corpus control again, was: " + chart.getMappings());
		for (RecordMapping record : recitable) {
			assertFalse(record.getText().toLowerCase().contains("clarithromycin"),
					"precondition: no recitable record may name the spelling the answer gets right, or "
							+ "the rescue below is withheld as the accepted residue instead, was: "
							+ record.getText());
		}

		String answer = "Clarithromycin should be avoided.";
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");
		List<SafetyWarning> warnings = validator().validate(answer, reading(question), simvastatinOrderCtx(),
				chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION,
				"clarithromycin"), "a corpus with a record in it that does not name the answer's drug "
						+ "attributes nothing, so the spelling the ANSWER got right is still checked "
						+ "against her simvastatin order, was: " + warnings);
	}

	@Test
	public void aSubstanceNamedOnlyInsideARenderedMechanismParagraphIsWithheldToo() {
		// The residue's true SHAPE, and the half that is easy to state wrongly: an injected record
		// renders each partner's mechanism paragraph verbatim, and those paragraphs name substances the
		// record never claims as partners. So the withheld set is not "the question drug's KB
		// partners" — it reaches every name the rendered prose carries.
		//
		// On the SHIPPED knowledge base, for this question against an aspirin order, the record's
		// rendered partners are aspirin and kanamycin; naproxen appears only inside the aspirin
		// mechanism sentence ("...others including indomethacin, naproxen, and tiaprofenic acid may
		// also interact"). Naproxen x acetylsalicylic acid is a Moderate row, so the chip is available
		// and only attribution withholds it — which means "try a different NSAID", the commonest
		// alternative-proposal shape after an NSAID question, is inside the residue. Pinned rather than
		// argued, so a later reader meets a decision instead of discovering it. The shipped KB is used
		// deliberately: the 16-entry excerpt carries no naproxen, so this shape is unconstructible
		// there.
		DrugReferenceService shipped = DrugReferenceTestSupport.serviceWith(
				DrugReferenceTestSupport.shippedEntries());
		PatientChart chart = DrugReferenceChartTestSupport.injector(shipped).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), aspirinOrderCtx(), QUESTION_IBUPROFEN);
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(refMapping.getText().toLowerCase().contains("naproxen"),
				"precondition: the rendered record must carry naproxen in its mechanism prose");
		String answer = "Naproxen would be a reasonable alternative.";
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");

		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(shipped).validate(answer,
				reading(QUESTION_IBUPROFEN), aspirinOrderCtx(), chart.getMappings());

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "naproxen"),
				"a name the record carries only as mechanism prose is withheld too — the residue is "
						+ "wider than the partner list, was: " + warnings);
	}

	@Test
	public void aPartnerTheAnswerProposesRatherThanRecitesIsWithheldToo() {
		// The residue issue #360 accepts, pinned so it reads as a decision rather than a discovery.
		// Attribution is by RECORD and not by how the answer uses the name, so this answer — which
		// proposes lisinopril on its own authority rather than reciting it — is withheld exactly as the
		// recitation above is. It is issue #105's own accepted trade with the bracket removed: #105
		// already exempted an answer that BOTH cited a record naming the drug AND proposed it.
		//
		// What is given up is systematic rather than incidental: an injected drug_reference record
		// renders the question drug's partner list AND each partner's mechanism paragraph, so the
		// drugs this cannot chip from the answer side are that drug's KB partners and every substance
		// those paragraphs name — which is also the set an answer draws alternatives from.
		// aSubstanceNamedOnlyInsideARenderedMechanismParagraphIsWithheldToo pins that second half.
		// The bound is NOT the order-driven contraindication arm, which restores contraindications and
		// only for a drug the patient is already on; what stays withheld here is an INTERACTION finding
		// about a drug she is not on. Deciding it any other way needs evidence the answer RECITED the
		// name, and the one such signal available — text the answer reproduces from the record — is
		// refuted by measurement on the real chart, where the model paraphrases and misspells the very
		// prose it is copying.
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(refMapping.getText().toLowerCase().contains("lisinopril"),
				"precondition: the real rendered ibuprofen record names lisinopril");

		List<SafetyWarning> warnings = validator().validate(
				"Her hypertension is untreated; consider starting lisinopril.", reading(QUESTION_IBUPROFEN),
				aspirinOrderCtx(), chart.getMappings());

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "lisinopril"),
				"a proposal of a drug an injected record names is withheld too — the accepted residue, "
						+ "was: " + warnings);
	}

	@Test
	public void theWithheldResidueIsNotOnlyAnInteractionFinding() {
		// The residue's shape, stated where it can go stale otherwise. The exemption removes the drug
		// from inPlay ALTOGETHER, and the interaction, overdose and drug-in-play contraindication arms
		// all iterate that set — so an uncited answer proposing a drug she is ALLERGIC to raises no
		// contraindication chip either, where that drug is one an injected record names. This is issue
		// #105's settled trade rather than a new one: ActiveOrderContraindicationTest
		// .aRecitedPartnerThePatientIsNotTakingGainsNoContraindicationCheck pins the same withholding
		// for a CITED record as the DESIRED behaviour, because chipping there would announce a
		// contraindication about a drug nobody proposed. What #360 changes is that it no longer turns
		// on whether the model emitted a bracket.
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(refMapping.getText().toLowerCase().contains("lisinopril"),
				"precondition: the real rendered ibuprofen record names lisinopril");
		PatientClinicalContext allergicToLisinopril = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Aspirin"), DrugReferenceTestSupport.set("B01AC06"),
				DrugReferenceTestSupport.set("lisinopril"), null);

		List<SafetyWarning> warnings = validator().validate(
				"Her hypertension is untreated; consider starting lisinopril.", reading(QUESTION_IBUPROFEN),
				allergicToLisinopril, chart.getMappings());

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_CONTRAINDICATION,
				"lisinopril"), "the contraindication is withheld too, not only the interaction — the "
						+ "residue in the shape it actually has, was: " + warnings);
	}

	@Test
	public void allergyEchoedOffTheChartDoesNotChipItself() {
		// The panadol shape: the question's drug resolves to nothing, and the answer reports the
		// patient's aspirin allergy from a cited chart record. Before echo scoping that mention
		// made aspirin "in play", raising a circular contraindication chip ("the patient has a
		// recorded allergy to the drug she is allergic to") plus an interaction chip against her
		// own simvastatin order — warnings about a drug nobody proposed.
		List<RecordMapping> mappings = Arrays.asList(
				new RecordMapping(230, "allergy", "allergy-uuid-1", null, "Allergy: Aspirin (severity unknown)"));
		String answer = "The patient has a recorded allergy to Aspirin [230]. "
				+ "No information regarding an allergy or contraindication to Panadol is recorded.";
		List<SafetyWarning> warnings = validator().validate(answer, reading("Is it safe to give her panadol?"),
				simvastatinWithAspirinAllergyCtx(), mappings);

		assertTrue(warnings.isEmpty(),
				"an allergy the answer reports off the chart must raise no chips, was: " + warnings);
	}

	@Test
	public void anUncitedChartRecordNamingTheDrugDoesNotExemptIt() {
		// The boundary issue #360 stops at: the chart half of the attribution corpus still requires an
		// inline marker. Same fixture as allergyEchoedOffTheChartDoesNotChipItself with the [230]
		// taken off — the record still names Aspirin, and the answer still says
		// it, but nothing attributes the mention to the record, so aspirin stays in play and chips.
		//
		// A chart record is the patient's own data: a drug named in one is by construction about this
		// patient, so the marker is doing real work there — it is the evidence the answer was REPORTING
		// the record rather than proposing on its own authority. Widening this half as well would
		// exempt a genuine proposal whenever her own notes happen to name the drug. Neuter
		// RecordMapping.isRecitableReferenceMaterial to a constant true and read this failure.
		List<RecordMapping> mappings = Arrays.asList(
				new RecordMapping(230, "allergy", "allergy-uuid-1", null, "Allergy: Aspirin (severity unknown)"));
		String answer = "The patient has a recorded allergy to Aspirin.";
		assertTrue(ChartSearchAiUtils.citedIndexes(answer).isEmpty(),
				"precondition: this answer must carry no inline citation marker at all");

		List<SafetyWarning> warnings = validator().validate(answer, reading("Is it safe to give her panadol?"),
				simvastatinWithAspirinAllergyCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "aspirin"),
				"an UNCITED chart record must not attribute the answer's mention to itself, so the "
						+ "aspirin allergy she has is still chipped, was: " + warnings);
	}

	@Test
	public void uncitedAnswerProposalIsStillValidated() {
		// The net this scoping must not weaken: a question that names no drug, answered by a
		// bare recommendation with no citation. The proposal keeps the full check and still
		// chips against the active aspirin order.
		List<RecordMapping> mappings = Arrays.asList(
				new RecordMapping(3, "obs", "obs-uuid-3", null, "Pain score 7/10"));
		List<SafetyWarning> warnings = validator().validate("Ibuprofen would be a reasonable choice.",
				reading("What can we give for pain?"), aspirinOrderCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"an answer-proposed drug must keep its safety check");
	}

	@Test
	public void citedRecordThatDoesNotContainTheDrugDoesNotExemptIt() {
		// A citation next to the mention only exempts the drug when the cited record itself
		// names it — citing a pain score while recommending ibuprofen is a proposal.
		List<RecordMapping> mappings = Arrays.asList(
				new RecordMapping(3, "obs", "obs-uuid-3", null, "Pain score 7/10"));
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen is appropriate given her pain score [3].",
				reading("What can we give for pain?"), aspirinOrderCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"a cited record that does not name the drug must not exempt the proposal");
	}

	@Test
	public void questionNamedDrugIsValidatedEvenWhenTheAnswerOnlyEchoesIt() {
		// Question-side naming always wins: even when every answer mention of the drug is an
		// echo of the cited reference record, the clinician asked about it, so it is checked.
		PatientChart chart = injectedIbuprofenChart();
		RecordMapping refMapping = DrugReferenceChartTestSupport.injectedReference(chart);

		String answer = "Record [" + refMapping.getIndex() + "] lists interactions for Ibuprofen.";
		List<SafetyWarning> warnings = validator().validate(answer, reading(QUESTION_IBUPROFEN),
				aspirinOrderCtx(), chart.getMappings());

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"a question-named drug is always validated, echo or not");
	}

	@Test
	public void publicMappingsEntryPointFailsSafeWithoutOpenmrsContext() {
		// Executes the real public 4-arg entry point (the one production calls): with no OpenMRS
		// context the feature GP reads fail-safe to disabled, so it must return empty and never
		// throw — the same never-break-the-answer-path contract as the 3-arg entry.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen would be a reasonable choice.", reading("What can we give for pain?"),
				(org.openmrs.Patient) null, Collections.<RecordMapping> emptyList());

		assertTrue(warnings.isEmpty(), "no OpenMRS context -> feature reads disabled -> empty, no throw");
	}

	@Test
	public void withoutMappingsEveryAnswerMentionIsValidated() {
		// The mappings-less overloads keep the pre-scoping behavior: with no RECORDS to attribute an
		// echo to, every answer-named drug is validated (conservative direction). The reason is the
		// absent chart and not the absent citation — since issue #360 those are no longer the same
		// thing — uncitedRecitationOfAnInjectedRecordIsNotValidatedAsAProposal pins the
		// uncited-but-attributable half.
		List<SafetyWarning> warnings = validator().validate(
				"The patient has a recorded allergy to Aspirin [230].", reading("Is it safe to give her panadol?"),
				simvastatinWithAspirinAllergyCtx(), Collections.<RecordMapping> emptyList());

		assertFalse(warnings.isEmpty(),
				"no mappings -> no echo attribution possible -> answer mentions stay validated");
	}
}
