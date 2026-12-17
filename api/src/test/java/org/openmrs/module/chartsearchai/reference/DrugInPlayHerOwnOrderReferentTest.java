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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * A drug in play that is one of the patient's OWN active orders states the current-medication call,
 * not the proposal call — issue #402, ADR Decision 123.
 *
 * <p><b>The defect.</b> Asked <em>"Is it safe to add prednisone for her?"</em> about a patient holding
 * an active {@code Prednisone Co 5mg} order, the answer opened <em>"No — Prednisone should not be
 * added"</em>. The drug-in-play arm stated the proposal referent for every drug the question or the
 * answer put in play, so nothing in the finding told the model the drug was already hers. The arm now
 * states the current-medication referent where the drug's substance is one her active orders establish
 * she takes, and it does so at every site the arm builds a finding at: one referent per drug in play, so
 * the prompt's ranking sentence cannot hand the lead to a finding stating the other one.
 *
 * <p>The dose check is the one site read off the CHIP: an overdose finding never reaches the prompt's
 * records, so its referent is what the wire publishes and nothing else. A drug only the ANSWER names is
 * read off the chips too, because only the post-answer pass puts it in play.
 *
 * <p><b>A drug every order of which is coded only as a locally applied presentation keeps the proposal
 * call where the data also files it outside those groups</b>, because the question may be proposing that
 * other presentation: review round 1 of PR #544 measured a Major bleeding finding about
 * <em>"Can I start her on oral diclofenac?"</em> over a {@code Voltaren gel} order losing its refusal.
 */
public class DrugInPlayHerOwnOrderReferentTest extends DrugInPlayHerOwnOrderReferentTestSupport {

	/** A dose the curated seed's adult ibuprofen band trips on its DAILY ceiling: 3200 mg/day against
	 *  2400. */
	private static final String DAILY_EXCESS = "Ibuprofen 800 mg four times a day.";

	/** A dose its paediatric band trips on the PER-DOSE ceiling alone at 20 kg: 400 mg against 10 mg/kg,
	 *  while 1200 mg/day does not exceed that band's 1200 ({@code WeightAwareOverdoseTest}'s arrangement). */
	private static final String PER_DOSE_EXCESS = "Ibuprofen 400 mg every 8 hours.";

