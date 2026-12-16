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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.impl.QueryScopeRouter;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code OrdersSharingASubstanceTest} describes: what reaches the prompt as a
 * citable record, and which questions raise the finding at all.
 *
 * <p>The finding is raised on a screening question and on a question that resolves a drug, and on no other
 * question; ADR Decisions 114 and 116 carry why.
 */
public class OrdersSharingASubstanceChartTest extends OrdersSharingASubstanceTestSupport {

	/** Pinned as literals and not read off the injector's constants — see
	 *  {@code SubstanceInSeveralActiveOrdersChartTest.CHANGE_CURRENT}. */
	private static final String CHANGE_CURRENT =
			"This finding is a reason to change a medication this patient is already taking.";

	@Test
	public void theModelReadsItAsAReasonToChangeHerTherapyOnADrugQuestionToo() {
		// Through the real injector on the ticket's chart: the prompt carries the finding once, with the
		// current-medication clause, for both of its questions.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, 60.0,
				"Lamivudine / zidovudine", "Efavirenz", "Cotrimoxazole 960mg", RHZ, RHZE, "Stavudine");
		for (String drug : Arrays.asList("Rifampicin", "Metformin")) {
			String question = "The patient is currently on Lamivudine / zidovudine, Efavirenz, Trimethoprim and"
					+ " sulfamethoxazole is it safe to give " + drug + "?";
			PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
					DrugReferenceChartTestSupport.oneRecordChart(), context, question);

			List<String> texts = new ArrayList<String>();
			for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
				if (finding.getText().contains(SHARED_BY_BOTH)) {
					texts.add(finding.getText().trim());
				}
			}
			assertEquals(1, texts.size(), question + ": " + chart.getText());
			assertTrue(texts.get(0).endsWith(CHANGE_CURRENT), "was: " + texts.get(0));
		}
	}

	@Test
	public void aQuestionNamingNoDrugThatIsNotAScreenStatesNothing() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, 60.0,
				"Lamivudine / zidovudine", "Efavirenz", "Cotrimoxazole 960mg", RHZ, RHZE, "Stavudine");
		String question = "What was her last blood pressure?";
		assertTrue(service.findImpliedByQuery(question).isEmpty(), "precondition: no drug in play");
		assertFalse(QueryScopeRouter.isInteractionScreening(question), "precondition: not a screen");

		assertEquals(0, shared(DrugReferenceTestSupport.validator(service).validate("", reading(question), context)).size());
	}

	@Test
	public void aQuestionNamingNoDrugThatIsNotAScreenStatesNothingWhereTheAnswerNamesOne() {
		// The gate reads the QUESTION's drugs and never inPlay, which also holds the drugs the ANSWER
		// names: the pre-answer pass validates an empty answer, so a gate on inPlay would raise the
		// finding on the post-answer chips alone and the prose would never have been handed it.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, 60.0,
				"Lamivudine / zidovudine", "Efavirenz", "Cotrimoxazole 960mg", RHZ, RHZE, "Stavudine");
		String question = "What was her last blood pressure?";
		String answer = "She takes metformin.";
		assertTrue(service.findImpliedByQuery(question).isEmpty(), "precondition: the question names no drug");
		assertFalse(QueryScopeRouter.isInteractionScreening(question), "precondition: not a screen");
		assertFalse(service.findImpliedByQuery(answer).isEmpty(), "precondition: the answer puts a drug in play");

		assertEquals(0, shared(DrugReferenceTestSupport.validator(service).validate(answer, reading(question), context))
				.size());
	}

	@Test
	public void aScreenThatRelatedNoPairStillStatesThatItRanBesideThisFinding() {
		// Issue #401's note says the screen ran and related nothing. This finding relates no pair either,
		// so it must not stand in for a screen result and take the note's place: over the shipped
		// knowledge base the two orders' substances, amlodipine and valsartan, relate nothing.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
			DrugReferenceChartTestSupport.oneRecordChart(),
			DrugReferenceTestSupport.contextNaming(service, 60, null, "Amlodipine", "Amlodipine / valsartan"),
			DrugReferenceTestSupport.SCREENING_QUESTION);

		List<String> findings = DrugReferenceChartTestSupport.findingTexts(chart);
		assertEquals(1, findings.size(), "precondition: this finding and no pair: " + findings);
		assertTrue(findings.get(0).contains("Amlodipine is in active orders Amlodipine and Amlodipine / valsartan"),
				"was: " + findings.get(0));
		int notes = 0;
		for (RecordMapping mapping : chart.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_INTERACTION_SCREEN_NOTE.equals(mapping.getResourceType())) {
				notes++;
			}
		}
		assertEquals(1, notes, "the screen's own statement that it ran and related nothing: " + chart.getText());
	}

	@Test
	public void theModelReadsItAsAReasonToChangeHerCurrentTherapy() throws IOException {
		// Through the real injector: a duplicate of her own therapy is a reason to change it, which is
		// the current-medication counterpart of the unrated default, and never the caution's "not a
		// reason to change it".
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(
				DrugReferenceTestSupport.ddiFixtureService(FIXTURE)).injectRecords(
					DrugReferenceChartTestSupport.oneRecordChart(), twoTuberculosisCombinations(),
					DrugReferenceTestSupport.SCREENING_QUESTION);

		List<String> texts = new ArrayList<String>();
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			if (finding.getText().contains(SHARED_BY_BOTH)) {
				texts.add(finding.getText().trim());
			}
		}
		assertEquals(1, texts.size(), "precondition: the finding reached the prompt: " + chart.getText());
		assertTrue(texts.get(0).endsWith(CHANGE_CURRENT), "was: " + texts.get(0));
	}
}
