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

import java.util.ArrayList;
import java.util.List;

/**
 * The fixtures {@link FoldedOperandTest} shares with {@code FoldedOperandChartTest}, chartsearchai's reading cases of
 * its tests, each declared once (ADR Decision 844).
 */
public abstract class FoldedOperandTestSupport {

	/** A name no shipped or fixture entry carries, aliased by BOTH probes — see {@code Probe}. */
	protected static final String SHARED_ALIAS = "zzq-probe";

	/**
	 * An entry that names nothing in any fixture, so inserting it perturbs no chip, whose only job is
	 * to record WHICH operand instance each scan handed it. An instrument, not a mock: every method
	 * below delegates to {@code super} and the answer the pipeline gets is the real one.
	 */
	public static final class Probe extends DrugReference {

		public final List<DrugReference.FoldedName> named = new ArrayList<DrugReference.FoldedName>();

		public final List<DrugReference.FoldedName> ranked = new ArrayList<DrugReference.FoldedName>();

		public final List<String> prose = new ArrayList<String>();

		public final List<DrugReference.FoldedName> witnessed =
				new ArrayList<DrugReference.FoldedName>();

		public Probe(String id) {
			setId(id);
			setName(id);
			// Two aliases: one of its own, and one BOTH probes share. The shared one is what puts the two
			// of them in one candidate set, which is the only way the witness pass and the ranking scans
			// reach them at all — a probe that matches nothing is never in `matched` and never outranks
			// anything, so those scans would visit it and record nothing.
			setAliases(java.util.Arrays.asList(id, SHARED_ALIAS));
		}

		@Override
		public boolean matchesDrugName(DrugReference.FoldedName drugName) {
			named.add(drugName);
			return super.matchesDrugName(drugName);
		}

		@Override
		public int nameMatchStrength(DrugReference.FoldedName drugName) {
			ranked.add(drugName);
			return super.nameMatchStrength(drugName);
		}

		@Override
		public List<String> aliasesNaming(DrugReference.FoldedName drugName) {
			witnessed.add(drugName);
			return super.aliasesNaming(drugName);
		}

		@Override
		public boolean matchesFoldedText(String foldedLowerText) {
			prose.add(foldedLowerText);
			return super.matchesFoldedText(foldedLowerText);
		}
	}
}
