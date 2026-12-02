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

import java.util.Date;

/**
 * One record of the chart an answer was given over, as the drug-safety screen reads it: the index the answer's inline
 * markers cite it by, its text, the two order stamps the chart builder put on it, and the two classifications the screen
 * asks of it. The answering module's own record type implements this — chartsearchai's
 * {@code PatientChartSerializer.RecordMapping} — so this module reads no type of that module's (ADR Decision 800).
 *
 * <p>Every reading here is the IMPLEMENTER's, made once where the record was built, and never re-derived by the screen:
 * the order stamps are chartsearchai's {@code getOrderActive()} rule (issue #317), and the two classifications are its
 * reference-group classifier and its drug-order type, asked there and nowhere here, so no type NAME reaches this module.
 */
public interface CitableRecord {

	/** @return the index the answer's inline markers cite this record by */
	int getIndex();

	/** @return the record's content — what the model read and may quote — or {@code null} */
	String getText();

	/** @return {@code TRUE} where the record is this patient's order and in force, {@code FALSE} where it is hers and not,
	 *          {@code null} where the chart builder cannot say — never collapse it to a boolean */
	Boolean getOrderActive();

	/** @return when the order this record is about stopped, or {@code null} */
	Date getOrderStopDate();

	/**
	 * @return whether this record is in the REFERENCE group — material the answering module rendered into the prompt
	 *         rather than a record about this patient — as that module's classifier decides it, never a type name. Named
	 *         for that classifier's group rather than after chartsearchai's private {@code isReferenceMaterial}, the
	 *         grounding view of the same classifier, which an implementation must not borrow.
	 */
	boolean isReferenceGroup();

	/** @return whether this record is one of this patient's drug orders as the chart recorded it */
	boolean isDrugOrderRecord();
}
