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
 * A test class that turns the derived tier on, for {@link DerivedTierFixtureGuard}'s probes alone (ADR Decision 855): a
 * class extending it, or a type nested in it, turns the tier on too, as a subclass runs the setup it inherits. The guard
 * names this class and each member, so a change here is a change to its probes, and no other change touches them. It
 * loads no fixture, so the side's half holds it and refuses it nothing.
 */
public abstract class DerivedTierFixtureProbeTierOn {

	/** A type nested here, so a class extending it, through an import, turns the tier on. */
	public abstract static class NestedInProbeTierOn {

		/**
		 * The property's key under a name of its own, compiled into the nested class's own class file, so a probe naming
		 * it turns the tier on only where a nested class's constants are read as its outer class's.
		 */
		public static final String KEY = DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS;
	}
}
