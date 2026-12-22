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

/**
 * A chart record a test of the side's hands the check, each answer {@link ChartRecord} asks stated by the test: its
 * text, whether it is one of the patient's drug orders and that order's stamps, whether it is reference material an
 * answer could be reciting, and the one answer that cites it (ADR Decision 852).
 *
 * <p>Whoever assembles a chart implements {@link ChartRecord}, deciding with its own vocabulary what kind of record each
 * is (ADR Decision 834) and whether an answer cites it (ADR Decision 835), so a test of the side's states both, as its
 * tests state the request they make (ADR Decision 845). {@link #isCitedBy} answers {@code true} for the answer
 * {@link #citedBy} named and for no other, never by reading a marker in it: the marker an answer cites records with
 * is the caller's, and a reading of it here would be a second copy of that caller's, as Decision 835 found a syntax of
 * the side's own to be.
 */
public final class StatedChartRecord implements ChartRecord {

	private final String text;

	private final boolean drugOrder;

	private final Boolean orderActive;

	private final Date orderStopDate;

	private final boolean recitableReferenceMaterial;

	private final String citingAnswer;

	private StatedChartRecord(String text, boolean drugOrder, Boolean orderActive, Date orderStopDate,
			boolean recitableReferenceMaterial, String citingAnswer) {
		this.text = text;
		this.drugOrder = drugOrder;
		this.orderActive = orderActive;
		this.orderStopDate = orderStopDate;
		this.recitableReferenceMaterial = recitableReferenceMaterial;
		this.citingAnswer = citingAnswer;
	}

	/**
	 * A record of the patient's chart that is neither one of her drug orders nor reference material, as an
	 * observation, a condition or an allergy is.
	 */
	public static StatedChartRecord chartRecord(String text) {
		return new StatedChartRecord(text, false, null, null, false, null);
	}

	/**
	 * One of the patient's drug orders as her chart records it: in force where {@code orderActive} is {@code TRUE},
	 * hers and not in force where it is {@code FALSE}, stopped on {@code orderStopDate} where that is known, and of an
	 * order whose standing cannot be said where it is {@code null}.
	 */
	public static StatedChartRecord drugOrderRecord(String text, Boolean orderActive, Date orderStopDate) {
		return new StatedChartRecord(text, true, orderActive, orderStopDate, false, null);
	}

	/** Reference material an answer could be reciting, as a record written from the drug-reference data is. */
	public static StatedChartRecord referenceMaterial(String text) {
		return new StatedChartRecord(text, false, null, null, true, null);
	}

	/** This record, cited by {@code answer} and by no other answer. */
	public StatedChartRecord citedBy(String answer) {
		return new StatedChartRecord(text, drugOrder, orderActive, orderStopDate, recitableReferenceMaterial, answer);
	}

	@Override
	public boolean isCitedBy(String answer) {
		return citingAnswer != null && citingAnswer.equals(answer);
	}

	@Override
	public String getText() {
		return text;
	}

	@Override
	public Boolean getOrderActive() {
		return orderActive;
	}

	@Override
	public Date getOrderStopDate() {
		return orderStopDate;
	}

	@Override
	public boolean isDrugOrder() {
		return drugOrder;
	}

	@Override
	public boolean isRecitableReferenceMaterial() {
		return recitableReferenceMaterial;
	}

	@Override
	public String toString() {
		return "StatedChartRecord[" + text + (citingAnswer == null ? "" : ", cited") + "]";
	}
}
