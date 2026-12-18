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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The module's answer to a proposal for a patient with no active medication orders (ADR Decision 158) states that the
 * check had nothing to relate the drug to — and so must be composed only where the context carries no active drug in
 * ANY form. A context carrying the flattened names and codes without per-order structure (issue #118's shape) still
 * records medications, so the sentence would be false of it. The database-backed cases in
 * {@code LlmInferenceServiceAnswerFromFindingsContextTest} cannot build that shape; this drives the real injector over
 * the shipped knowledge base with it.
 */
public class NoActiveOrdersProposalAnswerTest extends BaseModuleContextSensitiveTest {

	private static final String QUESTION = "Is warfarin safe for her?";

	private static final String OPENING = "This patient has no active medication orders, so the interaction check had "
			+ "none to relate Warfarin to. [";

	private static DrugReferenceService shipped;

	private static synchronized DrugReferenceService shipped() {
		if (shipped == null) {
			shipped = DrugReferenceTestSupport.shippedServiceWithGroups();
		}
		return shipped;
	}

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService()
				.setGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void aContextCarryingNoActiveDrugIsAnsweredThatTheCheckHadNothingToRelateTheDrugTo() {
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shipped()).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null), QUESTION);

		String answer = chart.getModuleAnswer();
		assertTrue(answer != null && answer.startsWith(OPENING), "the premise the case below rests on: " + answer);
	}

	@Test
	public void aContextCarryingFlattenedActiveDrugsWithNoOrderIsNotAnsweredThatItHasNone() {
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shipped()).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Nystatin"),
						DrugReferenceTestSupport.set("A07AA02"), null, null),
				QUESTION);

		String answer = chart.getModuleAnswer();
		assertFalse(answer != null && answer.startsWith(OPENING),
				"she is on nystatin, recorded without per-order structure, so the check had something to relate "
						+ "warfarin to: " + answer);
	}

	/**
	 * A drug asked about beside a group of hers, of a patient with no active orders, is asked beside her medications, of
	 * which she has none: "What monitoring is needed if I add rifampicin to her ARVs?" was the model's for every demo
	 * patient with no orders, one told rifampicin's interactions with drugs she is not on (ADR Decision 809).
	 */
	@Test
	public void aDrugAskedBesideAGroupOfHersIsAskedBesideHerMedicationsOfWhichSheHasNone() {
		String[][] pairs = {
				{ "what monitoring is needed if i add rifampicin to her ARVs?",
						"What monitoring is needed if I add rifampicin to her medications?" },
				{ "What should I watch for if I add rifampicin to her TB drugs?",
						"What should I watch for if I add rifampicin to her medications?" },
				{ "What should I monitor if I add fluconazole to his antiretrovirals?",
						"What should I monitor if I add fluconazole to his medications?" } };
		for (String[] pair : pairs) {
			String canonical = noOrdersAnswer(pair[1]);
			assertTrue(canonical != null && canonical.startsWith("This patient has no active medication orders"),
					"the premise: " + pair[1] + " => " + canonical);
			assertEquals(canonical, noOrdersAnswer(pair[0]), pair[0]);
		}
	}

	private String noOrdersAnswer(String question) {
		return DrugReferenceChartTestSupport.injectorWithSafety(shipped()).injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null), question).getModuleAnswer();
	}
}
