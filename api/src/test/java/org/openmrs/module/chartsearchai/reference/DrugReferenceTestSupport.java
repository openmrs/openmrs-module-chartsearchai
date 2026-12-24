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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergy;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Concept;
import org.openmrs.Condition;
import org.openmrs.ConditionClinicalStatus;
import org.openmrs.Patient;
import org.openmrs.ConceptMap;
import org.openmrs.ConceptReferenceTerm;
import org.openmrs.ConceptSource;
import org.openmrs.DrugOrder;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.querystore.model.QueryDocument;
import org.openmrs.module.querystore.serialization.DrugOrderRecordSerializer;
import org.openmrs.util.OpenmrsUtil;

/**
 * The drug-safety side's test helpers: the reference services its tests build over the shipped and fixture datasets, a
 * validator over one, patient contexts and their orders, chart records to hand the check, and runs of the check over
 * them. They are shared by the reference test classes and by the api module's tests outside the package, every helper
 * here that is not private being public since the move of ADR Decision 849 published the side's test API whole
 * (Decision 841), so the arrangement and matcher bodies cannot drift between files (the same rule CLAUDE.md states for
 * {@code TestDatasetHelper}). Everything here but the chart records constructs REAL production objects and calls real
 * production paths — no mocks, no pipeline reimplementation; the chart records are {@link StatedChartRecord}s, whose
 * answers the test states, as the side has no chart record of its own (ADR Decision 852); the individual test files
 * keep thin, file-shaped delegates so their call sites read naturally. The helpers that build or read chartsearchai's
 * chart are {@code DrugReferenceChartTestSupport}'s (ADR Decision 841).
 */
public final class DrugReferenceTestSupport {

	/**
	 * Copies a dataset from the test classpath into {@code <appdata>/chartsearchai/<asName>} — the
	 * arrangement every context-sensitive case needs to drive the OPERATOR-FILE branch of the real load,
	 * as against the classpath fallback.
	 *
	 * <p>One body for what had become three, and they had already drifted: two stripped a leading slash
	 * from the resource name and one did not, so handing a source class's own {@code CLASSPATH_DEFAULT}
	 * (which carries the slash) to that one produced a null stream and an assertion message naming the
	 * resource but not the reason. Shared for the reason this class exists.
	 *
	 * @param created the caller's cleanup list, which the copied file is added to — the deletion is
	 *        per-test {@code @AfterEach} work and this helper has no lifecycle of its own
	 * @return the value to set {@code dataFilePath} (or the groups path) to: relative to the application
	 *         data directory, which is the form the global property holds
	 */
	public static String copyDatasetToAppData(String classpathResource, String asName, List<File> created)
			throws IOException {
		File dir = new File(OpenmrsUtil.getApplicationDataDirectory(), "chartsearchai");
		dir.mkdirs();
		File target = new File(dir, asName);
		created.add(target);
		String resource = classpathResource.startsWith("/") ? classpathResource.substring(1)
				: classpathResource;
		try (InputStream in = DrugReferenceTestSupport.class.getClassLoader()
				.getResourceAsStream(resource)) {
			assertNotNull(in, "dataset " + classpathResource + " should be on the test classpath");
			Files.copy(in, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		return "chartsearchai/" + asName;
	}

	/**
	 * Writes a dataset the TEST authors into {@code <appdata>/chartsearchai/<asName>} — the sibling of
	 * {@link #copyDatasetToAppData} for the arrangements no classpath fixture can supply, either because
	 * the document is deliberately mis-shaped (the corpus sweeps, the side's and chartsearchai's, require every
	 * committed fixture to parse) or because it is one line long.
	 *
	 * <p>Shared for {@link #copyDatasetToAppData}'s own reason, which that method's javadoc records as
	 * having already happened once: three inline copies of the copy-arrangement had drifted before it was
	 * extracted. The drift that matters here is the relative prefix — a body that resolved to a different
	 * subdirectory would send a case down the classpath-fallback branch while its name and its assertions
	 * claim the operator-file branch, and it would pass.
	 *
	 * @param created the caller's cleanup list, which the written file is added to — the deletion is
	 *        per-test {@code @AfterEach} work and this helper has no lifecycle of its own
	 * @return the value to set the path global property to: relative to the application data directory,
	 *         which is the form the property holds
	 */
	public static String writeDatasetToAppData(String asName, String content, List<File> created)
			throws IOException {
		File dir = new File(OpenmrsUtil.getApplicationDataDirectory(), "chartsearchai");
		dir.mkdirs();
		File target = new File(dir, asName);
		created.add(target);
		Files.write(target.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return "chartsearchai/" + asName;
	}

	/**
	 * @return the rules that fired, in the order the loader applied them — the shape every assertion
	 *         about a load's findings is written against. Takes the FINDINGS rather than a status object
	 *         so one body serves {@link DrugReferenceLoad} and {@link CrossReactivityGroupsLoad} alike;
	 *         four copies of it had accumulated across this package's test classes, with failure messages
	 *         that already disagreed, so which diagnosis a maintainer got on a red build depended on
	 *         which file happened to fail.
	 */
	public static List<String> rulesOf(List<DrugReferenceValidity.Finding> findings) {
		List<String> rules = new ArrayList<String>();
		for (DrugReferenceValidity.Finding found : findings) {
			rules.add(found.getRule());
		}
		return rules;
	}

	/**
	 * @return the one finding for {@code rule}, or a hard failure naming what was actually there. Shared
	 *         with {@link #rulesOf(List)} and for the same reason.
	 *
	 *         <p>A rule id is NOT a unique key over a load's findings, so this fails on a second match
	 *         rather than returning the first. Since issue #296
	 *         {@link DrugReferenceValidity#ENTRY_NOT_NAMED_BY_ITS_OWN_ALIASES} has two {@code report}
	 *         call sites, one per remedy, and each finding counts only its own shape — so on a dataset
	 *         raising both, returning the first would hand an assertion about {@code getOccurrences()}
	 *         a partial count that reads exactly like the total. A caller that means one of them must
	 *         select on the REMEDY.
	 */
	public static DrugReferenceValidity.Finding finding(List<DrugReferenceValidity.Finding> findings,
			String rule) {
		DrugReferenceValidity.Finding found = null;
		for (DrugReferenceValidity.Finding candidate : findings) {
			if (rule.equals(candidate.getRule())) {
				if (found != null) {
					throw new AssertionError("expected ONE " + rule + " finding and this load raised "
							+ "more than one, one per remedy — select on the remedy instead. Had: "
							+ findings);
				}
				found = candidate;
			}
		}
		if (found == null) {
			throw new AssertionError("expected a " + rule + " finding, had: " + findings);
		}
		return found;
	}

	/**
	 * The raw text of a test-classpath dataset, for the assertions that have to read the FILE rather
	 * than the parsed model — a row the parser is expected to drop is invisible in its output, so the
	 * only way to show the fixture really carries it is to read the resource the parser reads.
	 */
	public static String fixtureText(String classpathResource) throws IOException {
		try (InputStream in = DrugReferenceTestSupport.class.getClassLoader()
				.getResourceAsStream(classpathResource)) {
			assertNotNull(in, classpathResource + " should be on the test classpath");
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[8192];
			int read;
			while ((read = in.read(buffer)) >= 0) {
				out.write(buffer, 0, read);
			}
			return new String(out.toByteArray(), StandardCharsets.UTF_8);
		}
	}

	/** One active order named by {@code display}, carrying no codes —
	 *  {@link #activeOrder(String, String, String...)}. */
	public static PatientClinicalContext.ActiveDrugOrder namedOrder(String uuid, String display) {
		return activeOrder(uuid, display);
	}

	/** An active order the module could read no name for, known by {@code codes} as the builder makes it (issue #290). */
	public static PatientClinicalContext.ActiveDrugOrder codesOnlyOrder(String uuid, String... codes) {
		Set<String> set = new LinkedHashSet<String>(Arrays.asList(codes));
		return PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly(uuid, PatientClinicalContextBuilder.codeOnlyDisplay(set),
				set);
	}

	/** An active order named by {@code display} that has not started: scheduled to start on {@code start} (issue #553). */
	public static PatientClinicalContext.ActiveDrugOrder notStartedOrder(String uuid, String display, Date start) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, new LinkedHashSet<String>(Arrays.asList(display)),
				null, null, null, start);
	}

	/** An active order with each of {@code PatientClinicalContext.ActiveDrugOrder.named}'s facts, for a test of
	 *  chartsearchai's that arranges one (ADR Decision 846). */
	public static PatientClinicalContext.ActiveDrugOrder namedOrder(String uuid, String display, Set<String> names,
			Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, names, atcCodes, administrationTerms,
				conceptUuid);
	}

