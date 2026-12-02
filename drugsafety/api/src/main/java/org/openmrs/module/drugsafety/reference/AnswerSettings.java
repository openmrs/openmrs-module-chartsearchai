/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety.reference;

import java.util.List;

import org.openmrs.api.context.Context;

/**
 * The settings of the module ANSWERING a question that decide how the drug-safety screen serves its answer: whether the
 * answer is screened at all, whether that module answers a question from the screen's findings, and how many pair chips
 * one answer carries. They are that module's settings — chartsearchai's {@code chartsearchai.drugSafety.validateAnswers},
 * {@code chartsearchai.drugSafety.answerFromFindings} and {@code chartsearchai.drugSafety.maxPairChips} — and never this
 * module's, so this module reads none of them (ADR Decision 800). It asks the {@code AnswerSettings} bean the answering
 * module registers, at the moment it used to read the setting, so an install running both modules behaves exactly as
 * before the move; where none is registered it serves {@link #DEFAULTS}.
 */
public interface AnswerSettings {

	/** @return whether the answering module's answers are screened at all */
	boolean validatesAnswers();

	/** @return whether the answering module answers a question from the screen's findings, asking no model */
	boolean answersFromFindings();

	/** @return the most pair chips one answer carries — always positive */
	int maxPairChips();

	/**
	 * The values an answering module's settings take where nothing configured them — chartsearchai's defaults, which
	 * {@code AnswerSettingsDefaultsTest} pins these to. Served where no answering module is registered: in this module
	 * alone, where nothing calls the entry points that read them, and in a unit test with no OpenMRS context, which read
	 * the same defaults before the move because a setting read fails safe there.
	 */
	AnswerSettings DEFAULTS = new AnswerSettings() {

		@Override
		public boolean validatesAnswers() {
			return true;
		}

		@Override
		public boolean answersFromFindings() {
			return true;
		}

		@Override
		public int maxPairChips() {
			return 10;
		}
	};

	/**
	 * @return the answering module's registered settings, or {@link #DEFAULTS} where none is registered or no OpenMRS
	 *         context is running. Asked at each point the screen needs a value, never held: a setting changed between
	 *         two requests must reach the second.
	 */
	static AnswerSettings current() {
		List<AnswerSettings> registered;
		try {
			registered = Context.getRegisteredComponents(AnswerSettings.class);
		}
		catch (RuntimeException e) {
			return DEFAULTS;
		}
		return registered == null || registered.isEmpty() ? DEFAULTS : registered.get(0);
	}
}
