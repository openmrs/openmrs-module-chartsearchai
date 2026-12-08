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

import java.util.List;
import java.util.Set;

/**
 * What one drug-safety check is asked about one patient: which drugs, whether they are proposed for her
 * or named as hers, and what the response the check annotates is about (ADR Decision 826).
 *
 * <p><b>The check reads its request through this and never reads a question.</b> A clinician's question
 * is one way to make a request, and a caller that reads one hands the check a {@link Maker} that makes it.
 * A caller with no question, the O3 order basket first, has to be able to make one from what it holds.
 * So each method states what the CHECK does with its answer, and none says how a question is read to get
 * it.
 *
 * <p><b>A request is made for one pass</b>, after the pass has resolved her active orders to the
 * reference data, because its answers may depend on that resolution: a question's drugs are resolved
 * against her orders, and what it asks of them is read against her context. An implementation may
 * compute an answer when the check first asks for it. The check asks each one only where it needs it,
 * so a pass that never reaches an arm never computes that arm's reading.
 */
public interface SafetyCheckRequest {

	/**
	 * The drugs the request names, one reference entry each, in the order it names them. The check
	 * screens each one for her. Never null; empty where the request names no drug.
	 */
	Set<DrugReference> namedDrugs();

	/**
	 * The other substances that every one of her started orders carrying the one named drug also
	 * carries, screened beside it: her "lopinavir" is her lopinavir/ritonavir order (ADR Decisions 292,
	 * 652). Never null; empty where the request does not ask about its one drug as one she takes.
	 */
	List<DrugReference> companionsOfTheNamedDrug();

	/**
	 * Whether the request proposes giving her every drug it names, rather than naming any of them as one
	 * she is on. With {@link #namedDrugsListedAsHers()} it decides which named drugs the check treats as
	 * proposed (issues #469, #472, #548, #553).
	 */
	boolean proposesTheNamedDrugs();

	/**
	 * The named drugs the request lists as hers before the one it proposes: "She is on X and Y; can I
	 * give Z?" lists X and Y (issue #513). Every other named drug is then the one proposed. Never null.
	 */
	List<DrugReference> namedDrugsListedAsHers();

	/**
	 * The substances of the one combination product the request asks to be screened against her
	 * medications, where it does not name that product as hers. Where some but not all of them are hers,
	 * the check reads the request as proposing its named drugs (ADR Decision 421). Null where the request
	 * asks this of no product.
	 */
	Set<Object> combinationProductAskedOf();

	/**
	 * Whether the request asks only whether she is allergic to one thing it names (ADR Decisions 386,
	 * 436). A drug the response names is then an allergy of hers it reports, never one proposed, and
	 * neither the response nor its cited records widen what the request is about.
	 */
	boolean asksWhetherAllergicToOneThing();

	/**
	 * The request's own words, lowercased. One of her orders, or a record a contraindication rule fired
	 * on, is what the request is about where these words name it. Null where the request has no words.
	 */
	String subjectText();

	/** Whether the request is about her medications as a whole, so each of her active orders is what
	 *  it is about (ADR Decisions 293, 374, 417). */
	boolean coversHerActiveOrders();

	/** Whether the request is about her allergy records as a whole (ADR Decision 386). */
	boolean coversHerAllergyRecords();

	/** Whether the request is about her condition records as a whole. */
	boolean coversHerConditionRecords();

	/**
	 * Whether to screen her active orders against each other (issue #113; ADR Decisions 265, 273, 382,
	 * 416, 631, 637). <b>Never true where {@link #namedDrugs()} is non-empty</b>: the check relies on
	 * that screen and the screen of the named drugs' pairs never both running, which is why the two share
	 * one cap and no pair can be reported by one and withheld by the other (issue #131).
	 */
	boolean screensHerOrdersAgainstEachOther();

	/**
	 * Whether that screen is asked of one group of her medications. The check then applies no cap to the
	 * screen's chips (ADR Decision 639).
	 */
	boolean asksOfAGroupOfHers();

	/**
	 * Whether the request asks only about her interactions. A contraindication of one of her
	 * medications is then drawn apart as a finding about another of her medications (ADR Decision 190).
	 * Read only where it names no drug.
	 */
	boolean asksOnlyAboutHerInteractions();

	/**
	 * Whether the request asks whether its named drugs may be given together. A finding relating one of
	 * them she already takes to her other medications is then drawn apart (ADR Decision 196). Read only
	 * where it names two or more.
	 */
	boolean asksWhetherToGiveTheNamedDrugsTogether();

	/**
	 * What a caller hands the check: it makes the request for one pass, once that pass has resolved her
	 * active orders to the reference data and given her context their names, since what is asked may
	 * depend on both (ADR Decision 837). The check makes no request of its own and refuses a null maker;
	 * a caller asking nothing hands it {@link #NOTHING_ASKED}.
	 *
	 * <p><b>Every drug a request names is one of {@code references}' own entries</b>, resolved through it: the check
	 * holds drugs by identity, so an entry resolved against other reference data would be screened as a second drug
	 * beside the check's own, and would relate to it as one.
	 */
	interface Maker {

		/**
		 * @param references the reference data the pass reads
		 * @param orderEntries her active orders resolved to their reference entries, the pass's own
		 * @param context her context with those entries' reference names, the pass's own
		 * @return the request the pass is asked, never null: a null one fails the pass, which a public entry point
		 *         then reports as it reports an error of the check's, {@code validateWithStatus} as
		 *         {@code execution_failed} and the others as no warnings
		 */
		SafetyCheckRequest make(DrugReferenceService references, List<DrugReference> orderEntries,
				PatientClinicalContext context);
	}

	/**
	 * The maker of a caller that asks the check nothing: it names no drug and covers none of her records,
	 * and asks no screen of her orders against each other. The check then screens what the response names,
	 * and her chart under the scope its caller gives, as it does for her standing chart alerts.
	 */
	Maker NOTHING_ASKED = (references, orderEntries, context) -> NothingAskedRequest.INSTANCE;
}
