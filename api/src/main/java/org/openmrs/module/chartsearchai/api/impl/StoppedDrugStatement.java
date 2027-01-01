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

import org.openmrs.module.drugsafety.DrugSafetyText;

/**
 * The module's own statement of what its check found about a drug the question says was stopped — issue
 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/577">#577</a>, ADR Decision 859. The local
 * model, handed such a finding, refused the drug proposed on its account or called the stopped drug's order "no longer in
 * force", which no record states, so the model is not handed it and this states it after the model's answer.
 *
 * <p>The sentences are the injector's ({@code PatientChart.getStoppedDrugStatement()}). It APPENDS, as
 * {@link ListedDrugStatement} does, and carries no marker, since the finding is no record of the chart the model read.
 */
final class StoppedDrugStatement {

	private StoppedDrugStatement() {
	}

	/** {@code answer} with {@code statement} appended, or {@code answer} unchanged where there is none. */
	static String withStoppedDrugsStated(String answer, String statement) {
		if (statement == null || statement.isEmpty() || answer == null) {
			return answer;
		}
		// Trimmed so a blank answer takes the statement without a leading space.
		return (DrugSafetyText.endSentence(answer.trim()) + " " + statement).trim();
	}
}
