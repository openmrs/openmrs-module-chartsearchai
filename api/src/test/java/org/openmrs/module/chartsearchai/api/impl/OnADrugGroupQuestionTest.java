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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Whether she is on any drug of a group this module carries — "Is she on any NSAIDs?" — is answered by the module with
 * her orders in that group (ADR Decision 298). On the 3.7.1 standalone the model told Agnes Adams, on aspirin, "No —
 * NSAIDs should not be given", and most patients "The records do not address NSAIDs".
 */
public class OnADrugGroupQuestionTest extends BaseModuleContextSensitiveTest {

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void herOrdersInTheGroupAreNamed() {
		for (String question : Arrays.asList("Is she on any NSAIDs?", "Is she taking any NSAIDs?",
				"Does she take any NSAIDs?", "Is she currently on an NSAID?")) {
			assertEquals("Yes — 2 of this patient's active medication orders are in the drug group this module carries as "
					+ "NSAID: Advil 400mg and Aspirin 81mg.", ask(question,
				DrugReferenceTestSupport.activeOrder("order-ibu", "Advil 400mg", "Ibuprofen"),
				DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"),
				DrugReferenceTestSupport.activeOrder("order-metformin", "Metformin", "Metformin")), question);
		}
	}

	@Test
	public void noneOfHerOrdersInTheGroupIsSaidSo() {
		assertEquals("None of this patient's active medication orders is in the drug group this module carries as NSAID.",
			ask("Is he on any NSAIDs?", DrugReferenceTestSupport.activeOrder("order-apap", "Acetaminophen", "Acetaminophen"),
				DrugReferenceTestSupport.activeOrder("order-metformin", "Metformin", "Metformin")));
	}

	@Test
	public void aClassNoGroupCarriesIsNotThisQuestion() {
		assertNull(ask("Is she on any antibiotics?",
			DrugReferenceTestSupport.activeOrder("order-metformin", "Metformin", "Metformin")));
	}

	/**
	 * Whether she is on a blood thinner is answered with her orders in the ATC group that class IS, B01A (ADR Decision 368):
	 * on the 3.7.1 standalone "Is she on any blood thinners?" went to the model for every patient, which told Sarah Taylor,
	 * on heparin, "No blood thinner is recorded", and Kenneth Hernandez "Yes — the patient is on Salicylic acid".
	 */
	@Test
	public void whetherSheIsOnABloodThinnerIsAnsweredWithHerOrdersInItsAtcGroup() {
		for (String question : Arrays.asList("Is she on any blood thinners?", "Is he on a blood thinner?")) {
			assertEquals("Yes — 2 of this patient's active medication orders are in the ATC group B01A (blood thinner): "
					+ "Warfarin 5mg and Aspirin 81mg.", ask(question,
						DrugReferenceTestSupport.activeOrder("order-war", "Warfarin 5mg", "Warfarin"),
						DrugReferenceTestSupport.activeOrder("order-asa", "Aspirin 81mg", "Aspirin"),
						DrugReferenceTestSupport.activeOrder("order-met", "Metformin", "Metformin")), question);
			assertEquals("None of this patient's active medication orders is in the ATC group B01A (blood thinner).",
				ask(question, DrugReferenceTestSupport.activeOrder("order-sal", "Salicylic acid", "Salicylic acid")), question);
		}
	}

