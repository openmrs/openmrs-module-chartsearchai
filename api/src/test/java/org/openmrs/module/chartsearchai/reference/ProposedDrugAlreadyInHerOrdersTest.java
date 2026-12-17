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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Whether a question PROPOSING a drug one of the patient's own active orders already carries is told so —
 * issue <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/548">#548</a>.
 *
 * <p><b>The defect.</b> <em>"Is it safe to add prednisone for her?"</em> over a chart holding
 * {@code Prednisone Co 5mg} opened <em>"No — Prednisone should not be added"</em>, although every finding
 * about prednisone stated the current-medication call (ADR Decision 123). The owner measured the trigger
 * as the question's verb and not the findings, so the module now states the fact the verb needs: the
 * drug is already in her orders, as a finding and as a clause after the question.
 *
 * <p><b>Three gates, each with a case that only it refuses</b>: the drug-in-play arm's referent
 * ({@code herOrder}, {@code DrugSafetyValidator.currentMedicationsInPlay}) —
 * {@code ProposedDrugAlreadyInHerOrdersChartTest#aPresentationTheQuestionMayBeProposingAndSheDoesNotTakeGetsNeither};
 * the question proposing the
 * drug ({@code DrugReferenceInjector.questionProposes}) —
 * {@code ProposedDrugAlreadyInHerOrdersChartTest#aQuestionThatDoesNotProposeHerDrugGetsNeither};
 * and the drug being one the QUESTION put in play — {@link #aDrugOfHersOnlyTheAnswerNamesGetsNeither}.
 * Over the knowledge base the module ships, through the real {@code validate}.
 */
public class ProposedDrugAlreadyInHerOrdersTest extends ProposedDrugAlreadyInHerOrdersTestSupport {

	@Test
	public void aDrugOfHersOnlyTheAnswerNamesGetsNeither() {
		// The post-answer pass puts a drug the ANSWER names in play too. The question proposed
		// clarithromycin, not her prednisone, so nothing may say prednisone was proposed.
		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(SHIPPED).validate(
			"Clarithromycin can be given; she also takes prednisone.",
					asked("Is it safe to start her on clarithromycin?").proposing(),
			prednisoneChart());

		assertTrue(warnings.stream().anyMatch(w -> w.getDrug().startsWith("Prednisone")),
			"precondition: the answer put prednisone in play: " + DrugReferenceTestSupport.details(warnings));
		assertNoneAlreadyIn(warnings);
	}
}
