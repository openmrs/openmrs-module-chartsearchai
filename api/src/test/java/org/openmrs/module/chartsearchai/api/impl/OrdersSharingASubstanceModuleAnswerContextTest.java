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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Issue #469's module-answered screen and issue #477's finding that two of her orders share a
 * substance. That finding is an INTERACTION finding relating no pair, so a screen whose only
 * interaction finding it is must still go to the model, as ADR Decision 108 requires of a screen that
 * related nothing. A screen that DID relate a pair is answered by the module, and the finding is one of
 * its lines.
 */
public class OrdersSharingASubstanceModuleAnswerContextTest extends BaseModuleContextSensitiveTest {

	private static final String FIXTURE = "chartsearchai-test/ddi-substance-in-several-orders.json";

	private static final String RHZE = "Rifampicin isoniazid pyrazinamide and ethambutol 150/75/400/275mg";

	@BeforeEach
	public void answerFromFindings() {
		Context.getAdministrationService().setGlobalProperty(
			ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true");
	}

	@Test
	public void aScreenThatRelatedAPairIsAnsweredByTheModuleStrongestFirstAsThePromptRanksIt() throws IOException {
		// The four-drug combination beside isoniazid and ethambutol orders: the fixture rates isoniazid
		// against rifampicin (Minor) and against ethambutol (Moderate), both cautions about her current
		// therapy, while two of her orders sharing a substance is a reason to change it. The prompt's
		// ranking sentence has the model lead with that, so the module's answer does too.
		PatientChart chart = screen(DrugReferenceTestSupport.activeOrder("order-rhze", RHZE),
			DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid 300mg"),
			DrugReferenceTestSupport.activeOrder("order-emb", "Ethambutol 400mg"));

		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "a pair was related, so the module answers: " + chart.getText());
		List<String> lines = Arrays.asList(answer.split("\n"));
		// Both cautions are counted on one line, and her two shared substances stated on one, before it (ADR Decisions 493,
		// 506).
		int shared = -1;
		int cautions = -1;
		for (int i = 0; i < lines.size(); i++) {
			if (lines.get(i).startsWith(DrugReferenceInjector.SHARED_SUBSTANCES_LEAD)) {
				shared = i;
			}
			if (lines.get(i).startsWith(DrugReferenceInjector.ALSO_IN_THE_WARNINGS
					+ "2 interactions, each a caution (1 Moderate, 1 Minor) — Ethambutol with Isoniazid; Rifampicin (rifampin) "
					+ "with Isoniazid.")) {
				cautions = i;
			}
		}
		assertTrue(cautions >= 0, "precondition: the pairs are counted in the answer: " + answer);
		assertTrue(shared >= 0 && shared < cautions, "the reasons to change lead the cautions: " + answer);
		// Each with the records of the orders it is in, the combination's under both (ADR Decision 589).
		assertTrue(lines.get(shared).matches(java.util.regex.Pattern.quote(DrugReferenceInjector.SHARED_SUBSTANCES_LEAD
				+ "Ethambutol") + "( \\[\\d+\\]){2}; Isoniazid( \\[\\d+\\]){2}\\. .*"), "was: " + answer);
	}

