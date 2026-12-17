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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.asked;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Issue #238 item 1 — {@code DrugSafetyValidator.SubstanceSubjects} decided which row a response names a
 * substance by once per {@code validate} PASS, and the safety layer runs twice per {@code /search}: the
 * pre-answer pass that renders each finding as a citable {@code safety_finding} record the model reads
 * ({@code DrugReferenceInjector.preAnswerFindings}), and the chips pass beside the answer. The chips pass
 * additionally sees the rows the ANSWER puts in play, so the two could name one substance two ways in one
 * response — the injected record a clinician can cite saying one thing and the chip beside it another.
 *
 * <p>The fix is INVARIANCE rather than a per-request carrier, for a substance the question or the
 * patient's own orders resolve: the subject is folded over those rows alone while every arm still
 * reaches its rules and its bands over the whole group, so {@code answer} — the one input that varies
 * WITHIN {@code validate} — is no longer read for such a substance. Nothing is transported from one pass
 * to the other. Not universal: a substance in play ONLY because the answer named it has no such group to
 * fold, and {@code SubstanceSubjects.groupOf} then folds THAT pass's own answer-widened rows instead —
 * see {@link #aSubstanceOnlyTheAnswerNamesIsStillFoldedRatherThanAnsweredPositionally}, which is exactly
 * that shape, and {@code groupOf}'s own javadoc, which states this narrower claim correctly.
 *
 * <p><b>Which is not "the two passes cannot disagree".</b>
 * Each pass builds its own {@code PatientClinicalContext} from the patient, so the order rows and the
 * recorded names are a function of two chart reads separated by the LLM call;
 * {@code DrugSafetyValidator.SubstanceSubjects}' javadoc states that residue.
 * {@code mappings} is not varied by any case — it is null in the real pre-answer
 * pass and real in the chips pass, and the claim that it reaches none of the three inputs this folds is
 * reasoned from its readers rather than exercised here.
 *
 * <p>Every scenario runs the real production path — the real {@link JsonDrugReferenceSource} parse of a test-classpath
 * fixture and, but in the fixture's premise ({@link #theFixturePosesTheDivergenceAndSurvivesTheLoadTimeRepair}), the
 * real {@code validate} for the chips pass, real question and answer strings, GP reads on their no-context defaults.
 */
public class PerRequestSubstanceSubjectTest extends PerRequestSubstanceSubjectTestSupport {

	/** The row only the ANSWER's wording reaches, and the one {@code canonicalRow} elects. */
	private static final String UNQUALIFIED = "Estrone sulfate";

	@Test
	public void theFixturePosesTheDivergenceAndSurvivesTheLoadTimeRepair() throws Exception {
		List<DrugReference> entries = DrugReferenceTestSupport.fixtureEntries(FIXTURE);
		DrugReference qualified = DrugReferenceTestSupport.row(entries, QUALIFIED);
		DrugReference unqualified = DrugReferenceTestSupport.row(entries, UNQUALIFIED);

		// The premise a hand-written fixture can get wrong invisibly: DrugReferenceService.ensureLoaded
		// runs DrugReferenceValidity.checkEntries, whose sanitizeAliases adds an entry's own display name
		// back to its aliases (ENTRY_NOT_NAMED_BY_ITS_OWN_ALIASES / REPAIRED). A row named "Estrone"
		// aliased only "estrone sulfate" would therefore publish "estrone" on every REAL load, the
		// question would resolve both rows, and the divergence below would exist only because
		// serviceWith reaches setEntries — the seam that bypasses all dataset loading. Every row already
		// naming itself is what makes this fixture's asymmetry true of a real load, so it is asserted
		// rather than trusted: edit the fixture into a shape the loader would repair and this reddens.
		for (DrugReference entry : entries) {
			assertTrue(entry.isNamed(DrugReference.normalizeName(entry.getName())),
					"precondition: every row must already list its own display name, or the load-time "
							+ "alias repair changes this fixture and the premises below are about a "
							+ "dataset the module cannot load: " + entry.getName());
		}
		// The same premise put to the production check itself rather than to the one rule of it this
		// fixture was designed around, so an edit tripping some OTHER rule — a repair or a drop — is
		// caught too. Asserted on freshly parsed entries because checkEntries MUTATES what it repairs.
		DrugReferenceValidity validity = new DrugReferenceValidity();
		validity.checkEntries(DrugReferenceTestSupport.fixtureEntries(FIXTURE));
		assertEquals(Collections.<String> emptyList(),
				DrugReferenceTestSupport.rulesOf(validity.getFindings()),
				"precondition: the real load-time validity check must find nothing to repair or report "
						+ "here, or this fixture is not a dataset a real load would produce");

		assertEquals(qualified.substanceGroupKey(), unqualified.substanceGroupKey(),
				"precondition: the two rows must be ONE substance, or there is no group to name");
		assertFalse(qualified.namesNoRoute(),
				"precondition: the row the question resolves must name a route");
		assertTrue(unqualified.namesNoRoute(),
				"precondition: the row only the answer reaches must not, so canonicalRow's FIRST rung "
						+ "elects it and the second is never consulted");
		assertSame(unqualified, DrugReference.canonicalRow(Arrays.asList(qualified, unqualified)),
				"precondition: the fold must elect the answer-reached row, or the passes cannot differ");

		DrugReferenceService service = service();
		assertEquals(Arrays.asList(QUALIFIED),
				DrugReferenceTestSupport.names(service.findImpliedByQuery(QUESTION)),
				"precondition: the question must resolve the qualified row ALONE");
		assertTrue(DrugReferenceTestSupport.names(service.findImpliedByQuery(ANSWER)).contains(UNQUALIFIED),
				"precondition: the answer must reach the row the question did not");
	}

	/**
	 * The one shape the naming group cannot cover, and what the fallback does with it: a substance
	 * in play ONLY because the answer names it — the question does not name it and the patient is not on
	 * it. The pre-answer pass validates with an empty answer, so it never saw this substance and there is
	 * nothing for the chips pass to disagree with; what still has to hold is issue #206's own property
	 * INSIDE the chips pass, that the rows are folded rather than answered positionally. So the fallback
	 * folds the answer's own rows, and the row it elects is the unqualified one rather than the fixture's
	 * first.
	 */
	@Test
	public void aSubstanceOnlyTheAnswerNamesIsStillFoldedRatherThanAnsweredPositionally() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);
		String answer = "Norethisterone can be given instead.";

		assertEquals(Arrays.asList("Norethisterone (topical)", "Norethisterone"),
				DrugReferenceTestSupport.names(service.findImpliedByQuery(answer)),
				"precondition: the answer must reach BOTH rows, the qualified one FIRST — a positional "
						+ "answer would keep that one, so the fold is what this case can see");
		assertTrue(service.findImpliedByQuery(QUESTION).isEmpty()
				|| !DrugReferenceTestSupport.names(service.findImpliedByQuery(QUESTION))
						.contains("Norethisterone"),
				"precondition: and the question must not name this substance, or it has a naming group");

		List<SafetyWarning> chips = DrugReferenceTestSupport.validator(service)
				.validate(answer, asked(QUESTION).proposing(), context);
		List<String> named = new ArrayList<String>();
		for (SafetyWarning chip : chips) {
			if (chip.getDrug().startsWith("Norethisterone")) {
				named.add(chip.getDrug());
			}
		}
		assertEquals(Arrays.asList("Norethisterone"), named,
				"the substance only the answer named is folded to its unqualified row, not left as the "
						+ "row the arm reached first: " + DrugReferenceTestSupport.details(chips));
	}

	/**
	 * The consequence of moving the subject, pinned rather than merely stated: {@code addOverdose} tries
	 * the SUBJECT's own band first — "the row tried first has followed that choice ever since [#206]" —
	 * so the ceiling a dose chip quotes moves with the name. Here the response names the substance by the
	 * qualified row, so its own 3000 mg/day ceiling is the one quoted, and no attribution clause is
	 * needed because the number and the name are the same row's.
	 */
	@Test
	public void theDoseChipQuotesTheCeilingOfTheRowTheResponseNamesTheSubstanceBy() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);

		SafetyWarning dose = DrugReferenceTestSupport.onlyOfType(DrugReferenceTestSupport.validator(service)
				.validate("Estrone sulfate 4000 mg daily is fine.", asked(QUESTION).proposing(), context),
				SafetyWarning.TYPE_OVERDOSE);

		assertEquals(QUALIFIED, dose.getDrug(),
				"the dose chip names the substance the way every other arm in this response does: "
						+ dose.getDetail());
		assertTrue(dose.getDetail().contains("3000 mg/day"),
				"and the ceiling quoted is the named row's own, which is what subject-first ordering "
						+ "means: " + dose.getDetail());
		assertFalse(dose.getDetail().contains("a ceiling this dataset publishes for"),
				"so no attribution clause, the number and the name being one row's: " + dose.getDetail());
	}

	/**
	 * The forbidden direction, which the fix must not take: a band only a SIBLING row publishes must
	 * still be reported. A stated 2500 mg/day clears the named row's 3000 and exceeds the sibling's 2000,
	 * so the walk after the subject reaches it and {@code ceilingAttribution} says whose ceiling it is —
	 * the fallback #208 kept precisely so that preferring the subject's band cannot lose a warning.
	 */
	@Test
	public void aCeilingOnlyASiblingRowPublishesIsStillReportedAgainstThatRow() throws Exception {
		DrugReferenceService service = service();
		PatientClinicalContext context = onWarfarin(service);

		SafetyWarning dose = DrugReferenceTestSupport.onlyOfType(DrugReferenceTestSupport.validator(service)
				.validate("Estrone sulfate 2500 mg daily is fine.", asked(QUESTION).proposing(), context),
				SafetyWarning.TYPE_OVERDOSE);

		assertEquals(QUALIFIED, dose.getDrug(),
				"the chip is still named after the row the response names the substance by: "
						+ dose.getDetail());
		assertTrue(dose.getDetail().contains("2000 mg/day"),
				"a dose clearing that row's band and exceeding a sibling's must still warn, against "
						+ "the sibling's ceiling — the direction issue #208 refused to trade away: "
						+ dose.getDetail());
		assertTrue(dose.getDetail().contains("a ceiling this dataset publishes for " + UNQUALIFIED
				+ ", not for " + QUALIFIED),
				"and the sentence says whose ceiling it quoted (issue #208): " + dose.getDetail());
	}
}
