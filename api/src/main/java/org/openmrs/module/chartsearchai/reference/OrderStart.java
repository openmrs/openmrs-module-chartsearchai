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

import java.util.Date;

import org.openmrs.Order;

/**
 * Whether an order has started, and when it will or did, as core decides it: the drug-safety side's rule, which a
 * chart showing the same orders reads too (ADR Decision 830).
 */
public final class OrderStart {

	private OrderStart() {
	}

	/**
	 * @return when {@code order} is scheduled to start, for an order that has NOT started — core's
	 *         {@code Order.getEffectiveStartDate()}, where core's {@code Order.isStarted()} answers false —
	 *         or {@code null} for one that has (issue #553). The one spelling of that decision, read by the
	 *         safety layer's order read ({@code PatientClinicalContextBuilder}) and by a chart that shows the same
	 *         orders, so the chart line and the chips cannot decide it two ways; never a reading of
	 *         {@code scheduledDate} here.
	 */
	public static Date scheduledStartOf(Order order) {
		return order.isStarted() ? null : order.getEffectiveStartDate();
	}

	/**
	 * @return when {@code order} started, for an order that HAS — core's {@code Order.getEffectiveStartDate()}, where
	 *         core's {@code Order.isStarted()} answers true — or {@code null} for one that has not: the other half of
	 *         {@link #scheduledStartOf}, decided by the same two calls (ADR Decision 621).
	 */
	public static Date startedOnOf(Order order) {
		return order.isStarted() ? order.getEffectiveStartDate() : null;
	}
}
