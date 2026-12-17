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

import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.List;

/**
 * The constant and helper {@link SharedMechanismChipCollapseTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class SharedMechanismChipCollapseTestSupport {

	/** The sentence DDInter files under mechanism group 2346, which both corticosteroid rows carry. */
	protected static final String CORTICOSTEROID_MECHANISM = DrugReferenceTestSupport.SHARED_MECHANISM_TEXT;

	/** Through the shared arrangement, which is where it lives since issue #439 gave it a second
	 *  reader — {@code FindingPartnerLogDisclosureTest} drives these same chips through the real
	 *  inference path, and a copy of the fixture wiring here would let the two describe different
	 *  chips while both stayed green. This one states its request and that one has it read from the
	 *  same words by chartsearchai's question reader (ADR Decision 845), so the two are one request
	 *  only while that reader answers the words as they are stated here. */
	protected static List<SafetyWarning> interactionsFor(PairChipExtent.Sink sink) throws IOException {
		return DrugReferenceTestSupport.sharedMechanismInteractionChips(
				asked(DrugReferenceTestSupport.SHARED_MECHANISM_QUESTION).proposing(), sink);
	}
}