	/**
	 * Whether she is on more than one steroid is answered with her orders in the WHO ATC corticosteroid groups, counted by
	 * ORDER, and "Yes —" only where there are two or more (ADR Decision 379): on the 3.7.1 standalone "Is she on more than
	 * one steroid?" went to the model for every patient, which told Sarah Taylor, on five corticosteroids, "The records do
	 * not address steroid use".
	 */
	@Test
	public void whetherSheIsOnMoreThanOneSteroidIsAnsweredWithHerOrdersInTheCorticosteroidGroups() {
		String question = "Is she on more than one steroid?";
		assertEquals("Yes — 5 of this patient's active medication orders are in the WHO ATC corticosteroid groups: "
				+ "Dexamethasone Injection vial 8mg, Hydrocortisone Injection vial 100mg, Prednisone Co 5mg, Pulmicort 90mcg and "
				+ "Solu-Medrol 125mg/5ml.", ask(question,
					DrugReferenceTestSupport.activeOrder("order-dex", "Dexamethasone Injection vial 8mg", "Dexamethasone"),
					DrugReferenceTestSupport.activeOrder("order-hc", "Hydrocortisone Injection vial 100mg", "Hydrocortisone"),
					DrugReferenceTestSupport.activeOrder("order-pred", "Prednisone Co 5mg", "Prednisone"),
					DrugReferenceTestSupport.activeOrder("order-bud", "Pulmicort 90mcg", "Budesonide"),
					DrugReferenceTestSupport.activeOrder("order-mp", "Solu-Medrol 125mg/5ml", "Methylprednisolone"),
					DrugReferenceTestSupport.activeOrder("order-met", "Metformin", "Metformin")));
		assertEquals("Yes — 2 of this patient's active medication orders are in the WHO ATC corticosteroid groups: "
				+ "Dexamethasone (2 orders).", ask(question,
					DrugReferenceTestSupport.activeOrder("order-dex1", "Dexamethasone", "Dexamethasone"),
					DrugReferenceTestSupport.activeOrder("order-dex2", "Dexamethasone", "Dexamethasone")));
		assertEquals("One of this patient's active medication orders is in the WHO ATC corticosteroid groups: Prednisone Co "
				+ "5mg.", ask(question, DrugReferenceTestSupport.activeOrder("order-pred", "Prednisone Co 5mg", "Prednisone"),
					DrugReferenceTestSupport.activeOrder("order-met", "Metformin", "Metformin")));
		assertEquals("None of this patient's active medication orders is in the WHO ATC corticosteroid groups.",
			ask(question, DrugReferenceTestSupport.activeOrder("order-met", "Metformin", "Metformin")));
		assertEquals("Yes — one of this patient's active medication orders is in the WHO ATC corticosteroid groups: "
				+ "Prednisone Co 5mg.", ask("Is she on any steroids?",
					DrugReferenceTestSupport.activeOrder("order-pred", "Prednisone Co 5mg", "Prednisone")));
	}

