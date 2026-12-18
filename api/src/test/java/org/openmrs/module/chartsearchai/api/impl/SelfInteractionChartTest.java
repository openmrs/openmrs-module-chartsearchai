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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SelfInteractionTestSupport;

/**
 * chartsearchai's case of the defect {@code SelfInteractionTest} describes: the drug listed as its own partner
 * inside its own injected reference record.
 *
 * <p>Its reading cases each run a test of {@code SelfInteractionTest} as that test runs, and assert what the reader
 * answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class SelfInteractionChartTest extends SelfInteractionTestSupport {

	@Test
	public void theInjectedReferenceRecordDoesNotListTheDrugAsItsOwnPartner() throws IOException {
		// The other prompt surface. render() writes every interaction row as "label (note)", so a
		// self-pair put the drug's own name in its own Interactions: list — a reference record telling
		// the model that lidocaine interacts with lidocaine.
		String text = DrugReferenceChartTestSupport
				.injectedReference(DrugReferenceChartTestSupport
						.injector(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
						.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
								DrugReferenceTestSupport.ctx(60, null, null, null, null, null),
								"Is it safe to give lidocaine?"))
				.getText();

		assertTrue(text.startsWith("Drug reference — Lidocaine"), "was: " + text);
		String interactions = text.substring(text.indexOf("Interactions:"));
		assertFalse(interactions.contains("lidocaine ("),
				"the record must not list the drug as its own interaction partner, was: " + interactions);
	}

	/**
	 * The reading case of {@code SelfInteractionTest.aPatientOnTheDrugIsNotWarnedAboutItInteractingWithItself}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPatientOnTheDrugIsNotWarnedAboutItInteractingWithItself() throws IOException {
		DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.validate("", KeptRequests.keep(reading("Is it safe to give botulinum toxin type A?")),
						DrugReferenceTestSupport.ctx(60, null,
								DrugReferenceTestSupport.set("Botulinum toxin type A 100 units"), null,
								null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code SelfInteractionTest.aPatientOnOneRouteVariantIsNotWarnedAboutTheSubstanceInteractingWithItself}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPatientOnOneRouteVariantIsNotWarnedAboutTheSubstanceInteractingWithItself()
			throws IOException {
		DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.validate("", KeptRequests.keep(reading("Is it safe to give lidocaine?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Lidocaine 2% injection"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code SelfInteractionTest.aSelfPairSurvivesOnTheIdLegWhenTheRowPublishesNoSubstanceName}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSelfPairSurvivesOnTheIdLegWhenTheRowPublishesNoSubstanceName() throws IOException {
		DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddiFixtureService(UNNAMED_SUBSTANCE_FIXTURE))
				.validate("", KeptRequests.keep(reading("Is it safe to give liotrix?")), DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Liotrix 60mcg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
