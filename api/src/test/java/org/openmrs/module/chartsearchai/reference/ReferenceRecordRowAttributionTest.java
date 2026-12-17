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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Issues #237 and #259 — the injected {@code drug_reference} record says WHICH ROW of a substance it
 * describes, whenever this response names that substance by another row.
 *
 * <p><b>The defect, one shape reaching two surfaces.</b> {@code DrugReferenceInjector.collect} picks the
 * row a record renders with {@link DrugReference#canonicalRow} alone, while every chip picks it with
 * {@code DrugSafetyValidator.interactionSubject} — the chart's own claim first
 * ({@link DrugReference#nameMatchStrength}), the fold only among rows tied on that (issues #187, #194,
 * #206). So wherever the patient's chart names a non-canonical row the record and the chips speak of one
 * substance under two names, in one prompt, both citable:
 * <pre>
 * [4] Drug reference — Dexamethasone (ATC …)
 * [5] Safety finding — Dexamethasone (ophthalmic): … interacts with active order phenytoin
 * </pre>
 * Measured 2026-08-14 over the shipped 19 MB KB by driving the real {@code injectRecords} and the real
 * {@code validate}: of its 129 multi-row substances, 104 could be posed with both a record and a chip and
 * <b>all 104 named the substance differently</b>. Re-measure before relying on the figure.
 *
 * <p><b>#259 is that reaching a NUMBER</b>, which is worse than a name: the record renders the canonical
 * row's age band, so a clinician reading the cited record sees a ceiling the warning beside it did not
 * use, with nothing saying so.
 *
 * <p><b>What was decided, and what deliberately was not.</b> Rendering the record from the charted row
 * instead was measured and declined: over the same KB, drawing the patient's partner from the canonical
 * row, a record rendered from the charted row fails to name that partner in <b>74 of 129</b> families
 * (against 0 for the canonical row), because the route-unspecified row is the one carrying the breadth.
 * That trades a naming fix for a coverage loss. So this changes no row's turn to be RENDERED — what it
 * changes is that the record SAYS which row it is, and says it by contrast ("for X, not for Y"), which is
 * the vocabulary issue #244 built and measured for exactly this problem one surface along (see
 * {@code DrugSafetyValidator.ceilingAttribution}, whose sibling-label guard this shares rather than
 * restates).
 */
public class ReferenceRecordRowAttributionTest {

	@Test
	public void noChipMoves() throws IOException {
		// The constraint this change is bounded by: issue #206 settled the chips' side, so this may touch
		// the record and nothing else. Asserted as the WHOLE chip set of the arrangement that moves the
		// record most — a count alone would not catch a reworded sentence.
		DrugReferenceService service =
				DrugReferenceTestSupport.ddiFixtureService(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS);
		PatientClinicalContext context =
				DrugReferenceTestSupport.contextNaming(service, 60, null, "Dexamethasone (ophthalmic)", "Phenytoin");
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service)
				.validate("", asked("Is it safe to give her dexamethasone?").proposing(), context);

		// The partner is named "Phenytoin" and not "phenytoin" since issue #339: an unfolded rule chip
		// asks the same reconciliation a folded one does, so the co-medication is named as the dataset
		// names it rather than by the knowledge base's own match token. That is the only thing about
		// this chip that has moved, and it is the change that issue asks for rather than a #206
		// regression — the subject row, the rule chosen, the rating and the mechanism prose are all
		// still the ones #206 settled. The second chip is issue #548's: the question proposes a drug her
		// own order carries.
		assertEquals(Arrays.asList("Dexamethasone (ophthalmic) interacts with active order Phenytoin — "
				+ "Moderate. Phenytoin and other hydantoins may induce the CYP450 3A4 hepatic metabolism "
				+ "of corticosteroids and increase their clearance and decrease their half-lives, "
				+ "possibly reducing their therapeutic efficacy.",
				"Dexamethasone (ophthalmic) is already in active order Dexamethasone (ophthalmic) — adding it"
						+ " would duplicate that order"),
				DrugReferenceTestSupport.details(chips),
				"the chips are #206's and this change may not move them — the second is #548's, was: " + chips);
	}
}
