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
 * A record of the patient's chart as the drug-safety check reads one: a record an answer may cite and may be reciting,
 * and the drug order it may be of. Whoever assembles the chart implements it, and decides with its own vocabulary what
 * kind of record each one is (ADR Decision 834) and whether an answer cites it (ADR Decision 835).
 */
public interface ChartRecord {

	/**
	 * @param answer the answer the chart was read for, or {@code null}
	 * @return whether {@code answer} cites this record, by whatever marker the answer was asked to cite records with
	 */
	boolean isCitedBy(String answer);

	/** @return the record's text, or {@code null} where it has none */
	String getText();

	/**
	 * @return whether the drug order this record is of is in force: {@code TRUE} it is, {@code FALSE} it is the
	 *         patient's and not in force, and {@code null} where that cannot be said. The check reads it only of a
	 *         record {@link #isDrugOrder} answers true for.
	 */
	Boolean getOrderActive();

	/**
	 * @return when the drug order this record is of stopped being in force, or {@code null} where no date is known.
	 *         {@code null} is never a claim that the order is in force, which only {@link #getOrderActive} answers,
	 *         and a record it marks not in force may carry none.
	 */
	Date getOrderStopDate();

	/**
	 * @return whether this record is one of the patient's drug orders as the chart records it, rather than a record
	 *         written about an order, such as one standing in for an order the chart's records leave out: the check
	 *         reads only these as orders, and asks {@link #getOrderActive} which of them ended
	 */
	boolean isDrugOrder();

	/**
	 * @return whether this record is reference material an answer could be reciting: prose put into what the answer
	 *         was written from rather than a record about this patient, any record rendered from this check's own
	 *         findings among it ({@code DrugSafetyValidator.isRecitableReferenceMaterial} records why)
	 */
	boolean isRecitableReferenceMaterial();
}
