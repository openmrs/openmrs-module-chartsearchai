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
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.InteractionRouteVariantTestSupport;

/**
 * chartsearchai's case of the defect {@code InteractionRouteVariantTest} describes: one chip is one citable
 * record in the prompt, not one per route variant.
 *
 * <p>Its reading cases each run a test of {@code InteractionRouteVariantTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class InteractionRouteVariantChartTest extends InteractionRouteVariantTestSupport {

	@Test
	public void eachCollapsedChipIsInjectedIntoThePromptExactlyOnce() throws IOException {
		// The other half of a chip (issue #110): every chip is injected as a numbered, citable
		// safety-finding record, so N duplicate chips were N near-identical records in the context window
		// too. Real injector wired to the real validator, so the record count follows the chips.
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<?> findings = DrugReferenceChartTestSupport.injectedFindings(injector.injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Diclofenac 50mg"),
						null, null, null),
				"Is it safe to give hydrocortisone?"));

		assertEquals(1, findings.size(),
				"one chip is one citable record, not one per route variant, was: " + findings);
	}

	/**
	 * The reading case of {@code InteractionRouteVariantTest.severityStillOutranksTheRoutePreference}
	 * (ADR Decision 844).
	 */
	@Test
	public void severityStillOutranksTheRoutePreference() throws IOException {
		DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport
						.ddiFixtureService(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS))
				.validate("", KeptRequests.keep(reading("Is it safe to give sirolimus?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Lapatinib 250mg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code InteractionRouteVariantTest.twoDistinctSubstancesTheKbFilesUnderOneSubstanceNameStayTwoChips}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoDistinctSubstancesTheKbFilesUnderOneSubstanceNameStayTwoChips() throws IOException {
		validator().validate("",
				KeptRequests.keep(reading("Is it safe to give omeprazole or esomeprazole?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Kanamycin 500mg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code InteractionRouteVariantTest.differentPartnersSharingOneMechanismAreOneChipNamingBoth}
	 * (ADR Decision 844).
	 */
	@Test
	public void differentPartnersSharingOneMechanismAreOneChipNamingBoth() throws IOException {
		validator().validate("", KeptRequests.keep(reading("Is it safe to give hydrocortisone?")),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Diclofenac 50mg", "Ketorolac 10mg"), null, null,
						null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
