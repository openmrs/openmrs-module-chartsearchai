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

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.drugsafety.reference.AnswerSettings;

/**
 * Where no answering module has registered its settings, the drug-safety screen serves {@link AnswerSettings#DEFAULTS},
 * and those must be this module's own defaults (ADR Decision 800). Every unit test that drives the screen without an
 * OpenMRS context is served them. Before the move, such a test read each setting, failed safe, and was given this
 * module's default. A fallback that drifted from those defaults would change what every such test exercises, and no
 * test of the screen would say so.
 */
public class AnswerSettingsDefaultsTest {

	@Test
	public void theScreensFallbackIsThisModulesOwnDefaults() {
		assertEquals(ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_VALIDATE_ANSWERS,
			AnswerSettings.DEFAULTS.validatesAnswers(),
			"the screen's fallback for " + ChartSearchAiConstants.GP_DRUG_SAFETY_VALIDATE_ANSWERS
					+ " is not this module's default");
		assertEquals(ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
			AnswerSettings.DEFAULTS.answersFromFindings(),
			"the screen's fallback for " + ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS
					+ " is not this module's default");
		assertEquals(ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_MAX_PAIR_CHIPS, AnswerSettings.DEFAULTS.maxPairChips(),
			"the screen's fallback for " + ChartSearchAiConstants.GP_DRUG_SAFETY_MAX_PAIR_CHIPS
					+ " is not this module's default");
	}
}
