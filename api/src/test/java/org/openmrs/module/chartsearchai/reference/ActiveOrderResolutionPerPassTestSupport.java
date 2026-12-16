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

import java.util.Arrays;
import java.util.List;

/**
 * The constant, helpers and type {@link ActiveOrderResolutionPerPassTest} shares with the other tests that
 * extend this class, each declared once.
 */
public abstract class ActiveOrderResolutionPerPassTestSupport {

	/** The real service over the pinned excerpt, counting the resolutions of the patient's orders. */
	public static final class ResolutionCountingService extends DrugReferenceService {

		public int resolutions;

		@Override
		public List<DrugReference> findForActiveOrders(PatientClinicalContext context) {
			resolutions++;
			return super.findForActiveOrders(context);
		}
	}

	/** Active orders the concept dictionary mapped to no ATC code — the majority shape on the 3.7.1
	 *  reference dictionary, and the one whose entry is resolved by NAME. */
	private static final List<String> ORDER_NAMES = Arrays.asList("Warfarin", "Amiodarone",
			"Ciprofloxacin", "Digoxin");

	protected static ResolutionCountingService service() {
		return DrugReferenceTestSupport.withEntriesAndGroups(new ResolutionCountingService(),
				DrugReferenceTestSupport.ddinterEntries());
	}

	protected static PatientClinicalContext chartWithOrders() {
		return DrugReferenceTestSupport.rawContextNaming(60, 70.0,
				ORDER_NAMES.toArray(new String[0]));
	}
}
