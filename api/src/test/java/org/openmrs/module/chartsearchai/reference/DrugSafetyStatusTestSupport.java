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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The fixtures {@link DrugSafetyStatusTest} shares with {@code DrugSafetyStatusChartTest}, chartsearchai's reading
 * cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class DrugSafetyStatusTestSupport extends BaseModuleContextSensitiveTest {

	protected DrugSafetyValidator validator;

	protected Patient patient;

	protected DrugReferenceService referenceService;

	protected final List<File> created = new ArrayList<>();

	@AfterEach
	public void removeTestDatasets() throws IOException {
		for (File file : created) {
			Files.deleteIfExists(file.toPath());
		}
	}

	@BeforeEach
	public void setUp() {
		set(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		set(DrugSafetySettings.GP_DRUG_SAFETY_VALIDATE_ANSWERS, "true");
		set(DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_DOSE_EXCESS, "true");
		set(DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_INTERACTIONS, "true");
		set(DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_CONTRAINDICATIONS, "true");
		set(DrugSafetySettings.GP_DRUG_REFERENCE_SOURCE_FORMAT, DrugSafetySettings.DRUG_REFERENCE_SOURCE_JSON);
		set(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH, "");
		referenceService = new DrugReferenceService();
		validator = DrugReferenceTestSupport.validator(referenceService);
		patient = Context.getPatientService().getPatient(7);
	}

	protected static void set(String property, String value) {
		Context.getAdministrationService().setGlobalProperty(property, value);
	}

	protected void prepareCompletePatient() {
		Context.getAdministrationService().executeSQL("update orders set voided = 1 where patient_id = 7", false);
		Context.flushSession();
		Context.clearSession();
		patient = Context.getPatientService().getPatient(7);
		org.openmrs.Concept weightConcept = Context.getConceptService().getConcept(5089);
		org.openmrs.Obs weight = new org.openmrs.Obs(patient, weightConcept, new java.util.Date(),
				Context.getLocationService().getLocation(1));
		weight.setValueNumeric(70.0);
		Context.getObsService().saveObs(weight, null);
		set(DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID, weightConcept.getUuid());
		assertFalse(referenceService.getLoadStatus().isInert());
		assertTrue(patient.getAge() >= 18);
		PatientClinicalContext context = PatientClinicalContextBuilder.build(patient);
		assertTrue(context.activeDrugOrdersRead());
		assertTrue(context.contraindicationRecordsRead());
		assertEquals(70.0, context.getWeightKg());
		assertTrue(context.getActiveDrugOrders().isEmpty(), "positive case must not hide unmapped active orders");
	}
}
