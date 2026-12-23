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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;

/**
 * Build-time guard that fails if someone reintroduces pipeline logic
 * duplication. Scans Java source files for known anti-patterns and
 * reports violations as test failures.
 *
 * <p>This test exists because the same category of bug — tests or
 * production code reimplementing logic that belongs in a shared method —
 * has caused multiple production incidents. Visibility restrictions
 * (private methods) catch some cases, but hardcoded strings, formula
 * reimplementations, and helper duplication can only be caught by
 * scanning the source.
 */
public class ArchitectureGuardTest {

	private static final Path SRC_ROOT = ModuleSourceRoot.apiRoot();

	/** The getter of an answer's warnings without what the answer set on them (ADR Decision 839). */
	private static final String BARE_WARNINGS_GETTER = "getSafetyWarnings";

	/** The internal name of the type whose constructions issue #378's guard is about. */
	private static final String CHART_ANSWER_TYPE =
			"org/openmrs/module/chartsearchai/api/ChartSearchService$ChartAnswer";

	/** The descriptor tail that tells RecordMapping's provenance-carrying constructor from every OTHER
	 *  one: it is the only one whose LAST parameter is a list (issue #305). Read it as exactly that —
	 *  NOT as "the widest", which it stopped being when issue #294 added a rung below it
	 *  ({@link #ORDER_NAMING_TAIL}), and NOT as "the only one that takes a provenance list", which it
	 *  also stopped being: the widest takes one too, and is guarded by the sibling case rather than
	 *  by this one. */
	private static final String DERIVED_FROM_TAIL = "Ljava/util/List;)V";

	/** The descriptor tail that tells RecordMapping's widest constructor — the only one taking the
	 *  order-naming stamp of issue #294 — from every other one. TWO types, not one: the
	 *  order-currency rung ends in the same {@code Boolean}, so a single-type tail cannot tell them
	 *  apart, and a list immediately in front of it is what makes this pair unique. WHICH list is not
	 *  part of the claim and must not become one — it was the provenance list until issue #276 put
	 *  the dosing ceilings between them. Verified against {@code javap -s}: the only other
	 *  {@code Boolean}-tailed descriptor ends {@code ILjava/lang/Boolean;)V}. */
	private static final String ORDER_NAMING_TAIL = "Ljava/util/List;Ljava/lang/Boolean;)V";

	/** The CAUSE a reader could build a chart-read verdict out of, instead of the stamp
	 *  {@code PatientClinicalContext.activeDrugOrdersRead()} derives from it (issue #421). */
	private static final String ORDER_READ_CAUSE = "activeDrugOrderReadCompleted";

	/** The class files that may name {@link #ORDER_READ_CAUSE}: the one that DECLARES it, the builder
	 *  — which names it only as a local variable and invokes it nowhere — and the one legitimate
	 *  reader, the operator MESSAGE that has to say which read failed. */
	private static final List<String> MAY_NAME_THE_ORDER_READ_CAUSE = java.util.Arrays.asList(
			"org/openmrs/module/chartsearchai/reference/PatientClinicalContext.class",
			"org/openmrs/module/chartsearchai/reference/PatientClinicalContextBuilder.class",
			"org/openmrs/module/chartsearchai/reference/DrugSafetyValidator.class");

	/** The class file every {@code RecordMapping} constructor case walks. */
	private static final String RECORD_MAPPING_CLASS_FILE =
			"org/openmrs/module/chartsearchai/serializer/PatientChartSerializer$RecordMapping.class";

	/** The one class that may write the two {@code RecordMapping} stamps the injector cases guard, and
	 *  a class the issue #432 case requires to pass a {@code null} stop date. */
	private static final String INJECTOR_CLASS_FILE =
			"org/openmrs/module/chartsearchai/api/impl/DrugReferenceInjector.class";

	/** The class file the issue #315 case walks, and the one class that may write its stamp. */
	private static final String SERIALIZED_RECORD_CLASS_FILE =
			"org/openmrs/module/chartsearchai/serializer/SerializedRecord.class";

	private static final String CHART_BUILDER_CLASS_FILE =
			"org/openmrs/module/chartsearchai/api/impl/QueryStoreChartBuilder.class";

	/** The one class that may pass a {@code RecordMapping} a stop date (issue #432), outside the
	 *  mapping's own date-carrying rungs, which pass their parameter on. */
	private static final String SERIALIZER_CLASS_FILE =
			"org/openmrs/module/chartsearchai/serializer/PatientChartSerializer.class";

	/** The descriptor tail that tells {@code SerializedRecord}'s widest constructor — the only one
	 *  taking the order stop date of issue #315, and since issue #553 the scheduled start beside it —
	 *  from every other one. THREE types, not one: the four-argument rung {@code (String,String,String,Date)}
	 *  ends in the same {@code Date}, so a single-type tail cannot tell them apart, and the
	 *  {@code Boolean} and the stop {@code Date} in front of the start date are what make it unique.
	 *  Issue #553 re-pointed it rather than keeping the stop-date rung as a second one below: a rung
	 *  that takes the stop date without the start would be a writer of that stamp no selector reaches. */
	private static final String STOP_DATE_TAIL = "Ljava/lang/Boolean;Ljava/util/Date;Ljava/util/Date;)V";

	/** The descriptor tail of the NARROWEST {@code RecordMapping} rung taking the order stop date of
	 *  issue #315 — the order-currency-and-date rung, whose last two parameters are {@code orderActive}
	 *  and {@code orderStopDate}. Until issue #553 the same string as {@link #STOP_DATE_TAIL}, and a
	 *  different claim either way: on {@code SerializedRecord} that one picks the widest constructor and
	 *  the only one taking the date, while
	 *  on {@code RecordMapping} every WIDER rung takes the date too, at the same position, because the
	 *  ladder is a prefix chain of the widest. So it selects the prefix every date-carrying rung
	 *  starts with rather than one constructor. Verified against {@code javap -s}: exactly one
	 *  {@code RecordMapping} descriptor ends in it. */
	private static final String MAPPING_STOP_DATE_TAIL = "Ljava/lang/Boolean;Ljava/util/Date;)V";

	/** The descriptor fragment that tells the widest constructor from every shorter one. */
	private static final String COVERAGE_TYPE =
			"Lorg/openmrs/module/chartsearchai/reference/DrugReferenceLoad$Coverage;";

	/** The safety-finding type as a token: the constant's simple name, or the literal value it holds.
	 *  The constant arm is bounded at BOTH ends, so a longer identifier that merely CONTAINS that
	 *  name is not read as it, wherever in the identifier the name sits; the literal arm is bounded by
	 *  its own quotes. ONE spelling, and both readings below are BUILT from it — a second copy is the
	 *  re-inlined-literal hazard this file exists to forbid, and it would let a third spelling added
	 *  here leave the receiver arm looking for the old two with every canary still passing. */
	private static final Pattern FINDING_TYPE_TOKEN = Pattern.compile(
			"\"safety_finding\"|\\bRESOURCE_TYPE_SAFETY_FINDING\\b");

	/** The type test with the token as the RECEIVER, which is the shape both production spellings
	 *  use. Whitespace-tolerant because one of the two wraps across a line, and a line-scoped
	 *  pattern would be blind to exactly the arrangement a re-inline is most likely to copy. */
	private static final Pattern FINDING_TYPE_TEST_RECEIVER = Pattern.compile(
			"(?:" + FINDING_TYPE_TOKEN.pattern() + ")"
			+ "\\s*\\.\\s*equals(?:IgnoreCase)?\\s*\\(");

	/** The opening of an {@code equals}/{@code equalsIgnoreCase} CALL, whose argument list is then
	 *  read whole rather than matched positionally: {@code Objects.equals(type, CONST)} and
	 *  {@code Objects.equals(CONST, type)} are the null-safe respellings a third selection site is
	 *  likeliest to reach for — this module already writes {@code Objects.equals} in
	 *  {@code api/src/main} — and a positional pattern catches at most one of the two argument
	 *  orders. What the leading {@code \b} buys is indifference to WHAT qualifies the call — one
	 *  rule covers {@code Objects.}, {@code StringUtils.} and a fully qualified
	 *  {@code java.util.Objects.} — while still refusing a longer lowercase name ending in
	 *  {@code equals}. A statically imported bare {@code equals(…)} would match too and is not a
	 *  shape to worry about: every class inherits {@code Object.equals}, which shadows the import, so
	 *  the two-argument call does not compile (measured while probing this rule). */
	private static final Pattern EQUALS_CALL = Pattern.compile("\\bequals(?:IgnoreCase)?\\s*\\(");

	/** The only two method bodies in {@code api/src/main} that may spell it, each named by its own
	 *  signature text so the allow-list cannot drift onto a neighbour. */
	private static final List<String> FINDING_TYPE_TEST_HOMES = java.util.Arrays.asList(
			"public static List<RecordMapping> safetyFindingMappings(List<RecordMapping> mappings) {",
			"public static String referenceGroup(String resourceType) {");

	/** Where the two homes live, relative to {@code api/src/main/java} — the KEY the walk files
	 *  that file under, so a class of the same simple name in another package cannot be mistaken
	 *  for it and cannot silently displace it in the map either. */
	private static final String FINDING_TYPE_TEST_HOME_FILE =
			"org/openmrs/module/chartsearchai/ChartSearchAiUtils.java";

	// --- Rules ---

	/**
	 * The constructor that can carry a provenance list is invoked from exactly one class in THIS
	 * module, which is all this walk can see (issue #305).
	 *
	 * <p><b>The api module is the scope, and it is not the whole of production</b> — said once, on
	 * {@link #assertSoleInjectorCallerOfMappingConstructor}, which is where the walk lives. The omod
	 * builds no mappings today.
	 *
	 * <p>Judgements elsewhere rest on this and none of them could see it — how many is not a count
	 * kept here, since each states its own dependence where it is written. The residue
	 * disclosure on {@code CitationGroundingVerifier.AnswerCitations.unanchored} and
	 * {@code ReferenceProseFidelityCheck}'s "needs no filter" note both argue from "an attached index
	 * is always chart-group", which holds only because the sole writer of {@code derivedFrom} is
	 * {@code DrugReferenceInjector}'s findings loop — allergy and condition uuids resolve to chart
	 * records, and the {@code safety_finding} mappings are appended after the uuid index is built, so
	 * a finding cannot attach a finding. Let another class construct a mapping with a derivation and
	 * both break silently and in opposite directions: the prose check would examine, and could
	 * publish an {@code unfaithfullyRenderedCitations} index for, a reference record the answer never
	 * cited, and {@code restsOnReferenceMaterial} would find a demote-only member in EVERY claim's
	 * rests-on set, withholding issue #284's negative for every chart citation in the answer.
	 * {@code SafetyFindingSeverityFidelityCheck} used to argue its own exemption from the last clause
	 * of that property — an attached index is never a {@code safety_finding} record, so it carries no
	 * rating for that check to require. Since issue #409 round two it takes the question from
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes} instead, which applies the #305
	 * filter itself, so a rated mapping built with a derivation no longer reaches that key's
	 * accusation walk. The hazard named here is the GROUP one above; that check is no longer a second
	 * one resting on this property.
	 *
	 * <p><b>Asked of the BYTECODE, and the earlier source-text form is gone rather than patched.</b>
	 * That form matched the literal {@code "new RecordMapping("} and counted commas, and review
	 * defeated it twice, measured: a fully-qualified {@code new
	 * …PatientChartSerializer.RecordMapping(} was invisible to the literal, and the
	 * comment-stripping added to fix an inline-comment miscount ate the tail of
	 * any line holding a {@code //} inside a STRING — an argument such as a URL — which dropped the
	 * counted arity and skipped the construction with no signal at all. That is the fail-open
	 * direction, and it was claimed to fail closed. What ends that sequence is a different KIND of
	 * question rather than another spelling on the list: the constant pool records the descriptor a
	 * call site actually invokes, so qualification, whitespace, comments and string literals are all
	 * out of the picture.
	 *
	 * <p><b>What it cannot answer, and what does — both halves measured.</b> The pool says which
	 * CLASS invokes the wide constructor, not which of that class's five mapping constructions passes
	 * a non-empty list. A second caller reddens THIS case; giving the injector's own
	 * {@code drug_reference} construction a one-element derivation leaves it green and reddens
	 * {@code FindingChartRecordProvenanceContextTest.aChartRecordNamesNoProvenanceOfItsOwn} instead,
	 * over a real arrangement that injects such a record. The two halves are different kinds of
	 * question on purpose; neither alone is the property those three judgements need.
	 *
	 * <p><b>Since issue #516 this rung also carries {@code RecordMapping.getFindingPartners()}</b>, as
	 * does the widest, so this case and {@link #theOrderNamingStampIsWrittenInOnePlace} confine that
	 * stamp's writer to the injector CLASS as well. To the class and not to its findings loop, for the
	 * reason the paragraph above gives of the provenance list: the pool cannot say which of the
	 * class's constructions passes it.
	 * Since issue #515 the same is true of {@code RecordMapping.getFindingWithholds()} and
	 * {@code getFindingSubjectRows()}, which only these two rungs take.
	 *
	 * <p>The canaries that stop this forbidding nothing are enumerated once, on
	 * {@link #assertSoleInjectorCallerOfMappingConstructor}, which holds them. A copy of that list
	 * stood here until the two cases were unified.
	 */
	@Test
	public void theProvenanceCarryingMappingConstructorHasOneCaller() throws IOException {
		assertSoleInjectorCallerOfMappingConstructor(DERIVED_FROM_TAIL, "a provenance list", false,
				"See this test's javadoc for the checks that break silently otherwise.");
	}

	/**
	 * The shared body of the two injector-caller cases in this file: exactly one {@code RecordMapping}
	 * constructor matches
	 * {@code tail}, and only {@code DrugReferenceInjector} invokes it.
	 *
	 * <p>One method rather than two copies because the two differ in a selector, the wording, and one
	 * flag — {@code widest}, which is not decoration: it turns the prefix canary below ON for the case
	 * whose subject IS the widest constructor and off for the other, so a third case added by copying
	 * either call site must decide it rather than inherit it — and the copy drifted the first time it
	 * was made, losing the several-arities canary
	 * below within a single commit, while its javadoc still claimed every canary fails on an empty
	 * discovery.
	 *
	 * <p>Every canary here fails on an empty discovery, because a guard that finds nothing forbids
	 * nothing: the classes directory, the mapping's own class file, more than one constructor arity,
	 * exactly one matching {@code tail}, and the caller set being the one expected rather than empty.
	 *
	 * <p><b>Its reach is the API module's classes, which is the whole of what this walk reads.</b> An
	 * omod-side caller is invisible to it, as it is to the {@code groundedForWire} guard that states
	 * the same limit for its own scope.
	 */
	private static void assertSoleInjectorCallerOfMappingConstructor(String tail, String what,
			boolean widest, String consequence) throws IOException {
		assertSoleCallerOfStampCarryingConstructor(RECORD_MAPPING_CLASS_FILE, "RecordMapping",
				"DrugReferenceInjector", INJECTOR_CLASS_FILE, tail, what, widest, consequence);
	}

	/**
	 * The shared body of the three constant-pool constructor cases in this file: exactly one constructor of
	 * {@code targetClassFile} matches {@code tail}, and only {@code expectedCallerClassFile} invokes
	 * it.
	 *
	 * <p><b>Parameterized rather than copied, and the file's own history is the argument.</b> The
	 * javadoc of {@link #assertSoleInjectorCallerOfMappingConstructor} records that copying this body
	 * once already lost the several-arities canary within a single commit. Issue #315 needed the same
	 * walk over a DIFFERENT type — {@code SerializedRecord} rather than {@code RecordMapping}, and a
	 * different sole caller — and copied it a second time; that copy drifted too, in the other
	 * direction, adding a path-separator normalisation the original lacked so the two disagreed about
	 * Windows paths. Three differences were already parameters here; these three are the rest.
	 */
	private static void assertSoleCallerOfStampCarryingConstructor(String targetClassFile,
			String typeName, String expectedCallerName, String expectedCallerClassFile, String tail,
			String what, boolean widest, String consequence) throws IOException {
		Path classes = apiClassesDirectory();
		Path mapping = classes.resolve(targetClassFile);
		List<String> carrying = java.util.Collections.singletonList(
				soleConstructorEndingIn(mapping, typeName, tail, what));
		List<String> constructors = constructorDescriptors(mapping);
		// A tail selects by the LAST parameter, so a rung added BELOW the widest keeps its own tail,
		// matches NEITHER selector, and is guarded by nothing — both cases stay green while a second
		// class writes through the new widest. Measured, on a mutation adding a 12th parameter plus a
		// second writer. The caller asserting `widest` is the one whose subject is the widest
		// constructor, and this is what makes a new rung redden rather than silently disarm it. It is
		// deliberately NOT asserted for the provenance case, whose subject stopped being the widest
		// when issue #294 added a rung below it and is identified by its own tail regardless.
		if (widest) {
			String guarded = parameters(carrying.get(0));
			for (String descriptor : constructors) {
				// Every other rung must be a PREFIX of the guarded one, which says two things at once
				// and exactly: the guarded constructor is the widest, and the ladder is still a prefix
				// chain of it. A length comparison would say the first only approximately — a NARROWER
				// rung taking longer type names is lexically longer, and would fire this with a message
				// about a rung "added below" that was not.
				assertTrue(guarded.startsWith(parameters(descriptor)),
						"the constructor this case guards must still be the WIDEST and every other rung "
								+ "a prefix of it, or a rung has been added that no selector reaches and "
								+ "nothing forbids a second writer of. Guarded: " + carrying.get(0)
								+ "; not a prefix of it: " + descriptor);
			}
		}

		List<String> callers = classFilesHolding(classes, mapping,
				java.util.Collections.singletonList(carrying.get(0)));
		assertEquals(java.util.Collections.singletonList(expectedCallerClassFile), callers,
				"the constructor that carries " + what + " may be invoked from " + expectedCallerName
						+ " and nowhere else in the API module's classes, which is what this walk reads. "
						+ consequence + " Callers found: " + callers);
	}

	/**
	 * The stamp that says whether an injected active-order record NAMES its order's drug is written in
	 * exactly ONE place (issue #294): only {@code DrugReferenceInjector} may invoke the RecordMapping
	 * constructor that takes it.
	 *
	 * <p><b>Why a guard and not a comment.</b> The stamp's {@code FALSE} withholds a grounding verdict,
	 * so a second writer does not break anything visibly — it silently stops a class of chart citation
	 * being verified at all, which is the fail-open direction and the inverse of the issue #201 rule.
	 * The stamp is also the one answer the grounding pass cannot sanity-check, having no order to ask:
	 * it takes the mapping's word for it. Nothing behavioural can see a second writer, because a
	 * second writer would be adding an arrangement rather than changing one.
	 *
	 * <p>Modelled on {@link #theProvenanceCarryingMappingConstructorHasOneCaller} and asking the same
	 * kind of question of the constant pool, for the reasons that case's javadoc gives about the
	 * source-text form it replaced. It differs in its selector, {@link #ORDER_NAMING_TAIL} — whose
	 * javadoc says why this constructor needs a two-type tail where the provenance one needs a
	 * single-type one, and is canonical for it — and in passing {@code widest}, which the sibling does
	 * not, because the provenance constructor stopped being the widest when issue #294 added a rung
	 * below it.
	 *
	 * <p>What it cannot answer: the pool says which CLASS invokes that constructor, not WHAT it
	 * passes. The injector could stamp a record that is not an active order and this stays green.
	 * An earlier draft of this sentence named
	 * {@code CitationGroundingVerifierTest.aNamedActiveOrderRecordIsStillGradedThroughTheRealInjector}
	 * as the cover for that, and a review MEASURED it false — stamping {@code FALSE} on every
	 * injected {@code drug_reference} mapping left the whole build green, that case included, because
	 * it reads only the {@code active_drug_order} mapping. The cover is
	 * {@code DrugReferenceInjectorTest.onlyTheActiveOrderRecordCarriesTheOrderNamingStamp}, which
	 * reads the OTHER records of a real injection and states why the hole was worth closing rather
	 * than documenting.
	 */
	@Test
	public void theOrderNamingStampIsWrittenInOnePlace() throws IOException {
		assertSoleInjectorCallerOfMappingConstructor(ORDER_NAMING_TAIL,
				"the order-naming stamp of issue #294", true,
				"A second writer would withhold grounding verdicts for chart citations silently — "
						+ "see this test's javadoc.");
	}

	/**
	 * The stop date of a chart record's drug order is written in exactly ONE place (issue #315): only
	 * {@code QueryStoreChartBuilder} may invoke the {@code SerializedRecord} constructor that takes
	 * it.
	 *
	 * <p><b>Why a guard and not a comment.</b> The date reaches a clinician as a deterministic
	 * statement about a prescription — it is published on the wire as {@code orderStopDates} — and a
	 * second writer would be a second answer to "when did this order end" with nothing reconciling
	 * them. The whole point of the stamp is that the question is asked once, of {@code OrderService},
	 * against the same read that decides whether the order is in force at all; a writer somewhere
	 * else could supply a date for a record that reading calls current, or for one it could not
	 * evaluate. Nothing behavioural sees a second writer, because a second writer adds an
	 * arrangement rather than changing one — which is the same argument
	 * {@link #theOrderNamingStampIsWrittenInOnePlace} makes for its own stamp.
	 *
	 * <p>It is the sibling of that case and of
	 * {@link #theProvenanceCarryingMappingConstructorHasOneCaller}, and differs from both in its
	 * SUBJECT: those two guard a {@code RecordMapping} constructor against every caller but the
	 * injector, and this one guards a {@code SerializedRecord} constructor against every caller but
	 * the chart builder. So it does not share their helper, which names the injector.
	 *
	 * <p>What it cannot answer, and the limits are the same two its siblings state. The constant pool
	 * says which CLASS invokes that constructor, not WHAT it passes — the builder could pass a date
	 * it read anywhere and this stays green; what covers that is
	 * {@code DrugOrderCurrencyMarkTest}, whose cases assert the date against the dataset's own
	 * values rather than against the accessor production reads. And its reach is the API module's
	 * classes, so an omod-side or test-side caller is invisible to it.
	 *
	 * <p><b>A third residue is this guard's own and is not one its siblings have.</b> The tail selects
	 * the rung that takes the stop date, so a second writer of the CURRENCY mark alone — through the
	 * eight-argument rung, which takes {@code orderActive} and defaults the date — invokes a different
	 * descriptor and stays green here. That rung is invoked by no production class today and by test
	 * helpers only, and nothing pins that; the sibling stamp has no single-writer guard of its own,
	 * which is why this sentence names the hole rather than claiming the pair is covered.
	 *
	 * <p><b>It guards the date's FIRST carrier, and the published value is read off the second.</b>
	 * {@code orderStopDates} and {@code endedOrderStopDate} read {@code RecordMapping.getOrderStopDate()},
	 * and the class this case admits is not the one that builds mappings. That carrier is held by
	 * {@link #theOrderStopDateReachesAMappingFromTheSerializerAlone} (issue #432), whose javadoc says
	 * what it cannot answer; until it existed the injector could write a date there with this case
	 * green.
	 */
	@Test
	public void theOrderStopDateStampIsWrittenInOnePlace() throws IOException {
		assertSoleCallerOfStampCarryingConstructor(SERIALIZED_RECORD_CLASS_FILE, "SerializedRecord",
				"QueryStoreChartBuilder", CHART_BUILDER_CLASS_FILE, STOP_DATE_TAIL,
				"the order stop date of issue #315 and the scheduled start of issue #553", true,
				"A second writer would be a second answer to when a prescription ended, published to a "
						+ "clinician with nothing reconciling them — see this test's javadoc.");
	}

