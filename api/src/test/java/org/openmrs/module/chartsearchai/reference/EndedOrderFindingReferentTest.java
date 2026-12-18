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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.STOPPED;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.orderRecord;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;

/**
 * A finding about a drug this patient's chart records only as an order no longer in force says so,
 * rather than reading as a proposal or as a current co-medication (issue #472).
 *
 * <p><b>The defect.</b> On a RefApp 3.7.1 standalone, a patient on Lamivudine and Nevirapine whose
 * Rifampicin order had been discontinued was asked about with <em>"Her current medications are
 * lamivudine, nevirapine and rifampicin. Any interactions?"</em> and <em>"Why was her rifampicin
 * stopped, and does it matter for her current medications?"</em>. Both raised a Major chip
 * "Rifampicin interacts with active order Nevirapine", and the answers read <em>"a reason to withhold
 * it"</em> and <em>"No — Rifampicin should not be given"</em>: the drug-in-play arm raises every
 * finding about a question-named drug as a PROPOSAL, and nothing in it read the chart's own in-force
 * stamp, which said the Rifampicin order was not in force.
 *
 * <p><b>What these cases drive.</b> The real {@code validate}, over reference datasets the module loads (DDInter
 * excerpts), with an ended order's chart record, where a case has one, carrying querystore's REAL rendered text
 * ({@link DrugReferenceTestSupport#querystoreRenderedText}) — so the premise that a stopped record's text names its
 * drug to {@code DrugReference.matchesText} is exercised against what querystore writes, not against a literal typed
 * here. Context-sensitive for that reason alone.
 */
public class EndedOrderFindingReferentTest extends EndedOrderFindingReferentTestSupport {

	/** 2025-06-01 and 2025-09-01 UTC, both earlier than {@code DrugReferenceChartTestSupport.STOPPED} (2026-01-01 UTC). */
	private static final Date JUNE_2025 = new Date(1748736000000L);

	private static final Date SEPTEMBER_2025 = new Date(1756684800000L);

	@Test
	public void theChipCarriesTheReferent() throws IOException {
		DrugReferenceService service = ddi();
		PatientChart chart = DrugReferenceChartTestSupport.chartOf(orderRecord(1, "Clarithromycin 500mg", Boolean.FALSE));
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service).validate(
			"Clarithromycin interacts with simvastatin.",
			asked("Her current medications are simvastatin and clarithromycin. Any interactions?"),
			onlyOn("Simvastatin"), chart.getMappings(), null, null);

		List<SafetyWarning> ended = new ArrayList<SafetyWarning>();
		for (SafetyWarning chip : chips) {
			if (chip.isAboutAnEndedOrder()) {
				ended.add(chip);
			}
		}
		assertEquals(1, ended.size(), "the clarithromycin chip is about an ended order: " + chips);
	}

	@Test
	public void aChipAboutADrugTheChartDoesNotHoldAsEndedCarriesNeither() throws IOException {
		DrugReferenceService service = ddi();
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service).validate(
			"Clarithromycin interacts with simvastatin.",
			asked("Her current medications are simvastatin and clarithromycin. Any interactions?"),
			onlyOn("Simvastatin"), DrugReferenceChartTestSupport.oneRecordChart().getMappings(), null, null);

		assertFalse(chips.isEmpty(), "precondition: the pair raises a chip");
		for (SafetyWarning chip : chips) {
			assertFalse(chip.isAboutAnEndedOrder(), "no record holds the drug as ended: " + chip.getDetail());
			assertNull(chip.getEndedOrderStopDate(),
					"and a chip that is not about an ended order states no date: " + chip.getDetail());
		}
	}

	/**
	 * The chip carries the date the ended order stopped being in force — the chart builder's
	 * {@code RecordMapping.getOrderStopDate()} on the ended record naming the drug, in the spelling the
	 * wire gives every date — so a client rendering {@code aboutAnEndedOrder} can say WHEN without the
	 * model having cited that record. Of several ended records naming the drug, the latest date, which
	 * is the ONLY one sitting between two earlier ones here, so neither a first-wins nor a last-wins
	 * reading passes.
	 */
	@Test
	public void theChipCarriesTheLatestDateAnEndedOrderOfTheDrugStopped() throws IOException {
		PatientChart chart = DrugReferenceChartTestSupport.chartOf(
			DrugReferenceChartTestSupport.drugOrderRecord(1, "Clarithromycin 250mg", Boolean.FALSE, JUNE_2025),
			DrugReferenceChartTestSupport.drugOrderRecord(2, "Clarithromycin 500mg", Boolean.FALSE, STOPPED),
			DrugReferenceChartTestSupport.drugOrderRecord(3, "Clarithromycin 125mg", Boolean.FALSE, SEPTEMBER_2025));
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(ddi()).validate(
			"Clarithromycin interacts with simvastatin.",
			asked("Her current medications are simvastatin and clarithromycin. Any interactions?"),
			onlyOn("Simvastatin"), chart.getMappings(), null, null);

		SafetyWarning ended = null;
		for (SafetyWarning chip : chips) {
			if (chip.isAboutAnEndedOrder()) {
				ended = chip;
			}
		}
		assertNotNull(ended, "precondition: the clarithromycin chip is about an ended order: " + chips);
		assertEquals("2026-01-01", ended.getEndedOrderStopDate(),
				"the chip states the latest date an ended order of the drug stopped: " + ended.getDetail());
	}

	/** The same arm's CHIP states the referent, so the wire says what the record the model read says. */
	@Test
	public void theQuestionPairChipCarriesTheReferent() throws IOException {
		PatientChart chart = DrugReferenceChartTestSupport.chartOf(orderRecord(1, "Simvastatin 20mg", Boolean.FALSE),
			orderRecord(2, "Clarithromycin 500mg", Boolean.FALSE));
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(ddi()).validate("",
			asked("Why were her simvastatin and clarithromycin stopped?"), onlyOn("Spironolactone"),
			chart.getMappings(), null, null);

		SafetyWarning pair = null;
		for (SafetyWarning chip : chips) {
			if (chip.getDetail().contains("also named in the question")) {
				pair = chip;
			}
		}
		assertNotNull(pair, "precondition: the question-pair arm raised its chip: " + chips);
		assertTrue(pair.isAboutAnEndedOrder(), "the pair chip is about an ended order: " + pair.getDetail());
		assertEquals("2026-01-01", pair.getEndedOrderStopDate(), "and carries its date: " + pair.getDetail());
	}
}
