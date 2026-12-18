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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.DDI_SHARED_MECHANISM_PARTNERS;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.SHARED_MECHANISM_QUESTION;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.activeOrder;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.codesOnlyOrder;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.contextNaming;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.contextOverOrders;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.ctx;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.curatedFixtureService;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.curatedService;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.ddiFixtureEntries;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.ddiFixtureService;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.ddinterService;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.ddinterServiceWithGroups;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.fixtureEntries;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.querystoreRenderedText;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.rawContextNaming;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.serviceWith;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.serviceWithGroups;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.set;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.sharedMechanismContext;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.shippedServiceWithGroups;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.standardDatasetDrugOrder;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.validator;
import static org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport.IBUPROFEN_ORDER;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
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

import org.openmrs.Patient;
import org.openmrs.DrugOrder;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.chartsearchai.api.ChartSearchService.ChartAnswer;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.JsonDrugReferenceSource;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContextBuilder;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * The test helpers for chartsearchai's use of the drug-safety side: the injector over a reference service, the charts
 * and chart records it is handed, the records it injects, read back, and an answer's chips. They build on the side's
 * fixtures in {@link DrugReferenceTestSupport} and are shared the same way, so the arrangement and matcher bodies
 * cannot drift between files. Everything here constructs REAL production objects and calls real production paths — no
 * mocks, no pipeline reimplementation. The two classes hold their helpers by what each builds or reads (ADR Decision
 * 841).
 */
public final class DrugReferenceChartTestSupport {

	private DrugReferenceChartTestSupport() {
	}

