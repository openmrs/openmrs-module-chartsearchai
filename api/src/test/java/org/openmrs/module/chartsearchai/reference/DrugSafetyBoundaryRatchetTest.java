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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;
import org.opentest4j.AssertionFailedError;

/**
 * What the drug-safety side reaches of the rest of chartsearchai, and that it reaches nothing new (ADR
 * Decision 827).
 *
 * <p>The drug-safety check is to change and release on its own, in a module that knows nothing of
 * chartsearchai, so that a caller with no chartsearchai — the O3 order basket first — can use it (ADR
 * Decision 826). Until it moves it lives in chartsearchai's {@code reference} package, which holds it alone since
 * the move of ADR Decision 849, and nothing at compile time stops a change from reaching into
 * chartsearchai from it. This guard does. It fails on any reference into the rest of chartsearchai that
 * {@link #WHAT_IT_REACHES} does not list, and on any it lists that the side no longer makes, so the list
 * is always exactly what is left to cut.
 *
 * <p><b>The drug-safety side is the classes declared in the files this guard reads</b>: every source file in
 * the {@code reference} package's folder and its subfolders, linked ones included, which since the move of ADR
 * Decision 849 holds the side alone. Every class the module's other source files declare is chartsearchai's,
 * whatever its package, and a package is chartsearchai's when it holds a class of chartsearchai's and none of
 * the side's. A file added to the folder is read as the side's, so a new class that reaches into chartsearchai
 * fails here rather than passing unseen. Every class those files declare must be one the build
 * compiled, by the name its classes folder lists, and none one a file of chartsearchai's declares or nests in
 * one it declares, so a file the build skips, as one its default excludes name, fails here rather than
 * declaring a class this guard alone sees, or one in place of chartsearchai's.
 *
 * <p><b>An entry is a declaration of chartsearchai's that javac binds a name in the side's source to</b>, one
 * javac writes in itself included: the side's sources are attributed by the JDK's own compiler, at the build's
 * source level and, as the build compiles them, against the API of the JDK running it, and against the classpath
 * the build compiles them against, the module's classes and no library of test or runtime scope, reading no
 * source file off it nor any class file of the side's own, and every name that binds to a class of
 * chartsearchai's, or to a member of one, is listed — an import, a type, a call, a field, a constant, a class
 * literal, and what javac writes in itself as it attributes the source: the type of a {@code var} or of a
 * lambda's parameter, the type arguments it infers for an anonymous
 * class's diamond, the constructor it writes into an anonymous class, with its superclass constructor's
 * parameter and exception types, a constructor's call of its superclass's constructor where the source makes
 * none, and the {@code value} an annotation sets without naming it. A method or constructor is listed with its
 * parameters, so each overload is an entry of its own, and a call as the method javac binds it to, an override
 * where it binds to one. A method of the side lists every method of chartsearchai's it overrides, against the
 * file of the class declaring it; and where a class of the side's inherits it from another and it overrides
 * one there alone, against that class's file. A static import is listed by the name it imports, written apart
 * from a read of a field of that name, as a member of each class of chartsearchai's that declares a member
 * javac imports by it: a static member of that name that the imported class has, declared or inherited and not
 * hidden, and that is public, or is not private and is declared in the file's own package. An on-demand import
 * is listed by the package or type it opens. It is read from the source and never from the class files,
 * because javac writes no trace of a constant it inlines into a string concatenation, and a constant's owner
 * is all the class file keeps of any other. Comments are not read.
 *
 * <p><b>An entry moves with its binding</b>, and a moved binding is the one kind of new entry to list rather
 * than cut. A binding moves where the code that makes a new entry was the side's before the change and already
 * reached chartsearchai in the entry's place, and where the change touched that code, it only removed a
 * reference to chartsearchai from it, moved it from one file of the side's to another, or followed a
 * declaration of chartsearchai's that it named to the name, place or parameters the change gave that
 * declaration. The code reached chartsearchai in the entry's place where the class it reaches the entry's
 * declaration through, the class it calls or reads it on, imports it from or finds it in, already had a member
 * of that name that the code bound to or imported, one of chartsearchai's, or one that a class of
 * chartsearchai's inherits from outside chartsearchai or, as an interface does the public methods of
 * {@code Object}, declares implicitly; where a method of the side's overrides one of a class that already had
 * a member of that name and those parameters which the method overrode; where the code bound, through a
 * reference the change removed from it, to a declaration of chartsearchai's, and comes to bind, through
 * another reference its file makes to chartsearchai, to a member that the class it reaches it through already
 * had; and where the entry names a declaration the code followed, or the class holding it. A type is otherwise
 * in an entry's place only for code that named it before, so a type of chartsearchai's that code comes to name
 * is reached anew, whether the side writes the name or javac writes it in, as javac does for a {@code var}
 * whose initializer a change gives another type. A change of chartsearchai's moves one where it adds, for
 * example, an overload closer to a call of one of its methods, or an override of a method that a method of the
 * side's overrides, in a class between the two; where it adds or takes away an override of a method that a
 * call on one of its values runs; or where it renames or moves a declaration the side names, or changes its
 * parameters, and the side's code follows. A change of the side's moves one only by removing a reference to
 * chartsearchai or by moving code between its files: removing a static import can hand a call to an on-demand
 * one, removing a constructor's call of its superclass's constructor hands the call to the one javac makes in
 * its place, removing an interface from a class can hand its override of the interface's method to a subclass
 * that still implements the interface, and code moved to another file of the side's, in a rename or a split,
 * takes what it reaches with it. Every other new entry is cut, whichever side's change made it: a name of the
 * side's can come to find, in a class where it found no member of that name, one chartsearchai adds, as a
 * field chartsearchai adds to a class of chartsearchai's that a nested class of the side's extends, found
 * before one of the class it is nested in, or a member class it adds there, found before a class the file
 * imports; a method of the side's can come to override a method chartsearchai adds to an interface or a class
 * where it overrode none of that name and those parameters, and a static import to name a static member
 * chartsearchai adds to a class where it imported none of that name, whatever either reached elsewhere before;
 * removing an import can hand a name to a class of chartsearchai's that the file reaches through nothing else,
 * as a package-private one in the side's own package; code that was chartsearchai's brings all it reaches to
 * the side, as a class moved into the side's folder, or code moved into one of the side's files, and while that
 * code is chartsearchai's, it belongs outside that folder; and removing the side's last class from a package makes
 * an on-demand import of the package one of chartsearchai's. Where a change of chartsearchai's makes such an entry,
 * whoever makes it restores what the side bound, by qualifying the name or renaming a member, cuts the side's
 * reference to what it changes, or gives the change up.
 *
 * <p><b>What it does not list</b> is a value that is chartsearchai's by meaning and not by name, such as one
 * of chartsearchai's global properties named by a string literal rather than through its constant; and a
 * chartsearchai type a file needs where javac binds no name in it, such as a lambda's target, the
 * {@code close()} a try-with-resources calls, the {@code iterator()} an enhanced {@code for} calls on an
 * {@code Iterable} and what a {@code switch} on an enum calls of it, which javac writes in only when it lowers
 * the code after attributing it, the container javac makes of an annotation the source repeats, which it
 * attributes apart from the source's tree, the type of a value the file passes straight on, but where javac
 * infers it for an anonymous class's diamond or writes it into an anonymous class's constructor, or a lambda's
 * parameter whose type is a wildcard javac captures, {@code ? extends X}, for which javac writes in a type
 * variable of its own. Each reaches the file only through a name that is listed where it is written, the
 * chartsearchai member a value comes from, the side's declaration of its type, or the annotation repeated, so
 * a list cut to nothing leaves no such type behind.
 *
 * <p><b>The side's tests are read the same way, into a list of their own</b>, {@link #WHAT_ITS_TESTS_REACH} (ADR
 * Decision 850): every source file in the {@code reference} package's folder of the module's test sources and its
 * subfolders, linked ones included, is a test of the side's, and every class the module's other main and test source
 * files declare is chartsearchai's. They are attributed as the build compiles them, against the module's test classes,
 * then its main classes, then the libraries of every scope, the side's main classes counting as the side's, and every
 * class they declare must be one the build compiled into the module's test classes, and none one a file of
 * chartsearchai's declares or nests in one it declares. What they reach of the test infrastructure ADR Decision 841
 * counts as any module's tests' own is not listed: {@link #TEST_INFRASTRUCTURE} and
 * {@link #TEST_INFRASTRUCTURE_DIGEST}. Nor is what a test reaches of chartsearchai otherwise than by a name, as the
 * module's Spring context a context-sensitive test runs in, or a file it reads by its path.
 */
