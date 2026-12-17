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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Realizes the draft PR's drug-safety eval cases as real-pipeline tests: each runs the production
 * {@link DrugSafetyValidator#validate(String, SafetyCheckRequest.Maker, PatientClinicalContext)} (or the answer-only
 * {@link DrugSafetyValidator#validate(String, PatientClinicalContext)} overload, which asks nothing,
 * {@link SafetyCheckRequest#NOTHING_ASKED}) over the real bundled dataset with a hand-built clinical context (the value-object
 * input shape the production builder produces). Per-check toggles fall back to their {@code true}
 * defaults with no OpenMRS context, matching production defaults.
 */
public class DrugSafetyValidatorTest {

	private DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	/**
	 * A validator backed by the real WHO ATC sample (parsed by the real
	 * {@link AtcDrugReferenceSource#parse}), so the class-based reasoning is exercised over
	 * authoritative classification entries that carry NO hand-authored rules — the case the
	 * class layer exists for.
	 */
	private DrugSafetyValidator atcValidator() throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.atcService(false));
	}

	private PatientClinicalContext withActiveAtc(Integer age, Set<String> activeAtcCodes) {
		return DrugReferenceTestSupport.ctx(age, null, null, activeAtcCodes, null, null);
	}

	private boolean detailContains(List<SafetyWarning> warnings, String type, String drug, String... needles) {
		return DrugReferenceTestSupport.detailContains(warnings, type, drug, needles);
	}

	private PatientClinicalContext ctx(Integer age, Set<String> drugs, Set<String> allergies,
			Set<String> conditions) {
		return DrugReferenceTestSupport.ctx(age, null, drugs, null, allergies, conditions);
	}

	private boolean has(List<SafetyWarning> warnings, String type, String drugContains) {
		return DrugReferenceTestSupport.has(warnings, type, drugContains);
	}

	private Set<String> set(String... values) {
		return DrugReferenceTestSupport.set(values);
	}

	private void assertStatedDailyDose(String answer, String statedDaily) {
		List<SafetyWarning> warnings = validator().validate(answer, ctx(5, null, null, null));
		assertTrue(detailContains(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen", statedDaily),
				"\"" + answer + "\" should state " + statedDaily + ", got " + warnings);
	}

	@Test
	public void overdoseIsFlaggedWhenDailyTotalExceedsMax() {
		// 600 mg x4/day = 2400 mg/day, over the 1200 mg/day pediatric (2-11) maximum.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 600 mg every 6 hours can be given for pain.",
				ctx(5, null, null, null));
		assertTrue(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"a daily total over the age-band maximum should be flagged");
	}

	@Test
	public void overdoseUsesEveryNHoursFrequency() {
		// 500 mg every 8 hours = 1500 mg/day > 1200 max.
		List<SafetyWarning> warnings = validator().validate(
				"Give ibuprofen 500 mg every 8 hours.", ctx(5, null, null, null));
		assertTrue(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"));
	}

	@Test
	public void doseUnderMaxIsNotFlagged() {
		// 200 mg x3/day = 600 mg/day, under the 1200 max -> no overdose, nothing else in context.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 200 mg three times a day is appropriate.",
				ctx(5, null, null, null));
		assertFalse(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"));
	}

	@Test
	public void interactionIsFlaggedAgainstActiveOrder() {
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen could help with the pain.",
				ctx(40, set("warfarin"), null, null));
		assertTrue(has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"ibuprofen + active warfarin order should flag an interaction");
	}

	@Test
	public void contraindicationIsFlaggedAgainstAllergy() {
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 200 mg as needed.",
				ctx(40, null, set("nsaid"), null));
		assertTrue(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "ibuprofen"),
				"ibuprofen with an NSAID allergy should flag a contraindication");
	}

	@Test
	public void noFalsePositiveWhenAnswerNeedsNoReference() {
		// Chart-sufficient answer naming no reference drug -> no warnings. Read the arrangement, not
		// only the assertion: since issue #143 that is no longer an unconditional property of the
		// module, because the patient's own active orders are checked against her allergies too. TWO
		// things keep this case at zero, and neither alone would be worth relying on: her one order
		// (warfarin) resolves to no entry in the curated dataset this case runs on, and the response is
		// about her blood pressure, which the subject-matter scoping of that arm requires it not to be.
		// Give her an order the dataset carries and this call still warns about nothing — it takes a
		// response about the drug or about the allergy as well.
		List<SafetyWarning> warnings = validator().validate(
				"The patient's most recent blood pressure is 120/80 mmHg [1].",
				ctx(40, set("warfarin"), set("nsaid"), null));
		assertTrue(warnings.isEmpty(), "an answer naming no reference drug must produce no warnings");
	}

	@Test
	public void frequencyParsingMapsEveryNHoursToDosesPerDay() {
		// Read through validate, so the frequency is parsed from the folded clause production builds
		// (issue #272). 1300 mg is over the 1200 mg/day age 2-11 ceiling at any frequency, so the chip
		// always fires and the daily total it states moves with the doses-per-day parsed.
		assertStatedDailyDose("Ibuprofen 1300 mg one tablet every 6 hours.", "~5200 mg/day");
		assertStatedDailyDose("Ibuprofen 1300 mg every 8 hours.", "~3900 mg/day");
		assertStatedDailyDose("Ibuprofen 1300 mg twice daily.", "~2600 mg/day");
		assertStatedDailyDose("Ibuprofen 1300 mg three times a day.", "~3900 mg/day");
		// No frequency and once daily both count as one dose a day, so this pins that "as needed" is
		// not read as a multiple — the 0-versus-1 difference itself reaches no output and is not pinned.
		assertStatedDailyDose("Ibuprofen 1300 mg as needed for pain.", "~1300 mg/day");
	}

	/** Each states 6 g of paracetamol a day: a frequency the status cannot place still counts for the warning. */
	@Test
	public void aFrequencyTheStatusCannotPlaceStillCountsForTheWarning() {
		for (String answer : new String[] { "Paracetamol 1000 mg (2 tablets) every 4 hours.",
				"Paracetamol 1000 mg IV over 15 minutes every 4 hours.",
				"Paracetamol every 4 hours, 1000 mg each dose." }) {
			assertTrue(detailContains(validator().validate(answer, ctx(40, null, null, null)),
					SafetyWarning.TYPE_OVERDOSE, "paracetamol", "~6000 mg/day"), answer);
		}
	}

	@Test
	public void overdoseNotAttributedToADrugNamedInANeighbouringClause() {
		// A paracetamol dose in the next clause must not be charged to ibuprofen, which
		// has no dose of its own here. The dose must attribute to the nearest drug.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen may help with pain; paracetamol 1000 mg every 6 hours is an alternative.",
				ctx(5, null, null, null));
		assertFalse(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"a paracetamol dose in a neighbouring clause must not flag ibuprofen");
	}

	@Test
	public void overdoseFrequencyDoesNotBleedAcrossSentences() {
		// Ibuprofen 600 mg with no frequency in its own sentence = 600 mg/day, under the
		// 1200 max. The "every 6 hours" belongs to the next sentence and must not apply.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 600 mg was administered. Paracetamol every 6 hours was also charted.",
				ctx(5, null, null, null));
		assertFalse(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"a frequency in a different sentence must not inflate the ibuprofen daily total");
	}

	@Test
	public void statedReferenceCeilingIsNotReadAsAPrescribedDose() {
		// Reciting the reference maximum (which the injector feeds the LLM) must not itself
		// trip an overdose: a number introduced by a limit cue is a ceiling, not a dose.
		List<SafetyWarning> warnings = validator().validate(
				"For ibuprofen, the maximum 2400 mg per day should not be exceeded.",
				ctx(5, null, null, null));
		assertFalse(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"a dose introduced by 'maximum' is a ceiling, not a prescribed dose");
	}

	@Test
	public void frequencyWordFormsRequireWordBoundaries() {
		// "bd" inside "abdominal" must not be read as twice-daily; a real "bd" still parses.
		assertStatedDailyDose("Ibuprofen 1300 mg for abdominal discomfort.", "~1300 mg/day");
		assertStatedDailyDose("Ibuprofen 1300 mg bd.", "~2600 mg/day");
	}

	@Test
	public void decimalDoseIsNotSplitByTheClauseDelimiter() {
		// The clause splitter must not break "333.5" on its decimal point: 333.5 mg x4 = 1334 mg/day.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 333.5 mg every 6 hours.", ctx(5, null, null, null));
		assertTrue(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"a decimal mg dose must be parsed, not split on its decimal point");
	}

	@Test
	public void realSingleDrugOverdoseStillFlaggedAfterAnchoring() {
		// Guard against over-correction: a genuine single-drug overdose must still fire.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 800 mg every 6 hours.", ctx(5, null, null, null));
		assertTrue(has(warnings, SafetyWarning.TYPE_OVERDOSE, "ibuprofen"),
				"800 mg x4 = 3200 mg/day must still exceed the 1200 mg/day maximum");
	}

	// --- Class-based (ATC) safety reasoning: turns authoritative classification into warnings ---

	@Test
	public void classContraindicationAcrossSameAtcSubgroup() throws IOException {
		// Ibuprofen allergy + a naproxen recommendation: both are ATC M01AE (propionic-acid NSAIDs),
		// so class reasoning raises a cross-reactivity contraindication even though the ATC source
		// carries no hand-authored contraindication rules.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Naproxen could be considered for this patient.",
				ctx(40, null, set("ibuprofen"), null));
		assertTrue(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "naproxen"),
				"naproxen (M01AE02) shares ATC subgroup M01AE with an ibuprofen (M01AE01) allergy");
		assertTrue(detailContains(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "Naproxen", "ibuprofen", "M01AE"),
				"the contraindication should name the cross-reacting allergen and the shared ATC subgroup");
	}

	@Test
	public void classContraindicationForRecordedAllergyToTheNamedDrug() throws IOException {
		// The single most important case: the answer names a drug the patient is allergic to. ATC
		// entries carry no rules, so only the allergen arm catches it — by IDENTITY, not by class
		// (the allergy resolves to the very entry the answer recommends). That distinction is what
		// issue #135 turned on: identity needs no ATC code, so it must not be gated on one.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen 200 mg as needed.",
				ctx(40, null, set("ibuprofen"), null));
		assertTrue(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "ibuprofen"),
				"an ibuprofen allergy must flag an ibuprofen recommendation");
	}

	@Test
	public void contraindicationFiresWhenQuestionNamesDrugButAnswerDoesNot() throws IOException {
		// Reliability fix: the clinician asks about ibuprofen and the patient has a recorded ibuprofen
		// allergy, but the LLM's answer phrases it by class ("an NSAID allergy") and NEVER writes
		// "ibuprofen". The safety net must still fire — it keys off the QUESTION (findImpliedByQuery), not only
		// the answer's word choice. Pre-fix, the answer named no drug, so nothing was checked.
		List<SafetyWarning> warnings = atcValidator().validate(
				"The patient has an allergy to NSAID (drug allergen).",
				asked("Is ibuprofen contraindicated for her?").proposing(),
				ctx(40, null, set("ibuprofen"), null));
		assertTrue(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "ibuprofen"),
				"a contraindication for the asked-about drug must fire even when the answer never names it");
	}

	@Test
	public void contraindicationFiresFromQuestionEvenWhenAnswerIsEmpty() throws IOException {
		// Extreme of the decoupling: the LLM produced no usable answer text, but the clinician asked
		// about a drug the patient is allergic to. The question-driven check must still fire (the old
		// answer-only guard that returned early on an empty answer is deliberately gone).
		List<SafetyWarning> warnings = atcValidator().validate(
				"",
				asked("Is ibuprofen safe for her?").proposing(),
				ctx(40, null, set("ibuprofen"), null));
		assertTrue(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "ibuprofen"),
				"a contraindication for the asked-about drug must fire even when the answer is empty");
	}

	@Test
	public void questionDrivenCheckRespectsAtcBranchBoundaryNoFalsePositive() throws IOException {
		// The question-driven path must be as class-correct as the answer-driven one — it must not
		// warn for ANY drug merely named in the question. Aspirin (N02BA01, salicylates) is a DIFFERENT
		// ATC branch from ibuprofen (M01AE01), so asking about it with an ibuprofen allergy must NOT warn.
		// Aspirin enters only via the question here (the answer names no resolvable drug).
		List<SafetyWarning> warnings = atcValidator().validate(
				"The patient has an allergy to NSAID (drug allergen).",
				asked("Is acetylsalicylic acid a good option for her?").proposing(),
				ctx(40, null, set("ibuprofen"), null));
		assertFalse(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "acetylsalicylic"),
				"the question-driven path must not link aspirin to an ibuprofen allergy across ATC branches");
	}

	@Test
	public void drugInBothQuestionAndAnswerWarnsOnlyOnce() throws IOException {
		// A drug named in BOTH the question and the answer must be checked once, not twice. The
		// question∪answer union dedups by identity, which holds only because findImpliedByQuery returns
		// the shared getAll() cache's own objects (it filters that walk in place rather than copying rows);
		// this pins that contract so a future findImpliedByQuery that returned copies (breaking dedup)
		// would fail here rather than silently double-warn.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen 200 mg as needed.",
				asked("Is ibuprofen safe for her?").proposing(),
				ctx(40, null, set("ibuprofen"), null));
		long contra = warnings.stream()
				.filter(w -> w.getType().equals(SafetyWarning.TYPE_CONTRAINDICATION)
						&& w.getDrug().equalsIgnoreCase("ibuprofen"))
				.count();
		assertEquals(1, contra,
				"a drug named in both question and answer must produce one contraindication, not two");
	}

	@Test
	public void classContraindicationNotRaisedAcrossDifferentAtcBranch() throws IOException {
		// Honest boundary (ADR Decision 24): aspirin (N02BA01, salicylates) is a DIFFERENT ATC
		// branch from ibuprofen (M01AE01, propionic NSAIDs), so class membership alone does NOT
		// link them — NSAID cross-reactivity spans branches and needs curated data, not ATC.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Acetylsalicylic acid is a reasonable option here.",
				ctx(40, null, set("ibuprofen"), null));
		assertFalse(has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "acetylsalicylic"),
				"ATC class matching must not link aspirin to an ibuprofen allergy across ATC branches");
	}

	@Test
	public void classInteractionFlaggedForSameClassActiveOrder() throws IOException {
		// Answer recommends ibuprofen while the patient already has an active naproxen order
		// (M01AE02). Same ATC subgroup M01AE -> a duplicate-therapy interaction, no rule needed.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen could help with the pain.", withActiveAtc(40, set("M01AE02")));
		assertTrue(has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"ibuprofen + an active same-class (M01AE) naproxen order should flag duplicate therapy");
		assertTrue(detailContains(warnings, SafetyWarning.TYPE_INTERACTION, "Ibuprofen", "naproxen", "M01AE"),
				"the interaction should name the active order it duplicates and the shared ATC subgroup");
	}

	@Test
	public void classInteractionNotRaisedWhenTheActiveOrderIsTheSameDrug() throws IOException {
		// The answer describes ibuprofen and ibuprofen (M01AE01) is itself the active order: this is
		// restating existing therapy, not a duplicate -> no interaction (the false positive we avoid).
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen 200 mg is already charted.", withActiveAtc(40, set("M01AE01")));
		assertFalse(has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"the same drug already on order must not be flagged as a duplicate-therapy interaction");
	}

	@Test
	public void classInteractionForSameClassOrderNotInTheDatasetNamesTheBareCode() throws IOException {
		// An active order whose ATC code shares ibuprofen's M01AE subgroup but is NOT one of the
		// dataset's substances (e.g. a partial dataset, or an order mapped to a code the dataset
		// omits): the duplicate-therapy interaction still fires, naming the bare ATC code rather
		// than silently dropping the warning.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen could help with the pain.", withActiveAtc(40, set("M01AE99")));
		assertTrue(detailContains(warnings, SafetyWarning.TYPE_INTERACTION, "Ibuprofen", "M01AE99"),
				"an in-class order absent from the dataset should still warn, named by its ATC code");
	}

	@Test
	public void classInteractionNotRaisedForDifferentClassActiveOrder() throws IOException {
		// Amoxicillin (J01CA04) is a different ATC class than ibuprofen (M01AE01) -> no duplicate therapy.
		List<SafetyWarning> warnings = atcValidator().validate(
				"Ibuprofen could help with the pain.", withActiveAtc(40, set("J01CA04")));
		assertFalse(has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"a different-class active order must not flag a duplicate-therapy interaction");
	}

	@Test
	public void duplicateAllergyAliasesProduceASingleContraindication() {
		// advil and brufen are both ibuprofen aliases; two allergy records that resolve to the same
		// reference drug must produce ONE contraindication, not one per alias. (Real bundled JSON
		// dataset, whose curated rules do NOT key on these brand aliases — so the only thing that
		// fires is the allergen arm's IDENTITY comparison, which must dedupe by resolved allergen.
		// Not the class comparison, despite both living in that arm: the aliases resolve to the very
		// entry in play, which is the distinction issue #135 turned on.)
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen 200 mg as needed.",
				ctx(40, null, set("advil", "brufen"), null));
		long ibuprofenContraindications = warnings.stream()
				.filter(w -> w.getType().equals(SafetyWarning.TYPE_CONTRAINDICATION)
						&& w.getDrug().equalsIgnoreCase("Ibuprofen"))
				.count();
		assertEquals(1, ibuprofenContraindications,
				"two aliases of the same allergen must not double-warn");
	}
}
