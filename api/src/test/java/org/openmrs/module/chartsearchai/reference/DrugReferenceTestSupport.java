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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.module.querystore.model.QueryDocument;
import org.openmrs.module.querystore.serialization.DrugOrderRecordSerializer;
import org.openmrs.util.OpenmrsUtil;
import org.openmrs.module.drugsafety.reference.AtcDrugReferenceSource;
import org.openmrs.module.drugsafety.reference.CrossReactivityGroup;
import org.openmrs.module.drugsafety.reference.CrossReactivityGroupsLoad;
import org.openmrs.module.drugsafety.reference.CrossReactivityGroupsLoader;
import org.openmrs.module.drugsafety.reference.DdiDrugReferenceSource;
import org.openmrs.module.drugsafety.reference.DrugReference;
import org.openmrs.module.drugsafety.reference.DrugReferenceLoad;
import org.openmrs.module.drugsafety.reference.DrugReferenceService;
import org.openmrs.module.drugsafety.reference.DrugReferenceValidity;
import org.openmrs.module.drugsafety.reference.DrugSafetyValidator;
import org.openmrs.module.drugsafety.reference.JsonDrugReferenceSource;
import org.openmrs.module.drugsafety.reference.PairChipExtent;
import org.openmrs.module.drugsafety.reference.PatientClinicalContext;
import org.openmrs.module.drugsafety.reference.PatientClinicalContextBuilder;
import org.openmrs.module.drugsafety.reference.SafetyWarning;
import org.openmrs.module.drugsafety.reference.CitableRecord;
import org.openmrs.module.drugsafety.reference.DdiDrugReferenceSourceTest;
import org.openmrs.module.drugsafety.reference.DrugSafetyTestSeams;
import org.openmrs.module.drugsafety.reference.SafetyWarningReadings;
import org.openmrs.module.drugsafety.reference.ShippedDrugReferenceDefaultTest;

/**
 * The one set of drug-reference test helpers, shared by the reference test classes (and, via
 * the public accessors, the grounding and inference tests in {@code api.impl}) so the
 * arrangement/matcher bodies cannot drift between files (the same rule CLAUDE.md states for
 * {@code TestDatasetHelper}). Everything here constructs REAL production objects and calls
 * real production paths — no mocks, no pipeline reimplementation; the individual test files
 * keep thin, file-shaped delegates so their call sites read naturally.
 */
public final class DrugReferenceTestSupport {

	/**
	 * The real rendered text of the drug-reference record the REAL injector injects for
	 * {@code question} (DDInter excerpt, real load → parse → injectRecords → render
	 * chain). The one cross-package accessor for tests that need genuine injected record text
	 * without reimplementing the renderer.
	 */
	public static String injectedDdinterReferenceText(String question) {
		return injectedReference(injectedDdinterChart(question)).getText();
	}

	/**
	 * The REAL injector over the DDInter excerpt, for a case in another package that drives the whole
	 * {@code LlmInferenceService} and so needs production's appended records on the chart it builds:
	 * {@code LocalEngineAnswerHistoryIndependenceTest}, where the prompt and its KV seed differ by
	 * exactly what this appends.
	 */
	public static DrugReferenceInjector ddinterInjector() {
		return injector(ddinterService());
	}

	/** The one arrangement behind both public DDInter accessors, so they cannot drift apart. */
	private static PatientChart injectedDdinterChart(String question) {
		return injector(ddinterService()).injectRecords(oneRecordChart(),
				ctx(60, null, null, null, null, null), question);
	}

	/**
	 * The injected drug-reference record's mapping in {@code chart} — the mapping rather than only
	 * its text, because it is the carrier of the citation metadata (source, withheld count) that is
	 * deliberately absent from the record text (issue #117).
	 *
	 * <p>The one matcher for "the injected reference", so the reference-shaped filter cannot drift
	 * between the test files that need it. {@code DrugReferenceInjectorTest.referenceMappingFor} is
	 * deliberately separate: it selects by the drug the rendering names, which is a different
	 * question once more than one entry is injected — the loose, mapping-returning form of
	 * {@link #namesDrug} below.
	 */
	public static RecordMapping injectedReference(PatientChart chart) {
		return injectedReferences(chart).stream().findFirst().orElseThrow(() -> new IllegalStateException(
				"no drug-reference record was injected into the chart: " + chart.getText()));
	}

