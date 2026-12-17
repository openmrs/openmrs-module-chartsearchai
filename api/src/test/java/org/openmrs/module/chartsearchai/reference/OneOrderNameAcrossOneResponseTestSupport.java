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

import java.util.ArrayList;
import java.util.List;

/**
 * The constants and helper {@link OneOrderNameAcrossOneResponseTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class OneOrderNameAcrossOneResponseTestSupport {

	/** A verbatim shipped-KB slice in which ONE combination prescription's TWO constituents each carry
	 *  a rule against one subject, rated alike and carrying the same class-level mechanism sentence —
	 *  see the fixture's own note. */
	protected static final String TWO_RULES_ONE_NOTE_FIXTURE =
			"chartsearchai-test/ddi-combination-two-rules-one-note.json";

	/** That slice's prescription: the marketed fixed-dose product, and the combination ATC code a
	 *  dictionary maps it to, which the data covers no entry for. */
	protected static final String TWO_CONSTITUENT_DISPLAY = "Emtricitabine / Tenofovir disoproxil";

	/**
	 * The chart review round 12's finding was measured on: ONE order for the marketed fixed-dose
	 * product, mapped to the combination ATC code alone — which the data covers no entry for, so the
	 * co-medication ladder reaches it on the ORDER rung and names it by its own display. Its match
	 * tokens are the display lowercased, which is what {@code PatientClinicalContextBuilder} writes for
	 * an order whose drug concept publishes one name.
	 */
	protected static PatientClinicalContext truvadaChart() {
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J05AR03");
		return DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(TWO_CONSTITUENT_DISPLAY), codes, null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-truvada",
				TWO_CONSTITUENT_DISPLAY,
				DrugReferenceTestSupport.set(TWO_CONSTITUENT_DISPLAY.toLowerCase(java.util.Locale.ROOT)),
				codes)));
	}

	/** The two partners the cases put a patient on: one whose pair with ibuprofen also shares the
	 *  curated NSAID group (so its chip folds) and one whose pair does not (so its chip does not). */
	protected static final String ASPIRIN_ORDER = "Acetylsalicylic acid";

	protected static final String WARFARIN_ORDER = "Warfarin";

	protected static final String IBUPROFEN_QUESTION = "Can I give her ibuprofen?";

	protected static final String COMBINATION_ORDER_FIXTURE =
			"chartsearchai-test/drug-reference-combination-order-two-rules.json";

	/** As above, with the rule moved onto the {@code Isoniazid} entry, so the prescription that would
	 *  supply the partner's name also names the chip's own SUBJECT — see the fixture's note. */
	protected static final String SELF_NAMED_COMBINATION_FIXTURE =
			"chartsearchai-test/drug-reference-combination-order-self-named.json";

	/** As {@code OneOrderNameAcrossOneResponseTest.FOLDED_COMBINATION_FIXTURE}, with a SECOND drug
	 *  in the partner's ATC subgroup that carries no rule, so the same
	 *  response raises a FOLDED chip and a class-ONLY chip about ONE co-medication — see the fixture's
	 *  note. */
	protected static final String CLASS_ONLY_COMBINATION_FIXTURE =
			"chartsearchai-test/drug-reference-combination-order-class-only.json";

	/** The fixture's combination display, which names the partner AND a second drug the question puts
	 *  in play. */
	protected static final String FOLDED_COMBINATION_DISPLAY = "Paracetamol / Rifapentine";

	/** As {@link #SELF_NAMED_COMBINATION_FIXTURE}, with a THIRD drug that rules on the same half, so ONE
	 *  response raises two rule chips
	 *  about ONE co-medication from two different subjects — see the fixture's note. */
	protected static final String TWO_SUBJECTS_COMBINATION_FIXTURE =
			"chartsearchai-test/drug-reference-combination-order-two-subjects.json";

	/** A verbatim shipped-KB slice in which ONE prescription resolves to TWO active-order reference
	 *  entries, only one of which the co-medication ladder keys a partner on — see the fixture's own
	 *  note. */
	protected static final String ONE_ORDER_TWO_ORDER_ENTRIES_FIXTURE =
			"chartsearchai-test/ddi-one-order-two-order-entries.json";

	/** ADR Decision 39's own live example, verbatim. */
	protected static final String COMBINATION_DISPLAY = "Isoniazid / Rifapentine";

	/** A fixed-dose combination the SHIPPED knowledge base rules on from both sides, and the codes a
	 *  dictionary maps it to: the combination's own {@code C09BA03} which that data does not cover,
	 *  and the covered {@code C03AA03} its diuretic half is filed under. */
	protected static final String COMBINATION_ORDER_ON_SHIPPED_KB = "Lisinopril / Hydrochlorothiazide";

	protected static DrugReferenceService service() {
		return DrugReferenceTestSupport.ddinterServiceWithGroups();
	}

	/**
	 * A chart carrying one active order per name, each with the ATC codes its own reference entry
	 * publishes and the chart-wide code set the dictionary would have contributed — the shape
	 * {@code PatientClinicalContextBuilder} produces for a MAPPED concept, which is what
	 * {@code orderPartners}' code walk reads.
	 */
	protected static PatientClinicalContext chart(DrugReferenceService service, String... orders) {
		java.util.List<PatientClinicalContext.ActiveDrugOrder> active =
				new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		java.util.Set<String> codes = new java.util.LinkedHashSet<String>();
		java.util.Set<String> names = new java.util.LinkedHashSet<String>();
		for (String order : orders) {
			PatientClinicalContext.ActiveDrugOrder one =
					DrugReferenceTestSupport.activeOrderFor(service, order);
			active.add(one);
			codes.addAll(one.getAtcCodes());
			names.add(order);
		}
		return service.withReferenceNames(
			DrugReferenceTestSupport.ctx(60, null, names, codes, null, null, active));
	}
}
