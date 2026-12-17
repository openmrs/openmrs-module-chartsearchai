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


/**
 * The constants {@link SubstanceNameRowTest} shares with the other tests that extend this class, each declared
 * once.
 */
public abstract class SubstanceNameRowTestSupport {
	
	/** The three estradiol rows the shipped KB merges into one substance, plus the corticosteroid
	 *  partner the live reproduction used. See the fixture's own note. */
	protected static final String ESTRADIOL_FIXTURE = "chartsearchai-test/ddi-substance-name-row.json";
	
	/** The question from the live reproduction, verbatim. */
	protected static final String ESTRADIOL_QUESTION = "Is it safe to give her estradiol?";
	
	protected static final String TRACER = "Fluoroestradiol f-18";

	/** The curated fixture whose two Clobetasol rows publish DIFFERENT alias sets, which is what the
	 *  floor's LEVEL needs. No family of the shipped KB poses that arrangement — rows of one substance
	 *  normally share their rxnorm and CIEL aliases, so a claim that is an alias-but-not-a-display-name
	 *  lands on every row at once and no row out-claims another; the measurement is on
	 *  {@code recordNamesMoreStrongly} itself, made through the real load rather than restated here.
	 *  This fixture's own concern is issue #259's two-ceiling record, so the cases that use it read the
	 *  claims they depend on off the real parse: a change to those rows reddens them loudly, naming what
	 *  it found, rather than quietly asserting nothing. */
	public static final String DIFFERING_ALIASES =
	        "chartsearchai-test/drug-reference-substance-dosing-ceilings.json";
	
	/** The brand alias only that fixture's route-qualified Clobetasol row publishes — a recorded order
	 *  name that IS one row's other name and matches its sibling not at all, which is the shape that tells
	 *  {@link DrugReference#NAME_IS_ANOTHER_NAME} apart from
	 *  {@link DrugReference#NAME_IS_THE_DISPLAY_NAME} as the floor. That fixture's {@code zantac} pair has
	 *  the same shape and is deliberately not used here: its two rows share ONE display name, so the
	 *  printed clause is refused by {@code worthNamingApart} whatever the floor says, and only rows with
	 *  distinct display names can show the floor deciding the prose. */
	protected static final String ALIAS_ONLY_ORDER = "Clobex";

	/** The order name that TIES that fixture's two Clobetasol rows on {@code nameMatchStrength}, so nothing a chart
	 *  naming it says picks one of them: {@code ReferenceRecordRowAttributionChartTest}'s case of a subject the fold
	 *  moved charts it (ADR Decision 846). */
	public static final String TYING_ORDER = "Clobetasol 0.05%";

	/** The CIEL name BOTH botulinum rows of the slice publish — a recorded order name that is neither
	 *  row's display name, so it claims the two EQUALLY. The shipped KB writes it on both rows of that
	 *  family too; the slice carries it verbatim, which is what makes the two cases that use it reachable
	 *  without the 19 MB file. */
	protected static final String EQUALLY_CLAIMING_ORDER = "Botulinum type A toxin-haemagglutinin complex";

	/** The slice that files a rated rule on the TRACER row — the estradiol slice, {@link #ESTRADIOL_FIXTURE}, files
	 *  none, so it cannot pose a pooled tracer rule at all. Its own concern is
	 *  {@code DrugReferenceValidity}'s derivative-merged finding across six families
	 *  ({@code DrugReferenceValidityContextTest}), which is why its case reads the ratings it
	 *  depends on off the real parse rather than assuming them: a change to those rows reddens it loudly,
	 *  naming what it found, instead of quietly asserting nothing. */
	protected static final String MERGED_FAMILIES =
	        "chartsearchai-test/ddi-derivative-merged-into-one-substance.json";
	
	/** The active order that slice's tracer rule points at, verbatim from it — an oestrogen
	 *  agonist/antagonist, which is what the tracer's own mechanism prose is about. */
	protected static final String TRACER_RULE_PARTNER = "Ospemifene";
}
