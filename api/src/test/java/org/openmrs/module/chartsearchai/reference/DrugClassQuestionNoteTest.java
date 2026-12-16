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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.serviceWith;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.shippedEntries;

import org.junit.jupiter.api.Test;

/**
 * A question that names a drug CLASS rather than a substance — issue #354.
 *
 * <p>Question-driven resolution is substance-name matching end to end, so {@code an oral
 * contraceptive} and {@code an NSAID} resolve to nothing: no reference record is injected, no arm
 * has a subject, and the module falls SILENT — indistinguishable, to a reader of the prompt, from a
 * question that is not about drugs at all. The answer then states that the records do not address
 * the question, while the knowledge base holds a rated pair against the patient's own order for
 * every member of the class.
 */
public class DrugClassQuestionNoteTest {

	/**
	 * Criterion (2) of what may be admitted to the code table, asked of the shipped knowledge base
	 * through the production accessor: a term that resolved to a substance would make the module
	 * call a drug a class. It reaches the code table only — a group name comes from operator data
	 * this test cannot speak for.
	 */
	@Test
	public void everyCuratedClassTermResolvesToNoSubstanceInTheShippedKnowledgeBase() {
		DrugReferenceService shipped = serviceWith(shippedEntries());

		for (String term : DrugClassNames.terms().keySet()) {
			assertTrue(shipped.findImpliedByQuery(term).isEmpty(),
					"the curated class term \"" + term + "\" names a substance of the shipped "
							+ "knowledge base, so it is a drug name and not a class term");
		}
	}
}
