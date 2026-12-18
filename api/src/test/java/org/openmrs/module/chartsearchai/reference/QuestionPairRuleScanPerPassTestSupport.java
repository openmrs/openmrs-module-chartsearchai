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

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * The fixtures {@link QuestionPairRuleScanPerPassTest} shares with {@code QuestionPairRuleScanPerPassChartTest},
 * chartsearchai's reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class QuestionPairRuleScanPerPassTestSupport {

	/** Excerpt drugs whose own name resolves exactly one row, asserted per step by
	 *  {@code QuestionPairRuleScanPerPassTest.walksByDrugCount}. */
	protected static final List<String> EXCERPT_DRUGS = Arrays.asList("warfarin", "simvastatin",
			"clarithromycin", "amiodarone", "digoxin", "fluconazole", "sertraline", "tramadol");

	/** Drugs no rule of any other relates, so {@code pairKeyNames}' break never fires — the shape the
	 *  excerpt cannot express, its 120 links being all 120 pairs its 16 drugs admit. */
	protected static final String UNRELATED_FIXTURE = "chartsearchai-test/drug-reference-unrelated-pairs.json";

	protected static final List<String> UNRELATED_DRUGS = Arrays.asList("alfazine", "betazine",
			"gammazine", "deltazine", "epsilzine", "zetazine", "iotazine", "kappazine");

	/** Counts the times production asks a rule list for an iterator. Same elements, same order. */
	public static final class CountingRules extends AbstractList<DrugReference.Interaction> {

		public static int walks;

		public final List<DrugReference.Interaction> delegate;

		public CountingRules(List<DrugReference.Interaction> delegate) {
			this.delegate = delegate;
		}

		@Override
		public DrugReference.Interaction get(int index) {
			return delegate.get(index);
		}

		@Override
		public int size() {
			return delegate.size();
		}

		@Override
		public Iterator<DrugReference.Interaction> iterator() {
			walks++;
			return super.iterator();
		}
	}

	protected static List<DrugReference> counting(List<DrugReference> entries) {
		for (DrugReference entry : entries) {
			entry.setInteractions(new CountingRules(
					new ArrayList<DrugReference.Interaction>(entry.getInteractions())));
		}
		return entries;
	}
}
