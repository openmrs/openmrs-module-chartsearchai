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
 * The drug-safety side's blank-string predicate and the coalescer built on it (ADR Decision 830). Code outside the side
 * that asks whether one of the side's entries or warnings holds a blank value asks these, as the side's own calls of
 * them do.
 */
public final class DrugSafetyText {

	private DrugSafetyText() {
	}

	/** @return true when {@code value} is null or holds nothing but what {@link String#trim} removes */
	public static boolean isBlank(String value) {
		return value == null || value.trim().isEmpty();
	}

	/** @return the first non-blank of {@code values} (as given, untrimmed), or null when none —
	 *          the one note-or-token / label coalescer shared by the drug-reference renderer and
	 *          validator so blank-vs-null handling cannot drift between them. */
	public static String firstNonBlank(String... values) {
		for (String value : values) {
			if (!isBlank(value)) {
				return value;
			}
		}
		return null;
	}
}
