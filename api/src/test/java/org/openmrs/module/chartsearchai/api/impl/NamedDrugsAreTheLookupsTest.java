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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's own part of the drugs its reader names (ADR Decision 844). The reader's {@code namedDrugs} is
 * {@link QuestionSubstanceTerms#findImpliedByQuestion}: the drug-safety side's own lookup,
 * {@link DrugReferenceService#findImpliedByQuery}, with the rows chartsearchai's terms name added where a question holds
 * one. No question a test of the side asks holds one, so over the shipped knowledge base the reader names exactly what
 * the lookup finds in each of them, and a term read into any of them fails its case here. The side's own tests pin
 * the lookup.
 */
@ExtendWith(KeptRequests.class)
public class NamedDrugsAreTheLookupsTest {

	private static final String QUESTIONS = "/drug-safety-test-questions.txt";

	private static DrugReferenceService shipped;

	/** The shipped knowledge base, loaded once for the whole class. */
	private static DrugReferenceService shipped() {
		if (shipped == null) {
			shipped = DrugReferenceTestSupport.shippedServiceWithGroups();
		}
		return shipped;
	}

	static List<String> questions() throws IOException {
		List<String> questions = new ArrayList<String>();
		try (InputStream in = NamedDrugsAreTheLookupsTest.class.getResourceAsStream(QUESTIONS)) {
			assertNotNull(in, QUESTIONS);
			BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				if (!line.isEmpty() && !line.startsWith("#")) {
					questions.add(line);
				}
			}
		}
		return questions;
	}

	@ParameterizedTest
	@MethodSource("questions")
	public void theReaderNamesWhatTheLookupFinds(String question) {
		DrugReferenceService service = shipped();
		DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading(question)),
			DrugReferenceTestSupport.ctx(60, null, null, null, null, null));

		KeptRequests.assertMade(1);
		assertEquals(service.findImpliedByQuery(question), new ArrayList<DrugReference>(KeptRequests.made(0).namedDrugs()),
			"the drugs the reader names in a question that holds none of chartsearchai's terms");
	}
}