	@Test
	public void theSharedSubstanceFollowsARatedMajorAndPrecedesACaution() throws IOException {
		// A Major pair about her current therapy and the shared-substance finding state the same clause,
		// a reason to change it, so the strength sort ties them and keeps the order the arm raised them
		// in: the Major, then this finding. Only a caution falls behind it.
		PatientChart chart = screen(
			DrugReferenceTestSupport.activeOrder("order-rhz", "Isoniazid / pyrazinamide / rifampin"),
			DrugReferenceTestSupport.activeOrder("order-rif", "Rifampicin 150mg"));

		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "a pair was related, so the module answers: " + chart.getText());
		List<String> lines = Arrays.asList(answer.split("\n"));
		assertEquals(4, lines.size(), "the bottom line and three findings, and no scope line (ADR Decisions 171, 506, 512, "
				+ "573), was: " + answer);
		assertEquals("1 Major interaction — Pyrazinamide with Rifampicin (rifampin) — plus 1 possible duplicate therapy "
				+ "and 1 caution.", lines.get(0), "was: " + answer);
		assertTrue(lines.get(1).startsWith("Pyrazinamide interacts with active order Rifampicin (rifampin) — Major."),
			"the Major leads the findings: " + answer);
		assertTrue(lines.get(2).startsWith("Rifampicin (rifampin) is in active orders Isoniazid / pyrazinamide /"
				+ " rifampin and Rifampicin 150mg — possible duplicate therapy."), "then this finding: " + answer);
		assertTrue(lines.get(3).startsWith(DrugReferenceInjector.ALSO_IN_THE_WARNINGS + "1 interaction, a caution (1 Minor) — "
				+ "Isoniazid with Rifampicin (rifampin). ["),
			"then the caution, counted (ADR Decisions 493, 506): " + answer);
	}

	@Test
	public void aScreenTheCapTruncatedCountsEveryPairItFoundAndSaysHowManyItDoesNotShow() throws IOException {
		// The pairs of theSharedSubstanceFollowsARatedMajorAndPrecedesACaution, with the cap at one: the screen
		// relates two pairs and reports the Major alone. A lead counting the one line it lists would tell a
		// clinician this patient has one interaction when the module found two.
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_CHIPS, "1");
		PatientChart chart = screen(
			DrugReferenceTestSupport.activeOrder("order-rhz", "Isoniazid / pyrazinamide / rifampin"),
			DrugReferenceTestSupport.activeOrder("order-rif", "Rifampicin 150mg"));

		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "a pair was related, so the module answers: " + chart.getText());
		List<String> lines = Arrays.asList(answer.split("\n"));
		assertTrue(lines.get(1).startsWith("Pyrazinamide interacts with active order Rifampicin (rifampin) — Major."),
			"under the bottom line, the Major is the pair listed: " + answer);
		// No count opens a screen's answer (ADR Decision 506), so a line says how many the cap left out.
		assertEquals("1 more interaction, rated no higher, is not shown.", lines.get(lines.size() - 1),
			"the answer says how many the cap left out: " + answer);
		assertTrue(!answer.contains(" — Minor."), "the withheld Minor is not listed: " + answer);
	}

	@Test
	public void aScreenWhoseOnlyInteractionFindingIsTwoOrdersSharingASubstanceCountsNoPair()
			throws IOException {
		// Two orders of one drug: no pair to relate, and the duplicate is the only interaction finding. It is never
		// counted as an interaction; since ADR Decision 228 the module says there is nothing else to check the drug
		// against and states the finding, where the model used to answer.
		PatientChart chart = screen(DrugReferenceTestSupport.activeOrder("order-rif-1", "Rifampicin 150mg"),
			DrugReferenceTestSupport.activeOrder("order-rif-2", "Rifampicin 150mg"));

		assertTrue(chart.getText().contains("Rifampicin (rifampin) is in active orders Rifampicin 150mg (2 orders)"),
			"precondition: the finding reached the prompt: " + chart.getText());
		assertEquals("This patient's 2 active medication orders are all Rifampicin (rifampin), so there is no other "
				+ "active medication to check it against.\nRifampicin (rifampin) is in active orders Rifampicin 150mg (2 "
				+ "orders) — possible duplicate therapy. No severity is rated for this finding. [4]", chart.getModuleAnswer(),
			"no pair was related: " + chart.getModuleAnswer());
	}

	@Test
	public void onAProposalTheFindingFollowsTheProposedDrugsCautionsInTheModulesAnswer() throws IOException {
		// Rifampicin proposed to a patient on two isoniazid orders and pyrazinamide: the Major against
		// pyrazinamide licenses the "No", the Minor against isoniazid is a caution about the drug asked
		// about, and her two isoniazid orders are a finding about her own therapy the question did not
		// ask about. That finding comes after what was asked about, as the chips put it
		// (OrdersSharingASubstanceTest.onAProposalTheFindingFollowsTheProposedDrugsCautions).
		PatientChart chart = ask("Can I give her rifampicin?",
			DrugReferenceTestSupport.activeOrder("order-inh-1", "Isoniazid 300mg"),
			DrugReferenceTestSupport.activeOrder("order-inh-2", "Isoniazid 100mg"),
			DrugReferenceTestSupport.activeOrder("order-pza", "Pyrazinamide 500mg"));

		String answer = chart.getModuleAnswer();
		assertNotNull(answer, "a Major licenses the module's No: " + chart.getText());
		List<String> lines = Arrays.asList(answer.split("\n"));
		// Her two isoniazid orders are about isoniazid, which the question does not name (ADR Decision 387).
		assertEquals(3, lines.size(), "was: " + answer);
		assertEquals("No — this module's drug-safety check found a reason to withhold Rifampicin (rifampin).",
			lines.get(0), "the lead, off the Major: " + answer);
		assertTrue(lines.get(1).startsWith("Rifampicin (rifampin) interacts with active order Pyrazinamide — Major."),
			"the Major under the No: " + answer);
		assertTrue(lines.get(2).startsWith("Rifampicin (rifampin) interacts with active order Isoniazid")
				&& lines.get(2).contains(" — Minor."), "then the proposed drug's caution: " + answer);
		assertTrue(!answer.contains("possible duplicate therapy"), "and nothing about her own orders: " + answer);
	}

	private static PatientChart screen(PatientClinicalContext.ActiveDrugOrder... orders) throws IOException {
		return ask(DrugReferenceTestSupport.SCREENING_QUESTION, orders);
	}

	private static PatientChart ask(String question, PatientClinicalContext.ActiveDrugOrder... orders)
			throws IOException {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null,
				new LinkedHashSet<String>(names), null, null, null, Arrays.asList(orders));
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, question);
	}
}
