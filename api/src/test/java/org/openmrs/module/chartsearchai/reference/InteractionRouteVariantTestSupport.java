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

import java.io.IOException;

/**
 * The constant {@link InteractionRouteVariantTest} shares with the other tests that extend this class, declared
 * once.
 */
public abstract class InteractionRouteVariantTestSupport {

	/** Verbatim KB rows and interaction rows — see the fixture's own {@code metadata.note}. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-interaction-route-variants.json";

	protected static DrugSafetyValidator validator() throws IOException {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddiFixtureService(FIXTURE));
	}
}
