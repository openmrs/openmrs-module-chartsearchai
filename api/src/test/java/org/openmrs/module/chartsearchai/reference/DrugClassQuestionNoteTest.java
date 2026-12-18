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
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.bundledGroups;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.serviceWith;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.shippedEntries;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
	 * call a drug a class. Each term is asked as written and less a final s (ADR Decision 848). It reaches the code
	 * table only: the groups file names classes too, the one the module ships asked below of each group's name, an
	 * operator's own by no test.
	 */
	@Test
	public void everyCuratedClassTermResolvesToNoSubstanceInTheShippedKnowledgeBase() {
		DrugReferenceService shipped = serviceWith(shippedEntries());

		for (String term : DrugClassNames.terms().keySet()) {
			for (String spelling : spellings(term)) {
				assertTrue(shipped.findImpliedByQuery(spelling).isEmpty(),
						"the curated class term \"" + term + "\", as \"" + spelling + "\", names a substance of the "
								+ "shipped knowledge base, so it is a drug name and not a class term");
			}
		}
	}

	/**
	 * The same criterion asked of each class NAME the table reports, its value column (ADR Decision 848): a class name
	 * that named a substance of the shipped knowledge base would put a drug into the note the module renders for its
	 * class, citable reference prose. The side's own guard over its own table, as the case above is over the terms, and
	 * asked as that case asks.
	 */
	@Test
	public void everyClassNameTheTableReportsResolvesToNoSubstanceInTheShippedKnowledgeBase() {
		DrugReferenceService shipped = serviceWith(shippedEntries());
		Set<String> classNames = new LinkedHashSet<String>(DrugClassNames.terms().values());
		assertTrue(!classNames.isEmpty(), "precondition: the table reports a class");

		for (String className : classNames) {
			for (String spelling : spellings(className)) {
				assertTrue(shipped.findImpliedByQuery(spelling).isEmpty(),
						"the class name \"" + className + "\" the curated table reports, as \"" + spelling
								+ "\", names a substance of the shipped knowledge base, so the note naming that class "
								+ "names a drug");
			}
		}
	}

	/**
	 * The same criterion asked of each group name the module ships (ADR Decision 848): the note prints a group's name
	 * as it prints a class name of the table, and the groups file the module ships is the side's own data, read by
	 * every install that has no file of its own. Loaded as production loads it, and asked as the cases above ask.
	 */
	@Test
	public void everyShippedGroupNameResolvesToNoSubstanceInTheShippedKnowledgeBase() {
		DrugReferenceService shipped = serviceWith(shippedEntries());
		List<CrossReactivityGroup> groups = bundledGroups();
		assertTrue(!groups.isEmpty(), "precondition: the module ships a group");

		for (CrossReactivityGroup group : groups) {
			for (String spelling : spellings(group.getName())) {
				assertTrue(shipped.findImpliedByQuery(spelling).isEmpty(),
						"the shipped group \"" + group.getName() + "\", as \"" + spelling + "\", names a substance of "
								+ "the shipped knowledge base, so the note naming that class names a drug");
			}
		}
	}

	/**
	 * {@code name}, and {@code name} less a final s where it ends in one: a drug's name in the plural names the drug
	 * all the same, and {@link DrugReferenceService#findImpliedByQuery} can miss it, "Warfarins" finding no drug where
	 * "Warfarin" finds one, so "Warfarins" is asked as "Warfarin" too (ADR Decision 848).
	 */
	private static List<String> spellings(String name) {
		List<String> spellings = new ArrayList<String>();
		spellings.add(name);
		if (name.length() > 1 && Character.toLowerCase(name.charAt(name.length() - 1)) == 's') {
			spellings.add(name.substring(0, name.length() - 1));
		}
		return spellings;
	}
}
