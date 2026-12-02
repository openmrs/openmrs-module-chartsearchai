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

import java.util.List;

import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.drugsafety.reference.DrugSafetyValidator;
import org.openmrs.module.drugsafety.reference.PatientClinicalContext;
import org.openmrs.module.drugsafety.reference.SafetyWarning;

/**
 * The injector's package-private test seams, for the tests in the drug-safety screen's package that drive the screen
 * through this module's injector as well. A test whose subject is the injector is declared in this package and reaches the
 * seams itself (ADR Decision 800).
 *
 * <p>The counterpart of {@code org.openmrs.module.drugsafety.reference.DrugSafetyTestSeams}, which carries the screen's
 * seams the other way. Each member is the seam and nothing more, so what a seam means is on the seam and is not restated
 * here, and it carries only the seams a test in that other package reaches.
 */
public final class DrugReferenceInjectorTestSeams {

	/** @see DrugReferenceInjector#FINDING_NO_SEVERITY */
	public static final String FINDING_NO_SEVERITY = DrugReferenceInjector.FINDING_NO_SEVERITY;

	/** @see DrugReferenceInjector#FINDING_CHART_ORDER_LEAD */
	public static final String FINDING_CHART_ORDER_LEAD = DrugReferenceInjector.FINDING_CHART_ORDER_LEAD;

	private DrugReferenceInjectorTestSeams() {
	}

	/** @see DrugReferenceInjector#setDrugSafetyValidator(DrugSafetyValidator) */
	public static void setDrugSafetyValidator(DrugReferenceInjector injector, DrugSafetyValidator validator) {
		injector.setDrugSafetyValidator(validator);
	}

	/** @see DrugReferenceInjector#injectRecords(PatientChart, PatientClinicalContext, String) */
	public static PatientChart injectRecords(DrugReferenceInjector injector, PatientChart chart,
			PatientClinicalContext rawContext, String question) {
		return injector.injectRecords(chart, rawContext, question);
	}

	/** @see DrugReferenceInjector#preAnswerFindings(PatientClinicalContext, String) */
	public static List<SafetyWarning> preAnswerFindings(DrugReferenceInjector injector, PatientClinicalContext context,
			String question) {
		return injector.preAnswerFindings(context, question);
	}
}
