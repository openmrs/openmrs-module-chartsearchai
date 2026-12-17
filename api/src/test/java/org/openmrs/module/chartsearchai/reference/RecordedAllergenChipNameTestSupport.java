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
 * The constants {@link RecordedAllergenChipNameTest} shares with the other tests that extend this class, each
 * declared once.
 */
public abstract class RecordedAllergenChipNameTestSupport {

	/** The three trastuzumab rows share one CIEL list although they are three DrugBank substances with
	 *  three ATC codes — so `ado-trastuzumab emtansine` is one of all three's own names. */
	protected static final String SHARED_CIEL_LIST = "chartsearchai-test/ddi-alias-names-another-substance.json";

	protected static final String KADCYLA = "ado-trastuzumab emtansine";

	/** Four shipped rows publishing one combination name, of which the name NAMES three — plus the
	 *  class partner that makes the fourth reachable through the CLASS arm rather than the identity
	 *  one. The fixture's own {@code note} describes it. */
	protected static final String CLASS_ARM = "chartsearchai-test/ddi-class-arm-unnamed-allergen.json";
}
