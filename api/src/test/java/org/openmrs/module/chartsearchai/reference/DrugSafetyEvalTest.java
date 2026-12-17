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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Data-driven eval for the post-LLM drug-safety validator. Loads
 * {@code evals/drug-reference/drug-safety-eval.json} and runs each case through the
 * real {@link DrugSafetyValidator} over the real bundled CURATED dataset. Model-free — it
 * exercises the deterministic post-check, so it runs in CI without the LLM. Its own
 * small POJO parses the dataset, leaving the shared {@code EvalCase}/{@code EvalDataset}
 * harness untouched.
 *
 * <p>Curated, and pinned there rather than following the default format, because these cases specify
 * the validator's ARMS — including the two that need data only a hand-authored dataset publishes: a
 * dose ceiling and a hand-authored allergy/condition rule. The shipped default is the DDInter
 * knowledge base (ADR Decision 36), which publishes neither, so running the eval over it would fail
 * four cases for a reason that is not the validator's, and relaxing those four to match would delete
 * the only specification those arms have.
 */
public class DrugSafetyEvalTest extends DrugSafetyEvalTestSupport {

	@Test
	public void datasetLoads() {
		assertTrue(dataset().cases != null && !dataset().cases.isEmpty(), "eval dataset should have cases");
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@MethodSource("cases")
	public void drugSafety_perCase(String id, EvalCase c) {
		DrugSafetyValidator validator = new DrugSafetyValidator();
		validator.setDrugReferenceService(DrugReferenceTestSupport.curatedService());

		PatientClinicalContext ctx = new PatientClinicalContext(c.ageYears, c.weightKg,
				toSet(c.activeDrugs), toSet(c.activeDrugAtcCodes),
				toSet(c.allergies), toSet(c.conditions));

		SafetyCheckRequest.Maker request = c.proposes ? asked(c.question).proposing() : asked(c.question);
		List<SafetyWarning> warnings = validator.validate(c.answer, request, ctx);
		Set<String> types = new HashSet<String>();
		for (SafetyWarning w : warnings) {
			types.add(w.getType());
		}

		Set<String> expected = toSet(c.expectWarningTypes);
		for (String type : expected) {
			assertTrue(types.contains(type),
					id + ": expected a '" + type + "' warning but got " + types);
		}
		if (expected.isEmpty()) {
			assertTrue(warnings.isEmpty(), id + ": expected no warnings but got " + warnings);
		}
	}
}
