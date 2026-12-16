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

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * chartsearchai's case of the synonym-augmented chip labels {@code DrugSafetyChipLabelTest} describes: the label
 * never leaking into the text of the reference record the injector renders.
 */
public class DrugSafetyChipLabelChartTest {

	@Test
	public void displayLabelNeverLeaksIntoTheRenderedRecordText() {
		// Prompt stability is this slice's own settled priority: the injected DRUG_REFERENCE record the
		// LLM sees renders getName(), never the synonym-augmented label. Every "Drug reference — X"
		// containment assertion elsewhere would still pass if render() switched to the label
		// (the label starts with the name), so the absence needs its own pin.
		//
		// The method name's "the rendered record text" is this record's, and that scope is the whole of
		// what is pinned: the SAFETY_FINDING record does carry the label, because renderFinding copies a
		// chip detail verbatim and interactionWarning builds it from displayLabel(). displayLabel's own
		// javadoc used to claim it never enters prompt text at all, which is corrected there.
		String rendered = DrugReferenceChartTestSupport
				.injectedDdinterReferenceText("Is it safe to give her aspirin?");
		assertTrue(rendered.contains("Acetylsalicylic acid"),
				"precondition: the aspirin reference record renders its display name");
		assertTrue(!rendered.contains("Acetylsalicylic acid (aspirin)"),
				"the synonym-augmented label is chip-display only and must not enter THIS record's text");
	}
}
