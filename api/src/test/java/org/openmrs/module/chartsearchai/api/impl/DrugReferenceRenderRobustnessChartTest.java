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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.reference.DrugReferenceRenderRobustnessTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the rule {@code DrugReferenceRenderRobustnessTest} describes: the citable chart line
 * the injector renders from operator-authored data.
 *
 * <p>Runs the real parser + the real injector over a deliberately mangled fixture.
 */
public class DrugReferenceRenderRobustnessChartTest extends DrugReferenceRenderRobustnessTestSupport {

	/** Separate fixture: a valid entry cannot be added to {@link #FIXTURE} without changing the
	 *  entry count {@code DrugReferenceRenderRobustnessTest#unusableEntriesAreDroppedAtParse} pins. */
	private static final String BLANK_SOURCE_FIXTURE = "chartsearchai-test/drug-reference-blank-source.json";

	private PatientChart oneRecordChart() {
		return DrugReferenceChartTestSupport.oneRecordChart();
	}

	/** The injected drug-reference mapping for {@code question}, via the real injector. */
	private RecordMapping injectedReference(DrugReferenceInjector injector, String question) {
		return DrugReferenceChartTestSupport.injectedReference(injector.injectRecords(oneRecordChart(),
				DrugReferenceTestSupport.ctx(40, null, null, null, null, null), question));
	}

	@Test
	public void nullAndBlankRuleElementsRenderBestEffortWithoutThrowing() throws IOException {
		DrugReferenceInjector injector = DrugReferenceChartTestSupport
				.injector(DrugReferenceTestSupport.serviceWith(fixtureEntries()));

		PatientChart result = injector.injectRecords(oneRecordChart(),
				DrugReferenceTestSupport.ctx(40, null, null, null, null, null),
				"is mangled safe here?");

		String injected = result.getMappings().get(1).getText();
		assertTrue(injected.contains("Real warning survives"),
				"the real warning must survive its null/blank siblings: " + injected);
		assertTrue(injected.contains("test condition"),
				"the usable contraindication rule must still render: " + injected);
		assertTrue(injected.contains("note-only interaction"),
				"an interaction with only a note must render the note: " + injected);
		assertFalse(injected.contains("null"),
				"no null element may leak the literal 'null' into the citable record: " + injected);
	}

	@Test
	public void whitespaceOnlySourceIsPublishedAsNoAttributionAndAPaddedOneArrivesTrimmed()
			throws IOException {
		// `source` used to be appended to the citable record only when non-empty, so a whitespace-only
		// operator value rendered the literal " Source:    ." into the text. Issue #117 moved it onto
		// the mapping, which changes where a bad value lands: it is now published unconditionally as a
		// citation field, so blank must coalesce to "no attribution" rather than travel to a client as
		// whitespace it would render as a visible-but-empty provenance line. Same operator-editable
		// boundary the rest of this class and DrugReferenceRenderRobustnessTest cover, on the field that boundary now reaches.
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(BLANK_SOURCE_FIXTURE)));

		RecordMapping blank = injectedReference(injector, "is blanksource safe here?");
		assertNull(blank.getSource(),
				"a whitespace-only source must publish as no attribution, not as blank text: ["
						+ blank.getSource() + "]");
		assertFalse(blank.getText().contains("Source:"),
				"and nothing may be rendered into the citable record either: " + blank.getText());

		RecordMapping padded = injectedReference(injector, "is paddedsource safe here?");
		assertEquals("WHO Padded Attribution", padded.getSource(),
				"a padded source must arrive trimmed — a client renders this verbatim beside the "
						+ "citation: [" + padded.getSource() + "]");
	}
}
