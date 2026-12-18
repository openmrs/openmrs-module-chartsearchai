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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The drug classes this module names by a term of its own, and the curated group a recorded allergen names (ADR
 * Decision 829). Two readings share the table, so that a class a question names and a class a recorded allergen names
 * are one class: {@link #groupNamedBy} reads an allergen by it, and a reader of a clinician's question reads the
 * question by {@link #terms}.
 *
 * <p><b>What may be admitted, stated so it can be re-applied.</b> A term is admitted only when
 * <ol>
 * <li>it designates a drug CLASS — a pharmacological, chemical or therapeutic grouping — rather than
 * the name of any single substance;</li>
 * <li>it resolves to no entry of the shipped knowledge base, as written or less a final s, which is a DATA GUARD
 * ({@code DrugClassQuestionNoteTest.everyCuratedClassTermResolvesToNoSubstanceInTheShippedKnowledgeBase},
 * through {@link DrugReferenceService#findImpliedByQuery}) and not a claim made here. It binds BOTH
 * columns: the term is what a question is matched against, and the class name beside it is what the
 * record PRINTS, so the second is guarded too: by
 * {@code DrugClassQuestionNoteTest.everyClassNameTheTableReportsResolvesToNoSubstanceInTheShippedKnowledgeBase} (ADR
 * Decision 848), which puts each name to the same accessor, and by
 * {@code DrugClassQuestionNoteChartTest.everyClassNameTheTableCanReportNamesNoSubstanceOfTheShippedKnowledgeBase},
 * which drives a question per term through the injector and puts the rendered note back through it.
 * Guarding the keys alone had left the value column unguarded: measured 2026-09-02 with
 * {@code everyClassNameTheTableCanReportNamesNoSubstanceOfTheShippedKnowledgeBase} deleted, a term whose value was a
 * drug name shipped with the whole build green;</li>
 * <li>where a curated cross-reactivity group already publishes the same class, the duplication is
 * DELIBERATE rather than forbidden: {@code NSAID} is named here outright, so that an install's own groups
 * file cannot lose it.</li>
 * </ol>
 * Incompleteness is MONOTONE and that is what makes a partial vocabulary safe: an unrecognised class
 * term leaves the module exactly as silent as it is today, while a wrongly admitted one would have
 * the module call a drug a class — which is what (2) exists to prevent.
 */
public final class DrugClassNames {

	/**
	 * Term → the class name a note reports it as, which is the class the QUESTION named and never a
	 * wider or narrower one: {@code hormonal contraceptive} is not a spelling of {@code oral
	 * contraceptive} but a different class, so it reports itself. The value column exists for the
	 * genuine spellings beside it. Insertion-ordered; where two terms of the same length are both
	 * carried the order does decide, a residue of any reader that takes the longest term.
	 *
	 * <p>The first six classes. Two are the issue's — {@code oral contraceptive}, which no ATC subtree
	 * expresses, and {@code NSAID}, which the shipped curated group also names, deliberately both, so
	 * that an install's own groups file cannot lose the class. The third, {@code hormonal contraceptive},
	 * is not the issue's: it is here because reporting a hormonal question as the narrower oral class would state
	 * something false about the question in a record the answer may cite. {@code statin}, {@code ACE
	 * inhibitor} and {@code proton pump inhibitor} are ADR Decision 262's, classes a clinician names in
	 * place of a drug ("Is it safe to give her a statin?").
	 *
	 * <p>Lower-cased at the source rather than at the scan: {@link DrugReference#containsWord} folds
	 * and lower-cases both operands for itself, so these are written in the form a reader compares
	 * against the question, not in a form this class has to normalise.
	 */
	private static final Map<String, String> TERMS;

	static {
		Map<String, String> terms = new LinkedHashMap<String, String>();
		terms.put("oral contraceptive", "oral contraceptive");
		terms.put("oral contraceptives", "oral contraceptive");
		terms.put("contraceptive pill", "oral contraceptive");
		terms.put("contraceptive pills", "oral contraceptive");
		terms.put("birth control pill", "oral contraceptive");
		terms.put("birth control pills", "oral contraceptive");
		terms.put("hormonal contraceptive", "hormonal contraceptive");
		terms.put("hormonal contraceptives", "hormonal contraceptive");
		terms.put("nsaid", "NSAID");
		terms.put("nsaids", "NSAID");
		terms.put("non-steroidal anti-inflammatory", "NSAID");
		terms.put("nonsteroidal anti-inflammatory", "NSAID");
		// ADR Decision 262: "Is it safe to give her a statin?" was told only "The records do not address …".
		terms.put("statin", "statin");
		terms.put("statins", "statin");
		terms.put("ace inhibitor", "ACE inhibitor");
		terms.put("ace inhibitors", "ACE inhibitor");
		terms.put("ppi", "proton pump inhibitor");
		terms.put("ppis", "proton pump inhibitor");
		terms.put("proton pump inhibitor", "proton pump inhibitor");
		terms.put("proton pump inhibitors", "proton pump inhibitor");
		// ADR Decision 368: "Is she on any blood thinners?" told a patient on heparin that none is recorded.
		terms.put("blood thinner", "blood thinner");
		terms.put("blood thinners", "blood thinner");
		terms.put("antithrombotic", "blood thinner");
		terms.put("antithrombotics", "blood thinner");
		// ADR Decision 379: "Can I give her a fluoroquinolone?" and "Is she on more than one steroid?" went to the model.
		terms.put("fluoroquinolone", "fluoroquinolone");
		terms.put("fluoroquinolones", "fluoroquinolone");
		terms.put("steroid", "steroid");
		terms.put("steroids", "steroid");
		terms.put("corticosteroid", "corticosteroid");
		terms.put("corticosteroids", "corticosteroid");
		// ADR Decision 385: "Can I give her a live vaccine?" went to the model. The data carries some live vaccines by name and
		// under no ATC code, so the class has no group: the answer asks for the vaccine by name, which is checked.
		terms.put("live vaccine", "live vaccine");
		terms.put("live vaccines", "live vaccine");
		// ADR Decision 407: "Can I give her a macrolide?", "… an opioid?", "… a beta blocker?" went to the model. Not "antibiotic",
		// which a question asking the module to choose one names (ADR Decision 293).
		terms.put("macrolide", "macrolide");
		terms.put("macrolides", "macrolide");
		terms.put("benzodiazepine", "benzodiazepine");
		terms.put("benzodiazepines", "benzodiazepine");
		terms.put("opioid", "opioid");
		terms.put("opioids", "opioid");
		terms.put("beta blocker", "beta blocker");
		terms.put("beta blockers", "beta blocker");
		terms.put("beta-blocker", "beta blocker");
		terms.put("beta-blockers", "beta blocker");
		terms.put("antifungal", "antifungal");
		terms.put("antifungals", "antifungal");
		TERMS = Collections.unmodifiableMap(terms);
	}

	private DrugClassNames() {
	}

	/** The code table, each term and the class it names, in the order written: what a reader of a question reads it by,
	 *  and what the three data guards that enforce admission criterion (2) read — one putting the term itself to the
	 *  dataset, one the class NAME each term reports (ADR Decision 848), and one the note the term makes the injector
	 *  render, the name as an answer may reproduce it. It is the code table alone: the groups file names classes too,
	 *  the one this module ships guarded by a test of its own (ADR Decision 848), an operator's own by no test here. */
	public static Map<String, String> terms() {
		return TERMS;
	}

	/**
	 * The curated group a recorded allergen's WHOLE name names, or {@code null} (ADR Decision 231): the group's own name,
	 * that name with or without a closing plural "s" ("Penicillin" for "Penicillins"), or a term of the code table above
	 * whose class is that name ("NSAIDs" for the group "NSAID"). The whole name and never a word inside it, so an allergen
	 * says nothing of a group unless it is that group — reading it as a question is read, for a term anywhere in it, would
	 * put "NSAID eye drops" in the NSAID group. A class the table names that no curated group carries has no members, so
	 * names none.
	 *
	 * @param allergen a recorded allergen, as the patient's context holds it; {@code null} names nothing
	 * @param groups the curated cross-reactivity groups; {@code null} names nothing
	 */
	public static CrossReactivityGroup groupNamedBy(String allergen, List<CrossReactivityGroup> groups) {
		// DrugReference.normalizeName: the one identity normalisation, which the context's tokens are already in.
		String name = DrugReference.normalizeName(allergen);
		if (name == null || groups == null) {
			return null;
		}
		String tableClass = DrugReference.normalizeName(TERMS.get(name));
		for (CrossReactivityGroup group : groups) {
			String groupName = group == null ? null : DrugReference.normalizeName(group.getName());
			if (groupName == null) {
				continue;
			}
			if (name.equals(groupName) || name.equals(groupName + "s")
					|| groupName.endsWith("s") && name.equals(groupName.substring(0, groupName.length() - 1))
					|| groupName.equals(tableClass)) {
				return group;
			}
		}
		return null;
	}

}
