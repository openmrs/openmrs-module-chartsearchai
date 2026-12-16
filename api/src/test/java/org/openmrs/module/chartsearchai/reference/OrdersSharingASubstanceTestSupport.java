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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The constants and helpers {@link OrdersSharingASubstanceTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class OrdersSharingASubstanceTestSupport {

	/** Verbatim shipped-KB rows for the four first-line TB substances — see the fixture's note. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-substance-in-several-orders.json";

	protected static final String RHZ = "Isoniazid / pyrazinamide / rifampin";

	protected static final String RHZE = "Rifampicin isoniazid pyrazinamide and ethambutol 150/75/400/275mg";

	/** The two TB orders' finding, in full, so a reword is a decision. */
	protected static final String SHARED_BY_BOTH = "Isoniazid, Pyrazinamide and Rifampicin (rifampin) are in"
			+ " active orders " + RHZ + " and " + RHZE + " — possible duplicate therapy";

	protected static List<SafetyWarning> shared(List<SafetyWarning> warnings) {
		return DrugReferenceTestSupport.ordersSharingASubstance(warnings);
	}

	protected static PatientClinicalContext twoTuberculosisCombinations() {
		return contextOf(DrugReferenceTestSupport.activeOrder("order-rhz", RHZ),
				DrugReferenceTestSupport.activeOrder("order-rhze", RHZE));
	}

	protected static PatientClinicalContext contextOf(PatientClinicalContext.ActiveDrugOrder... orders) {
		List<String> names = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
		}
		return DrugReferenceTestSupport.ctx(40, null,
				new LinkedHashSet<String>(names), null, null, null, Arrays.asList(orders));
	}
}