	/** The one dose warning the real validator raises for {@code answer} over the curated seed, asked
	 *  whether ibuprofen is safe for her; {@code ceiling} is the words that say which of the dose check's
	 *  two sentences it is. */
	private static SafetyWarning overdoseChip(String answer, PatientClinicalContext context, String ceiling) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning chip : DrugReferenceTestSupport.validator(DrugReferenceTestSupport.curatedService())
				.validate(answer, asked("Is ibuprofen safe for her?").proposing(), context)) {
			if (SafetyWarning.TYPE_OVERDOSE.equals(chip.getType())) {
				out.add(chip);
			}
		}
		assertEquals(1, out.size(), "precondition: the stated dose trips the curated band once: " + out);
		assertTrue(out.get(0).getDetail().contains(ceiling),
				"precondition: the " + ceiling + " sentence is the one raised: " + out.get(0).getDetail());
		return out.get(0);
	}

	/** A chart of age {@code age} and weight {@code weightKg} whose one active order, where {@code order}
	 *  is not null, is that ibuprofen prescription. */
	private static PatientClinicalContext ibuprofenChart(int age, Double weightKg, String order) {
		return DrugReferenceTestSupport.ctx(age, weightKg,
			order == null ? null : DrugReferenceTestSupport.set(order), null, null, null);
	}

	/**
	 * The ANSWER half of the referent, on the pass the wire publishes: a drug of hers that only the answer
	 * names states the current-medication referent on its chips, beside the question's own drug, which she
	 * does not take and which stays a proposal. The question alone raises no chip about her two drugs, so
	 * every chip about them here was raised because the answer named them.
	 */
	@Test
	public void aDrugOfHersOnlyTheAnswerNamesIsAboutACurrentMedicationOnTheChipsPass() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.ddiFixtureService(ALIAS_FIXTURE);
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, null, "Simvastatin",
			"Clarithromycin");
		String question = "Is it safe to give her warfarin?";
		String answer = "Warfarin can be given. She also takes simvastatin and clarithromycin.";
		Set<String> hers = new HashSet<String>(Arrays.asList("simvastatin", "clarithromycin"));
		for (SafetyWarning chip : DrugReferenceTestSupport.validator(service).validate("", asked(question).proposing(),
				context)) {
			assertFalse(hers.contains(chip.getDrug().toLowerCase()),
					"precondition: the question alone raises no chip about her drugs: " + chip.getDetail());
		}

		Set<String> subjects = new HashSet<String>();
		for (SafetyWarning chip : DrugReferenceTestSupport.validator(service).validate(answer,
				asked(question).proposing(), context)) {
			String drug = chip.getDrug().toLowerCase();
			subjects.add(drug);
			if (hers.contains(drug)) {
				assertTrue(chip.isAboutACurrentMedication(),
						"only the answer named this drug, and it is one of her orders: " + chip.getDetail());
			}
			else {
				assertEquals("warfarin", drug, "the arrangement's third subject is the question's: " + chip.getDetail());
				assertFalse(chip.isAboutACurrentMedication(),
						"the question proposed warfarin and she does not take it: " + chip.getDetail());
			}
		}
		assertTrue(subjects.containsAll(hers) && subjects.contains("warfarin"),
				"precondition: the answer pass raised chips about both of her drugs and the question's: " + subjects);
	}

	/**
	 * The DOSE check runs in the same loop as every other site, so both of its sentences state the same
	 * referent: her own ibuprofen order, and a stated dose over one ceiling of the curated seed's band.
	 * Read off the chip, since an overdose finding never reaches the prompt's records.
	 */
	@Test
	public void aDoseWarningAboutADrugInPlayThatIsHerOwnOrderIsAboutACurrentMedication() {
		SafetyWarning daily = overdoseChip(DAILY_EXCESS,
			ibuprofenChart(60, null, DrugReferenceTestSupport.IBUPROFEN_ORDER), "mg/day maximum");
		SafetyWarning perDose = overdoseChip(PER_DOSE_EXCESS,
			ibuprofenChart(5, 20.0, DrugReferenceTestSupport.IBUPROFEN_ORDER), "per-dose maximum");

		assertTrue(daily.isAboutACurrentMedication(), "the dose is of her own ibuprofen order: " + daily.getDetail());
		assertTrue(perDose.isAboutACurrentMedication(),
				"the dose is of her own ibuprofen order: " + perDose.getDetail());
	}

	/** And the dose check's negative control: the same doses of a drug she does not take are proposals. */
	@Test
	public void aDoseWarningAboutADrugSheDoesNotTakeIsNotAboutACurrentMedication() {
		SafetyWarning daily = overdoseChip(DAILY_EXCESS, ibuprofenChart(60, null, null), "mg/day maximum");
		SafetyWarning perDose = overdoseChip(PER_DOSE_EXCESS, ibuprofenChart(5, 20.0, null), "per-dose maximum");

		assertFalse(daily.isAboutACurrentMedication(), "she is on no ibuprofen: " + daily.getDetail());
		assertFalse(perDose.isAboutACurrentMedication(), "she is on no ibuprofen: " + perDose.getDetail());
	}

	/** The ATC codes the data files the question's drug under, over every row of its substance the
	 *  question or her orders resolved — what a case's premise about which groups those are is asked of. */
	private static Set<String> codesOfTheQuestionsDrug(DrugReferenceService service, PatientClinicalContext context,
			String question) {
		Set<Object> asked = new HashSet<Object>();
		List<DrugReference> rows = new ArrayList<DrugReference>(service.findImpliedByQuery(question));
		for (DrugReference row : rows) {
			asked.add(row.substanceGroupKey());
		}
		rows.addAll(service.findForActiveOrders(context));
		Set<String> codes = new LinkedHashSet<String>();
		for (DrugReference row : rows) {
			if (asked.contains(row.substanceGroupKey())) {
				codes.addAll(row.normalizedAtcCodes());
			}
		}
		return codes;
	}

	/** That the data files the question's drug under no other group: it files the question's
	 *  drug under ATC codes, and {@link DrugReference#isLocallyAppliedAtcCode} answers true for each. */
	private static void assertEveryCodeOfTheQuestionsDrugIsLocallyApplied(DrugReferenceService service,
			PatientClinicalContext context, String question) {
		Set<String> codes = codesOfTheQuestionsDrug(service, context, question);
		assertFalse(codes.isEmpty(), "the data files the question's drug under ATC codes");
		for (String code : codes) {
			assertTrue(DrugReference.isLocallyAppliedAtcCode(code),
					"the data files the question's drug under locally applied groups alone: " + codes);
		}
	}

	/**
	 * The premise of {@code DrugInPlayHerOwnOrderReferentChartTest.aDrugSheHoldsOnlyAsALocallyAppliedPresentationStillStatesTheProposalCall}:
	 * the shipped data files diclofenac under a code outside the locally applied groups, so an oral course is another
	 * presentation for the question to propose (ADR Decision 846).
	 */
	@Test
	public void theDataFilesOralDiclofenacUnderACodeOutsideTheLocallyAppliedGroups() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		boolean filedOutsideThoseGroups = false;
		for (String code : codesOfTheQuestionsDrug(service, voltarenGelBesideWarfarin(service), ORAL_DICLOFENAC)) {
			filedOutsideThoseGroups |= !DrugReference.isLocallyAppliedAtcCode(code);
		}
		assertTrue(filedOutsideThoseGroups,
				"the data files diclofenac under a code outside the locally applied groups");
	}

	/**
	 * The premise of {@code DrugInPlayHerOwnOrderReferentChartTest.aDrugTheDataFilesOnlyUnderLocallyAppliedGroupsStatesTheCurrentMedicationCall}
	 * (ADR Decision 846).
	 */
	@Test
	public void theDataFilesSalicylicAcidOnlyUnderLocallyAppliedGroups() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		assertEveryCodeOfTheQuestionsDrugIsLocallyApplied(service, salicylicAcidBesideMethotrexate(service),
				SALICYLIC_ACID);
	}

	/**
	 * The premise of {@code DrugInPlayHerOwnOrderReferentChartTest.aSystemicDrugTheDataFilesOnlyUnderALocallyAppliedGroupStatesTheCurrentMedicationCall}
	 * (ADR Decision 846).
	 */
	@Test
	public void theDataFilesSulfasalazineOnlyUnderALocallyAppliedGroup() {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		assertEveryCodeOfTheQuestionsDrugIsLocallyApplied(service, sulfasalazineBesideWarfarin(service), SULFASALAZINE);
	}

	/**
	 * The premise of {@code DrugInPlayHerOwnOrderReferentChartTest.anOrderCarryingALocallyAppliedCodeBesideSystemicOnesStatesTheCurrentMedicationCall}:
	 * her aspirin order mixes a locally applied code with systemic ones, so that case tells every code from any (ADR
	 * Decision 846).
	 */
	@Test
	public void herAspirinOrderMixesALocallyAppliedCodeWithSystemicOnes() {
		boolean anyLocallyApplied = false;
		boolean everyLocallyApplied = true;
		for (String code : DrugReferenceTestSupport.ASPIRIN_ORDER_CODES) {
			anyLocallyApplied |= DrugReference.isLocallyAppliedAtcCode(code);
			everyLocallyApplied &= DrugReference.isLocallyAppliedAtcCode(code);
		}
		assertTrue(anyLocallyApplied && !everyLocallyApplied,
				"the order mixes a locally applied code with systemic ones: "
						+ DrugReferenceTestSupport.ASPIRIN_ORDER_CODES);
	}

	/**
	 * The premise of {@code DrugInPlayHerOwnOrderReferentChartTest.anOrderThatDoesNotEstablishTheDrugIsNotAskedWhichPresentationSheTakes}:
	 * the tablet's code is a systemic one, so it would keep the drug hers if it counted (ADR Decision 846).
	 */
	@Test
	public void theTabletsCodeIsASystemicOne() {
		assertFalse(DrugReference.isLocallyAppliedAtcCode(TABLET_CODE), "the tablet's code is a systemic one");
	}
}
