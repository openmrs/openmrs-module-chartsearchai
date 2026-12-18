/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.web.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.beans.Introspector;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.api.ChartSearchService;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.reference.SafetyWarningFixtures;
import org.openmrs.module.chartsearchai.reference.SafetyWarningReadings;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;

/**
 * Wire contract for the {@code safetyWarnings} chip object: the rating a chip was RAISED and ORDERED
 * on reaches the client as a field, so that badging a Major differently from a Minor does not mean
 * substring-matching the clinician-facing English inside {@code detail} (issue #340).
 *
 * <p>Before this, {@code ChartSearchAiRestController.serializeSafetyWarnings} wrote {@code type},
 * {@code drug} and {@code detail}, and {@link SafetyWarning#getSeverity()} — public, populated by
 * every rated arm, and the rating the two PAIRWISE arms order their own chips by before
 * {@code DrugSafetyValidator.maxPairChips} cuts the list — stopped there. The only surviving trace of
 * it on the wire was a word in the middle of prose the module rewords freely, and this repo already
 * carries a reader that has to parse it: {@code eval/drift-metric/score_probe_safety.py}'s
 * {@code CHIP_SEVERITY} regex, whose own comment calls that "the fault issue #207 exists to have
 * removed".
 *
 * <p><b>The prose is not a fallback — though on the shipped dataset it currently looks like one.</b>
 * {@code DdiDrugReferenceSource.noteFor} builds every DDInter note as
 * {@code severity + ". " + mechanism}, or as {@code severity + " severity interaction (…)."} where the
 * row has no mechanism text, and {@code DrugSafetyValidator.interactionWarning} appends that note
 * after an em dash — so over the shipped KB's 590,312 links there is no rated rule whose chip fails
 * to name its rating (measured; no note is null or blank either). What a parse rests on there is only
 * that {@code detail} is prose this module rewords freely. On an operator {@code sourceFormat=json}
 * dataset it breaks outright: note and rating are independently authored, so a rule may carry no note
 * — the branch above appends nothing and the rating is nowhere in the sentence — or one whose leading
 * word is a different rating. Both are pinned, in
 * {@link #theRatingIsPublishedEvenWhereTheProseNamesItNowhere}.
 *
 * <p>Driven through the real controller, at all three ANSWER emission sites: the blocking
 * {@code /search} handler, the SSE {@code done} event, and the {@code grounded} event of the
 * async-grounding path. Since issue #336 those three reach the serializer through
 * {@code putSafetyChips} rather than each naming it, so one edit governs all three — but covering one
 * site would still prove the serializer and not that the other two emit at all, which is the reason
 * {@code ChartSearchAiSearchResponseGroupingTest} exists for its own endpoint. A fourth surface
 * carries chips since issue #280 — {@code GET /chartsearchai/chartalerts} — and is deliberately NOT
 * driven here: it publishes no answer, so nothing above about {@code putSafetyChips} governs it, and
 * {@code ChartSearchAiChartAlertsTest} is its own wire contract. What that class asserts, and what
 * keeps the two surfaces one shape, is that its {@code alerts} objects carry the same keys a
 * {@code /search} chip carries — read off a {@code /search} chip rather than listed. The two SSE sites are also the ones whose ACTUAL JSON can be read back, since the
 * controller serializes those payloads itself with a default {@link ObjectMapper}; so it is there
 * that "the key is present and null" is asserted of the bytes a client receives, rather than of a
 * {@code Map} Spring has not serialized yet.
 *
 * <p>The stubbed {@link ChartSearchService} is this package's established seam for a wire-contract
 * test — {@code omod/pom.xml} declares no {@code chartsearchai-api} test-jar, so the api-side
 * fixtures that drive the real {@code DrugSafetyValidator} are not reachable from here. What that
 * seam leaves to the api suite is that the real arms populate the rating at all, which
 * {@code DrugSafetyQuestionPairInteractionTest} asserts of chips built by the real validator, and
 * which several strength-clause cases depend on besides — null the rating at the arms that build a
 * chip and read the failures rather than trusting a list here, since #283 gave that value a second
 * class of reader. One negative is worth stating because it is the guard a reader would reach for
 * first and it does NOT hold: {@code DrugSafetyInteractionSeverityFloorTest} is not a guard for this
 * at all — it asserts the dataset ROW's rating and the floor's filtering, never a chip's, and stays
 * green under that mutation. What is unique to this class, and missing without it, is whether the
 * value survives the last step.
 */
