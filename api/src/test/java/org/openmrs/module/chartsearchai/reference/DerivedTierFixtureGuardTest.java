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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link DerivedTierFixtureGuard}'s own ends (ADR Decision 855), which no real class reaches today, since none that turns
 * the tier on loads a fixture: a held class loading a fixture it may not fails the rule, naming itself, and one
 * loading nothing passes it; a required class the scan does not find fails it; and the guard reads folders alone. The
 * planted classes turn the tier on by extending the guard's own {@code DerivedTierFixtureProbeTierOn}, so this class's
 * own text, which the side's half holds, names no property.
 */
public class DerivedTierFixtureGuardTest {

	/** The probes' own fixture without the derived table, never listed, so refused on both counts. */
	private static final String REFUSED = DerivedTierFixtureProbeLoads.WITHOUT_THE_TABLE;

	@Test
	public void aHeldClassLoadingAFixtureOffTheListFailsTheRule(@TempDir Path folder) throws IOException {
		plant(folder, "\tString fixture = \"" + REFUSED + "\";\n");
		AssertionError refusal = assertThrows(AssertionError.class, () -> guardOver(folder).assertTheRuleHolds(
			source -> source.startsWith(folder), getClass().getSimpleName(), Collections.singleton("PlantedTierTest")));
		assertTrue(refusal.getMessage().contains("PlantedTierTest=[" + REFUSED + "]"),
			"the refusal must name the class and what it loads: " + refusal.getMessage());
	}

	@Test
	public void aHeldClassLoadingNoFixturePassesTheRule(@TempDir Path folder) throws IOException {
		plant(folder, "");
		assertEquals(Collections.singleton("PlantedTierTest"), guardOver(folder).assertTheRuleHolds(
			source -> source.startsWith(folder), getClass().getSimpleName(), Collections.singleton("PlantedTierTest")));
	}

	@Test
	public void aRequiredClassTheScanDoesNotFindFailsIt(@TempDir Path folder) throws IOException {
		plant(folder, "");
		AssertionError missing = assertThrows(AssertionError.class,
			() -> guardOver(folder).assertTheRuleHolds(source -> source.startsWith(folder), getClass().getSimpleName(),
				Arrays.asList("PlantedTierTest", "AbsentTierTest")));
		assertTrue(missing.getMessage().contains("AbsentTierTest"),
			"the failure must name the class not found: " + missing.getMessage());
	}

	/**
	 * The guard finds a fixture by its name and never lists a folder, so it finds only a fixture whose own name it can
	 * read off a literal, at the top of the folder: each fixture beneath the side's own folder, at any depth, is asked of
	 * it by its path there (ADR Decisions 855, 856), so one below the top, which the guard cannot find, fails here.
	 */
	@Test
	public void everyFixtureOfTheSidesIsFoundByItsOwnName() throws IOException {
		Path folder = DrugSafetyFiles.testResources().resolve(DerivedTierFixtureGuard.FIXTURE_DIR);
		Set<String> fixtures = new TreeSet<String>();
		try (Stream<Path> walk = Files.walk(folder, FileVisitOption.FOLLOW_LINKS)) {
			walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
					.forEach(p -> fixtures.add(folder.relativize(p).toString().replace('\\', '/')));
		}
		assertTrue(fixtures.size() > 100, "expected the side's test fixtures, and found only " + fixtures);
		DerivedTierFixtureGuard guard = new DerivedTierFixtureGuard(Collections.singletonList(DrugSafetyFiles.testSources()),
			Collections.singletonList(DrugSafetyFiles.testClasses()));
		Set<String> unfound = new TreeSet<String>();
		for (String fixture : fixtures) {
			if (!Collections.singleton(fixture).equals(
				guard.fixturesNamedBy("class Probe { String f = \"" + fixture + "\"; }"))) {
				unfound.add(fixture);
			}
		}
		assertEquals(Collections.<String> emptySet(), unfound, "the guard cannot find these fixtures by their names, "
				+ "so a test loading one would escape it: name a fixture as a run of letters, digits, _ and - before .json, "
				+ "at the top of the folder");
	}

	@Test
	public void aSourceRootThatIsNoFolderIsRefused() {
		Path file = DrugSafetyFiles.testSources().resolve("DerivedTierFixtureGuardTest.java");
		assertTrue(Files.isRegularFile(file), "the guard must be handed a file that exists: " + file);
		assertThrows(IllegalArgumentException.class, () -> new DerivedTierFixtureGuard(Collections.singletonList(file),
			Collections.singletonList(DrugSafetyFiles.testClasses())));
	}

	@Test
	public void aClassRootThatIsNoFolderIsRefused() {
		Path file = DrugSafetyFiles.testSources().resolve("DerivedTierFixtureGuardTest.java");
		assertTrue(Files.isRegularFile(file), "the guard must be handed a file that exists: " + file);
		assertThrows(IllegalArgumentException.class, () -> new DerivedTierFixtureGuard(
			Collections.singletonList(DrugSafetyFiles.testSources()), Collections.singletonList(file)));
	}

	/** Writes {@code PlantedTierTest}, which turns the tier on through the class it extends, with {@code body}. */
	private static void plant(Path folder, String body) throws IOException {
		Files.write(folder.resolve("PlantedTierTest.java"),
			("class PlantedTierTest extends DerivedTierFixtureProbeTierOn {\n" + body + "}\n").getBytes(StandardCharsets.UTF_8));
	}

	/** @return a guard over the side's test sources, which the probes need, and {@code folder} */
	private static DerivedTierFixtureGuard guardOver(Path folder) throws IOException {
		return new DerivedTierFixtureGuard(Arrays.asList(DrugSafetyFiles.testSources(), folder),
			Collections.singletonList(DrugSafetyFiles.testClasses()));
	}
}
