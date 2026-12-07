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

import java.io.File;
import java.io.IOException;

import org.openmrs.util.OpenmrsUtil;

/**
 * The guard on a file an operator names by a path relative to the OpenMRS application data directory: the path must
 * name something that is there inside that directory, so that a setting cannot point a reader at any other file the
 * server can open.
 * The drug-safety side reads its data files through it, and so does a module that resolves files of its own the same
 * way, which is why it is written once (ADR Decision 833).
 */
public final class ApplicationDataFile {

	private ApplicationDataFile() {
	}

	/**
	 * @param relativePath the path a setting holds, relative to the application data directory
	 * @param globalPropertyName the setting's name, which each refusal's message names
	 * @return what the path names, refused where the path is blank, where it contains {@code ..}, even where it would
	 *         land inside, where it lands outside the directory once its links are followed, and where nothing is
	 *         there. The messages say "Model", as they always have, since both of their readers log them.
	 * @throws IllegalStateException for each refusal
	 */
	public static File resolve(String relativePath, String globalPropertyName) {
		if (relativePath == null || relativePath.trim().isEmpty()) {
			throw new IllegalStateException(
					"Model path is not configured: " + globalPropertyName);
		}
		if (relativePath.contains("..")) {
			throw new IllegalStateException(
					"Model path must not contain '..': " + globalPropertyName);
		}

		File appDataDir = new File(OpenmrsUtil.getApplicationDataDirectory());
		File modelFile = new File(appDataDir, relativePath);

		try {
			String canonicalPath = modelFile.getCanonicalPath();
			String canonicalDataDir = appDataDir.getCanonicalPath();
			if (!canonicalPath.startsWith(canonicalDataDir + File.separator)) {
				throw new IllegalStateException(
						"Model path must resolve to within the OpenMRS application data directory: "
								+ globalPropertyName);
			}
		}
		catch (IOException e) {
			throw new IllegalStateException(
					"Failed to resolve model path for " + globalPropertyName, e);
		}

		if (!modelFile.exists()) {
			throw new IllegalStateException(
					"Model file not found: " + modelFile.getAbsolutePath()
							+ ". Set the correct relative path in " + globalPropertyName);
		}
		return modelFile;
	}
}
