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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Issue #357 — a partner the patient is ACTUALLY ON, whose row the severity floor filtered, was
 * ordered with the drugs she has never taken and so was rendered behind them, or not at all.
 *
 * <p><b>What was reproduced.</b> Live on the 3.7.1 standalone over the bundled knowledge base
 * (2026-09-01, {@code main} @ {@code 9aca5790}, run twice identical), a patient on Lamivudine,
 * Nevirapine and Stavudine asked what the drug reference says about Metformin interactions got a
 * record naming {@code ketotifen} and {@code labetalol} — {@code Unknown}-rated rows with no
 * mechanism text, about drugs she is not on — while Metformin's rows against her own three drugs,
 * which are the same {@code Unknown}/no-text shape, were not rendered at all. "The render stopped
 * two positions short of Lamivudine in the entry's own partner order."
 *
 * <p><b>What the module now does.</b> {@code orderedInteractionNotes} ranks on relevance and rating
 * as two questions rather than one: the promoted segment is unchanged (the chart names the partner
 * AND the floor admits the rule), then the rules the chart names that the floor filtered, then the
 * dataset tail. Nothing about promotion, the segment-1 budget override, or any chip moves — the
 * ticket's own control is that no {@code Unknown} row may become a chip with a rating the source
 * does not give it.
 *
 * <p>Every case runs the REAL production path: the pinned 16-drug DDInter excerpt parsed by the real
 * {@link DdiDrugReferenceSource}, the real {@code validate}, GP reads on their no-context
 * defaults (severity floor {@code minor}).
 */
public class InjectedInteractionRelevanceOrderTest extends InjectedInteractionRelevanceOrderTestSupport {

	/** The excerpt rates Metformin x Warfarin {@code Moderate}, so it is promoted. */
	private static final String ABOVE_FLOOR_PARTNER = "warfarin";

	@Test
	public void theFloorFilteredRuleStillRaisesNoChip() {
		// The control the ticket says must not be got wrong: "the module must NOT invent a rating or
		// a mechanism for a row the source rates and describes as nothing". Ordering the record is a
		// statement about which of the KB's own sentences reach the prompt; it is not a promotion,
		// and the chip path is untouched.
		List<SafetyWarning> warnings = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterService())
				.validate("Metformin may be given.", asked(METFORMIN_QUESTION).proposing(),
						DrugReferenceTestSupport.ctx(60, null,
								DrugReferenceTestSupport.set("Fluconazole"), null, null, null));

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "metformin"),
				"a sub-floor rule must raise no chip, exactly as before: " + warnings);
	}
}
