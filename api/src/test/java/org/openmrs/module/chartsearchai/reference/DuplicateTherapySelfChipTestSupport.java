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
import java.util.Set;

/**
 * The fixtures {@link DuplicateTherapySelfChipTest} shares with {@code DuplicateTherapySelfChipChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class DuplicateTherapySelfChipTestSupport {

	/** Verbatim KB rows: the three A02BC substances and the isoniazid/rifapentine pair. See the
	 *  fixture's own {@code metadata.note}, which is the authority on what it carries. */
	protected static final String FIXTURE = "chartsearchai-test/ddi-duplicate-therapy-self.json";

	/** Omeprazole's own WHO ATC code — what a dictionary that maps the concept correctly supplies, and
	 *  absent from the whole shipped KB. */
	protected static final String OMEPRAZOLE_ORDER_CODE = "A02BC01";

	/** The code the KB's {@code Omeprazole} row actually publishes, which is esomeprazole's. */
	protected static final String ESOMEPRAZOLE_CODE = "A02BC05";

	/** The two codes the 3.7.1 demo dictionary maps its {@code Isoniazid / Rifapentine} concept to:
	 *  rifapentine's own, and the combination code, which the KB does not carry. */
	protected static final Set<String> ISONIAZID_RIFAPENTINE_ORDER_CODES =
			DrugReferenceTestSupport.set("J04AB05", "J04AC51");

	/** An active order for omeprazole as a mapped dictionary presents it: the display name, and
	 *  omeprazole's own ATC code — which is the code the KB's Omeprazole row does not carry. */
	protected static PatientClinicalContext omeprazoleOrder() {
		Set<String> codes = DrugReferenceTestSupport.set(OMEPRAZOLE_ORDER_CODE);
		Set<String> names = DrugReferenceTestSupport.set("Omeprazole 20mg");
		return DrugReferenceTestSupport.ctx(60, null, names, codes, null, null, Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-uuid-185", "Omeprazole 20mg", names, codes)));
	}
}
