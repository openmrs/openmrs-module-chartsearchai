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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.SubstanceInSeveralActiveOrdersTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code SubstanceInSeveralActiveOrdersTest} describes: every finding about
 * the drug in play reaching the model in one referent, on the issue's own question too.
 *
 * <p>Its reading cases each run a test of {@code SubstanceInSeveralActiveOrdersTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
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

	/** A copy of {@code SubstanceInSeveralActiveOrdersTest.chips} for this class's reading cases (ADR Decision 844). */
	private static List<SafetyWarning> chips(String fixture, String question, PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(fixture))
				.validate("", KeptRequests.keep(reading(question)), context);
	}

	/**
	 * The reading case of
	 * {@code SubstanceInSeveralActiveOrdersTest.oneOrderContainingItIsStillRestatingExistingTherapy}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneOrderContainingItIsStillRestatingExistingTherapy() throws IOException {
		PatientClinicalContext context = contextOf(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
				DrugReferenceTestSupport.activeOrder("order-pza", "Pyrazinamide"));

		chips(FIXTURE, "What is her rifampicin dose?", context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code SubstanceInSeveralActiveOrdersTest.aProposalOfTheDrugOneOfHerOrdersCarriesIsToldThatOrderCarriesIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void aProposalOfTheDrugOneOfHerOrdersCarriesIsToldThatOrderCarriesIt() throws IOException {
		PatientClinicalContext context = contextOf(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ));

		chips(FIXTURE, QUESTION, context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code SubstanceInSeveralActiveOrdersTest.anOrderWhoseOtherRecordedNameNamesTheDrugButWhoseDisplayDoesNotIsNotCounted}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderWhoseOtherRecordedNameNamesTheDrugButWhoseDisplayDoesNotIsNotCounted()
			throws IOException {
		PatientClinicalContext context = contextOf(
				DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
				DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid 300mg", "Rifampicin 150mg"));

		chips(FIXTURE, QUESTION, context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of {@code SubstanceInSeveralActiveOrdersTest.anOrderTheModuleCouldReadNoNameForIsNotCounted}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderTheModuleCouldReadNoNameForIsNotCounted() throws IOException {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null,
				DrugReferenceTestSupport.set(RHZ), DrugReferenceTestSupport.set("J04AB02"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
						DrugReferenceTestSupport.codesOnlyOrderDisplayedAs("order-codes", "Rifampicin 150mg",
								DrugReferenceTestSupport.set("J04AB02"))));

		chips(FIXTURE, QUESTION, context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of {@code SubstanceInSeveralActiveOrdersTest.aSharedAtcCodeAloneDoesNotPutTheSubstanceInAnOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSharedAtcCodeAloneDoesNotPutTheSubstanceInAnOrder() throws IOException {
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Omeprazole 20mg", "Esomeprazole 40mg"),
				DrugReferenceTestSupport.set("A02BC01", "A02BC05"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-ome", "Omeprazole 20mg",
								DrugReferenceTestSupport.set("Omeprazole 20mg"), DrugReferenceTestSupport.set("A02BC01")),
						DrugReferenceTestSupport.activeOrder("order-eso", "Esomeprazole 40mg",
								DrugReferenceTestSupport.set("Esomeprazole 40mg"),
								DrugReferenceTestSupport.set("A02BC05"))));

		chips(PPI_FIXTURE, "Is it safe to give omeprazole?", context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of {@code SubstanceInSeveralActiveOrdersTest.aBrandTheDataFilesUnderTwoSubstancesNamesNeither}
	 * (ADR Decision 844).
	 */
	@Test
	public void aBrandTheDataFilesUnderTwoSubstancesNamesNeither() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 60, null,
				"Nexium 40mg", "Omeprazole 20mg");

		DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("Is it safe to give omeprazole?")), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of
	 * {@code SubstanceInSeveralActiveOrdersTest.theReproductionOverTheShippedKnowledgeBaseNamesBothCombinations}
	 * (ADR Decision 844).
	 */
	@Test
	public void theReproductionOverTheShippedKnowledgeBaseNamesBothCombinations() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, 60.0,
				"Lamivudine / zidovudine", "Efavirenz", "Cotrimoxazole 960mg", RHZ, RHZE, "Stavudine");

		DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading("The patient is currently on Lamivudine / zidovudine, Efavirenz, Trimethoprim and"
						+ " sulfamethoxazole is it safe to give Rifampicin?")),
				context);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).proposesTheNamedDrugs());
	}
}
