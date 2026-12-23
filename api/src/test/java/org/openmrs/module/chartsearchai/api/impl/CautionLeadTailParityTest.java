/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;

/**
 * The caution-lead tail {@link CautionLeadOverWithholdingCheck#CAUTION_LEAD_TAIL} reads an answer's lead by is the
 * one {@code eval/drift-metric/score_probe_safety.py} scores it by — issue
 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>, ADR Decisions 119 and 854.
 * Two copies of one anchor drift silently: an edit to either would make the {@code cautionLedOverWithholding}
 * key and the eval's {@code caution_led} class read different leads with every other test green. So the
 * Python tail's raw-string pieces are read out of the script and compared, as text, with the Java pattern, each
 * character outside ASCII in one spelling, as both engines read it alike whether bare, behind a backslash or written as
 * its code. The text includes the drug-safety side's sentence terminators as the tail escapes them, so a member that
 * side adds fails this until the scorer follows. Every line of the scorer's tail must be such a piece or a comment.
 *
 * <p>The scorer compiles its tail with {@code re.I} alone, over the answer as written, and Java its tail with no flag,
 * over the answer folded to lower case; a flag added on either side fails this, as far as it reads them: Java's
 * pattern flags, and the scorer's one compile call. An inline flag inside the scorer's anchor, or a second compile
 * elsewhere, is beyond it. The scorer's tail must close on a line of its own and be assigned once, so nothing after
 * the text this reads changes it; a terminator the scorer could spell only by an ASCII escape, a line feed say, fails
 * this however the scorer spells it. And it holds the two to one TEXT: where the engines' Unicode rules differ (Python's
 * {@code re.I} folding a dotless i or a long s, a JDK's {@code \b} around some scripts) they can still read a lead
 * differently, which no comparison of text sees.
 */
public class CautionLeadTailParityTest {

	private static final Pattern PYTHON_TAIL = Pattern.compile("(?s)\\nCAUTION_LEAD_TAIL = \\((.*?)\\n\\)\\n");

	private static final Pattern RAW_PIECE = Pattern.compile("(?m)^\\s*r\"(.*)\"\\s*$");

	@Test
	public void theJavaTailIsThePythonScorersTail() throws IOException {
		String script = new String(Files.readAllBytes(
				ModuleSourceRoot.repoRoot().resolve("eval/drift-metric/score_probe_safety.py")), StandardCharsets.UTF_8);
		Matcher tail = PYTHON_TAIL.matcher(script);
		assertTrue(tail.find(), "score_probe_safety.py no longer declares CAUTION_LEAD_TAIL as this case reads it, its"
				+ " closing parenthesis alone on its line");
		assertEquals(1, script.split("(?m)^\\s*CAUTION_LEAD_TAIL\\s*[+|]?=(?!=)", -1).length - 1,
				"the scorer assigns CAUTION_LEAD_TAIL once, the assignment this case reads");
		StringBuilder python = new StringBuilder();
		for (String line : tail.group(1).split("\n")) {
			if (line.trim().isEmpty() || line.trim().startsWith("#")) {
				continue;
			}
			Matcher piece = RAW_PIECE.matcher(line);
			assertTrue(piece.matches(), "a line of CAUTION_LEAD_TAIL this case cannot read as one raw-string piece, so it"
					+ " would compare the scorer's tail without it: " + line);
			python.append(piece.group(1));
		}
		assertTrue(python.length() > 0, "no raw-string piece was read out of CAUTION_LEAD_TAIL");
		assertEquals(0, CautionLeadOverWithholdingCheck.CAUTION_LEAD_TAIL.flags(),
				"the Java tail is compiled with no flags: a flag changes what its text matches, and the text is all"
						+ " this case compares");
		assertEquals(1, script.split("\\+ CAUTION_LEAD_TAIL, re\\.(?:I|IGNORECASE)\\)", -1).length - 1,
				"the scorer compiles its tail once, with re.I alone (or re.IGNORECASE), which is what its text is matched"
						+ " under: this reads that one call as its source spells it");
		assertEquals(inOneSpelling(python.toString()),
			inOneSpelling(CautionLeadOverWithholdingCheck.CAUTION_LEAD_TAIL.pattern()),
			"the scorer's tail and the Java tail, each character outside ASCII in one spelling");
	}

	/**
	 * The tail's opening lookbehind refuses a start after exactly the characters its first class skips (ADR Decision
	 * 854): a narrower lookbehind lets a search retry inside a run of the rest, so that run costs its length squared
	 * again, and no case of a lead shows it, since a name never ends in one of them. Read off the pattern's text, as the
	 * case above reads the scorer's, because the two must narrow together to pass it.
	 */
	@Test
	public void theLookbehindRefusesAStartAfterExactlyWhatTheTailSkips() {
		Matcher head = Pattern.compile("^\\(\\?<!\\[([^\\]]+)\\]\\)\\[([^\\]]+)\\]\\*")
				.matcher(CautionLeadOverWithholdingCheck.CAUTION_LEAD_TAIL.pattern());
		assertTrue(head.find(), "the tail no longer opens with a lookbehind and the class it skips, as this case reads it: "
				+ CautionLeadOverWithholdingCheck.CAUTION_LEAD_TAIL.pattern());
		assertEquals(head.group(2), head.group(1), "the lookbehind refuses a start after what the tail skips, all of it");
	}

	/**
	 * {@code pattern} with each character outside ASCII spelled as its code after a backslash and a {@code u}, four hex
	 * digits in lower case (after an upper-case {@code U}, eight, for one outside the Basic Multilingual Plane): whether
	 * the text holds it bare, behind a backslash, or already as its code, which both engines read as the character
	 * (Python alone reads the eight-digit form, which the Java tail never holds). A code for an ASCII character is kept as
	 * written: there the escape and the bare character differ, a literal against an operator. Each backslash is read with
	 * the character after it, so an escaped backslash stays one.
	 */
	private static String inOneSpelling(String pattern) {
		StringBuilder spelled = new StringBuilder();
		int[] points = pattern.codePoints().toArray();
		for (int i = 0; i < points.length; i++) {
			int point = points[i];
			if (point != '\\' || i + 1 == points.length) {
				spellOne(spelled, point);
				continue;
			}
			int escaped = points[++i];
			int digits = escaped == 'u' ? 4 : escaped == 'U' ? 8 : 0;
			if (digits > 0 && i + digits < points.length) {
				String hex = new String(points, i + 1, digits);
				if (hex.matches("[0-9a-fA-F]+") && Integer.parseInt(hex, 16) > 0x7f) {
					spellOne(spelled, Integer.parseInt(hex, 16));
					i += digits;
					continue;
				}
			}
			if (escaped > 0x7f) {
				spellOne(spelled, escaped);
			}
			else {
				spelled.append('\\').appendCodePoint(escaped);
			}
		}
		return spelled.toString();
	}

	private static void spellOne(StringBuilder spelled, int point) {
		if (point > 0xffff) {
			spelled.append(String.format("\\U%08x", point));
		}
		else if (point > 0x7f) {
			spelled.append(String.format("\\u%04x", point));
		}
		else {
			spelled.appendCodePoint(point);
		}
	}
}
