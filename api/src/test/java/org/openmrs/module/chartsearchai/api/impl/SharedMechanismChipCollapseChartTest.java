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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.SharedMechanismChipCollapseTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the collapse {@code SharedMechanismChipCollapseTest} describes: the orders each injected
 * finding's record carries.
 *
 * <p>Its reading cases each run a test of {@code SharedMechanismChipCollapseTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class SharedMechanismChipCollapseChartTest extends SharedMechanismChipCollapseTestSupport {

	@Test
	public void eachFindingsRecordCarriesTheOrdersItsChipNames() throws IOException {
		// Issue #516: ADR Decision 100 names the orders of the findings an answer CITES, and a marker
		// reaches a record, never a chip — so each injected finding's record carries its own chip's
		// orders, written where the record is, and every other record carries none.
		List<SafetyWarning> chips = DrugReferenceChartTestSupport
				.sharedMechanismInteractionChips(new PairChipExtent.Sink());
		PatientChart chart = DrugReferenceChartTestSupport.sharedMechanismFindingsOver(
				DrugReferenceChartTestSupport.oneRecordChart());

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(chart);
		assertEquals(chips.size(), findings.size(),
				"the premise: one record per chip, was: " + chart.getText());
		for (SafetyWarning chip : chips) {
			boolean merged = chip.getDetail().contains(CORTICOSTEROID_MECHANISM);
			RecordMapping record = null;
			for (RecordMapping finding : findings) {
				if (finding.getText().contains(CORTICOSTEROID_MECHANISM) == merged) {
					record = finding;
				}
			}
			assertNotNull(record, "was: " + chart.getText());
			assertEquals(chip.namedPartners(), record.getFindingPartners(),
					"the record carries its OWN finding's orders, every one of them, was: " + record.getText());
		}
		for (RecordMapping mapping : chart.getMappings()) {
			if (!findings.contains(mapping)) {
				assertTrue(mapping.getFindingPartners().isEmpty(),
						"a record that is not a finding names no order this way, was: "
								+ mapping.getResourceType() + " " + mapping.getFindingPartners());
			}
		}
	}

	/**
	 * A copy of {@code SharedMechanismChipCollapseTestSupport.interactionsFor} for this class's reading cases
	 * (ADR Decision 844).
	 */
	protected static List<SafetyWarning> copiedInteractionsFor(PairChipExtent.Sink sink) throws IOException {
		return sharedMechanismInteractionChips(sink);
	}

	/**
	 * A copy of {@code DrugReferenceTestSupport.sharedMechanismInteractionChips} for this class's reading cases
	 * (ADR Decision 844).
	 */
	private static List<SafetyWarning> sharedMechanismInteractionChips(PairChipExtent.Sink sink)
			throws IOException {
		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.serviceWith(DrugReferenceTestSupport.ddiFixtureEntries(DrugReferenceTestSupport.DDI_SHARED_MECHANISM_PARTNERS)))
				.validate("", KeptRequests.keep(reading(DrugReferenceTestSupport.SHARED_MECHANISM_QUESTION)), DrugReferenceTestSupport.sharedMechanismContext(), null, null, sink);
		List<SafetyWarning> interactions = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(warning.getType())) {
				interactions.add(warning);
			}
		}
		return interactions;
	}

	/**
	 * The reading case of {@code SharedMechanismChipCollapseTest.theCollapseDoesNotMoveThePairCount}
	 * (ADR Decision 844).
	 */
	@Test
	public void theCollapseDoesNotMoveThePairCount() throws IOException {
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		copiedInteractionsFor(sink);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
