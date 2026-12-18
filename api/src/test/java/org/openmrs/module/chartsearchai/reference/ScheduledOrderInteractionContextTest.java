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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.Asked;

/**
 * Issue #553: an order scheduled to start in the future is still screened, but no finding's detail these
 * cases reach calls it an active order, and the drug-in-play arm does not state it as her medication.
 * Driven through the public {@code validate(answer, request, Patient)}, so the patient's orders are read by the real {@link PatientClinicalContextBuilder} from the database —
 * {@code ScheduledDrugOrderTestData.xml}'s started Nevirapine and scheduled Rifampicin — and screened over
 * the verbatim DDInter slice that relates the two.
 */
public class ScheduledOrderInteractionContextTest extends ScheduledOrderInteractionContextTestSupport {

	private static final String STARTS = "scheduled to start 2099-01-01";

	private List<SafetyWarning> chips(SafetyCheckRequest.Maker request) {
		return validator.validate("", request, patient);
	}

	private static boolean namesRifampicin(String text) {
		return text != null && text.toLowerCase(Locale.ROOT).contains("rifamp");
	}

	/** The one chip about {@code drug} whose detail names Rifampicin, or an assertion error listing all. */
	private static SafetyWarning chipAbout(List<SafetyWarning> chips, String drug) {
		SafetyWarning found = null;
		for (SafetyWarning chip : chips) {
			if (drug.equals(chip.getDrug()) && namesRifampicin(chip.getDetail())) {
				assertTrue(found == null, "precondition: one chip about " + drug + " naming Rifampicin, were: "
						+ DrugReferenceTestSupport.details(chips));
				found = chip;
			}
		}
		assertTrue(found != null, "precondition: a chip about " + drug + " naming Rifampicin, chips were: "
				+ DrugReferenceTestSupport.details(chips));
		return found;
	}

	private static void assertNoChipCallsRifampicinActive(List<SafetyWarning> chips) {
		for (SafetyWarning chip : chips) {
			assertFalse(chip.getDetail().toLowerCase(Locale.ROOT).contains("active order rifamp"),
					"a scheduled order is never an active order she is taking: " + chip.getDetail());
		}
	}

