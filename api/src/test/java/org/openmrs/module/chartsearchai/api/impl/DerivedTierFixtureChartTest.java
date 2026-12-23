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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.openmrs.module.chartsearchai.reference.DerivedTierFixtureGuard;

/**
 * chartsearchai's tests are held to {@link DerivedTierFixtureGuard}'s rule (issue #505; ADR Decision 855): a test of
 * chartsearchai's that turns the derived tier on loads only listed slices that carry the derived table. It hands the
 * guard api's and omod's test sources and compiled test classes, the side's folder of api's included, since
 * chartsearchai's tests load fixtures mostly through the side's test helpers, and holds every class outside that
 * folder; the side's tests are held by the side's own half. omod's compiled classes are those of omod's last build,
 * since a reactor build runs api's tests before it compiles omod's: a clean build, as CI's, reads none of them.
 */
public class DerivedTierFixtureChartTest {

	/** The side's folder of api's test sources, which the side's half holds and this one reads. */
	private static final String SIDE_TEST_SOURCES = "src/test/java/org/openmrs/module/chartsearchai/reference";

	private static DerivedTierFixtureGuard guard;

	@BeforeAll
	public static void readTheTestSources() throws IOException {
		Path api = ModuleSourceRoot.apiRoot();
		Path omod = ModuleSourceRoot.omodRoot();
		guard = new DerivedTierFixtureGuard(Arrays.asList(api.resolve("src/test/java"), omod.resolve("src/test/java")),
				Arrays.asList(api.resolve("target/test-classes"), omod.resolve("target/test-classes")));
	}

	/**
	 * Requires each class of chartsearchai's that turned the tier on when this was written (ADR Decision 855), so a
	 * partition narrowed past one fails. {@code ConditionMediatedFindingChartTest} turns it on only by extending the
	 * side's {@code ConditionMediatedFindingTestSupport}, so the side's sources were read; omod's
	 * {@code GlobalPropertyDefaultsTest} reads the property's shipped default, so omod's sources were read.
	 */
	@Test
	public void aTestOfChartSearchAisThatTurnsTheDerivedTierOnLoadsOnlyListedSlicesThatCarryTheDerivedTable()
			throws IOException {
		Path side = ModuleSourceRoot.apiRoot().resolve(SIDE_TEST_SOURCES);
		Set<String> tierTurning = guard.assertTheRuleHolds(source -> !source.startsWith(side), getClass().getSimpleName(),
			Arrays.asList("ConditionMediatedComposedAnswerTest", "ConditionMediatedFindingChartTest",
				"ConditionMediatedFindingPartnerCompletionContextTest", "GlobalPropertyDefaultsTest",
				"UnfoundedFindingSeverityDerivedTierContextTest"));
		assertFalse(tierTurning.contains("ConditionMediatedFindingTest"),
			"the side's tests are the side's half's to hold, and this half holds chartsearchai's: " + tierTurning);
	}

	@Test
	public void aFixtureAConstantOfChartSearchAisNamesIsFound() {
		assertEquals(Collections.singleton("drug-reference-borrowed-alias-corroboration.json"),
			guard.fixturesNamedBy("class Probe { String f = InjectedContraindicationCorroborationTest.BORROWED_ALIAS; }"),
			"a compiled constant of chartsearchai's must resolve to the fixture it names, or this half reads none of "
					+ "chartsearchai's compiled constants; where that constant was renamed, rename it here");
	}

	/**
	 * The guard finds a fixture by its name and never lists a folder, so it finds only a fixture whose own name it can
	 * read off a literal. This half may read chartsearchai's resources, so it lists the folder and asks each fixture's
	 * name of the guard (ADR Decision 855).
	 */
	@Test
	public void everyFixtureInTheFolderIsFoundByItsOwnName() throws IOException {
		Set<String> fixtures = new TreeSet<String>();
		try (DirectoryStream<Path> folder = Files.newDirectoryStream(
			ModuleSourceRoot.apiRoot().resolve("src/test/resources/" + DerivedTierFixtureGuard.FIXTURE_DIR), "*.json")) {
			for (Path fixture : folder) {
				fixtures.add(fixture.getFileName().toString());
			}
		}
		assertTrue(fixtures.size() > 100, "expected the test fixtures, and found only " + fixtures);
		Set<String> unfound = new TreeSet<String>();
		for (String fixture : fixtures) {
			if (!Collections.singleton(fixture).equals(
				guard.fixturesNamedBy("class Probe { String f = \"" + fixture + "\"; }"))) {
				unfound.add(fixture);
			}
		}
		assertEquals(Collections.<String> emptySet(), unfound, "the guard cannot find these fixtures by their names, "
				+ "so a test loading one would escape it: name a fixture as a run of letters, digits, _ and - before .json");
	}
}
