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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fixtures {@link BridgedConceptResolutionPerPassTest} shares with
 * {@code BridgedConceptResolutionPerPassChartTest}, chartsearchai's reading cases of its tests, each declared once
 * (ADR Decision 844).
 */
public abstract class BridgedConceptResolutionPerPassTestSupport {

	/** The uuid the shipped bridge records for CIEL 105281 — the fixture's own bridged concept. */
	protected static final String COTRIMOXAZOLE_CONCEPT = "105281AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/** The real service over the fixture, counting the calls that resolve the leg. */
	public static final class LegCountingService extends DrugReferenceService {

		public final List<String> resolutions = new ArrayList<String>();

		@Override
		public List<DrugReference> findByBridgedConcept(String conceptUuid,
				Map<Object, Set<Object>> impliedByName) {
			resolutions.add(String.valueOf(conceptUuid));
			return super.findByBridgedConcept(conceptUuid, impliedByName);
		}
	}

	protected static LegCountingService service() throws Exception {
		LegCountingService counting = new LegCountingService();
		counting.setEntries(DrugReferenceTestSupport
				.ddiFixtureEntries(DrugReferenceTestSupport.DDI_COMBINATION_ALLERGEN));
		return counting;
	}

	/** The ticket's own order, plus a second one written against the same concept. Two rather than one
	 *  so that the expected count is not also the count a leg resolving once for the whole pass would
	 *  produce — this leg resolves per ORDER, and the two share one resolution cache. */
	protected static PatientClinicalContext chart() {
		List<PatientClinicalContext.ActiveDrugOrder> orders = Arrays.asList(
			PatientClinicalContext.ActiveDrugOrder.named("order-a", "Cotrimoxazole 960mg",
				DrugReferenceTestSupport.set("Cotrimoxazole 960mg"), null, null,
				COTRIMOXAZOLE_CONCEPT),
			PatientClinicalContext.ActiveDrugOrder.named("order-b", "Cotrimoxazole 480mg",
				DrugReferenceTestSupport.set("Cotrimoxazole 480mg"), null, null,
				COTRIMOXAZOLE_CONCEPT));
		return DrugReferenceTestSupport.ctx(38, null,
			DrugReferenceTestSupport.set("Cotrimoxazole 960mg", "Cotrimoxazole 480mg"), null, null,
			null, orders);
	}
}
