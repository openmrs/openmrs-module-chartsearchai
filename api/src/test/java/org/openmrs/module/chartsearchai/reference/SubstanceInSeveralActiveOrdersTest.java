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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Whether a drug in play that the patient already receives through MORE THAN ONE active order is
 * said to be — issue #477 — and, where the question proposes it, through one (issue #548, whose other
 * cases are {@code ProposedDrugAlreadyInHerOrdersTest} and {@code ProposedDrugAlreadyInHerOrdersChartTest}).
 *
 * <p><b>The defect.</b> The class arm's restating-existing-therapy skip
 * ({@code DrugSafetyValidator.classRelationships}) is right for one co-medication and blind to a
 * second: every order of one substance is one co-medication (issue #186), so a patient on two
 * tuberculosis combinations that both contain rifampicin, asked about rifampicin, heard that it
 * interacts with the pyrazinamide IN those combinations — and nothing saying she already receives
 * rifampicin, twice.
 *
 * <p><b>What decides that an order carries the substance</b> is its DISPLAY — the name the chip
 * prints — through {@link DrugReferenceService#findNamedSubstances}, never another of its recorded
 * names (issue #293's rule) and never a shared ATC code alone (this knowledge base files
 * {@code Omeprazole} under esomeprazole's code). Both are pinned below by a case that would name an
 * order which does not contain the substance.
 */
public class SubstanceInSeveralActiveOrdersTest extends SubstanceInSeveralActiveOrdersTestSupport {

	/** The finding for one order carrying the drug a question proposes (issue #548). The order is a
	 *  combination, so adding rifampicin would duplicate the rifampicin it carries and not the order (review
	 *  round 3 of PR #554). */
	private static final String RIFAMPICIN_IN_RHZ = "Rifampicin (rifampin) is already in active order " + RHZ
			+ " — adding it would duplicate the Rifampicin (rifampin) that order carries";

	private static final String OMEPRAZOLE_IN_ITS_OWN = "Omeprazole is already in active order Omeprazole 20mg"
			+ " — adding it would duplicate that order";

	/** The finding that her two orders share a substance, which a question putting a drug in play states
	 *  too, after every other finding (issue #477's decision comment; {@code OrdersSharingASubstanceTest}). */
	private static final String SHARED_BY_BOTH = "Isoniazid, Pyrazinamide and Rifampicin (rifampin) are in"
			+ " active orders " + RHZ + " and " + RHZE + " — possible duplicate therapy";

	@Test
	public void aDrugInPlayThatTwoOfHerOrdersContainIsNamedAsAlreadyTakenInBoth() throws IOException {
		List<SafetyWarning> warnings = chips(FIXTURE, asked(QUESTION).proposing(), twoTuberculosisCombinations());

		// The whole response, so the finding's POSITION is decided rather than incidental, and so the
		// chips this issue must not move are held too: the Major against pyrazinamide and the Minor
		// against isoniazid are the reference data's relationships with her regimen's OTHER
		// constituents, which the issue leaves standing. Last, the finding that her two orders share
		// those substances, which a question putting a drug in play states too (ADR Decision 116).
		assertEquals(Arrays.asList(
				"Rifampicin (rifampin) interacts with active order Pyrazinamide — Major. A two-month regimen"
						+ " consisting of rifampin (RIF) and pyrazinamide (PZA) for the treatment of latent"
						+ " tuberculosis infection (LTBI) has been associated with liver injury resulting in high"
						+ " rates of hospitalization and death. The exact mechanism of interaction is unknown,"
						+ " although both agents are individually hepatotoxic and may have additive effects on"
						+ " the liver during coadministration.",
				"Rifampicin (rifampin) interacts with active order Isoniazid — Minor. The risk of"
						+ " hepatotoxicity is greater when rifampin and isoniazid are given concomitantly than"
						+ " when either drug is given alone. Rifampin appears to alter the metabolism of isoniazid"
						+ " and increase the amount of toxic metabolites. Theoretically, a similar reaction may"
						+ " occur with rifabutin and isoniazid. Patients who are elderly, have hepatic impairment,"
						+ " are slow acetylators of isoniazid, drink alcohol daily, are female, or are taking"
						+ " other strong CYP450-inducing agents may be at greater risk of hepatotoxicity.",
				RIFAMPICIN_IN_BOTH, SHARED_BY_BOTH),
				DrugReferenceTestSupport.details(warnings));
		SafetyWarning finding = warnings.get(2);
		assertEquals(Arrays.asList(RHZ, RHZE), finding.namedPartners(),
				"the orders the finding names, structurally — every interaction chip states them");
		assertEquals(SafetyWarning.TYPE_INTERACTION, finding.getType());
		assertEquals(null, finding.getSeverity(), "nothing rates this relationship");
		assertTrue(finding.isAboutACurrentMedication(),
				"the drug-in-play arm states ONE referent for the drug in play at every site, and rifampicin is "
						+ "in her own orders: one finding stating another call beside the rule chips is issue "
						+ "#402's reverted one-site shape (ADR Decisions 112, 123)");
	}

	@Test
	public void theFindingIsNotCountedAsAnInteractionPairFound() throws IOException {
		// interactionPairs counts rated rule PAIRS, and this finding relates the drug to no partner
		// substance: counted, it would publish three pairs found beside two rule chips.
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(
				DrugReferenceTestSupport.ddiFixtureService(FIXTURE))
				.validate("", asked(QUESTION).proposing(), twoTuberculosisCombinations(), null, null, sink);

		assertEquals(1, alreadyIn(warnings).size(),
				"precondition: the finding was raised in this pass: " + warnings);
		assertEquals(2, sink.stated().getFound(), "the two rule pairs and nothing else");
		assertEquals(2, sink.stated().getReported());
	}

	@Test
	public void oneOrderContainingItIsStillRestatingExistingTherapy() throws IOException {
		// The skip's own case, issue #185: one order carrying the substance is the drug itself, and
		// saying it duplicates itself is the defect that issue removed. On a question that does not
		// PROPOSE the drug: since issue #548 a proposal of it is told the order already carries it
		// (the case below), and this question asks about the drug she is on. Her pyrazinamide in an order of its own is
		// the arm's partner: the combination's own constituents are no pair of it (ADR Decision 624).
		PatientClinicalContext context = contextOf(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
				DrugReferenceTestSupport.activeOrder("order-pza", "Pyrazinamide"));

		List<SafetyWarning> warnings = chips(FIXTURE, asked("What is her rifampicin dose?"), context);
		assertTrue(warnings.stream().anyMatch(w -> w.getDrug().startsWith("Rifampicin")),
				"precondition: the question puts rifampicin in play and the arm raises its chips: "
						+ DrugReferenceTestSupport.details(warnings));
		assertNoneAlreadyIn(warnings);
	}

	@Test
	public void aProposalOfTheDrugOneOfHerOrdersCarriesIsToldThatOrderCarriesIt() throws IOException {
		// Issue #548: proposing a drug one of her orders already carries would duplicate that order, so
		// the one order is named — the case above's chart, asked the proposal this class asks.
		PatientClinicalContext context = contextOf(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ));

		List<SafetyWarning> found = alreadyIn(chips(FIXTURE, asked(QUESTION).proposing(), context));

		assertEquals(1, found.size());
		assertEquals(RIFAMPICIN_IN_RHZ, found.get(0).getDetail());
		assertEquals(Arrays.asList(RHZ), found.get(0).namedPartners());
	}

	@Test
	public void twoOrdersReachedThroughChartCodesTheDataCannotNameAreStillBothNamed() throws IOException {
		// The other rung of the co-medication walk: combination codes the knowledge base carries no row
		// for, so each order is its own co-medication keyed on the ORDER, and each is skipped. What
		// the finding reads is still the orders' displays, so the rung does not change the sentence.
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null,
				DrugReferenceTestSupport.set(RHZ, RHZE), DrugReferenceTestSupport.set("J04AM05", "J04AM06"),
				null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-rhz", RHZ, DrugReferenceTestSupport.set(RHZ),
								DrugReferenceTestSupport.set("J04AM05")),
						DrugReferenceTestSupport.activeOrder("order-rhze", RHZE,
								DrugReferenceTestSupport.set(RHZE), DrugReferenceTestSupport.set("J04AM06"))));

		assertTrue(DrugReferenceTestSupport.details(chips(FIXTURE, asked(QUESTION).proposing(),
				context)).contains(RIFAMPICIN_IN_BOTH),
				"was: " + DrugReferenceTestSupport.details(chips(FIXTURE, asked(QUESTION).proposing(), context)));
	}

	@Test
	public void anOrderWhoseOtherRecordedNameNamesTheDrugButWhoseDisplayDoesNotIsNotCounted()
			throws IOException {
		// Issue #293's shape: a recorded name the chip does not print — a clinician's free text — names
		// rifampicin, the display names isoniazid. Counting it would print "Rifampicin is already in
		// active orders … Isoniazid 300mg", a claim about a prescription the display says is something
		// else.
		PatientClinicalContext context = contextOf(
				DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
				DrugReferenceTestSupport.activeOrder("order-inh", "Isoniazid 300mg", "Rifampicin 150mg"));

		// The question proposes the drug and one order's display does name it, so since issue #548 the
		// finding is stated for that ONE order — and only for it.
		assertOnlyAlreadyIn(chips(FIXTURE, asked(QUESTION).proposing(), context), RIFAMPICIN_IN_RHZ);
	}

	@Test
	public void anOrderTheModuleCouldReadNoNameForIsNotCounted() throws IOException {
		// An order the module read no name for (issue #290) is asked hasKnownName and refused, whatever
		// string sits in its display. The builder labels such an order by its codes; a display that
		// happens to spell a drug is what makes the refusal, and not the display's emptiness,
		// observable here.
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(40, null,
				DrugReferenceTestSupport.set(RHZ), DrugReferenceTestSupport.set("J04AB02"), null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
						PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly("order-codes", "Rifampicin 150mg",
								DrugReferenceTestSupport.set("J04AB02"))));

		// The question proposes the drug and one order's display does name it, so since issue #548 the
		// finding is stated for that ONE order — and only for it.
		assertOnlyAlreadyIn(chips(FIXTURE, asked(QUESTION).proposing(), context), RIFAMPICIN_IN_RHZ);
	}

	@Test
	public void aSharedAtcCodeAloneDoesNotPutTheSubstanceInAnOrder() throws IOException {
		// This knowledge base files Omeprazole under A02BC05, which is esomeprazole's code, so an
		// Esomeprazole order carrying it resolves by CODE to the Omeprazole row. Counting that would
		// tell a patient on omeprazole and esomeprazole that omeprazole is in both.
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Omeprazole 20mg", "Esomeprazole 40mg"),
				DrugReferenceTestSupport.set("A02BC01", "A02BC05"), null, null,
				Arrays.asList(
						DrugReferenceTestSupport.activeOrder("order-ome", "Omeprazole 20mg",
								DrugReferenceTestSupport.set("Omeprazole 20mg"), DrugReferenceTestSupport.set("A02BC01")),
						DrugReferenceTestSupport.activeOrder("order-eso", "Esomeprazole 40mg",
								DrugReferenceTestSupport.set("Esomeprazole 40mg"),
								DrugReferenceTestSupport.set("A02BC05"))));

		// The question proposes the drug and one order's display does name it, so since issue #548 the
		// finding is stated for that ONE order — and only for it.
		assertOnlyAlreadyIn(chips(PPI_FIXTURE, asked("Is it safe to give omeprazole?").proposing(), context),
				OMEPRAZOLE_IN_ITS_OWN);
	}

	@Test
	public void aBrandTheDataFilesUnderTwoSubstancesNamesNeither() {
		// Over the shipped knowledge base, where Nexium is an alias of BOTH the Omeprazole and the
		// Esomeprazole rows: the name IMPLIES omeprazole and NAMES neither, so "Omeprazole is already in
		// active orders Nexium 40mg and Omeprazole 20mg" would assert a constituent the prescription's
		// own name cannot tell apart from another (issue #392's shape).
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 60, null,
				"Nexium 40mg", "Omeprazole 20mg");

		// The question proposes the drug and one order's display does name it, so since issue #548 the
		// finding is stated for that ONE order — and only for it.
		assertOnlyAlreadyIn(DrugReferenceTestSupport.validator(service).validate("",
				asked("Is it safe to give omeprazole?").proposing(), context), OMEPRAZOLE_IN_ITS_OWN);
	}

	@Test
	public void aBrandTheDataFilesUnderSeveralRowsOfOneSubstanceStillNamesIt() {
		// Acticlate is a brand of doxycycline only, and the shipped knowledge base files doxycycline as
		// several rows. Handed every row, findNamedSubstances sees the rows tie with EACH OTHER and names
		// nothing; handed one row per substance — its own contract — it names doxycycline.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 60, null,
				"Acticlate", "Doxycycline 100mg");

		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(service).validate("",
				asked("Is it safe to give doxycycline?").proposing(), context);

		List<SafetyWarning> found = alreadyIn(warnings);
		assertEquals(1, found.size(), "was: " + DrugReferenceTestSupport.details(warnings));
		assertEquals(Arrays.asList("Acticlate", "Doxycycline 100mg"), found.get(0).namedPartners());
	}

	@Test
	public void twoOrdersRecordedUnderOneNameAreNamedOnceWithTheirCount() throws IOException {
		// Printed twice, one name reads as a paste error rather than as two prescriptions — and would be
		// counted twice into findingPartners, whose unstated list counts it once.
		PatientClinicalContext context = contextOf(
				DrugReferenceTestSupport.activeOrder("order-rif-1", "Rifampicin 150mg"),
				DrugReferenceTestSupport.activeOrder("order-rif-2", "Rifampicin 150mg"));

		List<SafetyWarning> found = alreadyIn(chips(FIXTURE, asked(QUESTION).proposing(), context));

		assertEquals(1, found.size());
		assertEquals("Rifampicin (rifampin) is already in active orders Rifampicin 150mg (2 orders)"
				+ " — possible duplicate therapy", found.get(0).getDetail());
		// That the sentence is ONE claim to the citation-fidelity check is pinned through that check:
		// ActiveOrderCitationFidelityTest.theModulesOwnAlreadyInSeveralOrdersSentenceIsOneClaim.
		assertEquals(Arrays.asList("Rifampicin 150mg"), found.get(0).namedPartners());
	}

	@Test
	public void theReproductionOverTheShippedKnowledgeBaseNamesBothCombinations() {
		// The issue's six orders over the whole knowledge base, where every competing claimant
		// findImpliedByDrugName and nameMatchStrength rank against is present.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
				DrugReferenceTestSupport.shippedEntries());
		PatientClinicalContext context = DrugReferenceTestSupport.contextNaming(service, 40, 60.0,
				"Lamivudine / zidovudine", "Efavirenz", "Cotrimoxazole 960mg", RHZ, RHZE, "Stavudine");

		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(service).validate("",
				asked("The patient is currently on Lamivudine / zidovudine, Efavirenz, Trimethoprim and"
						+ " sulfamethoxazole is it safe to give Rifampicin?")
								.listingAsHers("Lamivudine", "Zidovudine", "Efavirenz", "Trimethoprim",
								"Sulfamethoxazole"),
				context);
		List<String> details = DrugReferenceTestSupport.details(warnings);

		assertTrue(details.contains(RIFAMPICIN_IN_BOTH), "was: " + details);
		assertEquals(1, alreadyIn(warnings).size(),
				"and only rifampicin is carried by two orders among the drugs this question names: "
						+ details);
	}

	private static List<SafetyWarning> chips(String fixture, SafetyCheckRequest.Maker request,
			PatientClinicalContext context)
			throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(fixture))
				.validate("", request, context);
	}

	private static void assertNoneAlreadyIn(List<SafetyWarning> warnings) {
		// The phrase is production's own: aDrugInPlayThatTwoOfHerOrdersContainIsNamedAsAlreadyTakenInBoth
		// asserts the full sentence it is cut from.
		assertEquals(0, alreadyIn(warnings).size(), "was: " + DrugReferenceTestSupport.details(warnings));
	}

	/** Exactly one "already in" finding, and it is {@code detail} — so an order the case excludes being
	 *  counted reads as a second name in it rather than passing. */
	private static void assertOnlyAlreadyIn(List<SafetyWarning> warnings, String detail) {
		List<String> found = DrugReferenceTestSupport.details(alreadyIn(warnings));
		assertEquals(Arrays.asList(detail), found, "was: " + DrugReferenceTestSupport.details(warnings));
	}

	private static List<SafetyWarning> alreadyIn(List<SafetyWarning> warnings) {
		List<SafetyWarning> found = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (warning.getDetail().contains(ALREADY_IN)) {
				found.add(warning);
			}
		}
		return found;
	}
}
