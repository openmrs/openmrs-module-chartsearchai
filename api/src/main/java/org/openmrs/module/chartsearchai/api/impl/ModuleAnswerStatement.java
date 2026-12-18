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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.SafetyWarningReadings;

/**
 * Which chips an answer the MODULE composed from its own findings already states (ADR Decisions 108
 * and 131). That answer is written line by line from {@code DrugReferenceInjector.findingBody}, which
 * opens with the finding's own {@link SafetyWarning#getDetail()} verbatim, so a chip whose detail the
 * composed text carries is a finding the clinician has just read, and it is
 * {@link AnswerChip#withStatedInTheAnswer(boolean) marked} so a client does not draw it again in full
 * beneath the answer. The chip is still published, as {@link ConflictingOrderStatement}'s are.
 *
 * <p>Asked of text the module itself wrote, never of a model's prose: a model may paraphrase, and a
 * chip it paraphrased is not stated in its words. A chip whose detail the composed text does not carry
 * — one the chips pass raised that the composer did not write — stays unmarked.
 */
public final class ModuleAnswerStatement {

	private ModuleAnswerStatement() {
	}

	/**
	 * @return {@code chips}, each one whose warning's detail {@code composed} carries marked as stated and the
	 *         rest as handed; {@code chips} itself where there is no composed text to state anything
	 */
	public static List<AnswerChip> markStated(String composed, List<AnswerChip> chips) {
		if (composed == null || composed.isEmpty() || chips == null || chips.isEmpty()) {
			return chips;
		}
		List<AnswerChip> marked = new ArrayList<AnswerChip>(chips.size());
		for (AnswerChip chip : chips) {
			SafetyWarning warning = chip.getWarning();
			String detail = warning.getDetail() == null ? "" : warning.getDetail().trim();
			// The finding that a drug she takes is already in her orders (issue #548) is what an answer about her own
			// medication opens by saying — "Ibuprofen is one of this patient's active medications (Advil 400mg)" — in
			// words of its own, its chip's "adding it would duplicate that order" being a proposal's (ADR Decision 194).
			boolean leadStatesIt = SafetyWarningReadings.alreadyOrdered(warning) != null && warning.getDrug() != null
					&& composed.startsWith(warning.getDrug() + DrugReferenceInjector.OWN_MEDICATION_LEAD);
			marked.add(!detail.isEmpty() && composed.contains(detail) || leadStatesIt ? chip.withStatedInTheAnswer(true) : chip);
		}
		return Collections.unmodifiableList(marked);
	}
}
