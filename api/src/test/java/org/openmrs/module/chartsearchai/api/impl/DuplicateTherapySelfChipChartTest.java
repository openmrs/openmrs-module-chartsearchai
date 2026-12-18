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
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DuplicateTherapySelfChipTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * chartsearchai's reading cases of {@code DuplicateTherapySelfChipTest}: each runs one of its tests as that test runs,
 * and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DuplicateTherapySelfChipChartTest extends DuplicateTherapySelfChipTestSupport {

	/** A copy of {@code DuplicateTherapySelfChipTest.chips} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> chips(String question, PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport.besideTheProposedDrugAlreadyOrdered(
				DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
						.validate("", KeptRequests.keep(reading(question)), context));
	}

	/**
	 * The reading case of {@code DuplicateTherapySelfChipTest.aDrugIsNotReportedAsDuplicatingThePatientsOwnOrderOfIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugIsNotReportedAsDuplicatingThePatientsOwnOrderOfIt() throws IOException {
		chips("Is it safe to give omeprazole?", omeprazoleOrder());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DuplicateTherapySelfChipTest.aDifferentSubstanceSharingThatRowsCodeStillRaisesTheChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDifferentSubstanceSharingThatRowsCodeStillRaisesTheChip() throws IOException {
		chips("Is it safe to give esomeprazole?", omeprazoleOrder());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DuplicateTherapySelfChipTest.theSkipIsPerPartnerSoASecondOrderInTheSameClassKeepsItsChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void theSkipIsPerPartnerSoASecondOrderInTheSameClassKeepsItsChip() throws IOException {
		Set<String> pantoprazoleCodes = DrugReferenceTestSupport.set("A02BC02");
		Set<String> pantoprazoleNames = DrugReferenceTestSupport.set("Pantoprazole 40mg");
		Set<String> omeprazoleCodes = DrugReferenceTestSupport.set(OMEPRAZOLE_ORDER_CODE);
		Set<String> omeprazoleNames = DrugReferenceTestSupport.set("Omeprazole 20mg");
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Omeprazole 20mg", "Pantoprazole 40mg"),
				DrugReferenceTestSupport.set(OMEPRAZOLE_ORDER_CODE, "A02BC02"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-uuid-185d", "Omeprazole 20mg",
								omeprazoleNames, omeprazoleCodes),
						DrugReferenceTestSupport.activeOrder("order-uuid-185e", "Pantoprazole 40mg",
								pantoprazoleNames, pantoprazoleCodes)));

		chips("Is it safe to give omeprazole?", context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DuplicateTherapySelfChipTest.whichOrderNAMESAPartnerDoesNotDependOnTheOrderOfTheCodes}
	 * (ADR Decision 844).
	 */
	@Test
	public void whichOrderNAMESAPartnerDoesNotDependOnTheOrderOfTheCodes() throws IOException {
		Set<String> combinationNames = DrugReferenceTestSupport.set("Isoniazid / Rifapentine");
		Set<String> plainNames = DrugReferenceTestSupport.set("Rifapentine 150mg");
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-uuid-185g", "Isoniazid / Rifapentine",
						combinationNames, DrugReferenceTestSupport.set("J04AB05")),
				DrugReferenceTestSupport.activeOrder("order-uuid-185h", "Rifapentine 150mg", plainNames,
						DrugReferenceTestSupport.set("J04AB05", "J04AC51")));
		Set<String> names = DrugReferenceTestSupport.set("Isoniazid / Rifapentine", "Rifapentine 150mg");

		chips("Is it safe to give isoniazid?",
				DrugReferenceTestSupport.ctx(60, null, names,
						DrugReferenceTestSupport.set("J04AC51", "J04AB05"), null, null, orders));

		chips("Is it safe to give isoniazid?",
				DrugReferenceTestSupport.ctx(60, null, names,
						DrugReferenceTestSupport.set("J04AB05", "J04AC51"), null, null, orders));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DuplicateTherapySelfChipTest.norOnTheOrderTheORDERSListHappensToPutFirst}
	 * (ADR Decision 844).
	 */
	@Test
	public void norOnTheOrderTheORDERSListHappensToPutFirst() throws IOException {
		Set<String> both = ISONIAZID_RIFAPENTINE_ORDER_CODES;
		PatientClinicalContext.ActiveDrugOrder combination = DrugReferenceTestSupport.activeOrder(
				"order-uuid-185i", "Isoniazid / Rifapentine",
				DrugReferenceTestSupport.set("Isoniazid / Rifapentine"), both);
		PatientClinicalContext.ActiveDrugOrder plain = DrugReferenceTestSupport.activeOrder(
				"order-uuid-185j", "Rifapentine 150mg",
				DrugReferenceTestSupport.set("Rifapentine 150mg"), both);
		Set<String> names = DrugReferenceTestSupport.set("Isoniazid / Rifapentine", "Rifapentine 150mg");

		chips("Is it safe to give isoniazid?",
				DrugReferenceTestSupport.ctx(60, null, names, both, null, null,
						Arrays.asList(combination, plain)));

		chips("Is it safe to give isoniazid?",
				DrugReferenceTestSupport.ctx(60, null, names, both, null, null,
						Arrays.asList(plain, combination)));

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DuplicateTherapySelfChipTest.anOrderKnownOnlyByACodeTheRowItselfPublishesIsStillSkipped}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderKnownOnlyByACodeTheRowItselfPublishesIsStillSkipped() throws IOException {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null, null,
				DrugReferenceTestSupport.set(ESOMEPRAZOLE_CODE), null, null);

		chips("Is it safe to give omeprazole?", context);

		chips("Is it safe to give esomeprazole?", context);

		chips("Is it safe to give pantoprazole?", context);

		KeptRequests.assertMade(3);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
