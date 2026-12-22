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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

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
 * <p>All scenarios run the real pipeline: entries parsed from the real DDInter excerpt
 * and the real {@code validate} overload that production calls with the chart's records, each record stating
 * whether the case's answer cites it.
 */
public class DrugSafetyValidatorEchoScopingTest extends DrugSafetyValidatorEchoScopingTestSupport {

	@Test
	public void allergyEchoedOffTheChartDoesNotChipItself() {
		// The panadol shape: the question's drug resolves to nothing, and the answer reports the
		// patient's aspirin allergy from a cited chart record. Before echo scoping that mention
		// made aspirin "in play", raising a circular contraindication chip ("the patient has a
		// recorded allergy to the drug she is allergic to") plus an interaction chip against her
		// own simvastatin order — warnings about a drug nobody proposed.
		String answer = "The patient has a recorded allergy to Aspirin [230]. "
				+ "No information regarding an allergy or contraindication to Panadol is recorded.";
		List<StatedChartRecord> mappings = Arrays.asList(
				StatedChartRecord.chartRecord("Allergy: Aspirin (severity unknown)").citedBy(answer));
		List<SafetyWarning> warnings = validator().validate(answer, asked("Is it safe to give her panadol?"),
				simvastatinWithAspirinAllergyCtx(), mappings);

		assertTrue(warnings.isEmpty(),
				"an allergy the answer reports off the chart must raise no chips, was: " + warnings);
	}

	@Test
	public void anUncitedChartRecordNamingTheDrugDoesNotExemptIt() {
		// The boundary issue #360 stops at: a chart record must be cited for an answer's mention of a drug to be
		// attributable to it. The record above, which this answer does not cite: it still names Aspirin and the answer
		// still says it, but nothing attributes the mention to the record, so aspirin stays in play and chips.
		// chartsearchai's DrugSafetyValidatorEchoScopingChartTest case of this name is the same arrangement in its
		// records, whose answer carries no marker (ADR Decision 852).
		List<StatedChartRecord> mappings =
				Arrays.asList(StatedChartRecord.chartRecord("Allergy: Aspirin (severity unknown)"));
		List<SafetyWarning> warnings = validator().validate("The patient has a recorded allergy to Aspirin.",
				asked("Is it safe to give her panadol?"), simvastatinWithAspirinAllergyCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_CONTRAINDICATION, "aspirin"),
				"a chart record the answer does not cite must not attribute the answer's mention to itself, so the "
						+ "aspirin allergy she has is still chipped, was: " + warnings);
	}

	@Test
	public void uncitedAnswerProposalIsStillValidated() {
		// The net this scoping must not weaken: a question that names no drug, answered by a
		// bare recommendation with no citation. The proposal keeps the full check and still
		// chips against the active aspirin order.
		List<StatedChartRecord> mappings = Arrays.asList(StatedChartRecord.chartRecord("Pain score 7/10"));
		List<SafetyWarning> warnings = validator().validate("Ibuprofen would be a reasonable choice.",
				asked("What can we give for pain?").screeningHerOrders(), aspirinOrderCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"an answer-proposed drug must keep its safety check");
	}

	@Test
	public void citedRecordThatDoesNotContainTheDrugDoesNotExemptIt() {
		// A citation next to the mention only exempts the drug when the cited record itself
		// names it — citing a pain score while recommending ibuprofen is a proposal.
		String answer = "Ibuprofen is appropriate given her pain score [3].";
		List<StatedChartRecord> mappings =
				Arrays.asList(StatedChartRecord.chartRecord("Pain score 7/10").citedBy(answer));
		List<SafetyWarning> warnings = validator().validate(answer,
				asked("What can we give for pain?").screeningHerOrders(), aspirinOrderCtx(), mappings);

		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "ibuprofen"),
				"a cited record that does not name the drug must not exempt the proposal");
	}

	@Test
	public void publicMappingsEntryPointFailsSafeWithoutOpenmrsContext() {
		// Executes the real public 4-arg entry point (the one production calls): with no OpenMRS
		// context the feature GP reads fail-safe to disabled, so it must return empty and never
		// throw — the same never-break-the-answer-path contract as the 3-arg entry.
		List<SafetyWarning> warnings = validator().validate(
				"Ibuprofen would be a reasonable choice.", asked("What can we give for pain?").screeningHerOrders(),
				(org.openmrs.Patient) null, Collections.<ChartRecord> emptyList());

		assertTrue(warnings.isEmpty(), "no OpenMRS context -> feature reads disabled -> empty, no throw");
	}

	@Test
	public void withoutMappingsEveryAnswerMentionIsValidated() {
		// The mappings-less overloads keep the pre-scoping behavior: with no RECORDS to attribute an
		// echo to, every answer-named drug is validated (conservative direction). The reason is the
		// absent chart and not the absent citation — since issue #360 those are no longer the same
		// thing — DrugSafetyValidatorEchoScopingChartTest.uncitedRecitationOfAnInjectedRecordIsNotValidatedAsAProposal pins the
		// uncited-but-attributable half.
		List<SafetyWarning> warnings = validator().validate(
				"The patient has a recorded allergy to Aspirin [230].", asked("Is it safe to give her panadol?"),
				simvastatinWithAspirinAllergyCtx(), Collections.<ChartRecord> emptyList());

		assertFalse(warnings.isEmpty(),
				"no mappings -> no echo attribution possible -> answer mentions stay validated");
	}
}
