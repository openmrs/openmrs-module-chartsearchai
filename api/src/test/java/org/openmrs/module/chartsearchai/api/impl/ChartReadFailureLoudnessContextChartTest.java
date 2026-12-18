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
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.reference.ChartReadFailureLoudnessContextTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.util.PrivilegeConstants;

/**
 * chartsearchai's case of the failed chart read {@code ChartReadFailureLoudnessContextTest} describes: the
 * verdict survives a pass that fails after the read (issue
 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/247">#247</a> item 1).
 *
 * <p>It reaches the seam it needs, a {@code DrugReferenceService} whose source throws, through the side's
 * {@code DrugReferenceTestSupport.serviceOver}, public since the move of ADR Decision 849.
 */
public class ChartReadFailureLoudnessContextChartTest extends ChartReadFailureLoudnessContextTestSupport {

	/**
	 * A pass that fails AFTER reading the chart still states what it read.
	 *
	 * <p>{@code DrugReferenceInjector.inject} records the verdict as soon as the context exists and
	 * before {@code injectRecords} runs, and its javadoc asserts exactly this property. Nothing
	 * pinned it: moving the record below {@code injectRecords} leaves the whole build green, and
	 * silently turns {@code FALSE} into {@code null} in the one arrangement that matters — an
	 * unreadable chart on a pass that then throws, which is what the surrounding
	 * {@code catch (RuntimeException)} exists for. {@code null} there would say "nobody measured"
	 * about a read that demonstrably failed.
	 */
	@Test
	public void aPassThatThrowsAfterReadingTheChartStillStatesWhatItRead() {
		enableTheScreen();
		Patient patient = Context.getPatientService().getPatient(7);
		DrugReferenceService throwing = DrugReferenceTestSupport.serviceOver(() -> {
			throw new IllegalStateException("boom, after the chart was read");
		});
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(throwing);
		PatientChart chart = DrugReferenceChartTestSupport.oneRecordChart();

		ChartReadStatus status = new ChartReadStatus();
		DrugReferenceTestSupport.refusingPrivilege(PrivilegeConstants.GET_ALLERGIES, () -> {
			assertSame(chart, injector.inject(chart, patient, QUESTION, status),
					"precondition: the injection must have failed and degraded to the chart it was "
							+ "given, or this case is not exercising the throwing path at all");
			return null;
		});

		assertEquals(Boolean.FALSE, status.stated(),
				"the read happened and failed before the rendering threw, so the pass must still "
						+ "report the chart as unread — null here would state no measurement about a "
						+ "failure the module observed");
	}
}