	@Test
	public void aDrugInPlayNamesHerScheduledOrderAsScheduledWithItsDate() {
		// The ticket's second row: "Dabigatran etexilate interacts with active order Rifampicin".
		List<SafetyWarning> chips = chips(asked("Can I give her amlodipine?").proposing());

		SafetyWarning chip = chipAbout(chips, "Amlodipine");
		assertTrue(chip.getDetail().startsWith("Amlodipine interacts with scheduled order Rifampicin (rifampin), "
				+ STARTS + " — "), "the chip names the order as scheduled, with its start date: " + chip.getDetail());
		assertNoChipCallsRifampicinActive(chips);
		assertTrue(DrugReferenceTestSupport.details(chips).toString().contains("interacts with active order Nevirapine"),
				"the started order beside it is still an active order: " + DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void theScreenStatesThePairButNeverCallsTheScheduledOrderAMedicationSheIsTaking() {
		// The ticket's first row: "Nevirapine interacts with active order Rifampicin (rifampin)", Major.
		List<SafetyWarning> chips = chips(asked("Are there any drug interactions among her current medications?")
				.screeningHerOrders().onlyAboutHerInteractions().coveringHerActiveOrders());

		boolean pairStated = false;
		for (SafetyWarning chip : chips) {
			String drug = chip.getDrug();
			assertFalse(namesRifampicin(drug),
					"the pair has a started side, so it is stated from it and not from her scheduled Rifampicin: "
							+ chip.getDetail());
			if (namesRifampicin(chip.getDetail())) {
				assertTrue(chip.getDetail().contains(" interacts with scheduled order Rifampicin (rifampin), " + STARTS),
						"a finding naming it as the partner says it is scheduled: " + chip.getDetail());
				pairStated |= "Nevirapine".equals(drug);
			}
		}
		assertTrue(pairStated, "precondition: the screen states the Nevirapine x Rifampicin pair, chips were: "
				+ DrugReferenceTestSupport.details(chips));
		assertNoChipCallsRifampicinActive(chips);
	}

	@Test
	public void aQuestionAboutHerScheduledDrugDoesNotCallItOneSheIsTaking() {
		List<SafetyWarning> chips = chips(asked("Can I give her rifampicin?").proposing());

		boolean any = false;
		for (SafetyWarning chip : chips) {
			if (namesRifampicin(chip.getDrug())) {
				any = true;
				assertFalse(chip.isAboutACurrentMedication(),
						"her Rifampicin has not started, so a finding about it is not about a current medication: "
								+ chip.getDetail());
			}
		}
		assertTrue(any, "precondition: a finding about Rifampicin, chips were: " + DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aQuestionAboutHerStartedDrugStillStatesItAsHerMedicationAndNamesTheScheduledPartnerAsScheduled() {
		List<SafetyWarning> chips = chips(asked("Can I give her nevirapine?").proposing());

		SafetyWarning chip = chipAbout(chips, "Nevirapine");
		assertTrue(chip.isAboutACurrentMedication(), "Nevirapine has started: it is her medication");
		assertTrue(chip.getDetail().startsWith("Nevirapine interacts with scheduled order Rifampicin (rifampin), "
				+ STARTS + " — "), chip.getDetail());
		assertNoChipCallsRifampicinActive(chips);
	}

	@Test
	public void theClassArmNamesAScheduledCoMedicationAsScheduledWithItsDate() {
		// The class arm's own sentence ("… is in the same ATC class as active order X"), which a chip
		// states alone or folded onto a rule chip about the same order.
		executeDataSet("ScheduledStavudineOrderTestData.xml");
		List<SafetyWarning> chips = chips(asked("Can I give her lamivudine?").proposing());

		boolean classSentence = false;
		for (SafetyWarning chip : chips) {
			String detail = chip.getDetail();
			assertFalse(detail.toLowerCase(Locale.ROOT).contains("active order stavudine"),
					"a scheduled order is never an active order she is taking: " + detail);
			classSentence |= detail.contains(" as scheduled order Stavudine, " + STARTS + " — ");
		}
		assertTrue(classSentence, "the class sentence names the order as scheduled, with its date, chips were: "
				+ DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aScheduledCoMedicationReachedByItsAtcCodeIsNamedAsScheduled() {
		// The class arm's code walk, which reads a co-medication off the orders carrying a CHART-recorded
		// ATC code rather than off an order's name.
		executeDataSet("ScheduledStavudineOrderTestData.xml");
		DrugReferenceTestSupport.mapConceptToAtc(9555, "J05AF04");
		List<SafetyWarning> chips = chips(asked("Can I give her lamivudine?").proposing());

		boolean classSentence = false;
		for (SafetyWarning chip : chips) {
			assertFalse(chip.getDetail().toLowerCase(Locale.ROOT).contains("active order stavudine"),
					"a scheduled order is never an active order she is taking: " + chip.getDetail());
			classSentence |= chip.getDetail().contains(" as scheduled order Stavudine, " + STARTS + " — ");
		}
		assertTrue(classSentence, "the class sentence names the order as scheduled, with its date, chips were: "
				+ DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aFoldedChipNamesItsScheduledPartnerAsScheduledInBothSentences() {
		// The rule chip and the class arm's sentence about the same order share one detail (issue #88), so
		// both halves must name it one way.
		executeDataSet("ScheduledAspirinOrderTestData.xml");
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterServiceWithGroups())
				.validate("", asked("Can I give ibuprofen?").proposing(), Context.getPatientService().getPatient(6));

		boolean folded = false;
		for (SafetyWarning chip : chips) {
			String detail = chip.getDetail();
			assertFalse(detail.toLowerCase(Locale.ROOT).contains("active order"),
					"a scheduled order is never an active order she is taking: " + detail);
			if (detail.contains(" interacts with scheduled order ") && detail.contains(" is in the same ")) {
				folded = true;
				assertTrue(detail.matches("(?s).* interacts with scheduled order [^—]*, " + STARTS + " — .*"
						+ " as scheduled order [^—]*, " + STARTS + " — .*"),
						"both sentences name the order as scheduled, with its date: " + detail);
			}
		}
		assertTrue(folded, "precondition: a folded chip, chips were: " + DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aCoMedicationAStartedOrderAlsoCarriesIsStillAnActiveOrder() {
		// One co-medication read off two orders: the scheduled one by its concept's ATC code, a started one
		// by its name. She is taking it, so the class sentence must not call it scheduled.
		executeDataSet("ScheduledStavudineOrderTestData.xml");
		executeDataSet("StartedStavudineOrderTestData.xml");
		DrugReferenceTestSupport.mapConceptToAtc(9555, "J05AF04");
		List<SafetyWarning> chips = chips(asked("Can I give her lamivudine?").proposing());

		boolean classSentence = false;
		boolean ordersNamed = false;
		for (SafetyWarning chip : chips) {
			if (chip.statesOrdersSharingASubstance()) {
				// Issue #477's finding names each ORDER, and one of the two has not started (review round 3
				// of PR #559): it names both, each as what it is.
				assertEquals("Stavudine is in active order Stavudine 30mg and scheduled order Stavudine ("
						+ STARTS + ") — possible duplicate therapy", chip.getDetail());
				ordersNamed = true;
				continue;
			}
			assertFalse(chip.getDetail().contains("scheduled order Stavudine"),
					"a co-medication a started order carries is not a scheduled one: " + chip.getDetail());
			classSentence |= chip.getDetail().contains(" as active order Stavudine");
		}
		assertTrue(classSentence && ordersNamed, "precondition: the class sentence and the duplicate-therapy "
				+ "finding name Stavudine, chips were: " + DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aScreenedPairOfAStartedAndAScheduledOrderIsStatedFromTheStartedSide() {
		// The slice files Rifampicin ahead of Amlodipine, so in dataset order the screen would state their
		// Major pair with the order that has NOT started as its subject — and its current-medication clause
		// would be false of it. A started subject is visited first instead.
		executeDataSet("StartedAmlodipineOrderTestData.xml");
		List<SafetyWarning> chips = chips(asked("Are there any drug interactions among her current medications?")
				.screeningHerOrders().onlyAboutHerInteractions().coveringHerActiveOrders());

		SafetyWarning chip = null;
		for (SafetyWarning candidate : chips) {
			assertFalse(namesRifampicin(candidate.getDrug()),
					"no pair with a started side takes her scheduled Rifampicin as its subject: " + candidate.getDetail());
			if ("Amlodipine".equals(candidate.getDrug()) && namesRifampicin(candidate.getDetail())) {
				assertTrue(chip == null, "precondition: one chip about Amlodipine naming Rifampicin, were: "
						+ DrugReferenceTestSupport.details(chips));
				chip = candidate;
			}
		}
		assertTrue(chip != null, "the screen states the pair from Amlodipine, chips were: "
				+ DrugReferenceTestSupport.details(chips));
		assertTrue(chip.getDetail().startsWith("Amlodipine interacts with scheduled order Rifampicin (rifampin), "
				+ STARTS + " — "), "naming the scheduled order as scheduled, with its date: " + chip.getDetail());
		assertTrue(chip.isAboutACurrentMedication(), "and about a medication she is taking: " + chip.getDetail());
	}

	@Test
	public void aScreenedPairOfTwoScheduledOrdersNamesBothAsScheduledAndStaysAboutHerMedication() {
		// No started side to state it from, so the subject is a scheduled order and the detail says so.
		// The referent stays the order-driven arm's: the proposal clause on a screening question is issue
		// #348's defect (ADR Decision 126).
		executeDataSet("ScheduledAmlodipineOrderTestData.xml");
		List<SafetyWarning> chips = chips(asked("Are there any drug interactions among her current medications?")
				.screeningHerOrders().onlyAboutHerInteractions().coveringHerActiveOrders());

		boolean pair = false;
		for (SafetyWarning chip : chips) {
			if (namesRifampicin(chip.getDrug()) && chip.getDetail().contains("Amlodipine")) {
				pair = true;
				assertTrue(chip.getDetail().startsWith("Rifampicin (rifampin), " + STARTS
						+ ", interacts with scheduled order Amlodipine, " + STARTS + " — "),
						"both sides named as scheduled, with their dates: " + chip.getDetail());
				assertTrue(chip.isAboutACurrentMedication(), chip.getDetail());
			}
		}
		assertTrue(pair, "precondition: the screen states the pair, chips were: " + DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aScheduledPartnerIsNotMergedIntoAMechanismItSharesWithAnActiveOrder() throws IOException {
		// collapseSharedMechanisms states one mechanism once, naming every order it covers in ONE phrase —
		// which would call the scheduled Methylprednisolone an active order beside the started Prednisone.
		executeDataSet("ScheduledCorticosteroidOrderTestData.xml");
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(
				DrugReferenceTestSupport.DDI_SHARED_MECHANISM_PARTNERS))
				.validate("", asked(DrugReferenceTestSupport.SHARED_MECHANISM_QUESTION).proposing(), patient);

		boolean scheduled = false;
		boolean active = false;
		for (SafetyWarning chip : chips) {
			String lower = chip.getDetail().toLowerCase(Locale.ROOT);
			if (!chip.getDetail().contains(DrugReferenceTestSupport.SHARED_MECHANISM_TEXT)) {
				continue;
			}
			if (lower.contains("methylprednisolone")) {
				assertFalse(lower.contains("prednisone 5mg") || lower.contains("prednisone and")
						|| lower.contains("and prednisone"), "the scheduled order keeps a chip of its own: " + chip.getDetail());
				assertTrue(chip.getDetail().contains(" interacts with scheduled order ")
						&& chip.getDetail().contains(STARTS), "named as scheduled, with its date: " + chip.getDetail());
				scheduled = true;
			} else if (lower.contains("prednisone")) {
				assertTrue(chip.getDetail().contains(" interacts with active order "), chip.getDetail());
				active = true;
			}
		}
		assertTrue(scheduled && active, "precondition: the mechanism is stated about both orders, chips were: "
				+ DrugReferenceTestSupport.details(chips));
	}

	@Test
	public void aContraindicationAboutHerScheduledOrderSaysItHasNotStartedWithItsDate() {
		// Review round 1 of PR #559: the active-order contraindication arm keeps the current-medication
		// referent (ADR Decision 126), so the chip itself must say the order has not started — and so must
		// the drug-in-play arm's, on a question listing the drug as one she is on.
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Rifampicin");
		for (Asked question : new Asked[] {
				asked("Are there any drug interactions among her current medications?").screeningHerOrders()
						.onlyAboutHerInteractions().coveringHerActiveOrders(),
				asked("Her current medications are nevirapine and rifampicin. Any interactions?")
						.coveringHerActiveOrders() }) {
			List<SafetyWarning> chips = chips(question);
			SafetyWarning chip = null;
			for (SafetyWarning candidate : chips) {
				if (SafetyWarning.TYPE_CONTRAINDICATION.equals(candidate.getType())
						&& namesRifampicin(candidate.getDrug())) {
					assertTrue(chip == null, "precondition: one contraindication about Rifampicin, were: "
							+ DrugReferenceTestSupport.details(chips));
					chip = candidate;
				}
			}
			assertTrue(chip != null,
					question.words() + " — precondition: a contraindication about Rifampicin, chips were: "
							+ DrugReferenceTestSupport.details(chips));
			assertTrue(chip.isAboutACurrentMedication(), question.words() + " — the referent stays her medication's: "
					+ chip.getDetail());
			assertTrue(chip.getDetail().endsWith(" Her order for Rifampicin (rifampin) has not started: it is "
					+ STARTS + "."), question.words() + " — the chip says the order has not started, with its date: "
					+ chip.getDetail());
		}
	}

	@Test
	public void aQuestionListingHerScheduledDrugAsCurrentKeepsItsReferentAndStatesItsDate() {
		// Review round 1 of PR #559: a question that LISTS the drug proposes nothing about it, so the
		// withholding clause would be ADR Decision 72's defect. The ticket's third row, and a listing
		// question that proposes another drug.
		for (Asked question : new Asked[] {
				asked("Her current medications are nevirapine and rifampicin. Any interactions?")
						.coveringHerActiveOrders(),
				asked("She is on nevirapine and rifampicin. Can I give her amlodipine?")
						.listingAsHers("Nevirapine", "Rifampicin") }) {
			List<SafetyWarning> chips = chips(question);
			SafetyWarning chip = null;
			for (SafetyWarning candidate : chips) {
				if (namesRifampicin(candidate.getDrug()) && candidate.getDetail().contains("Nevirapine")) {
					assertTrue(chip == null, "precondition: one chip about Rifampicin naming Nevirapine, were: "
							+ DrugReferenceTestSupport.details(chips));
					chip = candidate;
				}
			}
			assertTrue(chip != null,
					question.words() + " — precondition: a chip about Rifampicin naming Nevirapine, chips were: "
							+ DrugReferenceTestSupport.details(chips));
			assertTrue(chip.isAboutACurrentMedication(), question.words() + " — a listed drug is not a proposal: "
					+ chip.getDetail());
			assertTrue(chip.getDetail().startsWith("Rifampicin (rifampin), " + STARTS
					+ ", interacts with active order Nevirapine"), question.words()
					+ " — the subject is named as scheduled, with its date: " + chip.getDetail());
		}
	}

	@Test
	public void aListingQuestionProposingHerScheduledDrugStatesTheProposal() {
		// The other value of the listing exemption: the drug the question PROPOSES keeps the proposal.
		List<SafetyWarning> chips = chips(asked("She is on nevirapine. Can I give her rifampicin?")
				.listingAsHers("Nevirapine"));

		boolean any = false;
		for (SafetyWarning chip : chips) {
			if (namesRifampicin(chip.getDrug())) {
				any = true;
				assertFalse(chip.isAboutACurrentMedication(),
						"the question proposes her not-started Rifampicin: " + chip.getDetail());
			}
		}
		assertTrue(any, "precondition: a finding about Rifampicin, chips were: " + DrugReferenceTestSupport.details(chips));
	}

	/** The one duplicate-therapy chip (issue #477) among {@code chips}, or an assertion error listing all. */
	private static SafetyWarning duplicateTherapyChip(List<SafetyWarning> chips) {
		SafetyWarning found = null;
		for (SafetyWarning chip : chips) {
			if (chip.getDetail().endsWith(" — possible duplicate therapy") && namesRifampicin(chip.getDrug())) {
				assertTrue(found == null, "precondition: one duplicate-therapy chip, were: "
						+ DrugReferenceTestSupport.details(chips));
				found = chip;
			}
		}
		assertTrue(found != null, "precondition: a duplicate-therapy chip, chips were: "
				+ DrugReferenceTestSupport.details(chips));
		return found;
	}

	@Test
	public void aDuplicateTherapyFindingNamesHerScheduledOrderAsScheduledWithItsDate() {
		// Review round 3 of PR #559: a started Rifampicin order beside the scheduled one raises issue #477's
		// finding on the screen, on a question about another drug and on one about Rifampicin itself.
		executeDataSet("StartedRifampicinOrderTestData.xml");
		String orders = "active order Rifampicin 300mg and scheduled order Rifampicin (" + STARTS + ")"
				+ " — possible duplicate therapy";
		for (Asked question : new Asked[] {
				asked("Are there any drug interactions among her current medications?").screeningHerOrders()
						.onlyAboutHerInteractions().coveringHerActiveOrders(),
				asked("Can I give her amlodipine?").proposing() }) {
			List<SafetyWarning> chips = chips(question);
			assertEquals("Rifampicin (rifampin) is in " + orders, duplicateTherapyChip(chips).getDetail(),
					question.words());
		}
		assertEquals("Rifampicin (rifampin) is already in " + orders,
				duplicateTherapyChip(chips(asked("Can I give her rifampicin?").proposing())).getDetail());
	}

	@Test
	public void aDuplicateTherapyFindingAboutTwoScheduledOrdersCallsNeitherActiveNorAlreadyHers() {
		// The other value of the split above: no carrier has started, so no "active order" and no "already".
		executeDataSet("ScheduledRifampicinOrderTestData.xml");
		String orders = "scheduled orders Rifampicin (" + STARTS + ") and Rifampicin 300mg (" + STARTS + ")"
				+ " — possible duplicate therapy";
		for (Asked question : new Asked[] {
				asked("Are there any drug interactions among her current medications?").screeningHerOrders()
						.onlyAboutHerInteractions().coveringHerActiveOrders(),
				asked("Can I give her rifampicin?").proposing() }) {
			List<SafetyWarning> chips = chips(question);
			assertEquals("Rifampicin (rifampin) is in " + orders, duplicateTherapyChip(chips).getDetail(),
					question.words());
		}
	}

	@Test
	public void aScheduledOrderWithNoReadableNameIsStillNamedAsScheduled() {
		// Review round 3 of PR #559: an order the builder can identify only by its ATC codes takes
		// namedByCodesOnly's rung, which must carry the start date as the named rung does.
		DrugReferenceTestSupport.mapConceptToAtc(9554, "J04AB02");
		DrugReferenceTestSupport.makeOrderNameless(9554, 9554);
		List<SafetyWarning> chips = chips(asked("Can I give her amlodipine?").proposing());

		SafetyWarning chip = chipAbout(chips, "Amlodipine");
		assertTrue(chip.getDetail().startsWith("Amlodipine interacts with scheduled order Rifampicin (rifampin), "
				+ STARTS + " — "), "the chip names the order as scheduled, with its start date: " + chip.getDetail());
		assertNoChipCallsRifampicinActive(chips);
	}

	/**
	 * What a reader outside the package reads of a finding's scheduled start is a copy (ADR Decision 847): setting the
	 * date read changes neither the finding's own nor the next reading. The finding is the contraindication about her
	 * scheduled Rifampicin that {@link #aContraindicationAboutHerScheduledOrderSaysItHasNotStartedWithItsDate} reads.
	 */
	@Test
	public void aReadingOfAFindingsScheduledStartIsACopy() {
		DrugReferenceTestSupport.recordFreeTextAllergy(patient, 88, "Rifampicin");
		List<SafetyWarning> chips = chips(asked("Are there any drug interactions among her current medications?")
				.screeningHerOrders().onlyAboutHerInteractions().coveringHerActiveOrders());
		SafetyWarning chip = null;
		for (SafetyWarning candidate : chips) {
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(candidate.getType())
					&& namesRifampicin(candidate.getDrug())) {
				assertTrue(chip == null, "precondition: one contraindication about Rifampicin, were: "
						+ DrugReferenceTestSupport.details(chips));
				chip = candidate;
			}
		}
		assertTrue(chip != null && chip.orderScheduledStart() != null, "precondition: a contraindication about her "
				+ "scheduled Rifampicin, with its start, were: " + DrugReferenceTestSupport.details(chips));
		long start = chip.orderScheduledStart().getTime();

		SafetyWarningReadings.orderScheduledStart(chip).setTime(start + 1L);

		assertEquals(start, chip.orderScheduledStart().getTime(), "the finding's own start");
		assertEquals(start, SafetyWarningReadings.orderScheduledStart(chip).getTime(), "the next reading");
	}

	/**
	 * What a reader outside the package reads of the starts of a finding's scheduled partners is a copy too (ADR
	 * Decision 847): the map refuses a change, and setting a date read changes neither the finding's own nor the next
	 * reading. The finding is the pair of her started Amlodipine and her scheduled Rifampicin that
	 * {@link #aScreenedPairOfAStartedAndAScheduledOrderIsStatedFromTheStartedSide} reads.
	 */
	@Test
	public void aReadingOfTheStartsOfAFindingsScheduledPartnersIsACopy() {
		executeDataSet("StartedAmlodipineOrderTestData.xml");
		List<SafetyWarning> chips = chips(asked("Are there any drug interactions among her current medications?")
				.screeningHerOrders().onlyAboutHerInteractions().coveringHerActiveOrders());
		SafetyWarning chip = chipAbout(chips, "Amlodipine");
		assertFalse(chip.partnerScheduledStarts().isEmpty(), "precondition: the pair's partner is her scheduled order, "
				+ "were: " + DrugReferenceTestSupport.details(chips));

		Map<String, Date> read = SafetyWarningReadings.partnerScheduledStarts(chip);

		assertEquals(chip.partnerScheduledStarts().keySet(), read.keySet());
		assertThrows(UnsupportedOperationException.class, () -> read.put("another order", new Date()));
		for (Map.Entry<String, Date> partner : read.entrySet()) {
			long start = partner.getValue().getTime();
			partner.getValue().setTime(start + 1L);
			assertEquals(start, chip.partnerScheduledStarts().get(partner.getKey()).getTime(),
					"the finding's own start");
			assertEquals(start, SafetyWarningReadings.partnerScheduledStarts(chip).get(partner.getKey()).getTime(),
					"the next reading");
		}
	}
}
