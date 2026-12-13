/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai;

/**
 * Java 11 that a later language reads otherwise: an unqualified call of a method named {@code yield}, which Java 14
 * on reads as a switch expression's {@code yield}. {@link ProjectInstructionsGuardTest} parses the sources at the
 * release the build compiles the module for, so this one parses on every JDK the build runs on; parsed in the language
 * of the JDK that runs it, it fails the guard on JDKs 17 and 21 alone (ADR Decision 842).
 */
final class GuardSourceLevelProbe {

	private GuardSourceLevelProbe() {
	}

	static int yield(int value) {
		return value;
	}

	static int call() {
		return yield(1);
	}
}
