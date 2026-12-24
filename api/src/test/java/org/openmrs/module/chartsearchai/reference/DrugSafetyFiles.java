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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The drug-safety side's own files, for the side's tests that read them by path: its main sources, its compiled
 * classes, its test sources, compiled test classes and test resources, and a build-output folder of its own (ADR
 * Decisions 853, 855, 856).
 * Each is the side's folder and never a root above it, so a side test that locates a file through this reads the
 * side's alone; chartsearchai's {@code ModuleSourceRoot}, which answers the module's roots, is a reach
 * {@code DrugSafetyBoundaryRatchetTest} refuses. The module step changes the folders here, once.
 *
 * <p>Found by walking up from the working directory, which surefire sets to the module, so the first or second step
 * finds it. Each folder but the build output must exist and a named file too, or the lookup throws: a guard that reads
 * nothing forbids nothing, and a walk handed an empty or a wrong folder reports no violations.
 */
final class DrugSafetyFiles {

	private static final String PACKAGE_FOLDER = "org/openmrs/module/chartsearchai/reference";

	private DrugSafetyFiles() {
	}

	/** @return the side's main source folder, the one holding {@code DrugSafetyValidator.java} */
	static Path mainSources() {
		return existingFolder(moduleRoot().resolve("src/main/java/" + PACKAGE_FOLDER));
	}

	/**
	 * @param fileName a file of the side's main sources, by its bare name there, as {@code DrugSafetyValidator.java}; a
	 *            name that climbs out of the folder or into a subfolder is refused, so this answers no file of
	 *            chartsearchai's
	 * @return that file, which must exist
	 */
	static Path mainSource(String fileName) {
		Path file = mainSources().resolve(fileName).normalize();
		if (!mainSources().equals(file.getParent())) {
			throw new IllegalArgumentException("not a bare name of a file in the side's main sources: " + fileName);
		}
		if (!Files.isRegularFile(file)) {
			throw new IllegalStateException("no " + fileName + " in the side's main sources, " + mainSources()
					+ "; a guard must fail rather than pass on a file it never read");
		}
		return file;
	}

	/** @return the folder of the side's compiled main classes */
	static Path classes() {
		return existingFolder(moduleRoot().resolve("target/classes/" + PACKAGE_FOLDER));
	}

	/** @return the side's test source folder, the one holding {@code DrugSafetyFilesTest.java} */
	static Path testSources() {
		return existingFolder(moduleRoot().resolve("src/test/java/" + PACKAGE_FOLDER));
	}

	/** @return the folder of the side's compiled test classes */
	static Path testClasses() {
		return existingFolder(moduleRoot().resolve("target/test-classes/" + PACKAGE_FOLDER));
	}

	/**
	 * @return the side's own test-resource root, which the build copies to the class path beside chartsearchai's under
	 *         unchanged names (ADR Decision 856)
	 */
	static Path testResources() {
		return existingFolder(moduleRoot().resolve("src/test/drug-safety-resources"));
	}

	/**
	 * @return a folder of the build's output for what a side test writes, the side's own and never the module's
	 *         {@code target}, which holds chartsearchai's classes too; created where missing
	 */
	static Path buildOutput() throws IOException {
		return Files.createDirectories(moduleRoot().resolve("target/drug-safety-side"));
	}

	/** The module folder holding the side's main sources, at the working directory or an {@code api} folder above. */
	private static Path moduleRoot() {
		Path current = Paths.get("").toAbsolutePath();
		while (current != null) {
			for (Path candidate : new Path[] { current, current.resolve("api") }) {
				if (Files.isDirectory(candidate.resolve("src/main/java/" + PACKAGE_FOLDER))) {
					return candidate;
				}
			}
			current = current.getParent();
		}
		throw new IllegalStateException("could not locate the drug-safety side's main sources walking up from "
				+ Paths.get("").toAbsolutePath());
	}

	private static Path existingFolder(Path folder) {
		if (!Files.isDirectory(folder)) {
			throw new IllegalStateException("no folder " + folder + "; a guard that reads nothing forbids nothing");
		}
		return folder;
	}
}
