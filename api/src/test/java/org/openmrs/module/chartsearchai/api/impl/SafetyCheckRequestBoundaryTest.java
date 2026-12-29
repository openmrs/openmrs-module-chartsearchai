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

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javassist.bytecode.ClassFile;
import javassist.bytecode.ConstPool;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;

/**
 * The drug-safety check reads what it is asked through a {@code SafetyCheckRequest}, and never the
 * clinician's question (ADR Decision 826).
 *
 * <p>The question's grammar is chartsearchai's: {@code QueryScopeRouter}, {@code UnrecognisedDrugName},
 * {@code DrugClassTerms}, {@code QuestionSubstanceTerms} and the question readers of
 * {@code DrugReferenceInjector} (ADR Decision 829). The check is to be usable by a caller that
 * has no question — the O3 order basket first — so it may not read one, nor name chartsearchai's reading of
 * one, {@code QuestionSafetyCheckRequest}: a caller hands the check that reading through a
 * {@code SafetyCheckRequest.Maker}, which the check asks once it has resolved her orders (ADR Decision 837).
 *
 * <p><b>Read from the compiled class files, never the source</b>, so a comment or a string that names
 * a reader is not a reference, and a call written in any spelling is one. Every class file of the
 * validator's family is read — the outer class and each nested one, anonymous classes included —
 * because the check's arms live in nested classes ({@code SubjectMatter}, {@code EndedOrders}) as well
 * as in the outer one.
 *
 * <p>What it cannot see: a question handed to the check as a plain {@code String} and read with
 * {@code String}'s own methods. The check's methods take a {@code SafetyCheckRequest}, or a maker of one,
 * where they took the question, and a reviewer reading a new {@code String question} parameter is what
 * catches that.
 */
public class SafetyCheckRequestBoundaryTest {

	/** The side's package, where the validator's family is read. */
	private static final String SIDE = "org.openmrs.module.drugsafety.";

	/** chartsearchai's package of the question's grammar since the move of ADR Decision 849. */
	private static final String CHARTSEARCHAI = "org.openmrs.module.chartsearchai.api.impl.";

	private static final String ROUTER = CHARTSEARCHAI + "QueryScopeRouter";

	private static final String UNRECOGNISED_NAME = CHARTSEARCHAI + "UnrecognisedDrugName";

	private static final String CLASS_TERMS = CHARTSEARCHAI + "DrugClassTerms";

	private static final String SUBSTANCE_TERMS = CHARTSEARCHAI + "QuestionSubstanceTerms";

	private static final String INJECTOR = CHARTSEARCHAI + "DrugReferenceInjector";

	private static final String QUESTION_REQUEST = CHARTSEARCHAI + "QuestionSafetyCheckRequest";

	/**
	 * Every class of the grammar {@link #theCheckReadsNoQuestionGrammar} forbids the check is one the build compiled,
	 * under the name it forbids: a class that moved away leaves the check forbidding a name nothing holds, which reads
	 * nothing and passes. On the bare move of ADR Decision 849, before these names followed the classes to
	 * {@code api.impl}, that is what the check did.
	 */
	@Test
	public void everyClassItForbidsTheCheckIsCompiledUnderThatName() {
		List<String> missing = new ArrayList<String>();
		for (String name : Arrays.asList(ROUTER, UNRECOGNISED_NAME, CLASS_TERMS, SUBSTANCE_TERMS, INJECTOR,
			QUESTION_REQUEST)) {
			if (!Files.isRegularFile(classesDirectory().resolve(name.replace('.', '/') + ".class"))) {
				missing.add(name);
			}
		}
		assertEquals(new ArrayList<String>(), missing, "the check is forbidden classes the build compiles under no"
				+ " such name, so it forbids nothing there: name them where they are");
	}

