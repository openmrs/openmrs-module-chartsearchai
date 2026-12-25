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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.openmrs.module.chartsearchai.reference.DerivedTierFixtureGuard;
import org.openmrs.module.chartsearchai.reference.DerivedTierFixtureProbeLoads;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;

/**
 * Every test resource has one owner, and the drug-safety side's tests read only the side's (ADR Decision 856). The side's
 * test resources sit in a root of their own, {@code api/src/test/drug-safety-resources}, beside chartsearchai's,
 * {@code api/src/test/resources}; both copy to the one class path of api's tests under unchanged names, so the root a file
 * sits in is its owner, and a full build copies the side's root to the side's own class path too (ADR Decision 857). A file of {@code src/main/resources/chartsearchai} is the side's where a string literal of the side's main
 * sources names it, as the module step moves it with that code, and chartsearchai's otherwise, as is every other main
 * resource. chartsearchai's tests may read the side's resources by class-path name, as they may read the side's classes
 * (ADR Decision 850's direction).
 *
 * <p>The side's tests are read once, following links, with javac's parser at the build's source level, for their string
 * literals, four planted sources beside them, and a unit javac cannot parse fails the reading, whose tree would hold its
 * literals in part; each check below is taken from that one reading. A literal names a resource where the resource's path
 * below its root, or its bare name, occurs in it with no letter, digit, {@code _}, {@code -} or {@code .} before it and
 * no letter, digit, {@code _} or {@code -} after. Among what this cannot see: a path built with {@code Paths.get}, which
 * escapes the check of paths ADR Decision 853 rejected too; a file name assembled from anything but adjacent string
 * literals, which javac's parser folds into one; a folder listed from the class path; a resource read by a name no
 * literal spells whole, as a resource bundle's base name; and a name differing from a file's in letter case alone, which
 * a case-insensitive disk resolves.
 */
public class DrugSafetyResourceBoundaryTest {

	private static final String SIDE_TEST_SOURCES = "src/test/java/org/openmrs/module/chartsearchai/reference";

	private static final String SIDE_MAIN_SOURCES = "src/main/java/org/openmrs/module/chartsearchai/reference";

	/** The side's own test-resource root. */
	private static final String SIDE_ROOT = "src/test/drug-safety-resources";

	/** chartsearchai's test-resource root. */
	private static final String CHARTSEARCHAI_ROOT = "src/test/resources";

	/** The folder of the side's shipped resources, which its tests read too, and which may hold chartsearchai's. */
	private static final String SHIPPED_FOLDER = "src/main/resources/chartsearchai";

	/** The module's main resources: chartsearchai's, but for the side's shipped resources within them. */
	private static final String MAIN_RESOURCES = "src/main/resources";

	/** The planted sources read beside the side's tests: three naming a file of chartsearchai's, one naming nothing. */
	private static final List<String> PLANTS = Arrays.asList("PlantFixture", "PlantDataset", "PlantMain", "PlantNearMiss");

	/** The one file of the side's root no literal spells: folded from constants by the guard's own probe support. */
	private static final String FOLDED_FROM_CONSTANTS = DerivedTierFixtureProbeLoads.WITH_THE_TABLE;

	private static Map<String, Path> sideRoot;

	private static Map<String, Path> sideShipped;

	private static Map<String, Path> chartSearchAiRoot;

	private static Map<String, Path> mainResources;

	/** each side test source file, and each planted source, by its name → every resource it names, as listed paths */
	private static Map<String, Set<String>> named;

	private static List<String> plants;

	@BeforeAll
	public static void readTheSidesTests() throws IOException {
		Path api = ModuleSourceRoot.apiRoot();
		sideRoot = listed(api.resolve(SIDE_ROOT), null);
		chartSearchAiRoot = listed(api.resolve(CHARTSEARCHAI_ROOT), null);
		sideShipped = sidesShippedFiles();
		mainResources = listed(api.resolve(MAIN_RESOURCES), api.resolve(SHIPPED_FOLDER));
		for (Map.Entry<String, Path> file : listed(api.resolve(SHIPPED_FOLDER), null).entrySet()) {
			if (!sideShipped.containsKey(file.getKey())) {
				mainResources.put(relative(api.resolve(MAIN_RESOURCES), file.getValue()), file.getValue());
			}
		}
		plants = Arrays.asList(firstOf(chartSearchAiRoot, DerivedTierFixtureGuard.FIXTURE_DIR), firstOf(chartSearchAiRoot, null),
			firstOf(mainResources, null));
		List<JavaFileObject> units = units(javaFilesBeneath(api.resolve(SIDE_TEST_SOURCES)));
		units.add(new Source("PlantFixture", "class PlantFixture { String s = '\"' + \"" + bare(plants.get(0)) + "\"; }"));
		units.add(new Source("PlantDataset", "class PlantDataset { String s = \"" + plants.get(1) + "\"; }"));
		units.add(new Source("PlantMain", "class PlantMain { String s = \"" + plants.get(2) + "\"; }"));
		String near = bare(plants.get(0));
		units.add(new Source("PlantNearMiss", "class PlantNearMiss { String[] s = { \"x" + near + "\", \"1" + near + "\", \"a."
				+ near + "\", \"" + near + "x\", \"" + near + "-x\", \"" + near + "_x\" }; }"));
		named = namedIn(units, Arrays.asList(sideRoot, sideShipped, chartSearchAiRoot, mainResources));
	}

