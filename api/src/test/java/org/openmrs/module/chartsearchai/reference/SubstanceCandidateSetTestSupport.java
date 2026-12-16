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
 * The constant {@link SubstanceCandidateSetTest} shares with the other tests that extend this class, declared
 * once.
 */
public abstract class SubstanceCandidateSetTestSupport {

	/** The four hydrocortisone rows — three route variants of one substance plus the ester the KB files
	 *  as its own — with {@code Dexamethasone} to be allergic to (both carry {@code H02AB}). */
	protected static final String FIXTURE = DrugReferenceTestSupport.DDI_CONTRA_ROUTE_VARIANTS;
}
