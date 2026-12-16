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

/**
 * The constant {@link SelfNamedAllergyRuleFoldTest} shares with tests outside its class, declared once.
 */
public abstract class SelfNamedAllergyRuleFoldTestSupport {

	/** A curated fixture carrying the self-named-rule shapes the shipped file does not — one entry per
	 *  shape, each described in the fixture's own {@code description} field. Shared with
	 *  {@code InjectedContraindicationClauseTest}, which asks the same collapse question of the
	 *  injected record instead of the chip. */
	public static final String SELF_NAMED_SHAPES =
			"chartsearchai-test/drug-reference-self-named-rule-shapes.json";
}
