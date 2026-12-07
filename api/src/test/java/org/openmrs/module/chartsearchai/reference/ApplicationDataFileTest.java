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

import org.junit.jupiter.api.Test;

/**
 * The one check of {@link ApplicationDataFile#resolve} that neither side's load can reach with a blank string: the
 * drug-safety side trims a path and skips a blank one before resolving it, and the readers that hand the guard a model
 * path either refuse a blank one first or turn its refusal into a reason of their own. So the guard, the entry point
 * both modules call, is held to it here: {@code DataFilePathGuardContextTest} holds its other checks through the side's
 * load.
 */
public class ApplicationDataFileTest {

	private static final String SETTING = "example.dataFilePath";

	@Test
	public void aPathThatIsNullEmptyOrBlankIsRefusedAsNotConfigured() {
		for (String blank : new String[] { null, "", "   " }) {
			IllegalStateException refused = assertThrows(IllegalStateException.class,
					() -> ApplicationDataFile.resolve(blank, SETTING), "the path [" + blank + "] is refused");
			assertEquals("Model path is not configured: " + SETTING, refused.getMessage(),
					"the path [" + blank + "] is refused as not configured, naming the setting to fix");
		}
	}
}