	/**
	 * The stop date reaches a {@code RecordMapping} from ONE class (issue #432): of every call site in
	 * the API module's classes that invokes a {@code RecordMapping} constructor carrying
	 * {@code orderStopDate}, only {@code PatientChartSerializer}'s may pass anything but the null
	 * constant — other than {@code RecordMapping}'s own date-carrying rungs, which forward their
	 * parameter — and the field is {@code final}, so no method but a constructor can write it, and
	 * assigned in the widest constructor alone, so every other rung reaches it through
	 * {@code this(...)}.
	 * {@code DrugReferenceInjector} builds its order, reference and finding records through
	 * rungs that carry the date, and must pass {@code null} at each of them.
	 *
	 * <p><b>Why a second case beside {@link #theOrderStopDateStampIsWrittenInOnePlace}.</b> That case
	 * guards the date's FIRST carrier, {@code SerializedRecord}. What is published is read off the
	 * SECOND, {@code RecordMapping.getOrderStopDate()}: {@code ChartSearchAiUtils.orderStopDates}
	 * publishes it for any cited record carrying one, gated on the stamp and never on a resource type,
	 * and {@code DrugSafetyValidator} reads it, through {@code ChartRecord}, for a chip's
	 * {@code endedOrderStopDate} (issue #472).
	 * Before this case the injector could fill that slot on the {@code active_drug_order} record it
	 * appends for an order still in force, with every guard and the whole suite green, as the issue
	 * measured — and the response would then publish a stop date beside a citation of that order. The
	 * sibling constructor cases cannot see it: they confine the order-naming and provenance rungs to
	 * the injector, which is exactly the class this case constrains.
	 *
	 * <p><b>It asks what is PASSED, which the constant-pool cases cannot.</b> Those say which class
	 * invokes a constructor; this one runs javassist's {@code Analyzer} over each invoking method and
	 * reads the type of the stop-date argument on the operand stack at the call. javassist types
	 * {@code aconst_null} as {@link javassist.bytecode.analysis.Type#UNINIT}, and a value that is null
	 * on one path and a date on another merges to the date, so anything but {@code UNINIT} is a value
	 * that can be non-null. javassist is not declared by this module: it reaches the test classpath
	 * through {@code openmrs-api}, in provided scope, and its absence fails compilation rather than
	 * passing. The pool resolves against the test classpath plus {@code target/classes}, so a type it
	 * cannot resolve fails the analysis loudly rather than reading as a violation or a pass.
	 *
	 * <p>Which rungs carry the date is derived rather than listed: the one whose descriptor ends in
	 * {@link #MAPPING_STOP_DATE_TAIL} names the prefix, and every constructor whose parameters start
	 * with it carries the date at that prefix's last position. That holds while the ladder is a prefix
	 * chain, which {@link #theOrderNamingStampIsWrittenInOnePlace} asserts. {@code RecordMapping}'s own
	 * class file is walked too, unlike in the shared helper, and exempts only its date-carrying rungs,
	 * which forward their own PARAMETER through {@code this(...)}. So a copy method on the mapping
	 * that takes a date is a writer, and a rung that carries no date must default it to the null
	 * constant through {@code this(...)} — which nothing behavioural pinned: making the
	 * order-currency rung pass a date in place of that null left the api suite green, and it is the
	 * rung the injector's two note records reach through the {@code this(...)} chain from the
	 * five-argument one they call.
	 *
	 * <p><b>The field's assignments are read as well as the calls.</b> A rung that assigns the fields
	 * itself instead of delegating makes no call this walk reads, so review measured one — the
	 * five-argument rung assigning all of them, the stop date a live one — with this case and the api
	 * suite green. So the mapping's own class file is also walked for every {@code putfield} of
	 * {@code orderStopDate}, and there must be exactly one, in the widest constructor, which is the one
	 * every other constructor's parameters are a prefix of. That rules out a second assignment in any
	 * other constructor whatever value it stores, a null included, so a rung that carries no date
	 * reaches the field only through the chain the call reading covers.
	 *
	 * <p><b>Why the field's {@code final} is asserted, and asserted positively.</b> Successive
	 * reviews each wrote the date past the call-site reading one more way — a constructor reference,
	 * then a setter on a field made non-final — and a list of routes is never closed. A {@code final}
	 * field can be assigned only in its own class's constructors, and this case reads every
	 * assignment of it there, so the property is stated of the field rather than of each route.
	 *
	 * <p><b>What it cannot answer.</b> It is class-grained on the allowed side: any value the
	 * serializer passes is admitted, and what pins WHICH date that is are the behavioural cases in
	 * {@code DrugOrderCurrencyMarkTest} — mutate the serializer's argument and read the failures. It is
	 * conservative on the forbidden side: a null reached through a cast, a static field or a helper is
	 * reported as a write. Its reach is the API module's classes, as every constant-pool case here
	 * states for its own, and a REFLECTIVE construction or field write names no descriptor this reads,
	 * so no case here can see it. A date-carrying rung that passed, or the widest that assigned, a
	 * value of its own in place of the parameter it takes is exempt with the rest of its rung. And
	 * the case reads the field, not the getter: a {@code getOrderStopDate()} that derived a value
	 * instead of returning the field, or a subclass overriding it — {@code RecordMapping} is not final — publishes a date no constructor
	 * wrote.
	 */
	@Test
	public void theOrderStopDateReachesAMappingFromTheSerializerAlone() throws Exception {
		Path classes = apiClassesDirectory();
		Path mapping = classes.resolve(RECORD_MAPPING_CLASS_FILE);
		String prefix = parameters(soleConstructorEndingIn(mapping, "RecordMapping", MAPPING_STOP_DATE_TAIL,
				"the order-currency mark and the stop date"));
		List<String> constructors = constructorDescriptors(mapping);
		String beforeTheDate = prefix.substring(0, prefix.length() - "Ljava/util/Date;".length());
		List<String> carrying = new ArrayList<>();
		for (String descriptor : constructors) {
			if (parameters(descriptor).startsWith(prefix)) {
				carrying.add(descriptor);
			}
		}

		javassist.ClassPool pool = new javassist.ClassPool(true);
		pool.appendClassPath(classes.toString());
		String mappingType = binaryName(RECORD_MAPPING_CLASS_FILE);
		assertTrue(javassist.Modifier.isFinal(pool.get(mappingType).getDeclaredField("orderStopDate")
				.getModifiers()), "RecordMapping.orderStopDate must stay final: a non-final field can be "
						+ "written by a setter or any method of the mapping, which no constructor reading "
						+ "sees — see this test's javadoc.");
		String widest = null;
		for (String candidate : constructors) {
			boolean prefixOfAll = true;
			for (String other : constructors) {
				prefixOfAll &= parameters(candidate).startsWith(parameters(other));
			}
			if (prefixOfAll) {
				widest = candidate;
			}
		}
		assertTrue(widest != null, "no RecordMapping constructor has every other one's parameters as its "
				+ "prefix, so there is no widest rung to hold the stop date's one assignment. Constructors: "
				+ constructors);
		List<String> assignments = new ArrayList<>();
		for (javassist.bytecode.MethodInfo method : pool.get(mappingType).getClassFile().getMethods()) {
			javassist.bytecode.CodeAttribute code = method.getCodeAttribute();
			if (code == null) {
				continue;
			}
			javassist.bytecode.ConstPool constants = method.getConstPool();
			javassist.bytecode.CodeIterator it = code.iterator();
			while (it.hasNext()) {
				int at = it.next();
				if (it.byteAt(at) != javassist.bytecode.Opcode.PUTFIELD) {
					continue;
				}
				int ref = it.u16bitAt(at + 1);
				if (mappingType.equals(constants.getFieldrefClassName(ref))
						&& "orderStopDate".equals(constants.getFieldrefName(ref))) {
					assignments.add(method.getName() + method.getDescriptor());
				}
			}
		}
		assertEquals(java.util.Collections.singletonList("<init>" + widest), assignments,
				"RecordMapping.orderStopDate must be assigned once, in the widest constructor: a rung that "
						+ "assigns it itself makes no this(...) call the call-site reading below sees, so "
						+ "it could store a date with this case green — see this test's javadoc.");
		List<String> writers = new ArrayList<>();
		List<String> injectorSites = new ArrayList<>();
		List<String> serializerWrites = new ArrayList<>();
		for (String relative : classFilesHolding(classes, null, carrying)) {
			boolean ownClass = classes.resolve(relative).equals(mapping);
			javassist.CtClass type = pool.get(binaryName(relative));
			// A constructor REFERENCE — RecordMapping::new — compiles to an invokedynamic over a method
			// handle and to no invokespecial at all, so the frame reading below never meets it, and its
			// arguments have no static type to read. Measured: the injector wrote a live date through
			// one with this case green. So a handle on a date-carrying rung is a writer wherever the
			// serializer does not hold it.
			javassist.bytecode.ConstPool pooled = type.getClassFile().getConstPool();
			for (int entry = 1; entry < pooled.getSize(); entry++) {
				if (pooled.getTag(entry) != javassist.bytecode.ConstPool.CONST_MethodHandle) {
					continue;
				}
				int ref = pooled.getMethodHandleIndex(entry);
				if (isDateCarryingRung(pooled, ref, mappingType, carrying)
						&& !relative.equals(SERIALIZER_CLASS_FILE)) {
					writers.add(relative + " holds a method handle on " + pooled.getMethodrefType(ref));
				}
			}
			for (javassist.bytecode.MethodInfo method : type.getClassFile().getMethods()) {
				javassist.bytecode.CodeAttribute code = method.getCodeAttribute();
				if (code == null || ownClass && method.isConstructor()
						&& carrying.contains(method.getDescriptor())) {
					continue;
				}
				javassist.bytecode.ConstPool constants = method.getConstPool();
				javassist.bytecode.analysis.Frame[] frames = null;
				javassist.bytecode.CodeIterator it = code.iterator();
				while (it.hasNext()) {
					int at = it.next();
					if (it.byteAt(at) != javassist.bytecode.Opcode.INVOKESPECIAL) {
						continue;
					}
					int ref = it.u16bitAt(at + 1);
					String descriptor = constants.getMethodrefType(ref);
					if (!isDateCarryingRung(constants, ref, mappingType, carrying)) {
						continue;
					}
					if (frames == null) {
						frames = new javassist.bytecode.analysis.Analyzer().analyze(type, method);
					}
					javassist.bytecode.analysis.Frame frame = frames[at];
					int receiver = frame.getTopIndex() - javassist.bytecode.Descriptor.paramSize(descriptor);
					javassist.bytecode.analysis.Type passed = frame.getStack(receiver + 1
							+ javassist.bytecode.Descriptor.paramSize("(" + beforeTheDate + ")V"));
					String site = relative + " " + method.getName() + " @" + at + " passes " + passed;
					if (relative.equals(INJECTOR_CLASS_FILE)) {
						injectorSites.add(site);
					}
					if (passed == javassist.bytecode.analysis.Type.UNINIT) {
						continue;
					}
					if (relative.equals(SERIALIZER_CLASS_FILE)) {
						serializerWrites.add(site);
					} else {
						writers.add(site);
					}
				}
			}
		}
		assertTrue(!serializerWrites.isEmpty(), "found no PatientChartSerializer call site passing a stop "
				+ "date into a RecordMapping, so the one legitimate writer is invisible to this walk and it "
				+ "would forbid nothing. Date-carrying rungs looked for: " + carrying);
		assertTrue(!injectorSites.isEmpty(), "found no DrugReferenceInjector call site of a date-carrying "
				+ "RecordMapping rung, so the class this case exists to constrain is not being read. "
				+ "Date-carrying rungs looked for: " + carrying);
		assertEquals(new ArrayList<String>(), writers, "only PatientChartSerializer may pass a RecordMapping "
				+ "a stop date; every other call site of a date-carrying rung, but the mapping's own "
				+ "forwarding rungs, passes null. A second writer's "
				+ "date is published through orderStopDates beside a citation nothing reconciled it with — "
				+ "see this test's javadoc. Injector sites read: " + injectorSites);
	}

	/** Whether method ref {@code ref} of {@code pool} names one of {@code mappingType}'s
	 *  date-carrying constructors — asked the same way of a call site and of a method handle, so the
	 *  two readings cannot come to disagree about which rungs they are looking for. */
	private static boolean isDateCarryingRung(javassist.bytecode.ConstPool pool, int ref, String mappingType,
			List<String> carrying) {
		return mappingType.equals(pool.getMethodrefClassName(ref))
				&& "<init>".equals(pool.getMethodrefName(ref))
				&& carrying.contains(pool.getMethodrefType(ref));
	}

	/**
	 * {@code RecordMapping} is the one class of the API module that is a {@code ChartRecord}, the drug-safety side's
	 * interface the validator reads the chart's records through (ADR Decision 834). The validator reads a record's
	 * in-force stamp and its stop date through that interface, and a chip publishes the date as
	 * {@code endedOrderStopDate}. The cases above hold the stamp and the date to one writer each, and both read
	 * {@code RecordMapping} alone: another class that is a {@code ChartRecord}, implementing it, extending an
	 * interface that does, or extending {@code RecordMapping}, could hand the validator a stamp and a date of its own
	 * past them. Read from the compiled classes' declared supertypes, followed within the module, since nothing
	 * outside it is a {@code ChartRecord}; and the walk must find {@code RecordMapping}, or it read no supertypes.
	 */
	@Test
	public void recordMappingIsTheOneClassThatIsAChartRecord() throws IOException {
		List<String> found = new ArrayList<>(typesThatAreAChartRecord(apiClassesDirectory()));
		found.remove(org.openmrs.module.chartsearchai.reference.ChartRecord.class.getName());
		assertEquals(java.util.Collections.singletonList(binaryName(RECORD_MAPPING_CLASS_FILE)), found,
				"RecordMapping must be the one class that is a ChartRecord: another hands the validator a stamp and "
						+ "a stop date no single-writer case reads — see this test's javadoc.");
	}

