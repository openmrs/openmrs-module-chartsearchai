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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.LogCapture;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;
import org.openmrs.util.OpenmrsUtil;

/**
 * A data file an operator names for the drug-safety side is read only from inside the application data directory,
 * by the guard the side owns, {@link ApplicationDataFile#resolve}. Each case is one that only one of its checks
 * refuses, so a guard without that check, or with it weakened, reads a file it should not or reports it otherwise: a
 * path that climbs with {@code ..} even to a file inside; a path a link leads out of the directory; a path a link
 * leads to a directory beside it whose name begins with the directory's own; and a path naming no file. Each refusal is
 * held to the line an operator has always read for it.
 *
 * <p>Driven through the real load, {@link DrugReferenceService#getCrossReactivityLoadStatus()}, over the real global
 * property, with real files: the groups dataset, because one group is enough to tell the operator's file from the
 * bundled seed.
 */
public class DataFilePathGuardContextTest extends BaseModuleContextSensitiveTest {

	private static final String ONE_GROUP = "{\"groups\":[{\"name\":\"GUARDFAM\",\"atcPrefixes\":[\"J01CA\"]}]}";

	private final List<File> created = new ArrayList<File>();

	@AfterEach
	public void deleteCreatedFiles() {
		for (int i = created.size() - 1; i >= 0; i--) {
			created.get(i).delete();
		}
		created.clear();
	}

	private static CrossReactivityGroupsLoad loadWithGroupsFileAt(String path) {
		Context.getAdministrationService().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		Context.getAdministrationService().setGlobalProperty(
				DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH, path);
		return new DrugReferenceService().getCrossReactivityLoadStatus();
	}

	private static void assertNotRead(CrossReactivityGroupsLoad status, String path) {
		assertNotEquals(ReferenceDataFiles.APPDATA_ORIGIN_PREFIX + path, status.getOrigin(),
				"the file the path names was read");
		assertTrue(DrugReferenceTestSupport.rulesOf(status.getFindings())
				.contains(DrugReferenceValidity.CONFIGURED_DATA_FILE_NOT_READ),
				"a file the operator named and the guard refused is reported as not read. Findings were: "
						+ status.getFindings());
	}

	/**
	 * Loads with the groups file at {@code path}, and asserts it was refused with the line an operator reads for it.
	 */
	private static void assertRefusedWith(String path, String message) {
		try (LogCapture capture = LogCapture.on(DrugReferenceTestSupport.REFERENCE_LOGGER)) {
			assertNotRead(loadWithGroupsFileAt(path), path);

			assertTrue(capture.messagesAt(Level.INFO).toString().contains("'" + path + "' not available (" + message
					+ DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH + ")"),
					"the line an operator reads gives the refusal's message. Captured: " + capture.describeAll());
		}
	}

	private static Path appData() throws IOException {
		return new File(OpenmrsUtil.getApplicationDataDirectory()).getCanonicalFile().toPath();
	}

	/**
	 * A link at {@code chartsearchai/<name>} in the application data directory to {@code target}, holding the one-group
	 * dataset as {@code groups.json}; the case is skipped where the file system cannot make a link.
	 *
	 * @return the path a setting names the dataset by, through the link
	 */
	private String linkedDataset(String name, Path target) throws IOException {
		Files.createDirectories(target);
		created.add(target.toFile());
		Path file = target.resolve("groups.json");
		Files.write(file, ONE_GROUP.getBytes(StandardCharsets.UTF_8));
		created.add(file.toFile());
		Path dir = appData().resolve("chartsearchai");
		Files.createDirectories(dir);
		Files.deleteIfExists(dir.resolve(name));
		Path link;
		try {
			link = Files.createSymbolicLink(dir.resolve(name), target);
		}
		catch (UnsupportedOperationException | FileSystemException e) {
			Assumptions.assumeTrue(false, "this file system cannot make a link: " + e);
			throw e;
		}
		created.add(link.toFile());
		assertTrue(Files.isReadable(link.resolve("groups.json")),
				"precondition: the file is readable through the link");
		return "chartsearchai/" + name + "/groups.json";
	}

	/** The control: named without climbing, the same file is read, so a refusal below is the path's. */
	@Test
	public void theFileNamedPlainlyIsRead() throws IOException {
		String path = DrugReferenceTestSupport.writeDatasetToAppData("guard-groups.json", ONE_GROUP, created);

		CrossReactivityGroupsLoad status = loadWithGroupsFileAt(path);

		assertEquals(ReferenceDataFiles.APPDATA_ORIGIN_PREFIX + path, status.getOrigin());
		assertEquals(1, status.getGroupCount());
	}

	/** Only the {@code ..} check refuses this one: the path lands on the same file, inside the directory. */
	@Test
	public void aPathThatClimbsIsRefusedEvenWhereItLandsInside() throws IOException {
		String path = "chartsearchai/../"
				+ DrugReferenceTestSupport.writeDatasetToAppData("guard-groups.json", ONE_GROUP, created);

		assertRefusedWith(path, "Model path must not contain '..': ");
	}

	/** Only the check of where a path lands refuses this one: it names no {@code ..}, and a link leads it out. */
	@Test
	public void aPathALinkLeadsOutOfTheDirectoryIsRefused() throws IOException {
		Path outside = Files.createTempDirectory("guard-outside").toFile().getCanonicalFile().toPath();
		assertFalse(outside.startsWith(appData()), "precondition: the linked directory is outside " + appData());

		String path = linkedDataset("guard-link", outside);

		assertRefusedWith(path, "Model path must resolve to within the OpenMRS application data directory: ");
	}

	/**
	 * Only the separator in the check of where a path lands refuses this one: the directory a link leads to is beside
	 * the application data directory, and its name begins with that directory's, so its path begins with the
	 * directory's path as text.
	 */
	@Test
	public void aPathALinkLeadsToADirectoryBesideItNamedLikeItIsRefused() throws IOException {
		Path beside = appData().resolveSibling(appData().getFileName() + "-guard");
		assertTrue(beside.toString().startsWith(appData().toString()),
				"precondition: the directory beside it begins with its path as text");

		String path = linkedDataset("guard-beside", beside);

		assertRefusedWith(path, "Model path must resolve to within the OpenMRS application data directory: ");
	}

	/**
	 * Only the check that a file is there refuses this one, and it is reported in the words an operator has always
	 * read: without the check, the read itself fails and the line is a warning that the file could not be read.
	 */
	@Test
	public void aPathNamingNoFileIsReportedAsNotFound() {
		String path = "chartsearchai/guard-no-such-groups.json";

		try (LogCapture capture = LogCapture.on(DrugReferenceTestSupport.REFERENCE_LOGGER)) {
			assertNotRead(loadWithGroupsFileAt(path), path);

			String line = capture.messagesAt(Level.INFO).toString();
			assertTrue(line.contains("'" + path + "' not available (Model file not found: ")
					&& line.contains(". Set the correct relative path in "
							+ DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH + ")"),
					"the line an operator reads names the file as not found. Captured: " + capture.describeAll());
			assertFalse(capture.messagesAt(Level.WARN).toString().contains("Failed to read"),
					"a file that is not there is not a file that failed to read. Captured: " + capture.describeAll());
		}
	}
}