public class DrugSafetyBoundaryRatchetTest {

	private static final String MODULE = "org.openmrs.module.chartsearchai.";

	private static final String PACKAGE = MODULE + "reference";

	/**
	 * Every reference the drug-safety side makes into the rest of chartsearchai, as {@code source -> target}: the
	 * source is the side's file, by its path in the {@code reference} package's folder without {@code .java}, as
	 * {@code DrugSafetyValidator} or {@code sub/Name}, and every class in the target is named by its binary name
	 * in full, which no two classes javac sees share. It is a type ({@code type X}), a field or constant
	 * ({@code X.NAME}), a method or constructor with its parameters' erased types ({@code X.name(int)},
	 * {@code X.<init>(java.lang.String)}), the name a static import imports ({@code import static X.name}, apart
	 * from a read of a field of that name), or the package an on-demand import opens ({@code package p}). Each is
	 * one still to cut, so this list may only shrink, but for an entry that moves with its binding.
	 */
	private static final List<String> WHAT_IT_REACHES = Collections.<String> emptyList();

	/**
	 * Every reference the drug-safety side's tests make into the rest of chartsearchai, as
	 * {@link #WHAT_IT_REACHES} lists the side's: the source is the test's file, by its path in the {@code reference}
	 * package's folder of the module's test sources without {@code .java}, and the target names a class of
	 * chartsearchai's main or test sources, but for what {@link #TEST_INFRASTRUCTURE} and
	 * {@link #TEST_INFRASTRUCTURE_DIGEST} name, which is not listed. Each is one still to cut, so this list may only
	 * shrink, but for an entry that moves with its binding.
	 */
	private static final List<String> WHAT_ITS_TESTS_REACH = Arrays.asList(
		"ActiveOrderContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ORDER_RECORD",
		"ActiveOrderContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chartWithTheOrderRecord",
		"ActiveOrderContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ORDER_RECORD",
		"ActiveOrderContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chartWithTheOrderRecord()",
		"ActiveOrderContraindicationTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$PatientChart.getMappings()",
		"ActiveOrderContraindicationTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping.getIndex()",
		"ActiveOrderContraindicationTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping.getText()",
		"ActiveOrderContraindicationTest -> type org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport",
		"ActiveOrderContraindicationTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer",
		"ActiveOrderContraindicationTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$PatientChart",
		"ConditionMediatedFindingTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer",
		"ConditionMediatedFindingTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping",
		"DrugSafetyValidatorEchoScopingTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping.<init>(int,java.lang.String,java.lang.String,java.util.Date,java.lang.String)",
		"DrugSafetyValidatorEchoScopingTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer",
		"DrugSafetyValidatorEchoScopingTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping",
		"EndedOrderFindingReferentTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.STOPPED",
		"EndedOrderFindingReferentTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.orderRecord",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.STOPPED",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chartOf(org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping[])",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.drugOrderRecord(int,java.lang.String,java.lang.Boolean,java.util.Date)",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.oneRecordChart()",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.orderRecord(int,java.lang.String,java.lang.Boolean)",
		"EndedOrderFindingReferentTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$PatientChart.getMappings()",
		"EndedOrderFindingReferentTest -> type org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport",
		"EndedOrderFindingReferentTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer",
		"EndedOrderFindingReferentTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$PatientChart",
		"SubjectMatterScopedContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ASPIRIN_ALLERGY_RECORD",
		"SubjectMatterScopedContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ORDER_RECORD",
		"SubjectMatterScopedContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.TUMOUR_RECORD",
		"SubjectMatterScopedContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ULCER_RECORD",
		"SubjectMatterScopedContraindicationTest -> import static org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chart",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ASPIRIN_ALLERGY_RECORD",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ORDER_RECORD",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.TUMOUR_RECORD",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.ULCER_RECORD",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport.chart(org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping[])",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$PatientChart.getMappings()",
		"SubjectMatterScopedContraindicationTest -> org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping.<init>(int,java.lang.String,java.lang.String,java.util.Date,java.lang.String)",
		"SubjectMatterScopedContraindicationTest -> type org.openmrs.module.chartsearchai.ChartSearchAiConstants",
		"SubjectMatterScopedContraindicationTest -> type org.openmrs.module.chartsearchai.api.impl.DrugReferenceChartTestSupport",
		"SubjectMatterScopedContraindicationTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer",
		"SubjectMatterScopedContraindicationTest -> type org.openmrs.module.chartsearchai.serializer.PatientChartSerializer$RecordMapping");

	/**
	 * The test classes of chartsearchai's that the side's tests use as any module's tests would their own (ADR Decision
	 * 841), whose entries {@link #WHAT_ITS_TESTS_REACH} does not list: an entry whose target is a declaration of one of
	 * them, or of a class nested in one, as its type, a member or a static import of a member.
	 */
	private static final List<String> TEST_INFRASTRUCTURE = Arrays.asList(MODULE + "LogCapture",
		MODULE + "ModuleSourceRoot");

	/**
	 * The entries of one member of one more test class of chartsearchai's, {@code ModelManifest}, that ADR Decision
	 * 841 counts as {@link #TEST_INFRASTRUCTURE}: its digest, called or statically imported. Its other members read
	 * chartsearchai's model manifest, and are listed.
	 */
	private static final List<String> TEST_INFRASTRUCTURE_DIGEST = Arrays.asList(
		MODULE + "ModelManifest.sha256(byte[])", "import static " + MODULE + "ModelManifest.sha256");

	/**
	 * The class of {@link #TEST_INFRASTRUCTURE_DIGEST}, not listed for a file that reaches the digest, whatever else
	 * the file names it for, and listed for one that does not.
	 */
	private static final String TEST_INFRASTRUCTURE_DIGEST_CLASS = "type " + MODULE + "ModelManifest";

