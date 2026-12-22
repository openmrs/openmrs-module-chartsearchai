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
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ASPIRIN_ALLERGY_RECORD;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ORDER_RECORD;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.TUMOUR_RECORD;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ULCER_RECORD;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chart;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.SubjectMatterScopedContraindicationTestSupport;

/**
 * chartsearchai's reading cases of {@code SubjectMatterScopedContraindicationTest}: each runs one of its tests as that
 * test runs, and asserts what the reader answered its passes (ADR Decision 844). Two cases more,
 * {@link #anAllergyRecordTheAnswerCitesByItsNumberReachesADrugItCrossReactsWith} and
 * {@link #anAllergyRecordBesideTheOneTheAnswerCitesReachesNoDrug}, assert the chips of a citation chartsearchai's
 * records answer (ADR Decision 852).
 */
@ExtendWith(KeptRequests.class)
public class SubjectMatterScopedContraindicationChartTest extends SubjectMatterScopedContraindicationTestSupport {

	/**
	 * A copy of {@code SubjectMatterScopedContraindicationTest.contraindicationDetails} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<String> contraindicationDetails(String question,
			PatientClinicalContext context) {
		return detailsOf(contraindications(validator().validate("", KeptRequests.keep(reading(question)), context, null)));
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.aResponseAboutSomethingElseRaisesNoChipAboutHerPrescriptions}
	 * (ADR Decision 844).
	 */
	@Test
	public void aResponseAboutSomethingElseRaisesNoChipAboutHerPrescriptions() {
		validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", KeptRequests.keep(reading("Does she have cancer?")),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("does she have cancer?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.theFindingSideFiresForADrugTheResponseNeverMentions}
	 * (ADR Decision 844).
	 */
	@Test
	public void theFindingSideFiresForADrugTheResponseNeverMentions() {
		validator().validate(
				"Her problems include Peptic Ulcer Disease, and a tumour of the tongue [1].",
				KeptRequests.keep(reading("What should I know about her?")),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.aFindingNamedOnlyByTheQuestionIsSubjectMatterToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aFindingNamedOnlyByTheQuestionIsSubjectMatterToo() {
		validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].",
				KeptRequests.keep(reading("Does her Peptic Ulcer Disease rule out an anti-inflammatory?")),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertEquals("does her peptic ulcer disease rule out an anti-inflammatory?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of {@code SubjectMatterScopedContraindicationTest.aFindingTheResponseIsNotAboutStaysSilent}
	 * (ADR Decision 844).
	 */
	@Test
	public void aFindingTheResponseIsNotAboutStaysSilent() {
		validator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", KeptRequests.keep(reading("Does she have cancer?")),
				ctx(null, DrugReferenceTestSupport.set("peptic ulcer disease")),
				chart(TUMOUR_RECORD, ORDER_RECORD, ULCER_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerConditionRecords());
		assertEquals("does she have cancer?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.anAllergyTheResponseCitesReachesADrugItCrossReactsWith}
	 * (ADR Decision 844).
	 */
	@Test
	public void anAllergyTheResponseCitesReachesADrugItCrossReactsWith() {
		nsaidValidator().validate(
				"The reaction documented at that visit is recorded here [4].",
				KeptRequests.keep(reading("What happened at her last visit?")),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}

	/**
	 * The side's {@code SubjectMatterScopedContraindicationTest.anAllergyTheResponseCitesReachesADrugItCrossReactsWith}
	 * in chartsearchai's records, which answer whether the answer cites them from its markers, where the side's test
	 * states it: the answer's {@code [4]} must make the allergy record answer that it is cited, for nothing else puts the
	 * allergy in what the response is about (ADR Decision 852).
	 */
	@Test
	public void anAllergyRecordTheAnswerCitesByItsNumberReachesADrugItCrossReactsWith() {
		List<SafetyWarning> warnings = nsaidValidator().validate(
				"The reaction documented at that visit is recorded here [4].", reading("What happened at her last visit?"),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		assertEquals(1, contraindications(warnings).size(), "the answer cites the allergy record by its number, so"
				+ " the allergy reaches the drug it cross-reacts with, was: " + warnings);
		assertTrue(DrugReferenceTestSupport.detailContains(warnings,
				SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen", "cross-reactivity group"),
				"through the curated group, was: " + warnings);
	}

	/**
	 * The side's {@code SubjectMatterScopedContraindicationTest.theSameAllergyStaysSilentWhereTheResponseDoesNotCiteIt}
	 * in chartsearchai's records: the answer's {@code [1]} cites the tumour record, so the allergy record beside it must
	 * answer that it is not cited, or an answer about her cancer carries a chip about her prescription. With
	 * {@link #anAllergyRecordTheAnswerCitesByItsNumberReachesADrugItCrossReactsWith}, it pins that a marker cites the
	 * record whose number it carries and no other (ADR Decision 852).
	 */
	@Test
	public void anAllergyRecordBesideTheOneTheAnswerCitesReachesNoDrug() {
		List<SafetyWarning> warnings = nsaidValidator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", reading("Does she have cancer?"),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		assertEquals(0, contraindications(warnings).size(), "the answer cites the tumour record alone, so the allergy"
				+ " record is not what the response is about and reaches no drug, was: " + warnings);
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.aQuestionNamingAnAllergenDoesNotChipAboutTheOrdersThatAllergyCrossReactsWith}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionNamingAnAllergenDoesNotChipAboutTheOrdersThatAllergyCrossReactsWith() {
		nsaidValidator().validate(
				"No \u2014 the patient has a recorded allergy to aspirin.", KeptRequests.keep(reading("Is aspirin safe for her?")),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("is aspirin safe for her?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.theSameAllergyStaysSilentWhereTheResponseDoesNotCiteIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void theSameAllergyStaysSilentWhereTheResponseDoesNotCiteIt() {
		nsaidValidator().validate(
				"Yes — the patient has a Malignant tumor of base of tongue [1].", KeptRequests.keep(reading("Does she have cancer?")),
				ctx(DrugReferenceTestSupport.set("aspirin"), null),
				chart(TUMOUR_RECORD, ORDER_RECORD, ASPIRIN_ALLERGY_RECORD).getMappings());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("does she have cancer?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.theQuestionAloneCanLeaveThePreAnswerPassWithNothingToPromote}
	 * (ADR Decision 844).
	 */
	@Test
	public void theQuestionAloneCanLeaveThePreAnswerPassWithNothingToPromote() {
		PatientClinicalContext context = ctx(DrugReferenceTestSupport.set("ibuprofen"), null);
		String question = "What is she taking?";

		validator().validate("", KeptRequests.keep(reading(question)), context, null);

		validator().validate(
				"Her only active medication is " + IBUPROFEN_ORDER + " [2].", KeptRequests.keep(reading(question)), context,
				chart(TUMOUR_RECORD, ORDER_RECORD).getMappings());

		KeptRequests.assertMade(2);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("what is she taking?", KeptRequests.made(0).subjectText());
		assertFalse(KeptRequests.made(1).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).coversHerActiveOrders());
		assertFalse(KeptRequests.made(1).coversHerAllergyRecords());
		assertEquals("what is she taking?", KeptRequests.made(1).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.aQuestionNamingOnePrescriptionDoesNotChipAboutAnother}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionNamingOnePrescriptionDoesNotChipAboutAnother() {
		validator().validate("", KeptRequests.keep(reading("Is amoxicillin safe for this patient?")),
				twoPrescriptionsCtx(), null);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertFalse(KeptRequests.made(0).coversHerConditionRecords());
		assertEquals("is amoxicillin safe for this patient?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of {@code SubjectMatterScopedContraindicationTest.eachWideningBringsBackItsOwnListAndNoOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void eachWideningBringsBackItsOwnListAndNoOther() {
		PatientClinicalContext context = twoPrescriptionsCtx();

		contraindicationDetails("What are her current medications?", context);

		contraindicationDetails("Does she have any allergies?", context);

		contraindicationDetails("What conditions does she have?", context);

		KeptRequests.assertMade(3);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertFalse(KeptRequests.made(0).coversHerConditionRecords());
		assertEquals("what are her current medications?", KeptRequests.made(0).subjectText());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).coversHerActiveOrders());
		assertFalse(KeptRequests.made(1).coversHerConditionRecords());
		assertEquals("does she have any allergies?", KeptRequests.made(1).subjectText());
		assertTrue(KeptRequests.made(2).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(2).coversHerActiveOrders());
		assertFalse(KeptRequests.made(2).coversHerAllergyRecords());
		assertTrue(KeptRequests.made(2).coversHerConditionRecords());
		assertEquals("what conditions does she have?", KeptRequests.made(2).subjectText());
	}

	/**
	 * The reading case of
	 * {@code SubjectMatterScopedContraindicationTest.aConditionsQuestionWidensConditionsAndNotHerAllergiesAsWell}
	 * (ADR Decision 844).
	 */
	@Test
	public void aConditionsQuestionWidensConditionsAndNotHerAllergiesAsWell() {
		validator().validate("", KeptRequests.keep(reading("What conditions does she have?")),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null), null);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("what conditions does she have?", KeptRequests.made(0).subjectText());
	}
}
