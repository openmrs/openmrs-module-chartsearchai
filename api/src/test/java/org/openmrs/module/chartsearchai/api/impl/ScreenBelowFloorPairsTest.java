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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceLoad;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * A screen of her orders states the pairs of them the data relates only below the severity floor, and its answer does
 * not say no interactions were found where the data lists some (ADR Decision 467). On the public demo patient
 * dd74dc61, on Lamivudine, Nevirapine and Stavudine, "Does he have any drug contraindications?" was answered "No
 * interactions were found among this patient's active medications." with {@code interactionPairs.belowFloor} null,
 * while the shipped DDInter knowledge base relates all three pairs, each rated Unknown with no mechanism on file. The
 * same answer said nothing of his conditions, which the shipped data carries no rule to check.
 */
public class ScreenBelowFloorPairsTest extends BaseModuleContextSensitiveTest {

	private static final String CONTRAINDICATIONS = "Does he have any drug contraindications?";

	private static final String INTERACTIONS = "Does he have any drug interactions?";

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
	}

	/** The shipped dataset as production loads it, so its load status is the demo's: no drug-condition rule. */
	private static DrugReferenceService loaded() {
		DrugReferenceService service = new DrugReferenceService();
		assertEquals(DrugReferenceLoad.Coverage.ABSENT,
			service.getLoadStatus().coverageOf(DrugReferenceLoad.Arm.CONDITION_RULES),
			"premise: the shipped dataset loaded, and publishes no drug-condition rule");
		return service;
	}

	@Test
	public void aScreenOfHisOrdersStatesEachPairItRelatedBelowTheFloorOnce() {
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		DrugReferenceTestSupport.validator(loaded()).validate("",
			reading(CONTRAINDICATIONS), DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Lamivudine", "Nevirapine", "Stavudine"), null, null, null),
			null, null, sink);
		PairChipExtent extent = sink.stated();

		assertNotNull(extent, "precondition: the screen stated its extent");
		assertEquals(0, extent.getFound(), "precondition: nothing clears the floor: " + extent);
		assertNotNull(extent.getBelowFloor(), "the screen measured the pairs below the floor: " + extent);
		Set<Set<String>> pairs = new HashSet<Set<String>>();
		for (PairChipExtent.BelowFloorPair pair : extent.getBelowFloor()) {
			assertEquals("Unknown", pair.getSeverity(), "was: " + extent);
			assertEquals(Boolean.FALSE, pair.mechanismOnFile(), "was: " + extent);
			pairs.add(new HashSet<String>(Arrays.asList(pair.getDrug().toLowerCase(), pair.getPartner().toLowerCase())));
		}
		assertEquals(3, extent.getBelowFloor().size(), "each unordered pair once: " + extent);
		assertEquals(new HashSet<Set<String>>(Arrays.asList(set("lamivudine", "nevirapine"), set("lamivudine", "stavudine"),
			set("nevirapine", "stavudine"))), pairs);
	}

	@Test
	public void theAnswerSaysTheDataListsHisPairsBelowTheFloorRatherThanThatNoneWereFound() {
		String answer = screen(CONTRAINDICATIONS, "Lamivudine", "Nevirapine", "Stavudine");

		assertNotNull(answer, "the module answers");
		assertFalse(answer.contains("No interactions were found"), "the data relates three pairs of his: " + answer);
		// The screen note's facts in fewer words, the record keeping its own (ADR Decision 509), under the bottom line
		// (ADR Decision 512).
		assertTrue(answer.split("\n")[1].startsWith("No interaction at or above the configured severity level was found "
				+ "among the 3 substances in this patient's active medications; the data lists 3 pairs of them with no severity or "
				+ "mechanism on file — Lamivudine with Nevirapine, Lamivudine with Stavudine and Nevirapine with Stavudine. ["),
			"was: " + answer);
	}

	/** The demo's own chart: each drug ordered three times, so each raises a duplicate-therapy finding beside the screen,
	 *  the three stated on one line (ADR Decision 493). */
	@Test
	public void theDemoPatientsThreeOrdersOfEachDrugAreAnsweredWithTheScreenAndTheDuplicates() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (int n = 1; n <= 3; n++) {
			for (String drug : new String[] { "Lamivudine", "Nevirapine", "Stavudine" }) {
				orders.add(DrugReferenceTestSupport.activeOrder("order-" + drug + "-" + n, drug, drug));
			}
		}
		String answer = DrugReferenceChartTestSupport.injectorWithSafety(loaded()).injectRecords(
			DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(70, null,
				DrugReferenceTestSupport.set("Lamivudine", "Nevirapine", "Stavudine"), null, null, null, orders),
			CONTRAINDICATIONS).getModuleAnswer();

		assertNotNull(answer, "the module answers");
		String[] lines = answer.split("\n");
		// Nothing about the data's drug-condition rules, the documentation's to state (ADR Decision 562).
		assertEquals(3, lines.length, "was: " + answer);
		// The bottom line first, the rest a client may collapse (ADR Decision 512).
		assertEquals("No rated interactions; 3 possible duplicate therapies.", lines[0], "was: " + answer);
		lines = java.util.Arrays.copyOfRange(lines, 1, lines.length);
		// Each pair named, and each of his nine orders cited once (ADR Decision 589).
		assertTrue(lines[0].matches(java.util.regex.Pattern.quote("No interaction at or above the configured severity level "
				+ "was found among the 3 substances in this patient's active medications; the data lists 3 pairs of them with no severity or "
				+ "mechanism on file — Lamivudine with Nevirapine, Lamivudine with Stavudine and Nevirapine with Stavudine.")
				+ "( \\[\\d+\\]){9}" + java.util.regex.Pattern.quote(" Drug-class relationships were not checked.")
				+ " \\[\\d+\\]"), "was: " + answer);
		assertEquals(10, org.openmrs.module.chartsearchai.ChartSearchAiUtils.citedIndexes(lines[0]).size(),
			"his nine orders and the screen note, each once: " + answer);
		// Her three drugs each in several orders, one line since ADR Decision 493, each with its orders' records (ADR
		// Decision 589).
		assertTrue(lines[1].matches(java.util.regex.Pattern.quote("Possible duplicate therapy — each in more than one of this "
				+ "patient's active orders: Lamivudine") + "( \\[\\d+\\]){3}; Nevirapine( \\[\\d+\\]){3}; Stavudine( \\[\\d+\\]){3}\\."
				+ "( \\[\\d+\\]){3}"), "was: " + answer);
		assertEquals(12, org.openmrs.module.chartsearchai.ChartSearchAiUtils.citedIndexes(lines[1]).size(),
			"his nine orders and the three findings, each once: " + answer);
	}

	@Test
	public void aScreenTheDataRelatesNoPairOfAtAnyRatingStillSaysNoInteractionsWereFound() {
		String answer = screen(INTERACTIONS, "Lamivudine", "Tenofovir disoproxil");

		assertNotNull(answer, "the module answers");
		assertEquals("No rated interactions.", answer.split("\n")[0],
			"the bottom line: " + answer);
		assertTrue(answer.split("\n")[1].startsWith("No interaction at or above the configured severity level was found among the 2 "
				+ "substances in this patient's active medications. Drug-class relationships were not checked. ["),
			"was: " + answer);
	}

	/** Only a rated pair is below the floor; a pair the data rates Unknown has no rating to be below it (ADR Decision 532).
	 *  DDInter rates abacavir with isoniazid Minor and abacavir with amoxicillin Unknown, and relates amoxicillin to
	 *  isoniazid not at all. */
	@Test
	public void aScreenSaysOnlyItsRatedPairsAreBelowTheFloor() {
		Context.getAdministrationService().setGlobalProperty(
			DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "moderate");

		String answer = screen(INTERACTIONS, "Abacavir", "Amoxicillin", "Isoniazid");

		assertNotNull(answer, "the module answers");
		assertTrue(answer.split("\n")[1].startsWith("No interaction at or above the configured severity level was found "
				+ "among the 3 substances in this patient's active medications; the data lists 2 pairs of them: one only "
				+ "below that level, rated Minor, and one with no severity or mechanism on file — Abacavir with Amoxicillin and "
				+ "Abacavir with Isoniazid. ["),
			"was: " + answer);
	}

	@Test
	public void aScreenBeyondInteractionsDoesNotRepeatThatTheDataCarriesNoConditionRule() {
		String answer = screen(CONTRAINDICATIONS, "Lamivudine", "Nevirapine", "Stavudine");

		assertNotNull(answer, "the module answers");
		assertFalse(answer.contains("drug-condition rule"), "was: " + answer);
		assertFalse(answer.contains("this patient's conditions"), "was: " + answer);
	}

	@Test
	public void aScreenAskingOnlyAboutInteractionsDoesNotSpeakOfHisConditions() {
		String answer = screen(INTERACTIONS, "Lamivudine", "Nevirapine", "Stavudine");

		assertNotNull(answer, "the module answers");
		assertFalse(answer.contains("drug-condition rule"), "was: " + answer);
	}

	private static Set<String> set(String... members) {
		return new HashSet<String>(Arrays.asList(members));
	}

	private static String screen(String question, String... drugs) {
		Set<String> names = new LinkedHashSet<String>();
		List<PatientClinicalContext.ActiveDrugOrder> orders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (String drug : drugs) {
			orders.add(DrugReferenceTestSupport.activeOrder("order-" + drug, drug, drug));
			names.add(drug);
		}
		return DrugReferenceChartTestSupport.injectorWithSafety(loaded())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
					DrugReferenceTestSupport.ctx(70, null, names, null, null, null, orders), question)
				.getModuleAnswer();
	}
}