	@Test
	public void theDrugSafetySideReachesNothingNewOfChartSearchAi() throws IOException {
		List<Path> side = drugSafetySources(SourceTree.MAIN);
		assertTrue(side.size() > 15, "expected the drug-safety side's sources, and found only " + side.size()
				+ ", so this guard would forbid nothing: " + side);
		Set<String> chartSearchAis = classesDeclaredOutside(SourceTree.MAIN);
		assertTrue(chartSearchAis.size() > 50, "expected the classes of chartsearchai's, and found only "
				+ chartSearchAis.size() + ", so this guard would forbid nothing: " + chartSearchAis);

		Set<String> reached = reachedFrom(SourceTree.MAIN, sourceDirectory(SourceTree.MAIN), side, chartSearchAis,
			true);

		List<String> unexpected = new ArrayList<String>(reached);
		unexpected.removeAll(WHAT_IT_REACHES);
		assertEquals(new ArrayList<String>(), unexpected, "the drug-safety side reaches into chartsearchai where it"
				+ " did not before. It is to change and release on its own, knowing nothing of chartsearchai (ADR"
				+ " Decisions 826, 827): take what it needs as a value its caller passes, or through a type of its"
				+ " own. A class that is chartsearchai's belongs outside the reference package. Only a reference that"
				+ " moved, as to an overload chartsearchai added, is listed instead.");

		List<String> gone = new ArrayList<String>(WHAT_IT_REACHES);
		gone.removeAll(reached);
		assertEquals(new ArrayList<String>(), gone, "the drug-safety side no longer makes these references."
				+ " Strike them from WHAT_IT_REACHES, so it stays exactly what is left to cut.");
	}

	@Test
	public void theDrugSafetySidesTestsReachNothingNewOfChartSearchAi() throws IOException {
		List<Path> tests = drugSafetySources(SourceTree.TEST);
		assertTrue(tests.size() > 100, "expected the drug-safety side's tests, and found only " + tests.size()
				+ ", so this guard would forbid nothing: " + tests);
		Set<String> chartSearchAis = classesDeclaredOutside(SourceTree.TEST);
		assertTrue(chartSearchAis.size() > 50, "expected the classes of chartsearchai's, and found only "
				+ chartSearchAis.size() + ", so this guard would forbid nothing: " + chartSearchAis);

		Set<String> reached = notTestInfrastructure(reachedFrom(SourceTree.TEST, sourceDirectory(SourceTree.TEST),
			tests, chartSearchAis, true));

		List<String> unexpected = new ArrayList<String>(reached);
		unexpected.removeAll(WHAT_ITS_TESTS_REACH);
		assertEquals(new ArrayList<String>(), unexpected, "the drug-safety side's tests reach into chartsearchai"
				+ " where they did not before. They are to leave with the side (ADR Decisions 826, 841, 850): build"
				+ " what a test needs with the side's own test helpers, or hand the check its input as a value of the"
				+ " side's. A test that is chartsearchai's belongs outside the reference package's folder of the tests."
				+ " Only a reference that moved, as to an overload chartsearchai added, is listed instead.");

		List<String> gone = new ArrayList<String>(WHAT_ITS_TESTS_REACH);
		gone.removeAll(reached);
		assertEquals(new ArrayList<String>(), gone, "the drug-safety side's tests no longer make these references."
				+ " Strike them from WHAT_ITS_TESTS_REACH, so it stays exactly what is left to cut.");
	}

	/**
	 * This guard's own machinery, on side files of its own that make what the side's sources make none of today: a
	 * static import, a static import of a member its class hides, an override, and an on-demand import of a package
	 * of chartsearchai's. Each is listed as the class javadoc says, and the hidden member not at all, so a change to
	 * the guard that stops seeing one fails here, where the side's list, which holds none of them, could not show it.
	 */
	@Test
	public void theGuardListsWhatTheSidesSourcesDoNotYetMake(@TempDir Path folder) throws IOException {
		Path root = Files.createDirectories(folder.resolve(PACKAGE.replace('.', '/')));
		String serializer = MODULE + "serializer.PatientChartSerializer";
		List<Path> probes = Arrays.asList(
			probe(root, "ProbeStatic", "import static " + MODULE + "ChartSearchAiUtils.resolveModelPath;\n\nclass ProbeStatic {\n}\n"),
			probe(root, "ProbeHider", "class ProbeHider extends " + serializer + " {\n\tpublic static final String"
					+ " ACTIVE_ORDER_LABEL = \"probe\";\n}\n"),
			probe(root, "ProbeHidden", "import static " + PACKAGE + ".ProbeHider.ACTIVE_ORDER_LABEL;\n\nclass ProbeHidden {\n}\n"),
			probe(root, "ProbeOverride", "class ProbeOverride extends " + serializer + ".RecordMapping {\n\tProbeOverride() {\n"
					+ "\t\tsuper(0, \"t\", \"u\", null);\n\t}\n\n\t@Override\n\tpublic String getText() {\n\t\treturn \"\";\n\t}\n}\n"),
			probe(root, "ProbeOpen", "import " + MODULE + "serializer.*;\n\nclass ProbeOpen {\n}\n"));

		Set<String> reached = reachedFrom(SourceTree.MAIN, root, probes, classesDeclaredOutside(SourceTree.MAIN),
			false);

		assertEquals(new TreeSet<String>(Arrays.asList(
			"ProbeHider -> " + serializer + ".<init>()",
			"ProbeHider -> type " + serializer,
			"ProbeOpen -> package " + MODULE + "serializer",
			"ProbeOverride -> " + serializer + "$RecordMapping.<init>(int,java.lang.String,java.lang.String,java.util.Date)",
			"ProbeOverride -> " + serializer + "$RecordMapping.getText()",
			"ProbeOverride -> type " + serializer,
			"ProbeOverride -> type " + serializer + "$RecordMapping",
			"ProbeStatic -> import static " + MODULE + "ChartSearchAiUtils.resolveModelPath",
			"ProbeStatic -> type " + MODULE + "ChartSearchAiUtils")), reached, "the guard no longer lists what"
					+ " these side files of its own make as its javadoc says: a static import by the name it imports,"
					+ " nothing for a member the importing class hides, an override as the method it overrides, and an"
					+ " on-demand import of a package of chartsearchai's as the package");
	}

	/**
	 * The classpath this guard reads the side against, on a side file of its own in the package of a class that only
	 * the module's tests compile against, {@code org.openmrs.test.TestUtil} of the openmrs-api tests jar, naming it.
	 * The build compiles the side without that jar, so javac binds the name to nothing and fails, here as there. Read
	 * against the test classpath, the name would bind to the jar's class, which in a file of that package comes
	 * before a class of chartsearchai's of that name the file opens on demand, the class the build binds it to.
	 */
	@Test
	public void theGuardSeesNoClassTheBuildDoesNotCompileTheSideAgainst(@TempDir Path folder) throws IOException {
		Path root = Files.createDirectories(folder.resolve(PACKAGE.replace('.', '/')));
		Path probe = Files.write(root.resolve("ProbeTestScoped.java"), ("package org.openmrs.test;\n\nclass"
				+ " ProbeTestScoped {\n\tObject util = TestUtil.class;\n}\n").getBytes(StandardCharsets.UTF_8));

		AssertionFailedError failure = assertThrows(AssertionFailedError.class, () -> reachedFrom(SourceTree.MAIN, root,
			Collections.singletonList(probe), classesDeclaredOutside(SourceTree.MAIN), false), "javac found a"
					+ " class the build does not compile the side against, so the guard reads the side otherwise than"
					+ " the build compiles it");

		assertTrue(failure.getMessage().startsWith("javac could not attribute the drug-safety side's sources"),
			failure.getMessage());
		List<?> errors = (List<?>) failure.getActual().getValue();
		assertEquals(1, errors.size(), errors.toString());
		assertTrue(errors.get(0).toString().contains("ProbeTestScoped.java") && errors.get(0).toString().contains(
			"TestUtil"), errors.toString());
	}

