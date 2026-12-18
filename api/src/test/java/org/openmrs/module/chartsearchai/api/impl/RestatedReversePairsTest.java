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
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;

/**
 * Issue #513 item 4 (ADR Decision 184): a question naming two drugs she already takes screens each against her orders,
 * so the one pair between them is raised from each side — on the 3.7.1 standalone <em>"Is it safe to continue her
 * nevirapine and rifampicin together?"</em> showed <em>"Nevirapine interacts with active order Rifampicin (rifampin) —
 * Major."</em> and <em>"Rifampicin (rifampin) interacts with active order Nevirapine — Major."</em>, one mechanism note
 * twice. Both findings stay — the scheduled-start date (#553) and the referent (#515) are asked of each side — and what
 * a clinician is SHOWN states the pair once: {@link RestatedReversePairs#folded}. Driven over the real checks' own chips.
 */
public class RestatedReversePairsTest {

	private static List<SafetyWarning> interactions(String question, PatientClinicalContext.ActiveDrugOrder... orders) {
		return interactionsOver(DrugReferenceTestSupport.shippedServiceWithGroups(), question, orders);
	}

	private static List<SafetyWarning> interactionsOver(DrugReferenceService service, String question,
			PatientClinicalContext.ActiveDrugOrder... orders) {
		Set<String> names = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		return DrugReferenceTestSupport.ofType(DrugReferenceChartTestSupport.chipsOverAnswerFromDataset(
			service, "", question, names, null, Arrays.asList(orders)),
			SafetyWarning.TYPE_INTERACTION);
	}

	private static List<SafetyWarning> about(List<SafetyWarning> chips, String a, String b) {
		List<SafetyWarning> pair = new ArrayList<SafetyWarning>();
		for (SafetyWarning chip : chips) {
			String detail = chip.getDetail().toLowerCase();
			if (detail.contains(a) && detail.contains(b)) {
				pair.add(chip);
			}
		}
		return pair;
	}

	@Test
	public void onePairOfHerOwnOrdersIsShownOnce() {
		List<SafetyWarning> chips = interactions("Is it safe to continue her nevirapine and rifampicin together?",
			DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg", "Nevirapine"),
			DrugReferenceTestSupport.activeOrder("order-rif", "Rifampicin 150mg", "Rifampicin"));
		assertEquals(2, about(chips, "nevirapine", "rifamp").size(), "precondition: the pair is raised from each side");

		List<SafetyWarning> shown = AnswerChip.warningsOf(RestatedReversePairs.folded(AnswerChip.of(chips)));
		assertEquals(1, about(shown, "nevirapine", "rifamp").size(), "shown once: " + shown);
		assertEquals(chips.size() - 1, shown.size(), "and nothing else is folded");
	}

	@Test
	public void theFoldKeepsTheFullerNoteWhereOneSideCarriesMore() {
		List<SafetyWarning> chips = interactions("Is it ok that she is on methotrexate and salicylic acid?",
			DrugReferenceTestSupport.activeOrder("order-mtx", "Methotrexate", "Methotrexate"),
			DrugReferenceTestSupport.activeOrder("order-sal", "Salicylic acid", "Salicylic acid"));
		List<SafetyWarning> pair = about(chips, "methotrexate", "salicyl");
		assertEquals(2, pair.size(), "precondition: the pair is raised from each side: " + chips);
		int longest = Math.max(pair.get(0).getDetail().length(), pair.get(1).getDetail().length());

		List<SafetyWarning> shown = about(AnswerChip.warningsOf(RestatedReversePairs.folded(AnswerChip.of(chips))),
			"methotrexate", "salicyl");
		assertEquals(1, shown.size(), "shown once: " + shown);
		assertEquals(longest, shown.get(0).getDetail().length(), "with the side carrying the fuller note");
	}

