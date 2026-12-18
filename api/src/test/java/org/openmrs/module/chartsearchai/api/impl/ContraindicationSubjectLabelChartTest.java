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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.ContraindicationSubjectLabelTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;

/**
 * chartsearchai's reading cases of {@code ContraindicationSubjectLabelTest}: each runs one of its tests as that test
 * runs, and asserts what the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ContraindicationSubjectLabelChartTest extends ContraindicationSubjectLabelTestSupport {

	/**
	 * The reading case of {@code ContraindicationSubjectLabelTest.bothArmsNameOneSubstanceOneWay} (ADR Decision 844).
	 */
	@Test
	public void bothArmsNameOneSubstanceOneWay() throws IOException {
		fixtureValidator().validate("", KeptRequests.keep(reading(QUESTION)),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Lorazepam"), null,
						DrugReferenceTestSupport.set("Procaine"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code ContraindicationSubjectLabelTest.theOrderDrivenArmNamesTheSubstanceTheSameWay}
	 * (ADR Decision 844).
	 */
	@Test
	public void theOrderDrivenArmNamesTheSubstanceTheSameWay() throws IOException {
		fixtureValidator().validate("", KeptRequests.keep(reading(NO_DRUG_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Chloroprocaine Injection 1%"), null,
						DrugReferenceTestSupport.set("Procaine"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code ContraindicationSubjectLabelTest.aChartedRouteVariantIsNotRenamedByTheFold}
	 * (ADR Decision 844).
	 */
	@Test
	public void aChartedRouteVariantIsNotRenamedByTheFold() throws IOException {
		fixtureValidator().validate("", KeptRequests.keep(reading(NO_DRUG_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Chloroprocaine (ophthalmic)"), null,
						DrugReferenceTestSupport.set("Procaine"), null));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
