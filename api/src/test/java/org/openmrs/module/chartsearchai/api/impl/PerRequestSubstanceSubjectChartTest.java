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
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.JsonDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.PerRequestSubstanceSubjectTestSupport;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's cases of the defect {@code PerRequestSubstanceSubjectTest} describes: the injected record a
 * clinician can cite and the chip beside it naming one substance one way.
 *
 * <p><b>Which is not "the two passes cannot disagree", and these cases cannot see the difference.</b>
 * Each pass builds its own {@code PatientClinicalContext} from the patient, so the order rows and the
 * recorded names are a function of two chart reads separated by the LLM call;
 * {@code DrugSafetyValidator.SubstanceSubjects}' javadoc states that residue. Every case here that runs
 * the passes builds ONE context object and hands it to both — most via
 * {@link DrugReferenceTestSupport#contextNaming}, and
 * {@link #theQuestionPairArmNamesTheSubstanceAlikeAcrossBothPasses} via a plain
 * {@link DrugReferenceTestSupport#ctx} call — so what they assert is agreement given one read, never
 * agreement across two. {@code mappings} is likewise not varied by any case — it is null in the real pre-answer
 * pass and real in the chips pass, and the claim that it reaches none of the three inputs this folds is
 * reasoned from its readers rather than exercised here.
 *
 * <p>The one-substance premise is asserted by
 * {@code PerRequestSubstanceSubjectTest#theFixturePosesTheDivergenceAndSurvivesTheLoadTimeRepair} alone: break the
 * fixture's {@code substanceName} and the two headline cases below still pass, on a fixture where there is
 * then no divergence to close. They are non-vacuous because that sibling case reddens, not because they
 * check it themselves.
 *
 * <p><b>Both channels are asserted, and by the key rather than the prose.</b> The injected finding's
 * {@code resourceUuid} is {@link ChartSearchAiUtils#resourceKey} over the finding's type and drug
 * ({@code DrugReferenceInjector.injectRecords}), so comparing it against the chip's own
 * {@code resourceKey} is an EXACT equality on the one field #206 made "the substance's name in this
 * response". A containment assertion could not do it here: {@code Estrone sulfate} is a prefix of
 * {@code Estrone sulfate (topical)}, so the divergence this file exists for would pass one.
 *
 * <p>Every scenario runs the real production path — the real {@link JsonDrugReferenceSource} parse of a
 * test-classpath fixture, the real {@code injectRecords} / {@code preAnswerFindings} for the pre-answer
 * pass and the real {@code validate} for the chips pass, real question and answer strings, GP reads on
 * their no-context defaults.
 *
 * <p>Its reading cases each run a test of {@code PerRequestSubstanceSubjectTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class PerRequestSubstanceSubjectChartTest extends PerRequestSubstanceSubjectTestSupport {

	private static String keyOf(SafetyWarning warning) {
		return ChartSearchAiUtils.resourceKey(warning.getType(), warning.getDrug());
	}

	/**
	 * The property, over both channels of one request: the citable record the model READ and the chip
	 * displayed beside the answer must call one substance one thing.
	 */
	@Test
	public void theCitedFindingAndTheChipBesideTheAnswerNameOneSubstanceOneWay() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);

		PatientChart injected = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context, QUESTION);
		List<RecordMapping> findings = DrugReferenceChartTestSupport.injectedFindings(injected);
		assertEquals(1, findings.size(),
				"precondition: the pre-answer pass must inject exactly one citable finding, or this "
						+ "case asserts nothing: " + injected.getText());

		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service)
				.validate(ANSWER, reading(QUESTION), context);
		assertEquals(1, chips.size(),
				"precondition: the chips pass must raise exactly one chip: "
						+ DrugReferenceTestSupport.details(chips));
		assertEquals(SafetyWarning.TYPE_INTERACTION, chips.get(0).getType(),
				"precondition: and it must be the interaction chip the finding was rendered from");

		assertEquals(findings.get(0).getResourceUuid(), keyOf(chips.get(0)),
				"the record the model read and the chip beside the answer must key on one name for one "
						+ "substance. The finding's resourceUuid is resourceKey(type, drug), so this is "
						+ "an exact equality on the field issue #206 made 'the substance's name in this "
						+ "response' — and the chip's detail says: " + chips.get(0).getDetail());
	}

	/**
	 * The same property stated as the two PASSES rather than as the two channels: the pre-answer pass
	 * and the chips pass, both through their own production entry points, must name the substance alike.
	 * Asserted beside the case above rather than instead of it, because that one is what a clinician sees
	 * and this one is where the divergence is created.
	 */
	@Test
	public void thePreAnswerPassAndTheChipsPassNameTheSubstanceAlike() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);

		List<SafetyWarning> preAnswer = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.preAnswerFindings(context, QUESTION);
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service)
				.validate(ANSWER, reading(QUESTION), context);

		assertEquals(1, preAnswer.size(), "precondition: one pre-answer finding: "
				+ DrugReferenceTestSupport.details(preAnswer));
		assertEquals(1, chips.size(), "precondition: one chip: "
				+ DrugReferenceTestSupport.details(chips));
		assertEquals(preAnswer.get(0).getDrug(), chips.get(0).getDrug(),
				"the two passes must name one substance alike; the chips pass sees the rows the ANSWER "
						+ "puts in play and the pre-answer pass cannot, so the naming decision may not "
						+ "read them");
		assertEquals(QUALIFIED, chips.get(0).getDrug(),
				"and the name they agree on is the one the pre-answer record already published, since "
						+ "that record is in the prompt the model read by the time an answer exists");
	}

	/**
	 * Issue #236's own residue, closed by this change too — not only for the drug-in-play, dose and
	 * contraindication arms {@link #thePreAnswerPassAndTheChipsPassNameTheSubstanceAlike} covers, but for
	 * the QUESTION-PAIR arm ({@code DrugSafetyValidator.addQuestionPairInteractions}), which #236 moved
	 * onto the shared {@code SubstanceSubjects} lookup this change folds. Reproduces ADR Decision 49's own
	 * live measurement over the real shipped 19 MB knowledge base: a question naming both Kanamycin and
	 * {@code Daxibotulinumtoxina}, a brand-named row of a substance the dataset also files under
	 * {@code Botulinum toxin type A} — the two rows tie on {@code namesNoRoute} and {@code canonicalRow}
	 * elects the latter on the second rung, the row the data files the family under (issue #250).
	 * Answered with wording that names {@code Botulinum toxin type A} instead. Before issue #238,
	 * Decision 49 measured the pre-answer record and the chip printing two different names for that
	 * family; this
	 * case asserts they now print one.
	 */
	@Test
	public void theQuestionPairArmNamesTheSubstanceAlikeAcrossBothPasses() throws Exception {
		DrugReferenceService service =
				DrugReferenceTestSupport.serviceWithGroups(DrugReferenceTestSupport.shippedEntries());
		String question = "Does Daxibotulinumtoxina interact with kanamycin?";
		String answer = "Botulinum toxin type A can interact with kanamycin.";
		PatientClinicalContext context = DrugReferenceTestSupport.ctx(60, 70.0, null, null, null, null);

		assertEquals(Arrays.asList("Kanamycin", "Daxibotulinumtoxina"),
				DrugReferenceTestSupport.names(service.findImpliedByQuery(question)),
				"precondition: the question must name exactly these two rows, or the question-pair arm "
						+ "never runs and this case asserts nothing");
		assertTrue(DrugReferenceTestSupport.names(service.findImpliedByQuery(answer))
						.contains("Botulinum toxin type A"),
				"precondition: the answer must reach the family's OTHER row, or nothing can move between "
						+ "the passes");

		List<SafetyWarning> preAnswer = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.preAnswerFindings(context, question);
		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service)
				.validate(answer, reading(question), context);

		SafetyWarning preAnswerPair =
				DrugReferenceTestSupport.onlyOfType(preAnswer, SafetyWarning.TYPE_INTERACTION);
		SafetyWarning chipPair = DrugReferenceTestSupport.onlyOfType(chips, SafetyWarning.TYPE_INTERACTION);

		assertEquals(preAnswerPair.getDetail(), chipPair.getDetail(),
				"the pre-answer record the model read and the chip beside the answer must name one "
						+ "substance alike. Before issue #238 the pre-answer pass printed '...Daxibotulinumtoxina "
						+ "(botulinum toxin type a)...' and the chips pass printed '...Botulinum toxin type A...' "
						+ "for the identical pair, which is ADR Decision 49's own reproducer: pre-answer="
						+ preAnswerPair.getDetail() + " | chips=" + chipPair.getDetail());
	}

	/**
	 * The reading case of
	 * {@code PerRequestSubstanceSubjectTest.aCeilingOnlyASiblingRowPublishesIsStillReportedAgainstThatRow}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCeilingOnlyASiblingRowPublishesIsStillReportedAgainstThatRow() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);

		DrugReferenceTestSupport.validator(service)
				.validate("Estrone sulfate 2500 mg daily is fine.", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).asksWhetherAllergicToOneThing());
	}
}