	/**
	 * The tests' reading, on test files of its own: what ADR Decision 841 counts as any module's test infrastructure
	 * lists nothing, a static import of one of its members, the digest of {@code ModelManifest} called and statically
	 * imported, and the class in a file that reaches the digest among it, and a member of {@code ModelManifest} that is
	 * not its digest is listed, with the class in a file that does not reach the digest, as is a class whose name
	 * begins with an infrastructure class's, {@code LogCaptureExclusionTest}. The side's tests make only the kind that
	 * is dropped, so a filter that dropped more would pass on them.
	 */
	@Test
	public void theTestsReadingListsAllTheTestInfrastructureDoesNotName(@TempDir Path folder) throws IOException {
		Path root = Files.createDirectories(folder.resolve(PACKAGE.replace('.', '/')));
		List<Path> probes = Arrays.asList(
			probe(root, "ProbeInfrastructure", "import static " + MODULE + "LogCapture.on;\n\nimport " + MODULE
					+ "ModelManifest;\nimport " + MODULE + "ModuleSourceRoot;\n\nclass ProbeInfrastructure {\n"
					+ "\tObject[] used() throws Exception {\n\t\treturn new Object[] { on(\"probe\"),"
					+ " ModuleSourceRoot.apiRoot(), ModelManifest.sha256(new byte[0]) };\n\t}\n}\n"),
			probe(root, "ProbeDigestImported", "import static " + MODULE + "ModelManifest.sha256;\n\nclass"
					+ " ProbeDigestImported {\n\tObject digest() throws Exception {\n\t\treturn sha256(new byte[0]);"
					+ "\n\t}\n}\n"),
			probe(root, "ProbeManifest", "class ProbeManifest {\n\tObject rows() throws Exception {\n\t\treturn "
					+ MODULE + "ModelManifest.rows();\n\t}\n}\n"),
			probe(root, "ProbeNamesake", "class ProbeNamesake {\n\tObject named = " + MODULE
					+ "LogCaptureExclusionTest.class;\n}\n"));

		Set<String> reached = notTestInfrastructure(reachedFrom(SourceTree.TEST, root, probes,
			classesDeclaredOutside(SourceTree.TEST), false));

		assertEquals(new TreeSet<String>(Arrays.asList("ProbeManifest -> " + MODULE + "ModelManifest.rows()",
			"ProbeManifest -> type " + MODULE + "ModelManifest", "ProbeNamesake -> type " + MODULE
					+ "LogCaptureExclusionTest")), reached, "the tests' reading no longer lists, of these test files of"
					+ " its own, all that the test infrastructure does not name: nothing of LogCapture, of"
					+ " ModuleSourceRoot or of ModelManifest's digest, called or statically imported, and"
					+ " ModelManifest's rows, with the class named, and a class whose name begins with LogCapture's");
	}

	/**
	 * The tests' reading counts the side's main classes as the side's: a test class that extends one of them and
	 * implements an interface of chartsearchai's declaring one of its methods lists the method its superclass
	 * overrides there alone, as the class javadoc's rule for an inherited override has it, where a reading that
	 * counted only the tests' own classes as the side's lists the interface alone. No class of the side's main code
	 * that a test can extend declares a method of an interface of chartsearchai's today, so the probe counts an
	 * interface of its own as chartsearchai's.
	 */
	@Test
	public void theTestsReadingListsAnOverrideATestInheritsFromTheSidesMainCode(@TempDir Path folder)
			throws IOException {
		Path root = Files.createDirectories(folder.resolve(PACKAGE.replace('.', '/')));
		List<Path> probes = Arrays.asList(
			probe(root, "ProbeNamed", "interface ProbeNamed {\n\n\tString getName();\n}\n"),
			probe(root, "ProbeInherits", "class ProbeInherits extends CrossReactivityGroup implements ProbeNamed"
					+ " {\n}\n"));
		Set<String> chartSearchAis = new TreeSet<String>(classesDeclaredOutside(SourceTree.TEST));
		chartSearchAis.add(PACKAGE + ".ProbeNamed");

		Set<String> reached = reachedFrom(SourceTree.TEST, root, probes, chartSearchAis, false);

		assertEquals(new TreeSet<String>(Arrays.asList("ProbeInherits -> " + PACKAGE + ".ProbeNamed.getName()",
			"ProbeInherits -> type " + PACKAGE + ".ProbeNamed")), reached, "the tests' reading no longer lists the"
					+ " method of chartsearchai's that a test class's superclass of the side's main code overrides in"
					+ " the test class alone");
	}

	/** A side file {@code name}.java in {@code root}, in the {@code reference} package, holding {@code body}. */
	private static Path probe(Path root, String name, String body) throws IOException {
		return Files.write(root.resolve(name + ".java"), ("package " + PACKAGE + ";\n\n" + body).getBytes(
			StandardCharsets.UTF_8));
	}

	/**
	 * {@code reached} without its entries of test infrastructure: those whose target is a declaration of a class
	 * {@link #TEST_INFRASTRUCTURE} names, or of a class nested in one; those {@link #TEST_INFRASTRUCTURE_DIGEST}
	 * names; and {@link #TEST_INFRASTRUCTURE_DIGEST_CLASS} for a file with one of those. An entry is its source, then
	 * {@code " -> "}, then its target, which holds no {@code " -> "} and names each class by its binary name in full, a
	 * member after its class and a dot.
	 */
	private static Set<String> notTestInfrastructure(Set<String> reached) {
		Set<String> reachingTheDigest = new HashSet<String>();
		for (String entry : reached) {
			if (TEST_INFRASTRUCTURE_DIGEST.contains(targetOf(entry))) {
				reachingTheDigest.add(entry.substring(0, entry.lastIndexOf(" -> ")));
			}
		}
		Set<String> kept = new TreeSet<String>();
		for (String entry : reached) {
			String target = targetOf(entry);
			boolean digestClass = target.equals(TEST_INFRASTRUCTURE_DIGEST_CLASS)
					&& reachingTheDigest.contains(entry.substring(0, entry.lastIndexOf(" -> ")));
			if (!TEST_INFRASTRUCTURE_DIGEST.contains(target) && !digestClass && !declaredInTestInfrastructure(target)) {
				kept.add(entry);
			}
		}
		return kept;
	}

	/** The target of {@code entry}: its text after its last {@code " -> "}, which no target holds. */
	private static String targetOf(String entry) {
		return entry.substring(entry.lastIndexOf(" -> ") + " -> ".length());
	}

