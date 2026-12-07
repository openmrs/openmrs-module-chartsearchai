/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

import org.openmrs.module.chartsearchai.reference.ApplicationDataFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves a configured model-file path against the OpenMRS application
 * data directory through the guard the drug-safety side reads its own data
 * files by, {@link ApplicationDataFile#resolve}: it rejects {@code ..},
 * confirms the resolved path stays within the data directory and that the
 * file exists (ADR Decision 833). Also strips the macOS {@code com.apple.quarantine}
 * extended attribute when present so that ONNX/llama.cpp native loaders
 * can open downloaded model files without a Gatekeeper block.
 */
final class ModelFileResolver {

	private ModelFileResolver() {
	}

	private static final Logger log = LoggerFactory.getLogger(ModelFileResolver.class);

	/**
	 * Resolves a model path relative to the OpenMRS application data directory
	 * with {@link ApplicationDataFile#resolve}, which rejects paths containing ".."
	 * to prevent path traversal and verifies the resolved path stays within the
	 * application data directory, then strips the quarantine attribute.
	 *
	 * @param relativePath the relative path from the global property (e.g. "chartsearchai/model.gguf")
	 * @param globalPropertyName the global property name, used in error messages
	 * @return the absolute path to the model file
	 * @throws IllegalStateException if the path is invalid, traverses outside the data directory,
	 *         or the file does not exist
	 */
	static String resolveModelPath(String relativePath, String globalPropertyName) {
		File modelFile = ApplicationDataFile.resolve(relativePath, globalPropertyName);
		removeQuarantineAttribute(modelFile.toPath());

		return modelFile.getAbsolutePath();
	}

	/**
	 * Removes the macOS quarantine extended attribute from a file if present.
	 * Downloaded files on macOS are tagged with {@code com.apple.quarantine},
	 * which prevents native libraries (e.g. llama.cpp, ONNX Runtime) from
	 * loading them. Uses the {@code xattr} command because Java's
	 * {@code UserDefinedFileAttributeView} only covers the {@code user.}
	 * namespace and cannot access Apple system attributes.
	 * This is a no-op on non-macOS systems.
	 */
	static void removeQuarantineAttribute(Path path) {
		if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) {
			return;
		}
		try {
			Process process = new ProcessBuilder(
					"xattr", "-d", "com.apple.quarantine", path.toString())
					.redirectErrorStream(true)
					.start();
			int exitCode = process.waitFor();
			if (exitCode == 0) {
				log.info("Removed macOS quarantine attribute from {}", path);
			}
		}
		catch (IOException | InterruptedException e) {
			log.warn("Failed to remove macOS quarantine attribute from {}: {}",
					path, e.getMessage());
		}
	}
}
