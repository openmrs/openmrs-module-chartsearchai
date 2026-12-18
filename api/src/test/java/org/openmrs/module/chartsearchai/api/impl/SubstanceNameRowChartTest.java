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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SubstanceNameRowTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's cases of the defect {@code SubstanceNameRowTest} describes: which row the drug-reference record
 * injected into the prompt names, and whether it says which row it is.
 *
 * <p>A case asserting particular chip or record TEXT reads a slice, so a refresh that leaves one family
 * alone cannot rewrite what it expects. Every scenario runs a real production entry point with real
 * question strings and GP reads on their no-context defaults.
 *
 * <p>Its reading cases each run a test of {@code SubstanceNameRowTest} as that test runs, and assert what the reader
 * answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class SubstanceNameRowChartTest extends SubstanceNameRowTestSupport {

	@Test
	public void theInjectedRecordNamesThatRowToo() throws Exception {
		// The same row, on the surface the model actually cites — asserted on the RENDERED record text
		// through the real injectRecords, not on canonicalRow as a proxy for it. A fix that moved only the
		// chip would leave the prompt carrying the tracer's title beside a chip naming Estradiol, and only
		// reading the record can see that.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(ESTRADIOL_FIXTURE);
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set("Dexamethasone Injection vial 8mg"), null, null, null);
		
		List<DrugReference> group = service.findImpliedByQuery(ESTRADIOL_QUESTION);
		assertEquals(3, group.size(), "precondition: the whole family must be in play, was: " + group);
		
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
		        .injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, ESTRADIOL_QUESTION);
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Estradiol");
		
		assertNotNull(record, "a drug-reference record naming Estradiol must be injected, was: "
		        + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertNull(DrugReferenceChartTestSupport.referenceTextNaming(chart, TRACER),
		    "and none naming the tracer, was: " + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertEquals("Estradiol", DrugSafetyValidator.interactionSubject(group, context).getName(),
		    "and the row the chips name the substance by must be that same row, was: " + group);
	}
	
	@Test
	public void theRecordStillSaysWhichRowItIsWhereTheFoldNowAgreesWithTheChart() throws Exception {
		// The regression this rung would have caused on a surface two removes away, found by driving the
		// real injectRecords rather than by reading the fold. DrugReferenceInjector.rowAttribution prints
		// "Published by this dataset for X, not for Y — the row this patient's record names" so the model
		// can tell a record's row from the row every chip beside it names. Its gate used to infer "the
		// chart chose the subject" by comparing interactionSubject's row against canonicalRow's — a proxy
		// that held only while the fold could NOT reach the row the chart names. This rung makes it reach
		// exactly that row, so the proxy read the agreement as "the chart chose nothing" and the clause
		// vanished from the one arrangement that needs it: the question resolves only the non-elected row,
		// so the record renders Daxibotulinumtoxina while every chip names Botulinum toxin type A.
		//
		// Measured before the fix, on the shipped KB: the clause was printed with the rung disabled and
		// absent with it enabled — a strict regression, with the whole suite green on both sides.
		// On the slice and not the shipped KB, per shippedEntries()' own rule: this asserts record
		// TEXT, so a refresh touching that family must not be able to rewrite what it expects. The slice
		// carries the same two rows in the same order, and Botulinum Toxin Type B is its rated partner.
		DrugReferenceService service = DrugReferenceTestSupport
		        .ddiFixtureService(DrugReferenceTestSupport.DDI_SUBSTANCE_IDENTITY);
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set("Botulinum toxin type A", "Botulinum Toxin Type B"), null, null,
		    null);
		String question = "Is it safe to give her daxibotulinumtoxina?";
		
		List<DrugReference> asked = service.findImpliedByQuery(question);
		assertEquals(Arrays.asList("Daxibotulinumtoxina"), DrugReferenceTestSupport.names(asked),
		    "precondition: the question must resolve ONLY the row the fold no longer elects, or the "
		            + "record and the chip would name the same row and there would be nothing to say");
		
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
		        .injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Daxibotulinumtoxina");
		
		assertNotNull(record, "precondition: the record must be rendered from the row the question named, "
		        + "was: " + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertTrue(record.contains(DrugReferenceChartTestSupport.ROW_ATTRIBUTION_LEAD),
		    "a record whose row the chart claims less strongly than a sibling must say so, was: " + record);
		assertTrue(record.contains("not for Botulinum toxin type A"),
		    "and must name the row the chart does claim, was: " + record);
	}
	
	@Test
	public void theRecordSaysWhichRowItIsWhereTheChartNamesThatRowByAnAlias() throws Exception {
		// What the level costs when it is wrong, on the surface that prints — the same arrangement driven
		// through the real injectRecords. The question resolves both rows, so the record is rendered from
		// the fold's row while the chart names its sibling by an alias: raise the floor and this record
		// falls silent about which row it is, with the chips beside it still naming the other one, which is
		// exactly the divergence issue #237's clause exists to reconcile.
		DrugReferenceService service = DrugReferenceTestSupport
		        .serviceWith(DrugReferenceTestSupport.fixtureEntries(DIFFERING_ALIASES));
		String question = "Is it safe to give her clobetasol?";
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, 60.0,
		    DrugReferenceTestSupport.set(ALIAS_ONLY_ORDER), null, null, null);
		
		assertEquals(Arrays.asList("Clobetasol", "Clobetasol (topical)"),
		    DrugReferenceTestSupport.names(service.findImpliedByQuery(question)),
		    "precondition: the question must resolve BOTH rows, or the fold and the chart name one row "
		            + "and there is nothing to reconcile");
		assertSame(DrugReferenceTestSupport.row(service.getAll(), "Clobetasol (topical)"),
		    DrugSafetyValidator.interactionSubject(service.findImpliedByQuery(question), context),
		    "precondition: and the chart's alias must move the subject onto the row the record does NOT "
		            + "render, which is the claim the floor's level admits");
		
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
		        .injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Clobetasol");
		
		assertNotNull(record, "precondition: the record must be rendered from the fold's row, was: "
		        + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertTrue(record.contains(DrugReferenceChartTestSupport.ROW_ATTRIBUTION_LEAD
		        + " Clobetasol, not for Clobetasol (topical) — the row this patient's record names"),
		    "a record whose sibling the chart names by an alias must say so, was: " + record);
	}

	@Test
	public void theRecordHasNothingToAttributeWhereTheChartNamesTheRowItRenders() throws Exception {
		// A consequence of the rename, on the surface that says WHICH row a record is: since the fold now
		// elects the row a chart naming the bare substance also names, the record renders the very row
		// every chip names and DrugReferenceInjector.rowAttribution has nothing to contrast — where before
		// the fold answered the tracer, the two disagreed and the record carried an attribution clause for
		// a divergence that was itself the defect. The sibling case is the control: a chart naming the
		// route-qualified row still moves the subject off the rendered row, so the clause is not simply
		// gone.
		//
		// The silence is READ OFF THE RECORD and not inferred from the fold agreeing with the chart, which
		// is the inference this clause stopped resting on: since issue #250 it is decided by
		// recordNamesMoreStrongly(subject, rendered), so "the fold agrees with the chart" no longer
		// implies it, and re-deriving the retired proxy in a test comment is the step that produced the
		// regression this change had to fix. What holds here is narrower and is exactly what the
		// assertions state: subject and rendered are the SAME row, so there is nothing to contrast.
		//
		// Two independent refusals keep that out of the prose and either is enough, so the printed
		// assertion reddens only when BOTH are broken. Measured: bypassing the gate (chartAnchoredSubject
		// returning its subject unconditionally) leaves this green, because worthNamingApart will not
		// print "for X, not for X"; mutating worthNamingApart alone leaves it green, because the gate
		// refuses a row against itself anyway — its `row == than` fast path, and behind that the strict
		// comparison, which is why that fast path's own comment says no mutation of IT changes an answer;
		// do both and the record reads "Published by this dataset for Estradiol, not for Estradiol" and
		// this reddens. So what this case cannot see is the gate's floor, its LEVEL or its strictness:
		// those are SubstanceNameRowTest.aRowTheChartMerelyCONTAINSIsNotARowTheChartNames,
		// SubstanceNameRowTest.aRowTheChartNamesByAnAliasIsARowTheChartNames and the strictness pair, SubstanceNameRowTest.aRowTheChartClaimsNoMoreStronglyThanItsSiblingIsNotARowTheChartPreferred and the case below.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(ESTRADIOL_FIXTURE);
		List<DrugReference> group = service.findImpliedByQuery(ESTRADIOL_QUESTION);
		
		PatientClinicalContext onTheSubstance = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set("Estradiol", "Dexamethasone Injection vial 8mg"), null, null,
		    null);
		assertSame(DrugReference.canonicalRow(group),
		    DrugSafetyValidator.interactionSubject(group, onTheSubstance),
		    "a chart naming the bare substance must now agree with the fold, so the row the record renders "
		            + "IS the row the chips name");
		
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
		        .injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), onTheSubstance,
		            ESTRADIOL_QUESTION);
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Estradiol");
		
		assertNotNull(record, "precondition: a record must be rendered for the substance, was: "
		        + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertFalse(record.contains(DrugReferenceChartTestSupport.ROW_ATTRIBUTION_LEAD),
		    "and it must attribute its row to nobody, since it renders the row the chips name, was: "
		            + record);
		
		PatientClinicalContext onTheTopicalRow = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set("Estradiol (topical)", "Dexamethasone Injection vial 8mg"), null,
		    null, null);
		assertEquals("Estradiol (topical)",
		    DrugSafetyValidator.interactionSubject(group, onTheTopicalRow).getName(),
		    "while a chart naming a route-qualified sibling still moves the subject off it");
	}

	/** The question the case below asks, verbatim — the one that resolves ONLY the row the fold does not
	 *  elect, which is what leaves the attribution clause something it could say. */
	private static final String DAXI_QUESTION = "Is it safe to give her daxibotulinumtoxina?";

	@Test
	public void aRecordAttributesItsRowToNobodyWhereTheChartClaimsBothRowsAlike() throws Exception {
		// What SubstanceNameRowTest.aRowTheChartClaimsNoMoreStronglyThanItsSiblingIsNotARowTheChartPreferred costs when it is wrong, on the surface that prints — the same mutation driven
		// through the real injectRecords rather than asked of the gate. Separate case and not a tail on
		// that one, deliberately: folded together, the gate assertion fails first and JUnit never reaches
		// this, so a later change that keeps the gate honest while breaking the plumbing between it and the
		// prose would be masked. Each was measured to redden on `claim >=` on its own.
		DrugReferenceService service = DrugReferenceTestSupport
		        .ddiFixtureService(DrugReferenceTestSupport.DDI_SUBSTANCE_IDENTITY);
		List<DrugReference> entries = DrugReferenceTestSupport
		        .ddiFixtureEntries(DrugReferenceTestSupport.DDI_SUBSTANCE_IDENTITY);
		DrugReference daxi = DrugReferenceTestSupport.row(entries, "Daxibotulinumtoxina");
		DrugReference botoxA = DrugReferenceTestSupport.row(entries, "Botulinum toxin type A");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set(EQUALLY_CLAIMING_ORDER), null, null, null);

		assertEquals(Arrays.asList("Daxibotulinumtoxina"),
		    DrugReferenceTestSupport.names(service.findImpliedByQuery(DAXI_QUESTION)),
		    "precondition: the question must resolve ONLY the row the fold does not elect, or the record "
		            + "and the fold name the same row and the clause is silent for a second reason");
		assertSame(botoxA, DrugSafetyValidator.interactionSubject(Arrays.asList(daxi, botoxA), context),
		    "precondition: and the fold must name the substance by the OTHER row, or this record has "
		            + "nothing it could wrongly attribute and the assertion below is vacuous");

		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
		        .injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, DAXI_QUESTION);
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Daxibotulinumtoxina");

		assertNotNull(record, "precondition: the record must be rendered from the row the question named, "
		        + "was: " + DrugReferenceChartTestSupport.referenceTexts(chart));
		assertFalse(record.contains(DrugReferenceChartTestSupport.ROW_ATTRIBUTION_LEAD),
		    "and it must attribute its row to nobody, since the chart claims both rows alike, was: "
		            + record);
	}

	/**
	 * The reading case of {@code SubstanceNameRowTest.theChipNamesTheElectedRowWhereThePooledWinningRuleIsTheTracers}
	 * (ADR Decision 844).
	 */
	@Test
	public void theChipNamesTheElectedRowWhereThePooledWinningRuleIsTheTracers() throws Exception {

		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(MERGED_FAMILIES);
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
		    DrugReferenceTestSupport.set(TRACER_RULE_PARTNER), null, null, null);
		
		DrugReferenceTestSupport.validator(service)
		        .validate("", KeptRequests.keep(reading(ESTRADIOL_QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