	/**
	 * Whether {@code target} is a declaration of a class {@link #TEST_INFRASTRUCTURE} names, or of one nested in it.
	 */
	private static boolean declaredInTestInfrastructure(String target) {
		String declaration = target.replaceFirst("^(type |import static )", "");
		for (String infrastructure : TEST_INFRASTRUCTURE) {
			if (declaration.equals(infrastructure) || declaration.startsWith(infrastructure + ".")
					|| declaration.startsWith(infrastructure + "$")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Every declaration of chartsearchai's that javac binds a name in {@code sources} to, the classes of
	 * chartsearchai's being {@code chartSearchAis}, each source named by its path in {@code root}. The sources are
	 * attributed together as files of {@code tree}, against {@link #classpath(SourceTree)}, which holds the rest of the
	 * module compiled, and their classes are the side's, with, for the tests, the classes of the side's files in the
	 * main sources, which they reach compiled: a method a class of the side's tests inherits from one of those can
	 * override one of chartsearchai's there alone. Where {@code compiledByTheBuild}, as the side's own sources and
	 * tests are, every class they declare must be one the build compiled, and none one of chartsearchai's.
	 */
	private static Set<String> reachedFrom(SourceTree tree, Path root, List<Path> sources, Set<String> chartSearchAis,
			boolean compiledByTheBuild) throws IOException {
		JavaCompiler javac = systemCompiler();
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
			StringWriter javacOutput = new StringWriter();
			Set<String> sides = new HashSet<String>();
			JavacTask task = task(tree, javac, files, withoutClassFilesOf(files, sides), diagnostics, javacOutput,
				sources);
			Iterable<? extends CompilationUnitTree> units = task.parse();
			sides.addAll(topLevelClasses(units));
			if (compiledByTheBuild) {
				assertEquals(new ArrayList<String>(), notCompiled(tree, units), "the build compiled none of these"
						+ " classes that files of the drug-safety side's folder declare: a file it skips, as one its"
						+ " default excludes name, declares a class this guard alone sees, which can take a name the"
						+ " build binds to chartsearchai");
				assertEquals(new ArrayList<String>(), declaredByChartSearchAiToo(units, chartSearchAis), "files of the"
						+ " drug-safety side's folder declare these classes, which a file of chartsearchai's declares too, or"
						+ " nests in one it declares: the build compiles one file of a class, so the other is one it skips,"
						+ " whose copy would stand in here for chartsearchai's class");
			}
			task.analyze();
			assertEquals(new ArrayList<String>(), errors(diagnostics), "javac could not attribute the drug-safety"
					+ " side's sources, so this guard cannot say what they reach");
			assertEquals("", javacOutput.toString(), "javac wrote this beside its diagnostics, as it does where it"
					+ " stops on a fault of its own and goes on, so the drug-safety side's sources may not be attributed whole");

			Trees trees = Trees.instance(task);
			Set<String> sideClasses = new HashSet<String>(topLevelClasses(units));
			for (SourceTree compiledWith : tree.compiledWith()) {
				if (compiledWith != tree) {
					sideClasses.addAll(classesDeclaredIn(compiledWith, drugSafetySources(compiledWith),
						"the drug-safety side's sources", "the side's"));
				}
			}
			Boundary boundary = new Boundary(chartSearchAis, sideClasses, task.getElements(), task.getTypes());
			Set<String> reached = new TreeSet<String>();
			for (CompilationUnitTree unit : units) {
				String source = sourceName(root, unit);
				Set<Element> broughtIn = importedBy(trees, unit);
				new TreePathScanner<Void, Void>() {

					/**
					 * The two things an import can need that the rest of the scan does not note: the name a
					 * static import imports, which javac leaves unresolved, and the package an on-demand import
					 * opens, which is neither a type nor a member. The type an import names is noted as the
					 * scan goes on into it.
					 */
					@Override
					public Void visitImport(ImportTree node, Void unused) {
						Tree imported = node.getQualifiedIdentifier();
						if (imported instanceof MemberSelectTree) {
							MemberSelectTree select = (MemberSelectTree) imported;
							Element opened = trees.getElement(new TreePath(new TreePath(getCurrentPath(), select),
								select.getExpression()));
							boolean onDemand = select.getIdentifier().contentEquals("*");
							if (node.isStatic() && !onDemand && opened instanceof TypeElement) {
								for (String target : boundary.staticallyImported((TypeElement) opened,
									select.getIdentifier(), broughtIn)) {
									reached.add(source + " -> " + target);
								}
							} else if (onDemand && opened instanceof PackageElement
									&& boundary.isChartSearchAis((PackageElement) opened)) {
								reached.add(source + " -> package " + ((PackageElement) opened).getQualifiedName());
							}
						}
						return super.visitImport(node, unused);
					}

					/** A class of the side's, noted as the methods of chartsearchai's that methods of the side's override in it. */
					@Override
					public Void visitClass(ClassTree node, Void unused) {
						Element declared = trees.getElement(getCurrentPath());
						if (declared instanceof TypeElement) {
							for (String target : boundary.overriddenIn((TypeElement) declared)) {
								reached.add(source + " -> " + target);
							}
						}
						return super.visitClass(node, unused);
					}

					@Override
					public Void visitIdentifier(IdentifierTree node, Void unused) {
						note();
						return super.visitIdentifier(node, unused);
					}

					@Override
					public Void visitMemberSelect(MemberSelectTree node, Void unused) {
						note();
						return super.visitMemberSelect(node, unused);
					}

					@Override
					public Void visitNewClass(NewClassTree node, Void unused) {
						note();
						return super.visitNewClass(node, unused);
					}

					@Override
					public Void visitMemberReference(MemberReferenceTree node, Void unused) {
						note();
						return super.visitMemberReference(node, unused);
					}

					private void note() {
						String target = boundary.target(trees.getElement(getCurrentPath()));
						if (target != null) {
							reached.add(source + " -> " + target);
						}
					}
				}.scan(unit, null);
			}
			return reached;
		}
	}

	/**
	 * The classes {@code units}, files of {@code tree}, declare that the build compiled none of. The build writes a
	 * class file into the tree's classes folder for every class of a file it compiles, and for none of a file it skips,
	 * as one Maven's default excludes name, such as {@code ._Name.java} or any in a {@code CVS} folder.
	 */
	private static List<String> notCompiled(SourceTree tree, Iterable<? extends CompilationUnitTree> units)
			throws IOException {
		Path classes = ModuleSourceRoot.apiRoot().resolve(tree.classes);
		Map<Path, Set<String>> listings = new HashMap<Path, Set<String>>();
		List<String> missing = new ArrayList<String>();
		for (String qualified : topLevelClasses(units)) {
			int dot = qualified.lastIndexOf('.');
			Path folder = classes.resolve(qualified.substring(0, Math.max(dot, 0)).replace('.', '/'));
			if (!listing(folder, listings).contains(qualified.substring(dot + 1) + ".class")) {
				missing.add(qualified);
			}
		}
		return missing;
	}

	/**
	 * The names of the files in {@code folder}, as its listing spells them: a file system that ignores case, as a
	 * Mac's does by default, would answer a question about one file for another spelt in another case.
	 */
	private static Set<String> listing(Path folder, Map<Path, Set<String>> listings) throws IOException {
		Set<String> names = listings.get(folder);
		if (names == null) {
			names = new HashSet<String>();
			if (Files.isDirectory(folder)) {
				try (Stream<Path> listed = Files.list(folder)) {
					listed.map(f -> f.getFileName().toString()).forEach(names::add);
				}
			}
			listings.put(folder, names);
		}
		return names;
	}

	/**
	 * {@code files}, but that it lists no class file of a class whose top-level class is one of {@code sides}. The
	 * module's classes hold such class files as a build left them, and javac reads the side's classes from their
	 * sources instead, but for one of an anonymous or local class, which no source declares by its name: its class
	 * file would be a class of the side's package that a simple name could find, where the build, which compiles
	 * from a clean folder, would find chartsearchai's of that name.
	 */
	private static JavaFileManager withoutClassFilesOf(StandardJavaFileManager files, Set<String> sides) {
		return new ForwardingJavaFileManager<StandardJavaFileManager>(files) {

			@Override
			public Iterable<JavaFileObject> list(Location location, String packageName,
					Set<JavaFileObject.Kind> kinds, boolean recurse) throws IOException {
				List<JavaFileObject> listed = new ArrayList<JavaFileObject>();
				for (JavaFileObject file : super.list(location, packageName, kinds, recurse)) {
					if (file.getKind() != JavaFileObject.Kind.CLASS
							|| !sides.contains(topLevelOf(inferBinaryName(location, file)))) {
						listed.add(file);
					}
				}
				return listed;
			}
		};
	}

	/** {@code p.Outer} for {@code p.Outer$Inner}: the top-level class a binary name is of, or the name itself. */
	private static String topLevelOf(String binaryName) {
		int dollar = binaryName.indexOf('$', binaryName.lastIndexOf('.') + 1);
		return dollar < 0 ? binaryName : binaryName.substring(0, dollar);
	}

	/**
	 * The classes {@code units} declare, nested ones included, whose binary name is one a file of chartsearchai's
	 * declares at its top, or one nested in such a class, as a class named {@code Outer$Inner} at the top of a file
	 * is in name the class {@code Inner} that chartsearchai's {@code Outer} declares.
	 */
	private static List<String> declaredByChartSearchAiToo(Iterable<? extends CompilationUnitTree> units,
			Set<String> chartSearchAis) {
		List<String> twice = new ArrayList<String>();
		for (String declared : declaredClasses(units)) {
			boolean taken = chartSearchAis.contains(declared);
			for (int dollar = declared.indexOf('$'); !taken && dollar > 0; dollar = declared.indexOf('$', dollar + 1)) {
				taken = chartSearchAis.contains(declared.substring(0, dollar));
			}
			if (taken) {
				twice.add(declared);
			}
		}
		return twice;
	}

	/** The binary names of the classes {@code units} declare, with every member class they nest. */
	private static Set<String> declaredClasses(Iterable<? extends CompilationUnitTree> units) {
		Set<String> classes = new TreeSet<String>();
		for (CompilationUnitTree unit : units) {
			String prefix = unit.getPackageName() == null ? "" : unit.getPackageName() + ".";
			for (Tree declared : unit.getTypeDecls()) {
				if (declared instanceof ClassTree) {
					addDeclared((ClassTree) declared, prefix + ((ClassTree) declared).getSimpleName(), classes);
				}
			}
		}
		return classes;
	}

	private static void addDeclared(ClassTree type, String binaryName, Set<String> classes) {
		classes.add(binaryName);
		for (Tree member : type.getMembers()) {
			if (member instanceof ClassTree) {
				addDeclared((ClassTree) member, binaryName + "$" + ((ClassTree) member).getSimpleName(), classes);
			}
		}
	}

	/**
	 * What {@code unit}'s single imports bring into the file, as javac attributed them: the classes its type
	 * imports name, and for each static import, the static members of its name that the class it names has,
	 * declared or inherited and not hidden, and that the file may import. javac's scope for the file holds them,
	 * with the classes the file declares.
	 */
	private static Set<Element> importedBy(Trees trees, CompilationUnitTree unit) {
		Set<Element> imported = new HashSet<Element>();
		for (Element element : trees.getScope(new TreePath(unit)).getLocalElements()) {
			imported.add(element);
		}
		return imported;
	}

	/**
	 * Where javac's bindings cross into chartsearchai: which classes and packages are chartsearchai's, and what
	 * a binding to one of them, or to a member of one, is listed as.
	 */
	private static final class Boundary {

		private final Set<String> chartSearchAis;

		private final Set<String> sides;

		private final Elements elements;

		private final Types types;

		/**
		 * {@code chartSearchAis} and {@code sides}: the qualified names of the classes at the top of chartsearchai's
		 * source files, and of the side's.
		 */
		Boundary(Set<String> chartSearchAis, Set<String> sides, Elements elements, Types types) {
			this.chartSearchAis = chartSearchAis;
			this.sides = sides;
			this.elements = elements;
			this.types = types;
		}

		/** Whether {@code type} is chartsearchai's: a class one of chartsearchai's files declares, or one declared in it. */
		boolean isChartSearchAis(TypeElement type) {
			return chartSearchAis.contains(topLevel(type).getQualifiedName().toString());
		}

		/** Whether {@code type} is the side's: a class one of the side's files declares, or one declared in it. */
		private boolean isSides(TypeElement type) {
			return sides.contains(topLevel(type).getQualifiedName().toString());
		}

		/** The class at the top of the file that declares {@code type}. */
		private static TypeElement topLevel(TypeElement type) {
			TypeElement top = type;
			for (Element outer = type.getEnclosingElement(); outer != null && !(outer instanceof PackageElement);
					outer = outer.getEnclosingElement()) {
				if (outer instanceof TypeElement) {
					top = (TypeElement) outer;
				}
			}
			return top;
		}

		/**
		 * Whether {@code pkg} is chartsearchai's: it holds a class of chartsearchai's and none of the side's. A class
		 * of neither, as a library or a test class can declare in one of chartsearchai's packages, decides nothing.
		 */
		boolean isChartSearchAis(PackageElement pkg) {
			boolean holdsOne = false;
			for (TypeElement type : ElementFilter.typesIn(pkg.getEnclosedElements())) {
				if (isSides(type)) {
					return false;
				}
				holdsOne |= isChartSearchAis(type);
			}
			return holdsOne;
		}

		/**
		 * What a name bound to {@code element} reaches of chartsearchai: {@code type X} for a type of its, and
		 * for a class literal of one; {@code X.NAME} for a field or enum constant; {@code X.name(parameter types)}
		 * for a method, the one javac binds, and {@code X.<init>(parameter types)} for a constructor; and null for
		 * anything else: the side's own classes, other libraries, packages, locals and type variables.
		 */
		String target(Element element) {
			if (element instanceof TypeElement) {
				return isChartSearchAis((TypeElement) element) ? "type " + name((TypeElement) element) : null;
			}
			ElementKind kind = element == null ? null : element.getKind();
			boolean member = kind == ElementKind.FIELD || kind == ElementKind.METHOD || kind == ElementKind.CONSTRUCTOR
					|| kind == ElementKind.ENUM_CONSTANT;
			if (!member || !(element.getEnclosingElement() instanceof TypeElement)
					|| !isChartSearchAis((TypeElement) element.getEnclosingElement())) {
				return null;
			}
			TypeElement owner = (TypeElement) element.getEnclosingElement();
			if (kind == ElementKind.FIELD && element.getSimpleName().contentEquals("class")) {
				// X.class: javac resolves a class literal to a field named "class", which no class declares
				return "type " + name(owner);
			}
			if (element instanceof ExecutableElement) {
				return signature((ExecutableElement) element);
			}
			return name(owner) + "." + element.getSimpleName();
		}

		/**
		 * What {@code import static type.name} reaches of chartsearchai: {@code import static X.name} for each class
		 * of chartsearchai's that declares a member the import brings in, written apart from a read of a field of
		 * that name, {@code broughtIn} holding what the file's imports bring in. Such a member is one of
		 * {@code type}'s, so it is sought among them; which of those the import brings in, javac alone decides, as it
		 * reads which members a class has, which a nearer declaration hides, and which the file may import. It is
		 * sought among the static ones: a type import puts a member class in {@code broughtIn} whether it is static
		 * or not, and a static import brings in only a static one.
		 */
		Set<String> staticallyImported(TypeElement type, Name name, Set<Element> broughtIn) {
			Set<String> reached = new TreeSet<String>();
			for (Element member : elements.getAllMembers(type)) {
				Element owner = member.getEnclosingElement();
				if (member.getSimpleName().equals(name) && member.getModifiers().contains(Modifier.STATIC)
						&& broughtIn.contains(member) && owner instanceof TypeElement
						&& isChartSearchAis((TypeElement) owner)) {
					reached.add("import static " + name((TypeElement) owner) + "." + name);
				}
			}
			return reached;
		}

		/**
		 * Every method of chartsearchai's that a method of the side's overrides as a member of {@code type}, a class
		 * of the side's: a method {@code type} declares, and one it inherits from another class of the side's where
		 * the override arises in {@code type} alone, as a member of no class or interface {@code type} directly
		 * extends or implements, a class of chartsearchai's among them.
		 */
		Set<String> overriddenIn(TypeElement type) {
			Set<String> overridden = new TreeSet<String>();
			List<TypeElement> supertypes = chartSearchAiSupertypes(type);
			if (supertypes.isEmpty()) {
				return overridden;
			}
			for (ExecutableElement method : ElementFilter.methodsIn(elements.getAllMembers(type))) {
				Element declaring = method.getEnclosingElement();
				if (method.getModifiers().contains(Modifier.STATIC) || !(declaring instanceof TypeElement)
						|| !isSides((TypeElement) declaring)) {
					continue;
				}
				for (TypeElement supertype : supertypes) {
					for (ExecutableElement candidate : ElementFilter.methodsIn(supertype.getEnclosedElements())) {
						if (candidate.getSimpleName().equals(method.getSimpleName())
								&& elements.overrides(method, candidate, type)
								&& (declaring.equals(type) || arisesIn(method, candidate, type))) {
							overridden.add(signature(candidate));
						}
					}
				}
			}
			return overridden;
		}

		/**
		 * Whether {@code method}, which {@code type} inherits, overrides {@code candidate} in {@code type} alone: as a
		 * member of none of the classes and interfaces {@code type} directly extends or implements.
		 */
		private boolean arisesIn(ExecutableElement method, ExecutableElement candidate, TypeElement type) {
			for (TypeMirror supertype : types.directSupertypes(type.asType())) {
				Element element = types.asElement(supertype);
				if (element instanceof TypeElement && elements.overrides(method, candidate, (TypeElement) element)) {
					return false;
				}
			}
			return true;
		}

		/** Every class of chartsearchai's among {@code type}'s supertypes, however far up. */
		private List<TypeElement> chartSearchAiSupertypes(TypeElement type) {
			List<TypeElement> found = new ArrayList<TypeElement>();
			Set<Element> seen = new HashSet<Element>();
			Deque<TypeMirror> pending = new ArrayDeque<TypeMirror>(types.directSupertypes(type.asType()));
			while (!pending.isEmpty()) {
				TypeMirror supertype = pending.pop();
				Element element = types.asElement(supertype);
				if (!(element instanceof TypeElement) || !seen.add(element)) {
					continue;
				}
				if (isChartSearchAis((TypeElement) element)) {
					found.add((TypeElement) element);
				}
				pending.addAll(types.directSupertypes(supertype));
			}
			return found;
		}

		/** {@code X.name(parameter types)}, or {@code X.<init>(parameter types)} for a constructor. */
		private String signature(ExecutableElement executable) {
			String name = executable.getKind() == ElementKind.CONSTRUCTOR ? "<init>"
					: executable.getSimpleName().toString();
			return name((TypeElement) executable.getEnclosingElement()) + "." + name + parameters(executable);
		}

		/** {@code (java.lang.String,int)}: the erasure of each parameter's type, so each overload is its own entry. */
		private String parameters(ExecutableElement executable) {
			List<String> names = new ArrayList<String>();
			for (VariableElement parameter : executable.getParameters()) {
				names.add(typeName(types.erasure(parameter.asType())));
			}
			return "(" + String.join(",", names) + ")";
		}

		/** An erased type as an entry names it: by its binary name, in full. */
		private String typeName(TypeMirror type) {
			switch (type.getKind()) {
				case ARRAY:
					return typeName(((ArrayType) type).getComponentType()) + "[]";
				case DECLARED:
					return name((TypeElement) ((DeclaredType) type).asElement());
				default:
					return type.getKind().isPrimitive() ? type.getKind().name().toLowerCase(Locale.ROOT) : type.toString();
			}
		}

		/**
		 * A type's binary name, in full: no two classes javac sees share one, where a part of it could be another's,
		 * as {@code util.ConceptNameUtil} would be the name of a class in a top-level package {@code util}.
		 */
		String name(TypeElement type) {
			return elements.getBinaryName(type).toString();
		}
	}

	/**
	 * The qualified names of the classes chartsearchai's source files declare for a reading of {@code tree}: every
	 * class at the top of a file of a tree {@code tree} is compiled with, the main sources for the main sources and
	 * both trees for the tests, but the side's files in it, linked folders included, whatever its package.
	 */
	private static Set<String> classesDeclaredOutside(SourceTree tree) throws IOException {
		List<Path> others = new ArrayList<Path>();
		for (SourceTree compiledWith : tree.compiledWith()) {
			Set<Path> read = new HashSet<Path>();
			for (Path file : drugSafetySources(compiledWith)) {
				read.add(file.toAbsolutePath().normalize());
			}
			try (Stream<Path> files = Files.walk(ModuleSourceRoot.apiRoot().resolve(compiledWith.folder),
				FileVisitOption.FOLLOW_LINKS)) {
				others.addAll(files.filter(f -> f.getFileName().toString().endsWith(".java") && Files.isRegularFile(f))
						.filter(f -> !read.contains(f.toAbsolutePath().normalize())).sorted()
						.collect(Collectors.toList()));
			}
		}
		return classesDeclaredIn(tree, others, "chartsearchai's sources", "chartsearchai's");
	}

	/**
	 * The qualified names of the classes at the top of {@code sources}, files of {@code tree}, as javac's parser reads
	 * them, {@code read} and {@code whose} naming the files and the classes in a failure.
	 */
	private static Set<String> classesDeclaredIn(SourceTree tree, List<Path> sources, String read, String whose)
			throws IOException {
		JavaCompiler javac = systemCompiler();
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		Set<String> classes;
		StringWriter javacOutput = new StringWriter();
		try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
			classes = topLevelClasses(task(tree, javac, files, files, diagnostics, javacOutput, sources).parse());
		}
		assertEquals(new ArrayList<String>(), errors(diagnostics), "javac could not parse " + read + ", so this guard"
				+ " cannot say which classes are " + whose);
		assertEquals("", javacOutput.toString(), "javac wrote this beside its diagnostics as it parsed " + read + ", so"
				+ " this guard cannot say which classes are " + whose);
		return classes;
	}

	/** The qualified names of the classes at the top of {@code units}' files, as javac's parser reads them. */
	private static Set<String> topLevelClasses(Iterable<? extends CompilationUnitTree> units) {
		Set<String> classes = new TreeSet<String>();
		for (CompilationUnitTree unit : units) {
			String prefix = unit.getPackageName() == null ? "" : unit.getPackageName() + ".";
			for (Tree declared : unit.getTypeDecls()) {
				if (declared instanceof ClassTree) {
					classes.add(prefix + ((ClassTree) declared).getSimpleName());
				}
			}
		}
		return classes;
	}

	private static List<String> errors(DiagnosticCollector<JavaFileObject> diagnostics) {
		List<String> errors = new ArrayList<String>();
		for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
			if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
				errors.add(diagnostic.toString());
			}
		}
		return errors;
	}

