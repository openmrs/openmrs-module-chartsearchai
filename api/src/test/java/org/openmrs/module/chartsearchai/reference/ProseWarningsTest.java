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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

/**
 * Prose {@code warnings} on a curated entry: free-text safety warnings (e.g. the
 * Reye-syndrome caution that motivated them) that render into the injected,
 * citable reference record so the LLM can ground and cite them. Display-only —
 * they carry no matchable token, so the validator does not fire on them; the
 * deterministic checks stay with the structured rule fields.
 *
 * <p>Tests parse a fixture through the real {@link JsonDrugReferenceSource#parse}
 * parser — the exact production path an operator's extended dataset takes.
 */
public class ProseWarningsTest extends ProseWarningsTestSupport {

	@Test
	public void warningsParseFromTheJsonSchema() throws IOException {
		DrugReference aspirin = fixtureEntries().get(0);
		assertFalse(aspirin.getWarnings().isEmpty(), "the fixture entry's warnings should parse");
		assertTrue(aspirin.getWarnings().get(0).contains("Reye"),
				"the parsed warning text should survive verbatim");
	}
}
