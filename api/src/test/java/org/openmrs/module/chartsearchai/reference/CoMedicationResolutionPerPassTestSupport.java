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
 * The fixtures {@link CoMedicationResolutionPerPassTest} shares with {@code CoMedicationResolutionPerPassChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class CoMedicationResolutionPerPassTestSupport {

	/** The real service over the pinned excerpt, counting the calls that begin a dataset walk. */
	public static final class SweepCountingService extends DrugReferenceService {

		public int sweeps;

		@Override
		public List<DrugReference> getAll() {
			sweeps++;
			return super.getAll();
		}
	}

	/** Eight active orders the concept dictionary mapped to no ATC code — the majority shape on the
	 *  3.7.1 reference dictionary, and the one whose partner is resolved by NAME (issue #228). */
	protected static final List<String> ORDER_NAMES = Arrays.asList("Warfarin", "Digoxin", "Amiodarone",
			"Sertraline", "Spironolactone", "Metformin", "Tramadol", "Ciprofloxacin");

	/** Five substances the excerpt classifies, so each reaches the class arm and asks the pass for its
	 *  co-medications. */
	protected static final List<String> IN_PLAY = Arrays.asList("simvastatin", "clarithromycin",
			"fluconazole", "methotrexate", "ibuprofen");

	/** A question naming nothing the excerpt classifies, so no arm asks for a co-medication. */
	protected static final String NAMES_NO_DRUG = "How old is she?";

	protected static SweepCountingService service() {
		return DrugReferenceTestSupport.withEntriesAndGroups(new SweepCountingService(),
				DrugReferenceTestSupport.ddinterEntries());
	}

	protected static PatientClinicalContext chartWithOrders() {
		return DrugReferenceTestSupport.rawContextNaming(60, 70.0,
				ORDER_NAMES.toArray(new String[0]));
	}

	protected static String questionNaming(int drugs) {
		return DrugReferenceTestSupport.questionNaming(IN_PLAY, drugs);
	}
}
