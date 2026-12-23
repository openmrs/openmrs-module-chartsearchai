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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * A test that turns the derived tier on reads condition-mediated chains only from fixtures that are held to the shipped
 * ones (issue #505): it loads only listed slices, {@link SlicedReferenceRowProvenanceTest#SLICES}, that carry
 * {@value SlicedReferenceRowProvenanceTest#DERIVED}. A slice that does not carry that table loads with no chain where
 * the shipped dataset would attach some — driving {@code DdiDrugReferenceSource.parse} over each listed slice with and
 * without the shipped rows falling inside it spliced in, five of the list as it stood on 2026-09-24 gain chains — so a
 * derived-on case over one of them measures a tier the slice has silently emptied. A listed slice that carries the
 * table is compared row for row by
 * {@link SlicedReferenceRowProvenanceTest#everySliceOnTheListIsFieldForFieldTheShippedDatasets}, which is why the rule
 * is "listed AND carrying it" rather than "carrying it".
 *
 * <p><b>One question, which each module asks over its own tests</b> (ADR Decision 855). This holds all of it — which
 * fixtures a test reaches, whether it turns the tier on, and which of what it loads is refused — and
 * {@link #assertTheRuleHolds} asks it of the classes a caller holds, over the test sources and compiled test classes
 * the caller hands it. The side's tests are held over the side's own folders by
 * {@link SlicedReferenceRowProvenanceTest#aTestThatTurnsTheDerivedTierOnLoadsOnlyListedSlicesThatCarryTheDerivedTable};
 * a module whose tests reach fixtures through the side's test helpers hands it the side's test sources and classes
 * too, and holds its own.
 *
 * <p>Structural, because what it pins is a pairing of two things a test does — sets a global property and loads a
 * fixture. A test source "turns the tier on" when it names the property's constant or its value, a mention in a
 * comment included, so this fails closed, or a test class's compile-time {@code String} constant holding that value —
 * or when a test class its {@code extends} or {@code implements} clause names does, transitively, since a subclass runs
 * the {@code @BeforeEach} it inherits; a nested supertype counts as its outer class, qualified or imported by a
 * single-type import. The fixtures it counts as loaded are those {@code FixtureReach} finds its text naming: a string
 * literal a fixture file name occurs in on a name boundary, beside other text or not ({@code FixtureReach.fixturesIn}),
 * a test class's compile-time {@code String} constant, or a test class's method whose body reaches one, transitively —
 * and those of any test class its {@code extends} or {@code implements} clause names. Among what it cannot see: a
 * field that is not a compile-time {@code String} constant (of another type, not final, or set by a method call), a
 * fixture name assembled from pieces anywhere but in such a constant's initialiser (at runtime or by the compiler), the
 * property's key returned by a method or assembled from pieces, a method a string names (as {@code @MethodSource}
 * does), an enum constant's arguments, a nested supertype imported on demand, a member inherited from a class the file
 * never names, a method called on an object whose class the file never names, a walk over the fixture directory, the
 * property set by an XML dataset,
 * the property set by a supertype outside the sources it is handed, a test class's constants beyond what its module's
 * last build compiled (in a reactor build, those of a module built after the one running this), and the callers of a
 * helper that sets the property on their behalf — it is the helper's own class that is flagged, with the fixtures that
 * class names.
 *
 * <p><b>This class's own file is not read.</b> It is the rule's machinery, naming fixtures no test loads through it:
 * it is not held, and a test naming it, as for {@link #FIXTURE_DIR}, is not taken to load what its probes name.
 *
 * <p><b>A fixture is found by its name</b>, never by listing a folder: a name a literal or a compiled constant spells
 * is asked of the class loader under {@link #FIXTURE_DIR}, so this reads no fixture the tests it is handed do not name;
 * the class loader resolves a name in a test jar as in a folder. A name the class loader resolves nowhere is not a
 * fixture, so a fixture moved out of that folder goes unseen (ADR Decision 855). On a case-insensitive file system a
 * name differing from a fixture's in case alone resolves, an over-match. A fixture deleted or renamed in the sources
 * resolves until a clean build, since the class loader reads the compiled resources: it over-reports for a held test,
 * and keeps a probe or a listed slice naming it passing until then.
 */
public final class DerivedTierFixtureGuard {

	/** The classpath directory the test fixtures live in, and the prefix every listed slice carries. */
	public static final String FIXTURE_DIR = "chartsearchai-test/";

	/** The probes' own fixture carrying the derived table, which their list never holds. */
	private static final String WITH_THE_TABLE = DerivedTierFixtureProbeLoads.WITH_THE_TABLE;

	/** The probes' own fixture without the derived table, the one their list holds. */
	private static final String WITHOUT_THE_TABLE = DerivedTierFixtureProbeLoads.WITHOUT_THE_TABLE;

	/**
	 * The names {@code DrugSafetySettings} gives the derived-findings property's key, read off the class, so a test naming
	 * one turns the tier on under whatever name it has.
	 */
	private static final Set<String> KEY_NAMES = keyNames();

	/** Where the probe classes sit: a relative path, apart from the module's folders the sources are read from. */
	private static final Path PROBES = Paths.get("derived-tier-guard-probes");

	/** A probe that turns the tier on and loads the probes' fixture carrying the table, off their list. */
	private static final String PROBE_UNLISTED = "ProbeUnlistedSliceWithTheTable";

	/** A probe that turns the tier on and loads the probes' fixture without the table, the one on their list. */
	private static final String PROBE_TABLELESS = "ProbeListedSliceWithoutTheTable";

	/** A probe that loads the fixture carrying the table without turning the tier on. */
	private static final String PROBE_TIER_OFF = "ProbeTierLeftOff";

	/** A probe that turns the tier on and loads fixtures through a helper's method and a folded constant. */
	private static final String PROBE_HELPER = "ProbeLoadsThroughAHelper";

	/** A probe that turns the tier on and loads a fixture only through the probe it extends. */
	private static final String PROBE_INHERITS_A_FIXTURE = "ProbeInheritsAFixture";

	/** A probe that loads a fixture and turns the tier on only through the probe it extends. */
	private static final String PROBE_INHERITS_THE_TIER = "ProbeInheritsTheTier";

	/** A probe with nothing of its own, which turns the tier on through its supertype's supertype alone. */
	private static final String PROBE_TWO_LEVELS_DOWN = "ProbeTwoLevelsDown";

	/** A probe that turns the tier on and names this guard's {@link #FIXTURE_DIR}, which loads nothing. */
	private static final String PROBE_NAMES_THE_GUARD = "ProbeNamesTheGuard";

	/** A probe naming the property's constant in a comment alone, which counts, so the scan fails closed. */
	private static final String PROBE_TIER_IN_A_COMMENT = "ProbeTierInAComment";

	/** source file → its text, every {@code .java} file beneath the source roots, in path order. */
	private final Map<Path, String> sources = new TreeMap<Path, String>();

	/** simple class name → its file's text; two classes sharing one are merged, which can only over-report. */
	private final Map<String, String> byClass = new HashMap<String, String>();

	private final FixtureReach reach;

	/**
	 * @param sourceRoots the test source folders to read, every {@code .java} file beneath each: those holding the
	 *            classes a caller holds, and those holding the helpers they reach fixtures through; one that is not
	 *            an existing folder, as a jar, is refused
	 * @param classRoots the folders of compiled test classes whose {@code String} constants are read; one that does not
	 *            exist is skipped, as a module the build has not compiled yet, and one that is not a folder, as a jar,
	 *            is refused, this reading folders alone
	 */
	public DerivedTierFixtureGuard(List<Path> sourceRoots, List<Path> classRoots) throws IOException {
		for (Path root : sourceRoots) {
			if (!Files.isDirectory(root)) {
				throw new IllegalArgumentException("a source root must be an existing folder of test sources: " + root);
			}
			try (Stream<Path> walk = Files.walk(root)) {
				for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
					if (simpleName(file).equals(DerivedTierFixtureGuard.class.getSimpleName())) {
						continue;
					}
					String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
					sources.put(file, text);
					byClass.merge(simpleName(file), text, (a, b) -> a + "\n" + b);
				}
			}
		}
		for (Map.Entry<Path, String> probe : probes().entrySet()) {
			byClass.merge(simpleName(probe.getKey()), probe.getValue(), (a, b) -> a + "\n" + b);
		}
		List<Path> compiled = new ArrayList<Path>();
		for (Path root : classRoots) {
			if (Files.isDirectory(root)) {
				compiled.add(root);
			} else if (Files.exists(root)) {
				throw new IllegalArgumentException("a class root must be a folder of compiled classes: " + root);
			}
		}
		reach = new FixtureReach(byClass, compiled);
	}

	/**
	 * Holds every class {@code held} takes to the rule, but {@code self}, whose text may name the property and fixtures
	 * it does not load. First what the scan must see for its answer to mean anything: the reach probes, and probe
	 * classes scanned by the loop the held classes are, which must be refused exactly what each loads against the rule;
	 * then that every class of {@code required} turns the tier on, so a scan over the wrong sources fails rather than
	 * passing over nothing.
	 *
	 * @param held which source files are the caller's to hold, by path
	 * @param self the caller's own class, whose text may name the property and fixtures it does not load, as the side's
	 *            half's names the slice list
	 * @param required classes, by simple name, the scan must find turning the tier on
	 * @return the classes {@code held} takes that turn the tier on
	 */
	public Set<String> assertTheRuleHolds(Predicate<Path> held, String self, Collection<String> required)
			throws IOException {
		assertItReachesWhatItMust();
		assertTheProbesAreRefusedWhatTheyLoad();
		Map<String, Set<String>> found = scan(sources, held, self, SlicedReferenceRowProvenanceTest.SLICES);

		Set<String> missing = new TreeSet<String>(required);
		missing.removeAll(found.keySet());
		assertEquals(Collections.<String> emptySet(), missing, "the scan must find each of these classes turning the "
				+ "tier on, or it passed over the sources it was handed: where one was renamed, moved or deleted, update "
				+ "the list this half hands the guard. It found " + found.keySet());
		Map<String, Set<String>> refused = new TreeMap<String, Set<String>>(found);
		refused.values().removeIf(Set::isEmpty);
		assertEquals(Collections.<String, Set<String>> emptyMap(), refused,
			"each of these test classes names " + DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS + " or its constant, a "
					+ "comment included, which this rule reads as turning the derived tier on, and loads a fixture that is "
					+ "not a listed slice carrying " + SlicedReferenceRowProvenanceTest.DERIVED + ". Where it turns the tier "
					+ "on, list the slice and give it a " + SlicedReferenceRowProvenanceTest.DERIVED + " table holding the "
					+ "shipped rows whose cause and rated drugs are both in it, in the shipped order, or an empty one where "
					+ "there are none, or load the shipped dataset; where it leaves the tier off, stop it naming the property");
		return found.keySet();
	}

	/** @return the fixtures {@code source} names, as the scan reads a held class's: by itself and through its reach */
	public Set<String> fixturesNamedBy(String source) {
		return reach.named(source);
	}

	/**
	 * The probes, scanned by the loop the held classes are, over a list of their own: first the probes' fixture without
	 * the table alone, then that and their fixture carrying it. Both fixtures are this guard's own, so no change to the
	 * slices, their list or any test but this guard's machinery touches the probes.
	 */
	private void assertTheProbesAreRefusedWhatTheyLoad() throws IOException {
		for (String fixture : Arrays.asList(WITH_THE_TABLE, WITHOUT_THE_TABLE)) {
			assertTrue(DerivedTierFixtureGuard.class.getClassLoader().getResource(FIXTURE_DIR + fixture) != null,
				"the probes' own fixture " + fixture + " is missing: it is this guard's, named by "
						+ "DerivedTierFixtureProbeLoads, so restore it there or name another");
		}
		assertTrue(carriesTheDerivedTable(FIXTURE_DIR + WITH_THE_TABLE) && !carriesTheDerivedTable(FIXTURE_DIR
				+ WITHOUT_THE_TABLE), "the probes' own fixtures must differ in the table alone: " + WITH_THE_TABLE
						+ " carrying " + SlicedReferenceRowProvenanceTest.DERIVED + ", " + WITHOUT_THE_TABLE + " not");
		Map<Path, String> probes = probes();
		assertEquals(refusals(Arrays.asList(WITH_THE_TABLE), Arrays.asList(WITHOUT_THE_TABLE),
			Arrays.asList(WITH_THE_TABLE, WITHOUT_THE_TABLE), Arrays.asList(WITH_THE_TABLE),
			Arrays.asList(WITHOUT_THE_TABLE, WITH_THE_TABLE)),
			scan(probes, source -> true, null, Collections.singletonList(FIXTURE_DIR + WITHOUT_THE_TABLE)),
			"the scan must refuse each probe turning the tier on, by itself or through the probes above it, what it "
					+ "loads off the list or without the table, by a literal, a helper's method or constant, or the probes "
					+ "above it, and hold nothing of a probe that leaves the tier off");
		assertEquals(refusals(Collections.<String> emptyList(), Arrays.asList(WITHOUT_THE_TABLE),
			Arrays.asList(WITHOUT_THE_TABLE), Collections.<String> emptyList(), Arrays.asList(WITHOUT_THE_TABLE)),
			scan(probes, source -> true, null,
				Arrays.asList(FIXTURE_DIR + WITHOUT_THE_TABLE, FIXTURE_DIR + WITH_THE_TABLE)),
			"the scan must refuse nothing a probe loads that is listed and carries the table, and still refuse what is "
					+ "listed without it, or it refuses everything or stopped reading the table");
	}

	/** @return the names of {@code DrugSafetySettings}' public constants holding the derived-findings property's key */
	private static Set<String> keyNames() {
		Set<String> out = new TreeSet<String>();
		for (java.lang.reflect.Field field : DrugSafetySettings.class.getFields()) {
			try {
				if (java.lang.reflect.Modifier.isStatic(field.getModifiers())
						&& DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS.equals(field.get(null))) {
					out.add(field.getName());
				}
			}
			catch (IllegalAccessException e) {
				throw new IllegalStateException(e);
			}
		}
		return out;
	}

	/**
	 * The scan: each class of {@code scanned} that {@code held} takes and turns the tier on, but {@code self}, answers
	 * the fixtures it loads that are refused — not on {@code slices}, or not carrying the table — merged
	 * under its simple name; one that loads none refused answers an empty set, and one that leaves the tier off no answer.
	 */
	private Map<String, Set<String>> scan(Map<Path, String> scanned, Predicate<Path> held, String self,
			List<String> slices) throws IOException {
		Map<String, Set<String>> out = new TreeMap<String, Set<String>>();
		for (Map.Entry<Path, String> source : scanned.entrySet()) {
			String name = simpleName(source.getKey());
			if (!held.test(source.getKey()) || name.equals(self) || !turnsTheDerivedTierOn(source.getValue())) {
				continue;
			}
			Set<String> refused = out.computeIfAbsent(name, k -> new TreeSet<String>());
			for (String fixture : reach.named(source.getValue())) {
				String slice = FIXTURE_DIR + fixture;
				if (!slices.contains(slice) || !carriesTheDerivedTable(slice)) {
					refused.add(fixture);
				}
			}
		}
		return out;
	}

	/**
	 * @return what each probe turning the tier on must be refused, given in this order: the one loading the fixture
	 *         carrying the table, the one loading the listed slice without it, the one loading through a helper, the
	 *         one inheriting a fixture and the one inheriting the tier, whose answer the probe extending it, two levels
	 *         below the tier, answers too; the probe naming this guard is refused nothing, the probe naming the property
	 *         in a comment what the first is, and the probe leaving the tier off answers nothing
	 */
	private static Map<String, Set<String>> refusals(List<String> withTheTable, List<String> listedWithout,
			List<String> helper, List<String> inheritsAFixture, List<String> inheritsTheTier) {
		Map<String, Set<String>> out = new TreeMap<String, Set<String>>();
		out.put(PROBE_UNLISTED, new TreeSet<String>(withTheTable));
		out.put(PROBE_TABLELESS, new TreeSet<String>(listedWithout));
		out.put(PROBE_HELPER, new TreeSet<String>(helper));
		out.put(PROBE_INHERITS_A_FIXTURE, new TreeSet<String>(inheritsAFixture));
		out.put(PROBE_INHERITS_THE_TIER, new TreeSet<String>(inheritsTheTier));
		out.put(PROBE_TWO_LEVELS_DOWN, new TreeSet<String>(inheritsTheTier));
		out.put(PROBE_NAMES_THE_GUARD, new TreeSet<String>());
		out.put(PROBE_TIER_IN_A_COMMENT, new TreeSet<String>(withTheTable));
		return out;
	}

	/**
	 * @return the probe classes, by path beneath {@link #PROBES}: test classes of their own, scanned beside the held
	 *         ones and read for the reach as theirs are, which turn the tier on and load a fixture each way the scan
	 *         must see
	 */
	private Map<Path, String> probes() {
		String tierOn = "\tString tier = \"" + DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS + "\";\n";
		Map<Path, String> out = new TreeMap<Path, String>();
		probe(out, PROBE_UNLISTED, "", tierOn + loads(WITH_THE_TABLE));
		probe(out, PROBE_TABLELESS, "", tierOn + loads(WITHOUT_THE_TABLE));
		probe(out, PROBE_TIER_OFF, "", loads(WITH_THE_TABLE));
		probe(out, PROBE_HELPER, "", tierOn + "\tvoid arrange() {\n\t\tDerivedTierFixtureProbeLoads.service();\n"
				+ "\t\tString folded = DerivedTierFixtureProbeLoads.FOLDED;\n\t}\n");
		probe(out, PROBE_INHERITS_A_FIXTURE, " extends " + PROBE_TIER_OFF, tierOn);
		probe(out, PROBE_INHERITS_THE_TIER, " extends " + PROBE_TABLELESS, loads(WITH_THE_TABLE));
		probe(out, PROBE_TWO_LEVELS_DOWN, " extends " + PROBE_INHERITS_THE_TIER, "");
		probe(out, PROBE_NAMES_THE_GUARD, "", tierOn + "\tString folder = DerivedTierFixtureGuard.FIXTURE_DIR;\n");
		probe(out, PROBE_TIER_IN_A_COMMENT, "",
			"\t// sets " + KEY_NAMES.iterator().next() + " on\n" + loads(WITH_THE_TABLE));
		return out;
	}

	private static void probe(Map<Path, String> probes, String name, String supertype, String body) {
		probes.put(PROBES.resolve(name + ".java"), "class " + name + supertype + " {\n" + body + "}\n");
	}

	private static String loads(String fixture) {
		return "\tString fixture = \"" + fixture + "\";\n";
	}

	/**
	 * The reach's own probes: each way a test reaches a fixture or turns the tier on that the scan must see, and not, over
	 * {@code DerivedTierFixtureProbeLoads} and {@code DerivedTierFixtureProbeTierOn}, this guard's own, so no change to
	 * any other test touches them.
	 */
	private void assertItReachesWhatItMust() {
		Set<String> both = new TreeSet<String>(Arrays.asList(WITH_THE_TABLE, WITHOUT_THE_TABLE));
		assertEquals(Collections.singleton(WITHOUT_THE_TABLE), reach.of("DerivedTierFixtureProbeLoads", "service"),
				"a helper method must resolve to the fixture its body reaches through another method and a constant holding "
						+ "its path, or the scan passes over the commonest way a case loads data");
		assertEquals(Collections.singleton(WITH_THE_TABLE), reach.of("DerivedTierFixtureProbeLoads", "WITH_THE_TABLE"),
				"a constant must resolve from the compiled class, or the scan reads no constant at all");
		assertEquals(Collections.singleton(WITH_THE_TABLE), reach.of("DerivedTierFixtureProbeLoads", "FOLDED"),
				"a constant the compiler folded from another class's constant, which no literal spells, must resolve");
		assertEquals(Collections.singleton(WITHOUT_THE_TABLE),
				reach.named("class Probe { String f = DerivedTierFixtureProbeLoads.WITHOUT_THE_TABLE; }"),
				"a class that reaches another class's constant only by naming that class must resolve to its fixture");
		assertEquals(both, reach.named("class Probe extends DerivedTierFixtureProbeLoads {}"),
				"a class must inherit what the class it extends loads, which it runs without naming it");
		assertEquals(both, reach.named("class Probe extends " + PROBE_HELPER + " {}"),
				"a class must inherit what the class it extends loads through a helper's method and a constant, and not "
						+ "only what that class spells as literals");
		assertEquals(both, reach.named("class Probe implements DerivedTierFixtureProbeLoads.NestedInProbeLoads {}"),
				"a class must inherit what a nested supertype's outer class loads, through implements as well as extends");
		assertEquals(both,
			reach.named("import org.openmrs.module.chartsearchai.reference.DerivedTierFixtureProbeLoads.NestedInProbeLoads;\n"
					+ "class Probe implements NestedInProbeLoads {}"),
				"a class must inherit what a nested supertype's outer class loads where an import lets the clause name it bare");
		assertEquals(Collections.singleton(WITHOUT_THE_TABLE),
				reach.named("class Probe { @CsvSource({ \"" + WITHOUT_THE_TABLE + ", Can I give metformin?\" }) void t() {} }"),
				"a literal naming a fixture beside other text, as a @CsvSource row does, must resolve to that fixture");
		assertEquals(Collections.singleton(WITHOUT_THE_TABLE),
				reach.named("class Probe { String s = '\"' + \"" + WITHOUT_THE_TABLE + "\" + '\"'; }"),
				"a literal naming a fixture after a character literal holding a double quote must resolve to that fixture");
		for (String other : Arrays.asList("x" + WITHOUT_THE_TABLE, "old." + WITHOUT_THE_TABLE, WITHOUT_THE_TABLE + "x",
			"x_" + WITHOUT_THE_TABLE, "ddi-no-such-fixture.json")) {
			assertEquals(Collections.<String> emptySet(), reach.named("class Probe { String s = \"" + other + "\"; }"),
					"a longer file name around a fixture's, or a name the class loader resolves nowhere, must not resolve to "
							+ "a fixture: " + other);
		}
		assertFalse(reach.named("class Probe { java.util.List<? extends Object> x = DerivedTierFixtureProbeLoads.none(); }")
				.contains(WITHOUT_THE_TABLE),
				"a wildcard bound is not a supertype, so it must not pull in the whole file of a class named after it");
		assertTrue(turnsTheDerivedTierOn("class Probe extends DerivedTierFixtureProbeTierOn {}"),
				"a class must count as turning the tier on where a test class it extends does, whose @BeforeEach it inherits");
		assertFalse(turnsTheDerivedTierOn("class Probe extends DerivedTierFixtureProbeLoads {}"),
				"a class must not count as turning the tier on merely by extending a test class that does not");
		assertTrue(turnsTheDerivedTierOn(
			"import org.openmrs.module.chartsearchai.reference.DerivedTierFixtureProbeTierOn.NestedInProbeTierOn;\n"
					+ "class Probe extends NestedInProbeTierOn {}"),
				"a class must count as turning the tier on where it extends, through an import, a type nested in a class that does");
		assertTrue(turnsTheDerivedTierOn(
			"class Probe { String key = DerivedTierFixtureProbeTierOn.NestedInProbeTierOn.KEY; }"),
				"a class must count as turning the tier on where it names a test class's constant holding the property's key, "
						+ "one declared in a nested class included");
	}

	/**
	 * @return whether {@code source}, or the file of one of its {@link FixtureReach#supertypes}, names the
	 *         derived-findings property's constant or its value, a comment included, or names a test class's constant
	 *         holding that value — a subclass inherits the {@code @BeforeEach} that sets it without ever naming it
	 */
	private boolean turnsTheDerivedTierOn(String source) {
		List<String> texts = new ArrayList<String>(Collections.singletonList(source));
		for (String type : reach.supertypes(source)) {
			texts.add(byClass.get(type));
		}
		for (String text : texts) {
			if (KEY_NAMES.stream().anyMatch(text::contains)
					|| text.contains(DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS)
					|| reach.namesAConstantValued(text, DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS)) {
				return true;
			}
		}
		return false;
	}

	/** @return whether the slice at {@code classpathResource} carries the derived table, failing where it is missing */
	private static boolean carriesTheDerivedTable(String classpathResource) throws IOException {
		try (InputStream in = DerivedTierFixtureGuard.class.getClassLoader().getResourceAsStream(classpathResource)) {
			if (in == null) {
				throw new IllegalStateException(classpathResource + " should be on the classpath");
			}
			return new ObjectMapper().readTree(in).has(SlicedReferenceRowProvenanceTest.DERIVED);
		}
	}

	private static String simpleName(Path source) {
		String name = source.getFileName().toString();
		return name.substring(0, name.length() - ".java".length());
	}

	/**
	 * Which fixtures a test source names. A string literal names every fixture {@link #fixturesIn} finds
	 * in it. A member is a test class's compile-time {@code String} constant whose value names a fixture,
	 * by the same rule — read from the compiled class's {@code ConstantValue} attributes, so the
	 * declaration's spelling does not matter — or a test class's method, whose fixtures are those its
	 * body names, closed transitively. A text names a member when the member's name occurs in it as a
	 * word and the member's top-level class is the text's own or is named anywhere in the file the text
	 * belongs to — every way of qualifying, importing or extending a class, a nested one's included,
	 * spells that name — so the way it is reached does not matter either. A nested class's own name is
	 * not enough: helper names such as {@code StubStrategy} recur across many test classes.
	 * Overloads share a name and so share one answer, the union.
	 */
	private static final class FixtureReach {

		private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"");

		private static final Pattern METHOD = Pattern.compile(
				"(?<![\\w.])(?<!new\\s)(\\w+)\\s*\\((?:[^(){};]|\\([^(){};]*\\))*\\)\\s*(?:throws\\s+[\\w.,\\s]+)?\\{");

		/** A type declaration's header after its name — type parameters, {@code extends}, {@code implements} — up to its body; a wildcard or bound elsewhere is not one. */
		private static final Pattern SUPERTYPES = Pattern.compile("\\b(?:class|interface|enum)\\s+\\w+([^{;]*)\\{");

		private static final Pattern WORD = Pattern.compile("[A-Za-z_$][\\w$]*");

		/** A single-type import's last two names — an outer class and the type nested in it, where the first is a test class. */
		private static final Pattern NESTED_IMPORT = Pattern.compile("\\bimport\\s+[\\w.\\s]*?(\\w+)\\s*\\.\\s*(\\w+)\\s*;");

		private static final Set<String> NOT_A_METHOD = new HashSet<String>(Arrays.asList("if", "for", "while",
				"switch", "catch", "synchronized", "try", "return"));

		/**
		 * fixture name → whether the class loader resolves it under {@link #FIXTURE_DIR}; filled as asked, from as many
		 * test methods at once as share this guard.
		 */
		private final Map<String, Boolean> resolved = new ConcurrentHashMap<String, Boolean>();

		/** top-level class → the comment-stripped text of its file. */
		private final Map<String, String> code = new HashMap<String, String>();

		/** top-level class, its nested classes' included → constant name → the fixtures values under it name. */
		private final Map<String, Map<String, Set<String>>> constants = new HashMap<String, Map<String, Set<String>>>();

		/** top-level class, its nested classes' included → constant name → every {@code String} value under it. */
		private final Map<String, Map<String, Set<String>>> strings = new HashMap<String, Map<String, Set<String>>>();

		/** top-level class → method name → every body declared under that name. */
		private final Map<String, Map<String, List<String>>> methods = new HashMap<String, Map<String, List<String>>>();

		/** top-level class → the classes its file names; filled as asked, as {@link #resolved} is. */
		private final Map<String, Set<String>> named = new ConcurrentHashMap<String, Set<String>>();

		FixtureReach(Map<String, String> sources, List<Path> classRoots) throws IOException {
			for (Map.Entry<String, String> source : sources.entrySet()) {
				String top = source.getKey();
				String text = withoutComments(source.getValue());
				code.put(top, text);
				Map<String, List<String>> bodies = new HashMap<String, List<String>>();
				String blanked = withoutLiterals(text);
				Matcher method = METHOD.matcher(blanked);
				while (method.find()) {
					if (NOT_A_METHOD.contains(method.group(1))) {
						continue;
					}
					int open = method.end() - 1;
					bodies.computeIfAbsent(method.group(1), k -> new ArrayList<String>())
							.add(text.substring(open, matchingBrace(blanked, open) + 1));
				}
				methods.put(top, bodies);
			}
			for (Path root : classRoots) {
				try (Stream<Path> walk = Files.walk(root)) {
					for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".class"))::iterator) {
						String binary = file.getFileName().toString();
						String top = binary.substring(0, binary.length() - ".class".length()).split("\\$")[0];
						for (Map.Entry<String, String> constant : constantStrings(file).entrySet()) {
							strings.computeIfAbsent(top, k -> new HashMap<String, Set<String>>())
									.computeIfAbsent(constant.getKey(), k -> new TreeSet<String>()).add(constant.getValue());
							Set<String> named = fixturesIn(constant.getValue());
							if (!named.isEmpty()) {
								constants.computeIfAbsent(top, k -> new HashMap<String, Set<String>>())
										.computeIfAbsent(constant.getKey(), k -> new TreeSet<String>()).addAll(named);
							}
						}
					}
				}
			}
		}

		/**
		 * @return the fixtures a whole test source names, and those named by each of its
		 *         {@link #supertypes} — a lifecycle method it inherits runs without the source ever naming it
		 */
		Set<String> named(String source) {
			Set<String> out = namedByItself(source);
			for (String type : supertypes(source)) {
				out.addAll(namedByItself(code.get(type)));
			}
			return out;
		}

		/**
		 * @return the top-level test classes {@code source}'s {@code extends} and {@code implements}
		 *         clauses name, and theirs, transitively — each once. A nested type counts as its outer
		 *         class, whether the clause qualifies it or names it bare under a single-type import of it;
		 *         a type-import-on-demand is not read. A clause of any type declaration in the file counts,
		 *         a nested one's included; a supertype outside these test sources is not walked.
		 */
		Set<String> supertypes(String source) {
			Set<String> out = new TreeSet<String>();
			java.util.Deque<String> pending = new java.util.ArrayDeque<String>(Collections.singleton(source));
			while (!pending.isEmpty()) {
				String text = withoutLiterals(withoutComments(pending.pop()));
				Map<String, String> outerOf = new HashMap<String, String>();
				Matcher imported = NESTED_IMPORT.matcher(text);
				while (imported.find()) {
					if (code.containsKey(imported.group(1))) {
						outerOf.put(imported.group(2), imported.group(1));
					}
				}
				Matcher clause = SUPERTYPES.matcher(text);
				while (clause.find()) {
					for (String word : words(clause.group(1))) {
						String type = code.containsKey(word) ? word : outerOf.get(word);
						if (type != null && out.add(type)) {
							pending.push(code.get(type));
						}
					}
				}
			}
			return out;
		}

		/** @return the fixtures {@code source}'s own text names, directly or through the members it names. */
		private Set<String> namedByItself(String source) {
			String text = withoutComments(source);
			Set<String> out = new TreeSet<String>();
			return closure(references(text, classesNamedIn(text, null), out), out);
		}

		/** @return the fixtures {@code owner.member} reaches; empty for a member that names none. */
		Set<String> of(String owner, String member) {
			return closure(Collections.singletonList(new String[] { owner, member }), new TreeSet<String>());
		}

		/**
		 * @return whether {@code source}'s own text names a test class's compile-time {@code String}
		 *         constant whose value is {@code value}, under the rule a fixture constant is named by; a
		 *         method returning such a value is not followed
		 */
		boolean namesAConstantValued(String source, String value) {
			String text = withoutComments(source);
			Set<String> words = words(text);
			for (String owner : classesNamedIn(text, null)) {
				for (Map.Entry<String, Set<String>> constant : strings.getOrDefault(owner,
						Collections.<String, Set<String>> emptyMap()).entrySet()) {
					if (constant.getValue().contains(value) && words.contains(constant.getKey())) {
						return true;
					}
				}
			}
			return false;
		}

		/**
		 * Walks from {@code start} through every member a reached body names, visiting each member once,
		 * so mutual recursion between helpers terminates without caching a partial answer.
		 *
		 * @return {@code out}, holding every fixture a visited constant or body names
		 */
		private Set<String> closure(List<String[]> start, Set<String> out) {
			java.util.Deque<String[]> pending = new java.util.ArrayDeque<String[]>(start);
			Set<String> visited = new HashSet<String>();
			while (!pending.isEmpty()) {
				String[] next = pending.pop();
				if (!visited.add(next[0] + "." + next[1])) {
					continue;
				}
				out.addAll(constants.getOrDefault(next[0], Collections.<String, Set<String>> emptyMap())
						.getOrDefault(next[1], Collections.<String> emptySet()));
				for (String body : methods.getOrDefault(next[0], Collections.<String, List<String>> emptyMap())
						.getOrDefault(next[1], Collections.<String> emptyList())) {
					Set<String> classes = named.computeIfAbsent(next[0],
							k -> classesNamedIn(code.getOrDefault(k, ""), k));
					pending.addAll(references(body, classes, out));
				}
			}
			return out;
		}

		/** @return the top-level test classes {@code text} names, plus {@code own}. */
		private Set<String> classesNamedIn(String text, String own) {
			Set<String> out = new HashSet<String>(words(text));
			out.retainAll(code.keySet());
			if (own != null) {
				out.add(own);
			}
			return out;
		}

		/**
		 * Adds to {@code out} the fixtures {@code text} names by literal or by a constant of one of
		 * {@code classes}, and returns the methods of those classes it names, for the caller to walk.
		 */
		private List<String[]> references(String text, Set<String> classes, Set<String> out) {
			Matcher literal = LITERAL.matcher(withoutCharacterLiterals(text));
			while (literal.find()) {
				out.addAll(fixturesIn(literal.group(1)));
			}
			Set<String> words = words(text);
			List<String[]> members = new ArrayList<String[]>();
			for (String owner : classes) {
				for (Map.Entry<String, Set<String>> constant : constants.getOrDefault(owner,
						Collections.<String, Set<String>> emptyMap()).entrySet()) {
					if (words.contains(constant.getKey())) {
						out.addAll(constant.getValue());
					}
				}
				for (String method : methods.getOrDefault(owner, Collections.<String, List<String>> emptyMap())
						.keySet()) {
					if (words.contains(method)) {
						members.add(new String[] { owner, method });
					}
				}
			}
			return members;
		}

		/** @return the identifiers in {@code text} outside its string and character literals. */
		private static Set<String> words(String text) {
			Set<String> out = new HashSet<String>();
			Matcher word = WORD.matcher(withoutLiterals(text));
			while (word.find()) {
				out.add(word.group());
			}
			return out;
		}

		/**
		 * @return every fixture {@code literal} names: a name {@code N.json} where {@code N} is a run of name characters
		 *         — a letter, a digit, {@code _} or {@code -} — that no name character and no {@code .} precedes, no
		 *         name character follows the {@code .json}, and the class loader resolves {@code N.json} under
		 *         {@link #FIXTURE_DIR}. So a path, a {@code @CsvSource} row or a list naming a fixture beside other
		 *         text all count, while {@code xddi-self-interaction.json} does not name
		 *         {@code ddi-self-interaction.json}. A following {@code .} is a boundary, so
		 *         {@code ddi-self-interaction.json.bak} counts as naming that fixture: an over-match, which can only
		 *         over-report. It finds a fixture whose own name is such a run and no other, which a caller that may
		 *         read the fixtures' folder checks of each one there (ADR Decision 855).
		 */
		private Set<String> fixturesIn(String literal) {
			Set<String> out = new TreeSet<String>();
			for (int dot = literal.indexOf(".json"); dot >= 0; dot = literal.indexOf(".json", dot + 1)) {
				int end = dot + ".json".length();
				int start = dot;
				while (start > 0 && isNameChar(literal.charAt(start - 1))) {
					start--;
				}
				if (start < dot && (start == 0 || literal.charAt(start - 1) != '.')
						&& (end == literal.length() || !isNameChar(literal.charAt(end)))
						&& isFixture(literal.substring(start, end))) {
					out.add(literal.substring(start, end));
				}
			}
			return out;
		}

		/** @return whether the class loader resolves {@code name} under {@link #FIXTURE_DIR}, asked once per name */
		private boolean isFixture(String name) {
			return resolved.computeIfAbsent(name,
				n -> DerivedTierFixtureGuard.class.getClassLoader().getResource(FIXTURE_DIR + n) != null);
		}

		private static boolean isNameChar(char c) {
			return Character.isLetterOrDigit(c) || c == '_' || c == '-';
		}

		/**
		 * @return the {@code String}-valued {@code ConstantValue} attributes of one class file, field name
		 *         to value — what the compiler folded every compile-time constant field to, however it was
		 *         declared
		 */
		private static Map<String, String> constantStrings(Path classFile) throws IOException {
			try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(classFile)))) {
				in.readInt();
				in.readUnsignedShort();
				in.readUnsignedShort();
				int count = in.readUnsignedShort();
				String[] utf8 = new String[count];
				int[] string = new int[count];
				for (int i = 1; i < count; i++) {
					int tag = in.readUnsignedByte();
					switch (tag) {
						case 1:
							utf8[i] = in.readUTF();
							break;
						case 8:
							string[i] = in.readUnsignedShort();
							break;
						case 7:
						case 16:
						case 19:
						case 20:
							in.readUnsignedShort();
							break;
						case 15:
							in.readUnsignedByte();
							in.readUnsignedShort();
							break;
						case 3:
						case 4:
						case 9:
						case 10:
						case 11:
						case 12:
						case 17:
						case 18:
							in.readInt();
							break;
						case 5:
						case 6:
							in.readLong();
							i++;
							break;
						default:
							throw new AssertionError("constant-pool tag " + tag + " in " + classFile + " is not one this reads");
					}
				}
				in.readUnsignedShort();
				in.readUnsignedShort();
				in.readUnsignedShort();
				in.readFully(new byte[2 * in.readUnsignedShort()]);
				Map<String, String> out = new HashMap<String, String>();
				int fields = in.readUnsignedShort();
				for (int f = 0; f < fields; f++) {
					in.readUnsignedShort();
					String name = utf8[in.readUnsignedShort()];
					in.readUnsignedShort();
					int attributes = in.readUnsignedShort();
					for (int a = 0; a < attributes; a++) {
						String attribute = utf8[in.readUnsignedShort()];
						int length = in.readInt();
						if ("ConstantValue".equals(attribute) && length == 2) {
							int value = in.readUnsignedShort();
							if (string[value] != 0) {
								out.put(name, utf8[string[value]]);
							}
						} else {
							in.readFully(new byte[length]);
						}
					}
				}
				return out;
			}
		}

		private static String withoutComments(String source) {
			StringBuilder out = new StringBuilder(source.length());
			int i = 0;
			while (i < source.length()) {
				char c = source.charAt(i);
				if (c == '"' || c == '\'') {
					int end = endOfQuoted(source, i);
					out.append(source, i, end);
					i = end;
				} else if (source.startsWith("//", i)) {
					while (i < source.length() && source.charAt(i) != '\n') {
						i++;
					}
				} else if (source.startsWith("/*", i)) {
					int end = source.indexOf("*/", i + 2);
					i = end < 0 ? source.length() : end + 2;
					out.append(' ');
				} else {
					out.append(c);
					i++;
				}
			}
			return out.toString();
		}

		/**
		 * @return {@code code} with each character literal's contents blanked, offsets kept, and its string literals
		 *         whole, so a {@code '"'} is not read as opening a string literal
		 */
		private static String withoutCharacterLiterals(String code) {
			return blanked(code, false);
		}

		/** @return {@code code} with every string and character literal's contents blanked, offsets kept. */
		private static String withoutLiterals(String code) {
			return blanked(code, true);
		}

		/** @return {@code code} with each character literal's contents blanked, and each string literal's too where asked */
		private static String blanked(String code, boolean stringLiterals) {
			StringBuilder out = new StringBuilder(code);
			int i = 0;
			while (i < code.length()) {
				char c = code.charAt(i);
				if (c == '"' || c == '\'') {
					int end = endOfQuoted(code, i);
					for (int j = i + 1; (stringLiterals || c == '\'') && j < end - 1; j++) {
						out.setCharAt(j, ' ');
					}
					i = end;
				} else {
					i++;
				}
			}
			return out.toString();
		}

		private static int endOfQuoted(String text, int open) {
			char quote = text.charAt(open);
			int i = open + 1;
			while (i < text.length() && text.charAt(i) != quote && text.charAt(i) != '\n') {
				i += text.charAt(i) == '\\' ? 2 : 1;
			}
			return Math.min(i + 1, text.length());
		}

		private static int matchingBrace(String code, int open) {
			int depth = 0;
			for (int i = open; i < code.length(); i++) {
				if (code.charAt(i) == '{') {
					depth++;
				} else if (code.charAt(i) == '}' && --depth == 0) {
					return i;
				}
			}
			throw new AssertionError("unbalanced braces after offset " + open);
		}
	}
}