	/**
	 * A javac task over {@code sources}, files of {@code tree}, at the build's source level and against
	 * {@link #classpath(SourceTree)} as {@code taskFiles} lists it, with an empty source path, writing to
	 * {@code output} what it prints beside its diagnostics. javac given no source path reads a source file it finds on
	 * the classpath, as one the resources step copies into the module's classes, which the build's javac, given the
	 * module's source folders as its source path, never reads.
	 */
	private static JavacTask task(SourceTree tree, JavaCompiler javac, StandardJavaFileManager files,
			JavaFileManager taskFiles, DiagnosticCollector<JavaFileObject> diagnostics, StringWriter output,
			List<Path> sources) throws IOException {
		List<String> options = Arrays.asList("-proc:none", "-encoding", "UTF-8", "-source", buildSource(),
			"-classpath", classpath(tree), "-sourcepath", "");
		return (JavacTask) javac.getTask(output, taskFiles, diagnostics, options, null,
			files.getJavaFileObjectsFromFiles(sources.stream().map(Path::toFile).collect(Collectors.toList())));
	}

	/**
	 * The classpath the build compiles {@code tree} against, in the order its compiler is given it: for the main
	 * sources, their classes folder, then the libraries the build writes to {@code target/compile-classpath.txt} as it
	 * starts, those of compile, provided and system scope; for the tests, their classes folder and the main sources',
	 * then the libraries it writes to {@code target/test-classpath.txt}, those of every scope but an artifact of type
	 * pom, which its compiler leaves out. The side's main sources are read against their own: the test classpath
	 * holds the module's test classes besides, first, and the libraries of test and runtime scope, any class of which
	 * can take a name the build binds to chartsearchai's: a class of the side's file's own package comes before one
	 * that file opens on demand.
	 */
	private static String classpath(SourceTree tree) throws IOException {
		Path module = ModuleSourceRoot.apiRoot();
		Path libraries = module.resolve(tree.libraries);
		assertTrue(Files.isRegularFile(libraries), "no " + libraries + ", where the build writes the libraries it"
				+ " compiles the module's files in " + tree.folder + " against, which this guard reads the side's"
				+ " files there against");
		List<String> classpath = new ArrayList<String>();
		for (SourceTree compiledWith : tree.compiledWith()) {
			classpath.add(module.resolve(compiledWith.classes).toString());
		}
		String written = new String(Files.readAllBytes(libraries), StandardCharsets.UTF_8).trim();
		if (!written.isEmpty()) {
			classpath.add(written);
		}
		return String.join(File.pathSeparator, classpath);
	}

