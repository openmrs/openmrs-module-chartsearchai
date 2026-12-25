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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * On a full build the side's tests run in a JVM of their own, on a class path of the side's classes and resources, the
 * helpers below and the module's libraries less chartsearchai's own (ADR Decision 857), as they will in the side's own
 * repository: a side test that comes to need a class or bean of chartsearchai's, or a resource of chartsearchai's it
 * loads from the class path, fails there at run time. (A file read by path, from the module's folder, still resolves.)
 * api's build copies that class path and sets {@link #OWN_CLASS_PATH} in the execution that runs on it, and a check of
 * the build's holds it to that. Where a targeted run ({@code -Dtest}) leaves every test in one JVM, the side's tests run
 * on chartsearchai's class path, as before.
 */
public class DrugSafetyClassPathTest {

	/** The property api's build sets to {@code true} in the execution that runs the side's tests on their own class path. */
	public static final String OWN_CLASS_PATH = "drugsafety.ownClassPath";

	/**
	 * The classes of the module's namespace outside the side's package that the side's tests run with, by their names below
	 * it: the test helpers the boundary ratchet admits (ADR Decision 850), {@code LogCapture} and {@code ModelManifest}'s
	 * digest, and what they load: {@code LogCapture}'s appender, and {@code ChartSearchAiConstants}, whose package names the
	 * logger {@code LogCapture} captures.
	 */
	public static final Set<String> SHARED = Collections.unmodifiableSet(new TreeSet<String>(Arrays.asList(
		"ChartSearchAiConstants", "LogCapture", "LogCapture$CollectingAppender", "ModelManifest")));

	/**
	 * Reads, through the class loader, every class of the module's namespace outside the side's package. Where
	 * {@link #OWN_CLASS_PATH} is {@code true} they must be exactly {@link #SHARED}; elsewhere they must be more, since the
	 * class path is then chartsearchai's, and that branch is the control. Both branches read the class path, so a property
	 * that contradicts it fails either way.
	 */
	@Test
	public void theSidesTestsRunOnAClassPathOfTheSidesClassesAndTheHelpersTheyShareWhereTheBuildRunsThemAlone()
			throws IOException {
		String side = DrugSafetyClassPathTest.class.getPackage().getName();
		String namespace = side.substring(0, side.lastIndexOf('.')).replace('.', '/') + "/";
		String sidePrefix = side.substring(side.lastIndexOf('.') + 1) + ".";
		Set<String> outside = new TreeSet<String>();
		for (Resource resource : new PathMatchingResourcePatternResolver().getResources(
			"classpath*:" + namespace + "**/*.class")) {
			String url = resource.getURL().toExternalForm();
			String name = url.substring(url.lastIndexOf(namespace) + namespace.length(), url.length() - ".class".length())
					.replace('/', '.');
			if (!name.startsWith(sidePrefix)) {
				outside.add(name);
			}
		}
		if (Boolean.getBoolean(OWN_CLASS_PATH)) {
			assertEquals(SHARED, outside, "where the build runs the side's tests on their own class path, it holds no class "
					+ "of the module's namespace outside the side's package but the helpers the side's tests share: a class "
					+ "the side's tests come to need belongs in the side, and a helper the ratchet admits is copied by api's "
					+ "build and listed here");
		} else {
			assertTrue(outside.containsAll(SHARED) && outside.size() > SHARED.size(), "control: where the side's tests run "
					+ "on chartsearchai's class path, it holds chartsearchai's classes beside the shared helpers, and this "
					+ "reading must see them; read " + outside.size());
		}
	}
}
