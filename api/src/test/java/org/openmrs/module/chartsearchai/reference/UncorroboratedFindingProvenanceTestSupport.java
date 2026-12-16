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
 * The constant {@link UncorroboratedFindingProvenanceTest} shares with the other tests that extend this class,
 * declared once.
 */
public abstract class UncorroboratedFindingProvenanceTestSupport {

	/** Issue #223's own fixture: {@code Opium} rules on its own name and publishes a SECOND name
	 *  ({@code papaveretum}) that does not contain that token, and {@code Levothyroxine} rules on
	 *  {@code thyroxine}, which an allergy recorded as {@code Levothyroxine} reaches only mid-word
	 *  while naming the entry outright. */
	protected static final String MID_WORD_TOKEN =
			"chartsearchai-test/drug-reference-mid-word-allergy-token.json";
}
