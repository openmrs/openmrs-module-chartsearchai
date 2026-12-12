package org.openmrs.module.chartsearchai.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * Issue #308: an injected {@code safety_finding} says how its rule was matched, where nothing
 * corroborates that match as a record of the drug.
 *
 * <p>Issue #269 gave the injected {@code drug_reference} record a third section for such a clause —
 * {@code Matched in this patient's chart but not corroborated as a record of this drug:} — and left
 * the {@code safety_finding} beside it alone. Measured live afterwards (issue #308, on a real
 * standalone with the real model): the model answers from the finding and never surfaces the hedge,
 * because the finding is the unqualified one of the two. So the prompt carried two citable records of
 * one fact, one qualified and one bare, and the bare one won.
 *
 * <p><b>What this change does NOT do, and the measurement that decides it.</b> The finding keeps
 * {@code STRENGTH_WITHHOLD}. The tempting fix — a third strength class between withholding and a
 * caution — was refuted at plan time on two recorded measurements. ADR Decision 42 deferred
 * "whether the finding itself should state its PROVENANCE", provenance and not strength; and it
 * records that the corroboration union can be WRONG in the false-negative direction, on a clause
 * "both legs miss" while the chart really does hold the allergy. ADR Decision 37 measured what a
 * contraindication finding stating no withholding clause produces on this very drug and question
 * shape: <em>"No — ibuprofen should not be taken"</em> became <em>"Ibuprofen can be given, with one
 * caution"</em>, 3 of 3, with the chip byte-identical. Weakening the call on a gate that can be wrong
 * that way is fail-open in a safety net, so this change is MONOTONE: it adds words and moves no call.
 * {@link #theFindingStillStatesTheStrongestCallItStatedBefore} is that invariant, and it is the case
 * to read first if a future change wants the strength to move.
 *
 * <p>Prompt-facing as issue #308 shipped it, exactly as issue #283 scoped its own clauses: the chip's
 * detail and the chip's rank are untouched, so issues #146 and #223 — which twice refused to GATE this
 * chip on corroboration — are not reopened. The chip is still raised; it says how it was matched when
 * it reaches the model. The {@code safetyWarnings} WIRE shape is no longer untouched — issue #374
 * publishes this same answer as the chip's own {@code restsOnAnUncorroboratedChartMatch} key, and
 * never inside the detail; {@link #theChipTheClinicianSeesIsTheStringItWas} is where that line is
 * drawn.
 *
 * <p>Every case here drives the real {@code DrugReferenceInjector.injectRecords} wired to the real
 * {@code DrugSafetyValidator} over a fixture parsed by the real production parser, and reads the
 * record a model would read.
 */
public class UncorroboratedFindingProvenanceTest {

	/** Issue #223's own fixture: {@code Opium} rules on its own name and publishes a SECOND name
	 *  ({@code papaveretum}) that does not contain that token, and {@code Levothyroxine} rules on
	 *  {@code thyroxine}, which an allergy recorded as {@code Levothyroxine} reaches only mid-word
	 *  while naming the entry outright. */
	private static final String MID_WORD_TOKEN =
			"chartsearchai-test/drug-reference-mid-word-allergy-token.json";

	/** Issue #269's own: {@code Tramadol} files a self-named rule, a class-token rule and a condition
	 *  rule at once, and {@code Levoketoconazole} files TWO self-named rules that collapse onto one
	 *  ledger key and disagree about corroboration. */
	private static final String BORROWED_ALIAS =
			"chartsearchai-test/drug-reference-borrowed-alias-corroboration.json";

	/** Issue #308's own: two rule-bearing ROWS of one substance, which the chip ledger folds and the
	 *  injected record does not. */
	private static final String RULE_ROWS_ONE_SUBSTANCE =
			"chartsearchai-test/drug-reference-rule-rows-one-substance.json";

	/** The same shape with the two rules NOT tied on rank, so the sibling row's sentence replaces the
	 *  rendered row's — ADR Decision 44's declared residue, pinned by
	 *  {@link #aSiblingRowsSentenceOutranksTheRenderedRowsAndBringsItsOwnAnswer}. */
	private static final String RULE_ROWS_RANK_CROSSING =
			"chartsearchai-test/drug-reference-rule-rows-rank-crossing.json";

	/** Issue #308's own: one entry, two self-named rules that collapse onto one key and DISAGREE about
	 *  corroboration while tying on rank. */
	private static final String COLLAPSED_KEY =
			"chartsearchai-test/drug-reference-collapsed-key-corroboration.json";

	/** Issue #308: a collapsed key whose two rules carry DIFFERENT notes, so the clause the key renders
	 *  is a JOIN and is not the string the surviving sentence prints — beside a condition rule of
	 *  another key carrying the matched rule's own note. */
	private static final String COLLAPSED_KEY_JOINED_CLAUSE =
			"chartsearchai-test/drug-reference-collapsed-key-joined-clause.json";

	/** The same two rows with the CANONICAL row's rule corroborated and the sibling's uncorroborated
	 *  sentence holding the ledger — the other direction of the residue, pinned by
	 *  {@link #theRenderedRowsRecordAssertsWhileTheSurvivingSiblingSentenceHedges}. */
	private static final String RULE_ROWS_RENDERED_ROW_CORROBORATED =
			"chartsearchai-test/drug-reference-rule-rows-rendered-row-corroborated.json";

	/** Read off production, so no case below can pass against a clause no record carries. What pins
	 *  the WORDS is {@link #theClauseIsTheWordsAModelReads}, and only that. */
	private static final String CLAUSE = DrugReferenceInjector.FINDING_UNCORROBORATED_MATCH;

	private static final String WITHHOLD = DrugReferenceInjector.STRENGTH_WITHHOLD;

	/** What an unrated finding's record states before its call since issue #402; its literal is pinned
	 *  in UnratedFindingSeverityClauseTest. */
	private static final String NO_SEVERITY = DrugReferenceInjector.FINDING_NO_SEVERITY;

	private static List<String> findings(String fixture, String question, String... allergens)
			throws IOException {
		DrugReferenceService service =
				DrugReferenceTestSupport.serviceWith(DrugReferenceTestSupport.fixtureEntries(fixture));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set(allergens), null),
						question);
		List<String> texts = new ArrayList<String>();
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			texts.add(finding.getText());
		}
		return texts;
	}

	/** The one finding of an arrangement that must raise exactly one — asserted rather than assumed,
	 *  because every case below turns on a single record's text and a second finding would let the
	 *  wrong one answer for it. */
	private static String onlyFinding(String fixture, String question, String... allergens)
			throws IOException {
		List<String> findings = findings(fixture, question, allergens);
		assertEquals(1, findings.size(), "one fact is one citable record, was: " + findings);
		return findings.get(0);
	}

	@Test
	public void theClauseIsTheWordsAModelReads() {
		// The one case here that asserts the LITERAL; every other assertion reads the constant and so
		// compares it to itself. Its counterpart for the drug_reference channel is
		// InjectedContraindicationCorroborationTest.theThreeSectionLeadsAreTheWordsAModelReads, whose
		// own javadoc records that rewording an unpinned lead left the whole api suite green.
		//
		// The two channels are deliberately NOT byte-shared, though they report one fact. That lead is
		// a colon-terminated section HEAD whose object is supplied by the clause after it, so a
		// well-formed sentence cannot be a substring of it; deriving one from the other would also put
		// that single case silently in charge of prompt text in a second channel it was never written
		// for. What binds them is substance, and this pairing of javadocs.
		//
		// Three properties of the wording, each load-bearing:
		//   * it NAMES ITS SUBJECT ("This module"), so it is not a dangling participle whose implied
		//     subject is the previous sentence's object;
		//   * it OPENS by asserting that a record was matched. That is the negation of the antecedent
		//     of the prompt's opposite branch — LlmProvider's "when no record addresses the drug or
		//     intervention asked about, the whole answer is one sentence stating that the records do
		//     not address it" — which a clause reading only "not a record of this drug", inside a
		//     record type the same prompt says IS about this patient, sits close to. A flip to that
		//     branch would be fail-open, which is why the assertion is on the whole sentence;
		//   * it says what the MODULE established and not a categorical about the chart, ADR Decision
		//     42's own measured constraint: both corroborating legs can miss an allergy the chart
		//     really holds, so a clause claiming the chart holds none is one the chart can contradict.
		assertEquals(" This module matched that record in this patient's chart by its wording alone "
				+ "and could not corroborate it as a record of this drug.", CLAUSE);
	}

	@Test
	public void aRuleOnlyABareContainmentMatchSupportsSaysSoInTheFindingItself() throws IOException {
		// THE case, and the ticket's own shape one fixture over: the patient's only recorded allergy is
		// `Tiotropium`, which CONTAINS the rule's token `opium` and which neither corroborating question
		// can reach — allergensMatching("opium") yields [tiotropium], which does not NAME Opium, and
		// findImpliedSubstances("Tiotropium") is [Tiotropium], which is not Opium's substance. Before
		// this change the same arrangement rendered the first sentence and the strength clause with
		// nothing between them, while the drug_reference record beside it hedged the identical clause.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Opium: Opium is contraindicated by an active allergy: documented opium allergy."
				+ CLAUSE + NO_SEVERITY + WITHHOLD,
				onlyFinding(MID_WORD_TOKEN, "Is it safe to give her opium?", "Tiotropium"));
	}

	@Test
	public void theFindingStillStatesTheStrongestCallItStatedBefore() throws IOException {
		// The invariant the whole change is shaped around, asserted on its own so it is greppable: the
		// clause is ADDITIVE. A future change that wants to move the call has to redden this, and ADR
		// Decisions 37 and 42 are what it has to answer.
		String finding = onlyFinding(MID_WORD_TOKEN, "Is it safe to give her opium?", "Tiotropium");

		assertTrue(finding.endsWith(WITHHOLD),
				"the strength clause must stay sentence-final, where the prompt's own demonstrations "
						+ "put it, was: " + finding);
		assertFalse(finding.contains(DrugReferenceInjector.STRENGTH_CAUTION),
				"and a contraindication is never a caution at any rating, was: " + finding);
	}

	@Test
	public void theChipTheClinicianSeesIsTheStringItWas() throws IOException {
		// Prompt-facing ONLY, the scope issue #283 set for its own clauses and the reason this change
		// does not reopen issues #146 and #223, which twice refused to gate this chip on corroboration.
		// The chip is still raised, its rank is what it was, and its DETAIL — the string that reaches
		// the clinician — carries none of this. The `safetyWarnings` wire does carry the ANSWER since
		// #374, as the chip's own restsOnAnUncorroboratedChartMatch key, and never inside this
		// string. Asserted directly rather
		// than left to the suite: every other case here reads the injected record, so a change that put
		// the clause on the warning's detail instead of on the rendered line would satisfy all of them.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(MID_WORD_TOKEN));
		List<String> chips = DrugReferenceTestSupport.contraindicationDetails(
				DrugReferenceTestSupport.validator(service).validate("", reading("Is it safe to give her opium?"),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Tiotropium"), null)));

		assertEquals(java.util.Collections.singletonList(
				"Opium is contraindicated by an active allergy: documented opium allergy"), chips,
				"the clinician-facing chip is byte-identical, clause and strength clause alike");
	}

	@Test
	public void aRuleTheChartsOwnRecordNamesCarriesNoClause() throws IOException {
		// The control that separates this from appending the clause unconditionally: the same entry, the
		// same rule, and an allergy recorded under the very name the token is. Leg 1 corroborates.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Opium: Opium is contraindicated by an active allergy: documented opium allergy."
				+ NO_SEVERITY + WITHHOLD, onlyFinding(MID_WORD_TOKEN, "Is it safe to give her opium?", "Opium"));
	}

	@Test
	public void aRuleWhoseEntryTheChartNamedCarriesNoClauseThoughItsTokenSitsMidWord()
			throws IOException {
		// The half of leg 1 that is asked of the ENTRY rather than of the token, and the shape
		// contraindicationRank's javadoc says a token-scoped question demotes wrongly: Levothyroxine
		// publishes `thyroxine` among its own names and rules on THAT name, so an allergy recorded as
		// `Levothyroxine` reaches the rule only mid-word while naming the entry outright. The operator's
		// note is the one thing in the response that says what the reaction was, and it must not be
		// qualified.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Levothyroxine: Levothyroxine is contraindicated by an active allergy: documented "
				+ "thyroxine allergy — anaphylaxis." + NO_SEVERITY + WITHHOLD,
				onlyFinding(MID_WORD_TOKEN, "Is it safe to give her levothyroxine?", "Levothyroxine"));
	}

	@Test
	public void aRuleThatIsNotSelfNamedCarriesNoClauseThoughTheAllergenArmResolvesNothing()
			throws IOException {
		// The scope, and it is load-bearing rather than incidental — the same scope corroborated() and
		// the chip's own demotion take. A rule whose token is not one of its entry's names is asking
		// about a CLASS or about a fragment of free text, which is what the bare match exists for, and
		// neither corroborating question can speak to it: findImpliedSubstances resolves nothing at all
		// from an allergy recorded as `NSAIDs`. Unscoped, this clause would qualify a correct finding.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Tramadol: Tramadol is contraindicated by an active allergy: NSAID hypersensitivity."
				+ NO_SEVERITY + WITHHOLD,
				onlyFinding(BORROWED_ALIAS, "Is it safe to give her tramadol?", "NSAIDs"));
	}

	@Test
	public void twoRulesOfOneEntryAreEachAnsweredOnTheirOwnMatch() throws IOException {
		// The clause is per collapsed KEY, and these two rules key DIFFERENTLY — which is what makes them
		// two findings answered separately rather than one fold. Tramadol files a self-named rule on
		// `trama`, which an allergen recorded as `Tramazoline` reaches only mid-word, and a class-token
		// rule on `nsaid`, which an allergen recorded as `NSAIDs` matches and which is corroborated by
		// construction. They key differently — contraindicationFinding keys a self-named allergy rule on
		// the SUBSTANCE (issue #146) and every other rule on its own (type, token) — so both survive as
		// findings, and one of the two carries the clause.
		List<String> findings =
				findings(BORROWED_ALIAS, "Is it safe to give her tramadol?", "Tramazoline", "NSAIDs");

		assertEquals(2, findings.size(), "two rules on two keys are two citable records, was: "
				+ findings);
		assertTrue(findings.contains(DrugReferenceInjector.FINDING_PREFIX
				+ "Tramadol: Tramadol is contraindicated by an active allergy: documented tramadol "
				+ "allergy." + CLAUSE + NO_SEVERITY + WITHHOLD),
				"the self-named rule nothing corroborates must say so, was: " + findings);
		assertTrue(findings.contains(DrugReferenceInjector.FINDING_PREFIX
				+ "Tramadol: Tramadol is contraindicated by an active allergy: NSAID hypersensitivity."
				+ NO_SEVERITY + WITHHOLD),
				"and the class-token rule beside it must not, was: " + findings);
	}

	@Test
	public void theSentenceIsTheRankWinnersAndTheClauseIsTheKeysFold() throws IOException {
		// Two self-named rules of ONE entry collapse onto one ledger key (issue #146 keys both on the
		// substance), so only the warning that WON the key is ever rendered. The SENTENCE is that
		// winner's; the CLAUSE is the key's fold, and in this arrangement the two agree because the
		// corroborated rule is also the one that outranks. Where they do NOT agree is the case below,
		// oneCorroboratedRuleOfACollapsedKeyClearsTheClauseForTheWholeKey, in which the rank winner is
		// the uncorroborated incumbent and the clause is cleared anyway — so read that one before
		// concluding from this case that the clause rides on the winner. Levoketoconazole rules on
		// `ketoconazole`, which an allergy recorded as `Ketoconazole` names outright, and on `levo`,
		// which an allergy recorded as `Levocetirizine` reaches only mid-word.
		//
		// Both together: the corroborated rule outranks (SELF_NAMED_RULE over
		// SELF_NAMED_RULE_MATCHED_BY_CONTAINMENT_ALONE), so the finding is its sentence and carries no
		// clause.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Levoketoconazole: Levoketoconazole is contraindicated by an active allergy: "
				+ "documented ketoconazole allergy." + NO_SEVERITY + WITHHOLD,
				onlyFinding(BORROWED_ALIAS, "Is it safe to give her levoketoconazole?",
						"Ketoconazole", "Levocetirizine"));

		// The mid-word one alone: it holds the key unopposed, and says so.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Levoketoconazole: Levoketoconazole is contraindicated by an active allergy: "
				+ "documented levo allergy." + CLAUSE + NO_SEVERITY + WITHHOLD,
				onlyFinding(BORROWED_ALIAS, "Is it safe to give her levoketoconazole?",
						"Levocetirizine"));
	}

	@Test
	public void aRuleWithNoNoteOfItsOwnIsAnsweredOnItsMatchAndNotOnItsWording() throws IOException {
		// The clause is decided by corroboratedByTheChart, which is handed the rule and the chart and
		// never the NOTE — so a rule with nothing of its own to say is answered exactly like one that
		// has. That is a combination the chip's RANK cannot express: contraindicationRank returns
		// SELF_NAMED_RULE_WITHOUT_A_NOTE for a blank note WITHOUT asking whether the match was
		// corroborated, and both disqualifications share the value 0, so nothing about the chip could
		// tell these apart. It is what aMatchedRecordNamesTheEntry's extraction was for — "a blank note
		// changes what a clause SAYS, not what its match rests on".
		//
		// The arrangement is issue #308's own reported one, to the drug: this fixture's Ibuprofen files
		// a blank-note rule on its own name, and `Dexibuprofen` is a real drug in which `ibuprofen` sits
		// mid-word. firstNonBlank then renders the token back, which is the sentence that says strictly
		// less than the allergen arm's — and it now says how it was matched.
		assertEquals(DrugReferenceInjector.FINDING_PREFIX
				+ "Ibuprofen: Ibuprofen is contraindicated by an active allergy: ibuprofen."
				+ CLAUSE + NO_SEVERITY + WITHHOLD,
				onlyFinding("chartsearchai-test/drug-reference-self-named-rule-shapes.json",
						"Can I give him ibuprofen?", "Dexibuprofen"));
	}

	@Test
	public void theOrderDrivenArmAsksTheWholeAllergyListAndNotTheOneTheQuestionIsAbout()
			throws IOException {
		// The order-driven arm (issue #143) holds a SECOND, narrowed allergy list beside the one the
		// corroboration union reads — allergensAskedAbout, the records this response is about — and hands
		// that one to the allergen arm on its subject-matter-gated branch. Leg 2 must not take it: it is
		// the allergen arm's own identity question asked over the WHOLE list (ADR Decision 42), so
		// narrowing it would report a finding as uncorroborated on the strength of the question's
		// wording.
		//
		// It is also the only arrangement in which leg 2 changes a FINDING at all, and that is mechanism
		// rather than an accident of this fixture: leg 2 is true exactly when some recorded allergy
		// resolves to a row of this substance, which is the same fact that makes the allergen arm raise
		// its IDENTITY chip — rank 3, on this very key, over the demoted rule's 0. So wherever that arm
		// is handed the whole list, its own sentence replaces the rule's before the clause could be
		// read. Here it is handed the NARROWED one, so the rule's sentence survives while the union
		// still reads the whole chart. Measured by mutation: dropping leg 2 reddens this case and two in
		// InjectedContraindicationCorroborationTest, and nothing else.
		//
		// The arrangement separates the two lists. Opium is an active ORDER and the question does not
		// name it, so the gated branch is what runs; the question names `tiotropium`, which contains the
		// rule's token `opium`, so the rule is in subject matter while the drug is not. Two allergies:
		// `Tiotropium`, which fires the rule mid-word and does not NAME Opium, and `Papaveretum`, which
		// is Opium's own second name and which the response is NOT about. Only the whole list reaches it,
		// and reaching it is what makes this finding corroborated.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(MID_WORD_TOKEN));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Opium"),
								null, DrugReferenceTestSupport.set("Tiotropium", "Papaveretum"), null),
						"Is tiotropium suitable for her?");

		List<String> opium = new ArrayList<String>();
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			if (finding.getText().contains("Opium is contraindicated")) {
				opium.add(finding.getText());
			}
		}
		List<String> all = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			all.add(f.getText());
		}
		assertEquals(1, opium.size(), "the gated order-driven branch must raise this rule once, was: "
				+ all);
		assertFalse(opium.get(0).contains(CLAUSE),
				"a recorded allergy the question is not about still corroborates the match, was: "
						+ opium.get(0));
	}

	@Test
	public void oneCorroboratedRuleOfACollapsedKeyClearsTheClauseForTheWholeKey() throws IOException {
		// The two injected channels must not disagree about ONE key, which is the whole of what #308 is
		// for — and the rank cannot carry that answer. contraindicationFinding keys both of this entry's
		// self-named rules on the SUBSTANCE (issue #146), so they are one chip and one rendered clause,
		// while each rule is put to the chart on its own token: `levo` reaches an allergy recorded as
		// `Levocetirizine` only mid-word, and `ketoconazole` is named outright by one recorded as
		// `Ketoconazole`. They TIE at rank 0 — contraindicationRank answers
		// SELF_NAMED_RULE_MATCHED_BY_CONTAINMENT_ALONE for the first and, WITHOUT asking corroboration at
		// all, SELF_NAMED_RULE_WITHOUT_A_NOTE for the second — so the ledger's incumbent-keeps tiebreak
		// leaves the uncorroborated rule's sentence standing.
		//
		// The record resolves this as a MAX ("one corroborated rule of the key is enough for the key",
		// DrugReferenceInjector.contraindicationSections) and marks the clause RECORDED. Before
		// addContraindications folded it the same way, the finding beside it said the module could not
		// corroborate the match: two citable records of one chart, in one injection, contradicting each
		// other. Mutate the walk to ask this RULE's own answer — replace the whole `uncorroborated`
		// expression with !corroboratedByTheChart(ref, c, context, allergicSubstances) — and read the
		// failure. Two narrower mutations reach this case as well: dropping the `clauses.get(key)`
		// conjunct of that expression, and breaking the fold above it to first-rule-wins
		// (`!corroboratedClauses.containsKey(key)`), which is the OR the fold is for.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(COLLAPSED_KEY));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null),
						"Is it safe to give her levoketoconazole?");
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Levoketoconazole");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// Precondition: the record really does state the collapsed clause as this chart's own reading,
		// which is what the finding must not contradict. Asserted rather than assumed — if the record
		// ever stopped saying it, the assertion below would pass while testing nothing.
		assertTrue(record.contains(DrugReferenceInjector.RECORDED_READING_LEAD),
				"precondition: the record must state the key as recorded, was: " + record);
		assertEquals(1, findings.size(), "one collapsed key is one citable finding, was: " + findings);
		// The INCUMBENT is the uncorroborated rule, and asserting it is what keeps the fold's direction
		// pinned. Without this the case passes on either fixture ordering, so weakening the fold from
		// "any corroborated rule of the key carries it" to "the first rule seen carries it" goes green
		// the moment the two rules are authored the other way round — and that is the very direction ADR
		// Decision 44's recorded defect ran in. Its sibling case below asserts the same precondition.
		assertTrue(findings.get(0).contains("documented levo allergy"),
				"precondition: the uncorroborated rule is the incumbent whose sentence survived the "
						+ "rank tie, so the clause below is cleared by its SIBLING, was: " + findings);
		assertFalse(findings.get(0).contains(CLAUSE),
				"and the finding beside it must not deny what that record states, was: " + findings);
	}

	@Test
	public void aClauseAnotherKeyOfThisEntryStatesAsRecordedIsNotHedged() throws IOException {
		// The record's partition has a SECOND stage, and the fold above stops at the first. After keying
		// by contraindicationFinding, DrugReferenceInjector.contraindicationSections resolves its three
		// sections over clause TEXT — `uncorroborated.removeAll(recorded)` — because two rules of
		// DIFFERENT keys may render the SAME string, which that walk's own comment calls a natural way
		// to author "recorded either way". So a string one key states as this chart's reading is stated,
		// full stop, and the key that merely wanted to hedge it loses the words.
		//
		// Stopping at the key left the finding hedging the identical string the record beside it
		// asserted: issue #308's own defect, in one injection, newly created by the change that fixes it
		// everywhere else. Codeine files an allergy rule on `codeine` and a CONDITION rule on
		// `respiratory depression` carrying ONE note, `opioid reaction`; an allergy recorded as
		// `Dihydrocodeine` reaches the first only mid-word and corroborates nothing, while a recorded
		// condition `Respiratory depression` matches the second, which since issue #309 the BOUNDARY leg
		// corroborates — that recorded condition carries the token as a whole word. It was "corroborated
		// by construction for not being self-named" before #309, and this case now depends on the leg:
		// neuter aMatchedConditionCarriesTheToken and its precondition reddens. The record's own side is
		// InjectedContraindicationCorroborationTest.aClauseAnotherRuleOfTheSameEntryDoesRecordIsStatedAsRecorded,
		// which owns this exact arrangement and asserts only that side of it.
		//
		// Mutate addContraindications' `statedAsRecorded` legs away — replace the whole `uncorroborated`
		// expression with the key fold alone, !Boolean.TRUE.equals(corroboratedClauses.get(key)) — and
		// read the failure. BOTH legs have to go: this entry's allergy key collapses one rule, so the
		// clause it renders and the sentence the finding prints are the same string and either leg alone
		// carries the case. The arrangement where they differ is
		// theWordsTheFindingPrintsAreNotHedgedWhereAnotherKeyStatesThemAsRecorded, and that is where the
		// rule-clause leg is pinned on its own.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(BORROWED_ALIAS));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Dihydrocodeine"),
								DrugReferenceTestSupport.set("Respiratory depression")),
						"Is it safe to give her codeine?");
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Codeine");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// Precondition: the record really does state those words as this chart's own reading. Asserted
		// rather than assumed — if the cross-key precedence ever moved, the assertion below would pass
		// while testing nothing.
		assertTrue(record.contains(DrugReferenceInjector.RECORDED_READING_LEAD + "opioid reaction"),
				"precondition: the record states the clause as recorded, was: " + record);
		assertFalse(record.contains(DrugReferenceInjector.UNCORROBORATED_READING_LEAD),
				"precondition: and hedges nothing, was: " + record);
		assertEquals(2, findings.size(),
				"two rules on two keys are two citable records, was: " + findings);
		for (String finding : findings) {
			assertFalse(finding.contains(CLAUSE),
					"no finding may hedge words the record beside it asserts, was: " + findings);
		}
	}

	@Test
	public void aRuleTheChartDoesNotRecordCannotStateItsClauseAsRecorded() throws IOException {
		// The exact complement of the case above, and what pins the pre-pass's own opening guard: it
		// seeds corroboratedClauses only from rules that MATCHED this chart
		// (`recordedContraindicationKind(c, context) == null` -> continue). That guard is load-bearing
		// twice over. corroboratedByTheChart answers TRUE unconditionally for an ALLERGY rule that is
		// not self-named, and contraindicationClauses renders a clause for every rule of the entry
		// whether it matched or not — so an UNMATCHED rule of that shape reaching the fold seeds its key
		// TRUE, puts that key's clause into statedAsRecorded and clears the finding's provenance, while
		// the injected record beside it goes on hedging that very string. That is issue #308's own
		// contradiction, one rule along.
		//
		// Same Codeine entry and same allergen as the case above, with the recorded CONDITION taken
		// away: the allergy rule on `codeine` still matches an allergen recorded as `Dihydrocodeine`
		// mid-word and corroborates nothing, while the condition rule on `respiratory depression` — the
		// rule that carries the same note, `opioid reaction` — is now matched by nothing in the chart
		// and may not speak for it.
		//
		// THIS CASE NO LONGER WITNESSES THE `continue` GUARD, and the reason is issue #309 rather than
		// anything here: that change gave a condition rule a corroborating leg of its own, so the
		// unmatched condition rule this arrangement turns on now answers FALSE rather than TRUE and
		// deleting the guard leaves the whole api suite green. Measured on the commit that added the
		// leg, and on its parent, where the same mutation reddened this case. The comment that stood
		// here said "corroborated by construction for not being self-named", which was that premise.
		// The guard's witness is now
		// ConditionRuleBoundaryCorroborationTest.anUnmatchedRuleStillCannotSeedItsKeyAsRecorded, whose
		// unmatched rule is a non-self-named ALLERGY rule — one of the rules that fall through the first
		// two branches of corroboratedByTheChart, which is where to read which those are. What this case still pins is the pair of preconditions below: the record goes
		// on hedging `opioid reaction` and states nothing as recorded, beside a finding that hedges it.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(BORROWED_ALIAS));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Dihydrocodeine"), null),
						"Is it safe to give her codeine?");
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Codeine");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// Precondition: the record hedges those words, and states nothing as this chart's own reading —
		// the unmatched condition rule contributes to neither section. Without this the assertion below
		// could pass while the two channels had merely gone silent together.
		assertTrue(record.contains(
				DrugReferenceInjector.UNCORROBORATED_READING_LEAD + "opioid reaction"),
				"precondition: the record hedges the clause, was: " + record);
		assertFalse(record.contains(DrugReferenceInjector.RECORDED_READING_LEAD),
				"precondition: and states nothing as recorded, was: " + record);

		assertEquals(1, findings.size(),
				"one matched rule is one citable record, was: " + findings);
		assertTrue(findings.get(0).contains(CLAUSE),
				"the finding must not assert bare what the record beside it hedges, was: " + findings);
	}

	@Test
	public void theWordsTheFindingPrintsAreNotHedgedWhereAnotherKeyStatesThemAsRecorded()
			throws IOException {
		// The cross-key precedence has to be asked of the string the FINDING prints, and that is not
		// always the string its KEY renders. contraindicationClauses JOINS the distinct notes of the
		// rules a key collapses ("A — B"), while the ledger's sentence prints the winning rule's own
		// note alone (DrugSafetyText.firstNonBlank(c.getNote(), c.getToken())). So as soon as a
		// collapsed key carries a second rule with a different note, a guard asked only of the joined
		// clause cannot see that another key of the same entry states the finding's own words as this
		// chart's reading.
		//
		// Here Levoketoconazole's two self-named allergy rules collapse onto the substance key (issue
		// #146) and render "opioid reaction — other reaction", while only the `levo` rule matches — an
		// allergy recorded as `Levocetirizine` reaches it mid-word and corroborates nothing — so the
		// finding prints "opioid reaction". A CONDITION rule of another key carries that same note and
		// is matched by a recorded `Respiratory depression`; since issue #309 the BOUNDARY leg corroborates it — that
		// recorded condition carries the token as a whole word — so the record states "opioid reaction"
		// as this chart's own reading. It was "corroborated by construction for not being self-named"
		// before #309, and this case now depends on the leg: neuter aMatchedConditionCarriesTheToken
		// and its precondition reddens.
		//
		// Mutate the `contraindicationClause(c)` conjunct of `uncorroborated` away and read the failure.
		//
		// The `levo` note is authored with whitespace around it, and that is what makes this case observe
		// the NORMALISATION as well as the conjunct. The record renders every clause trimmed
		// (contraindicationClauses, through contraindicationClause) while the sentence the ledger builds
		// prints the note as authored, so the guard has to ask contraindicationClause(c) and not the
		// expression that sentence is built from. Replace that call with
		// DrugSafetyText.firstNonBlank(c.getNote(), c.getToken()) and read the failure: the record
		// states `opioid reaction` as this chart's reading while the finding beside it hedges
		// `  opioid reaction`. Measured with the whitespace taken off, that same replacement moved no
		// case's colour in the api suite — so the padding is what holds it, and taking it off would leave
		// the trim asserted in prose and pinned by nothing.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(COLLAPSED_KEY_JOINED_CLAUSE));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Levocetirizine"),
								DrugReferenceTestSupport.set("Respiratory depression")),
						"Is it safe to give her levoketoconazole?");
		String record = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Levoketoconazole");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// Precondition: the record really does state those words as this chart's own reading, which is
		// what the finding must not contradict.
		assertTrue(record.contains(DrugReferenceInjector.RECORDED_READING_LEAD + "opioid reaction"),
				"precondition: the condition rule's key states the clause as recorded, was: " + record);
		// Precondition: and the collapsed allergy key renders a JOIN, so the string it renders is NOT
		// the string the finding prints. Without this the arrangement degenerates into
		// aClauseAnotherKeyOfThisEntryStatesAsRecordedIsNotHedged, where the two strings coincide and
		// either conjunct alone would carry the case.
		assertTrue(record.contains(
				DrugReferenceInjector.UNCORROBORATED_READING_LEAD + "opioid reaction — other reaction"),
				"precondition: the collapsed key renders the two notes joined, was: " + record);

		assertEquals(2, findings.size(),
				"two rules on two keys are two citable records, was: " + findings);
		for (String finding : findings) {
			assertTrue(finding.contains("opioid reaction"),
					"precondition: both sentences print the words the record asserts, was: " + findings);
			assertFalse(finding.contains(CLAUSE),
					"no finding may hedge words the record beside it asserts, was: " + findings);
		}
	}

	@Test
	public void aCorroboratedRuleOnANEIGHBOURRowDoesNotClearTheClauseThatRowsOwnRecordStates()
			throws IOException {
		// The bound on the MAX above, and the direction it was first got wrong in. This ledger's key is
		// the SUBSTANCE, so it spans every ROW of it — while DrugReferenceInjector injects one record
		// per SUBSTANCE, renders it for canonicalRow's row, and resolves its own corroboration MAX over
		// THAT ROW's rules alone. So the sibling row's rules are stated by no record at all, and folding
		// the corroboration answer across the rows re-created the contradiction from the other side: a
		// corroborated rule on the gel row cleared the flag while the tablets record — the only record
		// injected for this substance — went on hedging the tablets rule's clause, in the same injection.
		//
		// So the fold is scoped to ONE ENTRY, and a sentence from another entry brings its own answer
		// with it. Mutate the pre-walk to fold across the rows of a substance — iterate the service's
		// rows sharing this one's substanceGroupKey instead of ref.getContraindications() — and read the
		// failure.
		//
		// What that scoping does NOT buy is agreement on every arrangement of this shape, and the case
		// below it says so: here the two rules TIE on rank, so the sentence that survives is the
		// rendered row's own and the two channels are speaking about one row.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(RULE_ROWS_ONE_SUBSTANCE));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null),
						"Is it safe to give her levoketoconazole?");
		String tablets = DrugReferenceChartTestSupport.referenceTextNaming(chart, "Levoketoconazole (tablets)");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// Precondition: the tablets record really does hedge its own clause, which is what the finding
		// must agree with. Without this the assertion below could pass against a record that states it.
		assertTrue(tablets.contains(DrugReferenceInjector.UNCORROBORATED_READING_LEAD),
				"precondition: the tablets record must hedge its own rule, was: " + tablets);
		assertEquals(1, findings.size(), "one substance is one chip and one finding, was: " + findings);
		assertTrue(findings.get(0).contains("documented levo allergy"),
				"precondition: the incumbent tablets sentence must be the one that survived the tie, "
						+ "was: " + findings);
		assertTrue(findings.get(0).contains(CLAUSE),
				"and the finding must say what that row's own record says, was: " + findings);
	}

	@Test
	public void aSiblingRowsSentenceOutranksTheRenderedRowsAndBringsItsOwnAnswer() throws IOException {
		// ADR Decision 44's declared residue, pinned so it is a known shape rather than a claim nobody
		// re-checks. What issue #308 gives the two injected channels is ONE fold over ONE unit — this
		// entry's matched rules — so where the surviving sentence's row is the row the record renders,
		// the two answer alike. It is not always the same row.
		//
		// ContraindicationChips keys on the SUBSTANCE and keeps the strictly stronger RANK, across rows;
		// the injector injects one record per SUBSTANCE and renders it for canonicalRow's row, whose
		// sections state that row's rules alone. So a sibling row's sentence can replace the rendered
		// row's in the ledger and bring its own (corroborated) answer with it, while the record goes on
		// hedging the rule it does state. Here the gel row's `ketoconazole` rule is named outright by a
		// recorded `Ketoconazole` allergy — rank SELF_NAMED_RULE, corroborated — and outranks the tablets
		// row's `levo` rule, which an allergy recorded as `Levocetirizine` reaches only mid-word and
		// nothing corroborates.
		//
		// This is NOT what #308 changed: on origin/main renderFinding appends no provenance to any
		// finding, so the record hedged and the finding was bare on this arrangement too. Closing it
		// needs a record that states the whole substance's rules, or a ledger whose surviving sentence is
		// the rendered row's — both changes to what the clinician-facing chip and record SAY, which #308
		// is deliberately monotone about. Read the trade-off in ADR Decision 44 before moving either.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(RULE_ROWS_RANK_CROSSING));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null),
						"Is it safe to give her levoketoconazole?");
		List<String> references = DrugReferenceChartTestSupport.referenceTexts(chart);
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		// One record for the substance, not one per rule-bearing row — the premise the residue rests on,
		// asserted rather than assumed, because it is the premise ADR Decision 44 first stated wrongly.
		assertEquals(1, references.size(),
				"one substance is one injected record, whatever its row count, was: " + references);
		assertTrue(references.get(0).contains("Levoketoconazole (tablets)"),
				"precondition: the record is rendered for the tablets row, was: " + references);
		assertTrue(references.get(0).contains(DrugReferenceInjector.UNCORROBORATED_READING_LEAD)
				&& references.get(0).contains("documented levo allergy"),
				"precondition: that record hedges the rule it states, was: " + references);

		assertEquals(1, findings.size(), "one substance is one chip and one finding, was: " + findings);
		assertTrue(findings.get(0).contains("documented ketoconazole allergy"),
				"precondition: the GEL row's sentence is the one that outranked and survived, was: "
						+ findings);
		// The residue itself. Flip this to assertTrue only together with the ADR trade-off: a finding
		// hedging a sibling row's corroborated clause is the false hedge leg 2 of the union exists to
		// prevent, so the fix is not to make this side speak but to make the two sides be about one row.
		assertFalse(findings.get(0).contains(CLAUSE),
				"the surviving sentence brings its own corroborated answer, so the finding states no "
						+ "provenance while the record beside it hedges, was: " + findings);
		assertTrue(findings.get(0).contains(WITHHOLD),
				"and its call is unchanged either way, was: " + findings);
	}

	@Test
	public void theRenderedRowsRecordAssertsWhileTheSurvivingSiblingSentenceHedges()
			throws IOException {
		// The SECOND direction of ADR Decision 44's cross-row residue, and the one this change makes
		// worse rather than merely fails to close. Above, the sibling row's CORROBORATED sentence
		// outranks the rendered row's while the record goes on hedging — record hedges, finding bare,
		// which is what main printed too. Here it runs the other way: the row the record is rendered for
		// (canonicalRow's, the bare one, elected by namesNoRoute) carries the corroborated rule and
		// states its clause as this chart's reading, while the route-qualified sibling's UNCORROBORATED
		// sentence holds the ledger on a rank tie and now brings the hedge with it.
		//
		// Measured, by emptying FINDING_UNCORROBORATED_MATCH so renderFinding appends nothing (what main
		// does): on this arrangement the finding goes bare and the pair AGREES. So this is a divergence
		// the clause creates, and "not a regression, main carried no clause on any arrangement" is not a
		// reason that holds here — adding a clause where main had agreement is how a disagreement gets
		// made. What is true of both directions is that closing them needs a record that states the
		// whole substance's rules or a ledger whose surviving sentence is the rendered row's, both
		// changes to what a clinician-facing surface SAYS; and that the cross-row fold is ruled out
		// separately, by aCorroboratedRuleOnANEIGHBOURRowDoesNotClearTheClauseThatRowsOwnRecordStates.
		//
		// The tablets rule is authored FIRST so it is the ledger's incumbent, which is what makes the
		// uncorroborated sentence the one that survives the 0-0 tie
		// (SELF_NAMED_RULE_MATCHED_BY_CONTAINMENT_ALONE against SELF_NAMED_RULE_WITHOUT_A_NOTE).
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
				DrugReferenceTestSupport.fixtureEntries(RULE_ROWS_RENDERED_ROW_CORROBORATED));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null, null, null,
								DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null),
						"Is it safe to give her levoketoconazole?");
		List<String> references = DrugReferenceChartTestSupport.referenceTexts(chart);
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		assertEquals(1, references.size(),
				"one substance is one injected record, whatever its row count, was: " + references);
		assertTrue(references.get(0).contains(DrugReferenceInjector.RECORDED_READING_LEAD),
				"precondition: the rendered row's own rule is the corroborated one, so its record "
						+ "ASSERTS, was: " + references);
		assertEquals(1, findings.size(), "one substance is one chip and one finding, was: " + findings);
		assertTrue(findings.get(0).contains("documented levo allergy"),
				"precondition: the sibling row's incumbent sentence is the one that survived the tie, "
						+ "was: " + findings);
		// The residue itself, in the direction the governing text did not declare. Flip this to
		// assertFalse only together with ADR Decision 44's trade-off: making this side agree means
		// moving the row one of the two channels speaks for, not widening the fold.
		assertTrue(findings.get(0).contains(CLAUSE),
				"the surviving sentence brings its own uncorroborated answer, so the finding hedges "
						+ "while the record beside it asserts, was: " + findings);
		assertTrue(findings.get(0).contains(WITHHOLD),
				"and its call is unchanged either way, was: " + findings);
	}

	@Test
	public void aRuleTheSubjectMatterGateSKIPSStillCarriesItsClausesCorroboration() throws IOException {
		// The corroboration fold ignores the subject-matter gate, and this is the case that says why.
		// That gate (issue #143) decides which CHIPS a response may raise; whether the chart corroborates
		// a match is a fact about the CHART, and the injected record asks it unscoped. Fold it inside the
		// gate and a corroborated rule the question does not name is skipped before it can carry its key
		// — the record then states the clause as recorded while the finding beside it says nothing
		// corroborates the match, which is issue #308's own defect arriving through a third door.
		//
		// The arrangement puts one rule of a collapsed clause on each side of the gate. Levoketoconazole
		// is an active ORDER the question does not name, so the gated branch runs; its `levo` rule is in
		// subject matter because `levocetirizine` contains that token, while its `ketoconazole` rule —
		// the corroborated one, named outright by a recorded `Ketoconazole` allergy — is not.
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.fixtureEntries(COLLAPSED_KEY));
		PatientChart chart = DrugReferenceChartTestSupport.injectorWithSafety(service)
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(),
						DrugReferenceTestSupport.ctx(60, null,
								DrugReferenceTestSupport.set("Levoketoconazole"), null,
								DrugReferenceTestSupport.set("Ketoconazole", "Levocetirizine"), null),
						"Is levocetirizine safe here?");
		List<String> findings = new ArrayList<String>();
		for (RecordMapping f : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			findings.add(f.getText());
		}

		assertEquals(1, findings.size(), "the gated branch must raise this clause once, was: " + findings);
		assertTrue(findings.get(0).contains("documented levo allergy"),
				"precondition: the rule the gate ADMITS is the one whose sentence is printed, was: "
						+ findings);
		assertFalse(findings.get(0).contains(CLAUSE),
				"and its clause is corroborated by the sibling rule the gate skipped, was: " + findings);
	}

	@Test
	public void anInteractionFindingIsUntouched() {
		// The other type that reaches renderFinding today. It states the strength its rating licenses
		// and nothing else; no interaction is matched against the chart's allergy list at all, so there
		// is no match for this clause to be about.
		String finding = DrugReferenceChartTestSupport
				.injectedSafetyFinding("Is it safe to give warfarin?", "Aspirin", "B01AC06").getText();

		assertFalse(finding.contains(CLAUSE),
				"an interaction finding has no chart match to qualify, was: " + finding);
	}
}
