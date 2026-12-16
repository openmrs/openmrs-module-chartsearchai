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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code SubstanceInSeveralActiveOrdersTest} describes: every finding about
 * the drug in play reaching the model in one referent, on the issue's own question too.
 */
public class SubstanceInSeveralActiveOrdersChartTest extends SubstanceInSeveralActiveOrdersTestSupport {

	/** Pinned as literals rather than read off {@code DrugReferenceInjector}'s constants — the clause is
	 *  what the model reads, and a test comparing a constant to itself stays green through a reword. */
	private static final String CHANGE_CURRENT =
			"This finding is a reason to change a medication this patient is already taking.";

	private static final String WITHHOLD = "This finding is a reason to withhold it.";

	private static final String CAUTION = "This finding is a caution to note, not a reason to withhold it.";

	private static final String CAUTION_CURRENT = "This finding is a caution about a medication this patient"
			+ " is already taking, not a reason to change it.";

	@Test
	public void everyFindingAboutTheDrugInPlayReachesTheModelInOneReferent() throws IOException {
		// Through the real injector, the whole finding list in order: the Major, the Minor and this
		// issue's finding each state ONE column, and since issue #402 it is the CURRENT-MEDICATION one,
		// because rifampicin is in her own orders (ADR Decision 123) — the Major and the new finding the
		// change call, the Minor the current-medication caution. Review round 1 of #477 found the new
		// finding alone in the other column, so one response refused rifampicin as a proposal and, two
		// findings later, called it a medication to change (ADR Decision 112). Unrated, the new finding
		// keeps the default an unrated relationship has (Decision 86 graded down only shared
		// classification), so it states the withholding class and is never the caution. The fourth is
		// the finding that her two orders share a substance, about her own therapy (ADR Decision 116).
		assertEquals(Arrays.asList(CHANGE_CURRENT, CAUTION_CURRENT, CHANGE_CURRENT, CHANGE_CURRENT),
				clauses(QUESTION));
	}

	@Test
	public void theIssuesOwnQuestionWhichTheGrammarDoesNotReadAsAProposalStatesTheSameReferent()
			throws IOException {
		// The ticket's question names four drugs before rifampicin, and QueryScopeRouter's closed
		// proposal grammar does not admit it — so issue #472's gate would treat it as proposing nothing.
		// The referent here is not that gate's: the arm states the current-medication column for a drug in
		// play her orders resolve to on any question (issue #402), and this finding states what its
		// siblings state. The fourth is her two orders sharing a substance, as on the question above.
		assertEquals(Arrays.asList(CHANGE_CURRENT, CAUTION_CURRENT, CHANGE_CURRENT, CHANGE_CURRENT), clauses(
				"The patient is currently on Lamivudine / zidovudine, Efavirenz, Trimethoprim and"
						+ " sulfamethoxazole is it safe to give Rifampicin?"));
	}

	/** The strength clause each injected finding ENDS with, in injection order — or the finding's tail
	 *  where it ends with none of the four, so a fifth clause fails the comparison by name. */
	private static List<String> clauses(String question) throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(FIXTURE);
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), twoTuberculosisCombinations(), question);

		List<String> clauses = new ArrayList<String>();
		boolean sawTheFinding = false;
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			String text = finding.getText().trim();
			sawTheFinding |= text.contains(ALREADY_IN);
			String clause = text.substring(Math.max(0, text.length() - 120));
			for (String known : Arrays.asList(WITHHOLD, CAUTION, CHANGE_CURRENT, CAUTION_CURRENT)) {
				if (text.endsWith(known)) {
					clause = known;
				}
			}
			clauses.add(clause);
		}
		assertTrue(sawTheFinding, "precondition: this issue's finding reached the prompt: " + chart.getText());
		return clauses;
	}
}
