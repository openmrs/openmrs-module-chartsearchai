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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * {@link DrugSafetyFiles} answers the side's own files alone (ADR Decisions 853, 855, 856): its folders are the side's and
 * never one above them, a name that climbs out of the side's main sources, or into a subfolder, is refused, and a
 * missing file throws. A side test reading a file of chartsearchai's through a folder or a name that let it climb out would
 * bind to nothing of chartsearchai's, so the ratchet could not list it.
 */
public class DrugSafetyFilesTest {

	@Test
	public void aFileOfTheSidesMainSourcesIsFoundByItsBareName() {
		assertEquals(DrugSafetyFiles.mainSources(), DrugSafetyFiles.mainSource("DrugSafetyValidator.java").getParent());
	}

	@Test
	public void aNameClimbingOutOrIntoASubfolderIsRefused() {
		assertThrows(IllegalArgumentException.class,
			() -> DrugSafetyFiles.mainSource("../api/impl/LlmInferenceService.java"));
		assertThrows(IllegalArgumentException.class, () -> DrugSafetyFiles.mainSource("sub/DrugSafetyValidator.java"));
	}

	@Test
	public void theClassesAndTheBuildOutputAreTheSidesOwnFolders() throws IOException {
		assertTrue(DrugSafetyFiles.classes().endsWith(Paths.get("org", "openmrs", "module", "chartsearchai", "reference"))
				&& Files.isRegularFile(DrugSafetyFiles.classes().resolve("DrugSafetyValidator.class")),
			"the side's classes, and never a folder above them that holds chartsearchai's: " + DrugSafetyFiles.classes());
		assertTrue(DrugSafetyFiles.buildOutput().endsWith(Paths.get("target", "drug-safety-side")),
			"a build output of the side's own, and never the module's target: " + DrugSafetyFiles.buildOutput());
	}

	@Test
	public void theTestSourcesAndTheTestClassesAreTheSidesOwnFolders() {
		Path side = Paths.get("org", "openmrs", "module", "chartsearchai", "reference");
		assertTrue(DrugSafetyFiles.testSources().endsWith(Paths.get("src", "test", "java").resolve(side))
				&& Files.isRegularFile(DrugSafetyFiles.testSources().resolve("DrugSafetyFilesTest.java")),
			"the side's test sources, and never a folder above them that holds chartsearchai's: "
					+ DrugSafetyFiles.testSources());
		assertTrue(DrugSafetyFiles.testClasses().endsWith(Paths.get("target", "test-classes").resolve(side))
				&& Files.isRegularFile(DrugSafetyFiles.testClasses().resolve("DrugSafetyFilesTest.class")),
			"the side's compiled test classes, and never a folder above them that holds chartsearchai's: "
					+ DrugSafetyFiles.testClasses());
	}

	@Test
	public void theTestResourcesAreTheSidesOwnRoot() {
		assertTrue(DrugSafetyFiles.testResources().endsWith(Paths.get("src", "test", "drug-safety-resources"))
				&& Files.isRegularFile(DrugSafetyFiles.testResources().resolve(DerivedTierFixtureProbeLoads.AS_A_PATH)),
			"the side's own test-resource root, and never chartsearchai's: " + DrugSafetyFiles.testResources());
	}

	@Test
	public void aMissingFileThrows() {
		assertThrows(IllegalStateException.class, () -> DrugSafetyFiles.mainSource("NoSuchFile.java"));
	}
}
