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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.openmrs.module.drugsafety.DrugReference;
import org.openmrs.module.drugsafety.DrugReferenceTestSupport;

/**
 * Every dataset fixture of chartsearchai's own test-resource root parses to entries under the parser its name selects
 * (ADR Decision 856), as the drug-safety side's sweep holds of the side's: a fixture authored into a shape that parses
 * to nothing quietly disarms every test written against it. It reaches the parsers through the side's public test
 * helpers, which parse as the side's sweep does; a parser reporting a missing table returns no entry, so emptiness is
 * the whole check. The side's known-bad fixture goes through the same loop as its control.
 */
public class ChartSearchAiFixtureCorpusTest {

	/**
	 * chartsearchai's own folder of dataset fixtures in its test resources. The drugsafety module's are under
	 * {@code DerivedTierFixtureGuard.FIXTURE_DIR}, in the tests jar it publishes (ADR Decision 858).
	 */
	static final String FIXTURE_DIR = "chartsearchai-test/";

	@Test
	public void everyDatasetFixtureOfChartSearchAisParsesToEntriesUnderItsOwnParser() throws IOException {
		Path folder = ModuleSourceRoot.apiRoot().resolve("src/test/resources/" + FIXTURE_DIR);
		List<String> swept = new ArrayList<String>();
		try (DirectoryStream<Path> fixtures = Files.newDirectoryStream(folder, "*.json")) {
			for (Path fixture : fixtures) {
				swept.add(FIXTURE_DIR + fixture.getFileName());
			}
		}
		assertFalse(swept.isEmpty(), "expected chartsearchai's test fixtures, and found none in " + folder);
		Collections.sort(swept);
		swept.add(DrugReferenceTestSupport.DDI_NO_INTERACTIONS_TABLE);

		List<String> checked = new ArrayList<String>();
		List<String> unrecognized = new ArrayList<String>();
		List<String> unusable = new ArrayList<String>();
		for (String fixture : swept) {
			String name = fixture.substring(fixture.lastIndexOf('/') + 1);
			List<DrugReference> parsed;
			if (name.startsWith("ddi-")) {
				parsed = DrugReferenceTestSupport.ddiFixtureEntries(fixture);
			} else if (name.startsWith("drug-reference-")) {
				parsed = DrugReferenceTestSupport.fixtureEntries(fixture);
			} else {
				unrecognized.add(name);
				continue;
			}
			checked.add(fixture);
			if (parsed.isEmpty()) {
				unusable.add(fixture);
			}
		}
		assertEquals("[]", unrecognized.toString(), "a fixture whose name selects no parser is not swept: name it ddi- or "
				+ "drug-reference- for the parser that reads it");
		assertEquals(swept, checked, "the sweep must check every listed fixture and the known-bad one");
		assertEquals(Collections.singletonList(DrugReferenceTestSupport.DDI_NO_INTERACTIONS_TABLE), unusable,
			"every fixture must parse to entries under the parser its name selects, and only the known-bad one must not");
	}

	/**
	 * An ATC fixture is read by the side's ATC parser alone, which publishes no form a test of chartsearchai's could sweep
	 * a file of its own with, so the ATC folder the side's sweep parses is the side's alone (ADR Decision 856):
	 * chartsearchai's root holds none. A {@code .tsv} outside an ATC folder is swept by neither, as on main.
	 */
	@Test
	public void chartSearchAisRootHoldsNoAtcFolder() {
		Path atc = ModuleSourceRoot.apiRoot().resolve("src/test/resources")
				.resolve(Paths.get(DrugReferenceTestSupport.ATC_SAMPLE).getParent());
		assertFalse(Files.exists(atc), "an ATC fixture goes in the drugsafety module's test resources, where "
				+ "its sweep parses it; no sweep reads " + atc);
	}
}
