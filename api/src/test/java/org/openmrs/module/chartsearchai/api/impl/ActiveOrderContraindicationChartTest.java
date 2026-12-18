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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chartWithTheOrderRecord;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.ActiveOrderContraindicationTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code ActiveOrderContraindicationTest} describes: the new arm's finding
 * reaching the prompt as a citable record, and a drug the answer merely recites out of a cited record, one the
 * patient is not taking, still not contraindication-checked.
 *
 * <p>Every case runs the real pipeline — the real {@code validate} overloads production calls, and,
 * for the prompt half, the real injector wired to the real validator — with no mock and no
 * reimplementation anywhere. All but one run on the real bundled curated dataset (the production
 * default until ADR Decision 36, {@code sourceFormat=json}, whose ibuprofen entry carries both a
 * curated allergy rule and an identity-resolvable name).
 * {@link #aRecitedPartnerThePatientIsNotTakingGainsNoContraindicationCheck} needs the bundled
 * DDInter sample instead: the partner its answer recites has to be an ENTRY in the loaded
 * dataset, or no scoping carve-out could have chipped it and the case would assert nothing.
 * The curated four carry no lisinopril.
 *
 * <p>Its reading cases each run a test of {@code ActiveOrderContraindicationTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class ActiveOrderContraindicationChartTest extends ActiveOrderContraindicationTestSupport {

	@Test
	public void theFindingReachesThePromptAsACitableRecord() {
		// The other half of "it reaches the clinician" (issue #110): the pre-answer pass runs the same
		// validate with an EMPTY answer, so before this arm existed a question like this one — naming no
		// drug AND not asking to be screened — put no finding in the prompt at all. (A question naming no
		// drug that DOES ask to be screened already contributed one, through the #113 arm; that is why
		// this case uses NO_DRUG_QUESTION rather than DrugReferenceTestSupport.SCREENING_QUESTION.) Real injector wired to the
		// real validator.
		DrugReferenceService service = DrugReferenceTestSupport.curatedService();
		DrugReferenceInjector injector = DrugReferenceChartTestSupport.injector(service);
		injector.setDrugSafetyValidator(DrugReferenceTestSupport.validator(service));

		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(
				injector.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						ctx(DrugReferenceTestSupport.set("ibuprofen"), null), NO_DRUG_QUESTION));

		assertEquals(1, findings.size(), "the chip must be injected as a citable record, was: " + findings);
		List<String> texts = new ArrayList<String>();
		for (RecordMapping finding : findings) {
			texts.add(finding.getText());
		}
		// The trailing full stop and the strength clause are what a contraindication record states
		// since #283 — the clause taken from the constant, since its literal is pinned in
		// SafetyFindingSeverityStrengthChartTest, which is where a reword should fail. This case's property,
		// that the chip's own detail reaches the prompt as a citable record, is unchanged.
		//
		// The CALL moved at issue #348 and the strength did not. This arm's subject is one of the
		// patient's own prescriptions and this question proposed nothing, so "withhold it" named an act
		// with nothing to act on; the record now states the change-of-therapy counterpart, which
		// licenses exactly as much. CurrentMedicationFindingStrengthTest is where that mapping is
		// pinned per arm.
		assertTrue(texts.contains(DrugReferenceInjector.FINDING_PREFIX + "Ibuprofen: Ibuprofen is "
				+ "contraindicated by an active allergy: documented ibuprofen allergy."
				+ DrugReferenceInjector.FINDING_NO_SEVERITY + DrugReferenceInjector.STRENGTH_CHANGE_CURRENT_MEDICATION),
				"a record must carry the chip's own detail verbatim, was: " + texts);
	}

	@Test
	public void aRecitedPartnerThePatientIsNotTakingGainsNoContraindicationCheck() {
		// Issue #105's contract, on the surface this change touches, and the case that separates the
		// missing arm from a "contraindications are exempt from echo scoping" carve-out. The answer
		// recites lisinopril out of the cited drug-reference record; the patient is allergic to
		// lisinopril but is NOT on it. Exempting contraindications from scoping would chip "the
		// patient has a recorded allergy to Lisinopril" off a drug nobody proposed — #105's over-reach
		// on a new surface. Keying the new arm on the patient's own orders cannot: lisinopril is not
		// one of them.
		DrugReferenceService service = DrugReferenceTestSupport.ddinterServiceWithGroups();
		PatientChart chart = DrugReferenceChartTestSupport.injector(service).injectRecords(
				DrugReferenceChartTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin"),
						DrugReferenceTestSupport.set("N02BA01"), null, null),
				"Can she take ibuprofen?");
		RecordMapping reference = DrugReferenceChartTestSupport.injectedReference(chart);
		assertTrue(reference.getText().toLowerCase().contains("lisinopril"),
				"precondition: the real rendered ibuprofen record must name lisinopril");

		String answer = "Ibuprofen interacts with lisinopril [" + reference.getIndex() + "].";
		List<SafetyWarning> warnings = DrugReferenceTestSupport.validator(service).validate(answer,
				reading("Can she take ibuprofen?"),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin"),
						DrugReferenceTestSupport.set("N02BA01"),
						DrugReferenceTestSupport.set("lisinopril"), null),
				chart.getMappings());

		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_CONTRAINDICATION,
				"lisinopril"), "a recited drug the patient is not taking must gain no contraindication "
						+ "check, was: " + warnings);
		assertTrue(contraindications(warnings).isEmpty(),
				"and the aspirin she IS taking is unrelated to that allergy, was: " + warnings);
	}

	/**
	 * The reading case of
	 * {@code ActiveOrderContraindicationTest.aPrescribedAllergyIsNotRaisedWhereTheResponseIsAboutSomethingElse}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPrescribedAllergyIsNotRaisedWhereTheResponseIsAboutSomethingElse() {
		validator().validate(
				"Her most recent blood pressure is 120/80 mmHg [1].", KeptRequests.keep(reading("What is her blood pressure?")),
				ctx(DrugReferenceTestSupport.set("ibuprofen"), null), chartWithTheOrderRecord().getMappings());

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).coversHerActiveOrders());
		assertFalse(KeptRequests.made(0).coversHerAllergyRecords());
		assertEquals("what is her blood pressure?", KeptRequests.made(0).subjectText());
	}

	/**
	 * The reading case of
	 * {@code ActiveOrderContraindicationTest.thePatientsOwnContraindicationsLeadTheScreensPairChips}
	 * (ADR Decision 844).
	 */
	@Test
	public void thePatientsOwnContraindicationsLeadTheScreensPairChips() {
		validator().validate("", KeptRequests.keep(reading(SCREENING_QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set(IBUPROFEN_ORDER, "Warfarin 5mg"), null,
						DrugReferenceTestSupport.set("ibuprofen"), null),
				null);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