	/**
	 * @return the side's shipped resources: the files of {@link #SHIPPED_FOLDER} a string literal of the side's main sources
	 *         names, by their paths below it, read as this class reads the side's tests; api's build also copies them to the
	 *         side's own class path (ADR Decision 857)
	 */
	static Map<String, Path> sidesShippedFiles() throws IOException {
		Path api = ModuleSourceRoot.apiRoot();
		Map<String, Path> shipped = listed(api.resolve(SHIPPED_FOLDER), null);
		Set<String> namedBySidesMainCode = new TreeSet<String>();
		for (Set<String> resources : namedIn(units(javaFilesBeneath(api.resolve(SIDE_MAIN_SOURCES))),
			Collections.singletonList(shipped)).values()) {
			namedBySidesMainCode.addAll(resources);
		}
		shipped.keySet().retainAll(namedBySidesMainCode);
		return shipped;
	}

	@Test
	public void theSidesTestsNameNoResourceButTheSides() {
		Map<String, Set<String>> refused = new TreeMap<String, Set<String>>();
		for (Map.Entry<String, Set<String>> source : named.entrySet()) {
			for (String resource : source.getValue()) {
				if (chartSearchAiRoot.containsKey(resource) || mainResources.containsKey(resource)) {
					refused.computeIfAbsent(source.getKey(), k -> new TreeSet<String>()).add(resource);
				}
			}
		}
		Map<String, Set<String>> plantsRefused = new TreeMap<String, Set<String>>();
		plantsRefused.put("PlantDataset", Collections.singleton(plants.get(1)));
		plantsRefused.put("PlantFixture", Collections.singleton(plants.get(0)));
		plantsRefused.put("PlantMain", Collections.singleton(plants.get(2)));
		assertEquals(plantsRefused, refused, "a test of the drug-safety side names a resource chartsearchai owns: a file of "
				+ CHARTSEARCHAI_ROOT + " the side's tests need moves to " + SIDE_ROOT + "; a main resource is the side's where "
				+ "it sits in " + SHIPPED_FOLDER + " and a string literal of the side's main sources names it, and otherwise the "
				+ "side's test names one of the side's own; the three planted sources must be refused what they plant, or the "
				+ "reading or the lists are broken");
		assertEquals(Collections.<String> emptySet(), named.get("PlantNearMiss"), "a literal holding a name with a letter, "
				+ "digit, _ or - beside it, or a . before it, names no resource, or the boundary rule is broken");
	}

	@Test
	public void everyFileOfTheSidesRootIsNamedByTheSidesTests() {
		Set<String> unnamed = new TreeSet<String>(sideRoot.keySet());
		for (Map.Entry<String, Set<String>> source : named.entrySet()) {
			if (!PLANTS.contains(source.getKey())) {
				unnamed.removeAll(source.getValue());
			}
		}
		assertTrue(unnamed.remove(DerivedTierFixtureGuard.FIXTURE_DIR + FOLDED_FROM_CONSTANTS), "the exemption of "
				+ FOLDED_FROM_CONSTANTS + " is stale: a literal names it now, or it is gone; drop the exemption");
		assertEquals(Collections.<String> emptySet(), unnamed, "no test of the drug-safety side names these files of its "
				+ "root: where a side test reads one, spell its name in string literals, as this reading sees no name "
				+ "assembled from anything else; move a file chartsearchai's tests alone read to " + CHARTSEARCHAI_ROOT
				+ "; delete one nothing reads");
	}

