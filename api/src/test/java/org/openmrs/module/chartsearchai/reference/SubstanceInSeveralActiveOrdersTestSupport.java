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
 * The constants and helpers {@link SubstanceInSeveralActiveOrdersTest} shares with the other tests that extend
 * this class, each declared once.
 */
public abstract class SubstanceInSeveralActiveOrdersTestSupport {

	/** Verbatim shipped-KB rows for the four first-line TB substances and every KB pair among them —
	 *  see the fixture's own {@code metadata.note}. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-substance-in-several-orders.json";

	/** The two order displays of the issue's reproduction, verbatim. */
	protected static final String RHZ = "Isoniazid / pyrazinamide / rifampin";

	protected static final String RHZE = "Rifampicin isoniazid pyrazinamide and ethambutol 150/75/400/275mg";

	protected static final String QUESTION = "Is it safe to give rifampicin?";

	/** The finding this issue adds, for the reproduction — the full detail, so a reword is a decision. */
	protected static final String RIFAMPICIN_IN_BOTH = "Rifampicin (rifampin) is already in active orders "
			+ RHZ + " and " + RHZE + " — possible duplicate therapy";

	/** The phrase the finding is recognised by in the cases asserting its ABSENCE. Taken from the full
	 *  sentence above rather than spelled again, so a reword of the one cannot leave the other asserting
	 *  the absence of a string production no longer emits. */
	protected static final String ALREADY_IN = RIFAMPICIN_IN_BOTH.substring(
			"Rifampicin (rifampin) ".length(), "Rifampicin (rifampin) is already in active order".length());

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

	/** The #185 fixture, whose Omeprazole row publishes only esomeprazole's code. */
	protected static final String PPI_FIXTURE = "chartsearchai-test/ddi-duplicate-therapy-self.json";
}
