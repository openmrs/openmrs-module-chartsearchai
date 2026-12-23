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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@link DrugSafetyValidator#openingDrug}: the drug a text opens on where a caller's pattern follows its name, and
 * {@link DrugSafetyValidator#isTheSubstanceOfOneOf}, whether that drug is the substance of given rows, over the
 * knowledge base the module ships (ADR Decision 854). Its one production caller is outside the side, so these call it
 * directly with texts of their own: the side has no answer of its own to read. They hold what that caller's pipeline
 * cannot, the pattern's bounds, and pin the side's API in the side's own build, which runs none of that caller's tests.
 */
public class OpeningDrugTest {

	/** A caller's pattern, written, as the method asks, for the text in {@link DrugReference#foldedLower} form. */
	private static final Pattern CAN_BE_GIVEN = Pattern.compile(" can be given");

	private static DrugReferenceService references;

	private static DrugSafetyValidator validator;

	@BeforeAll
	public static void shippedKnowledgeBase() {
		references = DrugReferenceTestSupport.shippedServiceWithGroups();
		validator = DrugReferenceTestSupport.validator(references);
	}

	/** The ids of the shipped rows named {@code name}, which the shipped data must carry. */
	private static List<String> rowsNamed(String name) {
		List<String> ids = new ArrayList<String>();
		for (DrugReference row : references.getAll()) {
			if (name.equals(row.getName())) {
				ids.add(row.getId());
			}
		}
		assertFalse(ids.isEmpty(), "precondition: the shipped knowledge base carries a row named " + name);
		return ids;
	}

	/**
	 * "Diovan" names Valsartan and "Diovan HCT" Valsartan and Hydrochlorothiazide, both starting where the text does:
	 * the drug is the longer name's, and the pattern is matched where the longer name ends.
	 */
	@Test
	public void theDrugIsTheLongestNameTheTextOpensOn() {
		DrugSafetyValidator.OpeningDrug drug = validator.openingDrug(
			"Diovan HCT can be given, with one caution: check her potassium.", CAN_BE_GIVEN);

		assertNotNull(drug, "the pattern follows the longer name, which the text opens on");
		assertTrue(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Hydrochlorothiazide")),
			"Hydrochlorothiazide is named only by the longer name");
		assertTrue(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Valsartan")));
	}

	/**
	 * "Claritin" names Loratadine and "Claritin Eye" Ketotifen: the drug is the substances of the name that ends where
	 * the longest does, and a substance named only by the shorter name is not among them.
	 */
	@Test
	public void aSubstanceNamedOnlyByAShorterNameIsNotTheDrug() {
		DrugSafetyValidator.OpeningDrug drug = validator.openingDrug(
			"Claritin Eye can be given, with one caution: check her eyes.", CAN_BE_GIVEN);

		assertNotNull(drug);
		assertTrue(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Ketotifen")));
		assertFalse(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Loratadine")),
			"Loratadine is named by \"Claritin\" alone, which ends before the longest name does");
	}

	@Test
	public void aWordBeforeTheNameGivesNoDrug() {
		assertNull(validator.openingDrug("Yes, amlodipine can be given, with one caution: check her blood pressure.",
			CAN_BE_GIVEN));
	}

	@Test
	public void whatIsNotAWordBeforeTheNameIsSkipped() {
		DrugSafetyValidator.OpeningDrug drug = validator.openingDrug(
			"— Amlodipine can be given, with one caution: check her blood pressure.", CAN_BE_GIVEN);

		assertNotNull(drug);
		assertTrue(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Amlodipine")));
	}

	@Test
	public void thePatternIsMatchedOverTheFoldedText() {
		assertNotNull(validator.openingDrug("AMLODIPINE CAN BE GIVEN, WITH ONE CAUTION: CHECK HER BLOOD PRESSURE.",
			CAN_BE_GIVEN));
	}

	@Test
	public void aPatternMatchingNowhereGivesNoDrug() {
		assertNull(validator.openingDrug("Amlodipine is an option for her; check her blood pressure.", CAN_BE_GIVEN));
	}

	/** The pattern follows a later name, not the one the text opens on. */
	@Test
	public void aPatternMatchingElsewhereThanWhereTheNameEndsGivesNoDrug() {
		assertNull(validator.openingDrug("Amlodipine is fine; lisinopril can be given, with one caution.",
			CAN_BE_GIVEN));
	}

	/** The pattern sees the text around where the name ends, as a search of the whole text would. */
	@Test
	public void thePatternSeesTheNameBeforeIt() {
		assertNotNull(validator.openingDrug("Amlodipine can be given, with one caution.",
			Pattern.compile("(?<=amlodipine) can be given")));
		assertNotNull(validator.openingDrug("Amlodipine can be given, with one caution.",
			Pattern.compile("\\b can be given")), "a boundary where the name ends is seen as one");
	}

	/**
	 * And an anchor at the start matches at the text's start alone: this pattern matches the whole text from its start,
	 * and would match where the name ends only if that were read as a start.
	 */
	@Test
	public void aPatternAnchoredAtTheStartDoesNotMatchWhereTheNameEnds() {
		assertNull(validator.openingDrug("Amlodipine can be given, with one caution.",
			Pattern.compile("^(?:amlodipine)?\\s*can be given")));
	}

	/**
	 * A text the pattern matches nowhere is answered before the knowledge base is read, so it costs a search of the text
	 * rather than a scan of the knowledge base against it (ADR Decision 854). Timed against the same text opening on a
	 * lead the pattern follows, which is scanned, so the bound is a ratio of two runs on one machine and not a time.
	 */
	@Test
	public void aTextThePatternMatchesNowhereIsAnsweredBeforeTheKnowledgeBaseIsRead() {
		StringBuilder prose = new StringBuilder();
		while (prose.length() < 5000) {
			prose.append("Amlodipine is an option for her; check her blood pressure and her ankles. ");
		}
		String nowhere = prose.toString();
		String scanned = "Amlodipine can be given, with one caution. " + nowhere;
		assertNull(validator.openingDrug(nowhere, CAN_BE_GIVEN), "precondition: the pattern matches nowhere");
		assertNotNull(validator.openingDrug(scanned, CAN_BE_GIVEN), "precondition: the pattern follows the lead");

		long answered = medianNanos(nowhere);
		long read = medianNanos(scanned);

		assertTrue(answered * 10 < read, "a text the pattern matches nowhere took " + answered + " ns, against " + read
				+ " ns for the same text scanned: it was not answered before the knowledge base was read");
	}

	private static long medianNanos(String text) {
		for (int warm = 0; warm < 5; warm++) {
			validator.openingDrug(text, CAN_BE_GIVEN);
		}
		long[] runs = new long[9];
		for (int i = 0; i < runs.length; i++) {
			long start = System.nanoTime();
			validator.openingDrug(text, CAN_BE_GIVEN);
			runs[i] = System.nanoTime() - start;
		}
		java.util.Arrays.sort(runs);
		return runs[runs.length / 2];
	}

	/** A null pattern is a caller's mistake, refused, and never read as a text opening on no drug. */
	@Test
	public void aNullPatternIsRefused() {
		org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
			() -> validator.openingDrug("Amlodipine can be given, with one caution.", null));
	}

	@Test
	public void aBlankTextGivesNoDrug() {
		assertNull(validator.openingDrug(null, CAN_BE_GIVEN));
		assertNull(validator.openingDrug("", CAN_BE_GIVEN));
		assertNull(validator.openingDrug("   ", CAN_BE_GIVEN));
	}

	@Test
	public void noDatasetGivesNoDrug() {
		assertNull(DrugReferenceTestSupport.validator(null).openingDrug("Amlodipine can be given, with one caution.",
			CAN_BE_GIVEN));
	}

	@Test
	public void theDrugIsNotTheSubstanceOfAnotherSubstancesRowsNorOfNone() {
		DrugSafetyValidator.OpeningDrug drug = validator.openingDrug("Amlodipine can be given, with one caution.",
			CAN_BE_GIVEN);

		assertNotNull(drug, "precondition");
		assertFalse(validator.isTheSubstanceOfOneOf(drug, rowsNamed("Valsartan")));
		assertFalse(validator.isTheSubstanceOfOneOf(drug, Collections.<String> emptyList()));
		assertFalse(validator.isTheSubstanceOfOneOf(drug, null));
		assertFalse(validator.isTheSubstanceOfOneOf(null, rowsNamed("Amlodipine")));
	}
}
