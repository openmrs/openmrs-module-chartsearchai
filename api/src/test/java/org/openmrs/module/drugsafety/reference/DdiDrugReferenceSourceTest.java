/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.LogCapture;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjector;
import org.openmrs.module.chartsearchai.reference.DrugReferenceInjectorTestSeams;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * Exercises the real {@link DdiDrugReferenceSource} and its behaviour through the real injector
 * and validator (via {@link DrugReferenceTestSupport}). With no OpenMRS context available the
 * source falls back to the bundled {@code /chartsearchai/ddi-knowledge-base.json} — the production
 * default, and since ADR Decision 36 the whole 2283-substance knowledge base rather than the 16-drug
 * excerpt it used to be — so these run the real load/parse/inject/validate paths against the data a
 * default install actually reasons over.
 *
 * <p>The tests that need a slice the knowledge base does not contain, or a bounded one whose partner
 * lists they can state, feed the real {@link DdiDrugReferenceSource#parse} a fixture instead (through
 * the shared {@link DrugReferenceTestSupport#ddiFixtureEntries}, or
 * {@link DrugReferenceTestSupport#ddinterEntries()} for the excerpt); the pipeline exercised is the
 * same, only the dataset is narrowed.
 *
 * <p>Not only parser behaviour: six of these cases specify {@link DrugSafetyValidator}'s
 * one-chip-per-(drug, active order) collapse of issue #115, because the shape that motivates it —
 * several route variants of one drug publishing the same match token — only exists in a DDInter
 * dataset. The shapes only a hand-authored dataset can pose live in
 * {@link InteractionPartnerGroupingTest}. Between them they are the collapse's specification, so a
 * change to it should run both.
 */
public class DdiDrugReferenceSourceTest {

	private static final String SEVERITY = "Major Moderate Minor Unknown";

	private static final String MARKER_FIXTURE = "chartsearchai-test/ddi-field-marker-mechanism.json";

	/** The real mechanism text of KB group 2248, verbatim minus the {@code INTERVAL:} marker. */
	private static final String DOLUTEGRAVIR_MECHANISM = "Coadministration with medications containing "
			+ "polyvalent cations such as aluminum, calcium, iron, or magnesium may decrease the oral "
			+ "bioavailability of dolutegravir. The mechanism of interaction has not been established.";

	/** The real mechanism text of KB group 222, verbatim minus the {@code RECOMMENDED:} marker. */
	private static final String TAZEMETOSTAT_MECHANISM = "Coadministration with tazemetostat may decrease "
			+ "the plasma concentrations and efficacy of hormonal contraceptives. The mechanism involves "
			+ "induction of CYP450 3A4, the isoenzyme primarily responsible for the metabolic clearance of "
			+ "sex hormones.";

	/**
	 * The real mechanism text of KB group 4945, verbatim and entire: it carries no marker, so the
	 * whole string — including its own colon-terminated opening clause — must reach the note.
	 */
	private static final String THEOPHYLLINE_MECHANISM = "Limited and controversial data suggest the "
			+ "following: either there is no significant interaction between theophylline and "
			+ "dihydropyridine calcium channel blockers, or theophylline serum levels increase after the "
			+ "addition of dihydropyridine calcium channel blockers. Data are available for nifedipine. "
			+ "Theophylline dosage should be reduced if necessary, and plasma levels should be checked "
			+ "when clinically necessary and appropriate. Patients should be advised to report any signs "
			+ "of theophylline toxicity including nausea, vomiting, diarrhea, headache, restlessness, "
			+ "insomnia, or irregular heartbeat to their physician.";

	/**
	 * Synthetic fixture group 9997: a seven-word ALL-CAPS run before its colon, one word past the
	 * pattern's bound. No real KB row supplies this shape (the longest real all-caps run is a single
	 * word), so it is the only way to observe the bound.
	 */
	private static final String BOUND_PROBE_MECHANISM = "PATIENTS SHOULD BE ADVISED TO REPORT SIGNS: "
			+ "coadministration may increase the risk of theophylline toxicity.";

	private DrugReference entry(String name) {
		return new DdiDrugReferenceSource().load().stream()
				.filter(r -> name.equalsIgnoreCase(r.getName())).findFirst().orElse(null);
	}

	/** The injected drug-reference record's mapping — the carrier of the citation metadata that is
	 *  deliberately absent from the record text (issue #117). */
	private RecordMapping injectedReference(PatientChart chart) {
		return DrugReferenceTestSupport.injectedReference(chart);
	}

	@Test
	public void loadsBundledDatasetViaClasspathFallback() {
		List<DrugReference> all = new DdiDrugReferenceSource().load();
		assertFalse(all.isEmpty(), "bundled DDI dataset should load via the classpath fallback");
		assertNotNull(entry("Warfarin"), "dataset should contain the Warfarin entry");
	}

	@Test
	public void entriesCarryInteractionsWithSeverityNotes() {
		DrugReference warfarin = entry("Warfarin");
		assertNotNull(warfarin);
		assertFalse(warfarin.getInteractions().isEmpty(),
				"the DDInter source should carry drug-drug interaction rules");
		DrugReference.Interaction nsaid = warfarin.getInteractions().stream()
				.filter(i -> "ibuprofen".equals(i.getToken())).findFirst().orElse(null);
		assertNotNull(nsaid, "Warfarin should list an interaction with ibuprofen");
		assertNotNull(nsaid.getNote(), "the interaction should carry a note");
		String severityWord = nsaid.getNote().split("[ .]", 2)[0];
		assertTrue(SEVERITY.contains(severityWord),
				"the note should begin with the DDInter severity, was: " + nsaid.getNote());
	}

	@Test
	public void v1ScopeIsInteractionsOnly() {
		DrugReference warfarin = entry("Warfarin");
		assertNotNull(warfarin);
		assertTrue(warfarin.getAgeBands().isEmpty(), "V1 carries no dosing bands");
		assertTrue(warfarin.getContraindications().isEmpty(), "V1 carries no contraindications");
	}

	@Test
	public void aliasesIncludeCielConceptNames() {
		boolean anyCombinationAlias = new DdiDrugReferenceSource().load().stream()
				.flatMap(r -> r.getAliases().stream())
				.anyMatch(a -> a.contains("/"));
		assertTrue(anyCombinationAlias,
				"aliases should include CIEL concept names (e.g. combination products)");
	}

	@Test
	public void interactionTokenIsTheGenericRxNormName() {
		// Match on the RxNorm generic name so a DDInter display name that diverges from the CIEL
		// order name still matches: "Acetylsalicylic acid" must surface as the token "aspirin".
		DrugReference warfarin = entry("Warfarin");
		assertNotNull(warfarin);
		assertTrue(warfarin.getInteractions().stream().anyMatch(i -> "aspirin".equals(i.getToken())),
				"the aspirin interaction token should be the generic name 'aspirin'");
	}

	@Test
	public void interactionAtcCodesAreLevel5() {
		// The validator's same-drug skip and order matcher key on level-5 substance codes; a
		// level-4 subgroup here produced a false duplicate-therapy chip on the patient's own drug.
		DrugReference lisinopril = entry("Lisinopril");
		assertNotNull(lisinopril);
		assertTrue(lisinopril.getAtcCodes().contains("C09AA03"),
				"ATC codes should be level-5 substance codes (C09AA03), not level-4 (C09AA): "
						+ lisinopril.getAtcCodes());
	}

	@Test
	public void renderCapBoundsBroadInteractionSets() {
		// A broad interaction set (Warfarin, many partners) must not write every full note into
		// the injected record — that overruns the LLM context window. The render caps what it
		// renders and reports the remainder as a count on the mapping, NOT as a summary sentence in
		// the record (issue #117); the validator still sees every interaction (tested below).
		DrugReferenceInjector injector = DrugReferenceTestSupport.injector(DrugReferenceTestSupport.ddinterService());
		PatientChart result = DrugReferenceInjectorTestSeams.injectRecords(injector, DrugReferenceTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, null, null, null, null), "is warfarin safe to add?");
		String text = result.getText();
		assertTrue(text.contains("Drug reference — Warfarin"), "the Warfarin reference should be injected");
		// The remainder is reported on the record's mapping, not appended to the record text: as a
		// text tail the model recited it into clinician-facing answers (issue #117). Same fact, new
		// carrier — and it is still a precondition for the length assertion below meaning anything.
		assertTrue(injectedReference(result).getWithheldInteractions() > 0,
				"a broad interaction set must be capped, with the remainder reported as withheld");
		int start = text.indexOf("Drug reference — Warfarin");
		int end = text.indexOf('\n', start);
		String line = end > start ? text.substring(start, end) : text.substring(start);
		assertTrue(line.length() < 3000,
				"the capped record must be far smaller than the uncapped full set; was " + line.length());
	}

	@Test
	public void level5AtcSkipsFalseDuplicateTherapyOnTheSameDrug() {
		// Regression: with level-4 codes the same-drug skip missed (entry {C09AA} never contains
		// order C09AA03), firing a false duplicate-therapy chip about the patient's own lisinopril.
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
		List<SafetyWarning> warnings = validator.validate(
				"The patient's lisinopril dose is 10 mg once daily.",
				"What is the patient's lisinopril dose?",
				DrugReferenceTestSupport.ctx(60, null, null, DrugReferenceTestSupport.set("C09AA03"), null, null));
		assertFalse(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "lisinopril"),
				"an active order for the patient's own drug must not raise a duplicate-therapy warning");
	}

	@Test
	public void interactionFiresAgainstOrderNamedByGenericName() {
		// Warfarin's DDInter partner "Acetylsalicylic acid" must fire against an order named
		// "Aspirin" — the token is the generic "aspirin", matched against the order name by word
		// start (DrugReference.matchesOrderName, issue #86), not as a bare substring.
		DrugSafetyValidator validator = DrugReferenceTestSupport.validator(DrugReferenceTestSupport.ddinterService());
		List<SafetyWarning> warnings = validator.validate(
				"Warfarin is a reasonable anticoagulant choice.",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Aspirin"), null, null, null));
		assertTrue(DrugReferenceTestSupport.has(warnings, SafetyWarning.TYPE_INTERACTION, "warfarin"),
				"warfarin's aspirin interaction should fire against an active order named Aspirin");
	}

	/**
	 * The real shared-{@code rxnorm_name} slices — the four Dexamethasone route variants, the two
	 * Sirolimus formulations, the two Iron products and their partners, with their own mechanism
	 * texts — parsed by the real production parser.
	 */
	private static List<DrugReference> routeVariantEntries() throws Exception {
		return DrugReferenceTestSupport.ddiFixtureEntries(DrugReferenceTestSupport.DDI_ROUTE_VARIANTS);
	}
	private static List<DrugReference> markerFixtureEntries() throws Exception {
		return DrugReferenceTestSupport.ddiFixtureEntries(MARKER_FIXTURE);
	}

	/**
	 * Issue #242's other half — the same silence inside a test run rather than on a deployment. A fixture
	 * omitting {@code interactions} parses to nothing, so every assertion written against it holds
	 * whatever the production code does. Issue #242 records two tests of issue #183's measurement pass as
	 * having been in that state, relayed rather than re-derived; no such fixture was ever committed here,
	 * which is why this is a guard rather than a repair.
	 *
	 * <p>{@link DrugReferenceTestSupport#ddiFixtureEntries} is the path every fixture test here takes, and
	 * it reaches the one-argument {@link DdiDrugReferenceSource#parse} form — which has no load status to
	 * report a finding into, and so is exactly where a report could have been dropped for want of a
	 * channel. It is loud instead.
	 */
	@Test
	public void aFixtureOmittingItsInteractionsTableIsLoudWithNoLoadStatusToReportInto() throws Exception {
		List<DrugReference> parsed;
		try (LogCapture capture = LogCapture.on(DrugReferenceTestSupport.REFERENCE_LOGGERS)) {
			parsed = DrugReferenceTestSupport.ddiFixtureEntries(
					DrugReferenceTestSupport.DDI_NO_INTERACTIONS_TABLE);
			assertTrue(
					capture.messagesAt(Level.WARN).toString()
							.contains(DrugReferenceValidity.DATASET_MISSING_A_REQUIRED_TABLE),
					"the WARN must name the rule rather than merely be some warning. Captured: "
							+ capture.describeAll());
		}
		assertTrue(parsed.isEmpty(),
				"and the parse still returns nothing: issue #242's remedy is a report, not a repair");
	}

	private static DrugReference.Interaction interaction(List<DrugReference> entries, String drug, String token) {
		DrugReference ref = entries.stream().filter(r -> drug.equalsIgnoreCase(r.getName())).findFirst()
				.orElseThrow(() -> new AssertionError("fixture should carry the " + drug + " entry"));
		return ref.getInteractions().stream().filter(i -> token.equals(i.getToken())).findFirst()
				.orElseThrow(() -> new AssertionError(drug + " should list an interaction with " + token));
	}

	@Test
	public void residualFieldMarkersAreStrippedFromInteractionNotes() throws Exception {
		// Issue #116: INTERVAL: and RECOMMENDED: are DDInter field markers left over from the
		// upstream monograph's management tag, not prose — 224 and 50 of the full KB's 8234
		// mechanisms respectively. Passed through, the marker reaches the clinician verbatim at
		// the front of a safety chip. The mechanism text after it must survive byte-for-byte.
		List<DrugReference> entries = markerFixtureEntries();

		assertEquals("Major. " + DOLUTEGRAVIR_MECHANISM, interaction(entries, "Dolutegravir", "iron").getNote(),
				"the INTERVAL: marker must be stripped and the mechanism text kept intact");
		assertEquals("Moderate. " + TAZEMETOSTAT_MECHANISM,
				interaction(entries, "Tazemetostat", "ethinyl estradiol").getNote(),
				"the RECOMMENDED: marker must be stripped and the mechanism text kept intact");
	}

	@Test
	public void mechanismTextOutsideTheMarkerShapeIsPassedThroughUnstripped() throws Exception {
		// The other half of a conditional deletion: what the pattern must NOT eat. Stripping is the
		// only place this source deletes clinician-facing text, and over-matching fails silently —
		// no exception, just a note that opens mid-sentence. KB group 4945 is the real negative
		// control: the one row in all 8234 mechanisms whose own opening clause is a sentence ending
		// in a colon. Beheaded, it would read "Minor. either there is no significant interaction ...",
		// losing the "Limited and controversial data suggest" hedge that qualifies the whole finding.
		// It guards the CONJUNCTION of the pattern's constraints, not any one of them: its clause is
		// both mixed-case and seven words long, so measured against the real KB no single loosening
		// reaches it. The six-word bound on its own is pinned by the next test instead.
		assertEquals("Minor. " + THEOPHYLLINE_MECHANISM,
				interaction(markerFixtureEntries(), "Nifedipine", "theophylline").getNote(),
				"a mechanism outside the marker shape must reach the note byte-for-byte");
	}

	@Test
	public void allCapsRunLongerThanTheMarkerBoundIsNotTreatedAsAMarker() throws Exception {
		// Isolates the six-word bound the class javadoc names as a guard ("a shouted sentence ending
		// in a colon is not mistaken for a marker"). Without this the bound is unobservable: the real
		// KB's longest all-caps run is a single word, so deleting {0,5} leaves the whole suite green
		// and the guard silently gone. Synthetic for that reason, and reachable for the same reason
		// group 9998 is — the KB file is operator-editable. Seven ALL-CAPS words then a colon: the
		// shipped pattern must spare it, and it strips the moment the bound alone is loosened.
		String note = interaction(markerFixtureEntries(), "Theophylline", "bound probe").getNote();

		assertEquals("Minor. " + BOUND_PROBE_MECHANISM, note,
				"an all-caps run past the marker bound is a shouted sentence, not a marker, and must survive");
	}

	@Test
	public void markerOnlyMechanismDegradesToTheNoMechanismNote() throws Exception {
		// Edge case: a mechanism whose whole text is the marker carries no mechanism at all, so
		// stripping must fall through to the documented no-mechanism note rather than leave a
		// dangling "Major. ".
		String note = interaction(markerFixtureEntries(), "Dolutegravir", "marker only").getNote();

		assertFalse(note.contains("INTERVAL"), "the marker must not survive stripping, was: " + note);
		assertTrue(note.contains("no mechanism description on file"),
				"a marker-only mechanism must degrade to the no-mechanism note, was: " + note);
	}

	@Test
	public void interactionChipDetailIsFreeOfTheResidualFieldMarker() throws Exception {
		// The clinician-facing leak, through the real validator: this is the live-observed chip
		// (Melissa Wright, "Can I start dolutegravir?", active order iron) that read
		// "... — Major. INTERVAL: Coadministration with medications containing polyvalent cations".
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.serviceWith(markerFixtureEntries()));

		List<SafetyWarning> warnings = validator.validate(
				"Dolutegravir would be a reasonable option.", "Can I start dolutegravir?",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron"), null, null, null));

		assertEquals(1, warnings.size(), "the fixture pair must yield exactly one chip, was: " + warnings);
		assertEquals("Dolutegravir interacts with active order Iron — Major. " + DOLUTEGRAVIR_MECHANISM,
				warnings.get(0).getDetail(),
				"the chip detail must read as a sentence, with the mechanism text intact");
	}

	@Test
	public void injectedReferenceTextIsFreeOfTheResidualFieldMarker() throws Exception {
		// The other leak path named in the issue: the note is also the grounding text the model
		// cites, so the marker reached the prompt as well. One fix at the parse boundary covers
		// every consumer, because the mechanism text has a single point of consumption; this pins
		// the reference record, and the test below pins the other prompt renderer.
		DrugReferenceInjector injector = DrugReferenceTestSupport
				.injector(DrugReferenceTestSupport.serviceWith(markerFixtureEntries()));

		PatientChart result = DrugReferenceInjectorTestSeams.injectRecords(injector, DrugReferenceTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron"), null, null, null),
				"Can I start dolutegravir?");

		String text = result.getText();
		assertTrue(text.contains("Drug reference — Dolutegravir"), "the Dolutegravir reference should be injected");
		assertFalse(text.contains("INTERVAL"),
				"no field marker may reach the grounding text the model cites, was: " + text);
		assertTrue(text.contains(DOLUTEGRAVIR_MECHANISM),
				"the mechanism text must survive in the injected record, was: " + text);
	}

	@Test
	public void injectedSafetyFindingIsFreeOfTheResidualFieldMarker() throws Exception {
		// The prompt carries the note through TWO renderers, not one: the reference record asserted
		// above (DrugReferenceInjector.render) and the pre-answer safety finding (#110,
		// DrugReferenceInjector.renderFinding), which reuses the chip detail verbatim and which the
		// model is steered to report before anything else. The finding record only exists when the
		// validator is wired, so the reference-record test above — which wires none — never sees this
		// line: on 13690b1 it read "Safety finding — Dolutegravir: Dolutegravir interacts with active
		// order iron — Major. INTERVAL: Coadministration ...", the marker in the highest-signal line
		// of the prompt.
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(markerFixtureEntries());
		DrugReferenceInjector injector = DrugReferenceTestSupport.injector(service);
		DrugReferenceInjectorTestSeams.setDrugSafetyValidator(injector, DrugReferenceTestSupport.validator(service));

		PatientChart result = DrugReferenceInjectorTestSeams.injectRecords(injector, DrugReferenceTestSupport.oneRecordChart(),
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron"), null, null, null),
				"Can I start dolutegravir?");

		List<RecordMapping> findings = DrugReferenceTestSupport.injectedFindings(result);

		assertEquals(1, findings.size(),
				"the fixture pair must yield exactly one citable safety finding, was: " + result.getText());
		// The strength clause every injected finding now states (#283) is taken from the production
		// constant rather than spelled out: this assertion guards the field marker and the sentence
		// shape, and its wording is pinned by literal in SafetyFindingSeverityStrengthTest, which is
		// where a reword should fail. Spelling it out here would make one property fail in two files.
		assertEquals("Safety finding — Dolutegravir: Dolutegravir interacts with active order Iron — Major. "
				+ DOLUTEGRAVIR_MECHANISM + DrugReferenceInjector.STRENGTH_WITHHOLD,
				findings.get(0).getText(),
				"the finding line the model reads first must read as a sentence, with no field marker");
		assertFalse(result.getText().contains("INTERVAL"),
				"no field marker may reach the prompt through either renderer, was: " + result.getText());
	}

	private static DrugSafetyValidator routeVariantValidator() throws Exception {
		return DrugReferenceTestSupport.validator(DrugReferenceTestSupport.serviceWith(routeVariantEntries()));
	}

	@Test
	public void routeVariantsOfOneGenericParseAsDistinctEntriesKeepingPerVariantSeverities() throws Exception {
		// Real slice (#115): DDInter carries one entry per ROUTE VARIANT, and all four Dexamethasone
		// variants publish rxnorm_name "dexamethasone" plus an identical ATC list. The route
		// distinction is clinically real — topical dexamethasone does not have systemic
		// dexamethasone's interaction profile, which is why Voxelotor is rated Major against the
		// systemic variant, Moderate against two others, and carries no row at all against the
		// topical one (three rows over four variants) — so the DATASET must stay unflattened and the
		// one-chip-per-pair decision belongs to the validator (pinned below).
		List<DrugReference> entries = routeVariantEntries();
		List<DrugReference> variants = entries.stream()
				.filter(r -> r.getName().startsWith("Dexamethasone")).collect(Collectors.toList());
		assertEquals(4, variants.size(), "the four route variants must parse as four entries");
		assertEquals(4, variants.stream().map(DrugReference::getId).distinct().count(),
				"route variants sharing a RxCUI must not collapse to one id");

		DrugReference voxelotor = entries.stream().filter(r -> "Voxelotor".equals(r.getName()))
				.findFirst().orElseThrow();
		List<String> severities = voxelotor.getInteractions().stream()
				.filter(i -> "dexamethasone".equals(i.getToken()))
				.map(DrugReference.Interaction::getSeverity).collect(Collectors.toList());
		assertEquals(Arrays.asList("Major", "Moderate", "Moderate"), severities,
				"each variant's row must keep its own severity — flattening the dataset is the wrong fix");
	}

	@Test
	public void oneActiveOrderMatchingSeveralRouteVariantsRaisesOneChipAtTheHighestSeverity() throws Exception {
		// Live-reproduced twice on the 3.7.1 standalone (Margaret King, one active order
		// "Dexamethasone 4mg", "Is it safe to give voxelotor?"): THREE chips for the one pair —
		// Major + Moderate + Moderate, the last two byte-identical — because the single order name
		// matches the shared "dexamethasone" token on every variant's row. One drug against one
		// active order is one chip, and it must carry the most severe rating the pair publishes.
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Voxelotor could be started.", "Is it safe to give voxelotor?",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Dexamethasone 4mg"),
						null, null, null));

		assertEquals(1, warnings.size(),
				"one drug against one active order must raise exactly one chip, was: " + warnings);
		String detail = warnings.get(0).getDetail();
		assertTrue(detail.startsWith("Voxelotor interacts with active order Dexamethasone — Major. "),
				"the surviving chip must carry the pair's most severe rating, was: " + detail);
		assertFalse(detail.contains("Cushing"),
				"the surviving note must be the Major row's mechanism, not a Moderate variant's, was: " + detail);
	}

	@Test
	public void partnersWhoseNotesAreIdenticalAreOneChipThatNamesEachOfThem() throws Exception {
		// Voxelotor's Phenytoin row shares the systemic Dexamethasone row's mechanism group, so the two
		// notes are the same string at the same severity. This used to assert a chip apiece, on the
		// reasoning that a note-keyed dedup "would silently drop one of two genuinely different
		// warnings" — and that hazard is real and still guarded: what the collapse may NEVER do is lose
		// a partner. It does not. It states the shared sentence once and names both orders in it, which
		// is what the assertions below pin.
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Voxelotor could be started.", "Is it safe to give voxelotor?",
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Dexamethasone 4mg", "Phenytoin 100mg"),
						null, null, null));

		assertEquals(1, warnings.size(),
				"one mechanism, one chip — the sentence does not vary between them, was: " + warnings);
		String detail = warnings.get(0).getDetail();
		assertTrue(detail.contains("Dexamethasone"),
				"dexamethasone must still be named, was: " + detail);
		assertTrue(detail.contains("Phenytoin"),
				"and phenytoin must still be named — neither warning may be silently dropped, was: "
						+ detail);
	}

	@Test
	public void strongestSeverityWinsEvenWhenItIsNeitherTheFirstRowNorTheLongestNote() throws Exception {
		// Real slice: Lapatinib carries two rows against the shared token "sirolimus" — Sirolimus
		// (Moderate, a 285-char mechanism inside a 295-char note) at dataset position 2 and Sirolimus
		// (protein-bound) (Major, 280 inside 287) at position 4; the note is what the tie-break
		// compares, and it carries the severity prefix. The Major row is neither the first match nor the longest
		// note, so this is the arrangement that separates "most severe wins" from "keep the first
		// row" and from "keep the longest note", both of which would pass the dexamethasone case.
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Lapatinib could be started.", "Is it safe to give lapatinib?",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Sirolimus 2mg"),
						null, null, null));

		assertEquals(1, warnings.size(),
				"the two sirolimus rows must collapse to one chip, was: " + warnings);
		assertTrue(warnings.get(0).getDetail()
				.startsWith("Lapatinib interacts with active order Sirolimus — Major. "),
				"the chip must carry the Major rating even though its row is neither first nor longest,"
						+ " was: " + warnings.get(0).getDetail());
	}

	@Test
	public void equalSeveritiesKeepTheRowCarryingTheFullerMechanismNote() throws Exception {
		// Real slice — the pair in #115's description: Dolutegravir carries two Major rows against the
		// shared token "iron" (Iron (bisglycinate) then Iron). Severity cannot separate them, and the
		// second row's note is a strict superset of the first's — the 55-character surplus is the
		// sentence "The mechanism of interaction has not been established." — so the tie-break must
		// keep the fuller note rather than the dataset's first row. The lengths the tie-break compares
		// are 171 and 226: this row is the one mechanism in the fixture that #116 strips a residual
		// INTERVAL: marker from, so the comparison reads the POST-strip text (236 before), which is
		// why the expected value here is main's own DOLUTEGRAVIR_MECHANISM constant — the same
		// stripped text, asserted whole rather than by prefix.
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Dolutegravir could be started.", "Can I start dolutegravir?",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Iron 65mg"),
						null, null, null));

		assertEquals(1, warnings.size(),
				"the two iron rows must collapse to one chip, was: " + warnings);
		assertEquals("Dolutegravir interacts with active order Iron — Major. " + DOLUTEGRAVIR_MECHANISM,
				warnings.get(0).getDetail(),
				"the surviving chip must carry the fuller of the two equally-rated notes");
	}

	@Test
	public void theMostSevereChipLeadsEvenWhereItsGroupsWinnerWasDecidedLast() throws Exception {
		// Real slice: Dolutegravir's rows in dataset order are phenytoin (Major), iron (Major, the
		// shorter note), dexamethasone (Minor), iron (Major, the fuller note). With iron AND
		// dexamethasone both active, iron's group is opened first, dexamethasone's group is opened
		// next, and only THEN does iron's second row take its group — so this is the arrangement in
		// which a collapse that re-inserts a replaced winner (a HashMap, or remove-then-put) puts
		// dexamethasone's chip ahead of iron's. The clinician reads the list top-down, so the most
		// severe finding must not be demoted by the mechanics of the collapse.
		//
		// Since issue #346 that outcome is over-determined here: iron is Major and dexamethasone
		// Minor, so the arm's own ordering puts iron first whatever the collapse does, and this case
		// no longer reddens on the re-insertion. What still pins the collapse is
		// replacingAGroupsWinnerLeavesATiedPartnerBehindIt, over partners the severity ordering
		// cannot separate. What this case still states, and what its name now says, is the outcome
		// rather than the mechanism: the Major chip leads, whichever order the collapse left the two
		// groups in.
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Dolutegravir could be started.", "Is it safe to start dolutegravir?",
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Iron 65mg", "Dexamethasone 4mg"), null, null, null));

		assertEquals(2, warnings.size(),
				"two active partners must raise two chips, was: " + warnings);
		// Asserted on the partner and rating only, not on the winning row's mechanism prose — which
		// row wins the iron group is equalSeveritiesKeepTheRowCarryingTheFullerMechanismNote's
		// business, and pinning its opening words here would couple this case to the note text.
		assertTrue(warnings.get(0).getDetail()
				.startsWith("Dolutegravir interacts with active order Iron — Major. "),
				"iron is Major and dexamethasone Minor, so the arm's ordering must lead with iron even"
						+ " though iron's group winner was decided last — before issue #346 what kept"
						+ " it there was the dataset's own order of first appearance, was: "
						+ warnings.get(0).getDetail());
		assertTrue(warnings.get(1).getDetail()
				.startsWith("Dolutegravir interacts with active order Dexamethasone — Minor. "),
				"dexamethasone's chip must stay second, was: " + warnings.get(1).getDetail());
	}

	/**
	 * The collapse's own half of the chip order, over partners the arm's ordering cannot separate.
	 *
	 * <p>Issue #346 made this arm append its findings strongest first, which took the collapse's
	 * positional guard away from
	 * {@link #theMostSevereChipLeadsEvenWhereItsGroupsWinnerWasDecidedLast} — that case's iron is Major
	 * and its dexamethasone Minor, so the sort now decides their order on its own and a re-inserted
	 * winner is invisible to it. This case restores the guard, on the same slice under a different
	 * SUBJECT.
	 *
	 * <p>Sirolimus and Sirolimus (protein-bound) are one substance, so this arm rules over both rows.
	 * The plain row opens lapatinib's group at Moderate, then phenytoin's at Major, then voxelotor's at
	 * Moderate; the protein-bound row afterwards raises lapatinib and voxelotor to Major, and leaves
	 * phenytoin's group alone — Major ties Major, and the route step keeps the unqualified row. So all
	 * three partners end Major, nothing about severity can separate them, and their order is
	 * {@code bestRulePerPartner}'s grouping alone. Phenytoin is the reference point precisely because
	 * it is the one group NOT replaced: a LinkedHashMap keeps a re-put key where it was and leaves
	 * lapatinib ahead of it, while a HashMap or a remove-then-put moves lapatinib behind it.
	 */
	@Test
	public void replacingAGroupsWinnerLeavesATiedPartnerBehindIt() throws Exception {
		List<SafetyWarning> warnings = routeVariantValidator().validate(
				"Sirolimus could be started.", "Is it safe to start sirolimus?",
				DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport
						.set("Lapatinib 250mg", "Phenytoin 100mg", "Voxelotor 500mg"), null, null, null));

		// TWO chips and not three: lapatinib and voxelotor end on one mechanism and collapse into one
		// statement, phenytoin keeps its own. The ORDERING property this case exists for survives that
		// intact and is still observable — lapatinib's group is still ahead of phenytoin's.
		assertEquals(2, warnings.size(),
			"lapatinib and voxelotor share a mechanism and state it once; phenytoin states its own,"
					+ " was: " + warnings);
		for (SafetyWarning warning : warnings) {
			assertEquals("Major", warning.getSeverity(),
				"all three partners end Major, so nothing about severity may separate them, was: "
						+ warnings);
		}
		assertTrue(warnings.get(0).getDetail()
				.startsWith("Sirolimus interacts with active order Lapatinib and Voxelotor — Major. "),
			"lapatinib's group is opened before phenytoin's, so replacing its winner afterwards must"
					+ " not move it behind phenytoin — and voxelotor, which shares its mechanism, is"
					+ " named by that same chip, was: " + warnings.get(0).getDetail());
		assertTrue(warnings.get(1).getDetail()
				.startsWith("Sirolimus interacts with active order Phenytoin — Major. "),
			"phenytoin's chip must stay second, was: " + warnings.get(1).getDetail());
	}

	@Test
	public void sharedRxcuiDoesNotCollapseEntryIds() throws Exception {
		// Real slice: three Lidocaine route variants all map to RxCUI 6387. The injector dedups
		// citations by id, so the rxcui is used only when unique — else the DDInter id — keeping
		// the three entries distinct rather than collapsing to one.
		List<DrugReference> entries = DrugReferenceTestSupport
				.ddiFixtureEntries(DrugReferenceTestSupport.DDI_RXCUI_COLLISION);
		assertEquals(3, entries.size(), "fixture has three Lidocaine variants");
		long distinctIds = entries.stream().map(DrugReference::getId).distinct().count();
		assertEquals(3, distinctIds, "variants sharing a RxCUI must not collapse to one id");
	}
}
