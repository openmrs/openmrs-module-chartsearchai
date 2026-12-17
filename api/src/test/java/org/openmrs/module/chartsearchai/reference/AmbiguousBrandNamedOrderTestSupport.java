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
import java.util.Collections;
import java.util.Set;

/**
 * The constant and helpers {@link AmbiguousBrandNamedOrderTest} shares with the other tests that extend this
 * class, each declared once.
 */
public abstract class AmbiguousBrandNamedOrderTestSupport {

	/**
	 * Three families the shipped knowledge base files a brand under two substances of — three of the
	 * four the review drove, each raising a duplicate-therapy chip against its own prescription and none
	 * on {@code main}; the fourth, Nexium, is one substance's since ADR Decision 662. Row 0 is the
	 * order's display; row 1 the question; row 2 the substance the question asks about; row 3 the sibling
	 * substance the chip named as a second active order.
	 */
	protected static final String[][] AMBIGUOUS_BRANDS = {
			{ "Neurontin 300mg", "Can I give her gabapentin?", "Gabapentin", "Gabapentin enacarbil" },
			{ "Tricor 145mg", "Can I give her fenofibrate?", "Fenofibrate", "Fenofibric acid" },
			{ "Nasonex", "Can I give her mometasone?", "Mometasone", "Mometasone furoate" } };

	protected static DrugReferenceService shippedService() {
		return DrugReferenceTestSupport.serviceWithGroups(DrugReferenceTestSupport.shippedEntries());
	}

	/** One active drug order whose concept a dictionary mapped to nothing — the shape
	 *  {@code addPartnersForUnmappedOrders} exists for, and the one a brand-named prescription has
	 *  wherever the dictionary does not carry the brand. */
	protected static PatientClinicalContext unmappedOrder(String display) {
		Set<String> names = DrugReferenceTestSupport.set(display);
		return DrugReferenceTestSupport.ctx(60, null, names, null, null, null,
				Arrays.asList(DrugReferenceTestSupport.activeOrder("order-uuid-392", display, names,
						Collections.<String> emptySet())));
	}

	protected static DrugSafetyValidator shippedValidator() {
		return DrugReferenceTestSupport.validator(shippedService());
	}
}