	@Test
	public void theSidesTestsWereReadWhole() throws IOException {
		Path side = ModuleSourceRoot.apiRoot().resolve(SIDE_TEST_SOURCES);
		Set<String> listedApart = new TreeSet<String>();
		try (Stream<Path> found = Files.find(side, Integer.MAX_VALUE,
			(p, a) -> a.isRegularFile() && p.toString().endsWith(".java"), FileVisitOption.FOLLOW_LINKS)) {
			found.forEach(p -> listedApart.add(p.toString()));
		}
		Set<String> read = new TreeSet<String>(named.keySet());
		read.removeAll(PLANTS);
		assertEquals(listedApart, read, "the reading must take every test source of the drug-safety side's folder");
		assertTrue(read.size() > 100, "expected the drug-safety side's tests, and read only " + read.size());
		assertTrue(sideRoot.size() > 100, "expected the drug-safety side's test resources, and listed only " + sideRoot.size());
		assertTrue(named.values().stream().anyMatch(s -> s.contains(DerivedTierFixtureProbeLoads.AS_A_PATH)),
			"the reading must find the guard's own probe path, " + DerivedTierFixtureProbeLoads.AS_A_PATH);
		assertFalse(sideShipped.isEmpty(), "the side's main sources name no file of " + SHIPPED_FOLDER
				+ ", so their reading is broken and every file there is taken for chartsearchai's");
	}

	@Test
	public void noBareNameIsListedTwice() {
		Map<String, List<String>> owners = new TreeMap<String, List<String>>();
		Map<String, Map<String, Path>> lists = new LinkedHashMap<String, Map<String, Path>>();
		lists.put(SIDE_ROOT, sideRoot);
		lists.put(SHIPPED_FOLDER, sideShipped);
		lists.put(CHARTSEARCHAI_ROOT, chartSearchAiRoot);
		lists.put(MAIN_RESOURCES, mainResources);
		for (Map.Entry<String, Map<String, Path>> list : lists.entrySet()) {
			for (String path : list.getValue().keySet()) {
				owners.computeIfAbsent(bare(path), k -> new ArrayList<String>()).add(list.getKey() + "/" + path);
			}
		}
		owners.values().removeIf(paths -> paths.size() < 2);
		assertEquals(Collections.<String, List<String>> emptyMap(), owners, "a bare name may be listed once: a literal "
				+ "naming one listed twice would resolve to either file, and where both are one path in the two test roots, "
				+ "the resources plugin copies both into one folder, the later overwriting the earlier unseen; rename one, or, "
				+ "where both sides' tests read it, keep one copy in " + SIDE_ROOT);
	}

