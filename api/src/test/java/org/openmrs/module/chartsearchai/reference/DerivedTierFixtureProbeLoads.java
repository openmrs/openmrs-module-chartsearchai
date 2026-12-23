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
 * Each way a test reaches a fixture, for {@link DerivedTierFixtureGuard}'s probes alone (ADR Decision 855): the guard
 * names this class and each member, so a change here is a change to its probes, and no other change touches them. It
 * turns no tier on. Its two fixtures are the probes' own, which no test loads and no list holds.
 */
public abstract class DerivedTierFixtureProbeLoads {

	/** The probes' fixture carrying the derived table, folded from another class's constant as {@link #FOLDED} is. */
	public static final String WITH_THE_TABLE = Stem.WITH_THE_TABLE + ".json";

	/** The probes' fixture without the derived table. */
	public static final String WITHOUT_THE_TABLE = "ddi-derived-tier-probe-without-table.json";

	/** {@link #WITH_THE_TABLE}, folded by the compiler from another class's constant, so no literal here spells it. */
	public static final String FOLDED = Stem.WITH_THE_TABLE + ".json";

	/** {@link #WITHOUT_THE_TABLE} as the resource path a test opens, its folder before its name. */
	public static final String AS_A_PATH = "chartsearchai-test/ddi-derived-tier-probe-without-table.json";

	/**
	 * @return {@link #AS_A_PATH}, reached through another method and then a constant, as a helper building a service
	 *         over a fixture does
	 */
	public static String service() {
		return load();
	}

	private static String load() {
		return AS_A_PATH;
	}

	/** A type nested here, so a class implementing it inherits what this class loads. */
	public interface NestedInProbeLoads {
	}

	/** The stem {@link #WITH_THE_TABLE} and {@link #FOLDED} are folded from. */
	static final class Stem {

		static final String WITH_THE_TABLE = "ddi-derived-tier-probe-with-table";
	}
}