	/**
	 * The chip {@code answer} carries {@code warning} as — the one of its {@code getAnswerChips()} whose warning IS
	 * {@code warning} — for what the answer set on it: whether it states it, and its finding's record number (ADR
	 * Decision 839). Fails where the answer carries the warning on no chip, or on two.
	 */
	public static AnswerChip chipOf(ChartAnswer answer, SafetyWarning warning) {
		AnswerChip found = null;
		for (AnswerChip chip : answer.getAnswerChips()) {
			if (chip.getWarning() == warning) {
				assertTrue(found == null, "the answer carries this warning on two chips: " + warning);
				found = chip;
			}
		}
		assertNotNull(found, "the answer carries this warning on no chip: " + warning);
		return found;
	}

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
	static List<RecordMapping> injectedReferences(PatientChart chart) {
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
	static List<String> referenceTexts(PatientChart chart) {
		List<String> out = new ArrayList<String>();
		for (RecordMapping mapping : injectedReferences(chart)) {
			out.add(mapping.getText());
		}
		return out;
	}

	/**
	 * The real record mappings the REAL injector produces for {@code question} (bundled DDInter
	 * sample, real load → parse → injectRecords chain), for chartsearchai's tests that need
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
	 * {@link DrugReferenceTestSupport#codesOnlyOrder}, which makes the order with
	 * {@code PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly}, and the real render chain, so a
	 * test of chartsearchai's gets the arrangement production produces rather than an imitation of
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
		return injectedActiveOrderMapping(codesOnlyOrder(orderUuid, atcCodes.toArray(new String[0])));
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
	 * deliberately not {@link DrugReferenceTestSupport#shippedEntries()} — a case reading the rendered text is what
	 * that accessor's javadoc reserves a verbatim slice for, and {@code SlicedReferenceRowProvenanceTest}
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
	 *  one active order named by its display, asked {@code question} — for a test of chartsearchai's. */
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
	 * {@link #injectedFindingsOver(PatientChart, String, Set, Set, List)} over {@code service} rather
	 * than the excerpt. Named apart from those overloads, as
	 * {@link DrugReferenceTestSupport#chipsOverAnswerFromDataset} is, because
	 * {@code SlicedReferenceRowProvenanceTest}'s fixture reach resolves a call by NAME: a caller over the shipped
	 * dataset that turns the derived tier on would otherwise be read as loading the excerpt.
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
	 * {@link DrugReferenceTestSupport#chipsOverAnswer} asked {@code question} through chartsearchai's reader, for
	 * chartsearchai's cases over those chips (ADR Decision 845).
	 */
	public static List<SafetyWarning> chipsOverAnswer(String answer, String question, Set<String> activeDrugs,
			Set<String> activeAtcCodes, List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return DrugReferenceTestSupport.chipsOverAnswer(answer, reading(question), activeDrugs, activeAtcCodes, orders);
	}

	/**
	 * {@link DrugReferenceTestSupport#chipsOverAnswerFromDataset} asked {@code question} through chartsearchai's
	 * reader, for chartsearchai's cases over those chips (ADR Decision 845).
	 */
	public static List<SafetyWarning> chipsOverAnswerFromDataset(DrugReferenceService service, String answer,
			String question, Set<String> activeDrugs, Set<String> activeAtcCodes,
			List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return DrugReferenceTestSupport.chipsOverAnswerFromDataset(service, answer, reading(question), activeDrugs,
				activeAtcCodes, orders);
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
	 * order per display ({@link DrugReferenceTestSupport#rawContextNaming}'s orders) who also has recorded
	 * {@code allergies} — for a case needing an arm that reads the orders' structure (the condition-mediated tier) and
	 * an allergy finding in one chart (issue #560).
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
	 * {@code DrugSafetyInteractionScreeningChartTest}, {@code DrugSafetyQuestionPairInteractionChartTest},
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
	static List<RecordMapping> injectedClassNotes(PatientChart chart) {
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
	 * {@code REFERENCE_GROUP_REFERENCE}) rather than by naming the two types, the comparison
	 * {@code RecordMapping.isRecitableReferenceMaterial} answers the drug-safety check's question with,
	 * and why a reference type added later is carried here without this method changing.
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
	static RecordMapping classNoteIn(PatientChart chart) {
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
	 * yet the only one: {@code UncorroboratedFindingProvenanceChartTest} writes the same loop out at ten
	 * sites, untouched here, and retiring those is a change of its own.
	 */
	static List<String> findingTexts(PatientChart chart) {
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
	static String bridgeOf(String finding) {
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

	/**
	 * {@link DrugReferenceTestSupport#sharedMechanismInteractionChips} asked
	 * {@link DrugReferenceTestSupport#SHARED_MECHANISM_QUESTION} through chartsearchai's reader, for chartsearchai's
	 * cases over those chips (ADR Decision 845).
	 */
	public static List<SafetyWarning> sharedMechanismInteractionChips(PairChipExtent.Sink sink) throws IOException {
		return DrugReferenceTestSupport.sharedMechanismInteractionChips(reading(SHARED_MECHANISM_QUESTION), sink);
	}

	/**
	 * {@code base} with the safety findings the REAL injector writes for the arrangement
	 * {@link DrugReferenceTestSupport#sharedMechanismInteractionChips} raises its chips over — the same fixture, the
	 * same patient and the same question, so the records a case cites and the chips it is handed are one
	 * arrangement rather than two that happen to agree (issue #516).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding, so a caller cannot
	 *         silently assert nothing
	 */
	public static PatientChart sharedMechanismFindingsOver(PatientChart base) throws IOException {
		return injectedOrThrow(serviceWith(ddiFixtureEntries(DDI_SHARED_MECHANISM_PARTNERS)), base,
				sharedMechanismContext(), SHARED_MECHANISM_QUESTION, "the shared-mechanism arrangement");
	}

	/**
	 * {@link DrugReferenceTestSupport#chipsOverOrders} asked {@code question} through chartsearchai's reader, for
	 * chartsearchai's cases over those chips (ADR Decision 845).
	 */
	public static List<SafetyWarning> chipsOverOrders(String fixture, String question, String... displays)
			throws IOException {
		return DrugReferenceTestSupport.chipsOverOrders(fixture, reading(question), displays);
	}

	/**
	 * {@code base} with the safety findings the REAL injector writes over the arrangement
	 * {@link DrugReferenceTestSupport#chipsOverOrders} raises its chips over — the same fixture, question and orders —
	 * for a case of chartsearchai's whose answer must CITE one of those findings (issue #516).
	 *
	 * @throws IllegalStateException when the arrangement injects no finding
	 */
	public static PatientChart findingsOverOrders(PatientChart base, String fixture, String question,
			String... displays) throws IOException {
		return injectedOrThrow(ddiFixtureService(fixture), base, contextOverOrders(displays), question,
				"orders " + Arrays.asList(displays));
	}

	/**
	 * The chart the REAL injector produces when {@code base} is put through {@code injectRecords} over
	 * the bundled CURATED dataset ({@link DrugReferenceTestSupport#curatedService()}), with the real validator behind
	 * it, for a patient whose recorded allergies are {@code allergies} (issue #246).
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
	 * The {@code Interactions:} section of a rendered record, lowercased — everything from the header
	 * to the end of the text, which is where the section sits.
	 *
	 * <p>Here rather than in each file for the reason {@link DrugReferenceTestSupport#classChipDetails} records, and
	 * this one had already been copied verbatim between two classes with a third copy drifting: the third had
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
	 * The opening words of the two sentences a record adds when a substance is filed as several rows —
	 * the row-attribution clause (issue #237) and the other-rows dosing section (issue #259).
	 *
	 * <p>Defined ONCE for every file that asserts on them, positive expectations and silence guards
	 * alike, because a copy per file is how the two come apart: a wording change reddens the file holding
	 * the positive expectation while an {@code assertFalse} in the next file goes on passing against a
	 * string production no longer emits. That is not hypothetical — {@code
	 * ReferenceRecordRowAttributionChartTest.ATTRIBUTION_LEAD}'s own note records seven such guards having
	 * shipped green, and its constant fixed that within one file while leaving a second copy free to
	 * appear. It did.
	 */
	static final String ROW_ATTRIBUTION_LEAD = "Published by this dataset for";

	/** @see #ROW_ATTRIBUTION_LEAD */
	static final String OTHER_ROW_DOSING_LEAD = "Also published for other rows of this substance: ";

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
	static String referenceTextNaming(PatientChart chart, String name) {
		for (String text : referenceTexts(chart)) {
			if (namesDrug(Collections.singletonList(text), name)) {
				return text;
			}
		}
		return null;
	}

	/**
	 * A {@code drug_order} chart record for an order of {@code drugName}: the standard dataset's drug
	 * order ({@link DrugReferenceTestSupport#standardDatasetDrugOrder}) renamed in memory and never saved, carrying the
	 * text querystore's real serializer renders for it ({@link DrugReferenceTestSupport#querystoreRenderedText}) and
	 * the in-force stamp and stop date the chart builder would write — {@code FALSE} for an order no longer in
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

	public static final Date STOPPED = new Date(1767225600000L);

	/**
	 * A chart record for an order of {@code drugName}, carrying the text querystore's real serializer
	 * renders for such an order and the in-force stamp {@code orderActive} — {@code FALSE} for an order
	 * no longer in force, {@code TRUE} for one in force, {@code null} where the module could not say.
	 * The standard dataset's drug order, renamed in memory and never saved.
	 */
	public static RecordMapping orderRecord(int index, String drugName, Boolean orderActive) {
		return DrugReferenceChartTestSupport.drugOrderRecord(index, drugName, orderActive,
			Boolean.FALSE.equals(orderActive) ? STOPPED : null);
	}

	/** The injected ACTIVE-ORDER records of {@code chart}, for the files that use it. Shaped like
	 *  {@link #injectedFindings} deliberately, but NOT yet the only matcher for this resource type —
	 *  {@code ActiveOrderReconciliationTest}, {@code ActiveOrderReconciliationContextTest} and
	 *  {@code DrugSafetyDiacriticOrderNameChartTest} each still carry their own — so the drift hazard
	 *  {@code injectedFindings} names is live here, and pointing those at this would close it. */
	static List<RecordMapping> injectedActiveOrders(PatientChart chart) {
		List<RecordMapping> found = new ArrayList<RecordMapping>();
		for (RecordMapping mapping : chart.getMappings()) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_ACTIVE_DRUG_ORDER.equals(mapping.getResourceType())) {
				found.add(mapping);
			}
		}
		return found;
	}

	static DrugReferenceInjector injector(DrugReferenceService service) {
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
	 *  <p>Public, with {@link DrugReferenceTestSupport#curatedService}, for the cross-package reason
	 *  {@link #injectedSafetyFindingChart} is: {@code LlmInferenceServiceFindingProvenanceContextTest} drives the real
	 *  {@code search} with the real injector AND the real validator over ONE service, and a chart it built itself would
	 *  bypass exactly the seam it asserts about. */
	public static DrugReferenceInjector injectorWithSafety(DrugReferenceService service) {
		DrugReferenceInjector injector = injector(service);
		injector.setDrugSafetyValidator(validator(service));
		return injector;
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
	 * <p><b>Why it is public and why it is one method.</b> Three of the pieces it composes,
	 * {@link DrugReferenceTestSupport#fixtureEntries}, {@link DrugReferenceTestSupport#serviceWith} and
	 * {@link DrugReferenceTestSupport#contextNaming}, are package-private because a caller assembling them itself can
	 * get the pairing wrong in ways nothing goes red for (see {@link DrugReferenceTestSupport#withEntriesAndGroups} for
	 * one); the other two, {@link #injectorWithSafety} and {@link #oneRecordChart}, are public. The three public
	 * {@code injectedFindingsOver} forms cannot serve this: they hardcode
	 * {@link DrugReferenceTestSupport#ddinterServiceWithGroups}, whose source publishes no age bands at all, so no
	 * dosing ceiling can reach a record built through them. Widening the three would hand every caller the assembly;
	 * widening this hands them the arrangement.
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

	/**
	 * {@code record}'s index, uuid, text and in-force stamp on a record that is not a drug order, an obs. No chart
	 * this module assembles holds one stamped, since its chart builder stamps drug orders alone, so it stands for a
	 * record another caller's chart could hold (ADR Decision 834). Public for {@link #obsRecord}'s cross-package
	 * reason.
	 */
	public static RecordMapping filedAsObs(RecordMapping record) {
		return new RecordMapping(record.getIndex(), ChartSearchAiConstants.RESOURCE_TYPE_OBS, record.getResourceUuid(),
				null, record.getText(), null, 0, record.getOrderActive());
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

	/** The patient's real querystore {@code drug_order} chart record for her ibuprofen order — the record an
	 *  answer about her medications cites, and so the record echo scoping attributes the mention to. */
	public static final RecordMapping ORDER_RECORD =
			DrugReferenceChartTestSupport.drugOrderRecord(2, "order-uuid-1", IBUPROFEN_ORDER);

	/** A chart holding an obs and that drug-order record, as the serializer numbers them. */
	public static PatientChart chartWithTheOrderRecord() {
		return DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80"), ORDER_RECORD);
	}

	/** A chart record about something else entirely — the shape of the cancer question that prompted this. */
	public static final RecordMapping TUMOUR_RECORD = new RecordMapping(1,
			ChartSearchAiConstants.RESOURCE_TYPE_CONDITION, "condition-uuid-1", null,
			"Condition: Malignant tumor of base of tongue");

	/**
	 * The condition one of ibuprofen's curated rules fires on, as a chart record an answer can cite.
	 * Deliberately in TITLE CASE, as a clinician's chart writes it: {@code containsFolded} folds the
	 * haystack but does not lower-case it, so the normalisation {@link SubjectMatter} applies on the way
	 * in is load-bearing here. With all-lower-case prose, removing it changed no test — measured.
	 */
	public static final RecordMapping ULCER_RECORD = new RecordMapping(3,
			ChartSearchAiConstants.RESOURCE_TYPE_CONDITION, "condition-uuid-3", null,
			"Condition: Peptic Ulcer Disease");

	/**
	 * A charted allergy record naming a DIFFERENT substance from the order — aspirin against an
	 * ibuprofen order — so a case citing it exercises the finding side alone. The two are linked by
	 * the shipped curated NSAID group ({@code M01AE} + {@code N02BA}), which is cross-branch and so
	 * unreachable through ATC subgroups.
	 */
	public static final RecordMapping ASPIRIN_ALLERGY_RECORD = new RecordMapping(4,
			ChartSearchAiConstants.RESOURCE_TYPE_ALLERGY, "allergy-uuid-4", null,
			"Allergy: Aspirin. Reaction: rash");

	public static PatientChart chart(RecordMapping... records) {
		return DrugReferenceChartTestSupport.chartOf(records);
	}
}