	/**
	 * The roots listed above are api's resource roots, read off its pom, a profile's build included: a root the build
	 * copies that they leave out holds files of no owner, which no case here reads, and one of them under a name another
	 * root holds overwrites it unseen. A plugin execution copying resources, as the resources plugin's
	 * {@code copy-resources}, escapes this reading; the two that make the side's own class path are
	 * {@code DrugSafetyOwnJvmBuildTest}'s to hold (ADR Decision 857).
	 */
	@Test
	public void apisBuildCopiesNoResourceRootTheseListsLeaveOut() throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		Document pom = factory.newDocumentBuilder().parse(ModuleSourceRoot.apiRoot().resolve("pom.xml").toFile());
		assertEquals(new TreeSet<String>(Arrays.asList(SIDE_ROOT, CHARTSEARCHAI_ROOT)),
			directories(pom, "//build/testResources/testResource/directory"), "api's build copies a test-resource root "
					+ "this test does not list, so its files have no owner: move them to " + SIDE_ROOT + " or "
					+ CHARTSEARCHAI_ROOT + ", or list the root here with its owner");
		assertEquals(Collections.singleton(MAIN_RESOURCES), directories(pom, "//build/resources/resource/directory"),
			"api's build copies a main-resource root this test does not list, so its files have no owner: move them to "
					+ MAIN_RESOURCES + ", or list the root here with its owner");
	}

	private static Set<String> directories(Document pom, String path) throws Exception {
		NodeList nodes = (NodeList) XPathFactory.newInstance().newXPath().evaluate(path, pom, XPathConstants.NODESET);
		Set<String> out = new TreeSet<String>();
		for (int i = 0; i < nodes.getLength(); i++) {
			out.add(nodes.item(i).getTextContent().trim());
		}
		return out;
	}

	/**
	 * @return every file beneath {@code root}, following links, but those beneath {@code except} and the {@code .DS_Store}
	 *         Finder leaves, which git ignores, by its path below {@code root} with {@code /} between names
	 */
	private static Map<String, Path> listed(Path root, Path except) throws IOException {
		assertTrue(Files.isDirectory(root), "no folder " + root);
		Map<String, Path> out = new TreeMap<String, Path>();
		try (Stream<Path> walk = Files.walk(root, FileVisitOption.FOLLOW_LINKS)) {
			for (Path file : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
				if (file.getFileName().toString().equals(".DS_Store") || except != null && file.startsWith(except)) {
					continue;
				}
				out.put(relative(root, file), file);
			}
		}
		assertFalse(out.isEmpty(), "nothing listed beneath " + root);
		return out;
	}

	private static String relative(Path root, Path file) {
		return root.relativize(file).toString().replace('\\', '/');
	}

	/** @return every {@code .java} file beneath {@code folder}, following links, in order */
	private static List<Path> javaFilesBeneath(Path folder) throws IOException {
		try (Stream<Path> walk = Files.walk(folder, FileVisitOption.FOLLOW_LINKS)) {
			return walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java")).sorted()
					.collect(Collectors.toList());
		}
	}

	/** @return a unit for each source file, labelled by its path */
	private static List<JavaFileObject> units(List<Path> sources) throws IOException {
		List<JavaFileObject> units = new ArrayList<JavaFileObject>();
		for (Path source : sources) {
			units.add(new Source(source.toString(), new String(Files.readAllBytes(source), StandardCharsets.UTF_8)));
		}
		return units;
	}

	/** @return the first path of {@code list} beneath {@code folder}, or at its top where {@code folder} is null */
	private static String firstOf(Map<String, Path> list, String folder) {
		for (String path : list.keySet()) {
			if (folder == null ? !path.contains("/") : path.startsWith(folder)) {
				return path;
			}
		}
		throw new AssertionError("no file " + (folder == null ? "at the top" : "beneath " + folder) + " to plant");
	}

	private static String bare(String path) {
		return path.substring(path.lastIndexOf('/') + 1);
	}

	/**
	 * @return for each unit, the files of {@code lists} its string literals name, by their paths below their roots, the
	 *         first list holding a bare name answering for it
	 */
	private static Map<String, Set<String>> namedIn(List<JavaFileObject> units, List<Map<String, Path>> lists)
			throws IOException {
		Map<String, String> byName = new TreeMap<String, String>();
		for (Map<String, Path> list : lists) {
			for (String path : list.keySet()) {
				byName.put(path, path);
				byName.putIfAbsent(bare(path), path);
			}
		}
		// javac hands back its own wrapper of each unit's file object, so a unit is told by its URI
		Map<URI, String> labels = new LinkedHashMap<URI, String>();
		for (JavaFileObject unit : units) {
			assertNull(labels.put(unit.toUri(), ((Source) unit).label), "two units share " + unit.toUri());
		}
		JavaCompiler javac = DrugSafetyBoundaryRatchetTest.systemCompiler();
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		JavacTask task = (JavacTask) javac.getTask(null, null, diagnostics,
			Arrays.asList("-proc:none", "-source", DrugSafetyBoundaryRatchetTest.buildSource()), null, units);
		Iterable<? extends CompilationUnitTree> parsed = task.parse();
		List<String> errors = new ArrayList<String>();
		for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
			if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
				errors.add(diagnostic.toString());
			}
		}
		assertEquals(Collections.<String> emptyList(), errors, "javac could not parse these, so their literals would be "
				+ "read in part");
		Map<String, Set<String>> out = new TreeMap<String, Set<String>>();
		for (CompilationUnitTree unit : parsed) {
			String label = labels.get(unit.getSourceFile().toUri());
			assertNotNull(label, "javac parsed a unit it was not handed: " + unit.getSourceFile().toUri());
			Set<String> resources = out.computeIfAbsent(label, k -> new TreeSet<String>());
			new TreeScanner<Void, Void>() {

				@Override
				public Void visitLiteral(LiteralTree literal, Void unused) {
					if (literal.getValue() instanceof String) {
						String text = (String) literal.getValue();
						for (Map.Entry<String, String> name : byName.entrySet()) {
							if (occursOnABoundary(text, name.getKey())) {
								resources.add(name.getValue());
							}
						}
					}
					return null;
				}
			}.scan(unit, null);
		}
		return out;
	}

	private static boolean occursOnABoundary(String text, String name) {
		for (int at = text.indexOf(name); at >= 0; at = text.indexOf(name, at + 1)) {
			int end = at + name.length();
			if ((at == 0 || !isNameChar(text.charAt(at - 1)) && text.charAt(at - 1) != '.')
					&& (end == text.length() || !isNameChar(text.charAt(end)))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isNameChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '-';
	}

	/** A source handed to javac from memory, labelled by its file's path or a plant's name. */
	private static final class Source extends SimpleJavaFileObject {

		private final String label;

		private final String text;

		Source(String label, String text) {
			super(URI.create("string:///" + label.replaceAll("[^A-Za-z0-9/._-]", "_")
					+ (label.endsWith(".java") ? "" : ".java")), Kind.SOURCE);
			this.label = label;
			this.text = text;
		}

		@Override
		public CharSequence getCharContent(boolean ignoreEncodingErrors) {
			return text;
		}
	}
}