public class ChartSearchAiSafetyWarningSeverityWireTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/**
	 * Chips 8 and 9 share this sentence and differ only in their provenance answer.
	 *
	 * <p><b>It is a self-named ALLERGY RULE's sentence, and that is the fact under test rather than a
	 * detail of the fixture</b> (issue <a
	 * href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/412">#412</a>). ADR Decision
	 * 92 carries why — the population this key is published for, and what it cost to leave half of it
	 * unexercised — and is the home of that argument rather than this javadoc.
	 *
	 * <p>What belongs here is the instrument: AND the serializer's put with
	 * {@code warning.getDetail().contains("active condition")}, which leaves
	 * {@code ChartSearchAiUncorroboratedChartMatchTest.theSerializerPublishesTheChipsOwnProvenanceAnswer}
	 * satisfied — one key write and one accessor read — and build from the root. On this change's own
	 * branch that was green before this sentence moved, and
	 * {@link #everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire} red after it. Re-apply it and
	 * read the failure.
	 *
	 * <p>The rule arm's real sentence and not an invented one:
	 * {@code SelfNamedAllergyRuleFoldTest.anAllergyToTheDrugItselfIsOneChipAndKeepsTheCuratedNote}
	 * asserts this exact string off a real {@code DrugSafetyValidator.validate} run over
	 * {@code DrugReferenceTestSupport.curatedService()}, the module's own bundled seed — and its class
	 * names the population, so the one pointer carries both halves. Cited rather than re-derived from
	 * the composition {@code DrugSafetyValidator} writes it with: a copy of that expression here would
	 * go stale silently, while the cited assertion reddens.
	 *
	 * <p>That case records the allergen {@code ibuprofen}, which corroborates the rule, so its chip
	 * answers FALSE — it pins the SENTENCE and not the pairing this fixture is for. The pairing is ADR
	 * Decision 92's own reachability measurement: on this same seed a recorded allergen
	 * {@code Dexibuprofen} raises this sentence answering TRUE.
	 */
	private static final String UNCORROBORATED_CONTRAINDICATION =
			"Ibuprofen is contraindicated by an active allergy: documented ibuprofen allergy";

	/**
	 * Chip 14's warning, the one the fixture's answer states (ADR Decision 124), and chip 18's, the one naming its
	 * finding's record number: the answer sets both on the chip it carries rather than on the warning (ADR Decision
	 * 839), which {@link #fixtureChips()} does by these warnings' identity.
	 */
	private static final SafetyWarning STATED_CHIP = SafetyWarningFixtures.recordedAllergenContraindication("Ibuprofen",
		"The patient has a recorded allergy to Ibuprofen.", true);

	private static final SafetyWarning CITED_CHIP = new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Fluconazole",
		"Fluconazole interacts with active order Lidocaine — Moderate.", "Moderate");

	/**
	 * The fixture's warnings as the stub's answer carries them: chip 14 stated, chip 18 naming record 50, the only ones
	 * either way, so a put hardcoded to {@code false} or dropping the number disagrees with one of them.
	 */
	private static List<AnswerChip> fixtureChips() {
		List<AnswerChip> chips = new ArrayList<AnswerChip>();
		for (SafetyWarning warning : fixtureWarnings()) {
			AnswerChip chip = new AnswerChip(warning);
			chips.add(warning == STATED_CHIP ? chip.withStatedInTheAnswer(true)
					: warning == CITED_CHIP ? chip.withFindingCitation(Integer.valueOf(50)) : chip);
		}
		return chips;
	}

	/**
	 * The fixture chips. <b>The cases below index this list positionally, so the indices are the
	 * contract</b> — inserting or reordering a chip retargets them silently, and only some of the
	 * reads carry a {@code precondition:} assertion that would catch it. Do not count on which: add a
	 * chip in the middle and read the failures.
	 *
	 * <ul>
	 *   <li>0, 1, 3, 4 — drawn from issue #340's own measured response (patient
	 *       {@code 763e6e5f-…}, "Please screen her current medications for drug interactions.",
	 *       which returned two Major and one Minor interaction and two contraindications): here one
	 *       rated Major and one rated Minor interaction on a single drug, and two
	 *       contraindications.</li>
	 *   <li>2 — a rated rule carrying NO note, so its rating appears nowhere in its own
	 *       {@code detail}. An operator {@code sourceFormat=json} shape: the shipped DDInter dataset
	 *       cannot produce it, because {@code DdiDrugReferenceSource.noteFor} always writes a note and
	 *       always leads it with the rating.</li>
	 *   <li>5 — a rating the module does not RECOGNISE, which it treats exactly as it treats null and
	 *       which must still reach the wire as the dataset wrote it.</li>
	 *   <li>6 — a chip whose sentence and rating DISAGREE, which is what makes
	 *       {@link #theRatingIsPublishedEvenWhereTheProseNamesItNowhere} able to tell a field read
	 *       from a parse that falls back to the field.</li>
	 *   <li>7 — a chip carrying a NON-EMPTY {@code chartOrderBridges} (issue #347), and it is here for
	 *       {@link #everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire} rather than for a
	 *       case of its own. That guard compares each accessor's own reading against the value the
	 *       wire carries; with every fixture chip bridging nothing, two empty lists compare equal
	 *       without touching an element, so a serializer that RESHAPED the bridges — into maps, or
	 *       into a rendered sentence — passed it. Appended rather than inserted, because the cases
	 *       above index this list positionally.</li>
	 *   <li>8 and 9 — a PAIR carrying one sentence and differing only in
	 *       {@code SafetyWarning.restsOnAnUncorroboratedChartMatch()}, appended for
	 *       {@link #everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire} on issue #374. Chip 8
	 *       is here for the reason chip 7 was appended for #347's key — with every chip answering false, a
	 *       hardcoded false agrees with all of them and that guard cannot see it. Chip 9 is the reason
	 *       that is not enough: a value re-derived from another published field also agrees with every
	 *       chip, until two chips share every other field. Built by the curated-rule arm's own
	 *       package-private factory through {@code SafetyWarningFixtures}, and by the public
	 *       constructor, respectively. <b>Their sentence is a self-named ALLERGY RULE's since issue
	 *       #412</b> —
	 *       {@link #UNCORROBORATED_CONTRAINDICATION} carries why, and what it buys is the
	 *       CONDITION-scoped half of the one axis the chip 8/9 pair cannot reach by itself; the
	 *       ALLERGY-scoped half is {@code ChartSearchAiUncorroboratedChartMatchTest}'s chip 0.</li>
	 *   <li>10 and 11 — the same pair shape for {@code SafetyWarning.isAboutAnEndedOrder()} (issue
	 *       #472): one sentence, differing only in that answer, so neither a hardcoded {@code false}
	 *       nor a value re-derived from another field agrees with every chip. Chip 10 also carries
	 *       {@code getEndedOrderStopDate()}, so a hardcoded {@code null} for that key disagrees with
	 *       it.</li>
	 *   <li>12 and 13 — the same pair shape for {@code SafetyWarning.isAboutACurrentMedication()} (issue
	 *       #527), on a curated condition rule's sentence, which that arm writes alike for one of her
	 *       active orders and for a drug put in play. <b>Not the allergen arm's sentence</b>, which is the
	 *       pair {@code ChartSearchAiCurrentMedicationReferentTest} carries: ADR Decision 92 records that
	 *       two fixtures whose {@code true}-answering chips came from one population let a serializer
	 *       narrowing the published value to that population pass the whole build (issue #412), so each
	 *       fixture holds a population of its own.</li>
	 *   <li>14 — a chip the answer states, as {@code ConflictingOrderStatement} states one (ADR Decision 124):
	 *       {@link #fixtureChips()} marks it so (ADR Decision 839).</li>
	 *   <li>15 — a chip naming a NON-EMPTY {@code currentMedicationOrders} (issue #552), for chip 7's
	 *       reason.</li>
	 * </ul>
	 */
	private static List<SafetyWarning> fixtureWarnings() {
		return Arrays.asList(
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Lidocaine",
						"Lidocaine interacts with active order metoclopramide — Major. Coadministration of "
								+ "local anesthetics with methemoglobin-inducing agents raises the risk of "
								+ "methemoglobinemia.",
						"Major"),
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Lidocaine",
						"Lidocaine interacts with active order neomycin — Minor. Limited in vitro data "
								+ "suggest additive neuromuscular blockade.",
						"Minor"),
				// A rated rule carrying NO note: interactionWarning appends one only when there is one,
				// so the rating is on the chip and nowhere in its sentence. A json-dataset shape — the
				// ddinter parser writes a note for every row, and always leads it with the rating.
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Warfarin",
						"Warfarin interacts with active order aspirin", "Moderate"),
				// Contraindications carry no rating at all — the arms that raise one use the
				// three-argument constructor. Null here is a real statement, not a missing value.
				new SafetyWarning(SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen",
						"Ibuprofen is contraindicated by a documented Severe allergy to Aspirin."),
				new SafetyWarning(SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen",
						"Ibuprofen is contraindicated by the recorded condition Peptic ulcer disease."),
				// An operator's json dataset writes its own vocabulary: DrugReference.Interaction's
				// severity is a plain Jackson-bound string with no vocabulary check over it.
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Phenelzine",
						"Phenelzine interacts with active order selegiline — Severe. Operator-authored rule.",
						"Severe"),
				// The two DISAGREEING, which a json dataset reaches immediately: the note and the rating
				// are independently authored fields, so a curated note may open on a rating word that is
				// not the rule's. score_probe_safety.py records this exact hazard for its own prose
				// parse — "a curated note opening 'Major bleeding risk…' would read as a Major rating
				// for a rule the module rates as null".
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Tramadol",
						"Tramadol interacts with active order sertraline — Major bleeding risk is not what "
								+ "this rule is rated.",
						"Minor"),
				// Two bridges rather than one, so an accessor comparison that comes down to list SIZE
				// alone still has an element to read; the two halves differ from each other in both
				// fields, so a serializer transposing them cannot pass.
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Ibuprofen",
						"Ibuprofen interacts with active order Acetylsalicylic acid (aspirin) — Major.",
						"Major",
						Arrays.asList(
								new SafetyWarning.ChartOrderBridge("Ibuprofen", "Advil 400mg"),
								new SafetyWarning.ChartOrderBridge("Acetylsalicylic acid (aspirin)",
										"Aspirin 81mg"))),
				// Mutate the put to `false` and read this class's failure. SafetyWarningFixtures' own
				// javadoc carries why reaching the package-private factory from here is not a widening
				// of production API. The drug moves with the sentence, so the chip is one the
				// contraindication arm would really build (issue #412).
				SafetyWarningFixtures.uncorroboratedContraindication("Ibuprofen",
						UNCORROBORATED_CONTRAINDICATION),
				// Chip 8's sentence VERBATIM, answering false. Without it every other published field
				// separates the two answers, so a value re-derived from `detail` agrees with the
				// accessor on every chip in the list and the comparison below passes — measured on
				// this change's polish round, with the real put commented out and a sniff beside it.
				// Delete this chip, re-apply that mutation and read THIS CLASS go green. Not the build:
				// since #412 the two fixtures' true chips carry different sentences, so the sibling
				// class reddens on a detail-sniff this one no longer sees.
				new SafetyWarning(SafetyWarning.TYPE_CONTRAINDICATION, "Ibuprofen",
						UNCORROBORATED_CONTRAINDICATION),
				// Chips 10 and 11: one sentence, differing only in SafetyWarning.isAboutAnEndedOrder()
				// (issue #472) — the pair the #374 comment above explains, one key over. Mutate the put
				// to `false` and read this class's failure. Chip 10 carries a stop date and chip 11 none,
				// so a hardcoded null endedOrderStopDate disagrees with chip 10.
				SafetyWarningFixtures.endedOrderInteraction("Rifampicin",
						"Rifampicin interacts with active order Nevirapine — Major.", "Major",
						new java.util.Date(1767225600000L)),
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Rifampicin",
						"Rifampicin interacts with active order Nevirapine — Major.", "Major"),
				// Chips 12 and 13: one sentence, differing only in SafetyWarning.isAboutACurrentMedication()
				// (issue #527), both built by the curated-rule arm's own factory — the curated seed's
				// peptic-ulcer rule as that arm words it. Mutate the put to `false` and read this class's
				// failure.
				SafetyWarningFixtures.curatedRuleContraindication("Ibuprofen",
						"Ibuprofen is contraindicated by an active condition: active peptic ulcer disease", true),
				SafetyWarningFixtures.curatedRuleContraindication("Ibuprofen",
						"Ibuprofen is contraindicated by an active condition: active peptic ulcer disease", false),
				// Chip 14: the allergen arm's current-medication chip once an answer to an allergy question
				// states it (ADR Decision 124) — the only chip fixtureChips() marks stated, so a put hardcoded
				// to `false` disagrees with it. Mutate the put and read this class's failure.
				STATED_CHIP,
				// Chip 15: a current-medication chip naming the TWO orders it is about (issue #552), so the
				// accessor guard compares a non-empty currentMedicationOrders element by element, and a
				// serializer reshaping the entries into maps or sentences disagrees with it — chip 7's
				// reason, for this key. The second order has no readable uuid, which the key still lists.
				SafetyWarningFixtures.aboutCurrentOrders(SafetyWarningFixtures.recordedAllergenContraindication(
						"Ibuprofen", "The patient has a recorded allergy to Ibuprofen.", true),
						SafetyWarningFixtures.activeOrder("uuid-advil", "Advil 400mg"),
						SafetyWarningFixtures.activeOrder(null, "Nurofen 200mg")),
				// Chip 16: a current-medication chip beside a question about another drug — the only chip here
				// answering SafetyWarning.isAboutAnotherOfHerMedications() true, so a put hardcoded to `false`
				// disagrees with it. Mutate the put and read this class's failure.
				SafetyWarningFixtures.aboutAnotherOfHerMedications(SafetyWarningFixtures.aboutCurrentOrders(
						SafetyWarningFixtures.recordedAllergenContraindication("Lidocaine",
								"The patient has a recorded allergy to Lidocaine.", true),
						SafetyWarningFixtures.activeOrder("uuid-lidocaine", "Lidocaine"))),
				// Chip 17: the listed nevirapine against her lidocaine order, on a question proposing fluconazole
				// (ADR Decision 137) — the only chip here answering isAboutADrugOtherThanTheOneProposed() true, so a
				// put hardcoded to `false` disagrees with it. Mutate the put and read this class's failure.
				SafetyWarningFixtures.aboutADrugOtherThanTheOneProposed(new SafetyWarning(SafetyWarning.TYPE_INTERACTION,
						"Nevirapine", "Nevirapine interacts with active order Lidocaine — Minor.", "Minor")),
				// Chip 18: a chip naming its finding's record number (ADR Decision 138) — the only chip fixtureChips()
				// gives a number, so a put dropping it disagrees. Mutate the put and read this class's failure.
				CITED_CHIP,
				// Chips 19 and 20: one sentence, differing only in SafetyWarning.restsOnSharedClassificationAlone() (ADR
				// Decision 604) — chip 19 built by the class arm's own factory, chip 20 by the public constructor, so neither a
				// hardcoded `false` nor a value re-derived from the sentence agrees with both. Mutate the put and read this
				// class's failure.
				SafetyWarningFixtures.classOnlyInteraction("Stavudine",
						"Stavudine is in the same ATC class (J05AF) as active order Lamivudine — possible duplicate therapy"),
				new SafetyWarning(SafetyWarning.TYPE_INTERACTION, "Stavudine",
						"Stavudine is in the same ATC class (J05AF) as active order Lamivudine — possible duplicate therapy"));
	}

	private ChartSearchAiRestController controller;

	private ByteArrayOutputStream out;

	private final RestControllerContext openmrsContext = new RestControllerContext();

	@BeforeEach
	public void setUp() {
		controller = new ChartSearchAiRestController();
		controller.setAuditLogService(new StubAuditLogService());
		controller.setChartSearchService(new SafetyWarningStubService());
		// resolvePatient consults this on the blocking path; production autowires it.
		controller.setPatientAccessCheck((user, patient) -> true);
		out = new ByteArrayOutputStream();
	}

	/**
	 * Every chip carries {@code crossReactivityBesideHerStatedConflicts}, carries it {@code false}, and carries it where
	 * it has always stood, right after {@code aboutAnotherOfHerMedications}. The mark it published was set only beside an
	 * answer to a question that did not ask for her allergies, and Decision 390 retired that statement, so no chip has
	 * carried it {@code true} since; the key stays for the clients that read it (ADR Decision 838).
	 */
	@Test
	public void everyChipCarriesTheRetiredCrossReactivityMarkFalseWhereItAlwaysStood() {
		List<Map<String, Object>> chips = searchChips();
		for (Map<String, Object> chip : chips) {
			assertEquals(Boolean.FALSE, chip.get("crossReactivityBesideHerStatedConflicts"), "was: " + chip);
			List<String> keys = new ArrayList<String>(chip.keySet());
			assertEquals(keys.indexOf("aboutAnotherOfHerMedications") + 1,
				keys.indexOf("crossReactivityBesideHerStatedConflicts"), "the key moved among the others: " + keys);
		}
	}

	/**
	 * The chips off the blocking {@code /search} response. The OpenMRS static context is installed
	 * per call and torn down whatever happens, rather than in {@code setUp}, because the SSE tests in
	 * this class must keep running with no context at all — that absence is what enforces
	 * {@code streamAnswer}'s "free of {@code Context} reads" contract on the request thread. See
	 * {@link RestControllerContext}'s javadoc.
	 */
	private List<Map<String, Object>> searchChips() {
		openmrsContext.install();
		try {
			ResponseEntity<Object> response = controller.search(
					RestControllerContext.searchBody("Please screen her current medications for drug interactions."));
			assertEquals(HttpStatus.OK, response.getStatusCode(), "the handler must have reached serialization");
			@SuppressWarnings("unchecked")
			Map<String, Object> payload = (Map<String, Object>) response.getBody();
			assertNotNull(payload, "no response body");
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> chips = (List<Map<String, Object>>) payload.get("safetyWarnings");
			assertNotNull(chips, "the /search response carried no safetyWarnings array");
			assertEquals(fixtureWarnings().size(), chips.size(),
					"every fixture warning must survive serialization");
			return chips;
		}
		finally {
			openmrsContext.restore();
		}
	}

	@Test
	public void aRatedChipPublishesTheRatingItWasOrderedOn() {
		List<Map<String, Object>> chips = searchChips();

		assertEquals("Major", chips.get(0).get("severity"),
				"the Major interaction must publish its rating as a field: " + chips.get(0));
		assertEquals("Minor", chips.get(1).get("severity"),
				"and the Minor one must be distinguishable from it without parsing detail: " + chips.get(1));
	}

	@Test
	public void anUnratedChipPublishesTheKeyWithANullValue() {
		List<Map<String, Object>> chips = searchChips();

		for (Map<String, Object> chip : chips) {
			assertTrue(chip.containsKey("severity"),
					"the severity key must be present on every chip, null included — a client reads it "
							+ "unconditionally, exactly as it reads grounded on a reference: " + chip);
		}
		Map<String, Object> contraindication = chips.get(3);
		assertEquals(SafetyWarning.TYPE_CONTRAINDICATION, contraindication.get("type"),
				"precondition: chip 3 of the fixture is the contraindication");
		assertNull(contraindication.get("severity"),
				"a contraindication carries no rating, and null is that statement rather than a floor: "
						+ contraindication);
	}

	/**
	 * A rating the module does not recognise still reaches the wire as the dataset wrote it.
	 *
	 * <p>This is the assertion that would fail if the field were later "helpfully" normalized into a
	 * closed vocabulary, and normalizing it is the thing issue #340 deliberately did not do. Measured
	 * 2026-08-30 by driving the real {@code DrugSafetyValidator.severityPriority},
	 * {@code ratingLicensesWithholding} and {@code clearsSeverityFloor} on {@code "Severe"},
	 * {@code ""} and null: all three answer identically for all three inputs (priority
	 * {@code 2147483647} against {@code Major}'s {@code 3}, withholding true, floor cleared), because
	 * {@code severityRank} maps everything it does not recognise to the same {@code -1} that null
	 * gets. So publishing null here would deny a rating the chip's own {@code detail} still quotes,
	 * and a client would be told the source rated nothing when it rated something.
	 *
	 * <p><b>This case pins the WIRE half of that and not the reader half.</b> That an unrecognised
	 * rating is treated as unrated is {@code severityRank}'s behaviour, is unchanged by #340, and is
	 * not pinned here — a change to it would leave this case green while making
	 * {@code README.md}'s advice to clients wrong.
	 */
	@Test
	public void anUnrecognisedRatingReachesTheWireAsTheDatasetWroteIt() {
		Map<String, Object> chip = searchChips().get(5);

		assertEquals("Severe", chip.get("severity"),
				"the field is the dataset's word, not a value coerced into the four DDInter ratings: "
						+ chip);
	}

	@Test
	public void theRatingIsPublishedEvenWhereTheProseNamesItNowhere() {
		List<Map<String, Object>> chips = searchChips();
		Map<String, Object> chip = chips.get(2);

		assertEquals("Warfarin interacts with active order aspirin", chip.get("detail"),
				"precondition: this fixture chip's own sentence names no rating");
		assertFalse(((String) chip.get("detail")).contains("Moderate"),
				"precondition: and the rating word is nowhere in it");
		assertEquals("Moderate", chip.get("severity"),
				"so the field is the structured rating the chip was raised with, not a parse of the "
						+ "sentence beside it: " + chip);

		// The other direction, and the one a PURE-parse check cannot reach: a serializer that parses
		// the prose and falls back to the field agrees with the field wherever the two agree, so it
		// survives the assertion above. Measured — replacing the field read with exactly that
		// fallback left this class green until this chip existed. Here the sentence says one thing
		// and the rule is rated another, which no fallback can reconcile.
		Map<String, Object> disagreeing = chips.get(6);
		assertTrue(((String) disagreeing.get("detail")).contains("Major"),
				"precondition: this fixture chip's sentence carries a rating word that is not its rating");
		assertEquals("Minor", disagreeing.get("severity"),
				"the wire must carry the rule's own rating, never a word read out of its sentence: "
						+ disagreeing);
	}

	@Test
	public void theDoneEventCarriesTheRatingAndTheKeyForAnUnratedChip() throws Exception {
		controller.streamAnswer(out, RestControllerContext.patient(),
				"Please screen her current medications for drug interactions.",
				RestControllerContext.user(), false);

		JsonNode chips = MAPPER.readTree(SseEvents.ofType(out, "done").data).get("safetyWarnings");
		assertNotNull(chips, "the done event carried no safetyWarnings array");
		assertEquals(fixtureWarnings().size(), chips.size(), "every fixture warning must reach the done event");

		JsonNode rated = chips.get(0);
		assertTrue(rated.has("severity"),
				"the streaming surface must publish the rating too — it is the same helper, and the "
						+ "README documents done as carrying the chips: " + rated);
		assertEquals("Major", rated.get("severity").asText(),
				"and it must be the rating the chip was raised with: " + rated);
		// Asserted on the SERIALIZED bytes rather than on a Map, because "present and null" is a claim
		// about what a client parses: a key Jackson dropped would be indistinguishable from an absent
		// one on the blocking path, where Spring serializes after this test can look.
		JsonNode contraindication = chips.get(3);
		assertTrue(contraindication.has("severity"),
				"the key must survive JSON serialization on an unrated chip rather than being omitted: "
						+ contraindication);
		assertTrue(contraindication.get("severity").isNull(),
				"and it must be JSON null: " + contraindication);
	}

	/**
	 * The third emission site: the trailing {@code grounded} event of the async-grounding path.
	 *
	 * <p>Asserted separately rather than left to the shared helper, for the reason
	 * {@code ChartSearchAiSearchResponseGroupingTest}'s own javadoc gives about its endpoint —
	 * covering the helper at two sites proves the helper, not that the third one calls it. This is
	 * also the only surface on which a client sees the chips at all when
	 * {@code chartsearchai.grounding.async=true}, since the {@code done} that precedes it publishes an
	 * empty array by design.
	 */
	@Test
	public void theTrailingGroundedEventCarriesTheRatingToo() throws Exception {
		controller.streamAnswer(out, RestControllerContext.patient(),
				"Please screen her current medications for drug interactions.",
				RestControllerContext.user(), true);

		JsonNode doneChips = MAPPER.readTree(SseEvents.ofType(out, "done").data).get("safetyWarnings");
		assertEquals(0, doneChips.size(),
				"precondition: an async done publishes no chips — validation runs with grounding");

		JsonNode chips = MAPPER.readTree(SseEvents.ofType(out, "grounded").data).get("safetyWarnings");
		assertNotNull(chips, "the grounded event carried no safetyWarnings array");
		assertEquals(fixtureWarnings().size(), chips.size(),
				"every fixture warning must reach the grounded event");
		JsonNode rated = chips.get(0);
		assertTrue(rated.has("severity"),
				"the async surface must publish the rating like the other two: " + rated);
		assertEquals("Major", rated.get("severity").asText(),
				"and it must be the rating the chip was raised with: " + rated);
		JsonNode unrated = chips.get(3);
		assertTrue(unrated.has("severity"),
				"an unrated chip's key must survive here too rather than being omitted: " + unrated);
		assertTrue(unrated.get("severity").isNull(), "and it must be JSON null: " + unrated);
	}

	/**
	 * Every accessor a client can read off a {@link SafetyWarning} names a key on the wire.
	 *
	 * <p><b>This is a NEW contract, introduced by issue #340 — it does not enforce a rule the class
	 * already stated.</b> Until this change {@code SafetyWarning} documented the opposite for this
	 * very field ({@code getSeverity()}: "Not serialized onto the REST response; the wire shape is unchanged"), and
	 * what it states elsewhere is a different rule — setter/accessor symmetry, "a caller may set only what it may read
	 * back", which is why {@code carriesUnratedRelationship()} is package-private beside package-private factories.
	 * {@code restsOnAnUncorroboratedChartMatch()} stood in that list until issue #374 published it, and
	 * {@code reconciledPartnerNoteName(..)} until the move of ADR Decision 849 did — see the first for why a public
	 * read over a package-private write does not breach the rule.
	 * This change removes the counterexample, and
	 * this case is what keeps the next one from being added silently: a value the module computes,
	 * orders chips by, and then drops at serialization is exactly the shape of the defect #340
	 * reports, and it survived from #207 to #340 without anything failing.
	 *
	 * <p><b>What it selects is derived, not listed.</b> A declared method of {@code SafetyWarning}
	 * that is public, non-static, zero-argument and non-void, and is not a redeclaration of a
	 * {@link Object} method. The Object check walks {@code Object.class.getDeclaredMethods()} rather
	 * than asking {@code Object.class.getMethod(name)}, because the latter sees only PUBLIC members —
	 * {@code clone()} and {@code finalize()} are protected, so a future covariant
	 * {@code public SafetyWarning clone()} would slip past a {@code getMethod} form and be demanded
	 * on the wire. The prefix-based {@code getX}/{@code isX} filter this case was first written with
	 * is deliberately NOT used: this class names non-wire accessors of its own that carry neither
	 * prefix, so a prefix rule would stop seeing them the moment one were made public.
	 *
	 * <p><b>It asserts the VALUE and not merely the key, and that is not decoration.</b> Asked only
	 * whether the key is present, the cheapest edit that satisfies it for a newly added accessor is a
	 * hard-coded placeholder — {@code map.put("partnerMoiety", null)} beside the real puts — which is
	 * issue #340's own defect shipped green under a test that appears to cover it. Measured by a
	 * reviewer of this change: with the key-only form, adding a {@code public String getPartnerMoiety()}
	 * returning a constant AND that placeholder put left this class green. Comparing the accessor's own
	 * reading against the published value is what closes it.
	 *
	 * <p><b>It pins that SHAPE, and not every way the defect can recur.</b> An accessor taking a
	 * parameter escapes it ({@code reconciledPartnerNoteName(DrugReference.Interaction)} is one
	 * today), and so does a static one; both are excluded deliberately, because a per-chip wire field
	 * is per-warning and takes no argument. It is ONE-directional — such an accessor implies a key,
	 * never the converse — so a serializer is still free to publish something derived that no
	 * accessor names. And it reads each accessor off THIS fixture's warnings, so a serializer that
	 * agrees with them and diverges on some other warning is outside what it can see. And it reflects over whatever {@code SafetyWarning} the omod build resolved:
	 * {@code omod/pom.xml} unpacks the RESOLVED api artifact over {@code omod/target/classes}, so
	 * under {@code mvn -pl omod test} — the natural command for someone who has just edited
	 * {@code SafetyWarning} — it reads a stale {@code ~/.m2} copy and passes over the very accessor it
	 * exists to catch, silently. Build from the ROOT, which is this repo's standing rule for that
	 * reason. Mutate the selection and read the failures rather than trusting this paragraph.
	 */
	@Test
	public void everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire() throws Exception {
		List<SafetyWarning> warnings = fixtureWarnings();
		List<Map<String, Object>> chips = searchChips();
		assertEquals(warnings.size(), chips.size(), "precondition: the chips are this fixture's, in order");

		List<String> problems = new ArrayList<String>();
		for (Method m : SafetyWarning.class.getDeclaredMethods()) {
			if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())
					|| m.getParameterCount() != 0 || m.getReturnType() == void.class
					|| redeclaresAnObjectMethod(m)) {
				continue;
			}
			String key = wireKeyOf(m);
			for (int i = 0; i < chips.size(); i++) {
				Map<String, Object> chip = chips.get(i);
				if (!chip.containsKey(key)) {
					problems.add(m.getName() + " names no key '" + key + "' on chip " + i + ": " + chip);
					continue;
				}
				Object published = chip.get(key);
				Object read = m.invoke(warnings.get(i));
				if (!Objects.equals(published, read)) {
					problems.add(m.getName() + " reads " + read + " on chip " + i + " but the wire's '"
							+ key + "' carries " + published);
				}
			}
		}
		assertEquals(Collections.emptyList(), problems,
				"every accessor a client can read off a SafetyWarning must name a key the wire carries, "
						+ "AND that key must carry what the accessor reads; a value the module computes "
						+ "and then drops at serialization is issue #340");
	}

	/**
	 * The wire reads what chartsearchai's answer set on each chip off the CHIP. {@code ChartAnswer.getSafetyWarnings()}
	 * hands back the warnings without it, so a serializer reading that getter would publish every chip unstated and naming
	 * no record, with no compile error (ADR Decision 839). None of the controller's class files, nested ones included,
	 * names the getter; at Decision 839 they are all the omod's production code. The api's twin is
	 * {@code ArchitectureGuardTest.noApiClassReadsTheAnswersWarningsWithoutTheirChips}. Reading a name, it cannot see a
	 * serializer that strips the states another way, as {@code AnswerChip.of(AnswerChip.warningsOf(chips))} would.
	 */
	@Test
	public void theWireReadsTheAnswersChipsAndNeverItsBareWarnings() throws Exception {
		Map<String, byte[]> compiled = ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses();
		byte[] outer = compiled.get(ChartSearchAiRestController.class.getSimpleName() + ".class");
		assertTrue(ChartSearchAiReferenceGroundingWithholdingTest.contains(outer, "getAnswerChips"),
				"positive control: the controller's class file names the getter it reads the chips through, or this scan "
						+ "reads nothing and forbids nothing");
		for (Map.Entry<String, byte[]> each : compiled.entrySet()) {
			assertFalse(ChartSearchAiReferenceGroundingWithholdingTest.contains(each.getValue(), "getSafetyWarnings"),
					each.getKey() + " names ChartAnswer.getSafetyWarnings(), which carries neither statedInTheAnswer nor "
							+ "findingCitation: the wire reads getAnswerChips() (ADR Decision 839)");
		}
	}

	/**
	 * The wire writes nothing on a chip: what an answer set on it is written where the answer sets it, which
	 * {@code ArchitectureGuardTest.whatAnAnswerSetsOnAChipIsWrittenWhereTheAnswerSetsIt} holds for the api (ADR Decision
	 * 839), and none of the controller's class files, nested ones included, names a writer of {@code AnswerChip}, nor the
	 * one writer of the warning an answer calls, {@code SafetyWarning.statedAsAboutAnotherOfHerMedications}, which
	 * {@code ArchitectureGuardTest.whatAnAnswerSetsOnAWarningIsWrittenWhereTheAnswerSetsIt} holds (ADR Decision 847). At
	 * Decision 839 they are all the omod's production code.
	 */
	@Test
	public void theWireWritesNothingOnAChip() throws Exception {
		Map<String, byte[]> compiled = ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses();
		byte[] outer = compiled.get(ChartSearchAiRestController.class.getSimpleName() + ".class");
		assertTrue(ChartSearchAiReferenceGroundingWithholdingTest.contains(outer, "isStatedInTheAnswer"),
				"positive control: the controller's class file names the accessor it reads the stated mark through, or "
						+ "this scan reads nothing and forbids nothing");
		for (Map.Entry<String, byte[]> each : compiled.entrySet()) {
			for (String writer : Arrays.asList("withFindingCitation", "withStatedInTheAnswer", "withWarning")) {
				assertFalse(ChartSearchAiReferenceGroundingWithholdingTest.contains(each.getValue(), writer),
						each.getKey() + " names AnswerChip." + writer + ": the wire publishes what the answer set on a "
								+ "chip and sets none of it (ADR Decision 839)");
			}
			assertFalse(ChartSearchAiReferenceGroundingWithholdingTest.contains(each.getValue(),
					"statedAsAboutAnotherOfHerMedications"), each.getKey() + " names "
							+ "SafetyWarning.statedAsAboutAnotherOfHerMedications: the wire publishes what the answer set on a "
							+ "warning and sets none of it (ADR Decision 847)");
		}
	}

	/**
	 * The wire reads none of {@code SafetyWarningReadings}, the side's readings of what a warning keeps off the wire: a
	 * reading is no accessor of the warning's, so {@link #everyPublicZeroArgumentAccessorOfAWarningNamesAKeyOnTheWire}
	 * asks no key of it, and none of the controller's class files, nested ones included, names it (ADR Decision 847);
	 * at Decision 849 they are all the omod's production code. Nor any of the warning's readers that the move of ADR
	 * Decision 849 made public and that take an argument, which read the same state: {@code rowsOfPartner},
	 * {@code orderDisplayPrintedAs} and {@code reconciledPartnerNoteName}. Nor {@code restrictedTo}, which the move
	 * published too and which states a chip over fewer of the members it merged: the wire publishes the chips the
	 * answer stated (ADR Decision 839). Each is read as a call by its owner and name, and the readings by their type,
	 * so a local variable of one of their names is none of them.
	 * {@code ArchitectureGuardTest.theWarningsReadingsAreReadWhereTheSidesFindingsAreRendered} and
	 * {@code ArchitectureGuardTest.theWarningsAndExtentsMembersTheMovePublishedAreReadWhereTheyWereRead} hold the api.
	 */
	@Test
	public void theWireReadsNoneOfTheWarningsReadings() throws Exception {
		Map<String, java.util.Set<String>> reads = sideReads(
			ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses());
		String warning = SafetyWarning.class.getName();
		assertTrue(reads.get(ChartSearchAiRestController.class.getSimpleName() + ".class")
				.contains(warning + ".isAboutAnotherOfHerMedications"),
			"positive control: the controller calls an accessor of the warning it reads, or this scan reads nothing and"
					+ " forbids nothing");
		for (Map.Entry<String, java.util.Set<String>> each : reads.entrySet()) {
			assertFalse(each.getValue().contains(SafetyWarningReadings.class.getName()),
					each.getKey() + " names SafetyWarningReadings: the wire reads no reading of what a warning keeps off "
							+ "it (ADR Decision 847)");
			for (String reader : new String[] { "rowsOfPartner", "orderDisplayPrintedAs",
					"reconciledPartnerNoteName" }) {
				assertFalse(each.getValue().contains(warning + "." + reader),
						each.getKey() + " calls SafetyWarning." + reader + ", which reads what a warning keeps off the "
								+ "wire (ADR Decisions 847, 849)");
			}
			assertFalse(each.getValue().contains(warning + ".restrictedTo"),
					each.getKey() + " calls SafetyWarning.restrictedTo: the wire publishes the chips the answer"
							+ " stated and states none of them over fewer members (ADR Decisions 839, 849)");
		}
	}

	/**
	 * The wire reads none of what an interaction-pair extent keeps off it, which the move of ADR Decision 849 made
	 * public for chartsearchai's injector: a below-floor pair's orders, among them her own, whose displays name her
	 * medications (ADR Decision 102), whether they have all started and whether a mechanism is on file, and the
	 * drug-in-play arm's statements per substance, whose sum across arms the extent exists to keep off the wire. The
	 * wire publishes a pair's drug, partner and severity and the extent's counts, and none of the controller's class
	 * files calls the rest, each read as a call by its owner and name; at Decision 849 they are all the omod's
	 * production code.
	 * {@code ArchitectureGuardTest.theWarningsAndExtentsMembersTheMovePublishedAreReadWhereTheyWereRead} holds the api.
	 */
	@Test
	public void theWireReadsNoneOfWhatAPairExtentKeepsOffIt() throws Exception {
		Map<String, java.util.Set<String>> reads = sideReads(
			ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses());
		assertTrue(reads.get(ChartSearchAiRestController.class.getSimpleName() + ".class")
				.contains(PairChipExtent.class.getName() + ".getBelowFloor"),
			"positive control: the controller calls the extent's below-floor pairs, which it publishes, or this scan"
					+ " reads nothing and forbids nothing");
		String pair = PairChipExtent.BelowFloorPair.class.getName();
		String sink = PairChipExtent.Sink.class.getName();
		java.util.List<String> keptOff = Arrays.asList(pair + ".herOrders", pair + ".drugOrders",
			pair + ".partnerOrders", pair + ".onStartedOrdersOnly", pair + ".mechanismOnFile",
			DrugReference.Interaction.class.getName() + ".mechanismOnFile", sink + ".statedFor",
			sink + ".statedForAll");
		for (Map.Entry<String, java.util.Set<String>> each : reads.entrySet()) {
			for (String member : keptOff) {
				assertFalse(each.getValue().contains(member), each.getKey() + " calls " + member
						+ ", which an interaction-pair extent keeps off the wire (ADR Decisions 102, 849)");
			}
		}
	}

	/**
	 * What each of {@code compiled}'s class files reads of the side: a member as its owner's binary name and its own
	 * name, from a method or a field reference, and a type as its binary name, from a class reference or from a
	 * descriptor or a signature naming it. Calls and names rather than bytes, which a local variable of a member's name
	 * would carry too.
	 */
	private static Map<String, java.util.Set<String>> sideReads(Map<String, byte[]> compiled) throws Exception {
		String side = "org.openmrs.module.chartsearchai.reference.";
		java.util.regex.Pattern named = java.util.regex.Pattern.compile(
			"L(" + side.replace('.', '/') + "[\\w$/]+)[;<]");
		Map<String, java.util.Set<String>> reads = new java.util.TreeMap<String, java.util.Set<String>>();
		for (Map.Entry<String, byte[]> each : compiled.entrySet()) {
			javassist.bytecode.ConstPool pool = new javassist.bytecode.ClassFile(new java.io.DataInputStream(
					new java.io.ByteArrayInputStream(each.getValue()))).getConstPool();
			java.util.Set<String> read = new java.util.TreeSet<String>();
			for (int i = 1; i < pool.getSize(); i++) {
				int tag = pool.getTag(i);
				if (tag == javassist.bytecode.ConstPool.CONST_Class && pool.getClassInfo(i).startsWith(side)) {
					read.add(pool.getClassInfo(i));
				} else if (tag == javassist.bytecode.ConstPool.CONST_Methodref
						&& pool.getMethodrefClassName(i).startsWith(side)) {
					read.add(pool.getMethodrefClassName(i) + "." + pool.getMethodrefName(i));
				} else if (tag == javassist.bytecode.ConstPool.CONST_Fieldref
						&& pool.getFieldrefClassName(i).startsWith(side)) {
					read.add(pool.getFieldrefClassName(i) + "." + pool.getFieldrefName(i));
				} else if (tag == javassist.bytecode.ConstPool.CONST_Utf8) {
					java.util.regex.Matcher type = named.matcher(pool.getUtf8Info(i));
					while (type.find()) {
						read.add(type.group(1).replace('/', '.'));
					}
				}
			}
			reads.put(each.getKey(), read);
		}
		return reads;
	}

	/**
	 * The controller builds no patient's clinical context: chartsearchai builds one in the injector's pass alone, a
	 * second one built to ask what the first read being issue #151's shape ({@code ChartReadStatus}). The builder is
	 * public since the move of ADR Decision 849;
	 * {@code ArchitectureGuardTest.chartSearchAiBuildsAPatientsContextInTheInjectorAlone} holds the api, and this the
	 * controller's class files, nested ones included; at Decision 849 they are all the omod's production code.
	 */
	@Test
	public void theControllerBuildsNoPatientContext() throws Exception {
		Map<String, byte[]> compiled = ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses();
		byte[] outer = compiled.get(ChartSearchAiRestController.class.getSimpleName() + ".class");
		assertTrue(ChartSearchAiReferenceGroundingWithholdingTest.contains(outer, "isAboutAnotherOfHerMedications"),
				"positive control: the controller's class file names an accessor of the warning it reads, or this scan "
						+ "reads nothing and forbids nothing");
		for (Map.Entry<String, byte[]> each : compiled.entrySet()) {
			assertFalse(ChartSearchAiReferenceGroundingWithholdingTest.contains(each.getValue(),
				"PatientClinicalContextBuilder"), each.getKey() + " names PatientClinicalContextBuilder: chartsearchai"
						+ " builds a patient's context in the injector's pass alone (ADR Decision 849)");
		}
	}

	/**
	 * The controller reads nothing the move published on the side for chartsearchai's nine classes: no type or member
	 * the move of ADR Decision 849 made public on the side, which the compiler refused the controller before it. The
	 * list is the api module's {@code chartsearchai-test/move-849-published.txt}, where
	 * {@code ArchitectureGuardTest.whatTheSidePublishedForTheNineIsReadByTheNineAlone} checks each entry and holds the
	 * api. Read as calls, class references, and the descriptors and signatures that name a published type; nor does a
	 * class of the controller's extend a class of the side, under whose name it would reach a published member. It
	 * reads the controller's class files, nested ones included; at Decision 849 they are all the omod's production
	 * code. The controller's reads of the side's other members are the positive control.
	 */
	@Test
	public void theControllerReadsNothingTheSidePublishedForTheNine() throws Exception {
		java.nio.file.Path list = null;
		for (java.nio.file.Path dir = java.nio.file.Paths.get("").toAbsolutePath(); dir != null && list == null;
				dir = dir.getParent()) {
			java.nio.file.Path candidate = dir.resolve("api/src/test/resources/chartsearchai-test/move-849-published.txt");
			if (java.nio.file.Files.isRegularFile(candidate)) {
				list = candidate;
			}
		}
		assertTrue(list != null,
			"the move's list of what it published on the side, in the api module's test resources");
		java.util.Set<String> published = new java.util.TreeSet<String>();
		for (String line : java.nio.file.Files.readAllLines(list)) {
			if (!line.trim().isEmpty() && !line.trim().startsWith("#")) {
				published.add(line.trim());
			}
		}
		assertTrue(published.size() > 70, "precondition: the list names the move's publications, was " + published);
		java.util.Set<String> sideReads = new java.util.TreeSet<String>();
		java.util.Set<String> violations = new java.util.TreeSet<String>();
		for (Map.Entry<String, byte[]> each : ChartSearchAiReferenceGroundingWithholdingTest.compiledControllerClasses()
				.entrySet()) {
			javassist.bytecode.ClassFile classFile = new javassist.bytecode.ClassFile(new java.io.DataInputStream(
					new java.io.ByteArrayInputStream(each.getValue())));
			if (classFile.getSuperclass().startsWith("org.openmrs.module.chartsearchai.reference.")) {
				violations.add(each.getKey() + " extends " + classFile.getSuperclass());
			}
			javassist.bytecode.ConstPool pool = classFile.getConstPool();
			for (int i = 1; i < pool.getSize(); i++) {
				String reach = null;
				if (pool.getTag(i) == javassist.bytecode.ConstPool.CONST_Class) {
					reach = pool.getClassInfo(i);
				} else if (pool.getTag(i) == javassist.bytecode.ConstPool.CONST_Methodref) {
					String type = pool.getMethodrefType(i);
					reach = pool.getMethodrefClassName(i) + "." + pool.getMethodrefName(i)
							+ type.substring(0, type.indexOf(')') + 1);
				} else if (pool.getTag(i) == javassist.bytecode.ConstPool.CONST_Utf8) {
					for (String type : published) {
						String internal = "L" + type.replace('.', '/');
						String text = pool.getUtf8Info(i);
						if (type.indexOf('(') < 0 && (text.contains(internal + ";") || text.contains(internal + "<"))) {
							violations.add(each.getKey() + " names " + type);
						}
					}
				}
				if (reach != null && reach.startsWith("org.openmrs.module.chartsearchai.reference.")) {
					sideReads.add(reach);
					if (published.contains(reach)) {
						violations.add(each.getKey() + " reads " + reach);
					}
				}
			}
		}
		assertFalse(sideReads.isEmpty(), "positive control: the controller reads the side's warnings, or this scan reads"
				+ " nothing and refuses nothing");
		assertEquals(java.util.Collections.emptySet(), violations,
			"the controller reads nothing the move published on the side for"
				+ " chartsearchai's nine classes (ADR Decision 849)");
	}

	/**
	 * The same rule for what an answer sets on a warning, which it sets on the chip it carries (ADR Decision 839): every
	 * public zero-argument accessor of {@link AnswerChip} names a key the wire carries, carrying what it reads — but
	 * {@link AnswerChip#getWarning()}, which on the wire is the chip itself rather than a key of it.
	 */
	@Test
	public void everyPublicZeroArgumentAccessorOfAChipNamesAKeyOnTheWire() throws Exception {
		List<AnswerChip> answerChips = fixtureChips();
		List<Map<String, Object>> chips = searchChips();
		assertEquals(answerChips.size(), chips.size(), "precondition: the chips are this fixture's, in order");

		List<String> read = new ArrayList<String>();
		List<String> problems = new ArrayList<String>();
		for (Method m : AnswerChip.class.getDeclaredMethods()) {
			if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())
					|| m.getParameterCount() != 0 || m.getReturnType() == void.class
					|| redeclaresAnObjectMethod(m) || m.getName().equals("getWarning")) {
				continue;
			}
			read.add(m.getName());
			String key = wireKeyOf(m);
			for (int i = 0; i < chips.size(); i++) {
				Map<String, Object> chip = chips.get(i);
				if (!chip.containsKey(key)) {
					problems.add(m.getName() + " names no key '" + key + "' on chip " + i + ": " + chip);
					continue;
				}
				Object published = chip.get(key);
				Object value = m.invoke(answerChips.get(i));
				if (!Objects.equals(published, value)) {
					problems.add(m.getName() + " reads " + value + " on chip " + i + " but the wire's '" + key
							+ "' carries " + published);
				}
			}
		}
		assertFalse(read.isEmpty(), "precondition: the guard reads an accessor of the chip");
		assertEquals(Collections.emptyList(), problems,
				"every accessor a client can read off an answer's chip must name a key the wire carries, AND that key "
						+ "must carry what the accessor reads; a value the module sets and then drops at serialization is "
						+ "issue #340");
	}

	/** True where {@code m} redeclares a {@link Object} method — including the protected ones, which
	 *  {@code Object.class.getMethod} cannot see. */
	private static boolean redeclaresAnObjectMethod(Method m) {
		for (Method inherited : Object.class.getDeclaredMethods()) {
			if (inherited.getName().equals(m.getName())
					&& Arrays.equals(inherited.getParameterTypes(), m.getParameterTypes())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The wire key an accessor names: its property name — {@code getSeverity} to {@code severity} — or,
	 * for an accessor this class names without either prefix, the method name verbatim.
	 *
	 * <p>The remainder is decapitalized by {@link Introspector#decapitalize}, the JDK's own rule,
	 * rather than by lower-casing the first character here: the two differ on consecutive capitals
	 * ({@code getURL} yields {@code URL}, not {@code uRL}). No accessor on {@code SafetyWarning} has
	 * that shape today, so this is reuse rather than a fix — but a hand-rolled convention is the thing
	 * that would silently be wrong when one does.
	 */
	private static String wireKeyOf(Method m) {
		String name = m.getName();
		for (String prefix : Arrays.asList("get", "is")) {
			if (name.startsWith(prefix) && name.length() > prefix.length()
					&& Character.isUpperCase(name.charAt(prefix.length()))) {
				return Introspector.decapitalize(name.substring(prefix.length()));
			}
		}
		return name;
	}

	/** Returns the fixture chips on every path the controller can take. */
	private static class SafetyWarningStubService implements ChartSearchService {

		@Override
		public ChartAnswer search(Patient patient, String question) {
			return new ChartAnswer("Two interactions and two contraindications were found [1].",
					Arrays.<RecordReference> asList(
							new RecordReference(1, "safety_finding", "sf-1", null, null)),
					0, 0, 0, fixtureChips(), null, null, null, null, null, null, null, null, null, null, null, null, null, null,
					false, null, null, null, null, null, null, DrugSafetyValidator.STATUS_UNAVAILABLE,
					Collections.<String> emptyList(), null, false, null, false, null, null);
		}

		@Override
		public ChartAnswer searchStreaming(Patient patient, String question,
				Consumer<String> tokenConsumer) {
			return search(patient, question);
		}

		@Override
		public ChartAnswer searchStreaming(Patient patient, String question,
				Consumer<String> tokenConsumer, Consumer<String> reasoningConsumer,
				Consumer<List<RecordReference>> citationsConsumer,
				Consumer<ChartAnswer> ungroundedAnswerConsumer) {
			tokenConsumer.accept("Two interactions and two contraindications were found [1].");
			citationsConsumer.accept(search(patient, question).getReferences());
			// The ungrounded answer carries NO chips, which is the documented async contract —
			// validation runs with grounding, so an async `done` publishes an empty array and the
			// trailing `grounded` event delivers the chips. Firing it is what makes that event
			// reachable at all; without it the controller takes its cache-hit fallback and emits the
			// classic single `done`.
			ungroundedAnswerConsumer.accept(new ChartAnswer(
					"Two interactions and two contraindications were found [1].",
					search(patient, question).getReferences()));
			return search(patient, question);
		}

		@Override
		public void warmup(Patient patient) {
		}
	}
}
