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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Whether one drug is a problem beside a group of her medications is answered as whether it interacts with her medications
 * (ADR Decision 271). On the 3.7.1 standalone a patient on a rifampicin-based TB regimen asked "Is there any problem
 * combining her TB drugs with fluconazole?" and the model opened "No — Fluconazole should not be combined with rifampin",
 * a "No" that reads backwards to "is there any problem?" — where the run before it had read "Yes, there are problems". The
 * group named no drug, so no shape held the question and the model's lead decided it. Over the shipped knowledge base.
 */
public class DrugBesideHerMedicationGroupTest extends BaseModuleContextSensitiveTest {

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void aDrugBesideAGroupOfHerMedicationsIsAnsweredAsWhetherItInteractsWithThem() {
		String[][] asked = { { "Is there any problem combining her TB drugs with fluconazole?", "TB drugs" },
			{ "Does fluconazole interact with her TB drugs?", "TB drugs" },
			{ "Are there any issues with giving fluconazole with her TB treatment?", "TB treatment" } };
		for (String[] each : asked) {
			String question = each[0];
			String answer = ask(question);
			assertNotNull(answer, question + ": the module answers");
			// Over the drug and her TB drugs, which the module now resolves (ADR Decision 632, superseding Decision 313 for
			// such a group).
			assertTrue(answer.startsWith("Fluconazole and this patient's TB drugs (Rifampicin isoniazid pyrazinamide and "
					+ "ethambutol 150/75/400/275mg): what the interaction check relates between them:\n"), question + " was: " + answer);
			assertTrue(answer.contains("\nFluconazole interacts with active order Rifampicin (rifampin) — Major."),
				question + " was: " + answer);
			assertTrue(!answer.contains("No —"), question + " was: " + answer);
		}
	}