	/**
	 * Only the drug-safety side asks a record whether an answer cites it (ADR Decision 835). {@code isCitedBy} is the
	 * side's question, answered under the side's contract, which the side may change: a check of chartsearchai's asking
	 * it would tie a question of its own to that contract. chartsearchai decodes a marker itself where its question is
	 * about an answer's text, with {@code ChartSearchAiUtils.citedIndexes}, and asks the answer's resolution where it
	 * publishes a citation (root {@code CLAUDE.md}). Every class of the API module but the side's, which is the
	 * {@code reference} package, is read for a reference to it through any type that is a {@code ChartRecord}, a method
	 * handle's included; and the walk must find the validator asking it, or it read no calls.
	 */
	@Test
	public void noClassOfChartSearchAiAsksARecordWhetherAnAnswerCitesIt() throws IOException {
		Path classes = apiClassesDirectory();
		Path reference = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.function.Predicate<Path> theSides = f -> f.getParent().equals(reference);
		java.util.Set<String> owners = typesThatAreAChartRecord(classes);
		java.util.Set<String> asking = new java.util.TreeSet<>();
		java.util.Set<String> theSideAsking = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.collect(java.util.stream.Collectors.toList())) {
				javassist.bytecode.ClassFile classFile;
				try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
					classFile = new javassist.bytecode.ClassFile(in);
				}
				javassist.bytecode.ConstPool pool = classFile.getConstPool();
				for (int i = 1; i < pool.getSize(); i++) {
					int tag = pool.getTag(i);
					boolean asks = tag == javassist.bytecode.ConstPool.CONST_Methodref
							&& "isCitedBy".equals(pool.getMethodrefName(i)) && owners.contains(pool.getMethodrefClassName(i))
							|| tag == javassist.bytecode.ConstPool.CONST_InterfaceMethodref
									&& "isCitedBy".equals(pool.getInterfaceMethodrefName(i))
									&& owners.contains(pool.getInterfaceMethodrefClassName(i));
					if (asks) {
						(theSides.test(file) ? theSideAsking : asking).add(classFile.getName());
					}
				}
			}
		}
		assertTrue(theSideAsking.contains("org.openmrs.module.chartsearchai.reference.DrugSafetyValidator"),
				"the walk found the validator asking no record whether an answer cites it, so it read no calls: "
						+ theSideAsking);
		assertEquals(java.util.Collections.emptySet(), asking,
				"only the drug-safety side asks a record whether an answer cites it, under a contract the side may "
						+ "change (ADR Decision 835): decode the answer's markers with ChartSearchAiUtils.citedIndexes, or "
						+ "ask its resolution for a citation chartsearchai publishes.");
	}

	/**
	 * No class of the API module but {@code DrugSafetyText} holds the text of the set of characters that ends a
	 * sentence (ADR Decision 836). A pattern spelling the set itself parts from it unseen when the set changes, the
	 * shape issue #260 records, and a constant field holding the set would be copied by javac into each class reading
	 * it. Read as the set's text inside any {@code CONSTANT_Utf8}, alone or within a pattern, so a copy javac inlined
	 * is found as well as one spelled at a call site; a class spelling some of the members, or all of them in another
	 * order, is beyond it. The walk must find {@code DrugSafetyText} holding the set, or it read no constants.
	 *
	 * <p>Nor does any class hold the set as {@code CautionLeadOverWithholdingCheck} escapes it for its caution tail's
	 * class (ADR Decision 854), which the tail builds when its class loads and no class holds as a constant: a tail
	 * spelling {@code [^\.\!\?]} itself would part from the set as one spelling {@code [^.!?]} would. That half's control
	 * is the tail holding the escaped spelling in its class, and the spelling differing from the set's text, so a helper
	 * escaping nothing, or a tail no longer built on it, fails here rather than passing on a search for nothing.
	 */
	@Test
	public void noClassButDrugSafetyTextHoldsTheSentenceTerminatorSet() throws IOException {
		Path classes = apiClassesDirectory();
		String set = org.openmrs.module.chartsearchai.reference.DrugSafetyText.sentenceTerminators();
		String escaped = CautionLeadOverWithholdingCheck.terminatorClassMembers();
		assertTrue(CautionLeadOverWithholdingCheck.CAUTION_LEAD_TAIL.pattern().contains("[^" + escaped + "]"),
				"control: the caution tail's class is the set as terminatorClassMembers() escapes it");
		org.junit.jupiter.api.Assertions.assertFalse(escaped.equals(set),
				"control: the escaped spelling is not the set's own text: " + escaped);
		List<String> holding = new ArrayList<>();
		List<String> holdingEscaped = new ArrayList<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.collect(java.util.stream.Collectors.toList())) {
				List<String> constants = constantPoolStrings(file);
				String held = classes.relativize(file).toString().replace(java.io.File.separatorChar, '/');
				if (constants.stream().anyMatch(constant -> constant.contains(set))) {
					holding.add(held);
				}
				if (constants.stream().anyMatch(constant -> constant.contains(escaped))) {
					holdingEscaped.add(held);
				}
			}
		}
		String sides = "org/openmrs/module/chartsearchai/reference/DrugSafetyText.class";
		assertEquals(java.util.Collections.singletonList(sides), holding,
				"only DrugSafetyText may hold the sentence terminator set (ADR Decision 836): read it through "
						+ "DrugSafetyText.sentenceTerminators() or split on DrugSafetyText.SENTENCE_BOUNDARY rather than "
						+ "spell it, and keep it out of a constant field, whose readers javac gives a copy.");
		assertEquals(java.util.Collections.emptyList(), holdingEscaped,
				"no class may hold the sentence terminator set as the caution tail escapes it (ADR Decision 854): build "
						+ "it with CautionLeadOverWithholdingCheck.terminatorClassMembers() rather than spell it.");
	}

	/**
	 * {@code ChartRecord} and every type of {@code classes} whose class file's declared supertypes, followed within
	 * {@code classes}, reach it: nothing outside the module is a {@code ChartRecord}, so no other type can be one.
	 */
	private static java.util.Set<String> typesThatAreAChartRecord(Path classes) throws IOException {
		java.util.Map<String, List<String>> supertypes = new java.util.HashMap<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.collect(java.util.stream.Collectors.toList())) {
				try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
					javassist.bytecode.ClassFile type = new javassist.bytecode.ClassFile(in);
					List<String> declared = new ArrayList<>(java.util.Arrays.asList(type.getInterfaces()));
					declared.add(type.getSuperclass());
					supertypes.put(type.getName(), declared);
				}
			}
		}
		String chartRecord = org.openmrs.module.chartsearchai.reference.ChartRecord.class.getName();
		java.util.Set<String> types = new java.util.TreeSet<>();
		types.add(chartRecord);
		for (String type : supertypes.keySet()) {
			if (reaches(type, chartRecord, supertypes, new java.util.HashSet<>())) {
				types.add(type);
			}
		}
		return types;
	}

	/** Whether {@code type}'s declared supertypes, followed through {@code supertypes}, reach {@code target}. */
	private static boolean reaches(String type, String target, java.util.Map<String, List<String>> supertypes,
			java.util.Set<String> seen) {
		if (!seen.add(type)) {
			return false;
		}
		List<String> declared = supertypes.get(type);
		if (declared == null) {
			return false;
		}
		for (String supertype : declared) {
			if (target.equals(supertype) || reaches(supertype, target, supertypes, seen)) {
				return true;
			}
		}
		return false;
	}

	/** The binary name of the type a class file relative to {@code target/classes} holds. */
	private static String binaryName(String classFile) {
		return classFile.substring(0, classFile.length() - ".class".length()).replace('/', '.');
	}

	/**
	 * The one constructor of {@code classFile} whose descriptor ends in {@code tail}, which is how the
	 * constructor cases that call this select their subject, so a canary added here reaches each of
	 * them. Fails, rather than
	 * selecting nothing, when the class file is absent, when the type publishes a single arity (with
	 * one there is no narrower rung for a caller that carries none of the guarded field to use, and
	 * the guard is vacuous), and when anything but exactly one constructor matches.
	 */
	private static String soleConstructorEndingIn(Path classFile, String typeName, String tail, String what)
			throws IOException {
		assertTrue(Files.exists(classFile),
				"no " + typeName + " class file at " + classFile + ", so this guard would forbid nothing");
		List<String> constructors = constructorDescriptors(classFile);
		assertTrue(constructors.size() > 1,
				"expected " + typeName + " to publish several constructor arities and found "
						+ constructors.size() + "; with one there is no narrower one for a caller that "
						+ "carries none of this to use, and this guard is vacuous");
		List<String> matching = new ArrayList<>();
		for (String descriptor : constructors) {
			if (descriptor.endsWith(tail)) {
				matching.add(descriptor);
			}
		}
		assertEquals(1, matching.size(),
				"exactly one " + typeName + " constructor may END in " + what + ", which is how this "
						+ "case tells it from the others. Found " + matching.size() + ": " + matching);
		return matching.get(0);
	}

	/** The API module's compiled classes, for the constructor cases that read them; failing when
	 *  absent, because a guard that discovers nothing forbids nothing. */
	private static Path apiClassesDirectory() {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		assertTrue(Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");
		return classes;
	}

	/**
	 * Every class file under {@code classes} whose constant pool holds any of {@code descriptors},
	 * other than {@code excluded} where that is non-null — relative to {@code classes}, spelled with
	 * forward slashes whatever the platform separator is, because every expectation it is compared
	 * with is spelled that way. One walk for the class-file cases that share it rather than a copy
	 * each: the copy the shared constructor helper replaced normalised the separator on one of its two
	 * call paths and not the other.
	 */
	private static List<String> classFilesHolding(Path classes, Path excluded, List<String> descriptors)
			throws IOException {
		List<String> holding = new ArrayList<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(excluded)).collect(java.util.stream.Collectors.toList())) {
				List<String> pooled = constantPoolStrings(file);
				if (descriptors.stream().anyMatch(pooled::contains)) {
					holding.add(classes.relativize(file).toString().replace(java.io.File.separatorChar, '/'));
				}
			}
		}
		return holding;
	}

	/** The parameter section of a method descriptor — everything between the parentheses — so two
	 *  rungs of a constructor ladder can be compared as prefixes without parsing types. */
	private static String parameters(String descriptor) {
		return descriptor.substring(descriptor.indexOf('(') + 1, descriptor.lastIndexOf(')'));
	}

	/**
	 * Whether and when an order starts is the drug-safety side's {@code OrderStart} to decide (ADR Decision 830), so that
	 * the chart line and the chips cannot decide it two ways: no class of chartsearchai's asks core's {@code isStarted()}
	 * or {@code getEffectiveStartDate()} of an order — every class of the API module but the side's, which is the
	 * {@code reference} package. {@code OrderStartGuardTest} holds the side's classes to asking it in {@code OrderStart}
	 * alone. Read from the compiled classes, so a call in any spelling is one and a comment is none; and the walk must
	 * find {@code QueryStoreChartBuilder} asking core for an order's effective stop date, or it read no order's calls.
	 */
	@Test
	public void noClassOfChartSearchAiAsksCoreWhetherAnOrderHasStarted() throws IOException {
		Path classes = apiClassesDirectory();
		Path reference = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.function.Predicate<Path> theSides = f -> f.getParent().equals(reference);
		java.util.Set<String> asking = new java.util.TreeSet<>();
		java.util.Set<String> askingTheStopDate = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class")).filter(theSides.negate())
					.collect(java.util.stream.Collectors.toList())) {
				javassist.bytecode.ClassFile classFile;
				try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
					classFile = new javassist.bytecode.ClassFile(in);
				}
				javassist.bytecode.ConstPool pool = classFile.getConstPool();
				for (int i = 1; i < pool.getSize(); i++) {
					if (pool.getTag(i) != javassist.bytecode.ConstPool.CONST_Methodref
							|| !pool.getMethodrefClassName(i).matches("org\\.openmrs\\.\\w*Order")) {
						continue;
					}
					String name = pool.getMethodrefName(i);
					if (name.equals("isStarted") || name.equals("getEffectiveStartDate")) {
						asking.add(classFile.getName());
					}
					if (name.equals("getEffectiveStopDate")) {
						askingTheStopDate.add(classFile.getName());
					}
				}
			}
		}
		assertTrue(askingTheStopDate.contains("org.openmrs.module.chartsearchai.api.impl.QueryStoreChartBuilder"),
				"the walk found no class asking core for an order's effective stop date, so it read no order's calls: "
						+ askingTheStopDate);
		assertEquals(java.util.Collections.emptySet(), asking,
				"whether and when an order starts is the drug-safety side's OrderStart to read, so that the chart line and "
						+ "the chips cannot decide it two ways (ADR Decision 830). Call OrderStart.scheduledStartOf or "
						+ "startedOnOf instead.");
	}

	/**
	 * No file outside ChartSearchAiConstants should call getEmbeddingPrefix().
	 * It is private, so the compiler enforces this for production code, but
	 * this test catches reflection hacks or accidental visibility changes.
	 */
	@Test
	public void noDirectGetEmbeddingPrefixCalls() throws IOException {
		List<String> violations = scanForPattern(
				getSourceCache(),
				Pattern.compile("getEmbeddingPrefix\\s*\\("),
				"ChartSearchAiConstants.java|ChartSearchAiUtils.java|ArchitectureGuardTest.java",
				"Should use buildPrefixedText() instead of getEmbeddingPrefix()");
		assertNoViolations(violations);
	}

	/**
	 * No file should hardcode the embedding prefix strings that
	 * getEmbeddingPrefix() returns. If someone writes
	 * {@code "Clinical observation: " + text} they are bypassing
	 * buildPrefixedText().
	 */
	@Test
	public void noHardcodedEmbeddingPrefixes() throws IOException {
		// Match quoted prefix strings followed by concatenation or variable use.
		// Exclude ChartSearchAiConstants (where prefixes are defined),
		// TestDatasetHelper (where dataset strings naturally contain them),
		// and this test file itself.
		Pattern pattern = Pattern.compile(
				"\"(Clinical observation: |Medical condition: "
				+ "|Patient allergy: |Clinical diagnosis: "
				+ "|Medication prescription: |Lab or diagnostic test: "
				+ "|Clinical referral: |Clinical order: "
				+ "|Program enrollment: |Medication dispensed: )\"");
		List<String> violations = scanForPattern(
				getSourceCache(), pattern,
				"ChartSearchAiConstants.java|ChartSearchAiUtils.java|TestDatasetHelper.java|ArchitectureGuardTest.java",
				"Should use buildPrefixedText() instead of hardcoded prefix strings");
		assertNoViolations(violations);
	}

	/**
	 * Every request to the spawned llama-server is built by {@link LlamaServerEndpoint}, which is
	 * the only thing that attaches this start's key (issue #445). Before that class existed the
	 * engine hand-assembled the loopback URL at five call sites and sent no credential at all, so
	 * there was nowhere authentication COULD be added once and five places to forget it. A sixth
	 * hand-rolled call site would be unauthenticated and silent — nothing about it fails a test
	 * that reads behaviour — which is why this reads the source instead.
	 *
	 * <p>Scanned tree-wide minus the legitimate homes, the shape
	 * {@link #noDirectGetEmbeddingPrefixCalls} uses. {@code RemoteLlmEngine} builds requests to the
	 * operator's OWN configured endpoint, which this rule says nothing about, and
	 * {@code LlmEndpointTestSupport} is the opt-in suites' client for a hand-started server.
	 * {@code HubProfileService} and {@code HttpHubStreamTransport} address the configured remote
	 * Hub, never the module's local subprocess; they use the Hub's own runtime-property key.
	 */
	@Test
	public void everyLocalServerRequestCarriesTheModulesKey() throws IOException {
		assertNoViolations(scanForPattern(
				localServerSources(),
				Pattern.compile("HttpRequest\\s*\\.\\s*newBuilder\\s*\\("),
				"LlamaServerEndpoint.java|RemoteLlmEngine.java|LlmEndpointTestSupport.java"
						+ "|HubProfileService.java|HttpHubStreamTransport.java"
						+ "|ArchitectureGuardTest.java",
				"Should build the request through LlamaServerEndpoint.request(), which attaches "
						+ "the per-start key, instead of a bare HttpRequest.newBuilder()"));
	}

	/**
	 * The launch path still CALLS each protection #445 adds. The functions are pinned by
	 * {@code LocalLlmServerAuthTest}, which drives each directly; the invocations are what this
	 * covers, and they were measured invisible — deleting {@code requireLoopbackPortFree}, the
	 * {@code requireListenerMayBeServed} gate, {@code handOverTo} or the {@code stopServer} that
	 * makes a refusal stick each left the FULL suite green, because no test in this module can
	 * launch the subprocess those lines guard.
	 *
	 * <p>It is the THIRD shape this check has taken, and the two it replaced are why it is scoped
	 * to a method body with literals stripped. A constant-pool check passed with the call deleted:
	 * three of the four are methods of this same class, so their names are in the pool from the
	 * DECLARATION alone. A class-wide source search then passed on a {@code log.debug} that merely
	 * SPELLED the call, and reddened on a rename of a local that changed nothing. Slicing each
	 * method's own body makes an occurrence a call rather than a declaration; stripping literals
	 * makes a mention insufficient; and matching the name and its open paren alone makes an
	 * argument rename a non-event.
	 *
	 * <p>One scope is a CATCH rather than a method, and that too is a measured correction: a
	 * method-wide needle for {@code stopServer} passed with the refusal teardown deleted, because
	 * the timeout path a few lines below calls it as well.
	 *
	 * <p>The slicing took a correction of the same kind: stripping AFTER the slice let one
	 * unbalanced brace in a comment run the body to the end of the class, where the declarations
	 * satisfied every needle with the call deleted. It strips first and then requires the slice to
	 * have closed — {@link #methodBodyWithoutLiterals}.
	 *
	 * <p><b>The residue, named rather than claimed away.</b> Text cannot see reachability or
	 * identity, so two defeats remain and both were demonstrated: a call inside an
	 * {@code if (false)}-shaped branch satisfies this while never running, and a call on the WRONG
	 * receiver — {@code handOverTo} handed a throwaway {@code ProcessBuilder}, or the readiness
	 * refusal caught and logged — satisfies it while restoring the defect. Nothing static closes
	 * those; only launching the subprocess would, which is exactly what this module cannot do in a
	 * test. So read this as "the line has not vanished from the method that must run it", and no
	 * more.
	 */
	@Test
	public void theLaunchPathStillCallsEachProtection() throws IOException {
		String source = String.join("\n", getSourceCache().get("LocalLlmEngine.java"));

		// method -> the calls its body must still contain
		java.util.Map<String, List<String>> required = new java.util.LinkedHashMap<>();
		required.put("private void startServer(String modelPath)",
				java.util.Arrays.asList("requireLoopbackPortFree(", "handOverTo(",
						"beginServerOutputCapture("));
		required.put("private void waitForServerReady()",
				java.util.Arrays.asList("requireListenerMayBeServed("));
		// The CATCH's own scope, not the method's: waitForServerReady calls stopServer on its
		// timeout path too, so a method-wide needle was satisfied with the refusal teardown
		// deleted — measured. This is what makes a refusal stick, and its own comment says why.
		required.put("catch (APIException refused)",
				java.util.Arrays.asList("stopServer("));

		List<String> violations = new ArrayList<>();
		for (java.util.Map.Entry<String, List<String>> entry : required.entrySet()) {
			String body = methodBodyWithoutLiterals(source, entry.getKey());
			assertTrue(body != null && !body.isEmpty(),
					"could not slice the body of " + entry.getKey()
							+ " out of LocalLlmEngine.java — a guard that reads nothing reports no"
							+ " violations, so this is a failure and not a pass");
			for (String call : entry.getValue()) {
				if (!body.contains(call)) {
					violations.add(entry.getKey() + " no longer calls " + call
							+ ") — issue #445's protections are one line each at one call site, and"
							+ " dropping one restores the defect with nothing behavioural able to"
							+ " see it");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * Issue #462: the moment {@code requireListenerMayBeServed}'s fourth leg counts
	 * {@code LocalLlmEngine.CHILD_BIND_SETTLE_MS} from is the one production passes it, and no
	 * behavioural case can see that value — every test of the gate hands {@code launchedAtNanos} in
	 * itself, so it measures the gate's arithmetic and not the wiring. Measured: a fresh
	 * {@code System.nanoTime()} at the call site left {@link #theLaunchPathStillCallsEachProtection}
	 * and {@code LocalLlmServerAuthTest} green. Stamped earlier instead — in {@code startServer},
	 * ahead of the port probe — a slow prologue spends the window before the child exists, and the
	 * gate adopts the first healthy reply again, which is the defect the leg was added to close.
	 *
	 * <p>Read through {@link #methodBodyWithoutLiterals}. What each part does:
	 * <ul>
	 * <li>The stamp must be the FIRST statement of the no-argument {@code waitForServerReady}, so
	 * nothing in readiness runs ahead of it and it cannot move into the poll loop. A stamp handed in
	 * as a parameter changes the signature and leaves nothing to slice, which fails here.</li>
	 * <li>The compiled class declares ONE method of each name, and {@code startServer} calls
	 * {@code waitForServerReady()}. A review round measured why, with this rule green on both: a
	 * parameterised overload beside an untouched, uncalled no-argument method made this read a
	 * decoy, and a five-argument gate overload ignoring its last argument let the call end on the
	 * stamp while the gate was handed another. Asked of the class rather than of spellings.</li>
	 * <li>The gate is named nowhere in the file but its declaration and this body, method
	 * references included, so a readiness path under another name cannot reach it with a stamp
	 * of its own.</li>
	 * <li>The stamp is {@code final}, so a reassignment later in the body does not compile, and
	 * deleting the {@code final} to allow one fails here.</li>
	 * <li>Every {@code requireListenerMayBeServed} call must BEGIN its statement and end it on the
	 * bare local as its LAST argument, read to the statement's {@code ;} rather than the first
	 * {@code )}, since the call's other arguments contain calls of their own. Beginning it is what
	 * makes that last {@code )} the gate's own: a review round measured an outer call taking the
	 * stamp while the gate, passed to it in a lambda, was handed another. So
	 * {@code System.nanoTime()} there fails, and so do a conditional ending
	 * {@code : launchedAtNanos}, arithmetic on it, or a call wrapping it.</li>
	 * </ul>
	 *
	 * <p><b>The residue, named rather than claimed away.</b> Text cannot see reachability or
	 * identity, and a review round demonstrated the second: a call made inside an anonymous class
	 * whose own field is named {@code launchedAtNanos} satisfies every part above while handing the
	 * gate that field. The gate's own body is not read either: one counting from the earlier of its
	 * parameter and a field that starts at {@code Long.MAX_VALUE} and only {@code startServer}
	 * lowers was measured green here and in {@code LocalLlmServerAuthTest}. Nor is a second launch
	 * the stamp predates: a child relaunched inside readiness's own loop was measured green here
	 * too, its window already spent by the first. What {@code startServer} runs
	 * AROUND the call is not read: work inserted between {@code pb.start()} and it makes the stamp
	 * LATE, which lengthens the window and can cost a wait rather than opening the gate. Nor is a
	 * caller outside this class, the gate being package-private. Read this as "readiness's gate
	 * call ends on the name its first statement stamped", and no more.
	 */
	@Test
	public void theBindSettleWindowIsCountedFromTheFirstThingReadinessDoes() throws IOException {
		String source = String.join("\n", getSourceCache().get("LocalLlmEngine.java"));
		String body = methodBodyWithoutLiterals(source, "private void waitForServerReady()");
		assertTrue(body != null && !body.isEmpty(),
				"could not slice the body of waitForServerReady() out of LocalLlmEngine.java — if the"
						+ " launch stamp is now passed in, that is the refactor this guards against;"
						+ " a guard that reads nothing reports no violations, so this is a failure and"
						+ " not a pass");

		List<String> violations = new ArrayList<>();
		if (!Pattern.compile("^\\{\\s*final\\s+long\\s+launchedAtNanos\\s*=\\s*System\\s*\\.\\s*nanoTime"
				+ "\\s*\\(\\s*\\)\\s*;").matcher(body).find()) {
			violations.add("waitForServerReady() no longer opens with `final long launchedAtNanos ="
					+ " System.nanoTime();` — the settle window must be counted from the launch; this"
					+ " test's javadoc says what each wrong moment costs");
		}
		int calls = 0;
		for (Matcher m = Pattern.compile("\\brequireListenerMayBeServed\\s*\\(").matcher(body); m.find();) {
			calls++;
		}
		int counted = 0;
		for (Matcher m = Pattern.compile(
				"[;{}]\\s*requireListenerMayBeServed\\s*\\([^;]*,\\s*launchedAtNanos\\s*\\)\\s*;")
						.matcher(body); m
						.find();) {
			counted++;
		}
		if (calls == 0) {
			violations.add("waitForServerReady() no longer calls requireListenerMayBeServed — readiness"
					+ " then adopts the first healthy listener without the gate");
		}
		else if (counted != calls) {
			violations.add("waitForServerReady() calls requireListenerMayBeServed in a statement that"
					+ " does not begin with the call or does not end on the launch stamp as its last"
					+ " argument (" + counted + " of " + calls + " calls) — the"
					+ " settle window is then counted from some other moment");
		}
		for (String name : java.util.Arrays.asList("waitForServerReady", "requireListenerMayBeServed")) {
			long declared = java.util.Arrays.stream(LocalLlmEngine.class.getDeclaredMethods())
					.filter(method -> method.getName().equals(name)).count();
			if (declared != 1) {
				violations.add("LocalLlmEngine declares " + declared + " methods named " + name
						+ " — an overload is a second readiness path or a second gate, and the one"
						+ " this test reads is then not the one that runs");
			}
		}
		Pattern gateName = Pattern.compile("\\brequireListenerMayBeServed\\b");
		int named = 0;
		for (Matcher m = gateName.matcher(withoutCommentsOrLiterals(source)); m.find();) {
			named++;
		}
		int namedInReadiness = 0;
		for (Matcher m = gateName.matcher(body); m.find();) {
			namedInReadiness++;
		}
		if (named != namedInReadiness + 1) {
			violations.add("LocalLlmEngine names requireListenerMayBeServed "
					+ (named - 1 - namedInReadiness)
					+ " time(s) outside its declaration and waitForServerReady() — a gate reached from"
					+ " elsewhere is handed a stamp this test does not read");
		}
		String launch = methodBodyWithoutLiterals(source, "private void startServer(String modelPath)");
		if (launch == null
				|| !Pattern.compile("\\bwaitForServerReady\\s*\\(\\s*\\)\\s*;").matcher(launch).find()) {
			violations.add("startServer(String) no longer calls waitForServerReady() — the readiness"
					+ " this test reads is then not the one the launch runs");
		}
		assertNoViolations(violations);
	}

	/**
	 * ADR Decision 174: {@code chartsearchai.llm.threads} reaches llama-server only through the command
	 * {@code startServer} builds, and nothing behavioural sees that command — the subprocess cannot be
	 * launched in a test, and {@code LocalLlmThreadsContextTest} calls {@code currentServerCommand} and
	 * {@code recordLaunch} itself. Measured: {@code startServer} building its command with the
	 * pre-174 {@code buildServerCommand(..., getContextSize(), slotSavePath)} left that class and
	 * {@code LocalLlmServerAuthTest} green, while launching without {@code -t} and recording
	 * {@code THREADS_AUTO}, so a configured count relaunched the server on every query.
	 *
	 * <p>Read through {@link #methodBodyWithoutLiterals}. What each part does:
	 * <ul>
	 * <li>The body has ONE assignment to {@code command}, a statement beginning with
	 * {@code List<String> command = currentServerCommand(} — so that pre-174 call fails, and so
	 * does a later reassignment.</li>
	 * <li>The body names {@code buildServerCommand} nowhere — so an equivalent call passing
	 * {@code getThreads()} by hand fails too, which is the cost of reading text.</li>
	 * <li>{@code new ProcessBuilder(command)} is what is launched, and the {@code recordLaunch} call
	 * ends on {@code command} as its last argument, so what is recorded is read back from what was
	 * launched.</li>
	 * </ul>
	 *
	 * <p><b>The residue, named rather than claimed away.</b> What {@code currentServerCommand} itself
	 * builds is not read here; {@code LocalLlmThreadsContextTest} calls it. Text cannot see
	 * reachability or identity: a {@code ProcessBuilder} built from {@code command} and then handed
	 * another list, or a {@code command} the body mutates in place, satisfies every part above. Read
	 * this as "the launch names the command the setting reaches", and no more.
	 */
	@Test
	public void theLaunchPathLaunchesAndRecordsTheCurrentServerCommand() throws IOException {
		String source = String.join("\n", getSourceCache().get("LocalLlmEngine.java"));
		String launch = methodBodyWithoutLiterals(source, "private void startServer(String modelPath)");
		assertTrue(launch != null && !launch.isEmpty(),
				"could not slice the body of startServer(String) out of LocalLlmEngine.java — a guard that"
						+ " reads nothing reports no violations, so this is a failure and not a pass");

		List<String> violations = new ArrayList<>();
		int assigned = 0;
		for (Matcher m = Pattern.compile("\\bcommand\\s*=(?!=)").matcher(launch); m.find();) {
			assigned++;
		}
		if (assigned != 1 || !Pattern.compile(
				"[;{}]\\s*List\\s*<\\s*String\\s*>\\s+command\\s*=\\s*currentServerCommand\\s*\\(")
				.matcher(launch).find()) {
			violations.add("startServer(String) no longer assigns its command once, from"
					+ " currentServerCommand(...) (" + assigned + " assignment(s)) — chartsearchai.llm.threads"
					+ " then does not reach llama-server, and a configured count relaunches it on every query");
		}
		if (Pattern.compile("\\bbuildServerCommand\\b").matcher(launch).find()) {
			violations.add("startServer(String) names buildServerCommand — build the command through"
					+ " currentServerCommand, the one place the thread count is read for a launch");
		}
		if (!Pattern.compile("\\bnew\\s+ProcessBuilder\\s*\\(\\s*command\\s*\\)").matcher(launch).find()) {
			violations.add("startServer(String) no longer launches new ProcessBuilder(command)");
		}
		if (!Pattern.compile("[;{}]\\s*recordLaunch\\s*\\([^;]*,\\s*command\\s*\\)\\s*;").matcher(launch).find()) {
			violations.add("startServer(String) no longer records the launch from the command it launched"
					+ " — recordLaunch(..., command) — so the restart decision compares against another value");
		}
		assertNoViolations(violations);
	}

	/**
	 * Issue #512: the local engine's two {@code ReferenceRecords} arities must hand that value to
	 * the body builder, which is the only place the DRY sampler is decided. Nothing behavioural can
	 * see this link: {@code ReferenceRecordsReachTheEngineTest} records the value at a stub engine and
	 * {@code LocalLlmEngineTest} builds a body directly, and a real call needs the spawned server
	 * this module cannot start in a test. So an override calling the builder's narrower overload,
	 * which pins {@code ABSENT}, would keep the penalty on every request with both green.
	 *
	 * <p>Read as {@link #theLaunchPathStillCallsEachProtection} is, through
	 * {@link #methodBodyWithoutLiterals}. What each part does:
	 * <ul>
	 * <li>Each call's argument list is read up to its first closing parenthesis, and the value must
	 * be the LAST argument there, the bare parameter name straight after a comma. So the narrower
	 * overload fails, and so does a conditional rewrite ending {@code : referenceRecords)}, a cast,
	 * or any argument that itself contains a call.</li>
	 * <li>The parameter is {@code final} in both overrides and the slice is taken on that spelling,
	 * so a reassignment such as {@code referenceRecords = ReferenceRecords.ABSENT;} does not compile,
	 * and deleting the {@code final} to allow it leaves nothing to slice, which fails here. A local
	 * or lambda parameter of the same name in the method's own body does not compile either.</li>
	 * </ul>
	 *
	 * <p><b>The residue.</b> Text cannot see reachability, so a call in a branch that never runs
	 * satisfies this, as does a forwarding call whose result is discarded while a second body,
	 * built without the builder, is what gets posted. Read this as "each builder call in the two
	 * overrides is handed the parameter unchanged", and no more.
	 */
	@Test
	public void theLocalEngineSendsEachCallsReferenceRecordsToTheBodyBuilder() throws IOException {
		String source = String.join("\n", getSourceCache().get("LocalLlmEngine.java"));
		Pattern forwarded = Pattern.compile("buildRequestBody\\([^;)]*,\\s*referenceRecords\\s*\\)");

		List<String> violations = new ArrayList<>();
		for (String signature : java.util.Arrays.asList(
				"public synchronized InferenceResult infer(String systemPrompt, String userMessage,\n"
						+ "\t\t\tint timeoutSeconds, final ReferenceRecords referenceRecords)",
				"public synchronized InferenceResult inferStreaming(String systemPrompt, String userMessage,\n"
						+ "\t\t\tint timeoutSeconds, Consumer<String> tokenConsumer, String cacheScope, "
						+ "String cacheSeed,\n\t\t\tfinal ReferenceRecords referenceRecords, CancellationSignal cancellation)")) {
			String body = methodBodyWithoutLiterals(source, signature);
			assertTrue(body != null && !body.isEmpty(),
					"could not slice the body of " + signature + " out of LocalLlmEngine.java — if its"
							+ " referenceRecords is no longer final, restore that: it is what makes a"
							+ " reassignment fail to compile. A guard that reads nothing reports no"
							+ " violations, so this is a failure and not a pass");
			int calls = body.split("buildRequestBody\\(", -1).length - 1;
			int forwarding = 0;
			for (Matcher m = forwarded.matcher(body); m.find();) {
				forwarding++;
			}
			if (calls == 0 || forwarding != calls) {
				violations.add(signature.replaceAll("\\s+", " ") + " builds its request without"
						+ " handing the body builder its referenceRecords (" + forwarding + " of " + calls
						+ " calls) — the DRY sampler is then sent whatever the prompt carries");
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * The body of the method whose declaration is {@code signature}, with comments and string and
	 * character literals blanked. Literals go because a class-wide version of
	 * {@link #theLaunchPathStillCallsEachProtection} was satisfied by a log line that merely
	 * spelled a call; the body slice goes because a name that also has a declaration in the file is
	 * otherwise present whether or not anything invokes it. Returns null when the signature is not
	 * found, which the caller treats as a failure.
	 */
	private static String methodBodyWithoutLiterals(String source, String signature) {
		// Strip FIRST, then slice. endOfBody counts braces over whatever it is given, so slicing
		// raw source let one unbalanced '{' in a comment run the slice to the end of the class —
		// measured, and every needle was then satisfied by the DECLARATIONS below, which is the
		// vacuity this method exists to remove.
		String stripped = withoutCommentsOrLiterals(source);
		int at = stripped.indexOf(signature);
		if (at < 0) {
			return null;
		}
		int open = stripped.indexOf('{', at + signature.length());
		if (open < 0) {
			return null;
		}
		int close = endOfBody(stripped, open);
		// The slice must have CLOSED: endOfBody returns the input's length when the braces never
		// balance, which is the runaway above, and a body running to the end of the file is a
		// failure to slice rather than a body.
		return close >= stripped.length() ? null : stripped.substring(open, close);
	}

	/**
	 * {@code source} with comments dropped and string and character literals blanked — the text
	 * {@link #methodBodyWithoutLiterals} slices, for a caller that must read the whole file.
	 */
	private static String withoutCommentsOrLiterals(String source) {
		return String.join("\n", codeLines(java.util.Arrays.asList(source.split("\n", -1))))
				.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"", "\"\"")
				.replaceAll("'(?:\\\\.|[^'\\\\])*'", "''");
	}

	/**
	 * Only ONE client talks to the local server, so only one place decides that it is not
	 * proxy-routable. A review round measured the residue: a SECOND
	 * {@code HttpClient.newBuilder()} built without {@code .proxy(...)} and used for the
	 * production {@code /health} request passed a full {@code clean install} with every guard
	 * silent, because {@link #everyLocalServerRequestCarriesTheModulesKey} reads request
	 * construction and nothing read client construction. A proxied client sends this module's own
	 * key, and its patients' charts, wherever the proxy points — see
	 * {@code LocalLlmEngine.getHttpClient}.
	 *
	 * <p>{@code RemoteLlmEngine} is excluded because its endpoint is the operator's own and is
	 * MEANT to leave the host, and {@code LlmEndpointTestSupport} because it is the opt-in suites'
	 * client for a server the tester started. {@code HubProfileService} and
	 * {@code HttpHubStreamTransport} also address an operator-configured remote peer.
	 */
	@Test
	public void onlyOneClientTalksToTheLocalServer() throws IOException {
		Pattern construction =
				Pattern.compile("HttpClient\\s*\\.\\s*(newBuilder|newHttpClient)\\s*\\(");
		assertNoViolations(scanForPattern(
				localServerSources(), construction,
				"LocalLlmEngine.java|RemoteLlmEngine.java|LlmEndpointTestSupport.java"
						+ "|HubProfileService.java|HttpHubStreamTransport.java"
						+ "|ArchitectureGuardTest.java",
				"Should reach the local server through LocalLlmEngine.getHttpClient(), which is "
						+ "built with NO_PROXY, instead of constructing another HttpClient"));

		// And LocalLlmEngine itself may build exactly ONE, which is getHttpClient's. Excluding the
		// file wholesale is what the scan above must do — that method has to construct a client —
		// and a review round measured that a SECOND construction inside it is then invisible.
		// Counted over the file's code JOINED, for scanForPattern's reason: fed one line at a time
		// this missed a construction whose receiver sat on its own line, which was measured to pass
		// the full api suite while sending the key and the chart through a configured proxy.
		int built = 0;
		Matcher constructions = construction.matcher(
				String.join("\n", codeLines(getSourceCache().get("LocalLlmEngine.java"))));
		while (constructions.find()) {
			built++;
		}
		assertEquals(1, built,
				"LocalLlmEngine must build exactly one HttpClient — getHttpClient()'s, the only "
						+ "one carrying NO_PROXY. A second would send this module's key and its "
						+ "patients' charts wherever a configured proxy points, and the scan above "
						+ "cannot see it because this file is its legitimate home");
	}

	/**
	 * And nothing else spells the local server's loopback address, because a hand-built URL is how
	 * a request comes to bypass {@link LlamaServerEndpoint} without looking like it does — the
	 * form {@code slotAction} carried before #445. The endpoint class is the one home.
	 *
	 * <p>Its false positive is a loopback server that is not this one: the rule reads an ADDRESS,
	 * and an address cannot say which listener answers it. {@code ModelDownloadIntegrityTest}
	 * (Decision 106) stands one up as a stand-in for {@code huggingface.co} and hands its URL to
	 * {@code /bin/sh}, so no client of this module ever reads it; it is excluded by name rather
	 * than left to build the same string out of {@code getHostString()}, which would hide a real
	 * bypass written that way from every file at once. The cost of the exemption is that a
	 * hand-built local-server URL written in THAT file is invisible here.
	 * {@code EntrypointRetrievalWiringTest} is excluded for the same reason and at the same cost: its
	 * weights-status case (#467) stands up the same kind of origin and hands its URL to the whole
	 * entrypoint through a manifest fixture. {@code HttpHubStreamTransportTest} and
	 * {@code HubClinicalAnswerProviderHttpTest} similarly serve a test Hub, not the local inference subprocess.
	 */
	@Test
	public void theLocalServerAddressIsSpelledInOnePlace() throws IOException {
		assertNoViolations(scanForPattern(
				localServerSources(),
				Pattern.compile("\"http://127\\.0\\.0\\.1:"),
				// No production exclusion: LlamaServerEndpoint builds its URLs from LOOPBACK_HOST
				// and spells this literal nowhere, so excluding it would only weaken the scan.
				"ArchitectureGuardTest.java|ModelDownloadIntegrityTest.java|EntrypointRetrievalWiringTest.java"
						+ "|HttpHubStreamTransportTest.java|HubClinicalAnswerProviderHttpTest.java",
				"Should take the URL from LlamaServerEndpoint (completionsUrl/healthUrl/"
						+ "propsUrl/slotUrl) instead of spelling the loopback address"));
	}

	/**
	 * And no DIALECT reaches an HTTP client or request around the two rules above. Both are written
	 * against the RECEIVER text — {@code HttpClient.} and {@code HttpRequest.} — and a review round
	 * measured two ways to write the same code without it, each of which left the full api suite
	 * green: a static import ({@code import static java.net.http.HttpClient.newHttpClient;}, then a
	 * bare {@code newHttpClient()}), and the legacy {@code HttpURLConnection} stack reached through
	 * {@code new URL(…).openConnection()}, which spells neither type name NOR an address and so is
	 * not covered by the loopback rule either. Both send no credential and honour the default
	 * {@code ProxySelector}, which is the pair of defects #445 exists to close.
	 *
	 * <p>It is a SEPARATE rule rather than an alternation bolted onto those two, because a bare
	 * {@code newBuilder(} is ambiguous by name — {@code HttpClient} and {@code HttpRequest} both
	 * declare one — so neither of their messages could tell a reader what they had actually done.
	 * This one names the dialect instead.
	 *
	 * <p><b>Its exclusions are NARROWER than theirs, and deliberately so.</b>
	 * {@code RemoteLlmEngine} addresses the operator's own endpoint and
	 * {@code LlmEndpointTestSupport} is the opt-in suites' client, so both may write these shapes;
	 * {@code LlamaServerEndpoint} may not, and is NOT excluded. It is the one home for a
	 * local-server REQUEST, which is why the rule beside this one exempts it — but it builds no
	 * client at all, receiving one as a parameter precisely so that
	 * {@code LocalLlmEngine.getHttpClient}'s remains the only one. A review round measured what
	 * borrowing the other rule's list cost: a static-imported {@code newHttpClient()} written in
	 * that file passed every rule, in the very file the client rule refuses to exempt.
	 *
	 * <p>Calibrated before it was written, which a scan for a shape nothing writes needs: with the
	 * exclusions disabled the pattern found exactly one occurrence over both trees at the commit
	 * that added it — this rule's own violation message, a string literal, which {@link #codeLines}
	 * keeps by design — so it REPORTS none, and each alternative below reddens it in both trees.
	 *
	 * <p><b>The residue, named rather than claimed away.</b> No text rule can enumerate every way
	 * to open a socket, and three more were measured to pass this one: a hand-written
	 * {@code java.net.Socket} speaking HTTP (which cannot be banned here — the port probe in
	 * {@code LocalLlmEngine} legitimately opens one), a third-party client already on both modules'
	 * compile classpath through {@code openmrs-api}, and reflection onto the JDK factory. What this
	 * rule does is make the two SHORTEST ways to write the defect fail the build; it does not make
	 * the defect unwriteable.
	 *
	 * <p>Its false positives all fail CLOSED, and there are two kinds. The three receiver-form
	 * alternatives — {@code openConnection}, {@code openStream} and the {@code HttpURLConnection}
	 * type — carry no lookbehind, because those calls are always made on a receiver, so each also
	 * reports on a receiver that is not a URL; that costs a rename. And because the scan joins
	 * lines, a receiver whose DOT ends the line reports too, which costs a reformat rather than a
	 * rename and is the one such positive this file itself can produce, its two compliant
	 * {@code HttpRequest.newBuilder()} calls being the reason it may not be excluded from the
	 * lookbehind-guarded alternatives either.
	 */
	@Test
	public void noDialectReachesTheLocalServerAroundThoseRules() throws IOException {
		assertNoViolations(scanForPattern(
				localServerSources(),
				// A bare factory call, so not preceded by a dot (a receiver the rules above read)
				// or a word character (some other method whose name ends in one of these).
				Pattern.compile("(?<![.\\w])(newHttpClient|newBuilder)\\s*\\("
						+ "|\\bHttpURLConnection\\b|\\bopenConnection\\s*\\("
						// openStream() IS openConnection().getInputStream(), and is enough on its
						// own for an unkeyed GET of the local server's /health.
						+ "|\\bopenStream\\s*\\("),
				"RemoteLlmEngine.java|LlmEndpointTestSupport.java|ArchitectureGuardTest.java",
				"Should reach the local server through LlamaServerEndpoint.request() and "
						+ "LocalLlmEngine.getHttpClient(), instead of a statically imported factory "
						+ "or the HttpURLConnection stack — both of which carry no credential and "
						+ "honour the default ProxySelector"));
	}

	/**
	 * No file should reimplement cosine similarity. The canonical
	 * implementation is in ChartSearchAiUtils.cosineSimilarity().
	 * Reimplementations typically contain {@code dot +=} and
	 * {@code na +=} or {@code normA +=} in the same method.
	 */
	@Test
	public void noReimplementedCosineSimilarity() throws IOException {
		// Detect the common reimplementation pattern: a loop body that
		// computes dot product and norms.
		Pattern pattern = Pattern.compile(
				"dot\\s*\\+=\\s*[ab]\\[");
		List<String> violations = scanForPattern(
				getSourceCache(), pattern,
				"ChartSearchAiConstants.java|ChartSearchAiUtils.java",
				"Should use ChartSearchAiUtils.cosineSimilarity() "
				+ "instead of reimplementing the formula");
		assertNoViolations(violations);
	}

	/**
	 * Body readers that reach the whole response without passing a ceiling, and the wildcard
	 * imports that would let one be written without its class name. A SET because the gap is
	 * always what nobody thought of: the first version named {@code BodyHandlers.ofString} alone
	 * and {@code ofByteArray} passed it; the second was defeated by {@code BodySubscribers.ofString}
	 * in a lambda handler and by a wildcard static import, both measured buffering a whole 5 MB
	 * body with this rule green.
	 *
	 * <p>Declared BEFORE the rule's own javadoc deliberately. Inserted after it, a second doc
	 * comment takes that javadoc for itself and leaves the rule undocumented — which is what
	 * happened here once, silently, through a compile and a green suite.</p>
	 */
	private static final List<String> BUFFERING_BODY_READERS = java.util.Arrays.asList(
			"BodyHandlers.ofString", "BodyHandlers.ofByteArray", "BodyHandlers.ofFile",
			"BodyHandlers.ofByteArrayConsumer", "BodyHandlers.ofLines",
			"BodySubscribers.ofString", "BodySubscribers.ofByteArray", "BodySubscribers.ofLines",
			"BodyHandlers.*", "BodySubscribers.*");

	/**
	 * Issue #446: the endpoint {@code chartsearchai.llm.remote.endpointUrl} names is an untrusted
	 * network peer, so no read of its response body may reach the whole of it without passing a
	 * ceiling. This asks the NAME question only — does a production source spell a reader that
	 * buffers the lot — over the file's code with comments stripped and whitespace removed,
	 * because per line a wrapped {@code BodyHandlers\n.ofString(} was measured passing silently.
	 *
	 * <p><b>It also asks that each {@code response.body()} sit behind a named bounded reader, and
	 * that half is DEFENCE IN DEPTH rather than the answer.</b> As the answer it failed: a rule
	 * matching the reader's name in front of the call was defeated six ways. Reading the file
	 * dense and walking the whole tree closed two of them, measured — a wrapped read and a
	 * helper in another file both redden now. The other four do not close: a renamed reference,
	 * the exempt file hosting the read, a same-named production method
	 * ({@code LlmResponseParser.parseStreamingResponse} satisfies "preceded by
	 * {@code parseStreamingResponse(}" while removing the ceiling), and a ceiling left in place
	 * with its limit set to {@code Long.MAX_VALUE}, which no text match of any kind can see.
	 * {@link RemoteLlmEngineResponseSizeBoundTest} catches every one of those, by driving each
	 * entry point against a real hostile peer — measured, one at a time. What it cannot catch is
	 * a read on a path it does not drive, and that is the one thing this half adds: a NEW read
	 * site, spelled plainly, before any test exists for it. Read it as "a new read must sit
	 * behind a named reader", never as an answer to where the bytes actually go.</p>
	 *
	 * <p><b>Residue.</b> A buffering reader spelled in a way this list does not carry passes,
	 * and so does a new read reached through a reference named anything but {@code response};
	 * the behavioural suite is what catches those, on every path that suite drives. A new read
	 * that is BOTH differently named AND on a path nobody drives is covered by neither. The
	 * scan is keyed on the simple file name, so two production classes sharing one would leave
	 * a file unread — there are none today — and it
	 * walks {@code api} only, which is where every HTTP client in this module lives.</p>
	 */
	@Test
	public void noProductionSourceBuffersAWholeRemoteResponse() throws IOException {
		// Scoped to PRODUCTION sources by its own walk: getSourceCache() covers src/test too,
		// where LlmEndpointTestSupport legitimately reads a body it asked a live endpoint for.
		Path main = SRC_ROOT.resolve("src/main/java");
		assertTrue(Files.exists(main),
				"precondition: no production source tree under " + SRC_ROOT + ", so this rule "
						+ "would scan nothing and report no violations — it fails instead");

		// Closing a body unread reads nothing, so `response.body().close()` passes (#620); chartsearchai#627
		// proposes enforcing the ceiling structurally instead of by this text match.
		Pattern unbounded = Pattern.compile("(?<!readBoundedBody\\()(?<!readTruncatedErrorBody\\()"
				+ "(?<!parseStreamingResponse\\()(?<!newBoundedResponseStream\\()response\\.body\\(\\)(?!\\.close\\(\\);)");
		List<String> violations = new ArrayList<>();
		List<String> scanned = new ArrayList<>();
		java.util.Map<String, String> dense = new java.util.LinkedHashMap<>();
		Files.walkFileTree(main, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
					throws IOException {
				if (file.toString().endsWith(".java")) {
					// Read HERE rather than fetched back out of getSourceCache(), which is keyed
					// on the simple name over src/test as well: this rule is about production,
					// and a cache hit is not a promise about which tree it came from. Comments
					// are stripped by the shared codeLines() — hand-rolled here, this rule was
					// measured reddening on an ordinary trailing comment that named a reader.
					scanned.add(file.getFileName().toString());
					dense.put(file.getFileName().toString(),
							String.join("", codeLines(Files.readAllLines(file,
									StandardCharsets.UTF_8))).replaceAll("\\s+", ""));
				}
				return FileVisitResult.CONTINUE;
			}
		});
		// The right-tree canary. Existence of the directory is NOT equivalent: the sibling omod
		// module carries the same package path, so a root pointed there passes the check above
		// and this rule then scans a tree with no engine in it and reports nothing.
		assertTrue(scanned.contains("RemoteLlmEngine.java"),
				"precondition: RemoteLlmEngine.java was not among the " + scanned.size()
						+ " production sources walked, so this rule is looking at the wrong tree");

		for (java.util.Map.Entry<String, String> source : dense.entrySet()) {
			if ("LocalLlmEngine.java".equals(source.getKey())) {
				// Exempt deliberately: its peer is this module's own subprocess at a hardcoded
				// 127.0.0.1, never an address an operator supplies, so #446's threat does not
				// reach it. Named here so the exclusion is reviewable rather than merely absent.
				continue;
			}
			if (unbounded.matcher(source.getValue()).find()) {
				violations.add(source.getKey() + " — a remote response body must be read through "
						+ "readBoundedBody, parseStreamingResponse, readTruncatedErrorBody or BoundedResponseStream "
						+ "(issue #446). If this peer is NOT an operator-configurable address, "
						+ "exempt the file in this rule and say why, as LocalLlmEngine.java is.");
			}
			for (String buffering : BUFFERING_BODY_READERS) {
				if (source.getValue().contains(buffering)) {
					violations.add(source.getKey() + " — " + buffering + " reaches the whole "
							+ "response body without passing the ceiling. Read an InputStream "
							+ "under one instead (issue #446); if this peer is NOT an "
							+ "operator-configurable address, exempt the file in this rule and "
							+ "say why, as LocalLlmEngine.java is.");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * The injected-finding POPULATION is selected in one method. Issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/397">#397</a> folded
	 * two character-for-character copies of that selection into
	 * {@code ChartSearchAiUtils.safetyFindingMappings}, and until this rule existed the coupling was
	 * held by a javadoc sentence alone: a third site re-inlining the type test breaks nothing the
	 * day it is written — the spellings are equal — which is the hazard
	 * {@code ActiveOrderInteractionPhraseTest} records for
	 * {@code DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE}. The divergence arrives later, as
	 * a prompt asking for an enumeration of one population while {@code findingCitations} counts
	 * another.
	 *
	 * <p><b>Two homes, not one, and the second is a different question.</b>
	 * {@code safetyFindingMappings} SELECTS the population; {@code referenceGroup} asks which
	 * of three types is reference material, off a bare type string with no mapping in sight, and
	 * {@code ChartSearchAiReferenceGroupTest} is what binds it. Naming both is what lets this rule
	 * be spelled as "nowhere else" rather than as a file exclusion.
	 *
	 * <p><b>What it catches, measured by writing each shape into a third class in
	 * {@code api/src/main} and reading this case's own failures (2026-09-09, twelve shapes, all
	 * twelve reported):</b> the constant or its literal value {@code "safety_finding"} as the
	 * receiver of {@code equals} or {@code equalsIgnoreCase} — including the arrangement the
	 * production spellings themselves use, one of which wraps across a line — and the same token
	 * ANYWHERE in such a call's argument list. The rule keys on the METHOD NAME, so whatever
	 * qualifies it is out of the picture: the shapes measured were {@code java.util.Objects.equals}
	 * in BOTH argument orders, a {@code StringUtils.equals}-shaped two-argument helper, a fully
	 * qualified constant as the sole argument, and
	 * {@code Objects.equals(mapping.getResourceType(), CONST)} — an argument carrying parentheses of
	 * its own, which is what a positional pattern cannot read past. The
	 * null-safe respellings are the ones worth reaching, because a maintainer writing a third
	 * selection site reaches for them rather than for the constant-first receiver trick production
	 * uses, and this module already writes {@code Objects.equals} in {@code api/src/main}. It does
	 * not matter whether the comparison reads {@code getResourceType()} directly, so a re-inline
	 * through a local holding the type is caught too.
	 *
	 * <p><b>What it does NOT catch. This list is not exhaustive and the shapes on it are UNCAUGHT
	 * rather than covered elsewhere</b> — measured in the same run: {@code contains},
	 * {@code startsWith}, a reference comparison ({@code type == CONST}) against the interned
	 * constant, a {@code switch} whose {@code case} label is the constant, and a comparison moved
	 * into a helper of another name ({@code sameType(type, CONST)}) all pass this rule silently. A
	 * re-collection through {@code referenceGroup} against {@code REFERENCE_GROUP_REFERENCE} passes
	 * too, and that one is out of reach by design — it selects THREE types and is a wider
	 * population, not this one respelled.
	 *
	 * <p><b>And the scope is {@code api/src/main/java}.</b> The omod is unreached (it builds no
	 * mappings today, the same disclosure
	 * {@link #theProvenanceCarryingMappingConstructorHasOneCaller} carries). The test tree is out of
	 * scope because a copy there cannot move the coupling this rule protects — a test file selects
	 * findings for its own assertion and reaches neither the prompt nor {@code findingCitations}.
	 * <b>That is not the same as saying the tree is funnelled through one matcher: it is not.</b>
	 * {@code DrugReferenceChartTestSupport.injectedFindings} is the matcher the tree is MEANT to use, and
	 * several test files besides it still spell the type test themselves; its own javadoc names that
	 * residue and the different hazard it carries, in the shape
	 * {@code DrugReferenceChartTestSupport.injectedActiveOrders} uses for its own.
	 *
	 * <p><b>It reads COMMENTS as well as code</b>, so a javadoc that quotes the predicate outside
	 * those two bodies reddens this case. That direction is a false positive rather than a silent
	 * pass, and it is the deliberate choice: comment-stripping is what defeated the earlier
	 * source-text form of {@link #theProvenanceCarryingMappingConstructorHasOneCaller}, eating the
	 * tail of any line holding {@code //} inside a string literal.
	 *
	 * <p>Both canaries fail on an empty discovery, because a rule that finds nothing forbids
	 * nothing: the walk must have read {@code ChartSearchAiUtils.java}, both named signatures must
	 * still be declared there, and <b>each of the two bodies must itself contain a match</b> — that
	 * last is what stops a rewrite of a production spelling from disarming the rule instead of
	 * reddening it. Measured: narrowing the receiver arm off the production spelling reddens on that
	 * precondition, and dropping either name from the allow-list reddens with the named method's own
	 * spelling reported as the violation.
	 *
	 * <p><b>What the two bodies keep honest is ONE alternative of ONE shape, and that is stated at
	 * the granularity it was measured at rather than as "the receiver shape".</b> Both spell
	 * {@code ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(}, so the precondition above
	 * holds the reading to the QUALIFIED-CONSTANT receiver and to nothing else, and <b>any narrowing
	 * the two bodies still satisfy passes both preconditions</b>. Measured 2026-09-09, one mutation
	 * per run, each leaving this case GREEN: deleting the {@code "safety_finding"} literal arm from
	 * {@link #FINDING_TYPE_TOKEN}, the one home both readings are built from; replacing
	 * {@code equals(?:IgnoreCase)?} with {@code equals} in the receiver pattern and in
	 * {@link #EQUALS_CALL}, which are two copies of THAT fragment; and
	 * narrowing the receiver pattern to require the {@code ChartSearchAiConstants.} qualifier, after
	 * which the reading sees neither a static-imported
	 * {@code RESOURCE_TYPE_SAFETY_FINDING.equals(t)} nor {@code "safety_finding".equals(t)}. The
	 * literal arm is the live one of the three: the root {@code CLAUDE.md} carries a rule against
	 * testing a {@code resourceType} against a named type at all (issue #122), which exists because
	 * such tests do get written. Deleting the {@link #EQUALS_CALL} half of
	 * {@link #findingTypeTests} leaves this green too — neither production spelling puts the constant
	 * in an {@code equals} ARGUMENT list — and silently gives up every argument-side shape above, the
	 * {@code Objects.equals} ones included. <b>Trim nothing here on the strength of the build staying
	 * green after it.</b>
	 */
	@Test
	public void theFindingPopulationIsSelectedInOneMethod() throws IOException {
		Path main = SRC_ROOT.resolve("src/main/java");
		assertTrue(Files.exists(main),
				"precondition: no production sources at " + main + " — this rule would forbid nothing");
		final Path root = main;
		final java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
		Files.walkFileTree(main, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				if (file.toString().endsWith(".java")) {
					sources.put(root.relativize(file).toString().replace('\\', '/'),
							new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
				}
				return FileVisitResult.CONTINUE;
			}
		});
		String utils = sources.get(FINDING_TYPE_TEST_HOME_FILE);
		assertTrue(utils != null,
				"precondition: the walk of " + main + " did not find " + FINDING_TYPE_TEST_HOME_FILE
						+ ", so it is reading the wrong tree, or the class moved package and this "
						+ "rule's allow-list no longer resolves — either way every violation below "
						+ "would be invisible");
		List<int[]> allowed = new ArrayList<>();
		for (String signature : FINDING_TYPE_TEST_HOMES) {
			int start = utils.indexOf(signature);
			assertTrue(start >= 0,
					"precondition: ChartSearchAiUtils no longer declares \"" + signature + "\" — this "
							+ "rule's allow-list is keyed on that signature, so it would report the "
							+ "method's own spelling as the violation");
			int[] region = new int[] { start, endOfBody(utils, start + signature.length() - 1) };
			assertTrue(!findingTypeTests(utils.substring(region[0], region[1])).isEmpty(),
					"precondition: \"" + signature + "\" no longer spells the type test in a shape this "
							+ "rule can see, so the rule has been disarmed rather than satisfied");
			allowed.add(region);
		}
		List<String> violations = new ArrayList<>();
		for (java.util.Map.Entry<String, String> entry : sources.entrySet()) {
			String source = entry.getValue();
			for (int[] test : findingTypeTests(source)) {
				boolean home = FINDING_TYPE_TEST_HOME_FILE.equals(entry.getKey())
						&& insideAnyOf(test[0], allowed);
				if (!home) {
					String quoted = source.substring(test[0], test[1]).replace("\n", " ");
					violations.add(entry.getKey() + ":"
							+ lineOf(source, test[0])
							+ " — the injected-finding population is selected by "
							+ "ChartSearchAiUtils.safetyFindingMappings and nowhere else (issue #397); "
							+ "call it instead of respelling the type test\n    "
							+ (quoted.length() > 160 ? quoted.substring(0, 160) + "…" : quoted));
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * Every place {@code source} tests a resource type against the safety-finding type, as
	 * {@code {start, end}} offsets — the ONE reading of that question in this class, so a canary
	 * cannot be satisfied by a shape the rule itself does not look for.
	 *
	 * <p>Two shapes, and the second is read rather than matched. The token as the RECEIVER of
	 * {@code equals}/{@code equalsIgnoreCase} is a token sequence and stays a pattern. The token as
	 * an ARGUMENT is not: it can sit at any position of the list, behind any depth of qualifier, and
	 * beside arguments carrying parentheses of their own ({@code mapping.getResourceType()}), so the
	 * list is read to its matching close paren and searched whole. That is what reaches both
	 * argument orders of {@code Objects.equals} with one rule instead of one alternation per order.
	 *
	 * <p><b>The paren count is naive in the same way {@link #endOfBody}'s brace count is</b> — it
	 * knows nothing of strings, chars or comments — and it has THREE outcomes, of which TWO are
	 * silent. A {@code )} inside a literal ahead of the token ends the list early and truncates the
	 * span, hiding a token that sits after it. A {@code (} inside a literal runs the list past its
	 * real end, and in the ordinary case that means past the end of the FILE: {@link #endOfArguments}
	 * returns -1 and {@link #findingTypeTests} discards the call outright, which is the strongest
	 * fail-open path here — a real type test carrying one such literal leaves the rule altogether.
	 * It becomes loud only where a later net-extra {@code )} in the same file brings the depth back
	 * to zero, reporting a token that is not in the argument list at all.
	 *
	 * <p><b>Measured 2026-09-09 by putting each shape to this reading on its own: all four are
	 * MISSED</b> — {@code Objects.equals(t + ")", CONST)}, {@code Objects.equals(t + "(", CONST)},
	 * {@code Objects.equals(t.replace(')', ' '), CONST)} and
	 * {@code Objects.equals(t.substring(t.indexOf('(') + 1), CONST)} — with the loud outcome
	 * reproduced only by putting a net-extra {@code )} later in the same source, which then reported
	 * a token sitting outside the real argument list. The last two are ordinary Java and not a stray:
	 * a genuine type test whose argument carries a paren-bearing sub-expression escapes a rule whose
	 * whole purpose is to forbid it. <b>What makes that tolerable
	 * is the tree and not the parser</b> — the same run read 107 {@code equals}-shaped calls across
	 * the 68 java files of {@code api/src/main}, none of them returning -1, the longest span 93
	 * characters and none crossing more than two lines.
	 */
	private static List<int[]> findingTypeTests(String source) {
		List<int[]> found = new ArrayList<>();
		Matcher receiver = FINDING_TYPE_TEST_RECEIVER.matcher(source);
		while (receiver.find()) {
			found.add(new int[] { receiver.start(), receiver.end() });
		}
		Matcher call = EQUALS_CALL.matcher(source);
		while (call.find()) {
			int close = endOfArguments(source, call.end() - 1);
			if (close < 0) {
				continue;
			}
			if (FINDING_TYPE_TOKEN.matcher(source.substring(call.end(), close)).find()) {
				found.add(new int[] { call.start(), close + 1 });
			}
		}
		java.util.Collections.sort(found, new java.util.Comparator<int[]>() {
			@Override
			public int compare(int[] left, int[] right) {
				return Integer.compare(left[0], right[0]);
			}
		});
		return found;
	}

	/** The index of the paren closing the argument list that opens at {@code openParen}, or -1 where
	 *  the source runs out first — the caveats are {@link #findingTypeTests}'. */
	private static int endOfArguments(String source, int openParen) {
		int depth = 0;
		for (int i = openParen; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth == 0) {
					return i;
				}
			}
		}
		return -1;
	}

	/** Whether {@code offset} falls inside any of {@code regions}, each a {@code {start, end}} pair
	 *  with the end EXCLUSIVE, as {@link #endOfBody} returns it. */
	private static boolean insideAnyOf(int offset, List<int[]> regions) {
		for (int[] region : regions) {
			if (offset >= region[0] && offset < region[1]) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The dataset helpers (inferResourceType, stripDatasetPrefixAndDate,
	 * DATASET_PREFIXES) should only exist in TestDatasetHelper. Any other
	 * test file defining these is duplicating shared logic.
	 */
	@Test
	public void noDuplicatedDatasetHelpers() throws IOException {
		Pattern pattern = Pattern.compile(
				"(private|static).*(inferResourceType|stripDatasetPrefixAndDate"
				+ "|DATASET_PREFIXES|DATE_PREFIX_PATTERN)");
		List<String> violations = scanForPattern(
				getSourceCache(), pattern,
				"TestDatasetHelper.java|ArchitectureGuardTest.java",
				"Should use TestDatasetHelper instead of duplicating dataset helpers");
		// Allow the thin delegates in LlmInferenceServiceTest
		List<String> filtered = new ArrayList<>();
		for (String v : violations) {
			// Thin delegate pattern: "return TestDatasetHelper.xxx"
			if (v.contains("return TestDatasetHelper.")) {
				continue;
			}
			filtered.add(v);
		}
		assertNoViolations(filtered);
	}

	/**
	 * The FULL_PATIENT_DATASET and SECOND_PATIENT_DATASET arrays should
	 * only be defined in TestDatasetHelper. Other test files should
	 * reference TestDatasetHelper's copy, not define their own.
	 */
	@Test
	public void noDuplicatedDatasetArrays() throws IOException {
		// Match array declarations containing dataset record literals
		// (lines starting with /* [ and containing "Clinical observation:"
		// or similar). A file defining 10+ such lines is duplicating the
		// dataset.
		// This rule walks its own directory instead of getSourceCache(), so the preconditions there do
		// not cover it — and a silent `return` on a missing directory is the same fail-open one rule
		// along: a wrong or moved source root leaves it reporting no violations forever. Measured
		// under a forced-wrong apiRoot(), this was the ONE rule of the five that stayed green.
		Path testDir = SRC_ROOT.resolve(
				"src/test/java/org/openmrs/module/chartsearchai");
		org.junit.jupiter.api.Assertions.assertTrue(Files.exists(testDir),
				"precondition: the test source directory was not found under " + SRC_ROOT + ", so this "
						+ "rule would scan nothing and report no violations — it fails instead");
		List<String> violations = new ArrayList<>();
		// The right-tree canary, matching the second precondition in getSourceCache(). Existence alone
		// is NOT equivalent to it: the sibling omod module carries the same package path, so a root
		// pointed there passes the existence check and this rule scans the wrong tree and reports no
		// violations — measured, that mutation reddens the four cache-reading rules and left this one
		// green.
		final List<String> scanned = new ArrayList<>();
		Files.walkFileTree(testDir, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
					throws IOException {
				if (!file.toString().endsWith(".java")) {
					return FileVisitResult.CONTINUE;
				}
				String name = file.getFileName().toString();
				scanned.add(name);
				if ("TestDatasetHelper.java".equals(name)
						|| "ArchitectureGuardTest.java".equals(name)) {
					return FileVisitResult.CONTINUE;
				}
				List<String> lines = Files.readAllLines(file);
				int datasetLines = 0;
				for (String line : lines) {
					if (line.contains("/* [") && (
							line.contains("Clinical observation:")
							|| line.contains("Medication prescription:")
							|| line.contains("Medical condition:")
							|| line.contains("Patient allergy:")
							|| line.contains("Program enrollment:"))) {
						datasetLines++;
					}
				}
				if (datasetLines > 5) {
					violations.add(file.getFileName() + ": contains "
							+ datasetLines + " inline dataset records. "
							+ "Use TestDatasetHelper.FULL_PATIENT_DATASET instead.");
				}
				return FileVisitResult.CONTINUE;
			}
		});
		org.junit.jupiter.api.Assertions.assertTrue(scanned.contains("TestDatasetHelper.java"),
				"precondition: the scan under " + testDir + " did not see TestDatasetHelper.java, so it "
						+ "is reading the wrong tree — a wrong root that happens to carry this package "
						+ "path scans SOMETHING and this rule then reports no violations");
		assertNoViolations(violations);
	}

	/**
	 * {@code ClassCodeFidelityCheck} must reach citation markers through
	 * {@code ChartSearchAiUtils.citedIndexes} and carry no marker dialect of its own. Since issue
	 * #338 it asks whether a marker sits inside a class-code parenthetical, and CLAUDE.md's rule for
	 * that question is that {@code ChartSearchAiUtils.INLINE_CITATION} is the single parsing pattern,
	 * reached through that shared decode step; the one production site that keeps its own matcher
	 * does so because it needs each marker's text OFFSET, which this check does not.
	 *
	 * <p>Nothing behavioural can pin it: a private bracket pattern, a hand-rolled {@code charAt}
	 * walk, or {@code INLINE_CITATION.matcher(...)} used directly all answer identically on every
	 * case in {@code ClassCodeFidelityTest}, so the whole suite stays green on exactly the regression
	 * the rule exists to prevent — the same reason {@link #noDirectGetEmbeddingPrefixCalls} exists
	 * for a visibility the compiler already enforces.
	 *
	 * <p><b>Stated POSITIVELY, because forbidding spellings was measured not to work.</b> The first
	 * version asked only for one compiled {@code Pattern} and no {@code \\[} literal, and three of
	 * four ordinary relocations walked through it with the build green — a nested class assembling
	 * the brackets by concatenation, a {@code charAt}/{@code isDigit} scan with no regex at all, and
	 * {@code INLINE_CITATION.matcher} used directly (only a plain single-line
	 * {@code Pattern.compile} was caught). What closes the other three is the first assertion below:
	 * the decode step must be CALLED. The two negatives stay as defence in depth.
	 *
	 * <p>It reads SOURCE TEXT, so it asks that the call be present and not that its result be used:
	 * a dialect written BESIDE a retained {@code citedIndexes} call is out of its reach, and no
	 * behavioural case sees that either. Named rather than papered over — the residue is what a
	 * later rule would have to close.
	 *
	 * <p>It reads the file itself rather than going through {@link #scanForPattern}, which reports
	 * per-line matches across the whole tree: this rule needs a COUNT, one file, and a positive
	 * assertion, none of which that helper expresses. It strips comments through {@link #codeLines}
	 * rather than borrowing that helper's whole-line skip, so a maintainer may record the rejected
	 * alternative in this class's own javadoc — which ADR Decision 59 spells character for
	 * character — without breaking the build.
	 */
	@Test
	public void classCodeFidelityCheckReachesMarkersOnlyThroughTheSharedDecodeStep() throws IOException {
		assertMarkersReachedOnlyThroughTheSharedDecodeStep("ClassCodeFidelityCheck.java", 1,
				"the marker rule has grown a dialect of its own — a regex, a hand-rolled scan, "
						+ "or the shared pattern matched directly — and no behavioural case can see it",
				"ClassCodeFidelityCheck must compile exactly one pattern — ATC_CLASS_CODE. A second "
						+ "one is either a citation-marker dialect (use ChartSearchAiUtils.citedIndexes) "
						+ "or a second compiled reading of the code shape (reuse ATC_CLASS_CODE).");
	}

	/**
	 * The same rule over {@code SafetyFindingCitationExtentCheck}, whose marker reading is the
	 * newest — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/409">#409</a>. Its
	 * published count is the findings the resolution admitted INTERSECTED with the markers the prose
	 * anchors, so a maintainer who drops the intersection puts the key back where #409 found it —
	 * reporting full coverage for an answer whose prose named one finding fewer — and every
	 * behavioural case that could see it would have to be written again.
	 *
	 * <p>Stated the same way as its neighbour above and for the reason that case's javadoc records:
	 * the POSITIVE assertion is what closes a relocation, the two negatives are defence in depth.
	 * The pattern count is ZERO rather than one — this class compiles none, having no shape of its
	 * own to recognise — so a first {@code Pattern.compile} here is already a dialect.
	 *
	 * <p>The same residue that case names applies unchanged: this reads SOURCE TEXT, so a
	 * dialect written BESIDE a retained {@code citedIndexes} call is out of its reach. And these two
	 * are not the whole family — other classes read the answer's markers, some of them through
	 * {@code INLINE_CITATION} directly because they need a marker's text OFFSET, which CLAUDE.md's
	 * inline-citation rule licenses and this rule would forbid. No count of the guarded ones is
	 * published here; grep {@code citedIndexes(} over {@code api/src/main} for the current set.
	 */
	@Test
	public void safetyFindingCitationExtentCheckReachesMarkersOnlyThroughTheSharedDecodeStep()
			throws IOException {
		assertMarkersReachedOnlyThroughTheSharedDecodeStep("SafetyFindingCitationExtentCheck.java", 0,
				"either the count has stopped asking what the PROSE anchored — the issue #409 "
						+ "defect — or the question has grown a dialect of its own",
				"SafetyFindingCitationExtentCheck must compile no pattern of its own; markers are "
						+ "decoded by ChartSearchAiUtils.citedIndexes.");
	}

	/**
	 * The scan both marker-consumer rules above run, in one place so their needle set cannot drift
	 * apart — a renamed decode step or a third dialect spelling fixed in one copy and not the other
	 * would leave the second blind, and both rules report success by finding nothing.
	 *
	 * <p>Every needle is put to {@link #codeLines}' reading of the line and never to the line itself,
	 * so a note in a comment form that method strips neither satisfies the required call nor trips a
	 * dialect negative; it carries which forms were measured to let a note through before the strip,
	 * and the residues that survive it. The line NUMBER a violation reports is still the raw
	 * file's, which is why the loop indexes both lists.
	 *
	 * @param fileName the source file, as {@code getSourceCache()} keys it
	 * @param expectedCompiles how many patterns the class is allowed to compile — every one of them
	 *            for a shape of its own, never for a marker
	 * @param decodeStepConsequence what a MISSING {@code citedIndexes} call means for this class,
	 *            which differs between them and is the half of the message worth writing twice
	 * @param compileMessage what the class's own patterns are for
	 */
	private void assertMarkersReachedOnlyThroughTheSharedDecodeStep(String fileName,
			int expectedCompiles, String decodeStepConsequence, String compileMessage)
			throws IOException {
		List<String> lines = getSourceCache().get(fileName);
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: " + fileName
				+ " was not found by the source scan, so this rule would pass vacuously");
		int compiles = 0;
		boolean callsDecodeStep = false;
		List<String> ownDialect = new ArrayList<>();
		List<String> stripped = codeLines(lines);
		for (int i = 0; i < lines.size(); i++) {
			String code = stripped.get(i);
			if (code.trim().isEmpty()) {
				continue;
			}
			if (code.contains("ChartSearchAiUtils.citedIndexes(")) {
				callsDecodeStep = true;
			}
			if (code.contains("Pattern.compile(")) {
				compiles++;
			}
			// A bracketed-digit regex of its own, and the shared pattern read directly instead of
			// through its decode step. Both are marker dialects; neither is caught by the count.
			if (namesAMarkerDialect(code)) {
				ownDialect.add("line " + (i + 1) + ": " + lines.get(i).trim());
			}
		}
		org.junit.jupiter.api.Assertions.assertTrue(callsDecodeStep, fileName
				+ " must read citation markers through ChartSearchAiUtils.citedIndexes. If that call is "
				+ "gone, " + decodeStepConsequence + ".");
		org.junit.jupiter.api.Assertions.assertEquals(expectedCompiles, compiles, compileMessage);
		org.junit.jupiter.api.Assertions.assertTrue(ownDialect.isEmpty(), fileName
				+ " must not spell a bracketed regex of its own nor name INLINE_CITATION; markers are "
				+ "decoded by ChartSearchAiUtils.citedIndexes. Found: " + ownDialect);
	}

	/**
	 * Whether {@code code} spells a citation-marker dialect of its own — a bracketed-digit regex, or
	 * the shared pattern named directly instead of reached through its decode step. Hand it
	 * {@link #codeLines}' reading of a line and never the raw line: a note mentioning either
	 * spelling is not a dialect wherever that method strips the note, and its javadoc says which
	 * forms it strips and which residues survive.
	 *
	 * <p><b>The NEEDLES are shared; the polarity is not.</b> Both marker rules and
	 * {@link #assertTakesItsCitedReadingFromTheExtentCheck} — the finding-severity and the
	 * finding-partner rules — forbid these spellings,
	 * so a third dialect added to one copy and not the other would leave the other blind while both
	 * reported success by finding nothing — the drift
	 * {@link #assertMarkersReachedOnlyThroughTheSharedDecodeStep}'s own javadoc exists to prevent,
	 * arriving through the duplicate rather than through a parameter. What is deliberately NOT hoisted
	 * is each rule's required call: the marker rules REQUIRE {@code ChartSearchAiUtils.citedIndexes(}
	 * and the finding-severity and finding-partner rules FORBID it, so one signature over both
	 * polarities is what that javadoc rightly refuses.
	 */
	private static boolean namesAMarkerDialect(String code) {
		return code.contains("\\[") || code.contains("INLINE_CITATION");
	}

	/**
	 * The CODE in {@code lines}: comments opened by {@code //} and by {@code /*} removed, string and
	 * character literals kept, and one entry per input line so a caller can still report a line
	 * NUMBER.
	 *
	 * <p><b>The strip is load-bearing rather than tidiness.</b> A rule that reads SOURCE TEXT for a
	 * required call has that assertion satisfied by a comment naming what was just removed, and a
	 * maintainer's {@code was …} note is how the relocation these rules exist to catch actually gets
	 * written. Each arrangement below was measured on 2026-09-14 by replacing
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes} inside
	 * {@code SafetyFindingSeverityFidelityCheck} with a hand-rolled {@code charAt}/{@code isDigit}
	 * marker scan, which reddens
	 * {@link #theFindingSeverityCheckTakesItsCitedReadingFromTheExtentCheck} on its own, and adding a
	 * note naming the removed call:
	 * <ul>
	 * <li>a TRAILING {@code //} note on the replacing line took the whole build GREEN back when this
	 * method skipped a line whose trimmed text BEGINS a comment and scanned every other line whole.
	 * That is the dominant commenting style in the files these rules scan;</li>
	 * <li>a MID-LINE {@code /*} note, closed on the same line, took {@code ArchitectureGuardTest}
	 * green again once {@code //} alone was stripped — and the same trick on
	 * {@code ChartSearchAiUtils.citedIndexes(answer)} in {@code SafetyFindingCitationExtentCheck}
	 * silently restored a private marker dialect there, reddening
	 * {@link #safetyFindingCitationExtentCheckReachesMarkersOnlyThroughTheSharedDecodeStep} only
	 * after the fix;</li>
	 * <li>so did a THREE-LINE block comment whose middle line does not begin with {@code *}, which no
	 * per-line strip can see. That is why this walks the whole file and carries the block state
	 * across lines, and why the earlier heuristics on a line's first characters are gone: with the
	 * opener seen, a javadoc continuation line needs no heuristic to be recognised as comment.</li>
	 * </ul>
	 * Each of those reddens its rule now, re-measured after the fix.
	 *
	 * <p><b>Attacked from the other side too, because a wrong strip reddens a COMPLIANT file and that
	 * is as bad.</b> Also measured: a string literal holding an unclosed {@code /*} ahead of a real
	 * {@code citedIndexes(} call on the same line leaves both rules green, so the literal tracking
	 * keeps a needle a naive strip would have eaten; a character literal holding a double quote, and
	 * a string literal holding an escaped one, do not swallow the {@code //} that follows them on the
	 * same line, each still reddening the finding-severity rule when the shared call is gone; and a
	 * trailing note merely MENTIONING {@code INLINE_CITATION} in an otherwise compliant
	 * {@code SafetyFindingCitationExtentCheck}, which reddened before any strip existed, is green.
	 *
	 * <p><b>The residue, named rather than claimed away: a needle inside a STRING LITERAL counts as
	 * code.</b> Measured the same day, on the fixed strip: a {@code log.debug} line naming
	 * {@code citedFindingIndexes(} beside the hand-rolled scan satisfies the required-call assertion
	 * and the build stays green. Symmetrically, a literal spelling {@code INLINE_CITATION} trips a
	 * dialect negative.
	 * Literals are kept deliberately — a bracketed-digit regex IS a string literal ({@code "\\["}),
	 * so blanking them would take the dialect negatives' own evidence away, and no per-needle policy
	 * is worth the parser.
	 *
	 * <p><b>Nothing here parses Java, and what that costs is measured rather than bounded.</b> The
	 * quote state is declared inside the per-line loop, so it resets at every newline and a
	 * multi-line TEXT BLOCK is not tracked: only the opening {@code """} delimiter line is
	 * quote-scanned, and every body line is read as ordinary CODE. Measured 2026-09-14 by driving
	 * this method from a throwaway same-package test — a {@code //} in a body line was stripped, and
	 * a {@code /*} in one opened block state that blanked the {@code """} terminator line and every
	 * line after it. This project sets {@code maven.compiler.source} to 11 and text blocks are Java
	 * 15+, so nothing under the scanned tree can hold one at this source level; a source-level bump
	 * is what makes it reachable, and everything after such a body line would then be blank to these
	 * rules — reddening a required-call assertion on compliant code and blinding a dialect negative
	 * over the same region, a wrong strip failing in both directions at once. Unicode escapes are
	 * not processed either, so a needle in a comment whose opening slashes are written as unicode
	 * escapes counts as code: measured the same way, such a line comes back byte-identical, while
	 * javac translates unicode escapes before it lexes and reads the line as a comment. Separately,
	 * an unclosed block comment blanks every line after the one it opens on.
	 *
	 * <p><b>It stays APART from {@code ChartSearchAiUncorroboratedChartMatchTest.liveCode}</b>, the
	 * omod-side stripper whose javadoc records the block form as the defect stripping {@code //}
	 * exists to close — read that one before touching this. Two reasons, either sufficient: they are
	 * in different Maven modules and this class is not on omod's test classpath, so sharing means
	 * publishing an api test-jar to hold a comment stripper; and they keep different things. That one
	 * strips one extracted method BODY and counts occurrences in it, and drops literals with the
	 * fail-open consequence its javadoc names; this one keeps literals, because a dialect negative's
	 * own evidence IS a string literal, and keeps one entry per line so a violation can name one.
	 */
	private static List<String> codeLines(List<String> lines) {
		List<String> stripped = new ArrayList<>(lines.size());
		boolean inBlock = false;
		for (String line : lines) {
			StringBuilder code = new StringBuilder(line.length());
			char quote = 0;
			for (int i = 0; i < line.length(); i++) {
				char c = line.charAt(i);
				if (inBlock) {
					if (c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
						inBlock = false;
						i++;
					}
				}
				else if (quote != 0) {
					code.append(c);
					if (c == '\\' && i + 1 < line.length()) {
						code.append(line.charAt(++i));
					}
					else if (c == quote) {
						quote = 0;
					}
				}
				else if (c == '"' || c == '\'') {
					quote = c;
					code.append(c);
				}
				else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
					break;
				}
				else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '*') {
					inBlock = true;
					i++;
				}
				else {
					code.append(c);
				}
			}
			stripped.add(code.toString());
		}
		return stripped;
	}

	/**
	 * {@code SafetyFindingSeverityFidelityCheck} decides which findings the answer cited by asking
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes}, and never by a reading of its
	 * own — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/409">#409</a>, round
	 * two. Both keys answer one question, and before this the accusation key answered it off
	 * {@code extractCitedReferences}' union while the count answered it off the markers, so one
	 * response could state that the answer never cited a finding AND that it cited that finding and
	 * dropped its rating.
	 *
	 * <p><b>It does NOT reuse {@link #assertMarkersReachedOnlyThroughTheSharedDecodeStep}</b>, and
	 * the reason is that helper's own javadoc: it exists in one place so its two callers' needle set
	 * cannot drift apart, and a third caller requiring a DIFFERENT needle is that drift arriving by
	 * parameter. Its name would also be false here — this class reaches no markers at all, which is
	 * the point. What the two rules do share is the comment strip, and that one IS hoisted —
	 * {@link #codeLines}, so a comment form closed in one copy cannot be left open in the other. What
	 * stays duplicated is each rule's own loop and needles, because one signature over both
	 * polarities is what would put two needle sets behind it. This rule's loop is shared, since issue
	 * #516, with {@link #theFindingPartnerCompletionTakesItsCitedReadingFromTheExtentCheck}, whose
	 * polarity is this one's — {@link #assertTakesItsCitedReadingFromTheExtentCheck}.
	 *
	 * <p><b>Stated POSITIVELY, for the reason its neighbours record:</b> forbidding spellings alone
	 * let three of four ordinary relocations through with the build green, and what closes them is
	 * that the entry point must be CALLED. The two dialect negatives are defence in depth — a
	 * maintainer who re-derives the reading here would most likely reach for markers to do it.
	 *
	 * <p>Nothing behavioural can pin the relocation itself: a local marker scan, or a
	 * {@code citedIndexes} call spelled here, answers identically on every case in
	 * {@code SafetyFindingSeverityFidelityTest}, so the suite stays green on exactly the regression
	 * this rule exists to prevent. What the behavioural cases DO pin is the answer — drop the skip
	 * and {@code aFindingOnlyTheStructuredArrayNamesIsNotAccusedOfDroppingItsRating} reddens; this
	 * rule is about where the answer comes from.
	 *
	 * <p>Same residue as its neighbours, named rather than papered over: it reads SOURCE TEXT, so it
	 * asks that the call be present and not that its result be used, and a second reading written
	 * BESIDE a retained call is out of its reach. Three comment shapes naming the removed call were
	 * each measured to satisfy it and each is now stripped — a trailing {@code //} note, a mid-line
	 * {@code /*} one closed on the same line, and a three-line block whose middle line does not
	 * begin with {@code *}; {@link #codeLines} carries those measurements, and the residues it does
	 * NOT strip, which include a comment opener written with unicode escapes. A needle inside a STRING
	 * LITERAL satisfies it too, a log line or an assertion message naming
	 * {@code citedFindingIndexes(} being indistinguishable here from a call to it. An earlier
	 * draft of this paragraph called that the CHEAPEST edit satisfying the rule while removing the
	 * reading, and it was not: a {@code was …} note on the replacing line was cheaper and closer to
	 * how the slip that motivated this rule was actually written, which is why that note is now
	 * stripped rather than described. No superlative replaces it — what a later round should do is
	 * write the edit it has in mind and read whether this reddens.
	 */
	@Test
	public void theFindingSeverityCheckTakesItsCitedReadingFromTheExtentCheck() throws IOException {
		assertTakesItsCitedReadingFromTheExtentCheck("SafetyFindingSeverityFidelityCheck.java", true,
				"this key has its own reading again and can accuse a finding the answer never cited — "
						+ "the issue #409 defect, which no behavioural case in this package can see.");
	}

	/**
	 * {@code UnfoundedFindingSeverityCheck} decides which findings a SENTENCE cites by asking the same
	 * reading, of that sentence — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/560">#560</a>. Its
	 * behavioural cases hold what the reading RETURNS; this holds that the check does not decode the
	 * sentence's markers itself, which would re-derive the #305 filter and the resolution's admission.
	 */
	@Test
	public void theUnfoundedFindingSeverityCheckTakesItsCitedReadingFromTheExtentCheck() throws IOException {
		assertTakesItsCitedReadingFromTheExtentCheck("UnfoundedFindingSeverityCheck.java", true,
				"this key reads a sentence's markers its own way and can accuse a finding the answer "
						+ "never cited, or one the module attached.");
	}

	/**
	 * {@code FindingPartnerCoverageCheck} decides which findings' orders ADR Decision 100 appends, and
	 * which findings {@code findingPartners} counts, by asking
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes} — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/516">#516</a>, whose
	 * owner named that method as the only reading of the question.
	 *
	 * <p>The sibling case above, over the same body, for the same reason: for a non-blank answer a
	 * marker scan spelled here answers identically on every case in
	 * {@code CitedFindingPartnerCompletionTest}, so no behavioural case can see the relocation. It
	 * does NOT forbid a {@code Pattern.compile}: this class needs one to compare order names, and that
	 * pattern recognises no citation shape. The marker-dialect negatives are what stand in for that
	 * clause here, and the residues the sibling's javadoc names are this case's too.
	 *
	 * <p>It does not read the call's ARGUMENTS. A call handed {@code null} for the answer satisfies it
	 * and takes the blank-answer branch, which returns the whole resolution — the issue #409 union of
	 * the structured {@code citations} array and the prose markers. That reading IS behaviourally
	 * visible: {@code CitedFindingPartnerCompletionTest.aFindingOnlyTheStructuredCitationsArrayListsHasNoOrderAppended}
	 * and its {@code searchStreaming_} twin redden on it.
	 */
	@Test
	public void theFindingPartnerCompletionTakesItsCitedReadingFromTheExtentCheck() throws IOException {
		assertTakesItsCitedReadingFromTheExtentCheck("FindingPartnerCoverageCheck.java", false,
				"the appended sentence and findingPartners have a reading of their own again, and can "
						+ "come to cover a finding the published findingCitations count says the answer "
						+ "never cited — the issue #516 defect's population, one reading over.");
	}

	/**
	 * {@code InteractionClaimPairFidelityCheck} decides which findings a claim CITES by asking
	 * {@code SafetyFindingCitationExtentCheck.citedFindingIndexes} — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/514">#514</a> — so it
	 * cannot accuse a finding the published {@code findingCitations} says the answer never cited, the
	 * issue #409 defect one key over.
	 *
	 * <p>The two cases above over the same body and the same rule: the check reads a claim's markers
	 * only through {@code ActiveOrderCitationFidelityCheck.Claim.admittedRunIndexes}, never the decode
	 * step or a marker dialect of its own.
	 */
	@Test
	public void theInteractionClaimPairCheckTakesItsCitedReadingFromTheExtentCheck() throws IOException {
		assertTakesItsCitedReadingFromTheExtentCheck("InteractionClaimPairFidelityCheck.java", true,
				"interactionClaimPairs has a reading of its own again and can accuse a finding the "
						+ "published findingCitations count says the answer never cited — the issue #409 "
						+ "defect, one key over.");
	}

	/**
	 * The shared body of the three cases above: {@code fileName} CALLS the one reading of which findings
	 * the answer cited and reads no citation marker itself. Hoisted rather than copied — this file's
	 * own javadoc records a copied guard body losing a canary within one commit
	 * ({@link #assertSoleCallerOfStampCarryingConstructor}).
	 *
	 * @param forbidPatterns whether a first {@code Pattern.compile} in the file is itself a dialect,
	 *        which is true of a class that recognises no shape at all
	 * @param consequence what the missing call costs, stated in the failure
	 */
	private static void assertTakesItsCitedReadingFromTheExtentCheck(String fileName,
			boolean forbidPatterns, String consequence) throws IOException {
		List<String> lines = getSourceCache().get(fileName);
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: " + fileName
				+ " was not found by the source scan, so this rule would pass vacuously");
		boolean callsTheReading = false;
		int compiles = 0;
		List<String> ownDialect = new ArrayList<>();
		List<String> stripped = codeLines(lines);
		for (int i = 0; i < lines.size(); i++) {
			String code = stripped.get(i);
			if (code.trim().isEmpty()) {
				continue;
			}
			if (code.contains("SafetyFindingCitationExtentCheck.citedFindingIndexes(")) {
				callsTheReading = true;
			}
			if (code.contains("Pattern.compile(")) {
				compiles++;
			}
			if (namesAMarkerDialect(code) || code.contains("ChartSearchAiUtils.citedIndexes(")) {
				ownDialect.add("line " + (i + 1) + ": " + lines.get(i).trim());
			}
		}
		org.junit.jupiter.api.Assertions.assertTrue(callsTheReading, fileName
				+ " must take \"which findings did the answer cite\" from "
				+ "SafetyFindingCitationExtentCheck.citedFindingIndexes. If that call is gone, "
				+ consequence);
		if (forbidPatterns) {
			org.junit.jupiter.api.Assertions.assertEquals(0, compiles, fileName
					+ " must compile no pattern of its own: it recognises no shape, and a first "
					+ "Pattern.compile here is a citation-marker dialect.");
		}
		org.junit.jupiter.api.Assertions.assertTrue(ownDialect.isEmpty(), fileName
				+ " must not read the answer's markers itself — not a bracketed regex, not "
				+ "INLINE_CITATION, and not the shared decode step directly. The reading it needs "
				+ "already applies the issue #305 filter and the blank-answer arm; reaching for "
				+ "markers here re-derives half of it. Found: " + ownDialect);
	}

	/**
	 * Every answer this module builds carries the condition-rule coverage (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/378">#378</a>) — asked
	 * of the CLASS FILES rather than of the source.
	 *
	 * <p><b>The source form of this guard kept being walked past, and what ended it was changing the
	 * question rather than widening the needle again.</b> Fresh reviewers got a coverage-less answer
	 * past successive versions of it with a qualified {@code new ChartSearchService.ChartAnswer(},
	 * with a COMMENT naming the construction (whose unbalanced bracket made a raw-text depth walk
	 * swallow every real construction after it), with a line wrap inside the qualifier, with a
	 * unicode escape ({@code new \u0043hartAnswer(}), and with a generic witness
	 * ({@code new <String> ChartAnswer(}). Do not read that as the list. Every one of them is a fact
	 * about TYPING, and none survives compilation: javac writes the same constructor descriptor into
	 * the calling class's constant pool for all of them, which is why the question moved here rather
	 * than the pattern getting another alternative.
	 *
	 * <p>So this reads {@code ChartAnswer}'s own constructor descriptors out of its class file, and
	 * then asserts that no other production class references any of them except the widest — the one
	 * ending in {@code DrugReferenceLoad$Coverage}. The descriptors come from the type's own METHOD
	 * TABLE, so every constructor it declares is in the forbidden set whatever its signature: a
	 * review agent added an arity opening on different parameter types and got a coverage-less answer
	 * past an earlier version of this that picked constructors out of the pool by a hardcoded
	 * descriptor PREFIX. It also closes what the source form conceded, that it could only see answers
	 * built in one FILE; this sees every class under {@code api/target/classes}.
	 *
	 * <p><b>What it actually proves is that every answer is built through the WIDEST constructor</b>,
	 * which is not the same as carrying a value: passing a literal {@code null} for that last argument
	 * satisfies this completely. A review round measured it — a fourth answer site calling the widest
	 * constructor with a {@code null} coverage leaves this green — and named it the likeliest escape
	 * of all, since {@code ChartAnswer}'s own telescoping constructors do exactly that. Closing it
	 * means reading the CALLER's bytecode for an {@code aconst_null} in that argument slot, which is a
	 * real instruction walk rather than a constant-pool read; this stops at the descriptor
	 * deliberately. So do not read a green run here as "every answer states a verdict" — it says no
	 * answer was built through a constructor that CANNOT state one.
	 *
	 * <p><b>The rest of the residue, named rather than claimed away.</b> It reads api's output only, because omod
	 * is not compiled when api's tests run, so an {@code omod/src/main} class that built an answer
	 * would be invisible here. Since issue #450 exactly one does:
	 * {@code ChartSearchAiRestController.auditStreamedQueryIfUnrecorded} builds a stand-in answer for
	 * a stream that ended before the pipeline surfaced one, through the two-arg constructor and so
	 * with no coverage stated. It reaches nothing but that class's own {@code saveAuditLog}, which
	 * reads the answer text, the references, the slice, the mode and the token counts and never the
	 * coverage — so this is a gap in the guard's REACH and not in the rule. It excludes {@code ChartAnswer} itself, whose
	 * telescoping constructors legitimately name every arity. And a class that builds an answer
	 * through a factory rather than a constructor is outside it, and so is one built REFLECTIVELY —
	 * {@code ChartAnswer.class.getConstructor(...).newInstance(...)} names no descriptor in the
	 * caller's pool, and a review agent confirmed it passes. No such factory or reflective
	 * construction exists.
	 *
	 * <p>And it reads BUILD OUTPUT, so it describes what was last compiled — which is why the module's
	 * own rule to measure with {@code mvn -o clean install} from the root binds this guard as much as
	 * any test. Reading compiled output is this repo's own idiom for a rule no behavioural case can
	 * see, rather than a departure from it: {@code ChartSearchAiReferenceGroundingWithholdingTest}
	 * reads every class file the controller compiles to and fails the build on a hardcoded
	 * resource-type name, and ADR Decision 40 cites it as the precedent for pinning a behaviour-neutral
	 * rule structurally. What that one needs from the pool is a NAME; what this one needs is a
	 * DESCRIPTOR. Neither needs a bytecode parser.
	 */
	@Test
	public void everyAnswerThisModuleBuildsCarriesTheConditionRuleCoverage() throws IOException {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");
		Path holder = classes.resolve(
				"org/openmrs/module/chartsearchai/api/ChartSearchService$ChartAnswer.class");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.exists(holder),
				"no ChartAnswer class file at " + holder + ", so this guard would forbid nothing");

		List<String> constructors = constructorDescriptors(holder);
		org.junit.jupiter.api.Assertions.assertTrue(constructors.size() > 1,
				"expected ChartAnswer to publish several constructor arities and found "
						+ constructors.size() + "; with one there is nothing for a coverage-less answer "
						+ "to be built through and this guard is vacuous");
		List<String> widest = new ArrayList<>();
		for (String descriptor : constructors) {
			if (descriptor.contains(COVERAGE_TYPE)) {
				widest.add(descriptor);
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(1, widest.size(),
				"exactly one ChartAnswer constructor may take the condition-rule coverage — it is the "
						+ "widest, and every shorter one states null. Found " + widest.size() + ".");

		List<String> violations = new ArrayList<>();
		int callers = 0;
		try (java.util.stream.Stream<Path> tree = java.nio.file.Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(holder)).collect(java.util.stream.Collectors.toList())) {
				List<String> pool = constantPoolStrings(file);
				if (!pool.contains(CHART_ANSWER_TYPE)) {
					continue;
				}
				callers++;
				for (String entry : pool) {
					if (constructors.contains(entry) && !entry.contains(COVERAGE_TYPE)) {
						violations.add(classes.relativize(file) + " builds " + entry);
					}
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertTrue(callers > 0,
				"no production class outside ChartAnswer even NAMES it, so this guard just passed by "
						+ "finding nothing to check — read " + classes + " before trusting it");
		org.junit.jupiter.api.Assertions.assertTrue(violations.isEmpty(),
				"every answer this module builds must carry the condition-rule coverage (issue #378); "
						+ "one that does not states null on a key the README documents as always "
						+ "present, and the ungrounded answer is the one a streaming user sees. "
						+ "Found: " + violations);
	}

	/**
	 * What chartsearchai's answer set on a drug-safety warning, whether it states it and its finding's record number, is
	 * read off the answer's CHIPS: {@code ChartAnswer.getSafetyWarnings()} hands back the warnings without either, so a
	 * class that published from that getter would publish every chip unstated and naming no record, with no compile error
	 * (ADR Decision 839). No api class but the answer itself names the getter; the omod's twin is
	 * {@code ChartSearchAiSafetyWarningSeverityWireTest.theWireReadsTheAnswersChipsAndNeverItsBareWarnings}.
	 *
	 * <p>It reads the getter's NAME in each class file's constant pool, enough because {@code ChartAnswer} is the one
	 * class declaring a method of that name, and it reads build output, so it describes what was last compiled, as
	 * {@link #everyAnswerThisModuleBuildsCarriesTheConditionRuleCoverage} does. Reading a name, it cannot see a class
	 * that strips the states another way, as {@code AnswerChip.of(AnswerChip.warningsOf(answer.getAnswerChips()))} would.
	 */
	@Test
	public void noApiClassReadsTheAnswersWarningsWithoutTheirChips() throws IOException {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");
		Path holder = classes.resolve(
				"org/openmrs/module/chartsearchai/api/ChartSearchService$ChartAnswer.class");
		org.junit.jupiter.api.Assertions.assertTrue(constantPoolStrings(holder).contains(BARE_WARNINGS_GETTER),
				"positive control: ChartAnswer's own class file names the getter it declares, or this scan reads no "
						+ "names and forbids nothing");
		List<String> readers = new ArrayList<>();
		int scanned = 0;
		try (java.util.stream.Stream<Path> tree = java.nio.file.Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(holder)).collect(java.util.stream.Collectors.toList())) {
				scanned++;
				if (constantPoolStrings(file).contains(BARE_WARNINGS_GETTER)) {
					readers.add(classes.relativize(file).toString());
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertTrue(scanned > 1, "scanned " + scanned + " class files");
		org.junit.jupiter.api.Assertions.assertEquals(java.util.Collections.emptyList(), readers,
				"these api classes read ChartAnswer.getSafetyWarnings(), which carries neither statedInTheAnswer nor "
						+ "findingCitation: read getAnswerChips() (ADR Decision 839)");
	}

	/**
	 * What chartsearchai's answer sets on a drug-safety chip is written where the answer sets it, and nowhere else (ADR
	 * Decision 839): the finding's record number by {@code DrugReferenceInjector}, which joins it; the stated mark by
	 * the two statements that state a finding, {@code ConflictingOrderStatement} and {@code ModuleAnswerStatement}; a
	 * chip's warning replaced, keeping both its states, by {@code ConflictingOrderStatement}, drawing a cross-reactivity
	 * apart, and by the swap, {@code DrugReferenceInjector.asStated} (ADR Decision 840). The side's warning kept both states
	 * behind package-private writers, so every writer was in its package; the chip's writers are public, and this holds
	 * each to its own classes instead, exactly: a writer gained or lost fails it.
	 *
	 * <p>It reads each writer's NAME in the api's class files' constant pools, enough because {@code AnswerChip} is the
	 * one class declaring methods of those names, and it reads build output, as
	 * {@link #noApiClassReadsTheAnswersWarningsWithoutTheirChips} does. A nested class counts as its outer one. The
	 * omod's twin is {@code ChartSearchAiSafetyWarningSeverityWireTest.theWireWritesNothingOnAChip}.
	 */
	@Test
	public void whatAnAnswerSetsOnAChipIsWrittenWhereTheAnswerSetsIt() throws IOException {
		java.util.Map<String, java.util.Set<String>> expected = new java.util.LinkedHashMap<>();
		expected.put("withFindingCitation", new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")));
		expected.put("withStatedInTheAnswer", new java.util.TreeSet<>(java.util.Arrays.asList("ConflictingOrderStatement",
				"ModuleAnswerStatement")));
		expected.put("withWarning", new java.util.TreeSet<>(java.util.Arrays.asList("ConflictingOrderStatement",
				"DrugReferenceInjector")));

		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");
		Path holder = classes.resolve("org/openmrs/module/chartsearchai/api/AnswerChip.class");
		List<String> declared = constantPoolStrings(holder);
		for (String writer : expected.keySet()) {
			org.junit.jupiter.api.Assertions.assertTrue(declared.contains(writer), "positive control: AnswerChip's own "
					+ "class file names " + writer + ", which it declares, or this scan reads no names and forbids nothing");
		}
		java.util.Map<String, java.util.Set<String>> found = new java.util.LinkedHashMap<>();
		for (String writer : expected.keySet()) {
			found.put(writer, new java.util.TreeSet<>());
		}
		try (java.util.stream.Stream<Path> tree = java.nio.file.Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(holder)).collect(java.util.stream.Collectors.toList())) {
				List<String> pool = constantPoolStrings(file);
				String name = file.getFileName().toString();
				String outer = name.substring(0, name.indexOf('$') < 0 ? name.length() - ".class".length() : name.indexOf('$'));
				for (String writer : expected.keySet()) {
					if (pool.contains(writer)) {
						found.get(writer).add(outer);
					}
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(expected, found,
				"each writer of what an answer sets on a chip, and the api classes that call it (ADR Decision 839): a "
						+ "new writer, or one that no longer writes, changes what this guard states");
	}

	/**
	 * The one writer of the side's warning that chartsearchai's answer calls, {@code
	 * SafetyWarning.statedAsAboutAnotherOfHerMedications}, is called where the answer draws a cross-reactivity apart from
	 * what it states, {@code ConflictingOrderStatement}, and by no other class of the api (ADR Decisions 188, 847). It
	 * sets a key the wire publishes, and it is public so a class outside the side's package can call it, so, as
	 * {@link #whatAnAnswerSetsOnAChipIsWrittenWhereTheAnswerSetsIt} does for the chip's writers, this holds its callers
	 * exactly. The name is the static form's alone, the side writing the mark through its package-private member, so
	 * the api's class files' constant pools are read for it as that guard reads them.
	 */
	@Test
	public void whatAnAnswerSetsOnAWarningIsWrittenWhereTheAnswerSetsIt() throws IOException {
		String writer = "statedAsAboutAnotherOfHerMedications";
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");
		Path holder = classes.resolve("org/openmrs/module/chartsearchai/reference/SafetyWarning.class");
		org.junit.jupiter.api.Assertions.assertTrue(constantPoolStrings(holder).contains(writer), "positive control: "
				+ "SafetyWarning's own class file names " + writer + ", which it declares, or this scan reads no names and "
				+ "forbids nothing");
		java.util.Set<String> found = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = java.nio.file.Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(holder)).collect(java.util.stream.Collectors.toList())) {
				if (constantPoolStrings(file).contains(writer)) {
					String name = file.getFileName().toString();
					found.add(name.substring(0, name.indexOf('$') < 0 ? name.length() - ".class".length() : name.indexOf('$')));
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(
				new java.util.TreeSet<>(java.util.Arrays.asList("ConflictingOrderStatement")), found,
				"the api classes that call SafetyWarning." + writer + " (ADR Decision 847): a new caller sets a key the "
						+ "wire publishes from outside the side");
	}

	/**
	 * {@code SafetyWarningReadings}, the side's readings of what a warning keeps off the wire, is read in the api by
	 * the four classes of chartsearchai's that render the side's findings, {@code ConflictingOrderStatement},
	 * {@code DrugReferenceInjector}, {@code ModuleAnswerStatement} and {@code RestatedReversePairs}, and by no other
	 * class (ADR Decision 847): a reading is no accessor of the warning's, so the wire test asks no key of it, and what
	 * keeps it off the wire is who reads it. So this holds its readers exactly, as
	 * {@link #whatAnAnswerSetsOnAWarningIsWrittenWhereTheAnswerSetsIt} holds the writer's callers: a class of the nine
	 * that renders no finding, the request the side is asked through among them, reads none either. It reads the
	 * holder's class name in the api's class files' constant pools, as that guard reads the writer's name; the omod's
	 * twin is {@code ChartSearchAiSafetyWarningSeverityWireTest.theWireReadsNoneOfTheWarningsReadings}.
	 */
	@Test
	public void theWarningsReadingsAreReadWhereTheSidesFindingsAreRendered() throws IOException {
		String holder = "org/openmrs/module/chartsearchai/reference/SafetyWarningReadings";
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		Path holderFile = classes.resolve(holder + ".class");
		org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.isRegularFile(holderFile),
				"no " + holderFile + "; a guard that discovers nothing forbids nothing");
		java.util.Set<String> found = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = java.nio.file.Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !f.equals(holderFile)).collect(java.util.stream.Collectors.toList())) {
				if (constantPoolStrings(file).contains(holder)) {
					String name = file.getFileName().toString();
					found.add(name.substring(0, name.indexOf('$') < 0 ? name.length() - ".class".length() : name.indexOf('$')));
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(new java.util.TreeSet<>(java.util.Arrays.asList(
				"ConflictingOrderStatement", "DrugReferenceInjector", "ModuleAnswerStatement", "RestatedReversePairs")),
				found, "the api classes that read SafetyWarningReadings, what the warning keeps off the wire (ADR "
						+ "Decision 847): a new reader is a new place that state reaches");
	}

	/**
	 * What the move of ADR Decision 849 made public on a warning or on an interaction-pair extent, both of which reach
	 * the wire, is read in the api by the classes that read it before the move, and by no other. Of the warning's,
	 * three readers taking an argument, so that the wire test asks no key of them, read what a warning keeps off the
	 * wire, as the readings {@link #theWarningsReadingsAreReadWhereTheSidesFindingsAreRendered} holds do (ADR Decision
	 * 847), and {@code restrictedTo} states a chip over fewer of the members it merged. Of the extent's: a below-floor
	 * pair's orders, her own among them, whose displays name her medications (ADR Decision 102), whether they have all
	 * started and whether a mechanism is on file, and the drug-in-play arm's statements per substance, with the
	 * {@code statedForAll} ADR Decision 847 published beside them, and an interaction rule's {@code mechanismOnFile},
	 * which the move published too. Each is read as a call naming its owner, so a local variable or another class's
	 * member of the same name is none of these. The side's own classes, the {@code reference} package, are not asked.
	 */
	@Test
	public void theWarningsAndExtentsMembersTheMovePublishedAreReadWhereTheyWereRead() throws IOException {
		String warning = org.openmrs.module.chartsearchai.reference.SafetyWarning.class.getName();
		String pair = org.openmrs.module.chartsearchai.reference.PairChipExtent.BelowFloorPair.class.getName();
		String sink = org.openmrs.module.chartsearchai.reference.PairChipExtent.Sink.class.getName();
		String rule = org.openmrs.module.chartsearchai.reference.DrugReference.Interaction.class.getName();
		java.util.Map<String, java.util.Set<String>> expected = new java.util.TreeMap<>();
		expected.put(warning + ".orderDisplayPrintedAs",
			new java.util.TreeSet<>(java.util.Arrays.asList("ConflictingOrderStatement")));
		expected.put(warning + ".rowsOfPartner",
			new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector", "RestatedReversePairs")));
		for (String member : new String[] { warning + ".reconciledPartnerNoteName", warning + ".restrictedTo",
				pair + ".herOrders", pair + ".drugOrders", pair + ".partnerOrders", pair + ".onStartedOrdersOnly",
				pair + ".mechanismOnFile", sink + ".statedFor", sink + ".statedForAll", rule + ".mechanismOnFile" }) {
			expected.put(member, new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")));
		}
		java.util.Map<String, java.util.Set<String>> found = new java.util.TreeMap<>();
		for (String member : expected.keySet()) {
			int dot = member.lastIndexOf('.');
			found.put(member, classesOutsideTheSideCalling(member.substring(0, dot), member.substring(dot + 1)));
		}
		org.junit.jupiter.api.Assertions.assertEquals(expected, found, "the api classes outside the side that read each"
				+ " member the move published on a warning, an interaction-pair extent or an interaction rule, and"
				+ " statedForAll, all but restrictedTo reading what the wire is kept from (ADR Decisions 102, 847, 849): a"
				+ " new reader is a new place that state reaches");
	}

	/**
	 * chartsearchai builds a patient's clinical context in one place, the injector's pass. {@code ChartReadStatus}
	 * exists because a second context, built only to ask what the first one read, is the two-resolutions-that-agree
	 * shape issue #151 records as failing silently and in one direction; the builder being package-private kept
	 * chartsearchai from building one until the move of ADR Decision 849 made it public for the injector, so this holds
	 * the classes outside the side that name it to the injector alone.
	 */
	@Test
	public void chartSearchAiBuildsAPatientsContextInTheInjectorAlone() throws IOException {
		org.junit.jupiter.api.Assertions.assertEquals(
			new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")),
			classesOutsideTheSideNaming("org/openmrs/module/chartsearchai/reference/PatientClinicalContextBuilder"),
			"the api classes outside the side that name PatientClinicalContextBuilder: a second context built to ask"
					+ " what the first read is issue #151's shape, and doubles the chart reads (ChartReadStatus)");
	}

	/**
	 * chartsearchai records a pass's chart-read verdict in one place, the injector's: {@code ChartReadStatus.record} has
	 * one writer, {@code DrugReferenceInjector.inject}, and a second producer anywhere is issue #151's shape. The method
	 * being package-private kept every class outside the {@code reference} package from it until the move of ADR
	 * Decision 849 put {@code ChartReadStatus} in {@code api.impl}, beside {@code LlmInferenceService}, which builds the
	 * status it hands the pass, so this holds its callers to the injector.
	 */
	@Test
	public void theChartReadVerdictIsRecordedByTheInjectorAlone() throws IOException {
		org.junit.jupiter.api.Assertions.assertEquals(
			new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")),
			classesOutsideTheSideCalling(ChartReadStatus.class.getName(), "record"),
			"the api classes that call ChartReadStatus.record: the verdict has one writer, the injector's pass, and a"
					+ " second producer is issue #151's shape (ADR Decision 849)");
	}

	/**
	 * chartsearchai asks which drug class a question names in one place, the injector's pass, which raises its note only
	 * where nothing the question names resolved: {@code DrugClassTerms.namedDrugClass} is not self-gating, so a second
	 * caller would publish a class for a question the module resolved a substance for, a second resolution of one
	 * question that can disagree with the prompt (issue #151's shape), and a consumer reads the answer off the injected
	 * chart instead. Package-private kept every class outside the {@code reference} package from it until the move of
	 * ADR Decision 849 put {@code DrugClassTerms} in {@code api.impl}, so this holds its callers to the injector.
	 */
	@Test
	public void theQuestionsDrugClassIsAskedByTheInjectorAlone() throws IOException {
		org.junit.jupiter.api.Assertions.assertEquals(
			new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")),
			classesOutsideTheSideCalling(DrugClassTerms.class.getName(), "namedDrugClass"),
			"the api classes that call DrugClassTerms.namedDrugClass: a second caller is a second resolution of one"
					+ " question, issue #151's shape (ADR Decision 849)");
	}

	/**
	 * chartsearchai's half of the rule the side's {@code StandingChartAlertsTest.noOtherProductionClassReachesTheUnboundedPass}
	 * holds over the side's code (ADR Decision 853): the unbounded pass has one home,
	 * {@code DrugSafetyValidator.standingChartAlerts}, which the standing surface asks for, and a pass that produces an
	 * answer never reaches for it ({@code reference/CLAUDE.md}). The scope the pass hands the check is package-private,
	 * so chartsearchai's one way in is the public {@code standingChartAlerts(Patient)}, and no api class of chartsearchai's
	 * names it: the surface is omod's controller. It reads the strings a class file holds for the name inside any of
	 * them, so a call, a call compiled against a subclass of the validator, a reflective lookup and a longer literal
	 * carrying the name all count, as they did in the side's source walk that held this before; a name assembled at
	 * runtime does not. The entry must still be declared, and the same reading must find {@code LlmInferenceService}
	 * holding {@code validateWithStatus}, or an empty set would pass on a name that moved or a reading of nothing.
	 */
	@Test
	public void noApiClassOfChartSearchAisReachesTheUnboundedPass() throws Exception {
		org.openmrs.module.chartsearchai.reference.DrugSafetyValidator.class.getMethod("standingChartAlerts",
			org.openmrs.Patient.class);
		assertTrue(classesOutsideTheSideHolding("validateWithStatus").contains("LlmInferenceService"),
			"the reading must find LlmInferenceService holding the validator's validateWithStatus, or it reads nothing");
		assertEquals(new java.util.TreeSet<String>(), classesOutsideTheSideHolding("standingChartAlerts"),
			"the api classes that name DrugSafetyValidator.standingChartAlerts: the unbounded pass has one home, the"
					+ " standing surface in omod, and a pass that produces an answer never reaches for it (issue #280,"
					+ " ADR Decision 853)");
	}

	/** The nine classes of chartsearchai's that the move of ADR Decision 849 took out of the side's package. */
	private static final java.util.Set<String> THE_NINE = java.util.Collections.unmodifiableSet(new java.util.TreeSet<>(
		java.util.Arrays.asList("ChartReadStatus", "ConflictingOrderStatement", "DrugClassTerms", "DrugReferenceInjector",
			"ModuleAnswerStatement", "QuestionSafetyCheckRequest", "QuestionSubstanceTerms", "RestatedReversePairs",
			"UnrecognisedDrugName")));

	/**
	 * What the nine classes of ADR Decision 849 kept to their package is reached by the nine alone: no other class of
	 * the api reaches a member or a type of theirs that a class of another package cannot, a member that is not public
	 * or whose class is not, as the compiler held while they sat in the {@code reference} package. Since the move they
	 * share {@code api.impl} with {@code LlmInferenceService}, {@code LlmProvider} and the rest, which reach the
	 * injector's {@code injectRecords}, {@code preAnswerFindings} and test seams unless something refuses them. Read as
	 * the constant pool's references to a method, a field or a class, and as the descriptors and signatures that name a
	 * type, of a parameter, a field, a local variable or a type argument. What is out of its reach is a constant javac
	 * writes into its reader, which {@link #noClassButTheInjectorCarriesTheClausesItKeepsFromThePrompt} holds by its
	 * text for the clauses among them, and a name written in a string. Nor does a class of theirs extend one of the
	 * nine, under whose name it would reach an inherited member and could override a package-private one, neither of
	 * which a reference names. The nine's references to one another's are its positive control.
	 */
	@Test
	public void whatTheNineKeptToTheirPackageIsReachedByTheNineAlone() throws IOException {
		java.util.Set<String> nine = THE_NINE;
		Path classes = apiClassesDirectory();
		Path impl = classes.resolve("org/openmrs/module/chartsearchai/api/impl");
		Path side = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.Map<String, javassist.bytecode.ClassFile> theirs = new java.util.TreeMap<>();
		java.util.List<Path> others = new ArrayList<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class")).collect(
					java.util.stream.Collectors.toList())) {
				String simple = file.getFileName().toString();
				String top = simple.substring(0, simple.indexOf('$') < 0 ? simple.length() - ".class".length()
						: simple.indexOf('$'));
				if (file.getParent().equals(impl) && nine.contains(top)) {
					javassist.bytecode.ClassFile classFile = readClassFile(file);
					theirs.put(classFile.getName(), classFile);
				} else if (!file.getParent().equals(side)) {
					others.add(file);
				}
			}
		}
		java.util.Set<String> keptTypes = new java.util.TreeSet<>();
		java.util.Set<String> keptMembers = new java.util.TreeSet<>();
		for (javassist.bytecode.ClassFile classFile : theirs.values()) {
			boolean open = isOpen(classFile.getName(), theirs);
			if (!open) {
				keptTypes.add(classFile.getName());
			}
			for (javassist.bytecode.MethodInfo method : classFile.getMethods()) {
				if (!open || !javassist.bytecode.AccessFlag.isPublic(method.getAccessFlags())) {
					keptMembers.add(classFile.getName() + "." + method.getName() + method.getDescriptor());
				}
			}
			for (javassist.bytecode.FieldInfo field : classFile.getFields()) {
				if (!open || !javassist.bytecode.AccessFlag.isPublic(field.getAccessFlags())) {
					keptMembers.add(classFile.getName() + "." + field.getName() + field.getDescriptor());
				}
			}
		}
		java.util.Set<String> compiled = new java.util.TreeSet<>();
		for (String name : theirs.keySet()) {
			String simple = name.substring(name.lastIndexOf('.') + 1);
			if (simple.indexOf('$') < 0) {
				compiled.add(simple);
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(nine, compiled,
			"precondition: each of the nine is compiled in api.impl");
		java.util.Set<String> amongTheNine = new java.util.TreeSet<>();
		for (javassist.bytecode.ClassFile classFile : theirs.values()) {
			amongTheNine.addAll(keptReaches(classFile.getConstPool(), keptTypes, keptMembers));
		}
		org.junit.jupiter.api.Assertions.assertTrue(amongTheNine.contains(ChartReadStatus.class.getName()
				+ ".record(Z)V"), "positive control: the injector's record of the chart-read verdict is a reach of"
						+ " this kind, or the scan reads nothing and refuses nothing; it found " + amongTheNine);
		java.util.Set<String> violations = new java.util.TreeSet<>();
		for (Path file : others) {
			javassist.bytecode.ClassFile classFile = readClassFile(file);
			for (String reach : keptReaches(classFile.getConstPool(), keptTypes, keptMembers)) {
				violations.add(file.getFileName() + " reaches " + reach);
			}
			if (theirs.containsKey(classFile.getSuperclass())) {
				violations.add(file.getFileName() + " extends " + classFile.getSuperclass());
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(java.util.Collections.emptySet(), violations,
			"no class of the api but the nine reaches what their package kept to itself before the move (ADR Decision"
					+ " 849): the compiler refused it while they sat in the reference package");
	}

	/**
	 * What the move published on the side for the nine is read by the nine alone, the mirror of
	 * {@link #whatTheNineKeptToTheirPackageIsReachedByTheNineAlone}: every type and member the move of ADR Decision 849
	 * made public on the side for them, and the four context-taking {@code validate} overloads it made public for
	 * chartsearchai's tests, which the compiler kept to the {@code reference} package before it, is listed in
	 * {@code chartsearchai-test/move-849-published.txt}, and no other class of the api reaches one, by a call, a class
	 * reference, or a descriptor or signature naming a published type, nor extends a class of the side, under whose
	 * name it would reach a published member. Each carries the side's rules with it, the module's "No" being
	 * {@code ratedAReasonToWithhold} and never {@code licensesWithholding}, and each new reader adds to what the side
	 * must keep once it is a module of its own. The list is checked first, each entry a public type or member the side
	 * declares, so a member renamed or dropped fails here rather than leaving its entry guarding nothing; the nine's
	 * reads of it are the positive control.
	 */
	@Test
	public void whatTheSidePublishedForTheNineIsReadByTheNineAlone() throws IOException {
		java.util.Set<String> published = publishedByTheMove();
		Path classes = apiClassesDirectory();
		Path impl = classes.resolve("org/openmrs/module/chartsearchai/api/impl");
		Path side = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.Map<String, javassist.bytecode.ClassFile> sides = new java.util.TreeMap<>();
		java.util.Map<Path, Boolean> others = new java.util.TreeMap<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class")).collect(
					java.util.stream.Collectors.toList())) {
				String simple = file.getFileName().toString();
				String top = simple.substring(0, simple.indexOf('$') < 0 ? simple.length() - ".class".length()
						: simple.indexOf('$'));
				if (file.getParent().equals(side)) {
					javassist.bytecode.ClassFile classFile = readClassFile(file);
					sides.put(classFile.getName(), classFile);
				} else {
					others.put(file, file.getParent().equals(impl) && THE_NINE.contains(top));
				}
			}
		}
		java.util.List<String> stale = new ArrayList<>();
		for (String entry : published) {
			int paren = entry.indexOf('(');
			if (paren < 0) {
				if (!sides.containsKey(entry) || !isOpen(entry, sides)) {
					stale.add(entry);
				}
				continue;
			}
			String head = entry.substring(0, paren);
			String owner = head.substring(0, head.lastIndexOf('.'));
			String name = head.substring(head.lastIndexOf('.') + 1);
			String parameters = entry.substring(paren);
			javassist.bytecode.ClassFile classFile = sides.get(owner);
			if (classFile == null || !isOpen(owner, sides) || classFile.getMethods().stream().noneMatch(m -> m.getName()
					.equals(name) && m.getDescriptor().startsWith(parameters)
					&& javassist.bytecode.AccessFlag.isPublic(m.getAccessFlags()))) {
				stale.add(entry);
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(java.util.Collections.emptyList(), stale,
			"precondition: each entry of the move's list is a public type or member of the side");
		java.util.Set<String> byTheNine = new java.util.TreeSet<>();
		java.util.Set<String> violations = new java.util.TreeSet<>();
		for (java.util.Map.Entry<Path, Boolean> each : others.entrySet()) {
			javassist.bytecode.ClassFile classFile = readClassFile(each.getKey());
			java.util.Set<String> reaches = publishedReaches(classFile.getConstPool(), published);
			if (each.getValue()) {
				byTheNine.addAll(reaches);
			} else {
				for (String reach : reaches) {
					violations.add(each.getKey().getFileName() + " reaches " + reach);
				}
				if (sides.containsKey(classFile.getSuperclass())) {
					violations.add(each.getKey().getFileName() + " extends " + classFile.getSuperclass());
				}
			}
		}
		org.junit.jupiter.api.Assertions.assertTrue(byTheNine.contains(
			"org.openmrs.module.chartsearchai.reference.PatientClinicalContextBuilder.build(Lorg/openmrs/Patient;)"),
			"positive control: the injector builds the patient's context through a member the move published, or the"
					+ " scan reads nothing and refuses nothing; it found " + byTheNine);
		org.junit.jupiter.api.Assertions.assertEquals(java.util.Collections.emptySet(), violations,
			"no class of the api but the nine reads what the move published on the side for them (ADR Decision 849):"
					+ " each brings the side's rules with it, and adds to what the side must keep once it is a module"
					+ " of its own");
	}

	/** {@code chartsearchai-test/move-849-published.txt}'s entries, its comments and blank lines left out. */
	private static java.util.Set<String> publishedByTheMove() throws IOException {
		java.util.Set<String> entries = new java.util.TreeSet<>();
		for (String line : Files.readAllLines(ModuleSourceRoot.apiRoot()
				.resolve("src/test/resources/chartsearchai-test/move-849-published.txt"))) {
			String entry = line.trim();
			if (!entry.isEmpty() && !entry.startsWith("#")) {
				entries.add(entry);
			}
		}
		return entries;
	}

	/**
	 * The entries of {@code published} that {@code pool} names: a type by a class reference, or by a descriptor or a
	 * signature naming it, a member by a method or a field reference, each as its owner, its name and its parameters'
	 * descriptors.
	 */
	private static java.util.Set<String> publishedReaches(javassist.bytecode.ConstPool pool,
			java.util.Set<String> published) {
		java.util.Set<String> types = new java.util.TreeSet<>();
		for (String entry : published) {
			if (entry.indexOf('(') < 0) {
				types.add(entry);
			}
		}
		java.util.Set<String> found = new java.util.TreeSet<>();
		for (int i = 1; i < pool.getSize(); i++) {
			int tag = pool.getTag(i);
			String reach = null;
			if (tag == javassist.bytecode.ConstPool.CONST_Class) {
				reach = pool.getClassInfo(i);
			} else if (tag == javassist.bytecode.ConstPool.CONST_Utf8) {
				found.addAll(typesNamedIn(pool.getUtf8Info(i), types));
			} else if (tag == javassist.bytecode.ConstPool.CONST_Methodref) {
				String type = pool.getMethodrefType(i);
				reach = pool.getMethodrefClassName(i) + "." + pool.getMethodrefName(i)
						+ type.substring(0, type.indexOf(')') + 1);
			} else if (tag == javassist.bytecode.ConstPool.CONST_Fieldref) {
				reach = pool.getFieldrefClassName(i) + "." + pool.getFieldrefName(i);
			}
			if (reach != null && published.contains(reach)) {
				found.add(reach);
			}
		}
		return found;
	}

	/**
	 * The types of {@code types}, each a binary name, that {@code text} names the way a descriptor or a signature does:
	 * {@code L}, the internal name, then {@code ;}, or {@code <} where type arguments follow.
	 */
	private static java.util.Set<String> typesNamedIn(String text, java.util.Set<String> types) {
		java.util.Set<String> named = new java.util.TreeSet<>();
		if (text.indexOf('L') < 0) {
			return named;
		}
		for (String type : types) {
			String internal = "L" + type.replace('.', '/');
			for (int at = text.indexOf(internal); at >= 0; at = text.indexOf(internal, at + 1)) {
				int end = at + internal.length();
				if (end < text.length() && (text.charAt(end) == ';' || text.charAt(end) == '<')) {
					named.add(type);
					break;
				}
			}
		}
		return named;
	}

	private static javassist.bytecode.ClassFile readClassFile(Path file) throws IOException {
		try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
			return new javassist.bytecode.ClassFile(in);
		}
	}

	/**
	 * Whether a class of another package can name {@code name}: it is public and, if nested, so is every class it sits
	 * in, by the {@code InnerClasses} flags, which carry a nested class's own access.
	 */
	private static boolean isOpen(String name, java.util.Map<String, javassist.bytecode.ClassFile> classes) {
		javassist.bytecode.ClassFile classFile = classes.get(name);
		javassist.bytecode.InnerClassesAttribute inner = (javassist.bytecode.InnerClassesAttribute) classFile
				.getAttribute(javassist.bytecode.InnerClassesAttribute.tag);
		if (inner != null) {
			for (int i = 0; i < inner.tableLength(); i++) {
				if (name.equals(inner.innerClass(i))) {
					String outer = inner.outerClass(i);
					return javassist.bytecode.AccessFlag.isPublic(inner.accessFlags(i)) && outer != null
							&& classes.containsKey(outer) && isOpen(outer, classes);
				}
			}
		}
		return javassist.bytecode.AccessFlag.isPublic(classFile.getAccessFlags());
	}

	/**
	 * The kept types and members {@code pool} names, each as its owner, name and descriptor: a type by a class
	 * reference, or by a descriptor or a signature naming it, of a parameter, a field, a local variable or a type
	 * argument.
	 */
	private static java.util.Set<String> keptReaches(javassist.bytecode.ConstPool pool, java.util.Set<String> keptTypes,
			java.util.Set<String> keptMembers) {
		java.util.Set<String> found = new java.util.TreeSet<>();
		for (int i = 1; i < pool.getSize(); i++) {
			int tag = pool.getTag(i);
			String reach = null;
			if (tag == javassist.bytecode.ConstPool.CONST_Class) {
				reach = keptTypes.contains(pool.getClassInfo(i)) ? pool.getClassInfo(i) : null;
			} else if (tag == javassist.bytecode.ConstPool.CONST_Utf8) {
				found.addAll(typesNamedIn(pool.getUtf8Info(i), keptTypes));
			} else if (tag == javassist.bytecode.ConstPool.CONST_Methodref) {
				reach = pool.getMethodrefClassName(i) + "." + pool.getMethodrefName(i) + pool.getMethodrefType(i);
			} else if (tag == javassist.bytecode.ConstPool.CONST_Fieldref) {
				reach = pool.getFieldrefClassName(i) + "." + pool.getFieldrefName(i) + pool.getFieldrefType(i);
			}
			if (reach != null && (keptTypes.contains(reach) || keptMembers.contains(reach))) {
				found.add(reach);
			}
		}
		return found;
	}

	/**
	 * No class of the api but the injector carries a clause the injector keeps from the model's prompt,
	 * {@code FINDING_UNCORROBORATED_MATCH} and {@code FINDING_CHART_ORDER_LEAD}, or a lead of the reading's three
	 * sections, package-private with them: each is evidence inside a finding, and a prompt or a question to the model
	 * carrying one would teach it a third strength class, which ADR Decision 44 refused. Package-private kept
	 * {@code LlmProvider} and {@code LlmInferenceService} from them while they sat in another package; since the move
	 * of ADR Decision 849 they share the injector's, so this reads every class file of the api, where a constant a
	 * class used is written in as the clause's text.
	 */
	@Test
	public void noClassButTheInjectorCarriesTheClausesItKeepsFromThePrompt() throws IOException {
		java.util.Map<String, java.util.Set<String>> carriers = new java.util.TreeMap<>();
		for (String clause : new String[] { DrugReferenceInjector.FINDING_UNCORROBORATED_MATCH,
				DrugReferenceInjector.FINDING_CHART_ORDER_LEAD, DrugReferenceInjector.RECORDED_READING_LEAD,
				DrugReferenceInjector.NOT_RECORDED_READING_LEAD, DrugReferenceInjector.UNCORROBORATED_READING_LEAD }) {
			java.util.Set<String> found = new java.util.TreeSet<>();
			try (java.util.stream.Stream<Path> tree = Files.walk(apiClassesDirectory())) {
				for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
						.collect(java.util.stream.Collectors.toList())) {
					if (constantPoolStrings(file).stream().anyMatch(s -> s.contains(clause.trim()))) {
						String simple = file.getFileName().toString();
						found.add(simple.substring(0, simple.indexOf('$') < 0 ? simple.length() - ".class".length()
								: simple.indexOf('$')));
					}
				}
			}
			carriers.put(clause.trim(), found);
		}
		java.util.Map<String, java.util.Set<String>> expected = new java.util.TreeMap<>();
		for (String clause : carriers.keySet()) {
			expected.put(clause, new java.util.TreeSet<>(java.util.Arrays.asList("DrugReferenceInjector")));
		}
		org.junit.jupiter.api.Assertions.assertEquals(expected, carriers, "the api classes carrying each clause the"
				+ " injector keeps from the model's prompt (ADR Decisions 44, 849): the injector writes it inside a"
				+ " finding, and no prompt or question to the model may carry it");
	}

	/**
	 * The top-level simple names of the api's classes outside the side's folder that call {@code method} of
	 * {@code owner}, by a {@code CONSTANT_Methodref} naming both, a method reference's included: a call rather than the
	 * name, which a field, a local variable or another class's method of that name would carry as well.
	 */
	private static java.util.Set<String> classesOutsideTheSideCalling(String owner, String method) throws IOException {
		Path classes = apiClassesDirectory();
		Path side = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.Set<String> found = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class")).filter(f -> !f.getParent().equals(side))
					.collect(java.util.stream.Collectors.toList())) {
				javassist.bytecode.ConstPool pool;
				try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
					pool = new javassist.bytecode.ClassFile(in).getConstPool();
				}
				for (int i = 1; i < pool.getSize(); i++) {
					if (pool.getTag(i) == javassist.bytecode.ConstPool.CONST_Methodref
							&& owner.equals(pool.getMethodrefClassName(i)) && method.equals(pool.getMethodrefName(i))) {
						String simple = file.getFileName().toString();
						found.add(simple.substring(0, simple.indexOf('$') < 0 ? simple.length() - ".class".length()
								: simple.indexOf('$')));
					}
				}
			}
		}
		return found;
	}

	/**
	 * The top-level simple names of the api's classes outside the side's folder whose constant pool holds a string
	 * containing {@code fragment}: a name, a reflective lookup of it and a longer literal carrying it alike.
	 */
	private static java.util.Set<String> classesOutsideTheSideHolding(String fragment) throws IOException {
		return classesOutsideTheSideWhosePool(pool -> pool.stream().anyMatch(s -> s.contains(fragment)));
	}

	/**
	 * The top-level simple names of the api's classes outside the side's folder whose constant pool holds
	 * {@code name}.
	 */
	private static java.util.Set<String> classesOutsideTheSideNaming(String name) throws IOException {
		return classesOutsideTheSideWhosePool(pool -> pool.contains(name));
	}

	/**
	 * The top-level simple names of the api's classes outside the side's folder whose constant pool's strings
	 * {@code holds} accepts.
	 */
	private static java.util.Set<String> classesOutsideTheSideWhosePool(
			java.util.function.Predicate<List<String>> holds) throws IOException {
		Path classes = apiClassesDirectory();
		Path side = classes.resolve("org/openmrs/module/chartsearchai/reference");
		java.util.Set<String> found = new java.util.TreeSet<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class")).filter(f -> !f.getParent().equals(side))
					.collect(java.util.stream.Collectors.toList())) {
				if (holds.test(constantPoolStrings(file))) {
					String simple = file.getFileName().toString();
					found.add(simple.substring(0, simple.indexOf('$') < 0 ? simple.length() - ".class".length()
							: simple.indexOf('$')));
				}
			}
		}
		return found;
	}

	/**
	 * {@code DrugReferenceInjector.inject} has exactly ONE arity, and that is what keeps the
	 * chart-read verdict reaching the answer (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/247">#247</a>).
	 *
	 * <p>The sink carrying that verdict was added by WIDENING the signature rather than by adding an
	 * overload beside it, so every stale test double became a compile error instead of a green test
	 * that stubs nothing. Add a narrower arity back — for a caller that "does not need the sink",
	 * which is the natural next edit — and the two coexist quietly: production keeps calling the wide
	 * one, doubles keep overriding whichever they were written against, and the ones that picked the
	 * narrow one go inert without failing. That is not hypothetical on this codebase;
	 * {@code DrugSafetyValidator.validate}'s javadoc records it happening, and records that a review
	 * of the commit that added the overload did not find it.
	 *
	 * <p>Structural rather than behavioural because nothing observable separates the two worlds on
	 * the day the overload is added: the spellings are equal and the suite stays green. What changes
	 * is only what a LATER edit can do silently.
	 *
	 * <p>Reflection rather than the class-file walk beside it, which is the idiom this tree already
	 * uses for "what does this class declare" and needs no descriptors. It counts DECLARED methods
	 * of that name, so a private helper called {@code inject} trips it too. Deliberate: the rule is
	 * that this name is one entry point.
	 */
	@Test
	public void theInjectorExposesExactlyOneInjectArity() {
		List<String> arities = new ArrayList<>();
		for (java.lang.reflect.Method method : DrugReferenceInjector.class.getDeclaredMethods()) {
			if ("inject".equals(method.getName())) {
				arities.add(java.util.Arrays.toString(method.getParameterTypes()));
			}
		}
		org.junit.jupiter.api.Assertions.assertFalse(arities.isEmpty(),
				"no method named inject was found on DrugReferenceInjector at all, so this guard "
						+ "just passed by discovering nothing");
		org.junit.jupiter.api.Assertions.assertEquals(1, arities.size(),
				"DrugReferenceInjector.inject must have exactly one arity, so a test double written "
						+ "against a stale signature fails to compile rather than going silently inert on "
						+ "the production path (issue #247). Found: " + arities);
	}

	/**
	 * @return the descriptor of every constructor {@code classFile} DECLARES, read from its method
	 *         table rather than picked out of the constant pool by shape.
	 *
	 *         <p>The distinction is the guard's whole correctness. Selecting pool strings by a
	 *         descriptor prefix hardcodes the leading parameter types, so a constructor added with a
	 *         different signature never joins the forbidden set and its callers are never checked —
	 *         measured by a review agent, which added such an arity plus a caller and left the guard
	 *         green. The method table has no such blind spot, and it costs one more walk: past the
	 *         pool, the access flags, this/super, the interfaces and the fields, skipping each
	 *         attribute by its own declared length.
	 */
	private static List<String> constructorDescriptors(Path classFile) throws IOException {
		java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(java.nio.file.Files.readAllBytes(classFile));
		List<String> pool = readConstantPool(in);
		in.position(in.position() + 6);
		// Read the count into a local FIRST: getShort() advances the buffer, and the argument to
		// position(...) evaluates in.position() before it does — so the inline form silently loses the
		// two bytes the count itself occupies. That is what this walk got wrong on its first run, and
		// it surfaced as an attribute length read out of the middle of a method body.
		int interfaces = in.getShort() & 0xFFFF;
		in.position(in.position() + 2 * interfaces);
		skipFields(in);
		List<String> descriptors = new ArrayList<>();
		int methods = in.getShort() & 0xFFFF;
		for (int i = 0; i < methods; i++) {
			in.getShort();
			String name = pool.get(in.getShort() & 0xFFFF);
			String descriptor = pool.get(in.getShort() & 0xFFFF);
			skipAttributes(in);
			if ("<init>".equals(name)) {
				descriptors.add(descriptor);
			}
		}
		return descriptors;
	}

	/** Skips the field table, whose entries have a method's shape: access, name, descriptor, attributes. */
	private static void skipFields(java.nio.ByteBuffer in) {
		int fields = in.getShort() & 0xFFFF;
		for (int i = 0; i < fields; i++) {
			in.position(in.position() + 6);
			skipAttributes(in);
		}
	}

	/** Skips an attribute table by each attribute's own declared length. */
	private static void skipAttributes(java.nio.ByteBuffer in) {
		int attributes = in.getShort() & 0xFFFF;
		for (int i = 0; i < attributes; i++) {
			in.getShort();
			int length = in.getInt();
			in.position(in.position() + length);
		}
	}

	/**
	 * @return every {@code CONSTANT_Utf8} entry in {@code classFile}'s constant pool, walked by the
	 *         class-file format's own lengths rather than scanned for. A regex over the raw bytes runs
	 *         past the end of a descriptor into whatever follows it in the pool — measured while
	 *         writing this, where it turned three unrelated method descriptors into one 629-character
	 *         string. Long-and-double entries take two pool slots, which is the one thing a walk like
	 *         this gets wrong if it does not know it.
	 */
	private static List<String> constantPoolStrings(Path classFile) throws IOException {
		List<String> slots = readConstantPool(
				java.nio.ByteBuffer.wrap(java.nio.file.Files.readAllBytes(classFile)));
		List<String> present = new ArrayList<>();
		for (String slot : slots) {
			if (slot != null) {
				present.add(slot);
			}
		}
		return present;
	}

	/**
	 * Reads the constant pool and leaves {@code in} positioned immediately after it, so a caller that
	 * needs the method table can carry on from there.
	 *
	 * @return the pool BY SLOT, with a null wherever the entry is not a {@code CONSTANT_Utf8}. Slot
	 *         indexes are 1-based in the class file and 0-based here, so slot {@code n} is element
	 *         {@code n - 1}. Returning only the strings, in encounter order, would be the obvious
	 *         shape and is wrong for the method table, whose name and descriptor indexes are SLOT
	 *         numbers — every non-Utf8 entry between them would shift the answer.
	 */
	private static List<String> readConstantPool(java.nio.ByteBuffer in) {
		in.position(8);
		int count = in.getShort() & 0xFFFF;
		List<String> slots = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			slots.add(null);
		}
		for (int slot = 1; slot < count; slot++) {
			int tag = in.get() & 0xFF;
			switch (tag) {
				case 1:
					byte[] utf = new byte[in.getShort() & 0xFFFF];
					in.get(utf);
					slots.set(slot, new String(utf, java.nio.charset.StandardCharsets.UTF_8));
					break;
				case 7: case 8: case 16: case 19: case 20:
					in.position(in.position() + 2);
					break;
				case 15:
					in.position(in.position() + 3);
					break;
				case 5: case 6:
					in.position(in.position() + 8);
					slot++;
					break;
				default:
					in.position(in.position() + 4);
					break;
			}
		}
		return slots;
	}

	// --- Infrastructure ---

	/** Cache of file name → lines, populated once by {@link #loadAllSources}. */
	private static java.util.Map<String, List<String>> sourceCache;

	/** {@link #localServerSources}' merge of both trees, built once for the same reason. */
	private static java.util.Map<String, List<String>> localServerSourceCache;

	/**
	 * Most rules in this class scan this map, so an EMPTY or WRONG map made all of those
	 * pass vacuously — a structural guard that reads nothing reports no violations. That was not
	 * hypothetical: forcing {@link ModuleSourceRoot#apiRoot()} to an unrelated directory USED TO
	 * leave this class entirely green. It no longer does; the cache asserts its own sanity before
	 * any rule reads it, and the same mutation now reddens the rules that read it.
	 *
	 * <p><b>A rule that reads its own tree rather than this cache owes itself both assertions
	 * inline</b>, and needs both: existence alone is not enough, because the sibling {@code omod}
	 * module has the same package path, so a root pointed there exists and reads the wrong tree. No
	 * count of such rules is published here and none should be — look for the pair in any rule that
	 * reads its own tree, rather than for a list of which ones do. The two that do today read
	 * {@code target/classes}, and each carries the pair as a canary on what it FOUND rather than on
	 * the root merely existing, which is the stronger form: a wrong root reads something.
	 */
	private static java.util.Map<String, List<String>> getSourceCache()
			throws IOException {
		if (sourceCache == null) {
			sourceCache = new java.util.LinkedHashMap<>();
			Files.walkFileTree(SRC_ROOT, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file,
						BasicFileAttributes attrs) throws IOException {
					if (file.toString().endsWith(".java")) {
						sourceCache.put(file.getFileName().toString(),
								Files.readAllLines(file));
					}
					return FileVisitResult.CONTINUE;
				}
			});
		}
		org.junit.jupiter.api.Assertions.assertFalse(sourceCache.isEmpty(),
				"precondition: the source scan found no .java files under " + SRC_ROOT + " — every rule "
						+ "in this class would pass vacuously, so this fails instead of reporting no "
						+ "violations");
		org.junit.jupiter.api.Assertions.assertTrue(sourceCache.containsKey("LlmProvider.java"),
				"precondition: the source scan did not find LlmProvider.java under " + SRC_ROOT + ", so "
						+ "it is reading the wrong tree — a wrong root scans SOMETHING and every rule "
						+ "then passes on files these rules were never written about");
		return sourceCache;
	}

	/**
	 * Both module trees, for #445's three rules about the local llama-server — the key on every
	 * request, the single client, and the single spelling of the loopback address.
	 *
	 * <p><b>Those rules are unconditional and the cache above is not.</b>
	 * {@code api/.../api/impl/CLAUDE.md} says nothing this module sends to its own subprocess may
	 * be proxy-routable and that no second client be built for it; {@link #getSourceCache} walks
	 * {@code api/src} alone. Measured: a default-proxy {@code HttpClient} added to
	 * {@code ChartSearchAiRestController} left the full root build green — and that class is where
	 * the patient's chart already passes through, so it is the likeliest home for a second client,
	 * not a remote corner. The two trees are scanned together rather than the rules being narrowed
	 * to the tree the scanner happened to read.
	 *
	 * <p>Keys are prefixed {@code omod/} so that a same-named file in the two modules cannot
	 * displace the other's entry — which would be a silent loss of coverage, the failure mode this
	 * whole class is about — and so a violation says which module it is in. An exclusion is matched
	 * with {@code find}, so it keeps working against a prefixed key.
	 *
	 * <p>A second WALKING root owes itself the pair of assertions {@link #getSourceCache} carries,
	 * for the reason {@code ModuleSourceRoot.apiRoot}'s javadoc gives: a walking caller handed the
	 * wrong root scans the wrong tree and then reports no violations. Hence the canary is a file
	 * that exists only in {@code omod}, so a root resolved to the api module fails rather than
	 * scanning it twice, and the count assertion is on what {@code omod} CONTRIBUTED rather than
	 * on the merged map being non-empty, which the api cache alone would satisfy.
	 */
	private static java.util.Map<String, List<String>> localServerSources() throws IOException {
		if (localServerSourceCache == null) {
			java.util.Map<String, List<String>> merged =
					new java.util.LinkedHashMap<>(getSourceCache());
			int fromApi = merged.size();
			Path omodRoot = ModuleSourceRoot.omodRoot();
			Files.walkFileTree(omodRoot, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file,
						BasicFileAttributes attrs) throws IOException {
					if (file.toString().endsWith(".java")) {
						merged.put("omod/" + file.getFileName(), Files.readAllLines(file));
					}
					return FileVisitResult.CONTINUE;
				}
			});
			org.junit.jupiter.api.Assertions.assertTrue(merged.size() > fromApi,
					"precondition: the scan of " + omodRoot + " added no .java files to the "
							+ fromApi + " from the api tree, so every rule reading both trees would "
							+ "pass vacuously over omod");
			org.junit.jupiter.api.Assertions.assertTrue(
					merged.containsKey("omod/ChartSearchAiRestController.java"),
					"precondition: the scan of " + omodRoot + " did not find "
							+ "ChartSearchAiRestController.java, so it is reading the wrong tree — a "
							+ "wrong root scans SOMETHING and these rules then pass on files they "
							+ "were never written about");
			localServerSourceCache = merged;
		}
		return localServerSourceCache;
	}

	/**
	 * The index one past the brace closing the block that opens at {@code openBrace}. Naive by
	 * design: it counts braces and knows nothing of strings, chars or comments, which is why each
	 * caller names the declarations it asks about rather than scanning for them, and why a region
	 * it is pointed at should be one a stray brace in a string or a comment cannot lengthen.
	 */
	private static int endOfBody(String source, int openBrace) {
		int depth = 0;
		for (int i = openBrace; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '{') {
				depth++;
			} else if (c == '}') {
				depth--;
				if (depth == 0) {
					return i + 1;
				}
			}
		}
		return source.length();
	}

	/** The 1-based line number of {@code offset} in {@code source}, for a violation a reader has to
	 *  be able to find. */
	private static int lineOf(String source, int offset) {
		int line = 1;
		for (int i = 0; i < offset; i++) {
			if (source.charAt(i) == '\n') {
				line++;
			}
		}
		return line;
	}

	/**
	 * Every occurrence of {@code pattern} in {@code sources}, outside the files
	 * {@code excludeFiles} names, reported as {@code file:line — message} with the offending line.
	 *
	 * <p><b>It matches each file's code JOINED, not line by line, and that is the whole point of
	 * its shape.</b> A pattern written with {@code \s*} between a receiver and its call — which is
	 * how {@link #onlyOneClientTalksToTheLocalServer} and
	 * {@link #everyLocalServerRequestCarriesTheModulesKey} are written, precisely so a formatter's
	 * whitespace cannot defeat them — was fed one line at a time, so the one whitespace character
	 * that matters, the newline, was the one it could not see. Measured: a second {@code HttpClient}
	 * built in {@code LocalLlmEngine} with the receiver on its own line, and used for the production
	 * {@code /health} request, passed the FULL api suite; so did a bare {@code HttpRequest} written
	 * the same way, which is the more consequential of the two because it sends no credential.
	 * {@code api/src/main} splits a receiver from its {@code .method()} on the next line often
	 * enough that this is not a contrived shape.
	 *
	 * <p>It reads {@link #codeLines}' stripping rather than skipping lines that LOOK like comments,
	 * which is what it did before and what a joined scan cannot do anyway — a line-leading
	 * {@code *} means nothing once the lines are one string. That also drops a trailing
	 * {@code // …} comment on a code line, which the previous form matched.
	 */
	private static List<String> scanForPattern(java.util.Map<String, List<String>> sources,
			Pattern pattern, String excludeFiles, String message) {
		List<String> violations = new ArrayList<>();
		Pattern excludePattern = Pattern.compile(excludeFiles);

		for (java.util.Map.Entry<String, List<String>> entry : sources.entrySet()) {
			String fileName = entry.getKey();
			if (excludePattern.matcher(fileName).find()) {
				continue;
			}
			String source = String.join("\n", codeLines(entry.getValue()));
			String[] lines = source.split("\n", -1);
			Matcher found = pattern.matcher(source);
			while (found.find()) {
				int line = lineOf(source, found.start());
				violations.add(fileName + ":" + line + " — " + message
						+ "\n    " + lines[line - 1].trim());
			}
		}
		return violations;
	}

	private static void assertNoViolations(List<String> violations) {
		if (!violations.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			sb.append(violations.size())
					.append(" architecture violation(s) found:\n\n");
			for (String v : violations) {
				sb.append("  - ").append(v).append("\n");
			}
			sb.append("\nSee the 'API surface rules' of CLAUDE.md, and of "
					+ "api/src/main/java/org/openmrs/module/chartsearchai/reference/CLAUDE.md and "
					+ "api/src/main/java/org/openmrs/module/chartsearchai/api/impl/CLAUDE.md for the "
					+ "drug-safety ones, for the correct methods to use.");
			fail(sb.toString());
		}
	}

	/**
	 * {@code PatientClinicalContext.activeDrugOrderReadCompleted()} is a CAUSE, and no second reader
	 * may build a verdict out of it — {@code chartReadForSafety()} is the conjunction of the two
	 * STAMPS and reaches this one through {@code activeDrugOrdersRead()}, which subtracts the order
	 * that was dropped.
	 *
	 * <p><b>Asked of the class files, because the realistic second reader is in another class.</b>
	 * Measured: changing {@code context.activeDrugOrdersRead()} to
	 * {@code context.activeDrugOrderReadCompleted()} at the one place {@code DrugReferenceInjector}
	 * gates its interaction-screen silence note left the whole build green; this case is what reddens
	 * on it now. That note then states
	 * that the reference data relates none of the patient's medications — a negative claim, in
	 * prompt-facing citable evidence, about a list a dropped order is missing from, which is the
	 * "never render silence as denial" rule of the reference package's own instructions reached
	 * fail-open. To reproduce it, note that the gate also requires
	 * {@code screenedSubstances.size() >= 2}, so the chart needs two orders that resolve BESIDE the
	 * dropped one; on a one-order chart the mutation is silent and this case would look vacuous. {@link #scanForPattern}, this class's whole-tree SOURCE rule, cannot express the
	 * question: its exclusions are keyed on file name and would excuse all of
	 * {@code DrugSafetyValidator}, where the allow-list below keys on the class file's PATH, so every
	 * class nested inside that one stays guarded.
	 *
	 * <p><b>What it does not reach.</b> The question is per class FILE, so a SECOND reader inside
	 * {@code DrugSafetyValidator} itself is invisible to it, and so is one inside
	 * {@code PatientClinicalContextBuilder} — which is on the list because the compiler records the
	 * accessor's name in its {@code LocalVariableTable}, not because it calls it, and which therefore
	 * drops off the list entirely under {@code -g:none} (the list being permissive, that is safe).
	 * Test classes are outside the walk, which reads {@code target/classes} only. All are named
	 * rather than guarded; an instruction walk is out of this class's scope for the reason its
	 * neighbours record.
	 */
	@Test
	public void noSecondClassNamesTheOrderReadCause() throws IOException {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		assertTrue(Files.isDirectory(classes),
				"no " + classes + "; a guard that discovers nothing forbids nothing");

		List<String> naming = new ArrayList<>();
		try (java.util.stream.Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.collect(java.util.stream.Collectors.toList())) {
				if (constantPoolStrings(file).contains(ORDER_READ_CAUSE)) {
					// The relative PATH, as both sibling walks in this class collect it: a bare simple
					// name would excuse a class of that name in any package.
					naming.add(classes.relativize(file).toString());
				}
			}
		}
		assertTrue(naming.contains(
				"org/openmrs/module/chartsearchai/reference/DrugSafetyValidator.class"),
				"the standing surface's operator message is the one legitimate reader of "
						+ ORDER_READ_CAUSE + " and no class file names it, so this guard is comparing "
						+ "nothing against nothing. Found: " + naming);

		List<String> unexpected = new ArrayList<>(naming);
		unexpected.removeAll(MAY_NAME_THE_ORDER_READ_CAUSE);
		assertEquals(new ArrayList<String>(), unexpected,
				unexpected + " names " + ORDER_READ_CAUSE + ", which is a CAUSE and not a stamp. Which "
						+ "of two things to do depends on what you are writing. Building a VERDICT out "
						+ "of it reads TRUE on a pass that completed the order read and then dropped an "
						+ "order from the list, so it certifies a medication list a prescription is "
						+ "missing from — ask activeDrugOrdersRead() instead, which subtracts that "
						+ "case. Writing an operator MESSAGE that has to say WHICH read failed is the "
						+ "legitimate reason to name it, and the stamp cannot answer that, so add the "
						+ "class file to MAY_NAME_THE_ORDER_READ_CAUSE and say here why (issue #421).");
	}

	/**
	 * A per-citation claim FRAGMENT is built in one place, {@code CitationGroundingVerifier}'s
	 * {@code newFragment}, which charges the answer's split allowance first — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/448">#448</a>.
	 *
	 * <p><b>Nothing behavioural can pin the ONE-PLACE half</b>, for the plain reason that a third
	 * splitter is a code path no existing case invokes: every case in
	 * {@code CitationGroundingVerifierTest} drives the two splitters that exist, so one added
	 * beside them answers identically on all of them while restoring the quadratic copy for the
	 * input shape the rule exists for — a marker-dense answer from a remote endpoint. The CHARGE
	 * half is a different matter and is well covered there: delete the charge from
	 * {@code newFragment} and the behavioural cases redden. This rule asserts it anyway, so that
	 * the two halves of one sentence are read in one place.
	 *
	 * <p><b>The allow-list is the two FACTORIES and not the methods that call them</b>, which is
	 * what makes the needle the construction rather than its neighbourhood. The two constructions
	 * are not interchangeable — the WHOLE-sentence one copies text the answer already holds, once
	 * per sentence, so it is linear and needs no allowance, while a FRAGMENT is one per MARKER and
	 * is the copy that multiplies — and each has a factory of its own,
	 * {@code newSentence} and {@code newFragment}, so no SPLITTER is allow-listed at all.
	 * An earlier form of this rule allow-listed
	 * {@code splitIntoCitedSentences(String, FragmentBudget)} instead, because the whole-sentence
	 * construction sat there; a reviewer then wrote an uncharged per-marker splitter into that same
	 * method — its natural home, since it already holds the budget and already constructed
	 * Sentences — and this rule stayed green.
	 *
	 * <p>It reads SOURCE TEXT, and the constant-pool idiom
	 * {@link #theOrderStopDateStampIsWrittenInOnePlace} uses cannot express this one: that helper
	 * records which CLASS FILE invokes a constructor, and {@code newFragment} and both splitters
	 * compile into the one outer class file, so it would report a single caller either way —
	 * whichever of them held the construction. The residue of reading source instead: a construction spelled
	 * some other way — a factory of its own that this needle does not name — is out of reach, the
	 * same residue {@link #classCodeFidelityCheckReachesMarkersOnlyThroughTheSharedDecodeStep}
	 * records for its own scan. And the allow-list is matched against the enclosing DECLARATION
	 * LINE, so a method whose own signature happens to spell one of the two factory names is
	 * admitted with them.
	 *
	 * <p><b>This rule bounds CONSTRUCTION and nothing else, which leaves two per-marker splitters
	 * it cannot see.</b> A reviewer wrote both and the suite stayed green on each. One calls the
	 * allow-listed whole-sentence factory once per marker — the construction is then legitimate,
	 * because it is that factory's own — and
	 * {@link #theWholeSentenceFactoryHasOneCallSiteAndItIsTheSentenceSplitter} is the rule that
	 * reaches it, within the residue its own javadoc states. The other goes through
	 * {@code newFragment} as it should but charges a {@code FragmentBudget} it made itself, which
	 * is bounded per sentence rather than per answer;
	 * {@link #aSplitAllowanceIsCreatedOnlyAtTheTwoAnswerEntryPoints} is the rule that reaches that
	 * one. Neither is a widening of this one, because neither is a question about where a
	 * {@code Sentence} is built.
	 */
	@Test
	public void aClaimFragmentIsBuiltOnlyThroughTheBudgetChargedFactory() throws IOException {
		List<String> lines = getSourceCache().get("CitationGroundingVerifier.java");
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: "
				+ "CitationGroundingVerifier.java was not found by the source scan, so this rule "
				+ "would pass vacuously");
		List<String> stripped = codeLines(lines);
		List<String> outside = new ArrayList<>();
		int constructions = 0;
		boolean factoryCharges = false;
		for (int i = 0; i < stripped.size(); i++) {
			String code = stripped.get(i);
			String method = enclosingMethodOf(stripped, i);
			if (code.contains("budget.charge(") && method.contains("newFragment(")) {
				factoryCharges = true;
			}
			if (!code.contains("new Sentence(")) {
				continue;
			}
			constructions++;
			if (method.contains("newFragment(") || method.contains("newSentence(")) {
				continue;
			}
			outside.add("line " + (i + 1) + ", in: " + method.trim());
		}
		assertTrue(constructions >= 2, "precondition: the scan found " + constructions
				+ " Sentence constructions in CitationGroundingVerifier.java. It expects one in each "
				+ "factory, newSentence and newFragment, so a smaller number means the needle has "
				+ "stopped matching and the rule passes vacuously.");
		assertTrue(factoryCharges, "newFragment must charge the answer's split allowance before it "
				+ "builds a fragment. Without that charge a marker-dense answer copies the "
				+ "cumulative prefix once per marker again, which is issue #448 — an "
				+ "OutOfMemoryError in the Tomcat JVM, not a bad verdict.");
		assertEquals(new ArrayList<String>(), outside, "a claim unit is constructed only inside one of "
				+ "CitationGroundingVerifier's two factories — newFragment for a per-citation "
				+ "fragment, which charges the answer's split allowance first (issue #448), and "
				+ "newSentence for a whole sentence, which needs none. Constructing one in a "
				+ "SPLITTER instead, where the budget is already to hand, reopens the quadratic copy "
				+ "with every behavioural case still green. Found at: " + outside);
	}

	/**
	 * The WHOLE-sentence factory {@code newSentence} has exactly ONE call site, and it is
	 * {@code splitIntoCitedSentences(String, FragmentBudget)} — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/448">#448</a>.
	 *
	 * <p><b>Why a second rule rather than a wider allow-list in the first.</b> Its neighbour above
	 * bounds where a {@code Sentence} is CONSTRUCTED, and {@code newSentence} is deliberately one
	 * of the two places that may construct one. So a per-marker splitter that CALLS that factory —
	 * {@code units.add(newSentence(sentence.text.substring(0, marker.end())))}, once per marker —
	 * satisfies the neighbour while rebuilding the uncharged cumulative-prefix copy #448 removed.
	 * A reviewer of this change wrote exactly that and the whole suite stayed green. Construction
	 * cannot tell the two uses apart, because the construction is the same one; the call COUNT can,
	 * because the factory copies text the answer already holds once per SENTENCE, so one caller is
	 * all it can have.
	 *
	 * <p><b>What this rule does not reach.</b> It counts call SITES in the source text and cannot
	 * see how often the site it admits RUNS, so rewriting the admitted caller's own loop to iterate
	 * markers instead of sentences leaves it green; whether THAT is silent is a question for the
	 * behavioural cases and not for this one, and it has not been measured. A call through a
	 * method reference is out of reach for the same reason its neighbour's residue names: this
	 * reads source text and understands no Java. A site is the text {@code newSentence(} on any
	 * code line but a declaration line that itself spells {@code Sentence newSentence(} — the skip
	 * that keeps the factory's own signature from counting as a call of it — so a call written on
	 * such a line, a one-line overload of the factory, is not counted; a call OF that overload is,
	 * because it spells the same name. A delegate under any other name is counted at its own call,
	 * wherever that sits, and reported at the delegate rather than at a splitter that uses it.
	 */
	@Test
	public void theWholeSentenceFactoryHasOneCallSiteAndItIsTheSentenceSplitter() throws IOException {
		List<String> lines = getSourceCache().get("CitationGroundingVerifier.java");
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: "
				+ "CitationGroundingVerifier.java was not found by the source scan, so this rule "
				+ "would pass vacuously");
		List<String> stripped = codeLines(lines);
		List<String> callers = new ArrayList<>();
		List<String> sites = new ArrayList<>();
		for (int i = 0; i < stripped.size(); i++) {
			String code = stripped.get(i);
			String method = enclosingMethodOf(stripped, i);
			if (method.equals(code) && code.contains("Sentence newSentence(")) {
				// The factory's own declaration line. enclosingMethodOf answers with the line
				// itself for a declaration, which is how a declaration is told from a call of it;
				// the name keeps a one-line delegate's or splitter's call from being skipped with it.
				continue;
			}
			for (int at = code.indexOf("newSentence("); at >= 0;
					at = code.indexOf("newSentence(", at + 1)) {
				callers.add(method.trim());
				sites.add("line " + (i + 1) + ", in: " + method.trim());
			}
		}
		assertEquals(java.util.Arrays.asList(
				"private static List<Sentence> splitIntoCitedSentences(String answer, "
						+ "FragmentBudget budget) {"),
				callers, "CitationGroundingVerifier.newSentence builds a WHOLE sentence and spends no "
						+ "split allowance, which is sound only while it is called once per sentence "
						+ "by the sentence splitter. A second call site — a per-marker splitter "
						+ "calling it once per MARKER — rebuilds the uncharged quadratic copy of "
						+ "issue #448 with every behavioural case green, and the construction rule "
						+ "beside this one cannot see it, because the construction it allow-lists is "
						+ "this factory's own. An EMPTY list means the needle stopped matching and "
						+ "this rule had gone vacuous. Found: " + sites);
	}

	/**
	 * A {@code FragmentBudget} is CREATED only at the two entry points that own one,
	 * {@code splitIntoCitedSentences(String)} and {@code splitIntoClauseScopedSentences(String)} —
	 * everything below them is handed the answer's budget as a parameter. Issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/448">#448</a>.
	 *
	 * <p><b>The slip the two-arg overload exists to prevent.</b> A splitter that goes through the
	 * allow-listed {@code newFragment} but hands it a budget it made itself is charged against an
	 * allowance nobody else spends, so its bound is per SENTENCE — S sentences each just under it
	 * cost S&times;B, the per-sentence cap ADR Decision 103 rejects as no bound at all. Both
	 * structural rules above stay green on it, because it constructs no {@code Sentence} of its own
	 * and calls no factory it should not; a reviewer of this change wrote it and the behavioural
	 * cases stayed green too, since every one of them drives the two splitters that exist.
	 *
	 * <p><b>What this rule does not reach.</b> It reads the words {@code new FragmentBudget}, so a
	 * budget handed out by a helper — a {@code freshBudget()} of its own — is out of reach, the
	 * same shape of residue its two neighbours record. And what it pins is the METHOD each creation
	 * sits in, not how often that line runs, so it would admit a creation moved inside a loop in
	 * one of the two methods it names. In the code as written a per-sentence budget THERE needs a
	 * SECOND creation — the entry point threads one budget through two calls, so it needs a
	 * variable — and a second one is reported: measured, by adding
	 * {@code new FragmentBudget()} to {@code splitIntoClauseScopedSentences}. That is a property of
	 * the code and not of this rule, so do not rely on it after restructuring either method.
	 */
	@Test
	public void aSplitAllowanceIsCreatedOnlyAtTheTwoAnswerEntryPoints() throws IOException {
		List<String> lines = getSourceCache().get("CitationGroundingVerifier.java");
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: "
				+ "CitationGroundingVerifier.java was not found by the source scan, so this rule "
				+ "would pass vacuously");
		List<String> stripped = codeLines(lines);
		List<String> owners = new ArrayList<>();
		List<String> sites = new ArrayList<>();
		for (int i = 0; i < stripped.size(); i++) {
			String code = stripped.get(i);
			for (int at = code.indexOf("new FragmentBudget("); at >= 0;
					at = code.indexOf("new FragmentBudget(", at + 1)) {
				String method = enclosingMethodOf(stripped, i);
				owners.add(method.trim());
				sites.add("line " + (i + 1) + ", in: " + method.trim());
			}
		}
		assertEquals(java.util.Arrays.asList(
				"static List<Sentence> splitIntoCitedSentences(String answer) {",
				"static List<Sentence> splitIntoClauseScopedSentences(String answer) {"),
				owners, "one ANSWER gets one split allowance, created at the two entry points that "
						+ "own one and threaded into everything below them (issue #448). A splitter "
						+ "that creates its own is bounded per SENTENCE, which ADR Decision 103 "
						+ "rejects because S sentences each just under the cap still cost S times "
						+ "it — and it passes both structural rules above and every behavioural "
						+ "case. An EMPTY list means the needle stopped matching and this rule had "
						+ "gone vacuous. Found: " + sites);
	}

	/**
	 * {@code AnswerCitations.restsOn} answers with a VIEW over the two sets a claim rests on, and
	 * neither it nor the {@code ClaimSupport} it returns builds their union — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/448">#448</a>.
	 *
	 * <p><b>Nothing behavioural pins this either, and the gap was measured rather than supposed.</b>
	 * The union it used to build was one fresh set per REFERENCE, each holding one entry per
	 * distinct marker in the answer and all of them retained for the length of the pass. Restoring
	 * it leaves {@code CitationGroundingVerifierTest} entirely green — measured, by putting the copy
	 * back and running it — while reintroducing the heap exhaustion ADR Decision 103's sweep
	 * measures: the verdicts are identical either way, so only the allocation tells the two apart,
	 * and a unit test cannot fail on a heap it has enough of.
	 *
	 * <p>Reads TWO BODIES by brace matching rather than the file: {@code restsOn}'s own, and the
	 * whole of {@code ClaimSupport}. The second is not a widening for its own sake — the view is
	 * two fields and a membership test, so collapsing them into one set inside the CONSTRUCTOR
	 * ({@code this.own = new HashSet<Integer>(own);}) restores the per-reference copy with
	 * {@code restsOn}'s own body untouched, and it is the obvious edit the first time a caller
	 * wants to ITERATE what a claim rests on rather than test membership. A collection built
	 * elsewhere in {@code AnswerCitations} — the constructor legitimately builds two — stays out of
	 * scope, since those are per ANSWER and not per reference.
	 *
	 * <p><b>It asks what the two bodies DO, not which spellings they avoid.</b> An earlier form
	 * listed five needles ({@code new HashSet}, {@code new LinkedHashSet}, {@code new TreeSet},
	 * {@code new ArrayList}, {@code addAll(}); a reviewer then wrote the same defensive copy fully
	 * qualified, {@code this.own = new java.util.HashSet<Integer>(own);} — an idiom native to this
	 * file, which carried {@code new java.util.HashSet<Integer>()} at {@code c430a960} — and the
	 * rule stayed green. So the question is now the positive shape those bodies have: they assign
	 * fields, construct a {@code ClaimSupport} and test membership, and nothing else. Every
	 * {@code new} in them must be a {@code ClaimSupport}, whatever the type is spelled like, and
	 * every CALL must be one of a named few — the second half is what reaches a copy made with no
	 * {@code new} at all, {@code Set.copyOf(own)} being the one this source level allows.
	 *
	 * <p><b>Residue.</b> A union assembled outside both bodies, by a helper this rule never reads,
	 * is out of reach — the same residue its neighbours record. A legitimate call added inside
	 * either body reddens this and has to be allow-listed, which is the cost of asking the question
	 * this way round and is paid deliberately. {@link #endOfBody} counts braces blind to
	 * strings, so an unbalanced one inside either body moves the region's end; comments cannot,
	 * because the region is cut from {@link #codeLines} output rather than the raw file.
	 */
	@Test
	public void theCitationsAClaimRestsOnAreAViewAndNotACopy() throws IOException {
		List<String> lines = getSourceCache().get("CitationGroundingVerifier.java");
		org.junit.jupiter.api.Assertions.assertNotNull(lines, "precondition: "
				+ "CitationGroundingVerifier.java was not found by the source scan, so this rule "
				+ "would pass vacuously");
		// Comments stripped, one entry per source line, so a line number here is the file's own and
		// a comment that merely NAMES a construction cannot redden the rule.
		String source = String.join("\n", codeLines(lines));
		java.util.List<String> mayBeCalled = java.util.Arrays.asList("ClaimSupport", "emptySet",
				"contains", "if", "for", "while", "switch", "return", "catch", "do", "assert",
				"synchronized", "this", "super", "new");
		List<String> built = new ArrayList<>();
		int constructions = 0;
		for (String declaration : new String[] { "ClaimSupport restsOn(",
				"private static final class ClaimSupport" }) {
			int start = source.indexOf(declaration);
			org.junit.jupiter.api.Assertions.assertTrue(start > 0,
					"precondition: \"" + declaration + "\" was not found in "
							+ "CitationGroundingVerifier.java, so this rule would pass vacuously over "
							+ "that half of it — the method may have been renamed or its return type "
							+ "changed, or the class declared some other way");
			org.junit.jupiter.api.Assertions.assertEquals(-1,
					source.indexOf(declaration, start + declaration.length()),
					"precondition: \"" + declaration + "\" occurs more than once in "
							+ "CitationGroundingVerifier.java, and this rule reads the FIRST — the "
							+ "others would go unscanned");
			int open = source.indexOf('{', start);
			String body = source.substring(open, endOfBody(source, open));
			Matcher construction = Pattern.compile("\\bnew\\b").matcher(body);
			while (construction.find()) {
				// Everything between `new` and whichever of these opens the argument list, the
				// array bound or the anonymous body — so the TYPE, however it is qualified.
				int typeEnd = construction.end();
				while (typeEnd < body.length() && "([{;".indexOf(body.charAt(typeEnd)) < 0) {
					typeEnd++;
				}
				String type = body.substring(construction.end(), typeEnd).trim();
				if ("ClaimSupport".equals(type)) {
					constructions++;
					continue;
				}
				built.add("line " + lineOf(source, open + construction.start()) + ", in " + declaration
						+ ": constructs " + type);
			}
			Matcher call = Pattern.compile("\\b(\\w+)\\s*\\(").matcher(body);
			while (call.find()) {
				if (mayBeCalled.contains(call.group(1))) {
					continue;
				}
				built.add("line " + lineOf(source, open + call.start()) + ", in " + declaration
						+ ": calls " + call.group(1) + "(");
			}
		}
		assertTrue(constructions >= 2, "precondition: the scan found " + constructions
				+ " ClaimSupport constructions across the two bodies. It expects one in restsOn and "
				+ "one for ClaimSupport.NONE, so a smaller number means the needle has stopped "
				+ "matching and the rule passes vacuously.");
		assertEquals(new ArrayList<String>(), built, "AnswerCitations.restsOn must answer with a "
				+ "ClaimSupport view over the two sets and never build their union — neither in its "
				+ "own body nor one constructor deeper, inside ClaimSupport: it is called once per "
				+ "reference and the claim's own set holds one entry per distinct marker in the "
				+ "answer, so a copy is the reference count times the marker count, live at once "
				+ "(issue #448). These two bodies assign fields, construct a ClaimSupport and test "
				+ "membership, and that is the whole of what they may do; anything else reported "
				+ "here is either that copy under another spelling or a legitimate addition, and a "
				+ "legitimate one belongs in this rule's allow-list with a note saying why. "
				+ "Found: " + built);
	}

	/**
	 * The declaration the line at {@code index} sits under — the nearest line above it indented ONE
	 * tab that opens a signature OR declares a nested class, which is how this file declares both.
	 *
	 * <p><b>The nested-class arm is the load-bearing half, and it was added after a mutation walked
	 * through without it.</b> A nested class's own members are indented two tabs, so a signature-only
	 * scan walks past them to whatever one-tab declaration precedes the CLASS — and
	 * {@code Sentence} is declared immediately after {@code newFragment}, so a fragment constructed
	 * inside {@code Sentence} resolved to the allow-listed factory and the rule above stayed green
	 * on exactly the regression it exists for. Returning the class declaration instead makes such a
	 * construction match no allow-listed method and be reported.
	 */
	private static String enclosingMethodOf(List<String> stripped, int index) {
		for (int i = index; i >= 0; i--) {
			String line = stripped.get(i);
			if (line.length() < 2 || line.charAt(0) != '\t' || line.charAt(1) == '\t') {
				continue;
			}
			String trimmed = line.trim();
			if (trimmed.startsWith("}")) {
				continue;
			}
			if (trimmed.contains("class ") || trimmed.contains("interface ")
					|| trimmed.contains("enum ")) {
				return line;
			}
			if (line.indexOf('(') > 0) {
				return line;
			}
		}
		return "<file scope>";
	}
}