	@Test
	public void theCheckReadsNoQuestionGrammar() throws IOException {
		List<Path> family = validatorFamily();
		assertTrue(family.size() > 10, "expected the validator and its nested classes, and read only "
				+ family.size() + " class files, so this guard would forbid nothing: " + family);

		List<String> violations = new ArrayList<String>();
		for (Path file : family) {
			ConstPool pool = read(file).getConstPool();
			for (int i = 1; i < pool.getSize(); i++) {
				String reference = referenceAt(pool, i);
				if (reference == null) {
					continue;
				}
				String owner = reference.contains(".") && !reference.startsWith("class ")
						? reference.substring(0, reference.lastIndexOf('.'))
						: reference.substring("class ".length());
				String where = file.getFileName() + ": " + reference;
				if (isTypeOrNested(owner, ROUTER) || isTypeOrNested(owner, UNRECOGNISED_NAME)
						|| isTypeOrNested(owner, CLASS_TERMS) || isTypeOrNested(owner, SUBSTANCE_TERMS)
						|| isTypeOrNested(owner, QUESTION_REQUEST)) {
					violations.add(where);
				} else if (isTypeOrNested(owner, INJECTOR) && !reference.startsWith("class ")) {
					violations.add(where);
				} else if (reference.startsWith("class " + INJECTOR + "$")) {
					violations.add(where);
				}
			}
		}
		assertEquals(new ArrayList<String>(), violations, "the drug-safety check reads the question's grammar, or"
				+ " names chartsearchai's reading of it. Read what the request asks through SafetyCheckRequest, add the"
				+ " reading to QuestionSafetyCheckRequest, and have the caller hand it in through a"
				+ " SafetyCheckRequest.Maker — ADR Decisions 826, 837.");
	}

	/**
	 * The positive control: the question's readings moved into {@code QuestionSafetyCheckRequest}
	 * rather than vanishing, and that class file is read by the same walk.
	 */
	@Test
	public void theQuestionsReadingsLiveInTheQuestionRequest() throws IOException {
		Path file = classesDirectory().resolve(QUESTION_REQUEST.replace('.', '/') + ".class");
		assertTrue(Files.exists(file), "no " + file + ", so the question's readings have nowhere to live");
		TreeSet<String> routerReads = new TreeSet<String>();
		ConstPool pool = read(file).getConstPool();
		for (int i = 1; i < pool.getSize(); i++) {
			String reference = referenceAt(pool, i);
			if (reference != null && reference.startsWith(ROUTER + ".")) {
				routerReads.add(reference.substring(ROUTER.length() + 1));
			}
		}
		assertTrue(routerReads.containsAll(Arrays.asList("asksAboutAllergies", "asksAboutConditions",
			"asksAboutMedications", "asksOnlyAboutInteractions", "isInteractionScreening",
			"asksWhetherAllergicToOneNamedThing", "asksWhetherToGiveDrugsTogether")),
			"the question request does not read the question's grammar it took over: " + routerReads);
	}

	/** Whether {@code owner} is {@code type} or a type nested in it. */
	private static boolean isTypeOrNested(String owner, String type) {
		return owner.equals(type) || owner.startsWith(type + "$");
	}

	/**
	 * The member or class constant at {@code i}: {@code owner.name} for a method or field reference,
	 * {@code class owner} for a class entry, and null for anything else.
	 */
	private static String referenceAt(ConstPool pool, int i) {
		switch (pool.getTag(i)) {
			case ConstPool.CONST_Methodref:
				return pool.getMethodrefClassName(i) + "." + pool.getMethodrefName(i);
			case ConstPool.CONST_InterfaceMethodref:
				return pool.getInterfaceMethodrefClassName(i) + "." + pool.getInterfaceMethodrefName(i);
			case ConstPool.CONST_Fieldref:
				return pool.getFieldrefClassName(i) + "." + pool.getFieldrefName(i);
			case ConstPool.CONST_Class:
				return "class " + pool.getClassInfo(i);
			default:
				return null;
		}
	}

	/**
	 * {@code DrugSafetyValidator.class} and every {@code DrugSafetyValidator$*.class} beside it: the drugsafety module's
	 * since ADR Decision 858, from the jar this module runs against, which the build unpacks.
	 */
	private static List<Path> validatorFamily() throws IOException {
		Path directory = ModuleSourceRoot.apiRoot().resolve("target/drugsafety/classes").resolve(SIDE.replace('.', '/'));
		try (Stream<Path> files = Files.list(directory)) {
			return files.filter(f -> {
				String name = f.getFileName().toString();
				return name.equals("DrugSafetyValidator.class")
						|| name.startsWith("DrugSafetyValidator$") && name.endsWith(".class");
			}).sorted().collect(Collectors.toList());
		}
	}

	private static Path classesDirectory() {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes");
		assertTrue(Files.isDirectory(classes), "no " + classes + "; a guard that reads nothing forbids nothing");
		return classes;
	}

	private static ClassFile read(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			return new ClassFile(new DataInputStream(in));
		}
	}
}