	/**
	 * The source level the build compiles the side and its tests at, read from the root pom, which sets no other level
	 * for the tests. javac reads the side in that language, where a word such as {@code yield} still names a method,
	 * and against the API of the JDK running it, as the build does: it sets a source level and no release, so on JDK
	 * 17 and 21 it compiles against that JDK's API, where a method of the JDK that release 11 has can be gone, and a
	 * call of it bind to chartsearchai.
	 */
	private static String buildSource() throws IOException {
		String pom = new String(Files.readAllBytes(ModuleSourceRoot.repoRoot().resolve("pom.xml")),
				StandardCharsets.UTF_8);
		Matcher level = Pattern.compile("<maven\\.compiler\\.source>\\s*([^<\\s]+)\\s*</maven\\.compiler\\.source>")
				.matcher(pom);
		assertTrue(level.find(), "the root pom sets no maven.compiler.source, the source level the build compiles"
				+ " the side at");
		return level.group(1);
	}

	private static JavaCompiler systemCompiler() {
		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		assertNotNull(javac, "no system Java compiler: this guard reads the side through javac, so it runs on a JDK");
		return javac;
	}

	/** Every source file of the package's folder in {@code tree} and its subfolders, linked folders included. */
	private static List<Path> drugSafetySources(SourceTree tree) throws IOException {
		Path directory = sourceDirectory(tree);
		try (Stream<Path> files = Files.walk(directory, FileVisitOption.FOLLOW_LINKS)) {
			return files.filter(f -> f.getFileName().toString().endsWith(".java") && Files.isRegularFile(f))
					.sorted().collect(Collectors.toList());
		}
	}