	/**
	 * Every injected {@code drug_reference} mapping in {@code chart}, in injection order — the
	 * reference-shaped counterpart of {@link #injectedFindings}, and the one matcher for it, so the
	 * filter cannot drift between the test files that assert HOW MANY records one question injects
	 * (issue #163: the prompt-budget cost is a count and a character total, and neither is visible
	 * from {@link #injectedReference}'s first-only view).
	 */
	public static List<RecordMapping> injectedReferences(PatientChart chart) {
		return chart.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(m.getResourceType()))
				.collect(Collectors.toList());
	}

	/**
	 * The injected {@code drug_reference} records' full rendered text, in injection order — the
	 * text-shaped view of {@link #injectedReferences}, owned here for the same reason that filter is:
	 * two files had grown their own copy of it.
	 *
	 * <p>Whole texts rather than extracted names, deliberately. A rendered record is
	 * {@code "Drug reference — <name>"} followed by {@code " (<class>; ATC …)"} only when the entry
	 * publishes one of those, then a full stop — so a name-extraction rule that splits on {@code " ("}
	 * both loses an unclassified entry's name entirely AND merges a bare name with a route-qualified
	 * sibling of it ({@code Iron} with {@code Iron (bisglycinate)}). Comparing whole texts has neither
	 * problem and is the stricter assertion.
	 */
	public static List<String> referenceTexts(PatientChart chart) {
		List<String> out = new ArrayList<String>();
		for (RecordMapping mapping : injectedReferences(chart)) {
			out.add(mapping.getText());
		}
		return out;
	}

	/**
	 * @return whether one of {@code texts} is the record rendered for the entry NAMED {@code name} —
	 *         the strict counterpart of {@code DrugReferenceInjectorTest.referenceMappingFor}, which
	 *         asks the looser {@code getText().contains(drug)} and answers with the mapping.
	 *
	 *         <p>BOTH terminators have to be accepted, and that is the whole reason this rule lives in
	 *         one place: an entry the loaded dataset classifies nowhere renders as
	 *         {@code "Drug reference — Iron."} with no parenthesis at all, so a check written against
	 *         {@code " ("} alone is blind to exactly the entries an ATC-keyed candidate set could never
	 *         have contained (found by mutation while hardening issue #151 — the assertion stayed green
	 *         with the gate deliberately broken).
	 *
	 *         <p>Residual bound: it cannot tell a bare name from a route-qualified sibling, because the
	 *         qualifier and the class parenthesis open with the same two characters. Pin the record
	 *         COUNT beside it wherever an ABSENCE is the claim.
	 */
	static boolean namesDrug(List<String> texts, String name) {
		for (String text : texts) {
			if (text.startsWith("Drug reference — " + name + " (")
					|| text.startsWith("Drug reference — " + name + ".")) {
				return true;
			}
		}
		return false;
	}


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
	 * the document is deliberately mis-shaped (a corpus sweep requires every committed fixture to parse)
	 * or because it is one line long.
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

	/**
	 * The real record mappings the REAL injector produces for {@code question} (bundled DDInter
	 * sample, real load → parse → injectRecords chain), for tests outside this package that need
	 * genuine injected mappings — including their citation metadata (source, withheld count) —
	 * rather than hand-built stand-ins.
	 */
	public static List<RecordMapping> injectedDdinterMappings(String question) {
		return injectedDdinterChart(question).getMappings();
	}

	/**
	 * The real rendered text of the active-order record the REAL injector injects for an active
	 * order the chart cannot substantiate (issue #118) — the real reconciliation → render chain,
	 * not a hand-assembled imitation of the format.
	 *
	 * <p>The TEXT and not the mapping, which is the narrower shape and now the rarer need: the cases
	 * that grade such a record take {@link #injectedNamedActiveOrderMapping} instead, since issue
	 * #294 put per-record answers on the mapping that a text cannot carry. What is left for this is a
	 * caller that must choose the record's INDEX itself — one composing it with another record built
	 * separately — and so builds the mapping by hand around a real rendered text. Its call site says
	 * why it cannot take the mapping whole.
	 */
	public static String injectedActiveOrderText(String orderUuid, String display) {
		return injectedNamedActiveOrderMapping(orderUuid, display).getText();
	}

	/**
	 * The real active-order {@link RecordMapping} the REAL injector produces for an order the chart
	 * cannot substantiate (issue #118) — the whole mapping rather than only its text, so a caller can
	 * read the per-record answers the injector stamps on it as well as the prose it rendered.
	 *
	 * <p>{@link #injectedActiveOrderText} is the older, narrower reading of this same call and now
	 * delegates to it. A test that needs a mapping must come through here rather than hand-building
	 * one: the stamps are what decides how such a citation is graded (issue #294), so a hand-built
	 * mapping would assert the very answer under test.
	 */
	static RecordMapping injectedActiveOrderMapping(PatientClinicalContext.ActiveDrugOrder order) {
		return injectedActiveOrderChart(order, "what are the patient's active medications?")
				.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.RESOURCE_TYPE_ACTIVE_DRUG_ORDER.equals(m.getResourceType()))
				.findFirst()
				.orElseThrow(() -> new IllegalStateException(
						"no active-order record was injected for order: " + order.getDisplay()));
	}

	/**
	 * The WHOLE chart the real injector produces for {@code order} and {@code question} — the one
	 * arrangement behind every active-order accessor here, so they cannot drift apart, which is the
	 * reason {@link #injectedDdinterChart} exists on the other family.
	 *
	 * <p>A caller wanting the other records of that injection — the reference entries and findings the
	 * question raises — takes this rather than rebuilding the wiring, which is how the context and the
	 * injector come to differ between a helper and the case that uses it.
	 */
	static PatientChart injectedActiveOrderChart(PatientClinicalContext.ActiveDrugOrder order,
			String question) {
		return injector(ddinterService()).injectRecords(oneRecordChart(),
				ctx(60, null, null, null, null, null, Collections.singletonList(order)), question);
	}

	/**
	 * The real injected active-order mapping for an order the module could read NO name for — the
	 * code-only stand-in of issue #290, whose record names its codes and no drug. Built through
	 * {@code PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly} and the real render chain, so a
	 * test outside this package gets the arrangement production produces rather than an imitation of
	 * its display string.
	 *
	 * <p>The display is BUILT by {@code PatientClinicalContextBuilder.codeOnlyDisplay}, the one place
	 * production makes it, rather than spelled here — a literal would keep passing if that label or
	 * separator moved, against a string production never emits. So a caller supplies the codes and
	 * nothing else.
	 *
	 * @param orderUuid the {@code Order} uuid the reconciliation carries
	 * @param atcCodes the codes the display is built from
	 */
	public static RecordMapping injectedCodesOnlyActiveOrderMapping(String orderUuid,
			Set<String> atcCodes) {
		return injectedActiveOrderMapping(DrugSafetyTestSeams.namedByCodesOnly(
				orderUuid, DrugSafetyTestSeams.codeOnlyDisplay(atcCodes), atcCodes));
	}

	/**
	 * The real injected active-order mapping for an order the module CAN name — the ordinary shape,
	 * and the counterpart of {@link #injectedCodesOnlyActiveOrderMapping} for a case asserting that
	 * the codes-only rule reaches only the record it is about.
	 */
	public static RecordMapping injectedNamedActiveOrderMapping(String orderUuid, String display) {
		return injectedActiveOrderMapping(activeOrder(orderUuid, display));
	}

	/**
	 * The real safety-finding record the REAL pipeline injects for {@code question} asked about a
	 * patient on {@code activeDrug} (with ATC code {@code atcCode}) — the whole production chain,
	 * DDInter excerpt through {@code DrugSafetyValidator.validate} and
	 * {@code injectRecords}/{@code renderFinding}, with the real validator behind the real injector
	 * (through the same {@code set*} seams the other helpers here use, in place of production's
	 * autowiring). Another of the
	 * cross-package accessors, for the grounding tests. They are deliberately not numbered: an
	 * ordinal here rots the next time one is added beside them.
	 *
	 * <p>Returns the {@link RecordMapping} rather than only its text because a grounding test needs
	 * the resource type and the citation index too, and because the argument for treating this record
	 * as module-supplied material is an argument about what THIS prose does under a cosine pass
	 * (issue #122) — a hand-assembled imitation of the finding line would not be testing it.
	 *
	 * @throws IllegalStateException when the question raises no deterministic finding, so a test
	 *         cannot silently assert nothing
	 */
	public static RecordMapping injectedSafetyFinding(String question, String activeDrug, String atcCode) {
		PatientChart chart = injectedSafetyFindingChart(question, activeDrug, atcCode);
		return injectedFindings(chart).stream().findFirst().orElseThrow(() -> new IllegalStateException(
				"no safety-finding record was injected for question: " + question));
	}

	/**
	 * The whole chart {@link #injectedSafetyFinding} reads its record out of — the one arrangement
	 * behind both, so the finding's citation index means the same thing in a test that takes the
	 * record and a test that takes the chart it sits in.
	 *
	 * <p>For the inference tests rather than the grounding ones: they need what production hands the model rather than one record of it,
	 * because the class-code fidelity check (issue #142) compares an answer against EVERY cited
	 * record, and a test served only the finding could not fail if the check ignored the rest of the
	 * chart. Pair it with {@link #safetyFindingIn} rather than with {@link #injectedSafetyFinding},
	 * which builds its own chart: two runs of one arrangement agree, but only the pair gives the
	 * test a record that IS an element of the chart it serves.
	 */
	public static PatientChart injectedSafetyFindingChart(String question, String activeDrug,
			String atcCode) {
		DrugReferenceService service = ddinterServiceWithGroups();
		return injectorWithSafety(service).injectRecords(oneRecordChart(),
				ctx(60, null, set(activeDrug), set(atcCode), null, null), question);
	}

	/**
	 * The chart the REAL pipeline produces for a patient whose only recorded allergies are
	 * {@code allergies}, asked {@code question}, over the verbatim slice at {@code fixtureResource}
	 * and the bundled cross-reactivity groups — the arrangement behind a recorded-allergy finding,
	 * which {@link #injectedSafetyFindingChart} cannot raise because it carries no allergy at all.
	 *
	 * <p>Public for the cross-package reason {@link #injectedSafetyFindingChart} is: an inference test
	 * asserting what a check did to a record needs the record to be production's own. A SLICE and
	 * deliberately not {@link #shippedEntries()} — a case reading the rendered text is what that
	 * accessor's javadoc reserves a verbatim slice for, and {@code SlicedReferenceRowProvenanceTest}
	 * is what holds a listed slice to its dataset.
	 *
	 * @throws IllegalStateException when the arrangement raises no finding at all, so a caller cannot
	 *         silently assert nothing — the contract {@link #injectedSafetyFinding} and
	 *         {@link #injectedDrugClassNoteChart} each carry for their own arm
	 */
	public static PatientChart injectedAllergyFindingChart(String fixtureResource, String question,
			List<String> allergies) throws IOException {
		PatientChart chart = injectorWithSafety(serviceWithGroups(ddiFixtureEntries(fixtureResource)))
				.injectRecords(oneRecordChart(),
						ctx(60, null, null, null, new LinkedHashSet<String>(allergies), null),
						question);
		if (injectedFindings(chart).isEmpty()) {
			throw new IllegalStateException("no safety finding was injected for allergies " + allergies
					+ " and question: " + question);
		}
		return chart;
	}

	/**
	 * {@link #injectedAllergyFindingChart} over a dataset in the module's own JSON schema, parsed by the
	 * real {@link JsonDrugReferenceSource#parse} — for a case whose premise is a hand-authored
	 * contraindication rule and its NOTE (issue #560).
	 *
	 * @throws IllegalStateException when the arrangement raises no finding at all
	 */
	public static PatientChart injectedCuratedAllergyFindingChart(String fixtureResource, String question,
			List<String> allergies) throws IOException {
		return injectedOrThrow(curatedFixtureService(fixtureResource), oneRecordChart(),
				ctx(60, null, null, null, new LinkedHashSet<String>(allergies), null), question,
				"allergies " + allergies);
	}

	/** The chart the real injector produces over the shipped knowledge base for a patient on {@code orderDisplays}, each
	 *  one active order named by its display, asked {@code question} — for a test outside this package. */
	public static PatientChart injectedChartOverOrders(String question, String... orderDisplays) {
		List<PatientClinicalContext.ActiveDrugOrder> orders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (int i = 0; i < orderDisplays.length; i++) {
			orders.add(activeOrder("order-" + i, orderDisplays[i]));
		}
		return injectedChartOverOrders(question, orders);
	}

	/** As {@link #injectedChartOverOrders(String, String...)}, over {@code orders} as given — their names and codes the
	 *  context's own, as {@link PatientClinicalContextBuilder} folds them in. */
	public static PatientChart injectedChartOverOrders(String question, List<PatientClinicalContext.ActiveDrugOrder> orders) {
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		LinkedHashSet<String> codes = new LinkedHashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			names.addAll(order.getNames());
			codes.addAll(order.getAtcCodes());
		}
		return injectorWithSafety(shippedServiceWithGroups()).injectRecords(oneRecordChart(),
				ctx(50, null, names, codes, null, null, orders), question);
	}

	/** One active order named by {@code display} — {@link #activeOrder(String, String, String...)}, for a test outside
	 *  this package. */
	public static PatientClinicalContext.ActiveDrugOrder namedOrder(String uuid, String display) {
		return activeOrder(uuid, display);
	}

	/** An active order the module could read no name for, known by {@code codes} as the builder makes it (issue #290). */
	public static PatientClinicalContext.ActiveDrugOrder codesOnlyOrder(String uuid, String... codes) {
		Set<String> set = new LinkedHashSet<String>(Arrays.asList(codes));
		return DrugSafetyTestSeams.namedByCodesOnly(uuid, DrugSafetyTestSeams.codeOnlyDisplay(set),
				set);
	}

	/** An active order named by {@code display} that has not started: scheduled to start on {@code start} (issue #553). */
	public static PatientClinicalContext.ActiveDrugOrder notStartedOrder(String uuid, String display, Date start) {
		return DrugSafetyTestSeams.named(uuid, display, new LinkedHashSet<String>(Arrays.asList(display)),
				null, null, null, start);
	}

	/**
	 * The whole chart the REAL pipeline produces for a question naming a drug CLASS the reference
	 * data resolves no substance for (issue #354) — the DDInter excerpt and the shipped
	 * cross-reactivity groups behind the real injector, so the {@code drug_class_note} mapping in it
	 * is production's own.
	 *
	 * <p>Public for the cross-package reason {@link #injectedSafetyFindingChart} is: the inference
	 * tests assert that the statement the wire publishes was read off the chart the model was given,
	 * and a hand-built mapping would let a consumer that re-asked the question pass.
	 *
	 * @throws IllegalStateException when the question raises no class note, so a test cannot silently
	 *         assert nothing — {@link #classNoteIn} is what raises it
	 */
	public static PatientChart injectedDrugClassNoteChart(String question) {
		DrugReferenceService service = ddinterServiceWithGroups();
		PatientChart chart = injectorWithSafety(service).injectRecords(oneRecordChart(),
				ctx(34, null, set("warfarin 5mg"), set("B01AA03"), null, null), question);
		classNoteIn(chart);
		return chart;
	}

	/**
	 * The chart the REAL pipeline produces when {@code base} — a chart a caller assembled with the
	 * real {@link org.openmrs.module.chartsearchai.serializer.PatientChartSerializer} — is put
	 * through the real {@code DrugSafetyValidator} behind the real {@code injectRecords}, for a
	 * patient on {@code activeDrugs} (whose concepts map to {@code activeAtcCodes}) asked
	 * {@code question}. The bundled DDInter knowledge base and the shipped cross-reactivity groups,
	 * so a caller reads the findings the shipped data really raises.
	 *
	 * <p>Public, and taking the base chart, for the reason {@link #injectedSafetyFindingChart} is
	 * public and does NOT: that one injects over {@link #oneRecordChart}, so a cross-package test
	 * cannot put the patient's own {@code drug_order} records — or records of any other type — in
	 * the chart the findings are injected into. A check that asks which chart record a finding
	 * sentence cites needs both halves in one chart, and needs the finding half to be production's
	 * own rendering rather than an imitation of it.
	 *
	 * @throws IllegalStateException when the arrangement raises no finding at all, so a caller
	 *         cannot silently assert nothing — the contract {@link #injectedAllergyFindingChart}
	 *         carries for its own arm
	 */
	public static PatientChart injectedFindingsOver(PatientChart base, String question,
			Set<String> activeDrugs, Set<String> activeAtcCodes) {
		return injectedFindingsOver(base, question, activeDrugs, activeAtcCodes, null);
	}

	/**
	 * {@link #injectedFindingsOver(PatientChart, String, Set, Set)} with the patient's own active
	 * orders carried as STRUCTURE rather than only as a flattened name/code set — which is what the
	 * #118 reconciliation reads, so this is the overload a caller needs when the arrangement is
	 * about an {@code active_drug_order} record the injector mints for an order the chart cannot
	 * substantiate.
	 */
	public static PatientChart injectedFindingsOver(PatientChart base, String question,
			Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return injectedFindingsOver(base, question, activeDrugs, activeAtcCodes, null, orders);
	}

	/**
	 * {@link #injectedFindingsOver(PatientChart, String, Set, Set)} for a patient who ALSO has
	 * recorded allergies — an arrangement in which the injector raises findings of more than one
	 * TYPE about a single drug, because the allergy contraindication arm and an order-driven
	 * interaction arm both fire on the drug the question puts in play.
	 *
	 * <p><b>Neither existing entry point can build it, which is why this one exists</b> (issue
	 * #397's review round 2): {@link #injectedFindingsOver(PatientChart, String, Set, Set)} passes
	 * no allergies at all, and {@link #injectedAllergyFindingChart} passes no active drugs and
	 * injects over {@link #oneRecordChart}. So every arrangement those two produce has the finding
	 * TYPE and the finding's drug in one-to-one correspondence, and a caller comparing whole
	 * {@code resourceKey} composites reads exactly the same answer as
	 * {@code ChartSearchAiUtils.findingSubjects}, so the mutation that method's key split exists to
	 * catch passes over any of them.
	 *
	 * @throws IllegalStateException when the arrangement raises no finding at all, as the two
	 *         overloads above do — the throw lives in the body all three share
	 */
	public static PatientChart injectedFindingsOverWithRecordedAllergies(PatientChart base,
			String question, Set<String> activeDrugs, Set<String> activeAtcCodes,
			Set<String> allergies) {
		return injectedFindingsOver(base, question, activeDrugs, activeAtcCodes, allergies, null);
	}

	/**
	 * The chips the REAL validator raises over {@code answer} for the patient
	 * {@link #injectedFindingsOver(PatientChart, String, Set, Set, List)} injects findings for — the same
	 * dataset, the same context and the same question, so the post-answer chips a case hands
	 * {@code LlmInferenceService} and the records its answer cites are one arrangement (issue #514).
	 * The ANSWER is read, as production reads it: a drug only the answer names is put in play and can
	 * raise a chip no injected finding carries, which is the population a case about that difference
	 * needs.
	 */
	public static List<SafetyWarning> chipsOverAnswer(String answer, String question,
			Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return chipsOverAnswerFromDataset(ddinterServiceWithGroups(), answer, question, activeDrugs,
				activeAtcCodes, orders);
	}

	/**
	 * The service over the knowledge base the module SHIPS ({@link #shippedEntries()}) with the shipped
	 * cross-reactivity groups — for a case outside this package whose premise is a substance the pinned
	 * excerpt does not carry (issue #514: Rifampicin, whose label the shipped data spells
	 * {@code Rifampicin (rifampin)}). Built once per case and handed to both overloads below, so the
	 * chart and the chips are one arrangement over one dataset.
	 */
	public static DrugReferenceService shippedServiceWithGroups() {
		return serviceWithGroups(shippedEntries());
	}

	/**
	 * {@link #injectedFindingsOver(PatientChart, String, Set, Set, List)} over {@code service} rather
	 * than the excerpt. Named apart from those overloads, as {@link #chipsOverAnswerFromDataset} is, because
	 * {@code SlicedReferenceRowProvenanceTest}'s fixture reach resolves a call by NAME: a caller over the
	 * shipped dataset that turns the derived tier on would otherwise be read as loading the excerpt.
	 *
	 * @throws IllegalStateException when the arrangement injects no finding
	 */
	public static PatientChart injectedFindingsOverDataset(DrugReferenceService service, PatientChart base,
			String question, Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return injectedOrThrow(service, base, ctx(60, null, activeDrugs, activeAtcCodes, null, null, orders),
				question, "drugs " + activeDrugs);
	}

	/**
	 * {@link #injectedFindingsOverWithRecordedAllergies(PatientChart, String, Set, Set, Set)} over
	 * {@code service} rather than the excerpt — for a case whose premise is a finding the SHIPPED
	 * knowledge base raises for a patient with recorded allergies (issue #560: her prednisone order
	 * against her dexamethasone allergy, a cross-reactivity finding that carries no rating).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding
	 */
	public static PatientChart injectedFindingsOverWithRecordedAllergies(DrugReferenceService service,
			PatientChart base, String question, Set<String> activeDrugs, Set<String> activeAtcCodes,
			Set<String> allergies) {
		return injectedOrThrow(service, base,
				ctx(60, null, activeDrugs, activeAtcCodes, allergies, null, null), question,
				"drugs " + activeDrugs + " and allergies " + allergies);
	}

	/**
	 * The chart the real injector produces over {@code service} for a patient on one structured active
	 * order per display ({@link #rawContextNaming}'s orders) who also has recorded {@code allergies} —
	 * for a case needing an arm that reads the orders' structure (the condition-mediated tier) and an
	 * allergy finding in one chart (issue #560).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding
	 */
	public static PatientChart injectedFindingsOverOrdersWithRecordedAllergies(DrugReferenceService service,
			PatientChart base, String question, Set<String> allergies, String... orderDisplays) {
		PatientClinicalContext naming = rawContextNaming(60, null, orderDisplays);
		return injectedOrThrow(service, base, ctx(60, null, naming.getActiveDrugNames(), null, allergies, null,
				naming.getActiveDrugOrders()), question, "orders " + naming.getActiveDrugNames() + " and allergies "
				+ allergies);
	}

	/**
	 * {@link #chipsOverAnswer(String, String, Set, Set, List)} over {@code service} rather than the
	 * excerpt — the chips for the patient
	 * {@link #injectedFindingsOverDataset} injects findings for.
	 */
	public static List<SafetyWarning> chipsOverAnswerFromDataset(DrugReferenceService service, String answer,
			String question, Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return DrugSafetyTestSeams.validate(validator(service), answer, question,
				ctx(60, null, activeDrugs, activeAtcCodes, null, null, orders));
	}

	/** The one body the three public forms share, so the throw-on-empty contract each of them
	 *  documents cannot come apart from the injection it is a contract about. */
	private static PatientChart injectedFindingsOver(PatientChart base, String question,
			Set<String> activeDrugs, Set<String> activeAtcCodes, Set<String> allergies,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return injectedOrThrow(ddinterServiceWithGroups(), base,
				ctx(60, null, activeDrugs, activeAtcCodes, allergies, null, orders), question,
				"drugs " + activeDrugs + (allergies == null ? "" : " and allergies " + allergies));
	}

	/** The real injector with the real validator behind it over {@code service}, putting {@code base}
	 *  through {@code injectRecords} — and the throw-on-empty contract the public forms built on it
	 *  document, kept here so a caller cannot silently assert nothing. */
	private static PatientChart injectedOrThrow(DrugReferenceService service, PatientChart base,
			PatientClinicalContext context, String question, String arrangement) {
		PatientChart chart = injectorWithSafety(service).injectRecords(base, context, question);
		if (injectedFindings(chart).isEmpty()) {
			throw new IllegalStateException("no safety finding was injected for " + arrangement
					+ " and question: " + question);
		}
		return chart;
	}

	/**
	 * The injected {@code safety_finding} record at citation {@code index} in {@code chart} — for a
	 * case composing an answer that cites it and must name what it covers (issue #516).
	 *
	 * @throws IllegalStateException when no injected finding carries that index
	 */
	public static RecordMapping findingAt(PatientChart chart, int index) {
		for (RecordMapping mapping : injectedFindings(chart)) {
			if (mapping.getIndex() == index) {
				return mapping;
			}
		}
		throw new IllegalStateException("no injected finding at [" + index + "]: " + chart.getText());
	}

	/**
	 * The first injected {@code safety_finding} in a chart a caller already holds — {@link
	 * #injectedFindings}' single-record form, public for the same cross-package reason
	 * {@link #injectedSafetyFindingChart} is: a test that serves a chart and cites a record out of
	 * it needs the record to BE an element of that chart, not an equal one from a second run.
	 */
	public static RecordMapping safetyFindingIn(PatientChart chart) {
		return injectedFindings(chart).stream().findFirst().orElseThrow(() -> new IllegalStateException(
				"no safety-finding record in the chart: " + chart.getText()));
	}

	/**
	 * Every injected {@code safety_finding} mapping in {@code chart}, in injection order — the
	 * finding-shaped counterpart of {@link #injectedReference}, and the matcher this tree is MEANT to
	 * share, so the filter cannot drift between the test files that CALL it. Returns the list rather
	 * than the first, because that count is the assertion in every caller but
	 * {@link #injectedSafetyFinding}, which layers its own throw-on-empty contract on top.
	 *
	 * <p><b>NOT yet the only matcher for this resource type, so the drift hazard it names is live
	 * here as it is for {@code injectedActiveOrders}</b> — {@code DrugReferenceInjectorTest},
	 * {@code DrugSafetyInteractionScreeningTest}, {@code DrugSafetyQuestionPairInteractionTest},
	 * {@code ActiveOrderReconciliationTest}, {@code FindingChartRecordProvenanceContextTest} and
	 * {@code ReferenceProseFidelityTest} each still spell the type test themselves, and pointing them
	 * at this would close it. <b>Scoping the promise to the callers is the second narrowing this
	 * sentence has taken, and the first one was still false:</b> it read "the test files that assert
	 * HOW MANY records a chip yields", and one of the files above counts findings through its own
	 * copy of the filter, which is that very assertion class. Said here rather than assumed, because
	 * {@code ArchitectureGuardTest.theFindingPopulationIsSelectedInOneMethod} scopes itself to
	 * {@code api/src/main} and pointed at this method for the tree instead: what that rule protects
	 * is the PRODUCTION coupling between the prompt and {@code findingCitations}, which no test-tree
	 * copy can move, and this hazard is the different one.
	 *
	 * <p>Public for the cross-package reason {@link #safetyFindingIn} is: a test in another package
	 * whose assertion is about WHICH of several findings an answer sentence cited needs them all
	 * rather than the first. Widened rather than aliased — two public names for one matcher is the
	 * drift this file exists to prevent.
	 */
	public static List<RecordMapping> injectedFindings(PatientChart chart) {
		return chart.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(m.getResourceType()))
				.collect(Collectors.toList());
	}

	/**
	 * Every injected {@code drug_class_note} mapping in {@code chart}, in injection order — the
	 * class-note counterpart of {@link #injectedReferences} and {@link #injectedFindings}, and here
	 * for the reason those two are: one matcher per injected type, so the filter cannot drift between
	 * the test files that use it. Two files did grow their own copy of this one before it moved here.
	 */
	public static List<RecordMapping> injectedClassNotes(PatientChart chart) {
		return chart.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.RESOURCE_TYPE_DRUG_CLASS_NOTE
						.equals(m.getResourceType()))
				.collect(Collectors.toList());
	}

	/**
	 * Every injected RECITABLE record in {@code chart}, in injection order — the union
	 * {@link #injectedReferences} and {@link #injectedFindings} each see only half of, and the one a
	 * case asserting that the corpus {@code DrugSafetyValidator} attributes an uncited answer mention
	 * to has NOTHING in it must use. Either type-shaped filter alone reads as that claim and is not
	 * it: a screening question injects no {@code drug_reference} record at all, so
	 * {@link #injectedReferences} is empty there whatever findings the pre-answer pass rendered.
	 *
	 * <p>Selected by the production classifier ({@code ChartSearchAiUtils.referenceGroup} against
	 * {@code REFERENCE_GROUP_REFERENCE}) rather than by naming the two types, which is the same
	 * question {@code DrugSafetyValidator.isRecitableReferenceMaterial} asks and is why a reference
	 * type added later is carried here without this method changing.
	 */
	static List<RecordMapping> injectedReferenceGroupRecords(PatientChart chart) {
		return chart.getMappings().stream()
				.filter(m -> ChartSearchAiConstants.REFERENCE_GROUP_REFERENCE.equals(
						ChartSearchAiUtils.referenceGroup(m.getResourceType())))
				.collect(Collectors.toList());
	}

	/**
	 * The one injected {@code drug_class_note} in {@code chart}, failing where there is not exactly
	 * one — the single-record form of {@link #injectedClassNotes}. Exactly one and not "the first",
	 * because a second note would mean one question reported two classes, which is the thing
	 * {@code DrugClassTerms.namedIn}'s longest-match rule exists to prevent.
	 */
	public static RecordMapping classNoteIn(PatientChart chart) {
		List<RecordMapping> notes = injectedClassNotes(chart);
		if (notes.size() != 1) {
			throw new IllegalStateException("expected exactly one drug-class note, found " + notes.size()
					+ " in the chart: " + chart.getText());
		}
		return notes.get(0);
	}

	/**
	 * The rendered TEXT of {@link #injectedFindings} — the finding-shaped counterpart of
	 * {@link #referenceTexts}. What a finding's text consists of is decided in one place
	 * ({@code DrugReferenceInjector.renderFinding} appends the clauses; read that method rather than
	 * an enumeration here, which has gone stale once), so this is the shared spelling for the files
	 * that take it. It is not
	 * yet the only one: {@code UncorroboratedFindingProvenanceTest} writes the same loop out at ten
	 * sites, untouched here, and retiring those is a change of its own.
	 */
	public static List<String> findingTexts(PatientChart chart) {
		List<String> texts = new ArrayList<String>();
		for (RecordMapping mapping : injectedFindings(chart)) {
			texts.add(mapping.getText());
		}
		return texts;
	}

	/**
	 * The chart-order bridge clause of one rendered finding, without its lead — or null where the
	 * finding carries none (issues #349, #347).
	 *
	 * <p>Shared rather than declared per file, for the reason {@link #findingTexts} gives about
	 * itself: WHERE the clause sits inside a finding is {@code DrugReferenceInjector.renderFinding}'s
	 * decision, so two extractors would have to be moved together, and the one left behind would go
	 * on asserting against a slice that is no longer the clause. Read off the production constants at
	 * both ends, so this cannot pass against a clause no record carries.
	 *
	 * <p><b>The far end is whichever strength clause the finding actually states, not one of them.</b>
	 * Issue #348 gave the two order-driven arms a counterpart pair
	 * ({@code STRENGTH_CHANGE_CURRENT_MEDICATION} and {@code STRENGTH_CAUTION_CURRENT_MEDICATION}), so
	 * delimiting on {@code STRENGTH_WITHHOLD} alone returns the clause PLUS a call on every screening
	 * arrangement — a bridge compared against a bridge plus a clause, whose diff reads as a bridge
	 * defect. All of them are searched (issue #472 added the ended-order pair) and the earliest wins; a finding stating none still yields its
	 * whole tail, which is the pre-existing behaviour and is why callers that care assert the call
	 * separately ({@code InteractionFindingChartOrderBridgeTest.callOf}).
	 */
	public static String bridgeOf(String finding) {
		String lead = DrugReferenceInjector.FINDING_CHART_ORDER_LEAD;
		int at = finding.indexOf(lead);
		if (at < 0) {
			return null;
		}
		int end = -1;
		for (String clause : Arrays.asList(DrugReferenceInjector.STRENGTH_WITHHOLD,
			DrugReferenceInjector.STRENGTH_CAUTION,
			DrugReferenceInjector.STRENGTH_CHANGE_CURRENT_MEDICATION,
			DrugReferenceInjector.STRENGTH_CAUTION_CURRENT_MEDICATION,
			DrugReferenceInjector.STRENGTH_WITHHOLD_ENDED_ORDER,
			DrugReferenceInjector.STRENGTH_CAUTION_ENDED_ORDER)) {
			int found = finding.indexOf(clause, at);
			if (found >= 0 && (end < 0 || found < end)) {
				end = found;
			}
		}
		return finding.substring(at + lead.length(), end < 0 ? finding.length() : end);
	}

	/** The real WHO ATC sample fixture (parsed by the real {@link AtcDrugReferenceSource#parse}). */
	public static final String ATC_SAMPLE = "atc/atc-sample.tsv";

	/**
	 * The logger names everything the drug-reference load and its injection log under, for the tests
	 * that assert the LEVEL an outcome is reported at (issue #149): the drug-safety module's reference
	 * package, where the load moved, and this one, where the injector stayed (ADR Decision 800) —
	 * together the one package this named before the move, so a capture over both reaches what that
	 * one did. Owned here for the same reason {@link #ATC_SAMPLE} is, and with a sharper consequence:
	 * renaming the package leaves a stale string literal that no refactor touches, the capture then
	 * receives nothing, and every "no WARN was logged" assertion passes VACUOUSLY. The move did that to
	 * the literal this replaced, which is why each name is now derived from a class in its package. The
	 * disclosure negatives of issue #439 do not read it: {@code PairChipCapContextTest}'s screening
	 * case and {@code ActiveOrderReconciliationTest}'s reconciliation case capture the module ROOTS
	 * through {@code LogCapture.MODULE_LOGGERS} since issue #443, a name leaking from any logger on the
	 * pass being the same disclosure.
	 */
	public static final List<String> REFERENCE_LOGGERS = Collections.unmodifiableList(Arrays.asList(
			DrugReferenceService.class.getPackage().getName(), DrugReferenceInjector.class.getPackage().getName()));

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
	 * <p>Owned here for the same reason {@link #REFERENCE_LOGGERS} is, and for the consequence issue #153
	 * names: it was copy-pasted into ten test files (six when the issue was filed), and which arm it
	 * reaches is decided by
	 * {@link org.openmrs.module.drugsafety.reference.QueryScopeRouter#isInteractionScreening}, so an
	 * edit to ONE copy could move that file onto a different arm while the rest kept passing.
	 *
	 * <p>How big that risk actually was, measured on {@code ae09928} rather than asserted. Nine of the
	 * ten copies were reworded one file at a time to "any medication conflicts with her current
	 * medications?" — a paraphrase the classifier deliberately does not match, since "conflict" carries
	 * an everyday non-drug sense — and that file's suite re-run. <b>Eight of the nine went red;
	 * {@code DuplicateInteractionChipTest} stayed GREEN</b>, because its assertion is satisfied by a chip
	 * the drug-in-play arm also raises. ({@code ActiveOrderAtcContextTest}, the tenth, was not measured —
	 * it is context-sensitive and slow.) So the divergence the issue names is real but narrow, and what
	 * removes it is not an assertion: it is that there is no longer a per-file copy to edit. The
	 * screening-classification case in {@code DrugSafetyInteractionScreeningTest} covers the remaining
	 * direction — a change to the classifier itself, which moves all ten at once — and makes that failure
	 * name its cause in one place rather than arriving as eight files' worth of chip-count mismatches.
	 *
	 * <p>The pronoun is NOT load-bearing and one string therefore serves every patient's test: the
	 * classifier reads an {@code interact*} cue and its own MEDICATIONS classification, neither of
	 * which is gendered. Two constants differing only in pronoun would re-create exactly the
	 * divergence this one removes.
	 *
	 * <p>Deliberately NOT the only screening phrasing under test. {@code DrugSafetyInteractionScreening
	 * Test} also drives "Do any of her meds interact?" and {@code DrugSafetyDiacriticOrderNameTest}
	 * "Are there any interactions between her medications?" — those are separate phrasings covering the
	 * classifier's breadth, not copies of this one, and collapsing them into this constant would delete
	 * that coverage.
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
	 *
	 * @param sink the pair-extent accumulator production supplies per call — a caller that does not
	 *        read it passes a fresh one
	 */
	public static List<SafetyWarning> sharedMechanismInteractionChips(PairChipExtent.Sink sink)
			throws IOException {
		List<SafetyWarning> warnings = validator(serviceWith(ddiFixtureEntries(DDI_SHARED_MECHANISM_PARTNERS)))
				.validate("", SHARED_MECHANISM_QUESTION, sharedMechanismContext(), null, null, sink);
		List<SafetyWarning> interactions = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(warning.getType())) {
				interactions.add(warning);
			}
		}
		return interactions;
	}

	/**
	 * {@code base} with the safety findings the REAL injector writes for the arrangement
	 * {@link #sharedMechanismInteractionChips} raises its chips over — the same fixture, the same
	 * patient and the same question, so the records a case cites and the chips it is handed are one
	 * arrangement rather than two that happen to agree (issue #516).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding, so a caller cannot
	 *         silently assert nothing
	 */
	public static PatientChart sharedMechanismFindingsOver(PatientChart base) throws IOException {
		return injectedOrThrow(serviceWith(ddiFixtureEntries(DDI_SHARED_MECHANISM_PARTNERS)), base,
				sharedMechanismContext(), SHARED_MECHANISM_QUESTION, "the shared-mechanism arrangement");
	}

	/** The patient both shared-mechanism accessors are about: three active orders, two of which the
	 *  fixture files under one mechanism. One construction, so the two cannot describe different
	 *  patients. */
	private static PatientClinicalContext sharedMechanismContext() {
		return ctx(60, null,
				set("Prednisone 5mg", "Methylprednisolone 4mg", "Heparin 5000 units"), null, null, null);
	}

	/** The chips of {@code warnings} whose {@link SafetyWarning#getType()} is {@code type}, in order. */
	static List<SafetyWarning> ofType(List<SafetyWarning> warnings, String type) {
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
		return DrugSafetyTestSeams.patientClinicalContext(age, weightKg, Collections.<String> emptySet(),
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
		return DrugSafetyTestSeams.patientClinicalContext(60, null, drugs, Collections.<String> emptySet(),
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
		return DrugSafetyTestSeams.patientClinicalContext(60, null, drugs, Collections.<String> emptySet(),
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
		return DrugSafetyTestSeams.patientClinicalContext(60, null, Collections.<String> emptySet(),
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
	 * The opening words of the two sentences a record adds when a substance is filed as several rows —
	 * the row-attribution clause (issue #237) and the other-rows dosing section (issue #259).
	 *
	 * <p>Defined ONCE for every file that asserts on them, positive expectations and silence guards
	 * alike, because a copy per file is how the two come apart: a wording change reddens the file holding
	 * the positive expectation while an {@code assertFalse} in the next file goes on passing against a
	 * string production no longer emits. That is not hypothetical — {@code
	 * ReferenceRecordRowAttributionTest.ATTRIBUTION_LEAD}'s own note records seven such guards having
	 * shipped green, and its constant fixed that within one file while leaving a second copy free to
	 * appear. It did.
	 */
	public static final String ROW_ATTRIBUTION_LEAD = "Published by this dataset for";

	/** @see #ROW_ATTRIBUTION_LEAD */
	public static final String OTHER_ROW_DOSING_LEAD = "Also published for other rows of this substance: ";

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
	 * The chips the real validator raises for {@code question} over a chart whose active orders carry
	 * {@code displays}, one order per display, each with its own uuid — so a display listed twice is two
	 * prescriptions under one name. Public for a case outside this package that needs a sentence the
	 * validator really writes, rather than a copy of it (issue #477's finding, read by
	 * {@code ActiveOrderCitationFidelityTest}).
	 */
	public static List<SafetyWarning> chipsOverOrders(String fixture, String question, String... displays)
			throws IOException {
		return DrugSafetyTestSeams.validate(validator(ddiFixtureService(fixture)), "", question, contextOverOrders(displays));
	}

	/**
	 * {@code base} with the safety findings the REAL injector writes over the arrangement
	 * {@link #chipsOverOrders} raises its chips over — the same fixture, question and orders — for a
	 * case outside this package whose answer must CITE one of those findings (issue #516).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding
	 */
	public static PatientChart findingsOverOrders(PatientChart base, String fixture, String question,
			String... displays) throws IOException {
		return injectedOrThrow(ddiFixtureService(fixture), base, contextOverOrders(displays), question,
				"orders " + Arrays.asList(displays));
	}

	/** The patient {@link #chipsOverOrders} and {@link #findingsOverOrders} share: one order per
	 *  display, each with its own uuid. One construction, so the chips and the records cannot describe
	 *  different patients. */
	private static PatientClinicalContext contextOverOrders(String... displays) {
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
		DrugSafetyTestSeams.setSource(service, new JsonDrugReferenceSource());
		return service;
	}

	/**
	 * The chart the REAL injector produces when {@code base} is put through {@code injectRecords} over
	 * the bundled CURATED dataset ({@link #curatedService()}), with the real validator behind it, for a
	 * patient whose recorded allergies are {@code allergies} (issue #246).
	 *
	 * <p>Public, and not throwing on an empty finding list, because one arrangement it serves is a chart
	 * that records no clause of the drug's contraindication list: the injected {@code drug_reference}
	 * record states that reading and there is no finding at all. The caller asserts which sections the
	 * record carries, and whether a finding was injected, rather than this method assuming either.
	 */
	public static PatientChart curatedReferenceOver(PatientChart base, String question, Set<String> allergies) {
		return injectorWithSafety(curatedService()).injectRecords(base,
				ctx(60, null, null, null, allergies, null), question);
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
		DrugSafetyTestSeams.setEntries(service, entries);
		DrugSafetyTestSeams.setCrossReactivityGroups(service, bundledGroups());
		return service;
	}

	/** A service pinned to the given entries (groups pinned empty by the {@code setEntries} seam). */
	public static DrugReferenceService serviceWith(List<DrugReference> entries) {
		DrugReferenceService svc = new DrugReferenceService();
		DrugSafetyTestSeams.setEntries(svc, entries);
		return svc;
	}

	/** A service over a curated fixture's entries, for a caller outside this package — the same
	 *  {@link #serviceWith} over {@link #fixtureEntries} this package's own cases compose. */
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
			DrugSafetyTestSeams.setEntries(svc, DrugSafetyTestSeams.parseAtc(in));
		}
		if (withGroups) {
			DrugSafetyTestSeams.setCrossReactivityGroups(svc, bundledGroups());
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
			return DrugSafetyTestSeams.parseJson(in);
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
			return DrugSafetyTestSeams.parseDdi(in);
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

	/**
	 * The {@code Interactions:} section of a rendered record, lowercased — everything from the header
	 * to the end of the text, which is where the section sits.
	 *
	 * <p>Here rather than in each file for the reason {@link #classChipDetails} records, and this one
	 * had already been copied verbatim between two classes with a third copy drifting: the third had
	 * dropped the precondition below, so a rename of the header would have failed it with a bare
	 * {@code StringIndexOutOfBoundsException} instead of saying what was missing.
	 */
	static String interactionsSectionOf(RecordMapping record) {
		String text = record.getText();
		int start = text.indexOf("Interactions:");
		assertTrue(start >= 0, "precondition: the record must render an Interactions section: " + text);
		return text.substring(start).toLowerCase(Locale.ROOT);
	}

	/** {@link DrugReferenceInjector#DATASET_TAIL_LEAD} as {@link #interactionsSectionOf} returns it —
	 *  lowercased, because that helper lowercases (issue #564). The literal words are pinned once, by
	 *  {@code DatasetTailSectionTest.theLeadIsTheWordsAModelReads}. */
	static final String DATASET_TAIL_LEAD_IN_SECTION =
			DrugReferenceInjector.DATASET_TAIL_LEAD.toLowerCase(Locale.ROOT);

	/** A note's head: the partner name before its opening parenthesis, at the list's start or after
	 *  {@code "; "} — see {@link #noteHeads}. */
	private static final Pattern NOTE_HEAD = Pattern.compile("(?:^|; )([^;()]+) \\(");

	/**
	 * @return the partner name heading each note of {@code list}, in order — {@link #noteAt}'s rule
	 *         asked of every note at once, for a case that must say which partners a list names and
	 *         nothing else (issue #564). Anchored at the list's start or a {@code "; "}, and never a
	 *         split on {@code "; "}: the source's own no-mechanism sentence carries one inside its
	 *         parentheses, which is why {@link #sectionItems} cannot answer this.
	 */
	static List<String> noteHeads(String list) {
		List<String> heads = new ArrayList<String>();
		Matcher head = NOTE_HEAD.matcher(list);
		while (head.find()) {
			heads.add(head.group(1));
		}
		return heads;
	}

	/**
	 * @return where the note HEADED BY {@code partner} begins in {@code section}, or -1. Headed by,
	 *         not merely mentioned: a mechanism paragraph legitimately names the drugs it is about
	 *         ("…exposure to sirolimus, which is primarily metabolized…"), so a bare name search would
	 *         make an absence assertion unfailable. One spelling of that rule, shared with
	 *         {@link #notesHeadedBy}, which counts what this one locates.
	 */
	static int noteAt(String section, String partner) {
		return section.indexOf(partner + " (");
	}

	/** How many notes in {@code section} are headed by {@code partner} — see {@link #noteAt}. */
	static int notesHeadedBy(String section, String partner) {
		String needle = partner + " (";
		int count = 0;
		for (int at = section.indexOf(needle); at >= 0; at = section.indexOf(needle, at + 1)) {
			count++;
		}
		return count;
	}

	/**
	 * The injected {@code drug_reference} MAPPING whose rendering names {@code name} — the mapping-shaped
	 * sibling of {@link #referenceTextNaming}, selecting by the same rule so a case that needs the
	 * mapping's citation metadata cannot select a record the text-shaped accessor would reject. Both
	 * terminators, for the reason {@link #namesDrug} gives: a bare {@code startsWith(name)} also accepts
	 * a route-qualified sibling, and over the shipped knowledge base it accepts an entry whose name is
	 * another's plus a word ({@code Iron} / {@code Iron Dextran}).
	 */
	static RecordMapping referenceMappingNaming(PatientChart chart, String name) {
		for (RecordMapping mapping : injectedReferences(chart)) {
			if (namesDrug(Collections.singletonList(mapping.getText()), name)) {
				return mapping;
			}
		}
		throw new IllegalStateException("no drug-reference record names " + name + ": "
				+ referenceTexts(chart));
	}

	/**
	 * @return the injected drug-reference record rendered for the entry NAMED {@code name}, or null when
	 *         no record names it — the text-returning form of {@link #namesDrug}, sharing its terminator
	 *         rule rather than restating it. A selector written as a bare {@code startsWith(name)} also
	 *         accepts a route-qualified SIBLING, which is the whole reason that rule lives in one place.
	 *         {@link #referenceMappingNaming} is the MAPPING-returning sibling, and throws where this
	 *         one answers null.
	 */
	public static String referenceTextNaming(PatientChart chart, String name) {
		for (String text : referenceTexts(chart)) {
			if (namesDrug(Collections.singletonList(text), name)) {
				return text;
			}
		}
		return null;
	}

	/**
	 * @return the {@code detail} sentences of the INTERACTION chips alone — which over a rule-less
	 *         dataset is the class arm's output, so a count of them is a count of co-medications that
	 *         arm decided about. The finding that two of her orders share a substance
	 *         ({@link #ordersSharingASubstance}, issue #477) is left out: it is raised beside the class arm
	 *         on a question that resolves a drug (ADR Decision 116) and decides nothing about a
	 *         co-medication. Nor, for the same reason, is the finding that a drug the question proposes is
	 *         already in her orders ({@link SafetyWarning#statesAProposedDrugIsAlreadyOrdered()}, issue
	 *         #548), which {@code ProposedDrugAlreadyInHerOrdersTest} pins.
	 *
	 *         <p>Here rather than in each file for the reason {@link #row} records: it was copied
	 *         verbatim between two of them, javadoc included, and a shared filter cannot drift into two
	 *         answers about which chips a case is counting.
	 */
	public static List<String> classChipDetails(List<SafetyWarning> warnings) {
		List<String> out = new ArrayList<String>();
		for (SafetyWarning warning : warnings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(warning.getType())
					&& !SafetyWarningReadings.statesOrdersSharingASubstance(warning)
					&& !SafetyWarningReadings.statesAProposedDrugIsAlreadyOrdered(warning)) {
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
			if (SafetyWarningReadings.statesOrdersSharingASubstance(warning)) {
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
	 * factory sets and never by its sentence; {@code ProposedDrugAlreadyInHerOrdersTest} pins the finding.
	 */
	public static List<SafetyWarning> besideTheProposedDrugAlreadyOrdered(List<SafetyWarning> warnings) {
		List<SafetyWarning> out = new ArrayList<SafetyWarning>();
		for (SafetyWarning warning : warnings) {
			if (!SafetyWarningReadings.statesAProposedDrugIsAlreadyOrdered(warning)) {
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
	static DrugOrder standardDatasetDrugOrder() {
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
	static String querystoreRenderedText(DrugOrder order) {
		QueryDocument doc = new DrugOrderRecordSerializer().serialize(order);
		return doc.getText() == null ? "" : doc.getText();
	}

	/**
	 * A {@code drug_order} chart record for an order of {@code drugName}: the standard dataset's drug
	 * order ({@link #standardDatasetDrugOrder}) renamed in memory and never saved, carrying the text
	 * querystore's real serializer renders for it ({@link #querystoreRenderedText}) and the in-force
	 * stamp and stop date the chart builder would write — {@code FALSE} for an order no longer in
	 * force, {@code TRUE} for one in force, {@code null} where the module could not say (issue #472).
	 * Public so a case in another package drives the same record as the reference suite does.
	 */
	public static RecordMapping drugOrderRecord(int index, String drugName, Boolean orderActive,
			java.util.Date stopDate) {
		DrugOrder order = standardDatasetDrugOrder();
		order.getDrug().setName(drugName);
		String text = querystoreRenderedText(order);
		assertTrue(text.toLowerCase(Locale.ROOT).contains(drugName.toLowerCase(Locale.ROOT)),
				"precondition: querystore's rendered text for the order names its drug, or no case "
						+ "using this record is about a record that names it: " + text);
		return new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_DRUG_ORDER,
				order.getUuid() + "-" + index, null, text, null, 0, orderActive, stopDate, null, null, null,
				null, null, null, null, null, null, null, null);
	}

	/**
	 * Saves a recorded allergy to {@code allergen} as FREE TEXT, and returns the saved
	 * {@code Allergy}'s uuid — which is what a querystore {@code allergy} chart record carries as its
	 * resource uuid (see {@link #allergyRecord}).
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
	 * {@link #conditionRecord}).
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

	/** The injected ACTIVE-ORDER records of {@code chart}, for the files that use it. Shaped like
	 *  {@link #injectedFindings} deliberately, but NOT yet the only matcher for this resource type —
	 *  {@code ActiveOrderReconciliationTest}, {@code ActiveOrderReconciliationContextTest} and
	 *  {@code DrugSafetyDiacriticOrderNameTest} each still carry their own — so the drift hazard
	 *  {@code injectedFindings} names is live here, and pointing those at this would close it. */
	public static List<RecordMapping> injectedActiveOrders(PatientChart chart) {
		List<RecordMapping> found = new ArrayList<RecordMapping>();
		for (RecordMapping mapping : chart.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_ACTIVE_DRUG_ORDER.equals(mapping.getResourceType())) {
				found.add(mapping);
			}
		}
		return found;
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
	 *         this grammar resolves — {@code QuestionPairRuleScanPerPassTest} asserts the reference
	 *         ROW COUNT per step, {@code CoMedicationResolutionPerPassTest} the dataset sweeps a pass
	 *         spends — so a wording change that stopped {@code QueryScopeRouter} recognising it would
	 *         otherwise be fixed in one and surface in the other as an unexplained count mismatch
	 *         rather than as a grammar error.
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
		DrugSafetyTestSeams.setDrugReferenceService(validator, service);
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
			public DrugSafetyValidator.SafetyCheckResult validateWithStatus(String answer, String question, Patient patient,
					List<? extends CitableRecord> mappings, PairChipExtent.Sink pairExtentSink) {
				return new DrugSafetyValidator.SafetyCheckResult(DrugSafetyValidator.STATUS_CHECKED, chips);
			}
		};
		DrugSafetyTestSeams.setDrugReferenceService(validator, service);
		return validator;
	}

	public static DrugReferenceInjector injector(DrugReferenceService service) {
		DrugReferenceInjector injector = new DrugReferenceInjector();
		injector.setDrugReferenceService(service);
		return injector;
	}

	/** The real injector with the real validator behind it over ONE service — the arrangement
	 *  {@code preAnswerFindings} needs before a chip can become a citable safety-finding record, and the
	 *  one production wires by autowiring. Both halves must share the service: two services would PARSE
	 *  the dataset twice, so the injector and the validator would hold different DrugReference objects
	 *  for the same row and the safety arms' identity comparisons would miss. That is about two services,
	 *  NOT about a reload — there is none; see DrugReferenceService's class javadoc, which retires the
	 *  reload reading of this same sentence at nine other sites.
	 *
	 *  <p>Public, with {@link #curatedService}, for the cross-package reason {@link #injectedSafetyFindingChart}
	 *  is: {@code LlmInferenceServiceFindingProvenanceContextTest} drives the real {@code search} with
	 *  the real injector AND the real validator over ONE service, and a chart it built itself would
	 *  bypass exactly the seam it asserts about. */
	public static DrugReferenceInjector injectorWithSafety(DrugReferenceService service) {
		DrugReferenceInjector injector = injector(service);
		injector.setDrugSafetyValidator(validator(service));
		return injector;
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
			Arrays.asList(DrugSafetyTestSeams.namedByCodesOnly("order-nameless",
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

	/**
	 * The text between {@code lead} and that sentence's own full stop on a rendered reference record, or
	 * null when the record carries no such section — what a model reads, read where a model reads it.
	 *
	 * <p>Here rather than in a test file because it was written out verbatim in
	 * {@code InjectedContraindicationCorroborationTest} (over the production section-lead constants) and
	 * in {@code InjectedContraindicationPatientReadingTest} (over deliberate literals). The LEAD stays a
	 * parameter so both keep their own choice about that, which is the half that differs; only the
	 * locator is shared. Sound because no section lead nests inside another, which
	 * {@code InjectedContraindicationCorroborationTest.theThreeSectionLeadsAreTheWordsAModelReads}
	 * asserts of the three production constants and
	 * {@code InjectedContraindicationPatientReadingTest.sentenceAfter} re-asserts of its own two.
	 *
	 * <p>Public for {@code ReferenceRecordAttributionAnswerTest} in {@code api.impl} (issue #246), which
	 * would otherwise have written it out a third time.
	 */
	public static String sectionAfter(String record, String lead) {
		int start = record.indexOf(lead);
		if (start < 0) {
			return null;
		}
		int end = record.indexOf(".", start + lead.length());
		assertTrue(end > start, "an unterminated sentence, was: " + record);
		return record.substring(start + lead.length(), end);
	}

	/** The items one rendered SECTION lists, split on the {@code "; "} every section of a
	 *  {@code drug_reference} record separates its items with ({@code DrugReferenceInjector
	 *  .appendSection}). The precondition is part of the contract — a case about a section's CONTENTS
	 *  must fail loudly on a record that carries no such section, rather than silently comparing
	 *  against nothing.
	 *
	 *  <p>It is not the only reader of a rendered section here, and it should not become one. A case
	 *  that needs {@code sectionAfter}'s NULL must not be routed through this — whether the null is its
	 *  ANSWER (a clause carried only by the trailing rule list) or the thing it is asserting ABOUT, so
	 *  that a section which has silently disappeared reads as that rather than as a stale
	 *  precondition. */
	static List<String> sectionItems(String record, String lead) {
		String section = sectionAfter(record, lead);
		assertNotNull(section,
				"precondition: the record must carry the section " + lead + ", was: " + record);
		return new ArrayList<String>(Arrays.asList(section.split("; ")));
	}

	/**
	 * Asserts {@code answer} carries no closing line on what kinds of finding the check does not cover, in any of the words it
	 * had (ADR Decision 573) — {@code DrugReferenceInjector.isAScopeLine}, and the folded "Not checked: unrated …" of
	 * Decision 496.
	 */
	public static void assertNoScopeLine(String answer) {
		assertNotNull(answer, "the module answers");
		for (String line : answer.split("\n")) {
			assertFalse(DrugReferenceInjector.isAScopeLine(line), "no scope line (ADR Decision 573); was: " + answer);
		}
		assertFalse(answer.contains("Interactions the data does not rate"), "no scope line; was: " + answer);
		assertFalse(answer.contains("Not checked: unrated interactions"), "no scope line; was: " + answer);
	}

	/** A one-record chart to inject into; the injected reference must append as record [2]. */
	public static PatientChart oneRecordChart() {
		return chartOf(new RecordMapping(1, ChartSearchAiConstants.RESOURCE_TYPE_OBS,
				"obs-uuid-1", null, "BP 120/80"));
	}

	/**
	 * A chart the REAL injector produced over a named JSON fixture, for a case in ANOTHER package
	 * (issue #276).
	 *
	 * <p><b>Why it is public and why it is one method rather than four widenings.</b> The pieces it
	 * composes — {@link #fixtureEntries}, {@link #serviceWith}, {@link #contextNaming},
	 * {@link #injectorWithSafety}, {@link #oneRecordChart} — are package-private here because a
	 * caller assembling them itself can get the pairing wrong in ways nothing goes red for (see
	 * {@link #withEntriesAndGroups} for one). The three public {@code injectedFindingsOver} forms
	 * cannot serve this: they hardcode {@link #ddinterServiceWithGroups}, whose source publishes no age bands
	 * at all, so no dosing ceiling can reach a record built through them. Widening the five would
	 * hand every caller the assembly; widening this hands them the arrangement.
	 *
	 * <p>It is the same composition {@code ReferenceRecordSubstanceCeilingsTest} drives for the same
	 * fixture, so a case here and a case there read the same records.
	 *
	 * @param classpathResource the fixture, e.g. {@code chartsearchai-test/…-ceilings.json}
	 * @param age the patient's age in years, which selects the bands every dosing sentence states
	 * @param question the question, which is what puts substances in play
	 * @param orderDisplays the patient's active drug orders, by display name
	 */
	public static PatientChart injectedReferenceChartOver(String classpathResource, Integer age,
			String question, String... orderDisplays) throws IOException {
		DrugReferenceService service = serviceWith(fixtureEntries(classpathResource));
		return injectorWithSafety(service).injectRecords(oneRecordChart(),
				contextNaming(service, age, 70.0, orderDisplays), question);
	}

	/** A chart of {@code records}, rendered as the numbered "[N] text" lines
	 *  {@link org.openmrs.module.chartsearchai.serializer.PatientChartSerializer} produces — so a
	 *  test can place a real drug-order record in the chart, or leave it out. */
	public static PatientChart chartOf(RecordMapping... records) {
		StringBuilder text = new StringBuilder("Patient\n\n");
		for (RecordMapping record : records) {
			text.append("[").append(record.getIndex()).append("] ").append(record.getText()).append("\n");
		}
		return new PatientChart(text.toString(),
				Collections.unmodifiableList(new ArrayList<RecordMapping>(Arrays.asList(records))),
				Collections.<Integer> emptyList());
	}

	/** A querystore drug-order chart record: its resource type is querystore's {@code drug_order}
	 *  and its resourceUuid is the Order uuid (its {@code DrugOrderRecordSerializer} contract). Public for
	 *  {@link #allergyRecord}'s cross-package reason. */
	public static RecordMapping drugOrderRecord(int index, String orderUuid, String drugText) {
		return new RecordMapping(index, "drug_order", orderUuid, null, "Drug order: " + drugText);
	}

	/**
	 * A querystore allergy chart record: its resource type is querystore's {@code allergy} and its
	 * resourceUuid is the {@code Allergy} uuid.
	 *
	 * <p>That contract is querystore's, and ADR Decision 80 is where it is recorded with its
	 * provenance and its limits. It is stated rather than assumed because issue #305's whole join is
	 * that uuid: a helper that got it wrong would make every case here pass against a chart production
	 * never produces.
	 *
	 * <p>Public, with {@link #conditionRecord} and {@link #obsRecord}, for the cross-package reason
	 * {@link #injectorWithSafety} is: the inference tests build the chart the whole issue-#305 wire
	 * path is asserted over, and a hand-built mapping there is exactly the chart production never
	 * produces.
	 */
	public static RecordMapping allergyRecord(int index, String allergyUuid, String text) {
		return new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_ALLERGY, allergyUuid, null,
				text);
	}

	/**
	 * A querystore condition chart record: its resource type is querystore's {@code condition} and its
	 * resourceUuid is the {@code Condition} uuid — {@code ConditionRecordSerializer}'s contract, read
	 * the same way {@link #allergyRecord} records.
	 */
	public static RecordMapping conditionRecord(int index, String conditionUuid, String text) {
		return new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_CONDITION, conditionUuid,
				null, text);
	}

	/** An obs chart record, for filling a chart with records that are not drug orders. */
	public static RecordMapping obsRecord(int index, String text) {
		return new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_OBS, "obs-uuid-" + index,
				null, text);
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
	 *         {@code PerRequestSubstanceSubjectTest.theQuestionPairArmNamesTheSubstanceAlikeAcrossBothPasses},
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
	 * {@code chart} as the injector builds it with {@code chartsearchai.drugSafety.answerFromFindings} off: the
	 * module composes no answer of its own ({@code PatientChart.getModuleAnswer()} {@code null}), so the MODEL
	 * answers. For a plain JUnit case, which reads every global property at its default and cannot switch the
	 * property off as a context case does; the cases judging checks over a model's answer to a question the module
	 * now answers itself (ADR Decision 140) need it.
	 */
	public static PatientChart withTheModelAnswering(PatientChart chart) {
		chart.markModuleAnswer(null);
		return chart;
	}
}
