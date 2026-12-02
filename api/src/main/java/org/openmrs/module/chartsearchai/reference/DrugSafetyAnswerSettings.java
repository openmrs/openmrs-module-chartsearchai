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

import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.drugsafety.reference.AnswerSettings;
import org.springframework.stereotype.Component;

/**
 * chartsearchai's three answer settings as the drug-safety module's screen reads them: whether a typed answer is screened
 * at all, whether a finding's order is screened for the answer to be composed from, and how many pair chips one answer may
 * carry. They are this module's settings, about how IT answers, so they stay here under their names; the screen, which
 * moved to the drug-safety module, finds them through {@link AnswerSettings#current()} (ADR Decision 800).
 *
 * <p>Each reading is the one the screen made before the move, read fresh on every call so a change takes effect without a
 * restart, as it did then.
 */
@Component("chartSearchAi.drugSafetyAnswerSettings")
public class DrugSafetyAnswerSettings implements AnswerSettings {

	@Override
	public boolean validatesAnswers() {
		return ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_VALIDATE_ANSWERS,
				ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_VALIDATE_ANSWERS);
	}

	@Override
	public boolean answersFromFindings() {
		return ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
				ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS);
	}

	/** @return the configured cap, or {@link ChartSearchAiConstants#DEFAULT_DRUG_SAFETY_MAX_PAIR_CHIPS} when it is unset,
	 *          unreadable or not positive */
	@Override
	public int maxPairChips() {
		int configured = ChartSearchAiUtils.getIntGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_MAX_PAIR_CHIPS,
				ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_MAX_PAIR_CHIPS);
		return configured > 0 ? configured : ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_MAX_PAIR_CHIPS;
	}
}
