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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.openmrs.module.chartsearchai.reference.DrugSafetyClassPathTest;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * On a full build api's build runs the drug-safety side's tests in a JVM of their own, on a class path of their own (ADR
 * Decision 857), and this holds the build to it, as {@code DrugSafetyClassPathTest} holds the class path the side's
 * tests then run on. The one profile of api's, active where {@code -Dtest} is unset, is compared with an exact shape,
 * element by element, a repeated container, as the second of two resources, by its position:
 * <ul>
 * <li>its plugins in order: the clean plugin's execution, which empties the side's class path first, is declared before
 * the copies, the order Maven runs one phase's executions in;</li>
 * <li>the two copies: the side's package of each class folder, the helpers {@link DrugSafetyClassPathTest#SHARED} lists,
 * each from where it is compiled, the side's shipped files as {@link DrugSafetyResourceBoundaryTest#sidesShippedFiles()}
 * reads them (ADR Decision 856), and the side's test-resource root, filtered;</li>
 * <li>surefire's two executions: the default one leaves out the side's test folder, and the side's runs it on the copies,
 * without api's direct dependencies but core's and querystore-api (whose classes the side's tests use), fails where it
 * runs nothing, and sets the property the class-path check reads; both fix the JVM count;</li>
 * <li>the clean and the two copies are skipped with {@code -DskipTests}.</li>
 * </ul>
 * Outside the profile, api's build configures none of the three plugins, the root pom's entries for them carry a version
 * alone, the root pom declares no dependency, a profile's included, and the two poms' properties, a profile's included,
 * are the ones listed here: surefire, the clean plugin and the resources plugin read many of their parameters from a
 * property of the same name where no execution sets them, so a new property is checked against their parameters before
 * it is listed.
 * {@code .mvn/maven.config} and {@code .mvn/jvm.config}, which every build reads, set no property and no profile.
 *
 * <p>What this cannot see: Maven configuration outside the two poms and the two {@code .mvn} files, a command line,
 * {@code MAVEN_ARGS}, {@code MAVEN_OPTS}, a {@code settings.xml} profile or a workflow, which can turn the profile off, by
 * {@code -Dtest} as targeted runs do by design or by {@code -P!drug-safety-tests-alone}, and so run the side's tests on
 * chartsearchai's class path, or set a surefire property, which reaches both executions where they leave its parameter
 * unset; and a library one of api's own direct dependencies brings that core, querystore-api and the test libraries do
 * not, which surefire's exclusion of that dependency leaves on the side's class path (none does today).
 */
public class DrugSafetyOwnJvmBuildTest {

	private static final String CLEAN = "maven-clean-plugin";

	private static final String RESOURCES = "maven-resources-plugin";

	private static final String SUREFIRE = "maven-surefire-plugin";

	/** Each plugin's executions, which the profile's own reading leaves to the reading of each execution. */
	private static final String EXECUTIONS = "build/plugins/plugin\\[\\d+\\]/executions";

	private static final String OWN = "${project.build.directory}/drug-safety/";

	private static final String INCLUDE = "configuration/resources/resource/includes/include=";

	/** An include of the first of two resources, named by its position as {@link #leaves} names a repeated container. */
	private static final String FIRST_INCLUDE = "configuration/resources/resource[1]/includes/include=";

	@Test
	public void apisFullBuildRunsTheSidesTestsInAJvmOfTheirOwnOnAClassPathOfTheirOwn() throws Exception {
		Path api = ModuleSourceRoot.apiRoot();
		String namespace = "org/openmrs/module/chartsearchai/";
		String side = DrugSafetyClassPathTest.class.getPackage().getName().replace('.', '/');
		List<String> mainShared = new ArrayList<String>();
		List<String> testShared = new ArrayList<String>();
		for (String shared : DrugSafetyClassPathTest.SHARED) {
			String file = namespace + shared + ".class";
			boolean main = Files.isRegularFile(api.resolve("target/classes/" + file));
			assertTrue(main || Files.isRegularFile(api.resolve("target/test-classes/" + file)), "no compiled " + file);
			(main ? mainShared : testShared).add((main ? INCLUDE : FIRST_INCLUDE) + file);
		}
		List<String> shipped = new ArrayList<String>();
		for (String file : DrugSafetyResourceBoundaryTest.sidesShippedFiles().keySet()) {
			shipped.add(INCLUDE + "chartsearchai/" + file);
		}
		assertFalse(shipped.isEmpty(), "expected the side's shipped files");

		Document pom = read(api.resolve("pom.xml"));
		XPath xpath = XPathFactory.newInstance().newXPath();
		NodeList profiles = (NodeList) xpath.evaluate("/project/profiles/profile", pom, XPathConstants.NODESET);
		assertEquals(1, profiles.getLength(), "api's pom must declare one profile, the one that runs the side's tests "
				+ "alone: another can set what that one's executions leave unset");
		Element profile = (Element) profiles.item(0);
		assertEquals(sorted("id=drug-safety-tests-alone", "activation/property/name=!test",
			"build/plugins/plugin[1]/groupId=org.apache.maven.plugins", "build/plugins/plugin[2]/groupId=org.apache.maven.plugins",
			"build/plugins/plugin[3]/groupId=org.apache.maven.plugins", "build/plugins/plugin[1]/artifactId=" + CLEAN,
			"build/plugins/plugin[2]/artifactId=" + RESOURCES, "build/plugins/plugin[3]/artifactId=" + SUREFIRE),
			leaves(profile, "", EXECUTIONS), "the profile must be active exactly where -Dtest names no classes, and "
					+ "configure its three plugins only through their executions: a -Dtest overrides both surefire "
					+ "executions' includes and excludes, and would run both halves in one JVM");
		List<String> order = new ArrayList<String>();
		NodeList declared = (NodeList) xpath.evaluate("build/plugins/plugin/artifactId", profile, XPathConstants.NODESET);
		for (int i = 0; i < declared.getLength(); i++) {
			order.add(declared.item(i).getTextContent().trim());
		}
		assertEquals(Arrays.asList(CLEAN, RESOURCES, SUREFIRE), order, "the clean execution must be declared before the "
				+ "copies, which is the order Maven runs executions of one phase in, so a class or resource the side has "
				+ "lost is not left in its class path by an earlier build");

		Map<String, List<String>> expected = new TreeMap<String, List<String>>();
		expected.put(CLEAN + "/drug-safety-fresh", sorted("id=drug-safety-fresh", "phase=process-test-classes",
			"goals/goal=clean", "configuration/skip=${skipTests}", "configuration/excludeDefaultDirectories=true",
			"configuration/filesets/fileset/directory=" + OWN.substring(0, OWN.length() - 1)));
		expected.put(RESOURCES + "/drug-safety-classes", sorted(concat(Arrays.asList("id=drug-safety-classes",
			"phase=process-test-classes", "goals/goal=copy-resources", "configuration/skip=${skipTests}",
			"configuration/outputDirectory=" + OWN + "classes",
			"configuration/resources/resource/directory=${project.build.outputDirectory}", INCLUDE + side + "/**"),
			mainShared, shipped)));
		expected.put(RESOURCES + "/drug-safety-test-classes", sorted(concat(Arrays.asList("id=drug-safety-test-classes",
			"phase=process-test-classes", "goals/goal=copy-resources", "configuration/skip=${skipTests}",
			"configuration/outputDirectory=" + OWN + "test-classes",
			"configuration/resources/resource[1]/directory=${project.build.testOutputDirectory}", FIRST_INCLUDE + side + "/**",
			"configuration/resources/resource[2]/directory=src/test/drug-safety-resources",
			"configuration/resources/resource[2]/filtering=true"), testShared)));
		List<String> defaultIncludes = Arrays.asList("configuration/includes/include=**/Test*.java",
			"configuration/includes/include=**/*Test.java", "configuration/includes/include=**/*Tests.java",
			"configuration/includes/include=**/*TestCase.java");
		expected.put(SUREFIRE + "/default-test", sorted(concat(Arrays.asList("id=default-test", "configuration/forkCount=1",
			"configuration/reuseForks=true", "configuration/excludes/exclude=" + side + "/**",
			"configuration/excludes/exclude=**/*$*"), defaultIncludes)));
		List<String> sideExecution = new ArrayList<String>(concat(Arrays.asList("id=drug-safety-tests", "goals/goal=test",
			"configuration/forkCount=1", "configuration/reuseForks=true", "configuration/failIfNoTests=true",
			"configuration/classesDirectory=" + OWN + "classes", "configuration/testClassesDirectory=" + OWN + "test-classes",
			"configuration/excludes/exclude=**/*$*",
			"configuration/systemPropertyVariables/" + DrugSafetyClassPathTest.OWN_CLASS_PATH + "=true"), defaultIncludes));
		NodeList dependencies = (NodeList) xpath.evaluate("/project/dependencies/dependency", pom, XPathConstants.NODESET);
		for (int i = 0; i < dependencies.getLength(); i++) {
			String group = xpath.evaluate("groupId", dependencies.item(i)).trim();
			String artifact = xpath.evaluate("artifactId", dependencies.item(i)).trim();
			if (!group.equals("org.openmrs.api") && !group.equals("org.openmrs.test") && !artifact.equals("querystore-api")) {
				sideExecution.add("configuration/classpathDependencyExcludes/classpathDependencyExclude=" + group + ":"
						+ artifact);
			}
		}
		expected.put(SUREFIRE + "/drug-safety-tests", sorted(sideExecution));
		Map<String, List<String>> executions = new TreeMap<String, List<String>>();
		NodeList plugins = (NodeList) xpath.evaluate("build/plugins/plugin", profile, XPathConstants.NODESET);
		for (int i = 0; i < plugins.getLength(); i++) {
			String plugin = xpath.evaluate("artifactId", plugins.item(i)).trim();
			NodeList each = (NodeList) xpath.evaluate("executions/execution", plugins.item(i), XPathConstants.NODESET);
			for (int j = 0; j < each.getLength(); j++) {
				executions.put(plugin + "/" + xpath.evaluate("id", each.item(j)).trim(), leaves((Element) each.item(j), "",
					null));
			}
		}
		assertEquals(expected.keySet(), executions.keySet(), "the profile's executions, by plugin and id");
		for (Map.Entry<String, List<String>> execution : expected.entrySet()) {
			assertEquals(execution.getValue(), executions.get(execution.getKey()), execution.getKey() + ": on a full build "
					+ "the side's classes, its shipped files and test resources, and the helpers its tests share are copied "
					+ "to a class path of the side's own, emptied first; the default execution leaves out the side's test "
					+ "folder; and the side's execution runs it on that class path in one forked JVM, without "
					+ "chartsearchai's own libraries, failing where it runs nothing, its includes and excludes surefire's "
					+ "defaults so no property sets them, and setting the property the side's class-path check reads");
		}

		String ours = "plugin[normalize-space(artifactId)='" + CLEAN + "' or normalize-space(artifactId)='" + RESOURCES
				+ "' or normalize-space(artifactId)='" + SUREFIRE + "']";
		assertEquals(0, ((NodeList) xpath.evaluate("/project/build//" + ours, pom, XPathConstants.NODESET)).getLength(),
			"api's build configures the clean, resources or surefire plugin outside the profile");
		Document root = read(api.getParent().resolve("pom.xml"));
		NodeList inRoot = (NodeList) xpath.evaluate("//" + ours, root, XPathConstants.NODESET);
		for (int i = 0; i < inRoot.getLength(); i++) {
			List<String> names = new ArrayList<String>();
			for (String leaf : leaves((Element) inRoot.item(i), "", null)) {
				names.add(leaf.substring(0, leaf.indexOf('=')));
			}
			assertEquals(sorted("artifactId", "groupId", "version"), names, "the root pom configures the clean, resources "
					+ "or surefire plugin beyond a version, which can move tests between JVMs or class paths");
		}
		assertEquals(0, ((NodeList) xpath.evaluate("/project/dependencies/dependency | "
				+ "/project/profiles/profile/dependencies/dependency", root, XPathConstants.NODESET)).getLength(),
			"the root pom declares a dependency, a profile's included, which reaches api past the libraries the side's "
					+ "execution leaves out, read off api's own");
		assertEquals(sorted("commonmarkVersion"), names(xpath, pom, "//properties/*"), "api's pom sets a property not "
				+ "listed here: surefire, the clean plugin and the resources plugin read many parameters from a property of "
				+ "the same name, so check it against theirs and list it");
		assertEquals(sorted("maven.compiler.source", "maven.compiler.target", "openmrsPlatformVersion",
			"project.build.sourceEncoding", "querystoreVersion"), names(xpath, root, "//properties/*"), "the root pom sets "
					+ "a property not listed here: surefire, the clean plugin and the resources plugin read many parameters "
					+ "from a property of the same name, so check it against theirs and list it");
		for (String file : Arrays.asList(".mvn/maven.config", ".mvn/jvm.config")) {
			Path config = api.getParent().resolve(file);
			if (!Files.exists(config)) {
				continue;
			}
			for (String argument : new String(Files.readAllBytes(config), StandardCharsets.UTF_8).trim().split("\\s+")) {
				assertFalse(argument.startsWith("-D") || argument.startsWith("-P") || argument.startsWith("--define")
						|| argument.startsWith("--activate-profiles"), file + ", which every build reads, sets " + argument
								+ ": a property there is a Maven property too, which turns the profile off where it is "
								+ "test and reaches surefire's executions where they leave a parameter unset, and a "
								+ "profile there can turn this one off; where it is harmless, allow it here");
			}
		}
	}

	/**
	 * @return each leaf element beneath {@code from} as {@code path=text}, sorted, leaving out those beneath a path that
	 *         matches {@code skip}; a container element one of several of its name under one parent is named by its
	 *         position among them, {@code resource[2]}, so the reading tells two of them apart, while repeated leaves,
	 *         as a list of includes, are read in any order
	 */
	private static List<String> leaves(Element from, String prefix, String skip) {
		List<String> out = new ArrayList<String>();
		boolean leaf = true;
		Map<String, Integer> seen = new TreeMap<String, Integer>();
		for (Node child = from.getFirstChild(); child != null; child = child.getNextSibling()) {
			if (child.getNodeType() != Node.ELEMENT_NODE) {
				continue;
			}
			leaf = false;
			String name = child.getNodeName();
			int position = seen.merge(name, 1, Integer::sum);
			String path = prefix + name;
			if (hasElements((Element) child) && count(from, name) > 1) {
				path += "[" + position + "]";
			}
			if (skip == null || !path.matches(skip)) {
				out.addAll(leaves((Element) child, path + "/", skip));
			}
		}
		if (leaf && !prefix.isEmpty()) {
			out.add(prefix.substring(0, prefix.length() - 1) + "=" + from.getTextContent().trim());
		}
		Collections.sort(out);
		return out;
	}

	private static List<String> names(XPath xpath, Document pom, String path) throws Exception {
		NodeList nodes = (NodeList) xpath.evaluate(path, pom, XPathConstants.NODESET);
		List<String> out = new ArrayList<String>();
		for (int i = 0; i < nodes.getLength(); i++) {
			out.add(nodes.item(i).getNodeName());
		}
		Collections.sort(out);
		return out;
	}

	private static boolean hasElements(Element element) {
		for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
			if (child.getNodeType() == Node.ELEMENT_NODE) {
				return true;
			}
		}
		return false;
	}

	private static int count(Element parent, String name) {
		int count = 0;
		for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
			if (child.getNodeType() == Node.ELEMENT_NODE && child.getNodeName().equals(name)) {
				count++;
			}
		}
		return count;
	}

	@SafeVarargs
	private static List<String> concat(List<String>... lists) {
		List<String> out = new ArrayList<String>();
		for (List<String> list : lists) {
			out.addAll(list);
		}
		return out;
	}

	private static List<String> sorted(List<String> values) {
		List<String> out = new ArrayList<String>(values);
		Collections.sort(out);
		return out;
	}

	private static List<String> sorted(String... values) {
		return sorted(Arrays.asList(values));
	}

	private static Document read(Path pom) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		return factory.newDocumentBuilder().parse(pom.toFile());
	}
}
