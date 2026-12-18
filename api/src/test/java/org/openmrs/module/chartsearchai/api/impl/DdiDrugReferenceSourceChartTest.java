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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DdiDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.DdiDrugReferenceSourceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the source {@code DdiDrugReferenceSourceTest} describes: what its interaction notes
 * become in the records the injector writes.
 *
 * <p>Exercises the real {@link DdiDrugReferenceSource} and its behaviour through the real injector
 * and validator (via {@link DrugReferenceChartTestSupport} and
 * {@link DrugReferenceTestSupport}).
 *
 * <p>The tests that need a slice the knowledge base does not contain, or a bounded one whose partner
 * lists they can state, feed the real {@link DdiDrugReferenceSource#parse} a fixture instead (through
 * the shared {@link DrugReferenceTestSupport#ddiFixtureEntries}, or
 * {@link DrugReferenceTestSupport#ddinterEntries()} for the excerpt); the pipeline exercised is the
 * same, only the dataset is narrowed.
 *
 * <p>Its reading cases each run a test of {@code DdiDrugReferenceSourceTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DdiDrugReferenceSourceChartTest extends DdiDrugReferenceSourceTestSupport {

	/** The injected drug-reference record's mapping — the carrier of the citation metadata that is
	 *  deliberately absent from the record text (issue #117). */
	private RecordMapping injectedReference(PatientChart chart) {
		return DrugReferenceChartTestSupport.injectedReference(chart);
	}

	@Test
	public void renderCapBoundsBroadInteractionSets() {
		// A broad interaction set (Warfarin, many partners) must not write every full note into
		// the injected record — that overruns the LLM context window. The render caps what it
		// renders and reports the remainder as a count on the mapping, NOT as a summary sentence in
		// the record (issue #117); the validator still sees every interaction (DdiDrugReferenceSourceTest tests that).
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(DrugReferenceTestSupport.ddinterService());
		PatientChart result = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null), "is warfarin safe to add?");
		String text = result.getText();
		assertTrue(text.contains("Drug reference — Warfarin"), "the Warfarin reference should be injected");
		// The remainder is reported on the record's mapping, not appended to the record text: as a
		// text tail the model recited it into clinician-facing answers (issue #117). Same fact, new
		// carrier — and it is still a precondition for the length assertion below meaning anything.
		assertTrue(injectedReference(result).getWithheldInteractions() > 0,
				"a broad interaction set must be capped, with the remainder reported as withheld");
		int start = text.indexOf("Drug reference — Warfarin");
		int end = text.indexOf('\n', start);
		String line = end > start ? text.substring(start, end) : text.substring(start);
		assertTrue(line.length() < 3000,
				"the capped record must be far smaller than the uncapped full set; was " + line.length());
	}

	@Test
	public void injectedReferenceTextIsFreeOfTheResidualFieldMarker() throws Exception {
		// The other leak path named in the issue: the note is also the grounding text the model
		// cites, so the marker reached the prompt as well. One fix at the parse boundary covers
		// every consumer, because the mechanism text has a single point of consumption; this pins
		// the reference record, and the test below pins the other prompt renderer.
		DrugReferenceInjector injector = DrugReferenceChartTestSupport
				.injector(DrugReferenceTestSupport.serviceWith(markerFixtureEntries()));

		PatientChart result = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron"), null, null, null),
				"Can I start dolutegravir?");

		String text = result.getText();
		assertTrue(text.contains("Drug reference — Dolutegravir"), "the Dolutegravir reference should be injected");
		assertFalse(text.contains("INTERVAL"),
				"no field marker may reach the grounding text the model cites, was: " + text);
		assertTrue(text.contains(DOLUTEGRAVIR_MECHANISM),
				"the mechanism text must survive in the injected record, was: " + text);
	}

	@Test
	public void injectedSafetyFindingIsFreeOfTheResidualFieldMarker() throws Exception {
		// The prompt carries the note through TWO renderers, not one: the reference record asserted
		// above (DrugReferenceInjector.render) and the pre-answer safety finding (#110,
		// DrugReferenceInjector.renderFinding), which reuses the chip detail verbatim and which the
		// model is steered to report before anything else. The finding record only exists when the
		// validator is wired, so the reference-record test above — which wires none — never sees this
		// line: on 13690b1 it read "Safety finding — Dolutegravir: Dolutegravir interacts with active
		// order iron — Major. INTERVAL: Coadministration ...", the marker in the highest-signal line
		// of the prompt.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(markerFixtureEntries());
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		PatientChart result = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron"), null, null, null),
				"Can I start dolutegravir?");

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(result);

		assertEquals(1, findings.size(),
				"the fixture pair must yield exactly one citable safety finding, was: " + result.getText());
		// The strength clause every injected finding now states (#283) is taken from the production
		// constant rather than spelled out: this assertion guards the field marker and the sentence
		// shape, and its wording is pinned by literal in SafetyFindingSeverityStrengthChartTest, which is
		// where a reword should fail. Spelling it out here would make one property fail in two files.
		assertEquals("Safety finding — Dolutegravir: Dolutegravir interacts with active order Iron — Major. "
				+ DOLUTEGRAVIR_MECHANISM + DrugReferenceInjector.STRENGTH_WITHHOLD,
				findings.get(0).getText(),
				"the finding line the model reads first must read as a sentence, with no field marker");
		assertFalse(result.getText().contains("INTERVAL"),
				"no field marker may reach the prompt through either renderer, was: " + result.getText());
	}

	/**
	 * The reading case of
	 * {@code DdiDrugReferenceSourceTest.oneActiveOrderMatchingSeveralRouteVariantsRaisesOneChipAtTheHighestSeverity}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneActiveOrderMatchingSeveralRouteVariantsRaisesOneChipAtTheHighestSeverity() throws Exception {
		routeVariantValidator().validate(
				"Voxelotor could be started.", KeptRequests.keep(reading("Is it safe to give voxelotor?")),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Dexamethasone 4mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DdiDrugReferenceSourceTest.partnersWhoseNotesAreIdenticalAreOneChipThatNamesEachOfThem}
	 * (ADR Decision 844).
	 */
	@Test
	public void partnersWhoseNotesAreIdenticalAreOneChipThatNamesEachOfThem() throws Exception {
		routeVariantValidator().validate(
				"Voxelotor could be started.", KeptRequests.keep(reading("Is it safe to give voxelotor?")),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Dexamethasone 4mg", "Phenytoin 100mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DdiDrugReferenceSourceTest.strongestSeverityWinsEvenWhenItIsNeitherTheFirstRowNorTheLongestNote}
	 * (ADR Decision 844).
	 */
	@Test
	public void strongestSeverityWinsEvenWhenItIsNeitherTheFirstRowNorTheLongestNote() throws Exception {
		routeVariantValidator().validate(
				"Lapatinib could be started.", KeptRequests.keep(reading("Is it safe to give lapatinib?")),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Sirolimus 2mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DdiDrugReferenceSourceTest.theMostSevereChipLeadsEvenWhereItsGroupsWinnerWasDecidedLast}
	 * (ADR Decision 844).
	 */
	@Test
	public void theMostSevereChipLeadsEvenWhereItsGroupsWinnerWasDecidedLast() throws Exception {
		routeVariantValidator().validate(
				"Dolutegravir could be started.", KeptRequests.keep(reading("Is it safe to start dolutegravir?")),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Iron 65mg", "Dexamethasone 4mg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DdiDrugReferenceSourceTest.replacingAGroupsWinnerLeavesATiedPartnerBehindIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void replacingAGroupsWinnerLeavesATiedPartnerBehindIt() throws Exception {
		routeVariantValidator().validate(
				"Sirolimus could be started.", KeptRequests.keep(reading("Is it safe to start sirolimus?")),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport
						.set("Lapatinib 250mg", "Phenytoin 100mg", "Voxelotor 500mg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
