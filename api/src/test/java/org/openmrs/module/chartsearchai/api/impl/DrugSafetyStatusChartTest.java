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

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.DrugSafetyStatusTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;

/**
 * chartsearchai's reading cases of {@code DrugSafetyStatusTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyStatusChartTest extends DrugSafetyStatusTestSupport {

	/**
	 * A copy of {@code DrugSafetyStatusTest.ibuprofenBesideAParacetamolOrderWithoutConditionRules} for this class's
	 * reading cases (ADR Decision 844).
	 */
	private DrugSafetyValidator.SafetyCheckResult ibuprofenBesideAParacetamolOrderWithoutConditionRules(
			String allergen, String question) throws IOException {
		ObjectMapper mapper = new ObjectMapper();
		ObjectNode dataset;
		try (InputStream input = DrugSafetyStatusChartTest.class.getResourceAsStream("/chartsearchai/drug-reference.json")) {
			dataset = (ObjectNode) mapper.readTree(input);
		}
		for (JsonNode entry : dataset.get("entries")) {
			if ("paracetamol".equals(entry.path("id").asText())) {
				ArrayNode allergyOnly = mapper.createArrayNode();
				for (JsonNode rule : entry.path("contraindications")) {
					if ("allergy".equals(rule.path("type").asText())) {
						allergyOnly.add(rule);
					}
				}
				((ObjectNode) entry).set("contraindications", allergyOnly);
			}
		}
		set(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH, DrugReferenceTestSupport.writeDatasetToAppData(
				"status-paracetamol-without-condition-rules.json", mapper.writeValueAsString(dataset), created));
		referenceService = new DrugReferenceService();
		validator = DrugReferenceTestSupport.validator(referenceService);
		DrugReferenceTestSupport.nameTheConcept(88, "Other non-coded drug");
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Paracetamol' where order_id = 111", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);
		if (allergen != null) {
			DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, allergen);
			patient = Context.getPatientService().getPatient(7);
		}

		return validator.validateWithStatus("Ibuprofen 200 mg twice daily.", KeptRequests.keep(reading(question)), patient,
				Collections.emptyList(), new PairChipExtent.Sink());
	}

	/** A copy of {@code DrugSafetyStatusTest.herTwoOrdersWith} for this class's reading cases (ADR Decision 844). */
	private DrugSafetyValidator.SafetyCheckResult herTwoOrdersWith(String answer, String question) throws Exception {
		executeDataSet("AnswerFromFindingsWarfarinOrderTestData.xml");
		DrugReferenceTestSupport.nameTheConcept(88, "Other non-coded drug");
		Context.getAdministrationService().executeSQL("update orders set concept_id = 88 where order_id = 9469", false);
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Ibuprofen' where order_id = 111", false);
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Paracetamol' where order_id = 9469", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);

		return validator.validateWithStatus(answer, KeptRequests.keep(reading(question)), patient, Collections.emptyList(),
				new PairChipExtent.Sink());
	}

	/**
	 * A copy of {@code DrugSafetyStatusTest.herTwoBrandNamedOrdersWith} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private DrugSafetyValidator.SafetyCheckResult herTwoBrandNamedOrdersWith(String question) throws Exception {
		executeDataSet("AnswerFromFindingsWarfarinOrderTestData.xml");
		DrugReferenceTestSupport.nameTheConcept(88, "Ibuprofen");
		Context.getAdministrationService().executeSQL("update concept_name set locale = 'en' where concept_id = 9469", false);
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Brufenix' where order_id = 111", false);
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Coumadinix' where order_id = 9469", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);

		return validator.validateWithStatus("", KeptRequests.keep(reading(question)), patient, Collections.emptyList(), new PairChipExtent.Sink());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.damagedGroupsLimitTheInteractionCheckEvenWithoutAllergies}
	 * (ADR Decision 844).
	 */
	@Test
	public void damagedGroupsLimitTheInteractionCheckEvenWithoutAllergies() throws IOException {
		prepareCompletePatient();
		String entries = "{\"entries\":["
				+ "{\"id\":\"group-probe\",\"name\":\"GroupProbe\",\"atcCodes\":[\"M01AE01\"],"
				+ "\"ageBands\":[{\"minYears\":0,\"maxYears\":120,\"maxDailyDoseMg\":1000}],"
				+ "\"contraindications\":[{\"type\":\"condition\",\"token\":\"probe condition\"}],\"interactions\":[]},"
				+ "{\"id\":\"order-probe\",\"name\":\"OrderProbe\",\"atcCodes\":[\"N02BA01\"],"
				+ "\"ageBands\":[{\"minYears\":0,\"maxYears\":120,\"maxDailyDoseMg\":1000}],"
				+ "\"contraindications\":[{\"type\":\"condition\",\"token\":\"probe condition\"}],\"interactions\":[]}]}";
		set(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH,
				DrugReferenceTestSupport.writeDatasetToAppData("status-group-probes.json", entries, created));
		Context.getAdministrationService().executeSQL("update orders set voided = 0 where order_id = 111", false);
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'OrderProbe' where order_id = 111", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);

		referenceService = new DrugReferenceService();
		validator = DrugReferenceTestSupport.validator(referenceService);
		validator.validateWithStatus("GroupProbe 100 mg twice daily.",
				KeptRequests.keep(reading("Can I take GroupProbe?")), patient, Collections.emptyList(), new PairChipExtent.Sink());

		set(DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH,
				DrugReferenceTestSupport.writeDatasetToAppData("status-missing-groups.json", "{}", created));
		referenceService = new DrugReferenceService();
		validator = DrugReferenceTestSupport.validator(referenceService);
		validator.validateWithStatus("GroupProbe 100 mg twice daily.",
				KeptRequests.keep(reading("Can I take GroupProbe?")), patient, Collections.emptyList(), new PairChipExtent.Sink());

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyStatusTest.aPartnerOrderTheContraindicationArmDoesNotScreenDoesNotLimitItsConditionRules}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerOrderTheContraindicationArmDoesNotScreenDoesNotLimitItsConditionRules() throws IOException {
		ibuprofenBesideAParacetamolOrderWithoutConditionRules(null,
				"Can I take ibuprofen?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyStatusTest.aPartnerOrderOutsideTheQuestionsSubjectMatterDoesNotLimitItsConditionRules}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerOrderOutsideTheQuestionsSubjectMatterDoesNotLimitItsConditionRules() throws IOException {
		ibuprofenBesideAParacetamolOrderWithoutConditionRules(
				"penicillin", "Can I take ibuprofen?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("can i take ibuprofen?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyStatusTest.aPartnerOrderScreenedAgainstHerRecordsStillReportsItsMissingConditionRules}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerOrderScreenedAgainstHerRecordsStillReportsItsMissingConditionRules() throws IOException {
		ibuprofenBesideAParacetamolOrderWithoutConditionRules(
				"penicillin", "Can I take ibuprofen with her current medications?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).coversHerActiveOrders());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.mappedOrdersAloneDoNotProveAnUnrequestedSafetyCheckRan}
	 * (ADR Decision 844).
	 */
	@Test
	public void mappedOrdersAloneDoNotProveAnUnrequestedSafetyCheckRan() {
		DrugReferenceTestSupport.nameTheConcept(88, "Other non-coded drug");
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = 'Ibuprofen' where order_id = 111", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);

		validator.validateWithStatus(
				"Latest blood test recorded.", KeptRequests.keep(reading("What is the latest blood test?")), patient,
				Collections.emptyList(), new PairChipExtent.Sink());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.anUnrecognisedDrugBesideTwoOfHerOrdersIsNoApplicableCheck}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnrecognisedDrugBesideTwoOfHerOrdersIsNoApplicableCheck() throws Exception {
		herTwoOrdersWith(
				"No interaction check was run: \"zorblatine\" is not a drug name the interaction data recognises.",
				"Does zorblatine interact with any of her medications?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.aScreenOfTwoOfHerOrdersIsAnApplicableCheck} (ADR Decision 844).
	 */
	@Test
	public void aScreenOfTwoOfHerOrdersIsAnApplicableCheck() throws Exception {
		herTwoOrdersWith("", "Do any of her medications interact?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.twoOfHerOrdersNamedByTheirOwnNamesAreAnApplicableCheck}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoOfHerOrdersNamedByTheirOwnNamesAreAnApplicableCheck() throws Exception {
		herTwoBrandNamedOrdersWith("Does Brufenix interact with Coumadinix?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyStatusTest.oneOfHerOrdersNamedByItsOwnNameIsAnApplicableCheck}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneOfHerOrdersNamedByItsOwnNameIsAnApplicableCheck() throws Exception {
		herTwoBrandNamedOrdersWith("Can I give her Brufenix?");

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
