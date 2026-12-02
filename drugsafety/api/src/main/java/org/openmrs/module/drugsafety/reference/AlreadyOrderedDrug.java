/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety.reference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A drug the question proposes and the active orders it is already in, as the drug-safety finding
 * saying so names them — chartsearchai's {@code PatientChart.getDrugsAlreadyOrdered()} (issue #548).
 */
public final class AlreadyOrderedDrug {

	private final String drug;

	private final List<String> orders;

	private final int orderCount;

	private final int prescriptionCount;

	private final String consequence;

	/**
	 * @param drug the drug as the finding names it
	 * @param orders the orders as the finding names them, in its order: each display once, followed by
	 *        the count of orders carrying it where that is more than one
	 * @param orderCount how many active orders those labels stand for
	 * @param consequence what adding the drug would duplicate, in the words the clause after the question
	 *        states and a one-order finding's sentence ends with ({@code DrugSafetyValidator.consequenceOfAdding})
	 */
	public AlreadyOrderedDrug(String drug, List<String> orders, int orderCount, String consequence) {
		this(drug, orders, orderCount, orderCount, consequence);
	}

	/**
	 * As {@link #AlreadyOrderedDrug(String, List, int, String)}, where those orders are fewer prescriptions (ADR
	 * Decision 663).
	 *
	 * @param prescriptionCount how many prescriptions those orders are — fewer than {@code orderCount} where some are
	 *        repeat orders of one ({@code DrugSafetyValidator.prescriptionCount})
	 */
	public AlreadyOrderedDrug(String drug, List<String> orders, int orderCount, int prescriptionCount,
			String consequence) {
		this.drug = drug;
		this.orders = Collections.unmodifiableList(new ArrayList<String>(orders));
		this.orderCount = orderCount;
		this.prescriptionCount = prescriptionCount;
		this.consequence = consequence;
	}

	public String getDrug() {
		return drug;
	}

	public List<String> getOrders() {
		return orders;
	}

	/** How many active orders {@link #getOrders()} stands for — more than its size where two orders
	 *  share one display. */
	public int getOrderCount() {
		return orderCount;
	}

	/** How many prescriptions those orders are (ADR Decision 663). One where the orders are repeat orders of one
	 *  prescription, which only the proposal would duplicate. */
	public int getPrescriptionCount() {
		return prescriptionCount;
	}

	/** What adding the drug would duplicate — the orders, or where one of them may carry another
	 *  substance, the drug they carry (review round 3 of PR #554). Written beside the finding's sentence,
	 *  so the clause after the question and a one-order finding cannot state two consequences. */
	public String getConsequence() {
		return consequence;
	}

	@Override
	public boolean equals(Object other) {
		if (!(other instanceof AlreadyOrderedDrug)) {
			return false;
		}
		AlreadyOrderedDrug that = (AlreadyOrderedDrug) other;
		return drug.equals(that.drug) && orders.equals(that.orders) && orderCount == that.orderCount
				&& prescriptionCount == that.prescriptionCount && consequence.equals(that.consequence);
	}

	@Override
	public int hashCode() {
		return 31 * (31 * (31 * drug.hashCode() + orders.hashCode()) + orderCount) + consequence.hashCode();
	}

	// No toString: it would render the names of this patient's medications, and a diagnostic log line
	// may carry none (issue #439).
}
