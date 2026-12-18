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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DdiDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.RuleTokenAliasOrderMatchingTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's case of the defect {@code RuleTokenAliasOrderMatchingTest} describes: the prompt text the
 * injector promotes agrees with the chip.
 *
 * <p>Every case runs the real pipeline — a verbatim KB slice through the real
 * {@link DdiDrugReferenceSource}, then the real {@link DrugReferenceInjector#injectRecords} — with GP reads on
 * their no-context defaults (severity floor {@code minor}).
 *
 * <p>Its reading cases each run a test of {@code RuleTokenAliasOrderMatchingTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class RuleTokenAliasOrderMatchingChartTest extends RuleTokenAliasOrderMatchingTestSupport {

	@Test
	public void thePromotedPromptTextAgreesWithTheChip() throws IOException {
		// The join has two callers — the chip decision here and the prompt-promotion predicate in
		// DrugReferenceInjector.orderedInteractionNotes — and issue #136 requires it stay ONE join, or
		// the chip names a partner the rendered reference record never promoted and the model answers
		// from a record that omits the interaction the clinician is being shown. Real injector over the
		// real fixture, with the real validator behind it.
		DrugReferenceService service = service();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		PatientChart chart = injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
				onOrders("Acetylsalicylic acid"), WARFARIN_QUESTION);

		String reference = DrugReferenceChartTestSupport.injectedReference(chart).getText();
		assertTrue(reference.contains("Interactions: aspirin (Major"),
				"the promoted segment must lead with the partner the chip names, was: " + reference);
	}

	/**
	 * The reading case of
	 * {@code RuleTokenAliasOrderMatchingTest.oneCombinationOrderUnderALocalizedNameDoesNotInteractWithItself}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneCombinationOrderUnderALocalizedNameDoesNotInteractWithItself() throws IOException {
		DrugSafetyValidator validator = validator();
		String combination = "Simvastatine et clarithromycine 500mg";
		validator.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(combination), null,
						null, null, Collections.singletonList(
								DrugReferenceTestSupport.activeOrder("order-combination", combination))));

		validator.validate("", KeptRequests.keep(reading(SCREENING_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Simvastatine 20mg", "Clarithromycine Co 500mg"),
						null, null, null, Arrays.asList(
								DrugReferenceTestSupport.activeOrder("order-1", "Simvastatine 20mg"),
								DrugReferenceTestSupport.activeOrder("order-2", "Clarithromycine Co 500mg"))));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code RuleTokenAliasOrderMatchingTest.aPairBetweenTwoLocalizedOrderNamesIsScreenedWithoutPerOrderStructure}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPairBetweenTwoLocalizedOrderNamesIsScreenedWithoutPerOrderStructure() throws IOException {
		validator().validate("", KeptRequests.keep(reading(SCREENING_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Simvastatine 20mg", "Clarithromycine Co 500mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
