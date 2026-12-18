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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SubstanceCandidateSetTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code SubstanceCandidateSetTest} describes: what reaches the prompt as a
 * citable record.
 */
public class SubstanceCandidateSetChartTest extends SubstanceCandidateSetTestSupport {

	@Test
	public void theInjectedReferenceRecordsCarryOnlyTheSubstancesTheQuestionNames() throws IOException {
		// The other consumer of the prose leg (DrugReferenceInjector.matchingEntries): a superset put a
		// citable reference record about the ester into the prompt as well, which no chip stood behind.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> references = DrugReferenceChartTestSupport
				.injectedReferences(injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Dexamethasone"), null),
						"Is hydrocortisone safe for her?"));

		// On the TEXT, not on the mappings: RecordMapping defines no toString, so a containment assertion
		// over the list itself reads identity hashes and can never fail.
		List<String> texts = new ArrayList<String>();
		for (RecordMapping reference : references) {
			texts.add(reference.getText());
		}
		assertEquals(1, texts.size(),
				"one question word is one reference record, not one per substance sharing an alias, was: "
						+ texts);
		assertTrue(texts.get(0).startsWith("Drug reference — Hydrocortisone "),
				"and it is the substance the question named, was: " + texts.get(0));
		assertFalse(texts.toString().contains("Hydrocortisone butyrate"), "was: " + texts);
	}
}