	/**
	 * Whether she is on any TB drug or antiretroviral is answered with her orders in that group by their ATC codes (ADR
	 * Decision 666): on the demo the model called co-trimoxazole a TB drug and an ARV, and told a patient on isoniazid "No
	 * tuberculosis treatment or prophylaxis is recorded".
	 */
	@Test
	public void whetherSheIsOnAnyTbDrugOrArvIsAnsweredWithHerOrdersInThatGroup() {
		PatientClinicalContext.ActiveDrugOrder isoniazid = DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid",
			"Isoniazid");
		PatientClinicalContext.ActiveDrugOrder cotrimoxazole = DrugReferenceTestSupport.activeOrder("order-ctx",
			"Trimethoprim and sulfamethoxazole", "Trimethoprim and sulfamethoxazole");
		PatientClinicalContext.ActiveDrugOrder lamivudine = DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine",
			"Lamivudine");
		PatientClinicalContext.ActiveDrugOrder nevirapine = DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine",
			"Nevirapine");
		for (String question : Arrays.asList("Is she on any TB drugs?", "Is she taking any TB medications?")) {
			assertEquals("Yes — one of this patient's active medication orders is among the TB drugs this module reads by "
					+ "their ATC codes: Isoniazid.", ask(question, isoniazid, cotrimoxazole, lamivudine), question);
			assertEquals("None of this patient's active medication orders is among the TB drugs this module reads by their "
					+ "ATC codes.", ask(question, cotrimoxazole, lamivudine, nevirapine), question);
		}
		assertEquals("Yes — 2 of this patient's active medication orders are among the antiretrovirals this module reads by "
				+ "their ATC codes: Lamivudine and Nevirapine.", ask("Is he on any ARVs?", cotrimoxazole, lamivudine, nevirapine));
	}

	/** Which of her TB drugs or antiretrovirals she is on is answered with her orders in the group, and no "Yes" (ADR
	 *  Decision 666). */
	@Test
	public void whichArvsOrTbDrugsSheIsOnIsAnsweredWithHerOrdersInThatGroup() {
		PatientClinicalContext.ActiveDrugOrder cotrimoxazole = DrugReferenceTestSupport.activeOrder("order-ctx",
			"Trimethoprim and sulfamethoxazole", "Trimethoprim and sulfamethoxazole");
		PatientClinicalContext.ActiveDrugOrder lamivudine = DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine",
			"Lamivudine");
		PatientClinicalContext.ActiveDrugOrder nevirapine = DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine",
			"Nevirapine");
		for (String question : Arrays.asList("what are her current ARVs?", "Which ARVs is she on?", "What ARVs is he taking?")) {
			assertEquals("2 of this patient's active medication orders are among the antiretrovirals this module reads by "
					+ "their ATC codes: Lamivudine and Nevirapine.", ask(question, cotrimoxazole, lamivudine, nevirapine),
				question);
		}
		assertEquals("One of this patient's active medication orders is among the antiretrovirals this module reads by their "
				+ "ATC codes: Lamivudine.", ask("what are her current ARVs?", cotrimoxazole, lamivudine));
		assertEquals("None of this patient's active medication orders is among the TB drugs this module reads by their ATC "
				+ "codes.", ask("What are his TB drugs?", cotrimoxazole, lamivudine));
	}

	/** Where her orders raise no finding at all, whether she is on a TB drug is still answered (ADR Decision 666): on the demo
	 *  replica the injection returned before the answer for a patient whose orders the check relates nothing among. */
	@Test
	public void whetherSheIsOnATbDrugIsAnsweredWhereHerOrdersRaiseNoFinding() {
		PatientClinicalContext.ActiveDrugOrder isoniazid = DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid",
			"Isoniazid");
		assertEquals("Yes — one of this patient's active medication orders is among the TB drugs this module reads by their ATC "
				+ "codes: Isoniazid.", ask("Is she on any TB drugs?", isoniazid));
		assertEquals("None of this patient's active medication orders is among the antiretrovirals this module reads by their "
				+ "ATC codes.", ask("what are her current ARVs?", isoniazid));
	}

	/** On the chart the deployed module builds by default — a slice scoped to the question, which a question of her TB drugs
	 *  does not scope to drug orders — whether she is on one is still answered (ADR Decision 666): on the demo replica the
	 *  injection returned before the answer, nothing having resolved and no order being missing from such a slice. */
	@Test
	public void whetherSheIsOnATbDrugIsAnsweredOverAQueryScopedSlice() {
		PatientClinicalContext.ActiveDrugOrder isoniazid = DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid",
			"Isoniazid");
		PatientClinicalContext.ActiveDrugOrder lamivudine = DrugReferenceTestSupport.activeOrder("order-3tc", "Lamivudine",
			"Lamivudine");
		assertEquals("Yes — one of this patient's active medication orders is among the TB drugs this module reads by their ATC "
				+ "codes: Isoniazid.", askOverAQueryScopedSlice("Is she on any TB drugs?", isoniazid, lamivudine));
		assertEquals("One of this patient's active medication orders is among the antiretrovirals this module reads by their "
				+ "ATC codes: Lamivudine.", askOverAQueryScopedSlice("what are her current ARVs?", isoniazid, lamivudine));
	}

	private static String askOverAQueryScopedSlice(String question, PatientClinicalContext.ActiveDrugOrder... orders) {
		PatientChart slice = DrugReferenceChartTestSupport.oneRecordChart();
		slice.markQueryScoped();
		return ask(slice, question, orders);
	}

	private static String ask(String question, PatientClinicalContext.ActiveDrugOrder... orders) {
		return ask(DrugReferenceChartTestSupport.oneRecordChart(), question, orders);
	}

	private static String ask(PatientChart chart, String question, PatientClinicalContext.ActiveDrugOrder... orders) {
		Set<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		List<PatientClinicalContext.ActiveDrugOrder> list = new ArrayList<PatientClinicalContext.ActiveDrugOrder>(
				Arrays.asList(orders));
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups()).injectRecords(
			chart, DrugReferenceTestSupport.ctx(70, null, names, null, null, null, list),
			question).getModuleAnswer();
	}
}
