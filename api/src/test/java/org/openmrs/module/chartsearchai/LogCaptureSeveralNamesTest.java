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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * A {@link LogCapture} over several logger names: what a capture of everything a pass logs needs once that pass writes
 * from more than one tree. The drug-safety screen runs inside this module's pass but logs under its own module's names
 * (ADR Decision 800), so a capture of this module's root alone receives nothing from it, and a negative asserted over that
 * capture says nothing about the screen.
 *
 * <p>It logs through real SLF4J loggers, as {@link LogCaptureRestorationTest} does and for its reason: what is asserted
 * is the relation between a capture and log4j's own configuration.
 */
public class LogCaptureSeveralNamesTest {

	private static final String ROOT = "org.openmrs.module.chartsearchai.logcaptureseveralnamestest";

	private static final String FIRST = ROOT + ".first";

	private static final String SECOND = ROOT + ".second";

	/** A tree beside the two named ones, which a capture of those two must not reach. */
	private static final String BESIDE = ROOT + ".beside";

	@Test
	public void aCaptureOverSeveralNamesReceivesEachEventBeneathThemOnceAndNothingBesideThem() {
		try (LogCapture capture = LogCapture.on(Arrays.asList(FIRST, SECOND), Level.DEBUG)) {
			LoggerFactory.getLogger(FIRST + ".Subject").debug("a DEBUG from beneath the first name");
			LoggerFactory.getLogger(SECOND + ".Subject").debug("a DEBUG from beneath the second name");
			LoggerFactory.getLogger(BESIDE + ".Subject").warn("a WARN from beside both names");

			assertEquals(Arrays.asList("a DEBUG from beneath the first name", "a DEBUG from beneath the second name"),
					capture.messagesAt(Level.DEBUG),
					"each named tree must reach the capture at the level it was opened at, and each event once");
			assertFalse(capture.hasEventAtOrAbove(Level.WARN),
					"a tree neither name covers must not reach the capture. Captured: " + capture.describeAll());
		}
	}

	@Test
	public void aClosedCaptureOverSeveralNamesLeavesNoLevelPinnedOnAnyOfThem() {
		try (LogCapture both = LogCapture.on(Arrays.asList(FIRST, SECOND))) {
			LoggerFactory.getLogger(SECOND).warn("a WARN from the second name");
			assertTrue(both.hasEventAtOrAbove(Level.WARN),
					"precondition: the capture over both names works at all. Captured: " + both.describeAll());
		}
		// LogCaptureRestorationTest's mechanism, for each name: a config left installed on either at INFO would filter
		// that name's DEBUG before the appender of a capture of their common root.
		try (LogCapture wholeRoot = LogCapture.on(ROOT, Level.DEBUG)) {
			LoggerFactory.getLogger(FIRST).debug("a DEBUG from the first name");
			LoggerFactory.getLogger(SECOND).debug("a DEBUG from the second name");

			assertEquals(Arrays.asList("a DEBUG from the first name", "a DEBUG from the second name"),
					wholeRoot.messagesAt(Level.DEBUG),
					"a closed capture over several names must leave no level pinned on any of them");
		}
	}

	@Test
	public void namesNoneOfOrOneBeneathAnotherAreRefusedBeforeAnyIsRaised() {
		assertThrows(IllegalArgumentException.class, () -> LogCapture.on(Collections.<String> emptyList()),
				"a capture over no name receives nothing, so every negative asserted over it passes vacuously");
		assertThrows(IllegalArgumentException.class, () -> LogCapture.on(Arrays.asList(FIRST, FIRST + ".Subject")),
				"an event beneath both names would reach the capture twice");

		try (LogCapture wholeRoot = LogCapture.on(ROOT, Level.DEBUG)) {
			LoggerFactory.getLogger(FIRST).debug("a DEBUG from the first name after the refusals");

			assertEquals(Collections.singletonList("a DEBUG from the first name after the refusals"),
					wholeRoot.messagesAt(Level.DEBUG), "a refused capture must have raised no level before refusing");
		}
	}
}
