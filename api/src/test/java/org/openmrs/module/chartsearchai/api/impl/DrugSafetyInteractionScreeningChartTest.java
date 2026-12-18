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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyInteractionScreeningTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code DrugSafetyInteractionScreeningTest} describes: whether the screening
 * question is read as one, and what reaches the prompt as a citable record.
 *
 * <p>Every scenario but {@link #theSharedScreeningQuestionIsStillClassifiedAsScreening}, which asks the production
 * predicate directly, runs the REAL production path: the real bundled datasets parsed by the real sources, the real
 * {@code validate}/{@code injectRecords} entry points, real question strings, GP reads on their no-context defaults
 * (severity floor {@code minor}).
 *
 * <p>Its reading cases each run a test of {@code DrugSafetyInteractionScreeningTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class DrugSafetyInteractionScreeningChartTest extends DrugSafetyInteractionScreeningTestSupport {

	/**
	 * The real injector wired to the real validator over the same service, composed from the shared
	 * factories — the arrangement {@code preAnswerFindings} needs to turn a screening finding into a
	 * citable record.
	 */
	private static DrugReferenceInjector screeningInjector() {
		DrugReferenceService service = DrugReferenceTestSupport.ddinterService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));
		return injector;
	}

	@Test
	public void theSharedScreeningQuestionIsStillClassifiedAsScreening() {
		// Issue #153, asserted where it can fail. SCREENING_QUESTION is shared by test files (ten at #153), and which
		// arm it reaches is decided by isInteractionScreening — so a change to that classifier decides
		// whether ten files are testing the screening arm or something else.
		//
		// What this adds over what those ten files already give, measured rather than assumed: rewording
		// nine of the ten copies one file at a time (see DrugReferenceTestSupport.SCREENING_QUESTION for
		// the exact mutation and why the tenth was not measured) turned eight of the nine red, so the
		// condition was NOT unprotected. Two things it adds. It names the cause — eight files failing on
		// chip counts do not say "the classifier changed" — and it covers the one file that stayed GREEN,
		// DuplicateInteractionChipTest, whose assertion the drug-in-play arm satisfies too. Asked of the
		// production predicate directly, so there is no chip count in between.
		assertTrue(QueryScopeRouter.isInteractionScreening(DrugReferenceTestSupport.SCREENING_QUESTION),
				"the shared screening question must still be classified as interaction screening, or the "
						+ "ten files that use it are no longer testing the screening arm: "
						+ DrugReferenceTestSupport.SCREENING_QUESTION);
		// The other half of the same contract: it must name no reference drug. Both halves are what makes
		// the arm reachable — a question that names a drug is handled by the drug-in-play arm instead
		// (DrugSafetyValidator.validate stands the screen down as soon as inPlay is non-empty), so a
		// screening question that started resolving an entry would silently move every one of those files
		// onto the other arm without changing the classifier at all.
		assertTrue(DrugReferenceTestSupport.ddinterService()
				.findImpliedByQuery(DrugReferenceTestSupport.SCREENING_QUESTION).isEmpty(),
				"and it must still name no reference drug, or the screening arm never runs for it: "
						+ DrugReferenceTestSupport.names(DrugReferenceTestSupport.ddinterService()
								.findImpliedByQuery(DrugReferenceTestSupport.SCREENING_QUESTION)));
	}

	@Test
	public void theScreeningFindingIsInjectedAsACitableRecord() {
		// The other half of the issue: references: []. The finding becomes a record through the
		// established #110 mechanism (preAnswerFindings -> injectRecords), so the model has the
		// pair, its severity and its mechanism in front of it as a numbered line it can cite,
		// instead of being asked to derive a join from nothing.
		PatientChart result = screeningInjector().injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), interactingPairContext(),
				SCREENING_QUESTION);

		RecordMapping finding = null;
		for (RecordMapping m : result.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(m.getResourceType())) {
				finding = m;
			}
		}
		assertNotNull(finding, "the screening finding must be injected as its own record: "
				+ result.getText());
		assertTrue(finding.getText().toLowerCase().contains("clarithromycin")
				&& finding.getText().toLowerCase().contains("simvastatin"),
				"the record must name both sides of the pair: " + finding.getText());
		assertTrue(result.getText().contains("[" + finding.getIndex() + "] "),
				"it must be a numbered, citable chart line: " + result.getText());
	}

	@Test
	public void screeningInjectsNoDrugReferenceRecordsForTheActiveOrders() {
		// A deliberate scope decision, pinned. Order-driven reference injection stays
		// relevance-scoped: unscoping it for screening questions would append one full reference
		// record per active order, and that cost grows with the medication list. The per-record half
		// of that cost is usually smaller since issue #355 — a record with nothing patient-specific to
		// show normally names a bounded handful of partners with their severities rather than spending
		// MAX_INTERACTION_RENDER_CHARS on the mechanism prose #117 measures the model reciting
		// verbatim, though a rule with no name to shorten to still renders its paragraph — so this
		// decision now stands mostly on the record COUNT rather than on both. The deterministic finding already
		// carries the pair, the severity and the mechanism in one bounded line, so the screening
		// answer is grounded without it.
		PatientChart result = screeningInjector().injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(), interactingPairContext(),
				SCREENING_QUESTION);

		for (RecordMapping m : result.getMappings()) {
			assertFalse(ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(m.getResourceType()),
					"screening must not inject whole reference entries for the active orders: "
							+ m.getText());
		}
	}

	/**
	 * A copy of {@code DrugSafetyInteractionScreeningTest.screen} for this class's reading cases (ADR Decision 844).
	 */
	private static List<SafetyWarning> screen(DrugSafetyValidator validator, String question,
			PatientClinicalContext context) {
		return validator.validate("", KeptRequests.keep(reading(question)), context);
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.aShorterScreeningPhrasingAlsoTriggers}
	 * (ADR Decision 844).
	 */
	@Test
	public void aShorterScreeningPhrasingAlsoTriggers() {
		screen(ddinterValidator(), "Do any of her meds interact?",
				interactingPairContext());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.aSubFloorActiveOrderPairRaisesNothing}
	 * (ADR Decision 844).
	 */
	@Test
	public void aSubFloorActiveOrderPairRaisesNothing() {
		screen(ddinterValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Simvastatin", "Spironolactone"),
						DrugReferenceTestSupport.set("C10AA01", "C03DA01"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.anUnratedCuratedRuleIsScreenedAndSurvivesAPartnerWithNoEntryOfItsOwn}
	 * (ADR Decision 844).
	 */
	@Test
	public void anUnratedCuratedRuleIsScreenedAndSurvivesAPartnerWithNoEntryOfItsOwn() {
		screen(curatedValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Paracetamol", "Warfarin"),
						DrugReferenceTestSupport.set("N02BE01", "B01AA03"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.oneActiveOrderCannotPairWithItself}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneActiveOrderCannotPairWithItself() throws Exception {
		DrugSafetyValidator validator = selfWitnessValidator();
		screen(validator, SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Spironolactone 25mg", "Spironolactone"),
						DrugReferenceTestSupport.set("C03DA01"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.theSecondOrderBeingRealMakesItAPairAgain}
	 * (ADR Decision 844).
	 */
	@Test
	public void theSecondOrderBeingRealMakesItAPairAgain() throws Exception {
		screen(selfWitnessValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Spironolactone 25mg", "Ferrous sulfate (iron) 200mg"),
						DrugReferenceTestSupport.set("C03DA01", "B03AA07"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.aCoFormulationOrderIsStillOneOrderAndNotAPair}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCoFormulationOrderIsStillOneOrderAndNotAPair() {
		screen(ddinterValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Aspirin and omeprazole 325/40mg"),
						DrugReferenceTestSupport.set("A02BC05"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.anOrderTheDatasetOnlyKNOWSByItsAtcCodeCannotPairWithItself}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderTheDatasetOnlyKNOWSByItsAtcCodeCannotPairWithItself() throws Exception {
		screen(selfWitnessValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Spironolactona 25mg"),
						DrugReferenceTestSupport.set("C03DA01"), null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.aCoFormulationOrderWithNoAtcCodesIsStillOneOrder}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCoFormulationOrderWithNoAtcCodesIsStillOneOrder() {
		screen(ddinterValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Aspirin and omeprazole 325/40mg"), null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.perOrderStructureRecoversTheNameWitnessTheFlatFallbackHasToDiscard}
	 * (ADR Decision 844).
	 */
	@Test
	public void perOrderStructureRecoversTheNameWitnessTheFlatFallbackHasToDiscard() throws Exception {
		screen(selfWitnessValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Spironolactona 25mg", "Ferrous sulfate (iron) 200mg"),
						DrugReferenceTestSupport.set("C03DA01"), null, null,
						java.util.Arrays.asList(
								new PatientClinicalContext.ActiveDrugOrder("order-1", "Spironolactona 25mg",
										DrugReferenceTestSupport.set("Spironolactona 25mg")),
								new PatientClinicalContext.ActiveDrugOrder("order-2",
										"Ferrous sulfate (iron) 200mg",
										DrugReferenceTestSupport.set("Ferrous sulfate (iron) 200mg")))));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.activeOrdersWithNoAtcCodesAtAllAreStillScreened}
	 * (ADR Decision 844).
	 */
	@Test
	public void activeOrdersWithNoAtcCodesAtAllAreStillScreened() {
		screen(ddinterValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Simvastatin 20mg", "Clarithromycin 500mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.aMultiWordPartnerTokenStillKeysThePairOnce}
	 * (ADR Decision 844).
	 */
	@Test
	public void aMultiWordPartnerTokenStillKeysThePairOnce() throws Exception {
		screen(fixtureValidator("ddi-screening-multiword-partner.json"),
				SCREENING_QUESTION, DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Insulin glargine 20U", "Metoprolol 50mg"),
						null, null, null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.theScreenStandsDownFromAPairTheSubstanceArmReportedInTheOtherDirection}
	 * (ADR Decision 844).
	 */
	@Test
	public void theScreenStandsDownFromAPairTheSubstanceArmReportedInTheOtherDirection() throws Exception {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(CROSS_ARM_FIXTURE);
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Lidocaine 2%", "Chloroprocaine 20mg/mL"), null, null, null);

		DrugReferenceTestSupport.validator(service).validate(
				"Yes — she is on chloroprocaine, and the reference data flags a methemoglobinemia risk.",
				KeptRequests.keep(reading(SCREENING_QUESTION)), context);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.aQuestionAskingWhatToMONITORInTheCurrentMedicationsIsScreened}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionAskingWhatToMONITORInTheCurrentMedicationsIsScreened() {
		for (String question : new String[] { "What should I monitor given her medications?",
				"What should I watch for with his current medications?" }) {
			screen(ddinterValidator(), question, interactingPairContext());
		}

		KeptRequests.assertMade(2);
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.aQuestionAboutHowAMedicationIsMonitoredIsNotScreened}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionAboutHowAMedicationIsMonitoredIsNotScreened() {
		screen(ddinterValidator(),
				"Is her medication adherence being monitored?", interactingPairContext());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code DrugSafetyInteractionScreeningTest.aQuestionNamingTwoDrugsGoesToThePairArmAndNotToTheScreen}
	 * (ADR Decision 844).
	 */
	@Test
	public void aQuestionNamingTwoDrugsGoesToThePairArmAndNotToTheScreen() {
		screen(ddinterValidator(),
				"Does warfarin interact with aspirin, and any of her current medications?",
				interactingPairContext());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code DrugSafetyInteractionScreeningTest.screeningIsCappedAndKeepsTheMostSeverePairs}
	 * (ADR Decision 844).
	 */
	@Test
	public void screeningIsCappedAndKeepsTheMostSeverePairs() {
		screen(ddinterValidator(), SCREENING_QUESTION,
				DrugReferenceTestSupport.screenedSixOrderChart());

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksOfAGroupOfHers());
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
