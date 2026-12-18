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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.PairChipExtentContextTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code PairChipExtentContextTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class PairChipExtentContextChartTest extends PairChipExtentContextTestSupport {

	/**
	 * A copy of {@code PairChipExtentContextTest.questionPairPass} for this class's reading cases (ADR Decision 844).
	 */
	private Pass questionPairPass() {
		return pass(POLYPHARMACY_QUESTION,
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null));
	}

	/** A copy of {@code PairChipExtentContextTest.pass} for this class's reading cases (ADR Decision 844). */
	private Pass pass(String question, PatientClinicalContext context) {
		return passWithAnswer("", question, context);
	}

	/** A copy of {@code PairChipExtentContextTest.passWithAnswer} for this class's reading cases (ADR Decision 844). */
	private Pass passWithAnswer(String answer, String question, PatientClinicalContext context) {
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		List<SafetyWarning> chips = validator.validate(answer, KeptRequests.keep(reading(question)), context, null, null, sink);
		return new Pass(chips, sink.stated());
	}

	/**
	 * A copy of {@code PairChipExtentContextTest.passOverRouteVariants} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private Pass passOverRouteVariants(String question, PatientClinicalContext context)
			throws IOException {
		service = DrugReferenceTestSupport.ddiFixtureService(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS);
		validator = DrugReferenceTestSupport.validator(service);
		return pass(question, context);
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aCappedQuestionPairListStatesItsOwnExtentToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCappedQuestionPairListStatesItsOwnExtentToo() {
		configureCap("3");
		questionPairPass();

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aScreenThatRelatesNoPairStatesZeroRatherThanNothing}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenThatRelatesNoPairStatesZeroRatherThanNothing() {
		pass(SCREENING_QUESTION, oneSimvastatinOrder());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aQuestionThatRunsNeitherPairwiseArmStatesNothing}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionThatRunsNeitherPairwiseArmStatesNothing() {
		pass("What is warfarin used for?",
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aDrugInPlayScreenThatRelatesAnActiveOrderStatesWhatItRelated}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugInPlayScreenThatRelatesAnActiveOrderStatesWhatItRelated() {
		pass("Can I give this patient clarithromycin?", oneSimvastatinOrder());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aDrugInPlayArmWithNoMedicationToScreenAgainstStatesNothing}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugInPlayArmWithNoMedicationToScreenAgainstStatesNothing() {
		pass("Can I give this patient clarithromycin?",
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aDrugOnlyTheAnswerNamedStatesNothingOnItsOwn}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugOnlyTheAnswerNamedStatesNothingOnItsOwn() {
		passWithAnswer("Clarithromycin would be a reasonable choice.",
				"What should I watch out for?", oneSimvastatinOrder());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aDrugTheAnswerAddsIsNotCountedIntoTheQuestionsOwnScreen}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugTheAnswerAddsIsNotCountedIntoTheQuestionsOwnScreen() {
		passWithAnswer("Clarithromycin would be a reasonable choice.",
				"Can I give this patient metformin?", oneSimvastatinOrder());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}

	/**
	 * The reading case of {@code PairChipExtentContextTest.aPairwiseArmsStatementIsNotDisplacedByTheDrugInPlayScreen}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPairwiseArmsStatementIsNotDisplacedByTheDrugInPlayScreen() {
		pass("Do clarithromycin and warfarin interact?", oneSimvastatinOrder());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aQuestionPairListThatCededEveryPairStatesWhatTheChartArmReported}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionPairListThatCededEveryPairStatesWhatTheChartArmReported() {
		String twoDrugs = "Can I give her warfarin and ibuprofen?";
		pass(twoDrugs, chartOwningTheQuestionsOnlyPair());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aQuestionPairListThatCededOnlySomeOfItsPairsStillStatesItsOwnBoundedList}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionPairListThatCededOnlySomeOfItsPairsStillStatesItsOwnBoundedList() {
		String threeDrugs = "Interactions for warfarin, ibuprofen and simvastatin?";
		pass(threeDrugs, chartOwningTheQuestionsOnlyPair());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aScreenThatCededEveryPairItRelatedStatesNothingRatherThanACompleteScreenOfNone}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenThatCededEveryPairItRelatedStatesNothingRatherThanACompleteScreenOfNone() {
		passWithAnswer("Ibuprofen is on the list.", SCREENING_QUESTION,
				chartOwningTheQuestionsOnlyPair());

		pass(SCREENING_QUESTION, chartOwningTheQuestionsOnlyPair());

		KeptRequests.assertMade(2);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertFalse(KeptRequests.made(1).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aScreenWhoseCededPairIsKeyedOnALabelRatherThanAnEntryStatesNothingToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenWhoseCededPairIsKeyedOnALabelRatherThanAnEntryStatesNothingToo() throws IOException {
		service = DrugReferenceTestSupport.serviceWith(
				DrugReferenceTestSupport.fixtureEntries(PARTNER_WITHOUT_AN_ENTRY));
		validator = DrugReferenceTestSupport.validator(service);
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Fluconazole 200mg", "Warfarin 5mg"), null, null, null);

		passWithAnswer("Fluconazole is on the list.", SCREENING_QUESTION, chart);

		pass(SCREENING_QUESTION, chart);

		KeptRequests.assertMade(2);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertFalse(KeptRequests.made(1).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.aClinicalPairOneEntryPairCollectedAndAnotherCededStatesWhatTheChartArmReported}
	 * (ADR Decision 844).
	 */
	@Test
	public void aClinicalPairOneEntryPairCollectedAndAnotherCededStatesWhatTheChartArmReported()
			throws IOException {
		passOverRouteVariants(ROUTE_VARIANT_QUESTION,
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Voxelotor 1500mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code PairChipExtentContextTest.severalRowsOfOneSubstanceAreNotAPairAndLeaveTheFieldToTheArmThatScreened}
	 * (ADR Decision 844).
	 */
	@Test
	public void severalRowsOfOneSubstanceAreNotAPairAndLeaveTheFieldToTheArmThatScreened()
			throws IOException {
		String oneSubstance = "Is dexamethasone safe for her?";
		passOverRouteVariants(oneSubstance,
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Voxelotor 1500mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
