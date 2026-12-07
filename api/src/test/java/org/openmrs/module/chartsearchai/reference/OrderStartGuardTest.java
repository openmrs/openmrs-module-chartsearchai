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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javassist.bytecode.ClassFile;
import javassist.bytecode.ConstPool;
import org.junit.jupiter.api.Test;
import org.openmrs.module.chartsearchai.ModuleSourceRoot;

/**
 * Whether and when an order starts is decided in one place, {@link OrderStart} (ADR Decision 830): no other class of the
 * drug-safety side asks core's {@code isStarted()} or {@code getEffectiveStartDate()} of an order. The side is the
 * {@code reference} package less {@link DrugSafetyBoundaryRatchetTest#CHARTSEARCHAI_SIDE}; chartsearchai's classes,
 * those in that package among them, are held to asking it nowhere by
 * {@code ArchitectureGuardTest.noClassOfChartSearchAiAsksCoreWhetherAnOrderHasStarted}. Read from the compiled
 * classes, so a call in any spelling is one and a comment is none; and {@code OrderStart} must be found asking, or the
 * walk read nothing.
 */
public class OrderStartGuardTest {

	@Test
	public void onlyOrderStartAsksCoreWhetherAnOrderHasStarted() throws IOException {
		Path classes = ModuleSourceRoot.apiRoot().resolve("target/classes/org/openmrs/module/chartsearchai/reference");
		assertTrue(Files.isDirectory(classes), "no " + classes + ", so this guard would forbid nothing");
		Set<String> asking = new TreeSet<String>();
		try (Stream<Path> tree = Files.walk(classes)) {
			for (Path file : tree.filter(f -> f.toString().endsWith(".class"))
					.filter(f -> !DrugSafetyBoundaryRatchetTest.CHARTSEARCHAI_SIDE.contains(
						f.getFileName().toString().replaceAll("(\\$.*)?\\.class$", "")))
					.collect(Collectors.toList())) {
				ClassFile classFile;
				try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
					classFile = new ClassFile(in);
				}
				ConstPool pool = classFile.getConstPool();
				for (int i = 1; i < pool.getSize(); i++) {
					if (pool.getTag(i) != ConstPool.CONST_Methodref) {
						continue;
					}
					String name = pool.getMethodrefName(i);
					if (pool.getMethodrefClassName(i).matches("org\\.openmrs\\.\\w*Order")
							&& (name.equals("isStarted") || name.equals("getEffectiveStartDate"))) {
						asking.add(classFile.getName());
					}
				}
			}
		}
		assertEquals(Collections.singleton(OrderStart.class.getName()), asking,
				"whether and when an order starts is OrderStart's to read, so that the chart line and the chips cannot "
						+ "decide it two ways (ADR Decision 830). Call OrderStart.scheduledStartOf or startedOnOf instead.");
	}
}
