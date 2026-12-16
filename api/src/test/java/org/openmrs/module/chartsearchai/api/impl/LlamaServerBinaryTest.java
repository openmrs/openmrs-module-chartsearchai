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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The bundled llama-server reaches an install that runs an earlier version's extraction, without
 * writing where that version looks, and never displaces a binary an operator put there. Driven through
 * {@link LlamaServerBinary#resolve(File, Set, Predicate)} with the real bundled resource for this
 * platform from {@code llama-server-natives}.
 */
public class LlamaServerBinaryTest {

	/** A launch check that passes, for the tests that are not about it; the real one runs a binary. */
	private static final Predicate<File> STARTS = binary -> true;

	private static final byte[] EARLIER = "an earlier version's extraction of a published build"
			.getBytes(StandardCharsets.UTF_8);

	@TempDir
	Path appData;

	private byte[] bundled;

	/** Where every earlier version extracted, and where an operator's build goes. */
	private File shared;

	/** Where this module extracts its bundled build. */
	private File bundledBinary;

	private File started;

	@BeforeEach
	public void setUp() throws IOException {
		String resource = LlamaServerBinary.bundledResourcePath();
		try (InputStream in = LlamaServerBinary.class.getClassLoader().getResourceAsStream(resource)) {
			Assumptions.assumeTrue(in != null, "no bundled llama-server for this platform: " + resource);
			bundled = in.readAllBytes();
		}
		String name = new File(resource).getName();
		File binDir = appData.resolve("chartsearchai/bin").toFile();
		shared = new File(binDir, name);
		File buildDir = new File(new File(binDir, LlamaServerBinary.BUNDLED_DIR),
				LlamaServerBinary.sha256Hex(bundled).substring(0, 16));
		bundledBinary = new File(buildDir, name);
		started = new File(buildDir, LlamaServerBinary.STARTED_MARKER);
	}

	@Test
	public void resolve_extractsTheBundledBuildIntoAFolderOfItsOwn_onAFreshInstall() throws IOException {
		String path = LlamaServerBinary.resolve(appData.toFile());

		assertEquals(bundledBinary.getAbsolutePath(), path);
		assertArrayEquals(bundled, Files.readAllBytes(bundledBinary.toPath()));
		assertTrue(bundledBinary.canExecute());
		assertFalse(shared.exists(), "nothing is written where earlier versions of the module look");
	}

	@Test
	public void resolve_leavesAnEarlierVersionsExtractionWhereItIs_andUsesTheBundledBuild() throws IOException {
		installShared(EARLIER);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertEquals(bundledBinary.getAbsolutePath(), path, "this module's bundled build is used");
		assertArrayEquals(bundled, Files.readAllBytes(bundledBinary.toPath()));
		assertArrayEquals(EARLIER, Files.readAllBytes(shared.toPath()),
				"the earlier version, rolled back to, runs whatever it finds there with flags only its own build"
						+ " accepts (v1.1.0 exits on b8850's --mlock), so its extraction stays as it was");
		assertTrue(started.isFile(), "and the bundled build is recorded as starting on this host");
	}

	@Test
	public void resolve_usesAnOperatorsBuildAtTheSharedPath() throws IOException {
		byte[] operators = "an operator's own llama-server build".getBytes(StandardCharsets.UTF_8);
		installShared(operators);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertEquals(shared.getAbsolutePath(), path, "a build no published natives carried is an operator's");
		assertArrayEquals(operators, Files.readAllBytes(shared.toPath()));
		assertFalse(bundledBinary.getParentFile().exists(), "and the bundled build is not extracted");
	}

	@Test
	public void resolve_usesAPublishedBuildAnOperatorPinned() throws IOException {
		installShared(EARLIER);
		Files.write(LlamaServerBinary.keepFile(shared).toPath(), new byte[0]);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertEquals(shared.getAbsolutePath(), path,
				"a published build with a .keep file beside it was pinned there, and is used as it is");
		assertFalse(bundledBinary.getParentFile().exists());
	}

	@Test
	public void resolve_usesTheSharedFile_whenItIsTheBundledBuild() throws IOException {
		installShared(bundled);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(bundled), STARTS);

		assertEquals(shared.getAbsolutePath(), path, "the same bytes need no second copy");
		assertFalse(bundledBinary.getParentFile().exists());
	}

	@Test
	public void resolve_usesTheEarlierExtraction_whenTheBundledBuildDoesNotStartOnThisHost() throws IOException {
		installShared(EARLIER);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), binary -> false);

		assertEquals(shared.getAbsolutePath(), path,
				"a working binary is never given up for one this host cannot run, such as a Mac build declaring a"
						+ " newer macOS than the host's");
		assertFalse(started.exists(), "so the next start checks the bundled build again");
		assertArrayEquals(EARLIER, Files.readAllBytes(shared.toPath()));
	}

	@Test
	public void resolve_checksTheBundledBuildOnce_whileAnEarlierExtractionIsThereToFallBackOn() throws IOException {
		installShared(EARLIER);
		AtomicInteger checks = new AtomicInteger();
		Predicate<File> counting = binary -> checks.incrementAndGet() > 0;

		LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), counting);
		String second = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), counting);

		assertEquals(bundledBinary.getAbsolutePath(), second);
		assertEquals(1, checks.get(), "a Mac build spends 16 s compiling its Metal library to answer --version");
	}

	@Test
	public void resolve_extractsAgain_aBundledBuildWhoseFileNoLongerMatches() throws IOException {
		LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);
		Files.write(bundledBinary.toPath(), new byte[] { 0x7f, 'E', 'L' });

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertEquals(bundledBinary.getAbsolutePath(), path);
		assertArrayEquals(bundled, Files.readAllBytes(bundledBinary.toPath()),
				"the bundled build is checked against the bundled bytes at every start, so a file damaged or cut"
						+ " short is extracted again");
	}

	@Test
	public void resolve_extractsAgain_aBundledBuildThatLostItsExecuteBit() throws IOException {
		LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);
		Assumptions.assumeTrue(bundledBinary.setExecutable(false, false) && !bundledBinary.canExecute(),
				"this file system cannot take the execute bit off a file");

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertEquals(bundledBinary.getAbsolutePath(), path);
		assertTrue(bundledBinary.canExecute(),
				"a bundled build whose bytes are intact but which cannot be executed, as after a restore that"
						+ " dropped the mode, fails to launch, so it is extracted again");
	}

	@Test
	public void resolve_writesTheBinaryBesideItsTargetAndMovesItInPlace_overAnyLeftoverStagingFile() throws IOException {
		File staged = LlamaServerBinary.stagingFile(bundledBinary);
		Files.createDirectories(staged.toPath().getParent());
		Files.write(staged.toPath(), new byte[] { 0x7f, 'E', 'L' });

		LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertArrayEquals(bundled, Files.readAllBytes(bundledBinary.toPath()));
		assertFalse(staged.exists(), "the staged file is moved into place, not left behind");
	}

	@Test
	public void resolve_usesTheEarlierExtraction_whenTheBundledBuildCannotBeWritten() throws IOException {
		installShared(EARLIER);
		File binDir = shared.getParentFile();
		assertTrue(binDir.setWritable(false));
		try {
			Assumptions.assumeFalse(binDir.canWrite(), "this user can write a read-only directory (root?)");

			String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

			assertEquals(shared.getAbsolutePath(), path,
					"an extraction that fails leaves the module on the build it ran before, not failing to start");
			assertArrayEquals(EARLIER, Files.readAllBytes(shared.toPath()));
		}
		finally {
			binDir.setWritable(true);
		}
	}

	@Test
	public void resolve_removesTheFoldersOfOtherBundledBuilds() throws IOException {
		File other = new File(bundledBinary.getParentFile().getParentFile(), "0000000000000000");
		Files.createDirectories(other.toPath());
		Files.write(new File(other, bundledBinary.getName()).toPath(), EARLIER);

		LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), STARTS);

		assertFalse(other.exists(), "an earlier bundled build's folder is removed once this one is in use");
		assertTrue(bundledBinary.isFile());
	}

	@Test
	public void resolve_runsTheBundledBuild_toCheckItStartsOnThisHost() throws IOException {
		installShared(EARLIER);

		String path = LlamaServerBinary.resolve(appData.toFile(), published(EARLIER), LlamaServerBinary::startsOnThisHost);

		assertEquals(bundledBinary.getAbsolutePath(), path, "the real bundled build answers --version on this host");
		assertTrue(started.isFile());
	}

	@Test
	public void publishedBuilds_areTheSha256DigestsOfTheShippedList() {
		Set<String> published = LlamaServerBinary.publishedBuilds();

		assertFalse(published.isEmpty(), LlamaServerBinary.PUBLISHED_BUILDS_RESOURCE + " must load: without it every"
				+ " earlier extraction reads as an operator's build and an install never reaches the bundled one");
		for (String digest : published) {
			assertTrue(digest.matches("[0-9a-f]{64}"), "not a sha256: " + digest);
		}
	}

	@Test
	public void startsOnThisHost_isTrueOnlyForABinaryWhoseVersionExitsZeroInTime() throws IOException {
		Assumptions.assumeFalse(LlamaServerBinary.detectPlatform().equals("Windows"), "shell scripts stand in here");

		assertTrue(LlamaServerBinary.startsOnThisHost(script("ok", "exit 0"), 10_000L));
		assertFalse(LlamaServerBinary.startsOnThisHost(script("refused", "exit 3"), 10_000L),
				"a build dyld or the loader refuses exits non-zero");
		assertFalse(LlamaServerBinary.startsOnThisHost(script("hangs", "sleep 30"), 500L),
				"one still running at the deadline is killed and does not count as starting");
		File junk = appData.resolve("junk").toFile();
		Files.write(junk.toPath(), "not an executable".getBytes(StandardCharsets.UTF_8));
		assertTrue(junk.setExecutable(true));
		assertFalse(LlamaServerBinary.startsOnThisHost(junk, 10_000L), "nor does a file that cannot be run");
	}

	@Test
	public void stagingFile_keepsAWindowsBinarysExtensionLast() {
		assertEquals("llama-server.extracting",
				LlamaServerBinary.stagingFile(new File("bin", "llama-server")).getName());
		assertEquals("llama-server.extracting.exe",
				LlamaServerBinary.stagingFile(new File("bin", "llama-server.exe")).getName());
	}

	@Test
	public void keepFile_isNamedWithoutAWindowsBinarysExtension() {
		assertEquals("llama-server.keep", LlamaServerBinary.keepFile(new File("bin", "llama-server")).getName());
		assertEquals("llama-server.keep",
				LlamaServerBinary.keepFile(new File("bin", "llama-server.exe")).getName(),
				"the README tells an operator to pin a build with llama-server.keep, on Windows too");
	}

	private static Set<String> published(byte[] content) {
		return Collections.singleton(LlamaServerBinary.sha256Hex(content));
	}

	private File script(String name, String body) throws IOException {
		File file = appData.resolve(name + ".sh").toFile();
		Files.write(file.toPath(), ("#!/bin/sh\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
		assertTrue(file.setExecutable(true));
		return file;
	}

	private void installShared(byte[] content) throws IOException {
		Files.createDirectories(shared.toPath().getParent());
		Files.write(shared.toPath(), content);
		assertTrue(shared.setExecutable(true));
	}
}
