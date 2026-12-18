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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DdiDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyDiacriticOrderNameTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's case of the fold {@code DrugSafetyDiacriticOrderNameTest} describes: an accented order name is
 * still substantiated by an unaccented chart record — the chart reconciliation, where the accented name is the
 * NEEDLE inside a rendered record.
 *
 * <p>Its scenario runs the real pipeline: a KB slice parsed by the real {@link DdiDrugReferenceSource}, the real
 * {@link DrugReferenceInjector#injectRecords} with the real {@code validate} set on it, GP reads on their no-context
 * defaults (so the severity floor is the production {@code minor}, which filters the {@code Unknown} rows this slice
 * carries verbatim).
 *
 * <p>Its reading cases each run a test of {@code DrugSafetyDiacriticOrderNameTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyDiacriticOrderNameChartTest extends DrugSafetyDiacriticOrderNameTestSupport {

	@Test
	public void anAccentedOrderNameIsStillSubstantiatedByAnUnaccentedChartRecord() throws IOException {
		// The third call site of the same boundary scan, and the reason the fold is applied to BOTH
		// operands rather than to the haystack alone: PatientClinicalContext.ActiveDrugOrder.namedIn
		// looks for the patient's own order name INSIDE a rendered chart record, so here the accented
		// string is the NEEDLE. The divergence staged below is reachable, not hypothetical — querystore
		// indexed the drug-order record in one locale while the safety layer read the order in another,
		// and the same order really does read "Dexamethasone" in en and "Dexaméthasone" in fr on the
		// 3.7.1 standalone. What a missed match costs here is not a missing chip but a spurious
		// record: the reconciliation would call a substantiated order unrepresented and inject a
		// second citable line for the one prescription (issue #118).
		DrugReferenceService service = diacriticService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Dexaméthasone"), null, null, null,
				Collections.singletonList(DrugReferenceTestSupport.activeOrder(
						"11111111-aaaa-bbbb-cccc-222222222222", "Dexaméthasone")));
		PatientChart chart = DrugReferenceChartTestSupport.chartOf(DrugReferenceChartTestSupport.drugOrderRecord(
				1, "a-different-order-uuid", "Dexamethasone. Dose: 4 Milligram Oral Once daily"));

		PatientChart result = injector.injectRecords(chart, context, "what are her active medications?");

		long injectedOrders = result.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.RESOURCE_TYPE_ACTIVE_DRUG_ORDER
						.equals(m.getResourceType()))
				.count();
		assertEquals(0, injectedOrders,
				"the chart record names this order in the other locale's spelling, so it substantiates "
						+ "it and nothing may be injected: " + result.getText());
	}

	/**
	 * The reading case of {@code DrugSafetyDiacriticOrderNameTest.accentedOrderNamesAreScreenedAgainstEachOther}
	 * (ADR Decision 844).
	 */
	@Test
	public void accentedOrderNamesAreScreenedAgainstEachOther() throws IOException {
		DrugSafetyValidator validator = validator();
		String screeningQuestion = "Are there any interactions between her medications?";

		validator.validate("", KeptRequests.keep(reading(screeningQuestion)),
				onOrders("Dexamethasone Injection vial 8mg", "Levofloxacin"));

		validator.validate("", KeptRequests.keep(reading(screeningQuestion)),
				onOrders("Dexaméthasone", "Lévofloxacine"));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}
}
