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

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.AmbiguousBrandNamedOrderTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's case of the defect {@code AmbiguousBrandNamedOrderTest} describes: what reaches the prompt as a
 * citable record.
 *
 * <p>Every case drives the real {@code DrugSafetyValidator.validate} and the real
 * {@code DrugReferenceInjector.injectRecords} over the dataset the module SHIPS, because the
 * population is the shipped knowledge base's own brand table. Nothing driven over the shipped file
 * asserts rendered chip or record TEXT for that reason ({@code DrugReferenceTestSupport.shippedEntries()}'
 * own rule): those assertions are emptiness and non-emptiness.
 *
 * <p>Its reading cases each run a test of {@code AmbiguousBrandNamedOrderTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class AmbiguousBrandNamedOrderChartTest extends AmbiguousBrandNamedOrderTestSupport {

	@Test
	public void noSuchFindingReachesThePromptAsCitableEvidence() {
		// The cost of the defect, and why a redundant chip is not all it was: renderFinding copies the
		// chip's sentence into a safety_finding record carrying the withholding clause, so the model
		// reads a prescription the chart does not record as this module's own established fact.
		DrugReferenceService service = shippedService();
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), unmappedOrder(AMBIGUOUS_BRANDS[0][0]),
				AMBIGUOUS_BRANDS[0][1]);

		assertEquals(Collections.<String> emptyList(), DrugReferenceChartTestSupport.findingTexts(chart),
				"no finding may be injected for a drug the patient's one prescription may itself be");
		assertFalse(DrugReferenceChartTestSupport.injectedReferences(chart).isEmpty(),
				"while the asked-about drug's own reference record is still injected");
	}

	/**
	 * The reading case of
	 * {@code AmbiguousBrandNamedOrderTest.aBrandTheDataFilesUnderOneSubstanceIsThatSubstancesPrescription}
	 * (ADR Decision 844).
	 */
	@Test
	public void aBrandTheDataFilesUnderOneSubstanceIsThatSubstancesPrescription() {

		shippedValidator().validate("", KeptRequests.keep(reading("Can I give her esomeprazole?")),
				unmappedOrder("Nexium 40mg"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code AmbiguousBrandNamedOrderTest.anUnmappedCombinationSpellingBothItsSubstancesStillReportsTheOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnmappedCombinationSpellingBothItsSubstancesStillReportsTheOther() throws Exception {
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport
						.fixtureEntries(DrugReferenceTestSupport.PARTIAL_ORDER_COVERAGE)));
		String display = "Metronidazole and secnidazole";

		validator.validate("", KeptRequests.keep(reading("Is it safe to give metronidazole?")), unmappedOrder(display));

		validator.validate("", KeptRequests.keep(reading("Is it safe to give secnidazole?")), unmappedOrder(display));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code AmbiguousBrandNamedOrderTest.aBrandNamedOrderTheDictionaryDIDMapIsGovernedByItsCodeAndNotByThisRule}
	 * (ADR Decision 844).
	 */
	@Test
	public void aBrandNamedOrderTheDictionaryDIDMapIsGovernedByItsCodeAndNotByThisRule() {
		Set<String> names = DrugReferenceTestSupport.set("Nexium 40mg");
		Set<String> codes = new LinkedHashSet<String>(Collections.singleton("A02BC05"));
		PatientClinicalContext mapped = DrugReferenceTestSupport.ctx(60, null, names, codes, null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-uuid-392b", "Nexium 40mg",
						names, codes)));

		shippedValidator().validate("", KeptRequests.keep(reading("Can I give her esomeprazole?")), mapped);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}
}
