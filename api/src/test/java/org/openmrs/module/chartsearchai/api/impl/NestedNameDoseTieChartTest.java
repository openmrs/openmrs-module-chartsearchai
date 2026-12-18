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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.NestedNameDoseTieTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code NestedNameDoseTieTest}: each runs one of its tests as that test runs, and
 * asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class NestedNameDoseTieChartTest extends NestedNameDoseTieTestSupport {

	/** A copy of {@code NestedNameDoseTieTest.validate} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> validate(String answer) throws Exception {
		return validate(answer, QUESTION);
	}

	/** A copy of {@code NestedNameDoseTieTest.validate} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> validate(String answer, String question) throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(FIXTURE));
		return DrugReferenceTestSupport.validator(service).validate(answer, KeptRequests.keep(reading(question)),
				DrugReferenceTestSupport.ctx(30, 70.0, null, null, null, null));
	}

	/**
	 * The reading case of
	 * {@code NestedNameDoseTieTest.aSubstanceTheClauseAlsoNamesOnItsOwnKeepsTheDoseTheContainerSitsNearer}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSubstanceTheClauseAlsoNamesOnItsOwnKeepsTheDoseTheContainerSitsNearer()
			throws Exception {
		validate(NAMED_NESTED_AND_INDEPENDENTLY);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}
}
