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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.CoMedicationResolutionPerPassTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's reading cases of {@code CoMedicationResolutionPerPassTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class CoMedicationResolutionPerPassChartTest extends CoMedicationResolutionPerPassTestSupport {

	/**
	 * A copy of {@code CoMedicationResolutionPerPassTest.attributableToOrders} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static int attributableToOrders(DrugSafetyValidator validator, SweepCountingService service,
			PatientClinicalContext withOrders, PatientClinicalContext noOrders, String question) {
		service.sweeps = 0;
		validator.validate("", KeptRequests.keep(reading(question)), withOrders);
		int withOrdersSweeps = service.sweeps;
		service.sweeps = 0;
		validator.validate("", KeptRequests.keep(reading(question)), noOrders);
		return withOrdersSweeps - service.sweeps;
	}

	/**
	 * The reading case of
	 * {@code CoMedicationResolutionPerPassTest.theCoMedicationResolutionDoesNotGrowWithTheDrugsInPlay}
	 * (ADR Decision 844).
	 */
	@Test
	public void theCoMedicationResolutionDoesNotGrowWithTheDrugsInPlay() {
		SweepCountingService service = service();
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(service);
		PatientClinicalContext withOrders = chartWithOrders();
		PatientClinicalContext noOrders = DrugReferenceTestSupport.ctx(60, 70.0, null, null, null, null);

		for (int drugs = 1; drugs <= IN_PLAY.size(); drugs++) {
			String question = questionNaming(drugs);

			service.sweeps = 0;
			validator.validate("", KeptRequests.measure(reading(question), () -> service.sweeps), withOrders);

			service.sweeps = 0;
			validator.validate("", KeptRequests.measure(reading(question), () -> service.sweeps), noOrders);
		}

		KeptRequests.assertMade(10);
		// Over the reader's own share of the dataset sweeps, the host's relation: what her orders add to it does not
		// grow with the drugs in play (issue #256). When this case was written they added none: at every drug count
		// the reader swept as often with her orders as without.
		int readerShareOfHerOrdersAtOneDrug = KeptRequests.share(0) - KeptRequests.share(1);
		for (int pass = 2; pass < 10; pass += 2) {
			assertEquals(readerShareOfHerOrdersAtOneDrug, KeptRequests.share(pass) - KeptRequests.share(pass + 1),
				"the sweeps her orders cost the reader grew with the drugs in play (issue #256)");
		}
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(2).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(3).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(4).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(5).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(6).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(7).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(8).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(9).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code CoMedicationResolutionPerPassTest.aQuestionPuttingNoSubstanceInPlayDoesNotResolveTheChartAtAll}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionPuttingNoSubstanceInPlayDoesNotResolveTheChartAtAll() {
		SweepCountingService service = service();
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(service);
		PatientClinicalContext withOrders = chartWithOrders();
		PatientClinicalContext noOrders = DrugReferenceTestSupport.ctx(60, 70.0, null, null, null, null);

		validator.validate("", KeptRequests.keep(reading(NAMES_NO_DRUG)), withOrders);

		attributableToOrders(validator, service, withOrders, noOrders, NAMES_NO_DRUG);

		attributableToOrders(validator, service, withOrders, noOrders, questionNaming(1));

		KeptRequests.assertMade(5);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(2).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(2).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code CoMedicationResolutionPerPassTest.twoSubjectsSharingOneResolutionAreChippedExactlyAsTheyWereWhenEachResolvedItsOwn}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoSubjectsSharingOneResolutionAreChippedExactlyAsTheyWereWhenEachResolvedItsOwn() {
		DrugReferenceTestSupport.validator(service())
				.validate("", KeptRequests.keep(reading(questionNaming(2))), chartWithOrders());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
