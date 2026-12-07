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
 * Whether an order has started, and when it will or did, as core decides it, and the words that state an order not yet
 * started with its date: the drug-safety side's rules, which a chart showing the same orders reads too (ADR Decisions
 * 830 and 832).
 */
public final class OrderStart {

	/** The words ahead of a not-started order's date, which {@link #scheduledToStart} puts there (issue #553). */
	private static final String SCHEDULED_TO_START_WORDS = "scheduled to start ";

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

	/**
	 * @return {@code "scheduled to start <date>"}, the date spelled as every date the module publishes
	 *         ({@link DateFormatUtil#formatDate}) — the words a safety finding naming a not-started order and a
	 *         chart line stating its status share (issue #553), so the two cannot come apart
	 */
	public static String scheduledToStart(Date startDate) {
		return SCHEDULED_TO_START_WORDS + DateFormatUtil.formatDate(startDate);
	}
}
