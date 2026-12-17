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
 * The fixtures {@link BridgedConceptOrderResolutionTest} shares with {@code BridgedConceptOrderResolutionChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class BridgedConceptOrderResolutionTestSupport {

	/** The uuid the shipped bridge records for CIEL 105281, {@code Sulfamethoxazole / trimethoprim}. */
	protected static final String COTRIMOXAZOLE_CONCEPT = "105281AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/**
	 * How a francophone dictionary spells that concept. Deliberately a string the knowledge base
	 * carries in no field of any entry — the ticket measured that, and it is what makes every
	 * assertion over it a statement about the concept key rather than about a name.
	 */
	protected static final String COTRIMOXAZOLE_ORDER = "Cotrimoxazole 960mg";

	protected static DrugReferenceService service() throws Exception {
		return DrugReferenceTestSupport.ddiFixtureService(DrugReferenceTestSupport.DDI_COMBINATION_ALLERGEN);
	}

	/** The order the dictionary spells in a locale the bridge does not carry, carrying the concept it
	 *  was written against — {@code PatientClinicalContextBuilder}'s own shape, minus the ATC codes
	 *  the concept does not usefully map to. */
	protected static PatientClinicalContext.ActiveDrugOrder cotrimoxazoleOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-cotrimoxazole", COTRIMOXAZOLE_ORDER,
			DrugReferenceTestSupport.set(COTRIMOXAZOLE_ORDER), DrugReferenceTestSupport.set("J01EE01"),
			null, COTRIMOXAZOLE_CONCEPT);
	}

	/** A second prescription the fixture DOES name, so the screening arm has a pair to find. */
	protected static PatientClinicalContext.ActiveDrugOrder lamivudineOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-lamivudine", "Lamivudine 150mg",
			DrugReferenceTestSupport.set("Lamivudine 150mg", "lamivudine"), null, null, null);
	}

	/** How a francophone dictionary spells CIEL 75876 — again a string the fixture carries nowhere, so
	 *  the concept key is provably the only thing that can reach the substance. */
	protected static final String INEXIUM_ORDER = "Inexium 40mg";

	/** The uuid the shipped bridge records for CIEL 75876, {@code Esomeprazole magnesium} — filed on
	 *  Omeprazole AND Esomeprazole, which are two substances by
	 *  {@code DdiDrugReferenceSource.substanceIds}' own rule. */
	protected static final String ESOMEPRAZOLE_CONCEPT = "75876AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/** The ambiguously bridged prescription, optionally carrying the ATC code its concept publishes. */
	protected static PatientClinicalContext.ActiveDrugOrder inexiumOrder(Set<String> atcCodes) {
		return PatientClinicalContext.ActiveDrugOrder.named("order-inexium", INEXIUM_ORDER,
			DrugReferenceTestSupport.set(INEXIUM_ORDER), atcCodes, null, ESOMEPRAZOLE_CONCEPT);
	}

	/** The co-prescription the fixture DOES name, so the bridged substance has a pair to chip with. */
	protected static PatientClinicalContext.ActiveDrugOrder clopidogrelOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-clopidogrel", "Clopidogrel 75mg",
			DrugReferenceTestSupport.set("Clopidogrel 75mg", "clopidogrel"), null, null, null);
	}

	/** How a francophone dictionary spells the fixed-dose combination CIEL 103166 — again a string the
	 *  fixture carries in no field of any entry. */
	protected static final String KIVEXA_ORDER = "Kivexa 600/300";

	/** The uuid the shipped bridge records for CIEL 103166, {@code Abacavir / lamivudine} — filed on
	 *  Abacavir AND Lamivudine, which the prescription really does BOTH contain. */
	protected static final String ABACAVIR_LAMIVUDINE_CONCEPT = "103166AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/** The combination prescription, joined to the dataset by its concept alone. */
	protected static PatientClinicalContext.ActiveDrugOrder kivexaOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-kivexa", KIVEXA_ORDER,
			DrugReferenceTestSupport.set(KIVEXA_ORDER), null, null, ABACAVIR_LAMIVUDINE_CONCEPT);
	}

	/** The co-prescription the fixture DOES name, carrying the {@code Minor} rule with lamivudine. */
	protected static PatientClinicalContext.ActiveDrugOrder trimethoprimOrder() {
		return PatientClinicalContext.ActiveDrugOrder.named("order-trimethoprim", "Trimethoprim 100mg",
			DrugReferenceTestSupport.set("Trimethoprim 100mg", "trimethoprim"), null, null, null);
	}

	protected static PatientClinicalContext chart(PatientClinicalContext.ActiveDrugOrder... orders) {
		Set<String> names = DrugReferenceTestSupport.set();
		Set<String> codes = DrugReferenceTestSupport.set();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
			codes.addAll(order.getAtcCodes());
		}
		return DrugReferenceTestSupport.ctx(38, null, names, codes, null, null,
			Arrays.asList(orders));
	}
}