	/**
	 * Whether one drug changes an effect of a group of her medications is answered as ADR Decision 249 answers it of one of
	 * her drugs, with the finding and neither "Yes" nor "No" (ADR Decision 281). On the 3.7.1 standalone Ruth, on lopinavir
	 * with ritonavir and nevirapine, asked "Will rifampicin reduce the effect of her ARVs?"; one run of the model answered
	 * "Yes, rifampicin could reduce the effect of her ARVs", the next, its prompt moved by Decision 276, "No, rifampicin should
	 * not be used" — a "No" to whether it reduces their effect.
	 */
	@Test
	public void whetherADrugChangesAnEffectOfAGroupOfHerMedicationsIsAnsweredWithTheFindingAndNeitherYesNorNo() {
		String[][] asked = { { "Will rifampicin reduce the effect of her ARVs?", "ARVs" },
			{ "Does rifampicin affect her ARVs?", "ARVs" }, { "Will rifampicin lower her ARV levels?", "ARV" } };
		for (String[] each : asked) {
			String question = each[0];
			String answer = ask(question, DrugReferenceTestSupport.activeOrder("order-lpv", "Lopinavir / ritonavir 200mg/50mg",
				"Lopinavir / ritonavir"), DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg"));
			assertNotNull(answer, question + ": the module answers");
			// Over the drug and her antiretrovirals, which the module now resolves (ADR Decision 632).
			assertTrue(answer.startsWith("Rifampicin (rifampin) and this patient's antiretrovirals (Lopinavir / ritonavir "
					+ "200mg/50mg and Nevirapine 200mg): what the interaction check relates between them:\n"), question + " was: "
					+ answer);
			assertTrue(answer.contains("\nRifampicin (rifampin) interacts with active order Nevirapine — Major."),
				question + " was: " + answer);
			assertTrue(!answer.contains("No —") && !answer.contains("Yes —"), question + " was: " + answer);
		}
	}

	/**
	 * "Is it safe for her to take fluconazole with her TB drugs?", of a patient on them, is "Can she take fluconazole with her
	 * TB drugs?": answered over her TB drugs. On the demo replica a patient on ethambutol and isoniazid was answered over all
	 * her medications — the "her" of "for her to take" was read as naming something of hers (ADR Decision 725).
	 */
	@Test
	public void safeForHerToTakeADrugWithHerGroupIsAnsweredOverTheGroup() {
		String canonical = ask("Can she take fluconazole with her TB drugs?");
		assertNotNull(canonical, "precondition: the module answers the canonical");
		assertTrue(canonical.startsWith("Fluconazole and this patient's TB drugs ("), "precondition: " + canonical);
		for (String question : new String[] { "Is it safe for her to take fluconazole with her TB drugs?",
			"Is it ok for her to take fluconazole with her TB treatment?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * "Does fluconazole go with her TB drugs?" and "What about fluconazole and her TB drugs?" are "Can she take fluconazole
	 * with her TB drugs?" for a patient on a TB drug too: answered over the group (ADR Decision 737).
	 */
	@Test
	public void aDrugGoingWithHerGroupIsAnsweredOverTheGroup() {
		String canonical = ask("Can she take fluconazole with her TB drugs?");
		assertNotNull(canonical, "precondition: the module answers the canonical");
		assertTrue(canonical.startsWith("Fluconazole and this patient's TB drugs ("), "precondition: " + canonical);
		for (String question : new String[] { "Does fluconazole go with her TB drugs?",
			"What about fluconazole and her TB drugs?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * The risks of giving a drug with her TB drugs, what happens if it is given with them, and what if it is, are answered
	 * over her TB drugs for a patient on one (ADR Decision 743).
	 */
	@Test
	public void theRisksOfADrugWithHerGroupAreAnsweredOverTheGroup() {
		for (String question : new String[] { "What are the dangers of giving fluconazole with her TB drugs?",
			"What happens if I give her fluconazole with her TB drugs?", "What if I give her fluconazole on top of her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith("Fluconazole and this patient's TB drugs ("), question + ": " + answer);
		}
	}

	/**
	 * Whether it is safe to give a drug with her TB drugs is answered over her TB drugs for a patient on one (ADR Decision
	 * 769).
	 */
	@Test
	public void safeToGiveADrugWithHerGroupIsAnsweredOverTheGroup() {
		for (String question : new String[] { "is it safe to give her fluconazole with her TB drugs?",
			"Is it ok to start her on fluconazole alongside her TB treatment?", "is it safe to add fluconazole to her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith("Fluconazole and this patient's TB drugs ("), question + ": " + answer);
		}
	}

	/**
	 * Whether to worry about giving a drug with her TB drugs is answered over her TB drugs for a patient on one (ADR
	 * Decision 750).
	 */
	@Test
	public void worryingAboutADrugWithHerGroupIsAnsweredOverTheGroup() {
		for (String question : new String[] { "should i worry about giving her fluconazole alongside her TB treatment?",
			"Should I be concerned about adding fluconazole to her TB drugs?" }) {
			String answer = ask(question);
			assertNotNull(answer, question);
			assertTrue(answer.startsWith("Fluconazole and this patient's TB drugs ("), question + ": " + answer);
		}
	}

	/**
	 * "Is efavirenz ok to give with her other medicines?" of a patient on efavirenz is "Is efavirenz safe with her other
	 * medications?" — the model led 2 of the 5 demo patients on it "Efavirenz can be given" and 2 "No — Efavirenz should
	 * be changed" (ADR Decision 751).
	 */
	@Test
	public void herDrugOkToGiveWithHerOtherMedicinesIsWhetherItIsSafeWithThem() {
		String canonical = ask("Is rifampicin safe with her other medications?");
		assertNotNull(canonical, "precondition: the module answers the canonical");
		for (String question : new String[] { "is rifampicin ok to give with her other medicines?",
			"Is rifampicin okay to take with her other medications?" }) {
			assertEquals(canonical, ask(question), question);
		}
	}

	/**
	 * "Is it safe to keep her on nevirapine with her TB drugs?" is "Is it ok to continue her nevirapine with her TB drugs?" —
	 * the model told demo patients "The records do not address" it (ADR Decision 752).
	 */
	@Test
	public void keepingHerOnADrugIsContinuingIt() {
		String[][] pairs = { { "is it safe to keep her on rifampicin with her TB drugs?",
				"Is it safe to continue her rifampicin with her TB drugs?" },
			{ "is it safe to keep her on nevirapine with her TB drugs?", "Is it safe to continue her nevirapine with her TB drugs?" },
			{ "Is it ok to keep her on rifampicin?", "Is it ok to continue her rifampicin?" } };
		for (String[] pair : pairs) {
			String canonical = ask(pair[1]);
			assertNotNull(canonical, "precondition: the module answers " + pair[1]);
			assertEquals(canonical, ask(pair[0]), pair[0]);
		}
	}

	private static String ask(String question) {
		return ask(question, DrugReferenceTestSupport.activeOrder("order-rhze",
			"Rifampicin isoniazid pyrazinamide and ethambutol 150/75/400/275mg"));
	}

	private static String ask(String question, PatientClinicalContext.ActiveDrugOrder... given) {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(given);
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.shippedServiceWithGroups()).injectRecords(
			DrugReferenceChartTestSupport.oneRecordChart(), DrugReferenceTestSupport.ctx(35, null, names, null, null, null, orders),
			question).getModuleAnswer();
	}
}
