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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * Issue #309 — a CONDITION rule matched by bare containment, stated as this patient's chart's own
 * reading with nothing corroborating it.
 *
 * <p><b>The defect.</b> {@code DrugSafetyValidator.corroboratedByTheChart} answered {@code true}
 * unconditionally for every rule that is not a self-named ALLERGY rule, so a condition rule reached
 * {@code Recorded for this patient:} on the strength of {@code PatientClinicalContext.hasConditionToken}
 * alone — which is bare containment, deliberately, because a curated condition token is MEANT to match
 * a fragment ({@code penicillin} inside {@code benzylpenicillin} on the allergy list beside it; the
 * example that stood here, {@code peptic ulcer} inside "history of peptic ulcer disease", was
 * deleted on 2026-09-03 because {@link DrugReference#containsWord} ACCEPTS it and it therefore
 * argues for nothing). That is issue #269's
 * defect one rule type along: for a patient whose recorded condition is {@code Status Post Cesarean
 * Delivery}, an entry ruling on the condition token {@code liver} read
 * <pre>
 * Recorded for this patient: acute hepatitis or liver failure
 * </pre>
 * and said it of a chart that records a caesarean delivery.
 *
 * <p><b>Why the fix is a boundary witness and not the allergy union.</b> The ticket says the
 * corroboration test has no condition analogue, because both of its legs resolve a drug NAME and no arm
 * resolves a recorded condition to a reference substance. That is right about the legs and wrong about
 * the conclusion: what redeems a condition match is not a resolution but a BOUNDARY — whether some
 * matched record carries the token as a whole word rather than inside a longer one.
 * {@code DrugSafetyValidator.aMatchedConditionCarriesTheToken} is that question, and it reuses
 * {@link DrugReference#containsWord}, the PROSE rule, because that is the shape
 * {@code PatientClinicalContext.containsToken}'s own javadoc describes the condition haystack by ("a
 * condition in the clinician's own wording"). No matching behaviour moves: {@code hasConditionToken} is
 * byte-identical, and no chip's detail, rank or severity moves — the {@code SafetyWarning}'s
 * own {@code uncorroboratedChartMatch} flag does flip for a condition rule, which is what the injected
 * finding reads, and since issue #374 what the chip publishes as
 * {@code restsOnAnUncorroboratedChartMatch} too.
 *
 * <p><b>What the measurement decided</b> (issue #309, over the OpenMRS 3.7.1 reference-application demo
 * dictionary; the figures and both corpora are recorded on
 * {@link PatientClinicalContext#containsToken}). The hazard is real and its false matches are clinical:
 * a rule on {@code liver} matches a condition recorded as {@code Status Post Cesarean Delivery}, and the
 * counts are on {@code containsToken} rather than here. The LOSS is zero over the two CODED corpora,
 * and the base that zero is over is ONE token: {@code peptic ulcer} accounts for every match on
 * either corpus (5 of the candidate values, 1 of the recorded ones, none mid-word — overlapping
 * corpora, so the two are never summed) and the seed's other three condition tokens match
 * nothing in either corpus, so the familiar "all four tokens" wording is vacuous for three of them —
 * which is the proxy issue #223 used for the allergy side, run for conditions, with the same
 * weakness. That bound is
 * load-bearing: the free-text half is unmeasured and is where the rule DOES cost, on the seed's own
 * tokens ({@code ConditionRuleBoundaryCorroborationChartTest#anInflectionOfAShippedTokenIsHedged}). What is
 * pinned here is the token set the
 * claim is about ({@link #theShippedSeedPublishesExactlyTheFourConditionTokensTheMeasurementWasOver});
 * {@code ConditionRuleBoundaryCorroborationChartTest#aShippedSeedConditionTokenIsStillStatedAsRecorded} is one
 * worked case of it, not a guard
 * over the corpus, which this repo does not carry and which still escapes.
 *
 * <p><b>Prompt-facing as issue #309 shipped it</b>, exactly as issues #269 and #308 scoped themselves:
 * this is {@code corroboratedByTheChart}, which both injected channels ask. The chip's own demotion
 * ({@code contraindicationRank}, issue #223) is allergy-typed and stays so.
 *
 * <p><b>Which was the LIMIT of #309 and not only its scope.</b> On the very arrangement
 * {@code ConditionRuleBoundaryCorroborationChartTest#aConditionTokenNestingInsideARecordedConditionIsNotStatedAsTheChartsOwnReading}
 * drives, the
 * clinician-facing chip said "Naltrexone is contraindicated by an active condition: acute
 * hepatitis or liver failure", unqualified, of a chart recording a caesarean delivery — the model
 * read a hedge and the clinician did not. Issue #374 publishes the chip's own answer, which
 * {@link #theChipCarriesTheSameProvenanceAnswerTheRecordDoes} pins here; the SENTENCE is still the
 * categorical one. ADR Decisions 73 and 92; tightening the match is NOT the remedy (fail-open).
 *
 * <p><b>The residue, deliberately given up.</b> A prefix or suffix compound that is clinically the same
 * finding is hedged: {@code Lymphedema} and {@code Angioedema} for a rule on {@code edema}, pinned by
 * {@code ConditionRuleBoundaryCorroborationChartTest#aClinicallyRightCompoundIsHedgedToo} so the cost is a case
 * rather than a sentence.
 */
public class ConditionRuleBoundaryCorroborationTest extends ConditionRuleBoundaryCorroborationTestSupport {

	@Test
	public void theShippedSeedPublishesExactlyTheFourConditionTokensTheMeasurementWasOver() {
		// A DATA guard over the file itself, and the reason it exists is that several documents state a
		// zero-cost claim whose subject is exactly this token set; the assertion message below names
		// them, so the list has one home rather than two that can disagree. The measurement
		// behind it cannot be re-run in this repo (it needs the 3.7.1 dictionary, which the repo does
		// not carry), so the one thing that CAN be pinned is the population it was over. Add a fifth
		// condition rule to the shipped seed and this reddens, which is the prompt to re-measure rather
		// than to edit the claim. It is not a guard over the CORPUS, which still escapes.
		List<String> tokens = new ArrayList<String>();
		for (DrugReference entry : DrugReferenceTestSupport.curatedService().getAll()) {
			for (DrugReference.Contraindication c : entry.getContraindications()) {
				// Production's own predicate, never a second spelling of it: isConditionRule's javadoc
				// says the readers of a rule's TYPE are enumerated once, and a guard that re-expressed
				// it stayed green when that vocabulary was mutated — measured.
				if (DrugSafetyValidator.isConditionRule(c)) {
					tokens.add(c.getToken());
				}
			}
		}
		// A SET, because the claim is about which tokens exist and not about their order — nothing
		// contracts the order Jackson hands them back in, and asserting it made a pure reordering of the
		// JSON demand a corpus re-measurement it does not need. The size is asserted beside it so a
		// duplicate or a fifth rule still reddens.
		assertEquals(new TreeSet<String>(Arrays.asList(
				"gi bleed", "peptic ulcer", "severe hepatic", "renal impairment")),
				new TreeSet<String>(tokens),
				"the zero-cost claim is ABOUT this token set — it is stated on "
						+ "PatientClinicalContext.containsToken (which carries the token literals and "
						+ "the per-corpus counts), DrugSafetyValidator.aMatchedConditionCarriesTheToken, "
						+ "this class's javadoc, ADR Decision 73 and README; if the set changed, "
						+ "re-measure rather than re-word");
		assertEquals(4, tokens.size(), "a duplicate token would pass the set comparison above");
	}

	/**
	 * The CHIP carries the same answer the two records do — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/374">#374</a>.
	 *
	 * <p>Issue #309 was prompt-facing, and the chip beside those records asserted the contraindication
	 * with nothing qualifying it; #374 publishes the chip's own answer as the
	 * {@code restsOnAnUncorroboratedChartMatch} wire key. What is pinned here is the api half — that
	 * the flag the serializer reads is the one this arrangement actually raises — since the chip's
	 * {@code detail} is deliberately unchanged and nothing in this class read the chip at all.
	 *
	 * <p>Both directions, because the true half alone would stay green under a regression hedging every
	 * condition chip — the same complement {@code ConditionRuleBoundaryCorroborationChartTest#theFindingChannelStatesTheSameAnswerAsTheRecord}
	 * carries for the finding channel, and the arrangements are that case's, so the two channels can be
	 * read against each other.
	 */
	@Test
	public void theChipCarriesTheSameProvenanceAnswerTheRecordDoes() throws IOException {
		DrugReferenceService service = fixtureService();
		SafetyWarning hedged = DrugReferenceTestSupport.onlyOfType(
				DrugReferenceTestSupport.validator(service).validate("",
						asked("Can I give her naltrexone?").proposing(),
						DrugReferenceTestSupport.ctx(60, null, null, null, null,
								DrugReferenceTestSupport.set("Status Post Cesarean Delivery"))),
				SafetyWarning.TYPE_CONTRAINDICATION);
		assertTrue(hedged.restsOnAnUncorroboratedChartMatch(),
				"the chip of a condition rule matched only mid-word must carry the answer its record "
						+ "and its finding carry: " + hedged.getDetail());

		SafetyWarning stated = DrugReferenceTestSupport.onlyOfType(
				DrugReferenceTestSupport.validator(service).validate("",
						asked("Can I give her naltrexone?").proposing(),
						DrugReferenceTestSupport.ctx(60, null, null, null, null,
								DrugReferenceTestSupport.set("Chronic liver disease"))),
				SafetyWarning.TYPE_CONTRAINDICATION);
		assertFalse(stated.restsOnAnUncorroboratedChartMatch(),
				"a condition the chart records as a whole word corroborates the match, and its chip "
						+ "must not be hedged: " + stated.getDetail());
	}
}
