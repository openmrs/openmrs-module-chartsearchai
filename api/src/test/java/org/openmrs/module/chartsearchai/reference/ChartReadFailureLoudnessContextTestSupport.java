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

import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The constant and helpers {@link ChartReadFailureLoudnessContextTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class ChartReadFailureLoudnessContextTestSupport extends BaseModuleContextSensitiveTest {

	/** An answer and a question that put a drug in play, so the pass under test is one that would
	 *  screen rather than one that returns before reading anything. */
	protected static final String QUESTION = "Can I give him ibuprofen?";

	protected void configure(String property, String value) {
		Context.getAdministrationService().setGlobalProperty(property, value);
	}

	/**
	 * The two switches above the seam. Written explicitly because
	 * {@code DrugSafetySettings.DEFAULT_DRUG_REFERENCE_ENABLED} is {@code false}: left to the
	 * default, {@code validate} returns before building a context at all and every case here would be
	 * measuring the switch instead of the log.
	 */
	protected void enableTheScreen() {
		configure(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		configure(DrugSafetySettings.GP_DRUG_SAFETY_VALIDATE_ANSWERS, "true");
	}
}
