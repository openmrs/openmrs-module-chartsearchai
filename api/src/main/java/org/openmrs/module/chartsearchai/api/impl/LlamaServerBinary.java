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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openmrs.util.OpenmrsUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Locates the {@code llama-server} native binary for the current platform and architecture. An
 * operator's own build at {@code <appdata>/chartsearchai/bin/llama-server} is used as it is;
 * otherwise this module's bundled build is extracted (with any sibling shared libraries listed in
 * {@code libs.txt}) from the module's JAR resources into a folder of its own under
 * {@code chartsearchai/bin/bundled}; see {@link #resolve(File, Set, Predicate)}.
 *
 * <p>Resource layout under {@code llama-server/<Platform>/<Arch>/}:
 * the binary itself ({@code llama-server} or {@code llama-server.exe})
 * plus a {@code libs.txt} manifest naming the shared libraries to
 * extract alongside it.</p>
 */
final class LlamaServerBinary {

	private LlamaServerBinary() {
	}

	private static final Logger log = LoggerFactory.getLogger(LlamaServerBinary.class);

	/** The folder under {@code chartsearchai/bin} holding one folder per bundled build this module extracted. */
	static final String BUNDLED_DIR = "bundled";

	/** Suffix of the file each extracted file is written to before it is moved into place. */
	static final String STAGING_SUFFIX = ".extracting";

	/**
	 * Suffix of the file beside {@code chartsearchai/bin/llama-server} by which an operator keeps a build
	 * this module's natives published in use there, to pin it, rather than have it read as an earlier
	 * version's extraction. Named by {@link #keepFile}.
	 */
	static final String KEEP_SUFFIX = ".keep";

	/** Written in a bundled build's folder once that build has started on this host. */
	static final String STARTED_MARKER = ".started";

	/**
	 * The classpath list of every binary the natives published while the module extracted to
	 * {@code chartsearchai/bin/llama-server}, one sha256 at the start of each line; its header says where
	 * the digests come from.
	 */
	static final String PUBLISHED_BUILDS_RESOURCE = "chartsearchai/llama-server-published-builds.sha256";

	/** How long {@link #startsOnThisHost(File)} waits; a Mac build compiles its Metal library first, 16 s measured. */
	static final long LAUNCH_CHECK_MILLIS = 120_000L;

	private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

	/**
	 * The digests in {@link #PUBLISHED_BUILDS_RESOURCE}: each a binary an earlier version of this module
	 * could have extracted to {@code chartsearchai/bin/llama-server}. Empty, with a warning, when the
	 * list cannot be read, which leaves every binary there read as an operator's.
	 */
	static Set<String> publishedBuilds() {
		try (InputStream in = LlamaServerBinary.class.getClassLoader().getResourceAsStream(PUBLISHED_BUILDS_RESOURCE)) {
			if (in == null) {
				log.warn("{} is missing, so no earlier extraction can be recognised", PUBLISHED_BUILDS_RESOURCE);
				return Collections.emptySet();
			}
			Set<String> digests = new HashSet<String>();
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				String trimmed = line.trim();
				if (trimmed.isEmpty() || trimmed.startsWith("#")) {
					continue;
				}
				String digest = trimmed.split("\\s+")[0];
				if (SHA256_HEX.matcher(digest).matches()) {
					digests.add(digest);
				}
				else {
					log.warn("Skipping a line of {} that does not start with a sha256: {}", PUBLISHED_BUILDS_RESOURCE,
							trimmed);
				}
			}
			return Collections.unmodifiableSet(digests);
		}
		catch (IOException e) {
			log.warn("Could not read {}, so no earlier extraction can be recognised: {}", PUBLISHED_BUILDS_RESOURCE,
					e.getMessage());
			return Collections.emptySet();
		}
	}

	/**
	 * Returns the absolute path to the executable {@code llama-server} binary under the application
	 * data directory: an operator's own build, or this module's bundled build, extracted when needed.
	 */
	static String resolve() {
		return resolve(new File(OpenmrsUtil.getApplicationDataDirectory()));
	}

	/**
	 * As {@link #resolve()}, under {@code appDataDir}, with the builds the natives published
	 * ({@link #publishedBuilds()}) and the real {@link #startsOnThisHost(File)}.
	 */
	static String resolve(File appDataDir) {
		return resolve(appDataDir, publishedBuilds(), LlamaServerBinary::startsOnThisHost);
	}

	/**
	 * As {@link #resolve()}, under {@code appDataDir}.
	 *
	 * <p>{@code chartsearchai/bin/llama-server} is where every earlier version of this module extracted its
	 * bundled build and kept using whatever it found, and where an operator puts their own build (Decision
	 * 107). This method never writes there. An executable there is used as it is when it is an operator's:
	 * not one of {@code publishedBuilds}, or one with a {@link #KEEP_SUFFIX} file beside it, which pins it.
	 * One of {@code publishedBuilds} without that file is an earlier version's extraction: it is left in
	 * place, because that version, rolled back to, runs it again with flags only that build accepts, and
	 * this module's bundled build is used instead.
	 *
	 * <p>The bundled build is extracted into {@code chartsearchai/bin/bundled/<its sha256's first 16 hex digits>},
	 * and checked against the bundled bytes at every start, so a file damaged or cut short, or one that lost its
	 * execute bit, is extracted again. While an earlier version's extraction is there to fall back on, the bundled
	 * build must first pass {@code startsOnThisHost}, once ({@link #STARTED_MARKER}): a build this host cannot
	 * run, such as a Mac binary declaring a newer macOS than the host's, which dyld refuses, leaves the earlier
	 * extraction in use, and is checked again at the next start. Folders of other bundled builds are removed once
	 * this one is chosen. ADR Decision 827.
	 */
	static String resolve(File appDataDir, Set<String> publishedBuilds, Predicate<File> startsOnThisHost) {
		String platform = detectPlatform();
		String resource = bundledResourcePath();
		String resourceDir = resource.substring(0, resource.lastIndexOf('/') + 1);
		String binaryName = resource.substring(resourceDir.length());
		File binDir = new File(appDataDir, "chartsearchai/bin");
		File shared = new File(binDir, binaryName);
		byte[] bundled = readBundled(resource);

		File earlierExtraction = null;
		if (shared.isFile() && shared.canExecute()) {
			if (bundled == null) {
				log.info("Using existing llama-server at {}", shared.getAbsolutePath());
				return shared.getAbsolutePath();
			}
			String sharedSha = sha256OrNull(shared);
			if (sharedSha == null) {
				log.info("Using existing llama-server at {}, which cannot be read to tell whose build it is",
						shared.getAbsolutePath());
				return shared.getAbsolutePath();
			}
			if (sharedSha.equals(sha256Hex(bundled))) {
				log.info("Using existing llama-server at {}, which is this module's bundled build",
						shared.getAbsolutePath());
				return shared.getAbsolutePath();
			}
			if (keepFile(shared).exists() || !publishedBuilds.contains(sharedSha)) {
				log.info("Using the llama-server at {} (sha256 {}) instead of this module's bundled build",
						shared.getAbsolutePath(), abbreviated(sharedSha));
				return shared.getAbsolutePath();
			}
			earlierExtraction = shared;
		}
		else if (bundled == null) {
			throw new IllegalStateException(
					"No bundled llama-server for " + platform + "/" + detectArch()
							+ ". Place a compatible llama-server binary at "
							+ shared.getAbsolutePath());
		}

		String bundledSha = sha256Hex(bundled);
		File buildDir = new File(new File(binDir, BUNDLED_DIR), bundledSha.substring(0, 16));
		File binary = new File(buildDir, binaryName);
		File started = new File(buildDir, STARTED_MARKER);
		try {
			if (!binary.isFile() || !binary.canExecute() || !bundledSha.equals(sha256OrNull(binary))) {
				Files.deleteIfExists(started.toPath());
				extract(bundled, resourceDir, buildDir, binary, platform);
			}
		}
		catch (IOException e) {
			if (earlierExtraction == null) {
				throw new IllegalStateException("Failed to extract bundled llama-server: " + e.getMessage(), e);
			}
			log.warn("Could not extract this module's bundled llama-server to {} ({}), so the one an earlier version"
					+ " extracted at {} is used; tried again at the next start", binary.getAbsolutePath(), e.toString(),
					earlierExtraction.getAbsolutePath());
			return earlierExtraction.getAbsolutePath();
		}
		if (earlierExtraction != null && !started.isFile()) {
			if (!startsOnThisHost.test(binary)) {
				log.warn("This module's bundled llama-server at {} does not start on this host, so the one an earlier"
						+ " version extracted at {} is used; checked again at the next start", binary.getAbsolutePath(),
						earlierExtraction.getAbsolutePath());
				return earlierExtraction.getAbsolutePath();
			}
			try {
				Files.write(started.toPath(), new byte[0]);
			}
			catch (IOException e) {
				log.warn("Could not record that {} starts on this host: {}", binary.getAbsolutePath(), e.getMessage());
			}
		}
		if (earlierExtraction != null) {
			log.info("Using this module's bundled llama-server at {}; the build an earlier version extracted at {} is"
					+ " left for that version", binary.getAbsolutePath(), earlierExtraction.getAbsolutePath());
		}
		else {
			log.info("Using this module's bundled llama-server at {}", binary.getAbsolutePath());
		}
		removeOtherBundledBuilds(buildDir);
		return binary.getAbsolutePath();
	}

	/**
	 * Writes the binary to its {@link #stagingFile} beside the target, then the shared libraries, then moves
	 * the binary over its target, each file staged and moved in one step, so a start cut short leaves no
	 * truncated file where a whole one is expected.
	 */
	private static void extract(byte[] bundled, String resourceDir, File targetDir, File targetFile, String platform)
			throws IOException {
		Files.createDirectories(targetDir.toPath());
		File staged = stagingFile(targetFile);
		Files.write(staged.toPath(), bundled);
		if (!staged.setExecutable(true)) {
			throw new IOException("Could not make " + staged.getAbsolutePath() + " executable");
		}
		extractSharedLibraries(resourceDir, targetDir, platform);
		moveIntoPlace(staged, targetFile);
		log.info("Extracted bundled llama-server to {}", targetFile.getAbsolutePath());
	}

	/**
	 * Where {@code target} is written before it is moved into place: beside it, named with
	 * {@link #STAGING_SUFFIX} before any {@code .exe}.
	 */
	static File stagingFile(File target) {
		String name = target.getName();
		int end = name.toLowerCase(Locale.ROOT).endsWith(".exe") ? name.length() - 4 : name.length();
		return new File(target.getParentFile(), name.substring(0, end) + STAGING_SUFFIX + name.substring(end));
	}

	/**
	 * The file by which an operator pins {@code binary}: beside it, named with {@link #KEEP_SUFFIX} in place
	 * of any {@code .exe}, so it is {@code llama-server.keep} on every platform.
	 */
	static File keepFile(File binary) {
		String name = binary.getName();
		int end = name.toLowerCase(Locale.ROOT).endsWith(".exe") ? name.length() - 4 : name.length();
		return new File(binary.getParentFile(), name.substring(0, end) + KEEP_SUFFIX);
	}

	/** Moves {@code staged} over {@code target} atomically, or as one rename where the file system cannot. */
	private static void moveIntoPlace(File staged, File target) throws IOException {
		try {
			Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE);
		}
		catch (AtomicMoveNotSupportedException e) {
			Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/** Removes the folders of bundled builds other than {@code keep}; a folder that cannot be removed is left. */
	private static void removeOtherBundledBuilds(File keep) {
		File[] builds = keep.getParentFile().listFiles(File::isDirectory);
		if (builds == null) {
			return;
		}
		for (File build : builds) {
			if (build.equals(keep)) {
				continue;
			}
			try (Stream<Path> walk = Files.walk(build.toPath())) {
				List<Path> paths = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
				for (Path path : paths) {
					Files.deleteIfExists(path);
				}
			}
			catch (IOException e) {
				log.debug("Could not remove the earlier bundled build at {}: {}", build.getAbsolutePath(), e.getMessage());
			}
		}
	}

	/** Whether {@code binary --version} exits 0 within {@link #LAUNCH_CHECK_MILLIS}. */
	static boolean startsOnThisHost(File binary) {
		return startsOnThisHost(binary, LAUNCH_CHECK_MILLIS);
	}

	/**
	 * Whether {@code binary --version} exits 0 within {@code timeoutMillis}: false for a build this host
	 * cannot load (dyld refusing a newer macOS than the host's, a missing library), for one that exits
	 * otherwise, and for one still running at the deadline, which is then killed. Its output is discarded.
	 */
	static boolean startsOnThisHost(File binary, long timeoutMillis) {
		ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath(), "--version");
		pb.redirectErrorStream(true);
		pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
		Process process = null;
		try {
			process = pb.start();
			if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
				log.warn("{} --version was still running after {} ms", binary.getAbsolutePath(), timeoutMillis);
				return false;
			}
			int exit = process.exitValue();
			if (exit != 0) {
				log.warn("{} --version exited {}", binary.getAbsolutePath(), exit);
			}
			return exit == 0;
		}
		catch (IOException e) {
			log.warn("{} --version could not be run: {}", binary.getAbsolutePath(), e.getMessage());
			return false;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
		finally {
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	/** The first twelve hex digits of a sha256, enough to tell two builds apart in a log line. */
	private static String abbreviated(String sha) {
		return sha.length() > 12 ? sha.substring(0, 12) : sha;
	}

	/**
	 * The identity of the binary at {@code file}, for keying what that build saves: the sha256 of its
	 * content, or, when it cannot be read, its path, length and last-modified time. Never throws.
	 */
	static String buildIdentity(File file) {
		try {
			return sha256Hex(Files.readAllBytes(file.toPath()));
		}
		catch (IOException | RuntimeException e) {
			return file.getAbsolutePath() + " " + file.length() + " " + file.lastModified();
		}
	}

	/** The classpath resource holding this platform's bundled binary. */
	static String bundledResourcePath() {
		String platform = detectPlatform();
		String binaryName = platform.equals("Windows") ? "llama-server.exe" : "llama-server";
		return "llama-server/" + platform + "/" + detectArch() + "/" + binaryName;
	}

	/** Lower-case hex sha256 of {@code content}. */
	static String sha256Hex(byte[] content) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
			StringBuilder hex = new StringBuilder(digest.length * 2);
			for (byte b : digest) {
				hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
			}
			return hex.toString();
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}

	/** The sha256 of the file at {@code file}, or null when it cannot be read. */
	private static String sha256OrNull(File file) {
		try {
			return sha256Hex(Files.readAllBytes(file.toPath()));
		}
		catch (IOException e) {
			return null;
		}
	}

	/** The bundled binary's bytes, or null when this platform has none. */
	private static byte[] readBundled(String resource) {
		try (InputStream is = LlamaServerBinary.class.getClassLoader().getResourceAsStream(resource)) {
			return is == null ? null : is.readAllBytes();
		}
		catch (IOException e) {
			throw new IllegalStateException("Failed to read the bundled llama-server: " + e.getMessage(), e);
		}
	}

	private static void extractSharedLibraries(String resourceDir, File targetDir, String platform) {
		String libListResource = resourceDir + "libs.txt";
		try (InputStream libList = LlamaServerBinary.class.getClassLoader()
				.getResourceAsStream(libListResource)) {
			if (libList == null) {
				log.warn("No libs.txt found at {}; shared libraries may be missing", libListResource);
				return;
			}
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(libList, StandardCharsets.UTF_8))) {
				String libName;
				while ((libName = reader.readLine()) != null) {
					libName = libName.trim();
					if (libName.isEmpty()) {
						continue;
					}
					try (InputStream libStream = LlamaServerBinary.class.getClassLoader()
							.getResourceAsStream(resourceDir + libName)) {
						if (libStream == null) {
							log.warn("Listed library {} not found in resources", libName);
							continue;
						}
						File libFile = new File(targetDir, libName);
						File staged = new File(targetDir, libName + STAGING_SUFFIX);
						Files.copy(libStream, staged.toPath(), StandardCopyOption.REPLACE_EXISTING);
						if (!platform.equals("Windows")) {
							staged.setExecutable(true);
						}
						moveIntoPlace(staged, libFile);
						log.debug("Extracted shared library {}", libName);
					}
				}
			}
		}
		catch (IOException e) {
			log.warn("Failed to extract shared libraries: {}", e.getMessage());
		}
	}

	static String detectPlatform() {
		String osName = System.getProperty("os.name", "");
		if (osName.contains("Windows")) {
			return "Windows";
		}
		if (osName.contains("Mac") || osName.contains("Darwin")) {
			return "Mac";
		}
		return "Linux";
	}

	static String detectArch() {
		String osArch = System.getProperty("os.arch", "").toLowerCase();
		if (osArch.contains("aarch64") || osArch.contains("arm64")) {
			return "aarch64";
		}
		if (osArch.equals("x86") || osArch.equals("i386") || osArch.equals("i686")) {
			return "x86";
		}
		return "x86_64";
	}
}