	/**
	 * The chip the fold keeps is shown whole: with what the answer set on IT, and not what it set on the chip dropped —
	 * whether it states it, and its finding's record number (ADR Decision 839). Which side it keeps is read off the fold
	 * itself, with nothing set on either chip, in both orders. On the shipped data both sides of this pair file one note,
	 * so the fold keeps whichever comes first and never moves a chip into the other's place: that path this case does
	 * not reach.
	 */
	@Test
	public void theFoldShowsTheKeptChipWithWhatTheAnswerSetOnIt() {
		List<SafetyWarning> chips = interactions("Is it ok that she is on methotrexate and salicylic acid?",
			DrugReferenceTestSupport.activeOrder("order-mtx", "Methotrexate", "Methotrexate"),
			DrugReferenceTestSupport.activeOrder("order-sal", "Salicylic acid", "Salicylic acid"));
		List<SafetyWarning> pair = about(chips, "methotrexate", "salicyl");
		assertEquals(2, pair.size(), "precondition: the pair is raised from each side: " + chips);
		List<SafetyWarning> reversed = new ArrayList<SafetyWarning>(chips);
		Collections.reverse(reversed);
		for (List<SafetyWarning> order : Arrays.asList(chips, reversed)) {
			SafetyWarning kept = null;
			for (AnswerChip chip : RestatedReversePairs.folded(AnswerChip.of(order))) {
				if (pair.contains(chip.getWarning())) {
					kept = chip.getWarning();
				}
			}
			assertNotNull(kept, "precondition: the pair is shown once in " + order);
			List<AnswerChip> answered = new ArrayList<AnswerChip>();
			for (SafetyWarning chip : order) {
				AnswerChip each = new AnswerChip(chip);
				answered.add(chip == kept ? each.withStatedInTheAnswer(true).withFindingCitation(7)
						: pair.contains(chip) ? each.withFindingCitation(9) : each);
			}

			List<AnswerChip> shown = new ArrayList<AnswerChip>();
			for (AnswerChip chip : RestatedReversePairs.folded(answered)) {
				if (pair.contains(chip.getWarning())) {
					shown.add(chip);
				}
			}
			assertEquals(1, shown.size(), "shown once: " + AnswerChip.warningsOf(shown));
			assertTrue(shown.get(0).getWarning() == kept, "the side the fold keeps");
			assertTrue(shown.get(0).isStatedInTheAnswer(), "stated, as the answer set on the chip kept");
			assertEquals(Integer.valueOf(7), shown.get(0).getFindingCitation(), "and its own record number");
		}
	}

	/**
	 * Where the side filing the fuller note comes second, the fold moves its chip into the first's place, and the chip it
	 * moves is shown with what the answer set on IT, not with what it set on the chip whose place it takes (ADR Decision
	 * 839). The case above cannot reach that on the shipped data, so a fixture files two notes; and a chip of another pair
	 * stands between the two, so that the place the kept chip is shown in is the first's and not its own.
	 */
	@Test
	public void theChipTheFoldMovesIntoTheFirstsPlaceKeepsItsOwnStates() throws IOException {
		List<SafetyWarning> chips = interactionsOver(DrugReferenceTestSupport.curatedFixtureService(
			"chartsearchai-test/drug-reference-reverse-pair-fuller-note.json"),
			"Is it safe to continue her warfarin and aspirin together?",
			DrugReferenceTestSupport.activeOrder("order-war", "Warfarin 5mg", "Warfarin"),
			DrugReferenceTestSupport.activeOrder("order-asp", "Aspirin 81mg", "Aspirin"));
		List<SafetyWarning> pair = about(chips, "warfarin", "aspirin");
		assertEquals(2, pair.size(), "precondition: the pair is raised from each side: " + chips);
		SafetyWarning fuller = pair.get(0).getDetail().length() > pair.get(1).getDetail().length() ? pair.get(0)
				: pair.get(1);
		SafetyWarning shorter = fuller == pair.get(0) ? pair.get(1) : pair.get(0);
		SafetyWarning between = interactions("Can I give her rifampicin?",
			DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg", "Nevirapine"),
			DrugReferenceTestSupport.activeOrder("order-sim", "Simvastatin 20mg", "Simvastatin")).get(0);
		List<AnswerChip> answered = Arrays.asList(new AnswerChip(shorter).withFindingCitation(Integer.valueOf(9)),
			new AnswerChip(between),
			new AnswerChip(fuller).withStatedInTheAnswer(true).withFindingCitation(Integer.valueOf(7)));

		List<AnswerChip> shown = RestatedReversePairs.folded(answered);

		assertEquals(2, shown.size(), "the pair shown once, beside the chip between: " + AnswerChip.warningsOf(shown));
		assertTrue(shown.get(0).getWarning() == fuller || shown.get(1).getWarning() == fuller,
				"the fold keeps the side filing the fuller note, which no case over the shipped data can tell: "
						+ AnswerChip.warningsOf(shown));
		assertTrue(shown.get(0).getWarning() == fuller && shown.get(1).getWarning() == between,
				"in the first's place, ahead of the chip that stood between, not in its own: " + AnswerChip.warningsOf(shown));
		assertTrue(shown.get(0).isStatedInTheAnswer(), "the chip moved keeps what the answer set on it");
		assertEquals(Integer.valueOf(7), shown.get(0).getFindingCitation(), "its own record number, not the dropped one's");
	}

	@Test
	public void twoDifferentPairsAreNeverFolded() {
		List<SafetyWarning> chips = interactions("Can I give her rifampicin?",
			DrugReferenceTestSupport.activeOrder("order-nvp", "Nevirapine 200mg", "Nevirapine"),
			DrugReferenceTestSupport.activeOrder("order-sim", "Simvastatin 20mg", "Simvastatin"));
		assertTrue(chips.size() >= 2, "precondition: rifampicin relates to both: " + chips);
		assertEquals(chips, AnswerChip.warningsOf(RestatedReversePairs.folded(AnswerChip.of(chips))));
	}
}
