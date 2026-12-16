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

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The constant, field, helpers and lifecycle {@link ConflatedPartnerRowContextTest} shares with the other tests
 * that extend this class, each declared once.
 */
public abstract class ConflatedPartnerRowContextTestSupport extends BaseModuleContextSensitiveTest {

	private static final String FIXTURE = "chartsearchai-test/ddi-omeprazole-filed-as-esomeprazole.json";

	private final List<File> created = new ArrayList<File>();

	@AfterEach
	public void deleteCopiedDatasets() {
		for (File file : created) {
			file.delete();
		}
		created.clear();
	}

	protected DrugSafetyValidator loaded() throws IOException {
		String path = DrugReferenceTestSupport.copyDatasetToAppData(FIXTURE, "omeprazole-conflated.json", created);
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_SOURCE_FORMAT,
			DrugSafetySettings.DRUG_REFERENCE_SOURCE_DDINTER);
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH, path);
		return DrugReferenceTestSupport.validator(new DrugReferenceService());
	}

	protected static PatientClinicalContext context(PatientClinicalContext.ActiveDrugOrder... orders) {
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		return DrugReferenceTestSupport.ctx(44, null, names, null, null, null, Arrays.asList(orders));
	}
}
