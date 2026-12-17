/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * What a caller that asks the check nothing gets from it (ADR Decision 837). {@link SafetyCheckRequest#NOTHING_ASKED}
 * covers none of her records and asks nothing of her medications, so the check screens what the response names and
 * raises nothing about her chart that the response is not about. Each case drives the check over a chart that a
 * request asking about her medications reports on, so a "nothing asked" that came to ask something would change it:
 * covering her orders, her allergy records or her condition records, words naming one of them, asking only whether she
 * is allergic to one thing, or asking only about her interactions. Whether to screen her orders against each other is
 * held by {@code StandingChartAlertsTest}, whose surface screens her chart under this request. The rest act only where
 * this request does not reach: the answers about the drugs a request names (whether it proposes them, lists them as
 * hers, gives them together, their companions, a product asked of) on named drugs, and whether a screen is asked of a
 * group of hers on a screen it asks.
 */
public class NothingAskedRequestTest {

	private static final String ABOUT_SOMETHING_ELSE = "Her most recent blood pressure is 120/80 mmHg.";

	private static DrugSafetyValidator validator() {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService());
	}

	private static List<SafetyWarning> contraindications(String answer, SafetyCheckRequest.Maker request,
			PatientClinicalContext chart) {
		return DrugReferenceTestSupport.contraindications(validator().validate(answer, request, chart));
	}

	@Test
	public void aResponseAboutSomethingElseRaisesNothingAboutHerPrescriptionAndHerAllergy() {
		PatientClinicalContext chart = DrugReferenceTestSupport.prescribedIbuprofenChart(
			DrugReferenceTestSupport.set("ibuprofen"), null);
		assertEquals(1,
				contraindications("", asked("What are her current medications?").coveringHerActiveOrders(),
				chart).size(), "precondition: asked about her medications, the chart's own contraindication is raised");

		List<SafetyWarning> raised = contraindications(ABOUT_SOMETHING_ELSE, SafetyCheckRequest.NOTHING_ASKED, chart);
		assertEquals(0, raised.size(), "asked nothing, a response about her blood pressure carries nothing about her "
				+ "prescription or her allergy: " + raised);
	}

	@Test
	public void aResponseAboutSomethingElseRaisesNothingAboutHerPrescriptionAndHerCondition() {
		PatientClinicalContext chart = DrugReferenceTestSupport.prescribedIbuprofenChart(null,
			DrugReferenceTestSupport.set("peptic ulcer"));
		assertEquals(1,
				contraindications("", asked("What are her current medications?").coveringHerActiveOrders(),
				chart).size(), "precondition: asked about her medications, the chart's own contraindication is raised");

		List<SafetyWarning> raised = contraindications(ABOUT_SOMETHING_ELSE, SafetyCheckRequest.NOTHING_ASKED, chart);
		assertEquals(0, raised.size(), "asked nothing, a response about her blood pressure carries nothing about her "
				+ "prescription or her condition: " + raised);
	}

	@Test
	public void aContraindicationOfADrugSheTakesThatTheResponseNamesStaysAboutThatMedication() {
		PatientClinicalContext chart = DrugReferenceTestSupport.prescribedIbuprofenChart(
			DrugReferenceTestSupport.set("ibuprofen"), null);

		List<SafetyWarning> raised = contraindications("She continues on ibuprofen 400 mg three times daily.",
			SafetyCheckRequest.NOTHING_ASKED, chart);
		assertEquals(1, raised.size(), "the drug the response names is screened against her allergy: " + raised);
		assertTrue(raised.get(0).isAboutACurrentMedication(), "it is about the medication she takes: " + raised);
		assertFalse(raised.get(0).isAboutAnotherOfHerMedications(),
			"asked nothing, it is not drawn apart as a finding about another of her medications: " + raised);
	}
}
