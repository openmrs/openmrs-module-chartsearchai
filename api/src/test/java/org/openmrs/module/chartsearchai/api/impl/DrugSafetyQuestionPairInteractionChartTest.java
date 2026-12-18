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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyQuestionPairInteractionTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the question-named PAIR arm {@code DrugSafetyQuestionPairInteractionTest} describes:
 * the pair findings injected into the prompt, each a citable record, and bounded.
 *
 * <p>All scenarios run the real pipeline: a real dataset — the DDInter excerpt — parsed by the real source, real
 * {@code validate}/{@code injectRecords} overloads, GP reads on their no-context defaults.
 *
 * <p>Its reading cases each run a test of {@code DrugSafetyQuestionPairInteractionTest} as that test runs, and assert
 * what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyQuestionPairInteractionChartTest extends DrugSafetyQuestionPairInteractionTestSupport {

	@Test
	public void theQuestionPairFindingIsInjectedAsACitableRecord() {
		// How the prose gets grounding for the pair without touching the capped Interactions:
		// rendering (#110's mechanism): preAnswerFindings runs the same validate() with an empty
		// answer, so the pair finding becomes its own numbered, citable record. That keeps
		// orderedInteractionNotes' invariant intact — its promotion predicate still mirrors the
		// active-order chip decision exactly — while the model gets a line it can report.
		DrugReferenceService service = DrugReferenceTestSupport.ddinterService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		PatientChart result = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				patientOnNeitherDrug(), PAIR_QUESTION);

		RecordMapping finding = null;
		for (RecordMapping mapping : result.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(mapping.getResourceType())) {
				finding = mapping;
			}
		}
		assertNotNull(finding, "the pair finding must be injected as its own record: " + result.getText());
		assertTrue(finding.getText().contains("Acetylsalicylic acid (aspirin)")
				&& finding.getText().contains("Major"),
				"the finding must name the pair and its severity: " + finding.getText());
		assertTrue(result.getText().contains("[" + finding.getIndex() + "] "),
				"it must be a numbered, citable chart line so the answer can cite it: " + result.getText());
	}

	@Test
	public void theInjectedPairFindingsAreBoundedToo() {
		// The measured harm is on the prompt side, so it is asserted there too, through the real
		// injector: every chip becomes its own citable record, so an unbounded chip list is an
		// unbounded question-controlled prompt expansion.
		DrugReferenceService service = DrugReferenceTestSupport.ddinterService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		PatientChart result = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				patientOnNeitherDrug(), POLYPHARMACY_QUESTION);

		int findings = 0;
		int findingChars = 0;
		for (RecordMapping mapping : result.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(mapping.getResourceType())) {
				findings++;
				findingChars += mapping.getText().length();
			}
		}
		assertTrue(findings <= 10,
				"a question naming N drugs must not inject N²/2 findings, was " + findings);
		assertTrue(findingChars <= 12000,
				"nor an unbounded number of characters, was " + findingChars + " over " + findings
						+ " finding record(s)");
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyQuestionPairInteractionTest.theActiveOrderChipWinsWhenThePatientIsOnOneOfTheNamedDrugs}
	 * (ADR Decision 844).
	 */
	@Test
	public void theActiveOrderChipWinsWhenThePatientIsOnOneOfTheNamedDrugs() {
		ddinterValidator().validate(
				"Warfarin and aspirin together increase bleeding risk.", KeptRequests.keep(reading(PAIR_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin 81mg"),
						DrugReferenceTestSupport.set("N02BA01"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyQuestionPairInteractionTest.routeVariantEntriesSharingAMatchTokenAreReportedAsOnePair}
	 * (ADR Decision 844).
	 */
	@Test
	public void routeVariantEntriesSharingAMatchTokenAreReportedAsOnePair() throws IOException {
		DrugReferenceService fixture = pairFixtureService();
		String question = "Does voxelotor interact with dexamethasone?";

		DrugReferenceTestSupport.validator(fixture).validate(
				"The records do not address this combination.", KeptRequests.keep(reading(question)), patientOnNeitherDrug());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).namedDrugsListedAsHers().isEmpty());
	}

	/**
	 * The reading case of {@code DrugSafetyQuestionPairInteractionTest.everyDistinctPairAmongThreeNamedDrugsIsReported}
	 * (ADR Decision 844).
	 */
	@Test
	public void everyDistinctPairAmongThreeNamedDrugsIsReported() {
		ddinterValidator().validate(
				"These are commonly co-prescribed.",
				KeptRequests.keep(reading("Is it safe to combine lisinopril, spironolactone and ibuprofen?")), patientOnNeitherDrug());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).namedDrugsListedAsHers().isEmpty());
	}
}
