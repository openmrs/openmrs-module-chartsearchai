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
 * The fixtures {@link FoldedChipOnePartnerNameTest} shares with {@code FoldedChipOnePartnerNameChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class FoldedChipOnePartnerNameTestSupport {

	protected static final String QUESTION = "Can I give ibuprofen?";

	/** The ticket's own arrangement (issue #296), taken from the shipped KB: two substances the data
	 *  files under ONE {@code rxnorm_name} and one {@code rxcui}, publishing the same four ATC codes, so
	 *  the token names both — but it is one of them's own display NAME and only the other's alias. */
	protected static final String OUTRANKED_TOKEN_FIXTURE =
			"chartsearchai-test/ddi-fold-outranked-token.json";
}
