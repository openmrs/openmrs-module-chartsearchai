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

/**
 * The fixtures {@link NestedNameDoseTieTest} shares with {@code NestedNameDoseTieChartTest}, chartsearchai's reading
 * cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class NestedNameDoseTieTestSupport {

	protected static final String FIXTURE = "chartsearchai-test/drug-reference-nested-name-dose-tie.json";

	protected static final String QUESTION = "Is estrone or estrone sulfate or clavulanate safe for her?";

	/** The substance named TWICE in one clause: once nested inside the combination's name, once on its
	 *  own, immediately after the dose the answer states for it. Judging the substance on a single
	 *  reported occurrence silences it — the nested mention is the nearer of the two, and the
	 *  combination contains it. Observable in its case, which it was not while the container could still veto
	 *  the survivor: reduce {@code DrugReference.namedOccurrences} to its single nearest occurrence and
	 *  that case reddens, so it pins the all-occurrences widening alongside
	 *  {@code NestedNameDoseTieTest.NAMED_TWICE_AT_THE_SAME_DISTANCE} rather than merely agreeing with a single-occurrence
	 *  accessor. */
	protected static final String NAMED_NESTED_AND_INDEPENDENTLY =
			"Amoxicillin and clavulanate ok, 2.5 mg clavulanate daily.";
}