	/**
	 * {@code DrugSafetyValidator} for its file in {@code root}, and {@code sub/Name} for one in a subfolder: the
	 * file's path in the folder, which no two files share, where a name with dots for slashes could be a
	 * subfolder's file or one whose name has a dot in it.
	 */
	private static String sourceName(Path root, CompilationUnitTree unit) {
		Path relative = root.relativize(Path.of(unit.getSourceFile().toUri()));
		String name = relative.toString().replace(relative.getFileSystem().getSeparator(), "/");
		return name.substring(0, name.length() - ".java".length());
	}

	private static Path sourceDirectory(SourceTree tree) {
		Path directory = ModuleSourceRoot.apiRoot().resolve(tree.folder + "/" + PACKAGE.replace('.', '/'));
		assertTrue(Files.isDirectory(directory), "no " + directory + "; a guard that reads nothing forbids nothing");
		return directory;
	}

	/**
	 * A tree of the module's sources the side has a folder in, with where the build compiles it to and what against:
	 * the main sources, into {@code target/classes} against the libraries of compile, provided and system scope; and
	 * the tests, into {@code target/test-classes} against those classes, the main sources' and the libraries of every
	 * scope.
	 */
	private enum SourceTree {

		MAIN("src/main/java", "target/classes", "target/compile-classpath.txt"),

		TEST("src/test/java", "target/test-classes", "target/test-classpath.txt");

		/** The tree's folder in the module. */
		final String folder;

		/** The folder in the module the build compiles the tree to. */
		final String classes;

		/** The file in the module the build writes, as it starts, the libraries it compiles the tree against to. */
		final String libraries;

		SourceTree(String folder, String classes, String libraries) {
			this.folder = folder;
			this.classes = classes;
			this.libraries = libraries;
		}

		/** The trees whose classes the build compiles this one with, this one first: the main sources for both. */
		List<SourceTree> compiledWith() {
			return this == MAIN ? Collections.singletonList(MAIN) : Arrays.asList(TEST, MAIN);
		}
	}
}
