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
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The constants and the arrangements {@link DrugInPlayHerOwnOrderReferentTest} shares with the other tests that extend
 * this class, each declared once: the side's test pins, over an arrangement, the premise a case of the other's rests on
 * (ADR Decision 846).
 */
public abstract class DrugInPlayHerOwnOrderReferentTestSupport {

	/** Verbatim DDInter excerpt: Simvastatin × Clarithromycin is Major. */
	protected static final String ALIAS_FIXTURE = DrugReferenceTestSupport.DDI_ALIAS_DRUG_NAMES;

	/** One active order carrying the ATC codes a concept dictionary mapped its concept to — the per-order
	 *  codes {@code PatientClinicalContextBuilder} reads (issue #132). */
	protected static PatientClinicalContext.ActiveDrugOrder coded(String display, String... codes) {
		return DrugReferenceTestSupport.activeOrder("order-" + display, display,
			DrugReferenceTestSupport.set(display), DrugReferenceTestSupport.set(codes));
	}

	/** A chart of {@code orders}, their names and codes unioned into the flattened sets the way the builder
	 *  unions them, resolved as {@code DrugReferenceTestSupport.contextNaming} resolves its orders. */
	protected static PatientClinicalContext chartOf(DrugReferenceService service,
			PatientClinicalContext.ActiveDrugOrder... orders) {
		Set<String> names = new LinkedHashSet<String>();
		Set<String> codes = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
			codes.addAll(order.getAtcCodes());
		}
		return service.withReferenceNames(DrugReferenceTestSupport.ctx(40, null, names, codes, null, null,
			Arrays.asList(orders)));
	}

	/** A question proposing an oral course of a drug she holds only as a locally applied gel. */
	protected static final String ORAL_DICLOFENAC = "Can I start her on oral diclofenac?";

	/** Her Voltaren gel beside warfarin: what {@link #ORAL_DICLOFENAC} is asked over. */
	protected static PatientClinicalContext voltarenGelBesideWarfarin(DrugReferenceService service) {
		return chartOf(service, coded("Voltaren gel", "M02AA15"), coded("Warfarin 5mg", "B01AA03"));
	}

	/** A question about a drug she holds, which the data files only under locally applied groups. */
	protected static final String SALICYLIC_ACID = "Can I give her salicylic acid?";

	/** Her salicylic acid order beside methotrexate: what {@link #SALICYLIC_ACID} is asked over. */
	protected static PatientClinicalContext salicylicAcidBesideMethotrexate(DrugReferenceService service) {
		return chartOf(service, coded("Salicylic acid", "D01AE12", "S01BC08"),
			coded("Methotrexate 2.5mg", "L01BA01", "L04AX03"));
	}

	/** A question about a systemic drug she holds, which ATC files under a locally applied group alone. */
	protected static final String SULFASALAZINE = "Is it safe to add sulfasalazine for her?";

	/** Her sulfasalazine tablets beside warfarin: what {@link #SULFASALAZINE} is asked over. */
	protected static PatientClinicalContext sulfasalazineBesideWarfarin(DrugReferenceService service) {
		return chartOf(service, coded("Sulfasalazine 500mg tablets", "A07EC01"), coded("Warfarin 5mg", "B01AA03"));
	}

	/** The code of the tablet she holds beside a hydrocortisone cream, known by no name the data carries. */
	protected static final String TABLET_CODE = "H02AB09";
}
