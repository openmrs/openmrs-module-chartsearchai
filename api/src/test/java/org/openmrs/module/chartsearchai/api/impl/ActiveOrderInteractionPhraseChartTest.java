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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;

/**
 * chartsearchai's half of the rule the side's {@code ActiveOrderInteractionPhraseTest} holds over the side's code
 * (ADR Decision 853): {@link DrugSafetyValidator#ACTIVE_ORDER_INTERACTION_PHRASE} is spelled out once, in the side, and
 * chartsearchai's code reads it there, or reads {@link DrugSafetyValidator#ACTIVE_ORDER_NOUN}, the side's noun derived
 * from it, which is what {@code ActiveOrderCitationFidelityCheck} recognises the claim in an answer by (issue #377). A
 * copy of either in chartsearchai's code would let the recogniser and the side's renderer come apart with the whole suite
 * green.
 *
 * <p>It reads SOURCE, because javac copies a public constant's value into each class that reads it: the class files of
 * the phrase's legitimate readers hold the literal too. The noun, computed from the phrase, is no constant, and is read
 * in source alike. It reads chartsearchai's main sources in api, the side's folder aside,
 * and in omod. It reads code lines only, as the side's half does, so a word in a javadoc or a comment is no copy. A
 * copy is a string literal that is the phrase or the noun whole: the noun inside a longer literal, as the injector's
 * {@code " in active order"}, is beyond it, as is a second spelling that differs from these.
 */
public class ActiveOrderInteractionPhraseChartTest {

	@Test
	public void chartsearchaisCodeSpellsTheRenderedPhraseOutNowhere() throws IOException {
		assertSpelledOutNowhere(DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE,
			"DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE", "InteractionClaimPairFidelityCheck.java");
	}

	@Test
	public void chartsearchaisCodeSpellsTheNounOutNowhere() throws IOException {
		assertSpelledOutNowhere(DrugSafetyValidator.ACTIVE_ORDER_NOUN, "DrugSafetyValidator.ACTIVE_ORDER_NOUN",
			"ActiveOrderCitationFidelityCheck.java");
	}

	/**
	 * Asserts no code line of chartsearchai's main sources holds {@code value} as a string literal, over a walk that
	 * must read omod too and find {@code knownReader} naming {@code constant}, or it is reading the wrong tree.
	 */
	private static void assertSpelledOutNowhere(String value, String constant, String knownReader) throws IOException {
		String literal = "\"" + value + "\"";
		Path main = ModuleSourceRoot.apiRoot().resolve("src/main/java");
		Path side = main.resolve("org/openmrs/module/chartsearchai/reference");
		List<Path> sources = new ArrayList<Path>();
		for (Path root : new Path[] { main, ModuleSourceRoot.omodRoot().resolve("src/main/java") }) {
			try (Stream<Path> files = Files.walk(root)) {
				sources.addAll(files.filter(f -> f.toString().endsWith(".java")).filter(f -> !f.getParent().equals(side))
						.collect(Collectors.toList()));
			}
		}
		List<String> copies = new ArrayList<String>();
		List<String> readers = new ArrayList<String>();
		for (Path file : sources) {
			int line = 0;
			for (String text : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				line++;
				String trimmed = text.trim();
				if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
					continue;
				}
				if (text.contains(literal)) {
					copies.add(file.getFileName() + ":" + line);
				}
				if (text.contains(constant)) {
					readers.add(file.getFileName().toString());
				}
			}
		}
		assertTrue(sources.size() > 50, "only " + sources.size() + " of chartsearchai's source files were read; a scan"
				+ " that reads nothing finds no copy");
		assertTrue(readers.contains(knownReader), "the scan must find " + knownReader + " reading " + constant
				+ ", or it is reading the wrong tree; found " + readers);
		assertTrue(sources.stream().anyMatch(f -> f.getFileName().toString().equals("ChartSearchAiRestController.java")),
			"the scan must read omod's sources too, or an omod copy goes unseen");
		assertEquals(new ArrayList<String>(), copies, "chartsearchai's code must read the side's " + constant + " and spell"
				+ " it out nowhere, or its recogniser and the side's renderer can come apart with the whole suite green");
	}
}