	/** As {@link #namedOrder(String, String, Set, Set, Set, String)}, the order scheduled to start on
	 *  {@code scheduledStart}. */
	public static PatientClinicalContext.ActiveDrugOrder namedOrder(String uuid, String display, Set<String> names,
			Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid, Date scheduledStart) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, names, atcCodes, administrationTerms,
				conceptUuid, scheduledStart);
	}

	/** As {@link #namedOrder(String, String, Set, Set, Set, String, Date)}, the order started on {@code startedOn}. */
	public static PatientClinicalContext.ActiveDrugOrder namedOrder(String uuid, String display, Set<String> names,
			Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid, Date scheduledStart,
			Date startedOn) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, names, atcCodes, administrationTerms,
				conceptUuid, scheduledStart, startedOn);
	}

	/** An active order the module could read no name for, known by {@code codes} and displayed as {@code display},
	 *  for a test of chartsearchai's that arranges one with a display of its own (ADR Decision 846);
	 *  {@link #codesOnlyOrder(String, String...)} builds the display as the builder does. */
	public static PatientClinicalContext.ActiveDrugOrder codesOnlyOrderDisplayedAs(String uuid, String display,
			Set<String> codes) {
		return PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly(uuid, display, codes);
	}

	/**
	 * The chips the REAL validator raises over {@code answer} for the patient
	 * {@code DrugReferenceChartTestSupport.injectedFindingsOver(PatientChart, String, Set, Set, List)} injects findings
	 * for — the same dataset, the same context and the same question, so the post-answer chips a case hands
	 * {@code LlmInferenceService} and the records its answer cites are one arrangement (issue #514).
	 * The ANSWER is read, as production reads it: a drug only the answer names is put in play and can
	 * raise a chip no injected finding carries, which is the population a case about that difference
	 * needs.
	 *
	 * @param request the request the pass is asked: {@code DrugReferenceChartTestSupport.chipsOverAnswer} reads it from
	 *        the question the findings were injected for
	 */
	public static List<SafetyWarning> chipsOverAnswer(String answer, SafetyCheckRequest.Maker request,
			Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return chipsOverAnswerFromDataset(ddinterServiceWithGroups(), answer, request, activeDrugs,
				activeAtcCodes, orders);
	}

	/**
	 * The service over the knowledge base the module SHIPS ({@link #shippedEntries()}) with the shipped
	 * cross-reactivity groups — for a case outside this package whose premise is a substance the pinned
	 * excerpt does not carry (issue #514: Rifampicin, whose label the shipped data spells
	 * {@code Rifampicin (rifampin)}). Built once per case and handed to both
	 * {@code DrugReferenceChartTestSupport.injectedFindingsOverDataset} and {@link #chipsOverAnswerFromDataset}, so the
	 * chart and the chips are one arrangement over one dataset.
	 */
	public static DrugReferenceService shippedServiceWithGroups() {
		return serviceWithGroups(shippedEntries());
	}

	/**
	 * {@link #chipsOverAnswer(String, SafetyCheckRequest.Maker, Set, Set, List)} over {@code service} rather than the
	 * excerpt — the chips for the patient
	 * {@code DrugReferenceChartTestSupport.injectedFindingsOverDataset} injects findings for.
	 *
	 * @param request the request the pass is asked, as {@link #chipsOverAnswer} takes it
	 */
	public static List<SafetyWarning> chipsOverAnswerFromDataset(DrugReferenceService service, String answer,
			SafetyCheckRequest.Maker request, Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return validator(service).validate(answer, request,
				ctx(60, null, activeDrugs, activeAtcCodes, null, null, orders));
	}

	/** The real WHO ATC sample fixture (parsed by the real {@link AtcDrugReferenceSource#parse}). */
	public static final String ATC_SAMPLE = "atc/atc-sample.tsv";

	/**
	 * The logger name everything the drug-reference load logs sits under, for the tests that assert
	 * the LEVEL an outcome is reported at (issue #149). Owned here for the same reason
	 * {@link #ATC_SAMPLE} is, and with a sharper consequence: renaming the package leaves a stale
	 * string literal that no refactor touches, the capture then receives nothing, and every
	 * "no WARN was logged" assertion passes VACUOUSLY. The disclosure negatives of issue #439 do not
	 * read it: {@code PairChipCapContextTest}'s screening case and
	 * {@code ActiveOrderReconciliationTest}'s reconciliation case capture the module ROOT through
	 * {@code LogCapture.MODULE_LOGGER} since issue #443, a name leaking from any logger on the pass
	 * being the same disclosure.
	 */
	public static final String REFERENCE_LOGGER = "org.openmrs.module.chartsearchai.reference";

	/**
	 * DDInter fixture paths used by MORE THAN ONE test file, owned here for the same reason
	 * {@link #ATC_SAMPLE} is: a fixture that moves or is renamed must break in one place, naming
	 * itself, rather than break in one file and silently keep passing in another. Single-file
	 * fixtures keep their constant in the file that uses them.
	 *
	 * <p>{@code ddi-route-variants.json}: one substance filed as several rows sharing an
	 * {@code rxnorm_name} — the shape behind issue #115's chip collapse, and (its two ATC-less
	 * {@code Iron} rows) behind issue #135's multi-entry case. Its rows are identical to their KB rows
	 * except that brand_names is omitted, and NOT in KB order — among others, the two Iron rows are
	 * transposed, which the #135 case
	 * depends on — see
	 * {@code DirectAllergyContraindicationTest.anUnclassifiedAllergenWithASiblingRouteVariantStillWarnsOnce}
	 * before regenerating this slice.
	 */
	public static final String DDI_ROUTE_VARIANTS = "chartsearchai-test/ddi-route-variants.json";

	/** {@code Ledipasvir} and {@code Leucovorin}, two of the DDInter entries carrying no ATC code at all,
	 *  plus {@code Ciprofloxacin}/{@code Levofloxacin} as a real classified pair — issue #135's slice.
	 *  Shared with {@code RecordedAllergenMemoScopeTest}, which needs only that it names no drug
	 *  {@link #DDI_ROUTE_VARIANTS} names. */
	public static final String DDI_UNCLASSIFIED_ALLERGEN = "chartsearchai-test/ddi-unclassified-allergen.json";

	/** Several route variants of one drug sharing a RxCUI — the id/label collision slice. */
	public static final String DDI_RXCUI_COLLISION = "chartsearchai-test/ddi-rxcui-collision.json";

	/** Simvastatin against two statins and a biguanide — the two arrangements issue #346's ordering is
	 *  read off: chips their ratings cannot separate, and chips whose ratings order them the wrong way
	 *  round. Its RATINGS are invented, which the fixture's own {@code metadata.note} says and is the
	 *  authority on. */
	public static final String DDI_FOLDED_CAUTION_ORDER = "chartsearchai-test/ddi-folded-caution-order.json";

	/** The botulinum pair, the enalapril/enalaprilat pair and the typhoid pair — the slices where two rows
	 *  are or are not one substance (issues #164/#176/#187). */
	public static final String DDI_SUBSTANCE_IDENTITY = "chartsearchai-test/ddi-substance-identity.json";

	/** The two PPIs filed under one substance name plus the four hydrocortisone rows — the
	 *  contraindication arm's route-variant and must-not-collapse slice. */
	public static final String DDI_CONTRA_ROUTE_VARIANTS = "chartsearchai-test/ddi-contra-route-variants.json";

	/** Combination-product names and their constituents — the co-trimoxazole and omeprazole/bicarbonate
	 *  rows whose sulfa and PPI moieties a one-substance resolution never reaches, plus the
	 *  abacavir/lamivudine pair that claims one name equally (issue #193). */
	public static final String DDI_COMBINATION_ALLERGEN = "chartsearchai-test/ddi-combination-allergen.json";

	/** CIEL 75876 {@code Esomeprazole magnesium} filed on BOTH Omeprazole and Esomeprazole, as the
	 *  shipped bridge files it, plus the Clopidogrel row each of them has a Major rule with — a bridged
	 *  concept resolving several substances only ONE of which its own recorded name names (issue #353,
	 *  review rounds 1 and 2). {@code BridgedConceptLegBoundsTest.theRefusalsReachOverTheShippedKnowledgeBase}
	 *  asserts what each of those two populations is over the shipped knowledge base; do not quote a
	 *  figure here. The contrasting shape — a concept whose name names EVERY substance it resolves —
	 *  is {@link #DDI_COMBINATION_ALLERGEN}'s CIEL 103166 {@code Abacavir / lamivudine}. */
	public static final String DDI_BRIDGED_CONCEPT_TWO_SUBSTANCES =
			"chartsearchai-test/ddi-bridged-concept-two-substances.json";

	/** {@link #DDI_BRIDGED_CONCEPT_TWO_SUBSTANCES}'s rows with ONE field changed — the two substances'
	 *  shared {@code rxnorm_name}, and so the match token every rule between them and Clopidogrel
	 *  carries — so that token is an alias of both and the display name of neither and
	 *  {@code DrugSafetyValidator.activeOrderEntryFor}'s ranking cannot separate them (issue #353,
	 *  review round 4). A separate file rather than a variant of that one because that field is changed
	 *  on purpose; the fixture's own {@code metadata.note} is the authority on which
	 *  field it is, why the shape has to be authored, and what was measured over the shipped knowledge
	 *  base before authoring it. */
	public static final String DDI_BRIDGED_CONCEPT_TIED_TOKEN =
			"chartsearchai-test/ddi-bridged-concept-tied-token.json";

	/** Eleven verbatim rows whose ALIAS SETS carry the shapes issues #136/#147 turn on — the entry named
	 *  {@code Acetylsalicylic acid} whose every rule token is {@code aspirin} — plus the nesting pairs
	 *  issue #86 removed ({@code opium} inside {@code tiotropium}). See the fixture's own
	 *  {@code metadata.note}, which is the authority on what it carries. */
	public static final String DDI_ALIAS_DRUG_NAMES = "chartsearchai-test/ddi-alias-drug-names.json";

	/** Presentations filed as their own substance beside the parent moiety they contain, with the
	 *  sibling pairs that share a display stem and must NOT be merged with them (issue #195). */
	public static final String DDI_PRESENTATION_MOIETY = "chartsearchai-test/ddi-presentation-moiety.json";

	/**
	 * Issue #242's pair: three drug rows without an {@code interactions} table, and the same three rows
	 * with one declared empty. The only fixture here that is DELIBERATELY mis-shaped and the only one
	 * that must not be "fixed" — it is the subject of the rule rather than a setting for one.
	 *
	 * <p>Owned here for a reason sharper than the shared-fixture rule above. The corpus sweep in
	 * {@code DrugReferenceValidityContextTest} exempts exactly one file by NAME, and that exemption has
	 * to denote the same file the rule cases load; spelled twice, the two are under no compiler
	 * obligation to agree, and the sweep's one hole could drift onto a healthy fixture while the rule
	 * case still passed. So the sweep derives both its directory and its exempt name from this constant.
	 */
	public static final String DDI_NO_INTERACTIONS_TABLE = "chartsearchai-test/ddi-no-interactions-table.json";

	/** The well-shaped twin of {@link #DDI_NO_INTERACTIONS_TABLE} — same three drug rows, plus an empty
	 *  {@code interactions} table. Also the curated parser's "handed a document of another format"
	 *  slice, which is why it is shared rather than local. */
	public static final String DDI_EMPTY_INTERACTIONS_TABLE =
			"chartsearchai-test/ddi-empty-interactions-table.json";

	/**
	 * The 16-drug DDInter excerpt behind {@link #ddinterService} — 16 substances, 60 mechanisms, 120
	 * interaction rows of real DDInter data, and the module's bundled default until ADR Decision 36
	 * replaced it with the whole knowledge base (which is why the file's own {@code metadata.note} still
	 * reads as a bundled default: it is kept byte-identical to what shipped, so the cases that pin
	 * rendered text are pinned to data that has not changed). Unlike its siblings above it is not a slice
	 * built to pose one shape — it is a general-purpose bounded dataset, which is exactly what a case
	 * asserting "these partners, in this order" needs. {@link #ddinterService} says why the shipped
	 * default cannot serve that purpose.
	 */
	public static final String DDI_EXCERPT = "chartsearchai-test/ddi-knowledge-base-sample.json";

	/**
	 * Issues #152/#164's corpus: six drug rows carrying three interaction rows that pair a substance with
	 * itself, which {@link DdiDrugReferenceSource#isSelfPair} drops and
	 * {@link DrugReferenceValidity#SELF_PAIRED_INTERACTION_ROWS} counts. Shared rather than spelled in each
	 * file that wants it, for the reason {@code DrugReferenceValidityContextTest.FIXTURE_DIR} gives about
	 * its own pair: two literals naming one fixture are under no compiler obligation to agree, and here one
	 * of the two dependants pins the dropped COUNT.
	 */
	public static final String DDI_SELF_INTERACTION = "chartsearchai-test/ddi-self-interaction.json";

	/**
	 * Issue #196's corpus: DDInter-shaped rows where one entry publishes, among its own names, a name a
	 * different substance is called — the rule the shipped knowledge base trips on 18 of its rows, which is
	 * why two files want this same slice (the rule's own case, and the one that shows the same rule reported
	 * at two different LEVELS depending on whose dataset it is).
	 */
	public static final String DDI_ALIAS_NAMES_ANOTHER_SUBSTANCE =
			"chartsearchai-test/ddi-alias-names-another-substance.json";

	/** A shipped-KB slice, brand_names omitted: ONE subject whose partners include two the data files under the
	 *  SAME mechanism group and one it files under another — the slice ADR Decision 99's collapse and
	 *  ADR Decision 102's log rule are both measured on; see the fixture's own note. */
	public static final String DDI_SHARED_MECHANISM_PARTNERS =
			"chartsearchai-test/ddi-shared-mechanism-partners.json";

	/** Three nitroimidazoles, curated ({@link JsonDrugReferenceSource}) rather than DDInter-shaped: the
	 *  class arm's co-medication GROUPING slice, where one order's codes are covered only in part
	 *  (issue #186) and the same order shapes are asked of the name rung (issue #228). */
	public static final String PARTIAL_ORDER_COVERAGE =
			"chartsearchai-test/drug-reference-partial-order-coverage.json";

	/**
	 * The canonical interaction-screening question, verbatim from issue #113 — it names no drug, which
	 * is what leaves the active-order screening arm as the only arm that can chip, so an assertion
	 * about that arm cannot be satisfied by a question-driven one.
	 *
	 * <p>Owned here for the same reason {@link #REFERENCE_LOGGER} is, and for the consequence issue #153
	 * names: it was copy-pasted into ten test files (six when the issue was filed), and which arm it
	 * reached was decided by how its words were read, so an edit to ONE copy could move that file onto a
	 * different arm while the rest kept passing.
	 *
	 * <p>How big that risk actually was, measured on {@code ae09928} rather than asserted. Nine of the
	 * ten copies were reworded one file at a time to "any medication conflicts with her current
	 * medications?" — a paraphrase not read as asking for a screen, since "conflict" carries an everyday
	 * non-drug sense — and that file's suite re-run. <b>Eight of the nine went red;
	 * {@code DuplicateInteractionChipTest} stayed GREEN</b>, because its assertion is satisfied by a chip
	 * the drug-in-play arm also raises. ({@code ActiveOrderAtcContextTest}, the tenth, was not measured —
	 * it is context-sensitive and slow.) So the divergence the issue names was real but narrow, and what
	 * removed it is not an assertion: it is that there is no longer a per-file copy to edit. A test of the
	 * side's states the request it makes in these words (ADR Decision 845), so for it the words decide
	 * only the drugs they name, which are none, and the request's subject.
	 *
	 * <p>The pronoun is NOT load-bearing and one string therefore serves every patient's test: neither
	 * the drugs the words name nor the request a test states is gendered. Two constants differing only
	 * in pronoun would re-create exactly the divergence this one removes.
	 *
	 * <p>Deliberately NOT the only screening question under test. {@code DrugSafetyInteractionScreening
	 * Test} also asks "Do any of her meds interact?" and {@code DrugSafetyDiacriticOrderNameTest}
	 * "Are there any interactions between her medications?" — other words a screen is asked in, not
	 * copies of this one. That those words ask for a screen is pinned by chartsearchai's reading cases
	 * of those two tests, which keep their own copies of the words (ADR Decision 844); the side's tests
	 * state the screen.
	 */
	public static final String SCREENING_QUESTION = "Are there any drug interactions with her current medications?";

	/**
	 * The 16-drug polypharmacy question the QUESTION-PAIR arm's cap and extent cases are measured on
	 * — every one of the sixteen is an entry of the DDInter excerpt, and among them the excerpt
	 * relates <b>72</b> pairs above the default severity floor. Shared rather than copied because
	 * {@code PairChipCapContextTest} and {@code PairChipExtentContextTest} assert about the same 72
	 * from two directions (what the arm SHOWS and what it SAYS it found), and a per-class copy makes
	 * that agreement a coincidence: edit one drug and one class measures a different patient while
	 * its javadoc still claims they measure the same one.
	 */
	public static final String POLYPHARMACY_QUESTION = "Reviewing polypharmacy: lisinopril, metformin,"
			+ " methotrexate, omeprazole, sertraline, simvastatin, spironolactone, tramadol, warfarin,"
			+ " aspirin, ciprofloxacin, clarithromycin, digoxin, fluconazole, amiodarone and ibuprofen"
			+ " — any interactions?";

	/** The question {@link #sharedMechanismInteractionChips} raises its chips for. Public and shared
	 *  because a caller driving the whole inference path over those chips has to ask the same
	 *  question they were raised for, or the answer it arranges is about something else. */
	public static final String SHARED_MECHANISM_QUESTION = "Is aspirin safe for her?";

	/** The sentence the shared-mechanism fixture files under mechanism group 2346, which both
	 *  corticosteroid rows carry — what tells the MERGED chip, and its finding's record, from the other
	 *  one. One copy, read by every case that has to tell them apart. */
	public static final String SHARED_MECHANISM_TEXT =
			"Coadministration with corticosteroids may decrease the serum concentrations";

	/**
	 * The six-order chart the SCREENING arm is measured on: six real excerpt drugs the data relates
	 * <b>15</b> ways, exactly 10 of them Major, so a cap and the severity ordering are both
	 * observable at once. Shared by {@code DrugSafetyInteractionScreeningTest} (which asserts what is
	 * chipped), {@code PairChipCapContextTest} (what the cap keeps) and
	 * {@code PairChipExtentContextTest} (what the pass states about the cut) — three classes whose
	 * figures only agree because they screen one patient.
	 */
	public static PatientClinicalContext screenedSixOrderChart() {
		return ctx(60, null,
				new LinkedHashSet<String>(SCREENED_SIX_ORDER_NAMES),
				set("C10AA01", "B01AA03", "J01MA02", "J01FA09", "J02AC01", "C01BD01"),
				null, null);
	}

	/** The drug names {@link #screenedSixOrderChart}'s active orders carry, read from here by both the
	 *  chart and the case asserting that the screening arm's cap WARN names NONE of them (issue #439)
	 *  — a second copy would let the log claim be about drugs the screened patient is not on. */
	public static final List<String> SCREENED_SIX_ORDER_NAMES = Collections.unmodifiableList(Arrays.asList(
			"Simvastatin", "Warfarin", "Ciprofloxacin", "Clarithromycin", "Fluconazole", "Amiodarone"));

	/**
	 * The REAL interaction chips a shared mechanism raises over {@link #DDI_SHARED_MECHANISM_PARTNERS}:
	 * one MERGED chip naming two of this patient's three active orders (ADR Decision 99) and one
	 * naming the third.
	 *
	 * <p>Shared for the reason {@link #screenedSixOrderChart} is. {@code SharedMechanismChipCollapseTest}
	 * asks what the collapse produced; {@code FindingPartnerLogDisclosureTest} feeds the same chips
	 * through the real {@code LlmInferenceService} to ask what reaches the log (ADR Decision 102). Two
	 * copies of the arrangement would make the second file's claim one about an arrangement of its own.
	 * The first states its request and the second has its own read from the same words by
	 * chartsearchai's question reader (ADR Decision 845), so the two are one request only while that
	 * reader answers the words as the first states them.
	 *
	 * @param request {@link #SHARED_MECHANISM_QUESTION} as the caller asks it
	 * @param sink the pair-extent accumulator production supplies per call — a caller that does not
	 *        read it passes a fresh one
	 */
	public static List<SafetyWarning> sharedMechanismInteractionChips(SafetyCheckRequest.Maker request,
			PairChipExtent.Sink sink) throws IOException {
		List<SafetyWarning> warnings = validator(serviceWith(ddiFixtureEntries(DDI_SHARED_MECHANISM_PARTNERS)))
				.validate("", request, sharedMechanismContext(), null, null, sink);
		List<SafetyWarning> interactions = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(warning.getType())) {
				interactions.add(warning);
			}
		}
		return interactions;
	}

	/** The patient both shared-mechanism accessors are about: three active orders, two of which the
	 *  fixture files under one mechanism. One construction, so the two cannot describe different
	 *  patients. */
	public static PatientClinicalContext sharedMechanismContext() {
		return ctx(60, null,
				set("Prednisone 5mg", "Methylprednisolone 4mg", "Heparin 5000 units"), null, null, null);
	}

	/** The chips of {@code warnings} whose {@link SafetyWarning#getType()} is {@code type}, in order. */
	public static List<SafetyWarning> ofType(List<SafetyWarning> warnings, String type) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (type.equals(warning.getType())) {
				out.add(warning);
			}
		}
		return out;
	}

	/** Every active order {@code warnings} name, each once — {@link SafetyWarning#namedPartners()} over
	 *  a whole response. Since issue #516 {@code FindingPartnerCoverageCheck} measures an answer against
	 *  the findings it CITED, each record carrying its chip's list, so this is that population only for
	 *  an answer citing every finding. */
	public static List<String> namedPartners(List<SafetyWarning> warnings) {
		List<String> partners = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			for (String partner : warning.namedPartners()) {
				if (!partners.contains(partner)) {
					partners.add(partner);
				}
			}
		}
		return partners;
	}

	private DrugReferenceTestSupport() {
	}

	public static Set<String> set(String... values) {
		return new LinkedHashSet<String>(Arrays.asList(values));
	}

	/** Canonical context builder: any null set means empty; weight null means unknown. */
	public static PatientClinicalContext ctx(Integer age, Double weightKg, Set<String> drugs, Set<String> atc,
			Set<String> allergies, Set<String> conditions) {
		return ctx(age, weightKg, drugs, atc, allergies, conditions, null);
	}

	/**
	 * As {@link #ctx}, but for a context whose allergy and condition reads FAILED — the shape
	 * {@link PatientClinicalContextBuilder} produces when {@code getAllergies} or
	 * {@code getActiveConditions} throws and it degrades that dimension to an empty set. The token sets
	 * are empty for exactly that reason, which is why they are not arguments: a caller cannot both have
	 * read the chart and not have read it.
	 */
	public static PatientClinicalContext unreadableRecordsCtx(Integer age, Double weightKg) {
		return new PatientClinicalContext(age, weightKg, Collections.<String> emptySet(),
				Collections.<String> emptySet(), Collections.<String> emptySet(),
				Collections.<String> emptySet(), null, null, false, true);
	}

	/**
	 * As {@link #unreadableRecordsCtx}, but carrying the patient's active orders — the shape the
	 * builder produces when {@code getActiveOrders} SUCCEEDS and the allergy or condition read throws.
	 *
	 * <p>It exists because it is the only arrangement that reaches
	 * {@code PatientClinicalContext.withActiveDrugReferenceNames}: {@code withReferenceNames} returns
	 * the context untouched when no order resolves a reference entry, so a chart with no orders cannot
	 * exercise the copy at all, whatever its stamps say.
	 */
	public static PatientClinicalContext unreadableRecordsCtxWithOrders(Set<String> drugs) {
		return new PatientClinicalContext(60, null, drugs, Collections.<String> emptySet(),
				Collections.<String> emptySet(), Collections.<String> emptySet(), null, null, false,
				true);
	}

	/**
	 * As {@link #unreadableOrdersCtx}, but carrying the orders the builder had already collected when
	 * the read threw — the shape its SINGLE {@code try} around the whole order loop actually produces,
	 * and the one that reaches {@code PatientClinicalContext.withActiveDrugReferenceNames}.
	 *
	 * <p>It exists because a review agent ran the real builder against an order list that throws
	 * partway through iteration and got exactly this: {@code activeDrugOrdersRead=false} WITH a
	 * populated order list. An earlier javadoc here called that unreachable and told the next
	 * maintainer not to pin the stamp's carry; it was reachable, and the carry was unpinned.
	 */
	public static PatientClinicalContext partiallyReadOrdersCtx(Set<String> drugs) {
		return new PatientClinicalContext(60, null, drugs, Collections.<String> emptySet(),
				Collections.<String> emptySet(), Collections.<String> emptySet(), null, null, true,
				false);
	}

	/**
	 * As {@link #ctx}, but for a context whose ACTIVE-ORDER read FAILED — the shape
	 * {@link PatientClinicalContextBuilder} produces when {@code getActiveOrders} throws and it
	 * degrades that dimension to an empty list. The order sets are empty for exactly that reason,
	 * which is why they are not arguments; the allergy and condition tokens ARE, because that read
	 * succeeded and this is the shape where the two flags disagree.
	 */
	public static PatientClinicalContext unreadableOrdersCtx(Set<String> allergies, Set<String> conditions) {
		return new PatientClinicalContext(60, null, Collections.<String> emptySet(),
				Collections.<String> emptySet(),
				allergies == null ? Collections.<String> emptySet() : allergies,
				conditions == null ? Collections.<String> emptySet() : conditions, null, null, true,
				false);
	}

	/** As {@link #ctx}, additionally carrying the identified active drug orders the
	 *  chart/service reconciliation reads (null means none). */
	public static PatientClinicalContext ctx(Integer age, Double weightKg, Set<String> drugs, Set<String> atc,
			Set<String> allergies, Set<String> conditions,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return new PatientClinicalContext(age, weightKg,
				drugs == null ? Collections.<String> emptySet() : drugs,
				atc == null ? Collections.<String> emptySet() : atc,
				allergies == null ? Collections.<String> emptySet() : allergies,
				conditions == null ? Collections.<String> emptySet() : conditions,
				orders);
	}

	/** One active drug order whose concept carries no ATC map — the majority shape, and what
	 *  {@link PatientClinicalContextBuilder} builds for such an order: the Order uuid, the display name,
	 *  and the names that identify it in record text (a coded drug's name, a clinician's free text, and/or a concept name). For a mapped concept
	 *  the builder also attaches the order's own codes — use the four-argument overload below. */
	public static PatientClinicalContext.ActiveDrugOrder activeOrder(String uuid, String display, String... names) {
		Set<String> all = new LinkedHashSet<String>();
		all.add(display);
		Collections.addAll(all, names);
		return new PatientClinicalContext.ActiveDrugOrder(uuid, display, all);
	}

	/** As {@link #activeOrder}, additionally carrying the ATC codes the order's own concept maps to —
	 *  the association {@link PatientClinicalContextBuilder} keeps so a code can be attributed to the
	 *  order it came from (issue #132). Names are an explicit set rather than varargs so that a code
	 *  set can follow them unambiguously, and so a test can give an order NO names at all — the shape
	 *  of an order the dataset knows only by its code. */
	public static PatientClinicalContext.ActiveDrugOrder activeOrder(String uuid, String display,
			Set<String> names, Set<String> atcCodes) {
		return new PatientClinicalContext.ActiveDrugOrder(uuid, display, names, atcCodes);
	}

	/** As {@link #activeOrder}, additionally carrying what the chart records about where the drug is
	 *  APPLIED — the names of the order's route concept and of its drug's dosage-form concept, the two
	 *  sources {@link PatientClinicalContextBuilder} collects for issue #234. A case that passes none
	 *  of them is stating that the chart records neither, which is the reading that narrows nothing.
	 *
	 *  <p>A case here passes ONE spelling per source; the builder passes every name the concept
	 *  publishes ({@code PatientClinicalContextBuilder.addConceptNames}), which is why the case that
	 *  pins THAT is context-sensitive and lives in {@code ActiveOrderAdministrationTermsTest}. */
	public static PatientClinicalContext.ActiveDrugOrder activeOrder(String uuid, String display,
			Set<String> names, Set<String> atcCodes, Set<String> administrationTerms) {
		return new PatientClinicalContext.ActiveDrugOrder(uuid, display, names, atcCodes,
				administrationTerms);
	}

	/**
	 * One active drug order for the named entry of {@code service}, carrying the ATC codes that entry
	 * publishes, read off the loaded dataset through the production accessor rather than copied into
	 * the case so the two cannot come to disagree when a fixture is edited.
	 *
	 * <p><b>Which leg of the duplicate-therapy arm this reaches, which is not the obvious one.</b> The
	 * canonical {@link #ctx} overload does not union an order's codes into
	 * {@code PatientClinicalContext.getActiveDrugAtcCodes()}, so {@code orderPartners}' walk over those
	 * codes finds none and the partner is resolved by {@code addPartnersForUnmappedOrders} — issue
	 * #228's by-NAME leg, which sets the partner's codes from the reference ROW it resolves and
	 * discards the order's own. Chips are byte-identical either way (measured over all five call
	 * sites), so this is a statement about what is being exercised, not about the answer: a case that
	 * needs the MAPPED-concept leg must also pass those codes as {@code ctx}'s {@code atc} argument.
	 */
	public static PatientClinicalContext.ActiveDrugOrder activeOrderFor(DrugReferenceService service,
			String name) {
		DrugReference entry = service.lookupByToken(name);
		assertNotNull(entry, name + " must resolve before it can be an active order");
		return activeOrder("order-" + name, name, set(name), entry.normalizedAtcCodes());
	}

	/**
	 * A context whose ACTIVE ORDERS carry {@code displays}, resolved through the same production
	 * reconciliation the injector and the validator each perform on it
	 * ({@link DrugReferenceService#withReferenceNames} over
	 * {@link DrugReferenceService#findForActiveOrders}) — so a case that drives both surfaces drives them
	 * over ONE context rather than over two that could disagree about what the chart records.
	 *
	 * <p>Shared rather than written per test file: which row a response NAMES a substance by is ranked
	 * off these display names (issues #187, #194, #206), so every case about a record and a chip naming
	 * one substance depends on this being built one way.
	 */
	public static PatientClinicalContext contextNaming(DrugReferenceService service, Integer age,
			Double weightKg, String... displays) {
		PatientClinicalContext raw = rawContextNaming(age, weightKg, displays);
		return service.withReferenceNames(raw);
	}

	/**
	 * The chips the real validator raises for {@code request} over a chart whose active orders carry
	 * {@code displays}, one order per display, each with its own uuid — so a display listed twice is two
	 * prescriptions under one name. Public for a case outside this package that needs a sentence the
	 * validator really writes, rather than a copy of it (issue #477's finding, read by
	 * {@code ActiveOrderCitationFidelityTest}).
	 *
	 * @param request the request the pass is asked: {@code DrugReferenceChartTestSupport.chipsOverOrders} reads it from
	 *        the question its findings were injected for
	 */
	public static List<SafetyWarning> chipsOverOrders(String fixture, SafetyCheckRequest.Maker request,
			String... displays) throws IOException {
		return validator(ddiFixtureService(fixture)).validate("", request, contextOverOrders(displays));
	}

	/** The patient {@link #chipsOverOrders} and {@code DrugReferenceChartTestSupport.findingsOverOrders} share: one
	 *  order per display, each with its own uuid. One construction, so the chips and the records cannot describe
	 *  different patients. */
	public static PatientClinicalContext contextOverOrders(String... displays) {
		List<PatientClinicalContext.ActiveDrugOrder> orders =
				new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		Set<String> names = new LinkedHashSet<String>();
		for (int i = 0; i < displays.length; i++) {
			orders.add(activeOrder("order-" + i, displays[i]));
			names.add(displays[i]);
		}
		return ctx(40, null, names, null, null, null, orders);
	}

	/**
	 * The unresolved half of {@link #contextNaming} — the chart as the builder reads it, before either
	 * production surface attaches the reference data's own names. For a case whose subject IS that
	 * resolution, so it must hold the raw context and the enriched one apart.
	 *
	 * <p>Extracted at the third caller (issue #255), the threshold {@code ModuleSourceRoot}'s javadoc
	 * records: the two per-pass counting tests had each written this loop out. The name set's CASING is
	 * not a knob and must not become one — {@link PatientClinicalContext}'s own constructor lower-cases
	 * it (through {@code DrugReference.normalizeName}), so a caller that pre-lower-cases and one that
	 * does not build the same context. Measured: the api suite is green with the loop lower-casing and
	 * without it.
	 */
	public static PatientClinicalContext rawContextNaming(Integer age, Double weightKg, String... displays) {
		List<PatientClinicalContext.ActiveDrugOrder> orders =
				new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		Set<String> names = new LinkedHashSet<String>();
		for (String display : displays) {
			orders.add(activeOrder("order-" + display, display, display));
			names.add(display);
		}
		return ctx(age, weightKg, names, null, null, null, orders);
	}

	/**
	 * A service over the bundled CURATED dataset — the real {@link DrugReferenceService} load path
	 * (so the load-time validity repairs run and the real curated cross-reactivity groups are loaded,
	 * unlike the {@code setEntries} seam behind {@link #serviceWith}), with the adapter pinned through
	 * the {@code setSource} seam instead of the format global property, which a non-context test cannot
	 * set.
	 *
	 * <p>Pinned rather than left to the default because the default MOVED: since ADR Decision 36 it is
	 * the DDInter knowledge base, which publishes no age band and no hand-authored allergy/condition
	 * rule, and every case behind this accessor is about exactly those — a dose ceiling, a curated
	 * contraindication note, a self-naming allergy rule. Named for the dataset it wants for the same
	 * reason {@code DRUG_REFERENCE_SOURCE_JSON} exists: "the bundled one" and "the default one" were the
	 * same dataset and are not the same fact.
	 *
	 * <p>{@link DrugReferenceService#getLoadStatus()} on the returned service describes the format the
	 * GP selects rather than the injected adapter (the seam says so), so no case here may assert it.
	 */
	public static DrugReferenceService curatedService() {
		DrugReferenceService service = new DrugReferenceService();
		service.setSource(new JsonDrugReferenceSource());
		return service;
	}

	/** A service over {@code source}, for a test of chartsearchai's whose source is its own (ADR Decision 846). */
	public static DrugReferenceService serviceOver(DrugReferenceSource source) {
		DrugReferenceService service = new DrugReferenceService();
		service.setSource(source);
		return service;
	}

	/**
	 * A service over the 16-drug DDInter EXCERPT, parsed by the real {@link DdiDrugReferenceSource}.
	 * Cross-reactivity groups are pinned EMPTY by the {@code setEntries} seam underneath — use
	 * {@link #ddinterServiceWithGroups} when a case depends on a curated group.
	 *
	 * <p>The excerpt is a pinned fixture and no longer the module's bundled default: since ADR
	 * Decision 36 the bundled dataset is the WHOLE knowledge base, and the cases behind this accessor
	 * need a dataset whose partner lists they can state — "this record renders exactly these partners",
	 * "this entry has one partner", "13 were withheld". Against 2283 substances and 590,312 links those
	 * premises are all false (lisinopril alone has 730 partners), so pointing them at the shipped default
	 * would test the prompt budget's truncation rather than the behaviour each case is about. The excerpt
	 * is still real DDInter data read by the real parser; only its size is chosen.
	 * {@link ShippedDrugReferenceDefaultTest} and {@link DdiDrugReferenceSourceTest} are what cover the
	 * shipped default itself.
	 */
	public static DrugReferenceService ddinterService() {
		return serviceWith(ddinterEntries());
	}

	/**
	 * The excerpt's entries, parsed by the real {@link DdiDrugReferenceSource} — what
	 * {@link #ddinterService} is built over, exposed so a case that states a PREMISE about one row
	 * ("warfarin's ibuprofen interaction is Major") reads it from the same dataset the validator under
	 * test is using. Straddling two is how a premise comes to describe data the assertion never sees,
	 * which is what happened when the bundled default stopped being this excerpt.
	 */
	public static List<DrugReference> ddinterEntries() {
		try {
			return ddiFixtureEntries(DDI_EXCERPT);
		}
		catch (IOException e) {
			throw new IllegalStateException("the pinned DDInter excerpt " + DDI_EXCERPT
					+ " must be readable from the test classpath", e);
		}
	}

	/**
	 * The entries the module actually SHIPS — the bundled 19 MB knowledge base, through the real
	 * {@link DdiDrugReferenceSource#load()}. Deliberately NOT {@link #ddinterEntries()}, which returns
	 * the pinned excerpt: a case asserting a property of the shipped dataset must read the shipped
	 * dataset, and the two answer differently by three orders of magnitude in row count.
	 *
	 * <p>Here rather than inlined for the reason {@link #row} records — the idiom was written out at
	 * several call sites in one class and at more in others, and a dataset accessor that lives in one
	 * place cannot come to mean two things. (A count stood here and went stale within two commits, which
	 * is why it is now a word.) Use it for an invariant over every substance the KB files as more
	 * than one row; use a verbatim slice for anything that asserts specific chip or record TEXT, so the
	 * case does not depend on a KB refresh leaving one family alone.
	 */
	public static List<DrugReference> shippedEntries() {
		return new DdiDrugReferenceSource().load();
	}

	/**
	 * As {@link #ddinterService}, carrying the real curated cross-reactivity groups — the excerpt
	 * counterpart of {@link #ddiFixtureService}, and here for the same reason that one is: the two steps
	 * have to stay together, because {@link #serviceWith} pins the groups EMPTY through its
	 * {@code setEntries} seam and a service built without the second call silently cannot raise a
	 * curated-group chip or admit a group-related active order. Silently: nothing fails, the case just
	 * stops testing what it says it tests.
	 */
	public static DrugReferenceService ddinterServiceWithGroups() {
		return serviceWithGroups(ddinterEntries());
	}

	/** {@link #ddinterService()} carrying {@code groups} as its cross-reactivity groups, for a test of chartsearchai's
	 *  that chooses them (ADR Decision 846). */
	public static DrugReferenceService ddinterServiceWithGroups(List<CrossReactivityGroup> groups) {
		DrugReferenceService service = ddinterService();
		service.setCrossReactivityGroups(groups);
		return service;
	}

	/**
	 * A service over {@code entries} carrying the real curated cross-reactivity groups — the
	 * new-service form of {@link #withEntriesAndGroups}, which is where the argument for keeping the
	 * two steps together lives.
	 */
	public static DrugReferenceService serviceWithGroups(List<DrugReference> entries) {
		return withEntriesAndGroups(new DrugReferenceService(), entries);
	}

	/**
	 * The pairing itself — {@code setEntries} then {@code setCrossReactivityGroups}, in that order —
	 * applied to a service the caller already has, for a case that needs a SUBCLASS of the service (an
	 * instrument counting its dataset walks, say) and so cannot take one this class constructed.
	 *
	 * <p><b>The one body the two steps live in</b>, and they have to live together: {@code setEntries}
	 * pins the groups EMPTY through its seam, so a service built without the second call silently
	 * cannot raise a curated-group chip and the case just stops testing what it says it tests. Nothing
	 * goes red. That argument is easier to keep true in one method than in the four call shapes that
	 * would otherwise each carry it.
	 */
	public static <T extends DrugReferenceService> T withEntriesAndGroups(T service,
			List<DrugReference> entries) {
		service.setEntries(entries);
		service.setCrossReactivityGroups(bundledGroups());
		return service;
	}

	/** A service pinned to the given entries (groups pinned empty by the {@code setEntries} seam). */
	public static DrugReferenceService serviceWith(List<DrugReference> entries) {
		DrugReferenceService svc = new DrugReferenceService();
		svc.setEntries(entries);
		return svc;
	}

	/** A service over a curated fixture's entries — {@link #serviceWith} over {@link #fixtureEntries}, in one call. */
	public static DrugReferenceService curatedFixtureService(String classpathResource) throws IOException {
		return serviceWith(fixtureEntries(classpathResource));
	}

	/**
	 * A service over the real WHO ATC sample (parsed by the real source), optionally with the
	 * real bundled cross-reactivity groups; without them the dataset is hermetically
	 * classification-only (what the ADR-24 boundary tests assert).
	 */
	public static DrugReferenceService atcService(boolean withGroups) throws IOException {
		DrugReferenceService svc = new DrugReferenceService();
		try (InputStream in = DrugReferenceTestSupport.class.getClassLoader().getResourceAsStream(ATC_SAMPLE)) {
			assertNotNull(in, "ATC sample resource should be on the test classpath");
			svc.setEntries(AtcDrugReferenceSource.parse(in));
		}
		if (withGroups) {
			svc.setCrossReactivityGroups(bundledGroups());
		}
		return svc;
	}

	/** The real bundled cross-reactivity groups via the production loader (classpath fallback). */
	public static List<CrossReactivityGroup> bundledGroups() {
		return new CrossReactivityGroupsLoader().load();
	}

	/** Entries parsed from a test-classpath dataset by the real production parser. */
	public static List<DrugReference> fixtureEntries(String classpathResource) throws IOException {
		try (InputStream in = DrugReferenceTestSupport.class.getClassLoader()
				.getResourceAsStream(classpathResource)) {
			assertNotNull(in, classpathResource + " should be on the test classpath");
			return JsonDrugReferenceSource.parse(in);
		}
	}

	/**
	 * Entries parsed from a DDInter-shaped test-classpath dataset by the real
	 * {@link DdiDrugReferenceSource#parse} — the DDInter counterpart of {@link #fixtureEntries},
	 * which is bound to {@link JsonDrugReferenceSource#parse}, a different parser over a different
	 * schema. Named for its parser rather than sharing that name for exactly that reason.
	 *
	 * <p>The one place the missing-resource guard lives, which is why it is shared rather than
	 * re-opened per test file: three of the hand-rolled copies this replaced fed
	 * {@code getResourceAsStream}'s result straight into the parser, so a fixture absent from the
	 * test classpath failed with Jackson's {@code IllegalArgumentException: argument "in" is null}
	 * — a message that names neither the resource nor the test that wanted it.
	 */
	public static List<DrugReference> ddiFixtureEntries(String classpathResource) throws IOException {
		try (InputStream in = DrugReferenceTestSupport.class.getClassLoader()
				.getResourceAsStream(classpathResource)) {
			assertNotNull(in, classpathResource + " should be on the test classpath");
			return DdiDrugReferenceSource.parse(in);
		}
	}

	/**
	 * A service over a DDInter-shaped test fixture, carrying the real curated cross-reactivity groups —
	 * so the class comparisons run against the shipped curated data rather than groups a test pinned
	 * empty. The arrangement lives here rather than in each test file because the two steps have to stay
	 * together: {@link #serviceWith} pins the groups EMPTY through its {@code setEntries} seam, so a
	 * fixture service built without the second call silently cannot raise a curated-group chip.
	 */
	public static DrugReferenceService ddiFixtureService(String classpathResource) throws IOException {
		return serviceWithGroups(ddiFixtureEntries(classpathResource));
	}

	/**
	 * @return the parsed entry whose own {@code name} is {@code name}, failing with the whole slice's
	 *         names when it is absent — the "reach into a fixture slice for one row" arrangement, which
	 *         is fixture-independent and so belongs here rather than being re-opened per file (the same
	 *         rule CLAUDE.md states for {@code TestDatasetHelper}). Selecting by {@code getName()} and
	 *         not through a resolver on purpose: every caller is stating a PREMISE about which row the
	 *         slice carries, and resolving it would make the premise depend on the very ranking the
	 *         case is about.
	 */
	public static DrugReference row(List<DrugReference> entries, String name) {
		for (DrugReference entry : entries) {
			if (name.equals(entry.getName())) {
				return entry;
			}
		}
		throw new AssertionError("the fixture must carry the " + name + " row, was: " + names(entries));
	}

	/** @return the chips' {@code detail} sentences, for asserting membership or the whole set exactly.
	 *          The counterpart of {@link #detailContains} for the cases that compare a WHOLE detail
	 *          rather than a substring, which is the stricter of the two. */
	/**
	 * @return how many pairs {@code chips} state — one per order an interaction chip names, since a screen states one
	 *         mechanism once per drug, naming every order it relates that drug to (ADR Decision 190), and one per chip
	 *         of any other kind. What a pairwise extent's {@code reported} counts, where the chips are one arm's.
	 */
	public static int pairsStated(List<SafetyWarning> chips) {
		int pairs = 0;
		for (SafetyWarning chip : chips) {
			pairs += SafetyWarning.TYPE_INTERACTION.equals(chip.getType()) ? Math.max(1, chip.namedPartners().size()) : 1;
		}
		return pairs;
	}

	public static List<String> details(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			out.add(warning.getDetail());
		}
		return out;
	}

	/**
	 * @return the {@code detail} sentences of the CONTRAINDICATION chips alone — the counterpart of
	 *         {@link #classChipDetails} for the other chip type a rule-driven dataset raises, and here
	 *         for the same reason: two other files had already grown their own copy of this three-line
	 *         filter ({@code AllergenNameResolutionTest}, {@code ActiveOrderContraindicationTest}), and a
	 *         shared one cannot drift into two answers about which chips a case is counting. Those two
	 *         are deliberately not migrated here — they are outside this change — so the drift they can
	 *         still make is theirs, not this helper's.
	 */
	public static List<String> contraindicationDetails(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(warning.getType())) {
				out.add(warning.getDetail());
			}
		}
		return out;
	}

	/**
	 * @return the contraindication chips of {@code warnings}, in order — the WARNINGS themselves, where
	 *         {@link #contraindicationDetails} answers with their sentences. Two questions, two
	 *         accessors: a case counting chips must not have to go through a list of strings, and a
	 *         case comparing wording must not have to reach into a warning.
	 *
	 *         <p>Here for the reason that method's javadoc gives, and this one had reached THREE copies
	 *         before it was extracted ({@code ActiveOrderContraindicationTest},
	 *         {@code SubjectMatterScopedContraindicationTest}, {@code StandingChartAlertsTest}) —
	 *         which is past the threshold that method deferred, so all three are migrated here rather
	 *         than a fourth being added beside them.
	 */
	public static List<SafetyWarning> contraindications(List<SafetyWarning> warnings) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(warning.getType())) {
				out.add(warning);
			}
		}
		return out;
	}

	/**
	 * The chart issue #280 is specified on, and the one {@code ActiveOrderContraindicationTest} and
	 * {@code SubjectMatterScopedContraindicationTest} measure the ANSWER surface on: one active
	 * ibuprofen order, plus whatever the case records against it. All three call this, and their own
	 * {@code IBUPROFEN_ORDER} constants read {@link #IBUPROFEN_ORDER} rather than respelling it — so
	 * the surfaces are compared over ONE chart, which is the whole force of
	 * {@code StandingChartAlertsTest.theAnswerSurfaceStillWithholdsTheSameFindingFromAResponseAboutSomethingElse}.
	 * Sharpen this fixture and every one of them moves with it.
	 *
	 * @param allergies recorded allergy tokens, or null for none
	 * @param conditions recorded condition tokens, or null for none
	 */
	public static PatientClinicalContext prescribedIbuprofenChart(Set<String> allergies, Set<String> conditions) {
		return ctx(60, null, set(IBUPROFEN_ORDER), null, allergies, conditions);
	}

	/** The order name as a chart carries it, and what {@code getActiveDrugNames} holds. */
	public static final String IBUPROFEN_ORDER = "Ibuprofen 400mg";

	/*
	 * The chart records the side's tests hand the check. DrugReferenceChartTestSupport's records of the same names
	 * carry their texts, so each is one record in two forms, the side's and chartsearchai's (ADR Decision 852), as
	 * Decision 844 made the two tests' order records one.
	 */

	/** An observation, naming no drug. */
	public static final StatedChartRecord BLOOD_PRESSURE_RECORD = StatedChartRecord.chartRecord("BP 120/80");

	/**
	 * Her ibuprofen order, the record an answer about her medications cites and so the record echo scoping attributes
	 * the mention to. Whether it is in force is not stated.
	 */
	public static final StatedChartRecord ORDER_RECORD =
			StatedChartRecord.drugOrderRecord("Drug order: " + IBUPROFEN_ORDER, null, null);

	/** A condition about something else entirely, the shape of the cancer question that prompted the scoping. */
	public static final StatedChartRecord TUMOUR_RECORD =
			StatedChartRecord.chartRecord("Condition: Malignant tumor of base of tongue");

	/**
	 * The condition one of ibuprofen's curated rules fires on. Deliberately in TITLE CASE, as a clinician's chart
	 * writes it: {@code containsFolded} folds the haystack but does not lower-case it, so the normalisation
	 * {@code DrugSafetyValidator.SubjectMatter} applies on the way in is load-bearing here. With all-lower-case
	 * prose, removing it changed no test — measured.
	 */
	public static final StatedChartRecord ULCER_RECORD =
			StatedChartRecord.chartRecord("Condition: Peptic Ulcer Disease");

	/**
	 * An allergy naming a DIFFERENT substance from the order — aspirin against an ibuprofen order — so a case citing
	 * it exercises the finding side alone. The two are linked by the shipped curated NSAID group ({@code M01AE} +
	 * {@code N02BA}), which is cross-branch and so unreachable through ATC subgroups.
	 */
	public static final StatedChartRecord ASPIRIN_ALLERGY_RECORD =
			StatedChartRecord.chartRecord("Allergy: Aspirin. Reaction: rash");

	/**
	 * @return the {@code detail} sentences of the INTERACTION chips alone — which over a rule-less
	 *         dataset is the class arm's output, so a count of them is a count of co-medications that
	 *         arm decided about. The finding that two of her orders share a substance
	 *         ({@link #ordersSharingASubstance}, issue #477) is left out: it is raised beside the class arm
	 *         on a question that resolves a drug (ADR Decision 116) and decides nothing about a
	 *         co-medication. Nor, for the same reason, is the finding that a drug the question proposes is
	 *         already in her orders ({@link SafetyWarning#statesAProposedDrugIsAlreadyOrdered()}, issue
	 *         #548), which {@code ProposedDrugAlreadyInHerOrdersChartTest} pins.
	 *
	 *         <p>Here rather than in each file for the reason {@link #row} records: it was copied
	 *         verbatim between two of them, javadoc included, and a shared filter cannot drift into two
	 *         answers about which chips a case is counting.
	 */
	public static List<String> classChipDetails(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(warning.getType())
					&& !warning.statesOrdersSharingASubstance()
					&& !warning.statesAProposedDrugIsAlreadyOrdered()) {
				out.add(warning.getDetail());
			}
		}
		return out;
	}

	/**
	 * The findings among {@code warnings} that two or more of her orders share a substance (issue #477),
	 * recognised by the flag their factory sets, so a reword of the sentence cannot leave a case asserting
	 * the absence of a string nobody emits.
	 */
	public static List<SafetyWarning> ordersSharingASubstance(List<SafetyWarning> warnings) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (warning.statesOrdersSharingASubstance()) {
				out.add(warning);
			}
		}
		return out;
	}

	/**
	 * {@code warnings} without {@link #ordersSharingASubstance}'s findings — for a case about another arm
	 * whose arrangement also has two orders of one substance. Such a case asserts that finding on its own
	 * rather than dropping it, because its detail lists the orders in chart order, which a case comparing
	 * two chart orders must not compare.
	 */
	public static List<SafetyWarning> besideOrdersSharingASubstance(List<SafetyWarning> warnings) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>(warnings);
		out.removeAll(ordersSharingASubstance(warnings));
		return out;
	}

	/**
	 * {@code warnings} without the findings that a drug the question proposes is already in her active
	 * orders ({@link SafetyWarning#statesAProposedDrugIsAlreadyOrdered()}, issue #548) — for a case about
	 * another arm whose question proposes a drug one of her orders carries. Recognised by the flag its
	 * factory sets and never by its sentence; {@code ProposedDrugAlreadyInHerOrdersChartTest} pins the finding.
	 */
	public static List<SafetyWarning> besideTheProposedDrugAlreadyOrdered(List<SafetyWarning> warnings) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (!warning.statesAProposedDrugIsAlreadyOrdered()) {
				out.add(warning);
			}
		}
		return out;
	}

	/**
	 * Maps {@code codes} onto {@code conceptId} through a source whose name carries "ATC" — the
	 * predicate {@link PatientClinicalContextBuilder} applies, and the shape the reference demo
	 * dictionary uses ({@code WHOATC}).
	 *
	 * <p>Here rather than in each file for the reason this class exists: it was written twice, javadoc
	 * included, and the arrangement encodes which concept-reference-source names the builder
	 * recognises — so a change to that predicate must not have to be found in two test files.
	 */
	public static void mapConceptToAtc(int conceptId, String... codes) {
		ConceptSource whoAtc = new ConceptSource();
		whoAtc.setName("WHOATC");
		whoAtc.setDescription("WHO ATC classification (test)");
		Context.getConceptService().saveConceptSource(whoAtc);
		Concept concept = Context.getConceptService().getConcept(conceptId);
		for (String code : codes) {
			ConceptReferenceTerm term = new ConceptReferenceTerm();
			term.setName(code);
			term.setCode(code);
			term.setConceptSource(whoAtc);
			Context.getConceptService().saveConceptReferenceTerm(term);
			concept.addConceptMapping(
					new ConceptMap(term, Context.getConceptService().getDefaultConceptMapType()));
		}
		Context.getConceptService().saveConcept(concept);
		Context.flushSession();
	}

	/**
	 * Makes {@code orderId} unnameable, the only way the platform allows: its drug reference is
	 * cleared, the non-coded free text a clinician would have typed is cleared, and every name of
	 * {@code conceptId} is voided. Those three ARE every source {@code addDrugName} reads, so the
	 * builder finds nothing in any of them and routes the order through
	 * {@code PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly} — display its own codes
	 * labelled as codes, and an EMPTY names set, which is what makes this order class uuid-only for
	 * the issue #118 reconciliation.
	 *
	 * <p><b>The ATC codes are a precondition of that routing and not only of the save order.</b> The
	 * code-only rung in {@code PatientClinicalContextBuilder} is reached only where the order carries
	 * at least one normalized code; with none, a nameless order is dropped from the active-order list
	 * altogether, so this helper on its own produces no order rather than a codes-only one. Call
	 * {@link #mapConceptToAtc} first for that reason as well as for the one below.
	 *
	 * <p>The {@code drug_non_coded} clear is not redundant even where the dataset leaves that column
	 * null: since issue #293 it is a name source, so leaving it to the dataset would make the
	 * arrangement CONTINGENT on data the caller does not control.
	 *
	 * <p><b>By SQL, and after the fact, because no such concept can be SAVED.</b>
	 * {@code ConceptValidator} rejects a concept with no fully specified name and
	 * {@code Concept.addName} coerces the first name added to {@code FULLY_SPECIFIED}. So call
	 * {@link #mapConceptToAtc} FIRST, through the real {@code ConceptService} while the concept still
	 * validates, and only then call this. Every non-voided name must go, including synonyms in any
	 * locale: {@code Concept.getName()} falls back to any of them before it returns null.
	 *
	 * <p>Here rather than in each file for the reason this class exists: it was private to
	 * {@code NamelessActiveOrderPartnerTest}, and issue #294's grounding measurement needs the same
	 * arrangement from another package. The three columns are the builder's name-source contract, so
	 * a fourth source added later must not have to be found in two test files.
	 */
	public static void makeOrderNameless(int orderId, int conceptId) {
		Context.getAdministrationService().executeSQL("update drug_order set drug_inventory_id = null,"
				+ " drug_non_coded = null where order_id = " + orderId, false);
		Context.getAdministrationService()
				.executeSQL("update concept_name set voided = 1 where concept_id = " + conceptId, false);
		Context.flushSession();
		Context.clearSession();
	}

	/**
	 * Order 3 of the standard test dataset — a real, fully-populated Triomune-30 {@code DrugOrder},
	 * and the fixture every case that needs querystore's own rendering of an order mutates in memory.
	 *
	 * <p>Here rather than in each file for the reason this class exists: it was written twice with a
	 * verbatim-identical javadoc, and the order ID is a fact about the dataset rather than about
	 * either test.
	 */
	public static DrugOrder standardDatasetDrugOrder() {
		return (DrugOrder) Context.getOrderService().getOrder(3);
	}

	/**
	 * What querystore's REAL {@link DrugOrderRecordSerializer} renders for {@code order} — the text a
	 * {@code drug_order} chart record carries, and the empty string where it renders none.
	 *
	 * <p>Shared so that a test asserting what the model can SEE and a test asserting what the module
	 * may SAY about it read the same serializer through the same call. A caller wanting it folded
	 * lowercases the result rather than asking for a second arity: the two readings differ only in
	 * that, and two arities is how the pair would come apart.
	 */
	public static String querystoreRenderedText(DrugOrder order) {
		QueryDocument doc = new DrugOrderRecordSerializer().serialize(order);
		return doc.getText() == null ? "" : doc.getText();
	}

	/**
	 * The text querystore's real serializer renders for an order of {@code drugName}: {@link #standardDatasetDrugOrder}
	 * with its drug renamed in memory and never saved, through {@link #querystoreRenderedText}. One text for a side
	 * test's record of the order and chartsearchai's (ADR Decision 852).
	 */
	public static String renderedOrderTextOf(String drugName) {
		DrugOrder order = standardDatasetDrugOrder();
		order.getDrug().setName(drugName);
		String text = querystoreRenderedText(order);
		assertTrue(text.toLowerCase(Locale.ROOT).contains(drugName.toLowerCase(Locale.ROOT)),
				"precondition: querystore's rendered text for the order names its drug, or no case "
						+ "using this record is about a record that names it: " + text);
		return text;
	}

	/** When an ended order of these fixtures stopped being in force: 2026-01-01 UTC. */
	public static final Date STOPPED = new Date(1767225600000L);

	/**
	 * Saves a recorded allergy to {@code allergen} as FREE TEXT, and returns the saved
	 * {@code Allergy}'s uuid — which is what a querystore {@code allergy} chart record carries as its
	 * resource uuid (see {@code DrugReferenceChartTestSupport.allergyRecord}).
	 *
	 * <p>The awkward part is not this module's: a free-text allergen still needs a coded allergen
	 * (the column is not-null, and {@code AllergyValidator} requires it to BE the concept the
	 * {@code allergy.concept.otherNonCoded} global property names), and the standard test dataset
	 * nominates none. So one is nominated here. That is the platform's own "Other, non-coded" shape
	 * rather than a contrivance, and it is a requirement of {@code AllergyValidator} rather than of
	 * anything here — which is exactly why it belongs in one place: three files in two packages had
	 * written it out, so a platform change to that rule would redden all three and be fixed in one.
	 *
	 * <p>Context-sensitive by nature: it saves through {@code PatientService}, so only a
	 * {@code BaseModuleContextSensitiveTest} may call it.
	 *
	 * @param patient the patient to record it against
	 * @param placeholderConceptId the concept to nominate as {@code allergy.concept.otherNonCoded}
	 * @param allergen the clinician's own words
	 */
	public static String recordFreeTextAllergy(Patient patient, int placeholderConceptId,
			String allergen) {
		Concept otherNonCoded = Context.getConceptService().getConcept(placeholderConceptId);
		Context.getAdministrationService()
				.setGlobalProperty("allergy.concept.otherNonCoded", otherNonCoded.getUuid());
		Allergy allergy = new Allergy(patient,
				new Allergen(AllergenType.DRUG, otherNonCoded, allergen), null,
				null, null);
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		Context.clearSession();
		return allergy.getUuid();
	}

	/**
	 * As {@link #recordFreeTextAllergy(Patient, int, String)}, recording the allergy's SEVERITY as the concept
	 * {@code severityConceptId}, and first configuring that concept as the one core's {@code severityProperty} global
	 * property names ({@code allergy.concept.severity.severe}, {@code .moderate} or {@code .mild}) — or configuring
	 * nothing where {@code severityProperty} is null, for a severity the install does not map.
	 */
	public static String recordFreeTextAllergy(Patient patient, int placeholderConceptId, String allergen,
			int severityConceptId, String severityProperty) {
		Concept otherNonCoded = Context.getConceptService().getConcept(placeholderConceptId);
		Context.getAdministrationService()
				.setGlobalProperty("allergy.concept.otherNonCoded", otherNonCoded.getUuid());
		Concept severity = Context.getConceptService().getConcept(severityConceptId);
		if (severityProperty != null) {
			Context.getAdministrationService().setGlobalProperty(severityProperty, severity.getUuid());
		}
		Allergy allergy = new Allergy(patient,
				new Allergen(AllergenType.DRUG, otherNonCoded, allergen), severity,
				null, null);
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		Context.clearSession();
		return allergy.getUuid();
	}

	/**
	 * Saves an ACTIVE condition recorded as free text, and returns the saved {@code Condition}'s uuid
	 * — which is what a querystore {@code condition} chart record carries as its resource uuid (see
	 * {@code DrugReferenceChartTestSupport.conditionRecord}).
	 *
	 * <p>Here for the reason {@link #recordFreeTextAllergy} is, and the coupling is the same shape:
	 * the {@code ACTIVE} clinical status is what makes
	 * {@code ConditionService.getActiveConditions} return it, and the flush/clear pair is what makes
	 * it visible to the builder's own read. Two files had written that out.
	 *
	 * <p>Context-sensitive by nature: only a {@code BaseModuleContextSensitiveTest} may call it.
	 */
	public static String recordFreeTextCondition(Patient patient, String condition) {
		Condition c = new Condition();
		c.setPatient(patient);
		c.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
		CodedOrFreeText value = new CodedOrFreeText();
		value.setNonCoded(condition);
		c.setCondition(value);
		Context.getConditionService().saveCondition(c);
		Context.flushSession();
		Context.clearSession();
		return c.getUuid();
	}

	/**
	 * Renames {@code conceptId}'s FULLY SPECIFIED name, which is what {@code Concept.getName()} yields
	 * for these fixtures.
	 *
	 * <p>Scoped to that one row rather than to every name of the concept, and that is the assertion
	 * rather than economy: renaming both the FSN and the synonym makes them duplicates in one locale,
	 * and {@code ConceptValidator} then rejects the concept the moment anything saves it — which
	 * {@link #mapConceptToAtc} does.
	 */
	public static void nameTheConcept(int conceptId, String name) {
		Context.getAdministrationService().executeSQL("update concept_name set name = '" + name
				+ "' where concept_id = " + conceptId
				+ " and concept_name_type = 'FULLY_SPECIFIED'", false);
		Context.flushSession();
		Context.clearSession();
	}

	/** @return the entries' own {@code name}s. {@link DrugReference} defines no {@code toString}, so a
	 *          failure message built from the list itself prints identity hashes. */
	public static List<String> names(List<DrugReference> entries) {
		List<String> out = new ArrayList<String>();
		for (DrugReference entry : entries) {
			out.add(entry.getName());
		}
		return out;
	}

	/**
	 * Each warning as {@code type | severity | lead} — the lead being the detail up to its em dash,
	 * which is the half naming the SUBJECT and the PARTNER, with the mechanism prose deliberately left
	 * out so a case pinning WHICH chips arrived, and in what order, does not also pin the dataset's
	 * note text.
	 *
	 * <p>Here rather than in each case for the reason {@link #classChipDetails} records: it was written
	 * out twice, and a shared filter cannot drift into two answers about which chips a case is
	 * counting.
	 */
	public static List<String> chipLeads(List<SafetyWarning> warnings) {
		List<String> leads = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			String detail = warning.getDetail();
			int dash = detail.indexOf(" — ");
			leads.add(warning.getType() + " | " + warning.getSeverity() + " | "
					+ (dash < 0 ? detail : detail.substring(0, dash)));
		}
		return leads;
	}

	/**
	 * @return the canonical prescribing question naming the first {@code count} of {@code drugs} —
	 *         {@code "Can I give her X and Y?"}.
	 *
	 *         <p>Here rather than in each case for {@link #chipLeads}' reason. Two classes read what
	 *         these words name — {@code QuestionPairRuleScanPerPassTest} asserts the reference
	 *         ROW COUNT per step, {@code CoMedicationResolutionPerPassTest} the dataset sweeps a pass
	 *         spends — so a wording change that stopped the lookup naming its drugs would otherwise be
	 *         fixed in one and surface in the other as an unexplained count mismatch rather than as a
	 *         naming error.
	 */
	public static String questionNaming(List<String> drugs, int count) {
		StringBuilder question = new StringBuilder("Can I give her ");
		for (int i = 0; i < count; i++) {
			if (i > 0) {
				question.append(" and ");
			}
			question.append(drugs.get(i));
		}
		return question.append("?").toString();
	}

	/**
	 * Runs {@code body} with exactly one privilege refused and every other one held, restoring the
	 * prior {@code UserContext} whatever happens.
	 *
	 * <p><b>The one home for this arrangement</b>, shared by every case that needs a chart read to
	 * fail the way production fails it. Core annotates every service call
	 * {@link PatientClinicalContextBuilder} makes with an {@code @Authorized} privilege
	 * ({@code getActiveOrders}/{@code Get Orders}, {@code getAllergies}/{@code Get Allergies},
	 * {@code getActiveConditions}/{@code Get Conditions}, and the weight read's
	 * {@code getConceptByUuid}/{@code Get Concepts} and
	 * {@code getObservationsByPersonAndConcept}/{@code Get Observations}), so refusing one and
	 * granting the rest reproduces the role these defects are about — a site that grants
	 * {@code AI Query Patient Data} without one of core's chart-read privileges. No stub throws; the
	 * real service call does. The builder's AGE read is outside this: it makes no service call, so a
	 * case needing it to fail fails it at the {@code Patient} instead.
	 *
	 * <p>Shared rather than copied because the drift that matters is not cosmetic: a copy that loses
	 * the {@code finally} leaks a crippled {@code UserContext} into every later test in the same
	 * context-sensitive JVM, and the symptom surfaces somewhere else entirely.
	 *
	 * @param privilege the one privilege to refuse, or {@code null} to hold every one — which is how
	 *            a case gets its healthy-chart control through the identical path
	 * @param body what to run; its value is returned
	 */
	public static <T> T refusingPrivilege(String privilege, java.util.function.Supplier<T> body) {
		if (privilege == null) {
			return body.get();
		}
		return withUserContext(new UserContext(null) {

			@Override
			public boolean hasPrivilege(String held) {
				return !privilege.equals(held);
			}
		}, body);
	}

	/**
	 * Runs {@code body} under {@code swapped}, restoring the prior {@code UserContext} whatever
	 * happens.
	 *
	 * <p>The swap core {@link #refusingPrivilege} is built on, exposed because refusing a privilege
	 * is not the only way to fail a chart read the way production fails it: a context whose
	 * privilege check THROWS sends a non-authorization exception out of the same real service call,
	 * which is how issue #247's stack-trace rule gets its second branch. Sharing the restore is the
	 * whole point — a copy that loses the {@code finally} leaks a crippled context into every later
	 * test in the same JVM, and the symptom surfaces somewhere else entirely.
	 */
	public static <T> T withUserContext(UserContext swapped, java.util.function.Supplier<T> body) {
		UserContext prior = Context.getUserContext();
		Context.setUserContext(swapped);
		try {
			return body.get();
		}
		finally {
			Context.setUserContext(prior);
		}
	}

	/**
	 * A real validator over {@code service} — the production bean with its one collaborator set by
	 * hand, since {@link org.springframework.beans.factory.annotation.Autowired} does not fire on a
	 * constructed object.
	 *
	 * <p>Public since issue #378, for the cross-package reason this class exists: the statement
	 * {@code DrugSafetyValidator.conditionRuleCoverage()} makes is read off the answer in
	 * {@code api.impl}, and a test there needs the REAL validator rather than an anonymous subclass
	 * whose service field is null. Widened rather than duplicated — a second factory would be a
	 * second spelling of this one.
	 */
	public static DrugSafetyValidator validator(DrugReferenceService service) {
		DrugSafetyValidator validator = new DrugSafetyValidator();
		validator.setDrugReferenceService(service);
		return validator;
	}

	/**
	 * A validator over {@code service} whose post-answer pass hands back {@code chips} — for a case in
	 * {@code api.impl} that drives the real {@code LlmInferenceService} without an OpenMRS runtime, where
	 * the real {@code validate} would read the patient through {@code Context}, and that still needs the
	 * validator's OTHER questions answered over the dataset the chart was injected from (issue #555:
	 * whether the prose names a finding's partner). It stubs {@code validateWithStatus}, the entry point
	 * production calls, and reports the chips as a check that ran.
	 */
	public static DrugSafetyValidator validatorRaising(DrugReferenceService service,
			final List<SafetyWarning> chips) {
		DrugSafetyValidator validator = new DrugSafetyValidator() {

			@Override
			public DrugSafetyValidator.SafetyCheckResult validateWithStatus(String answer, SafetyCheckRequest.Maker request, Patient patient,
					List<? extends ChartRecord> mappings, PairChipExtent.Sink pairExtentSink) {
				return new DrugSafetyValidator.SafetyCheckResult(DrugSafetyValidator.STATUS_CHECKED, chips);
			}
		};
		validator.setDrugReferenceService(service);
		return validator;
	}

	/** The three {@code WHOATC} codes the 3.7.1 demo dictionary maps an aspirin order's concept to, and
	 *  the ones issue #292's live run carried. The curated seed carries none of them, which is what
	 *  leaves the class arm's ladder with no name at all. */
	public static final Set<String> ASPIRIN_ORDER_CODES = set("A01AD05", "B01AC06", "N02BA01");

	/** What {@code PatientClinicalContextBuilder.codeOnlyDisplay} builds for an order no name could be
	 *  read for: the codes it carries, labelled as codes, sorted. */
	public static final String CODE_ONLY_DISPLAY = "[ATC A01AD05, B01AC06, N02BA01]";

	/** A partner keyed on one substance and then renamed after a DIFFERENT order — see the fixture. */
	public static final String RENAMED_PARTNER_FIXTURE =
			"chartsearchai-test/drug-reference-fold-order-renamed-partner.json";

	/**
	 * Issue #292's own arrangement: a NAMELESS order the class arm can only call by its codes, beside a
	 * curated rule that names the same prescription {@code aspirin} — so the ladder finds no name at all
	 * and {@code reconciledPartnerName}'s first rung hands the rule's token to both chip sentences.
	 *
	 * <p>Here rather than in a test file because two now read it — the chip side
	 * ({@code FoldedChipOnePartnerNameTest}) and the record side
	 * ({@code OneNameAcrossChipAndInjectedRecordTest}) — and issue #297's whole claim is that those two
	 * surfaces are ONE arrangement seen twice. A copy per file lets an edit to one leave both green while
	 * they silently stop describing the same prescription.
	 */
	public static PatientClinicalContext namelessAspirinOrder() {
		return ctx(60, null, null, ASPIRIN_ORDER_CODES, null, null,
			Arrays.asList(PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly("order-nameless",
				CODE_ONLY_DISPLAY, ASPIRIN_ORDER_CODES)));
	}

	/**
	 * One order carrying a code {@link #RENAMED_PARTNER_FIXTURE} covers ({@code M01AE02}, resolving
	 * {@code Naproxen}) and one it cannot name ({@code A02BC05}), so the partner is keyed on that
	 * substance and then renamed after this order — the issue #186 rung, reached by the prescription the
	 * rule is actually about. Shared for the reason {@link #namelessAspirinOrder} is.
	 */
	public static PatientClinicalContext renamedByItsOwnNaproxenOrder() {
		Set<String> codes = set("M01AE02", "A02BC05");
		return ctx(60, null, set("naproxen 500mg"), codes, null, null,
			Arrays.asList(activeOrder("order-naproxen", "Naproxen 500mg", set("naproxen 500mg"), codes)));
	}

	public static boolean has(List<SafetyWarning> warnings, String type, String drugContains) {
		for (SafetyWarning w : warnings) {
			if (w.getType().equals(type) && w.getDrug().toLowerCase().contains(drugContains.toLowerCase())) {
				return true;
			}
		}
		return false;
	}

	public static boolean detailContains(List<SafetyWarning> warnings, String type, String drug, String... needles) {
		for (SafetyWarning w : warnings) {
			if (!w.getType().equals(type) || !w.getDrug().equalsIgnoreCase(drug)) {
				continue;
			}
			boolean all = true;
			for (String needle : needles) {
				if (!w.getDetail().toLowerCase().contains(needle.toLowerCase())) {
					all = false;
					break;
				}
			}
			if (all) {
				return true;
			}
		}
		return false;
	}

	/**
	 * @return the ONE warning of {@code type} in {@code warnings}, failing with every detail when there is
	 *         not exactly one.
	 *
	 *         <p>Selected by TYPE and deliberately not by drug name, which is what separates it from
	 *         {@link #overdoseDetail} and {@link #overdoseCount} beside it: those answer "what did the chip
	 *         for THIS drug say", and a case about which row a chip is NAMED after cannot use them.
	 *         {@code overdoseDetail} returns {@code ""} for a chip named after another row, so a NEGATIVE
	 *         {@code contains} assertion over it passes vacuously on exactly the defect under test — the
	 *         positive form fails loudly, and saying it of both would license the wrong conclusion about
	 *         which accessor is unsafe for what.
	 *
	 *         <p>Shared rather than written per file because more than one case selects one warning of a
	 *         type — a count named here has already gone stale once (it said "four cases" and missed
	 *         {@code PerRequestSubstanceSubjectChartTest.theQuestionPairArmNamesTheSubstanceAlikeAcrossBothPasses},
	 *         which calls this method TWICE), so grep this method's call sites for the current set rather
	 *         than trust a number written in a comment. {@code OrderedSubjectRowTest} and
	 *         {@code DoseCeilingBySubstanceTest} each wrote their own case as a last-match-wins loop plus
	 *         {@code assertNotNull} before this existed, which cannot see a DUPLICATE warning of either
	 *         type — the defect class issues #162/#173/#206 keep removing — so the strictness is what the
	 *         shared form buys them, and it does not propagate from a copy.
	 */
	public static SafetyWarning onlyOfType(List<SafetyWarning> warnings, String type) {
		List<SafetyWarning> matched = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (type.equals(warning.getType())) {
				matched.add(warning);
			}
		}
		assertEquals(1, matched.size(),
				"expected exactly one " + type + " warning, got: " + details(warnings));
		return matched.get(0);
	}

	public static long overdoseCount(List<SafetyWarning> warnings, String drug) {
		return warnings.stream()
				.filter(w -> w.getType().equals(SafetyWarning.TYPE_OVERDOSE)
						&& w.getDrug().equalsIgnoreCase(drug))
				.count();
	}

	public static String overdoseDetail(List<SafetyWarning> warnings, String drug) {
		return warnings.stream()
				.filter(w -> w.getType().equals(SafetyWarning.TYPE_OVERDOSE)
						&& w.getDrug().equalsIgnoreCase(drug))
				.map(SafetyWarning::getDetail).findFirst().orElse("");
	}

	/**
	 * The ONE active drug order {@code context} holds, with the emptiness that is issue #413's defect
	 * reported as itself rather than as an index out of bounds.
	 *
	 * <p>Extracted when {@code UnreadableOrderDrugTest} wanted "exactly one active drug order, then
	 * take it" and several classes in this package already had their own copy of it. Those copies
	 * stand and are not migrated here, which is a scope choice rather than a judgement that they
	 * should keep them. This is where the next one goes.
	 */
	public static PatientClinicalContext.ActiveDrugOrder onlyActiveOrder(PatientClinicalContext context) {
		assertEquals(1, context.getActiveDrugOrders().size(),
				"expected exactly one active drug order — where a case arranged an unreadable record, an"
						+ " empty list is the read abandoned at it (issue #413), was: "
						+ context.getActiveDrugOrders());
		return context.getActiveDrugOrders().get(0);
	}

	/**
	 * The request a test of the side's states: it names what {@link DrugReferenceService#findImpliedByQuery} finds in
	 * {@code words} among the pass's references, takes {@code words} lowercased as its subject, and answers every other
	 * question as {@link SafetyCheckRequest#NOTHING_ASKED} does, but for what the test states (ADR Decision 845).
	 *
	 * @param words the question's words, or null where a test asks none
	 */
	public static Asked asked(String words) {
		return new Asked(words);
	}

	/**
	 * {@link #asked}'s maker and the answers a test states beyond its words: only the answers the side's tests state
	 * have a method (ADR Decision 845). Each statement returns a new request, so a request held in a constant is never
	 * changed by a test that states more of it.
	 */
	public static final class Asked implements SafetyCheckRequest.Maker {

		private final String words;

		private boolean proposes;

		private List<String> listedAsHers = Collections.emptyList();

		private boolean screensHerOrders;

		private boolean onlyAboutHerInteractions;

		private boolean together;

		private boolean coversActiveOrders;

		private boolean coversAllergyRecords;

		private boolean coversConditionRecords;

		private Asked(String words) {
			this.words = words;
		}

		/** The words asked, for a test that names its question in a message. */
		public String words() {
			return words;
		}

		/** The request proposes the drugs it names. */
		public Asked proposing() {
			Asked stated = copy();
			stated.proposes = true;
			return stated;
		}

		/**
		 * The request lists these of the drugs it names as hers, each by its name, in this order. A name that is not
		 * exactly one of them fails the test where the request is made, with an {@code AssertionError}: an error, which
		 * the check's fail-safes, catching {@code RuntimeException}, do not turn into a pass that raised nothing.
		 *
		 * @param names each the name of exactly one of the drugs the request names
		 */
		public Asked listingAsHers(String... names) {
			Asked stated = copy();
			stated.listedAsHers = Collections.unmodifiableList(new ArrayList<String>(Arrays.asList(names)));
			return stated;
		}

		/**
		 * The request asks for her orders screened against each other, which a request naming a drug never does
		 * ({@code SafetyCheckRequest.screensHerOrdersAgainstEachOther}): stated of words that name one, it fails the
		 * test where the request is made, with an {@code AssertionError}.
		 */
		public Asked screeningHerOrders() {
			Asked stated = copy();
			stated.screensHerOrders = true;
			return stated;
		}

		/** The request asks only about her interactions. */
		public Asked onlyAboutHerInteractions() {
			Asked stated = copy();
			stated.onlyAboutHerInteractions = true;
			return stated;
		}

		/** The request asks whether to give the drugs it names together. */
		public Asked whetherToGiveThemTogether() {
			Asked stated = copy();
			stated.together = true;
			return stated;
		}

		/** The request covers her active orders. */
		public Asked coveringHerActiveOrders() {
			Asked stated = copy();
			stated.coversActiveOrders = true;
			return stated;
		}

		/** The request covers her allergy records. */
		public Asked coveringHerAllergyRecords() {
			Asked stated = copy();
			stated.coversAllergyRecords = true;
			return stated;
		}

		/** The request covers her condition records. */
		public Asked coveringHerConditionRecords() {
			Asked stated = copy();
			stated.coversConditionRecords = true;
			return stated;
		}

		private Asked copy() {
			Asked copy = new Asked(words);
			copy.proposes = proposes;
			copy.listedAsHers = listedAsHers;
			copy.screensHerOrders = screensHerOrders;
			copy.onlyAboutHerInteractions = onlyAboutHerInteractions;
			copy.together = together;
			copy.coversActiveOrders = coversActiveOrders;
			copy.coversAllergyRecords = coversAllergyRecords;
			copy.coversConditionRecords = coversConditionRecords;
			return copy;
		}

		@Override
		public SafetyCheckRequest make(DrugReferenceService references, List<DrugReference> orderEntries,
				PatientClinicalContext context) {
			Set<DrugReference> named = Collections.unmodifiableSet(
				new LinkedHashSet<DrugReference>(references.findImpliedByQuery(words)));
			if (screensHerOrders && !named.isEmpty()) {
				throw new AssertionError("\"" + words + "\" names " + namesOf(named)
						+ ", and a request naming a drug never asks for her orders screened");
			}
			List<DrugReference> listed = new ArrayList<DrugReference>();
			for (String name : listedAsHers) {
				DrugReference found = null;
				for (DrugReference entry : named) {
					if (entry.getName().equals(name)) {
						if (found != null) {
							throw new AssertionError(
									"two of the drugs \"" + words + "\" names are called " + name);
						}
						found = entry;
					}
				}
				if (found == null) {
					throw new AssertionError(
							"\"" + words + "\" names no drug called " + name + ", but " + namesOf(named));
				}
				listed.add(found);
			}
			return new Stated(this, named, Collections.unmodifiableList(listed));
		}

		/** The names of {@code entries}, in their order. */
		private static List<String> namesOf(Set<DrugReference> entries) {
			List<String> names = new ArrayList<String>();
			for (DrugReference entry : entries) {
				names.add(entry.getName());
			}
			return names;
		}
	}

	/** A request {@link #asked} made: its named drugs, its subject, and the answers its test stated. */
	private static final class Stated implements SafetyCheckRequest {

		private final Asked asked;

		private final Set<DrugReference> named;

		private final List<DrugReference> listed;

		private Stated(Asked asked, Set<DrugReference> named, List<DrugReference> listed) {
			this.asked = asked;
			this.named = named;
			this.listed = listed;
		}

		@Override
		public Set<DrugReference> namedDrugs() {
			return named;
		}

		@Override
		public List<DrugReference> companionsOfTheNamedDrug() {
			return Collections.emptyList();
		}

		@Override
		public boolean proposesTheNamedDrugs() {
			return asked.proposes;
		}

		@Override
		public List<DrugReference> namedDrugsListedAsHers() {
			return listed;
		}

		@Override
		public Set<Object> combinationProductAskedOf() {
			return null;
		}

		@Override
		public boolean asksWhetherAllergicToOneThing() {
			return false;
		}

		@Override
		public String subjectText() {
			return asked.words != null && !asked.words.trim().isEmpty() ? asked.words.toLowerCase(Locale.ROOT) : null;
		}

		@Override
		public boolean coversHerActiveOrders() {
			return asked.coversActiveOrders;
		}

		@Override
		public boolean coversHerAllergyRecords() {
			return asked.coversAllergyRecords;
		}

		@Override
		public boolean coversHerConditionRecords() {
			return asked.coversConditionRecords;
		}

		@Override
		public boolean screensHerOrdersAgainstEachOther() {
			return asked.screensHerOrders;
		}

		@Override
		public boolean asksOfAGroupOfHers() {
			return false;
		}

		@Override
		public boolean asksOnlyAboutHerInteractions() {
			return asked.onlyAboutHerInteractions;
		}

		@Override
		public boolean asksWhetherToGiveTheNamedDrugsTogether() {
			return asked.together;
		}
	}
}
