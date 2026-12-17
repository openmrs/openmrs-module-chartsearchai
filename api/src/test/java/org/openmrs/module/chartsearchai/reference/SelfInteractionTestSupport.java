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
 * The constant {@link SelfInteractionTest} shares with the other tests that extend this class, declared once.
 */
public abstract class SelfInteractionTestSupport {

	/** Verbatim KB rows and interaction rows — see the fixture's own {@code metadata.note}. */
	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_SELF_INTERACTION;

	/**
	 * The shape only the guard's ID leg can catch: KB rows publishing NO {@code rxnorm_name},
	 * one of them paired with itself. That last row is the fixture's one authored row — see its own
	 * {@code metadata.note} for why no verbatim slice can carry it.
	 */
	protected static final String UNNAMED_SUBSTANCE_FIXTURE =
			"chartsearchai-test/ddi-self-pair-unnamed-substance.json";
}
