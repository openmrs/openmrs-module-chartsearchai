/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS, LLC.  All Rights Reserved.
 */
package org.openmrs.module.chartsearchai.api.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.ConditionMediatedFindingTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * chartsearchai's cases of the derived tier {@code ConditionMediatedFindingTest} describes: the record a
 * {@code condition-mediated} finding reaches the prompt as.
 *
 * <p>The arrangement #359's row E poses is one the pairwise screen cannot reach: DDInter rates metformin against
 * stavudine and against lamivudine {@code Unknown}, with no mechanism text, below the default severity floor. Every
 * case runs the real validator over the shipped knowledge base.
 *
 * <p>Its reading cases each run a test of {@code ConditionMediatedFindingTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ConditionMediatedFindingChartTest extends ConditionMediatedFindingTestSupport {

	/**
	 * The record of a condition-mediated finding says it has no severity ONCE: its detail already ends
	 * on {@code DrugSafetyValidator.CONDITION_MEDIATED_PROVENANCE}, so the sentence every other unrated
	 * finding's record gains (issue #402, {@code DrugReferenceInjector.FINDING_NO_SEVERITY}) is not
	 * appended to it as well.
	 */
	@Test
	public void theInjectedRecordSaysItHasNoSeverityOnce() {
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shippedService()).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), onOrders("Stavudine", "Lamivudine"), "Can I give metformin?");

		List<String> records = new ArrayList<String>();
		for (String finding : DrugReferenceChartTestSupport.findingTexts(chart)) {
			if (finding.contains(DISCLAIMER)) {
				records.add(finding);
			}
		}
		assertEquals(1, records.size(), "precondition: the condition-mediated finding reached the prompt: "
				+ DrugReferenceChartTestSupport.findingTexts(chart));
		String record = records.get(0);
		assertTrue(record.contains("this finding has no severity of its own"),
				"precondition: the detail's own statement of it: " + record);
		assertFalse(record.contains(DrugReferenceInjector.FINDING_NO_SEVERITY.trim()),
				"and not the other unrated findings' sentence beside it: " + record);
	}

	@Test
	public void theInjectedFindingIsACautionAndNotAReasonToWithhold() {
		// ADR Decision 111, after Decision 86: a derived chain is not a rating of the pair — a text match
		// over two drug-disease rows found it — so it is a caution, the weakest claim this layer makes.
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shippedService()).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), onOrders("Stavudine", "Lamivudine"),
				"Can I give metformin?");

		List<String> derived = new ArrayList<String>();
		for (String text : DrugReferenceChartTestSupport.findingTexts(chart)) {
			if (text.contains(DISCLAIMER)) {
				derived.add(text);
			}
		}
		assertEquals(1, derived.size(), DrugReferenceChartTestSupport.findingTexts(chart).toString());
		assertTrue(derived.get(0).contains(DrugReferenceInjector.STRENGTH_CAUTION.trim()), derived.get(0));
		assertFalse(derived.get(0).contains(DrugReferenceInjector.STRENGTH_WITHHOLD.trim()), derived.get(0));
	}

	@Test
	public void aFindingAboutADrugTheChartHoldsOnlyAsAnEndedOrderStatesTheEndedOrderCaution() {
		// Issue #472: every drug-in-play chip is stamped when its drug is one the chart records only as an
		// order no longer in force, and the finding then states the ended-order caution rather than the
		// proposal one. The derived chip is raised in that arm, so it is stamped like the others.
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shippedService()).injectRecords(
			DrugReferenceChartTestSupport.chartOf(DrugReferenceChartTestSupport.drugOrderRecord(1, "Metformin 500mg",
				Boolean.FALSE, new java.util.Date(1767225600000L))),
			onOrders("Stavudine"), "Does metformin interact with her medications?");

		List<String> derived = new ArrayList<String>();
		for (String text : DrugReferenceChartTestSupport.findingTexts(chart)) {
			if (text.contains(DISCLAIMER)) {
				derived.add(text);
			}
		}
		assertEquals(1, derived.size(), DrugReferenceChartTestSupport.findingTexts(chart).toString());
		assertTrue(derived.get(0).endsWith(DrugReferenceInjector.STRENGTH_CAUTION_ENDED_ORDER.trim()),
				"a drug held only as an ended order states the ended-order caution: " + derived.get(0));
	}

	@Test
	public void theCauseSidesFindingAboutAnEndedOrderStatesTheEndedOrderCautionToo() {
		// The other direction's chip is built at its own call site, so it needs its own case: the drug in
		// play is the CAUSE here (stavudine, held only as an ended order) and the rated partner is active.
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(shippedService()).injectRecords(
			DrugReferenceChartTestSupport.chartOf(DrugReferenceChartTestSupport.drugOrderRecord(1, "Stavudine 30mg",
				Boolean.FALSE, new java.util.Date(1767225600000L))),
			onOrders("Metformin"), "Does stavudine interact with her medications?");

		List<String> derived = new ArrayList<String>();
		for (String text : DrugReferenceChartTestSupport.findingTexts(chart)) {
			if (text.contains(DISCLAIMER)) {
				derived.add(text);
			}
		}
		assertEquals(1, derived.size(), DrugReferenceChartTestSupport.findingTexts(chart).toString());
		assertTrue(derived.get(0).contains("The DDInter drug-disease note of Stavudine"),
				"precondition: the cause-side chip: " + derived.get(0));
		assertTrue(derived.get(0).endsWith(DrugReferenceInjector.STRENGTH_CAUTION_ENDED_ORDER.trim()),
				"a drug held only as an ended order states the ended-order caution: " + derived.get(0));
	}

	/**
	 * A copy of {@code ConditionMediatedFindingTest.conditionMediated} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<SafetyWarning> conditionMediated(String question, PatientClinicalContext context) {
		return DrugReferenceTestSupport.ofType(
				DrugReferenceTestSupport.validator(shippedService()).validate("", KeptRequests.keep(reading(question)), context), TYPE);
	}

	/**
	 * The reading case of
	 * {@code ConditionMediatedFindingTest.aChainAboutADrugInPlayThatIsHerOwnOrderIsAboutACurrentMedication}
	 * (ADR Decision 844).
	 */
	@Test
	public void aChainAboutADrugInPlayThatIsHerOwnOrderIsAboutACurrentMedication() {
		conditionMediated("Can I give metformin?",
				onOrders("Metformin", "Stavudine", "Lamivudine"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code ConditionMediatedFindingTest.theChainIsFoundFromTheCauseSideToo} (ADR Decision 844).
	 */
	@Test
	public void theChainIsFoundFromTheCauseSideToo() {
		conditionMediated("Can I give stavudine?", onOrders("Metformin"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code ConditionMediatedFindingTest.aChainWhoseRatedSideIsBelowMajorIsNotStated}
	 * (ADR Decision 844).
	 */
	@Test
	public void aChainWhoseRatedSideIsBelowMajorIsNotStated() {
		conditionMediated("Can I give didanosine?", onOrders("Metformin"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code ConditionMediatedFindingTest.aPrescriptionWhoseDisplayNamesNoSubstanceIsAttributedToTheSubstanceItIs}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPrescriptionWhoseDisplayNamesNoSubstanceIsAttributedToTheSubstanceItIs() {
		java.util.Set<String> names = DrugReferenceTestSupport.set("Metbrand");
		java.util.Set<String> codes = DrugReferenceTestSupport.set("A10BA02");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null, names, codes, null, null,
			Arrays.asList(DrugReferenceTestSupport.activeOrder("order-metbrand", "Metbrand", names, codes)));

		conditionMediated("Can I give stavudine?", chart);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code ConditionMediatedFindingTest.aCoMemberPrescriptionWhoseDisplayNamesNoSubstanceIsAttributedToTheSubstanceItIsToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCoMemberPrescriptionWhoseDisplayNamesNoSubstanceIsAttributedToTheSubstanceItIsToo() {
		java.util.Set<String> names = DrugReferenceTestSupport.set("Metbrand", "Stavbrand");
		java.util.Set<String> codes = DrugReferenceTestSupport.set("A10BA02", "J05AF04");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null, names, codes, null, null,
			Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-metbrand", "Metbrand",
					DrugReferenceTestSupport.set("Metbrand"), DrugReferenceTestSupport.set("A10BA02")),
				DrugReferenceTestSupport.activeOrder("order-stavbrand", "Stavbrand",
					DrugReferenceTestSupport.set("Stavbrand"), DrugReferenceTestSupport.set("J05AF04"))));

		conditionMediated("Can I give didanosine?", chart);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code ConditionMediatedFindingTest.aDrugInPlayThatCausesTheConditionNamesEveryOtherOrderThatCausesItToo}
	 * (ADR Decision 844).
	 */
	@Test
	public void aDrugInPlayThatCausesTheConditionNamesEveryOtherOrderThatCausesItToo() {

		conditionMediated("Can I give didanosine?", onOrders("Stavudine", "Metformin"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
