/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.Module;
import org.openmrs.module.ModuleException;
import org.openmrs.module.ModuleFactory;
import org.openmrs.module.drugsafety.DrugSafetyConstants;
import org.openmrs.scheduler.SchedulerService;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Context-sensitive tests for {@link ChartSearchAiModuleActivator}'s upgrade-cleanup behavior.
 */
public class ChartSearchAiModuleActivatorTest extends BaseModuleContextSensitiveTest {

	private static final String LEGACY_BACKFILL_TASK_NAME =
			ChartSearchAiModuleActivator.LEGACY_BACKFILL_TASK_NAME;

	/**
	 * Issue #315. A custom system prompt REPLACES the built-in one, so a deployment that set the
	 * property before this rule existed silently keeps the defect the rule fixes.
	 *
	 * <p>The reason this is a LOG line and not left to the property's own description: OpenMRS writes
	 * a module's {@code config.xml} description onto a {@code global_property} row only when creating
	 * it, or when it exists with a NULL description ({@code Context.checkCoreDataset}). The row is
	 * created by this module's own first startup with the description from {@code config.xml}, so
	 * every install that has ever run chartsearchai has a non-null description and never receives a
	 * revised one. The description reaches only installs that have never run the module, which cannot
	 * have the problem.
	 */
	@Test
	public void aCustomSystemPromptIsWarnedAboutAtStartupBecauseItDropsTheBuiltInRules() {
		Context.getAdministrationService().setGlobalProperty(
				ChartSearchAiConstants.GP_SYSTEM_PROMPT, "You are a clinical assistant. Be brief.");
		try (LogCapture capture = LogCapture.on(ChartSearchAiModuleActivator.class.getName())) {
			new ChartSearchAiModuleActivator().started();

			List<String> warnings = capture.messagesAt(Level.WARN);
			boolean named = false;
			for (String message : warnings) {
				if (message.contains(ChartSearchAiConstants.GP_SYSTEM_PROMPT)
						&& message.contains("no longer in force")) {
					named = true;
				}
			}
			assertTrue(named, "startup must WARN that a custom system prompt drops the built-in rules, "
					+ "naming the property and the #315 rule it drops — the property's own description "
					+ "cannot reach an install that already has the row. Warnings were: " + warnings);
		}
	}

	/**
	 * The converse, and the half that matters for noise: the default install sets no custom prompt and
	 * must say nothing. A warning on every startup of every deployment is the noise this module's own
	 * loudness rule is written against.
	 */
	@Test
	public void theDefaultInstallIsSilentAboutTheSystemPrompt() {
		Context.getAdministrationService().setGlobalProperty(ChartSearchAiConstants.GP_SYSTEM_PROMPT, "");
		try (LogCapture capture = LogCapture.on(ChartSearchAiModuleActivator.class.getName())) {
			new ChartSearchAiModuleActivator().started();

			for (String message : capture.messagesAt(Level.WARN)) {
				assertFalse(message.contains(ChartSearchAiConstants.GP_SYSTEM_PROMPT),
						"an install that has not overridden the prompt must not be warned about it: "
								+ message);
			}
		}
	}

	@Test
	public void removeLegacyBackfillTask_shouldDeleteLeftoverTaskAndBeIdempotent() {
		SchedulerService scheduler = Context.getSchedulerService();
		ChartSearchAiModuleActivator activator = new ChartSearchAiModuleActivator();

		// Simulate an upgraded deployment: a pre-querystore version persisted this task, whose class
		// (EmbeddingIndexTask) no longer exists. Core's TaskDefinition validator now refuses to SAVE a
		// definition whose class cannot be loaded, so the leftover row is seeded the way it actually
		// comes to exist — as a plain DB row written by an old module version, which no validator ever
		// re-runs on. (saveTaskDefinition can no longer construct this precondition.)
		Context.getAdministrationService().executeSQL(
				"INSERT INTO scheduler_task_config (name, description, schedulable_class, "
						+ "repeat_interval, start_on_startup, started, created_by, date_created, uuid) "
						+ "VALUES ('" + LEGACY_BACKFILL_TASK_NAME + "', "
						+ "'Leftover backfill task from a pre-querystore version', "
						+ "'org.openmrs.module.chartsearchai.api.EmbeddingIndexTask', "
						+ "0, false, false, 1, '2020-01-01 00:00:00', "
						+ "'aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb')",
				false);
		Context.flushSession();
		Context.clearSession();
		assertNotNull(scheduler.getTaskByName(LEGACY_BACKFILL_TASK_NAME),
				"precondition: legacy task should be registered");

		activator.removeLegacyBackfillTask();
		assertNull(scheduler.getTaskByName(LEGACY_BACKFILL_TASK_NAME),
				"legacy backfill task should be deleted on startup");

		// Idempotent: on a fresh install (task absent) the call is a no-op, not an error.
		activator.removeLegacyBackfillTask();
		assertNull(scheduler.getTaskByName(LEGACY_BACKFILL_TASK_NAME));
	}

	/**
	 * The drug-safety module is built and released with this one, and a {@code require_module} version is only a
	 * minimum: core starts this module beside any drug-safety module at or above it. So a newer one, whose screen this
	 * module's answers were never built against, has to be refused here (ADR Decision 800).
	 */
	@Test
	public void refusesToStartBesideADrugSafetyModuleOfAnotherVersionThanItRequires() {
		register(chartSearchRequiringDrugSafety("1.0.0"), drugSafety("1.0.1"));

		ModuleException refused = assertThrows(ModuleException.class, () -> new ChartSearchAiModuleActivator().willStart(),
				"a drug-safety module newer than the one this module requires passes core's check, so the activator is "
						+ "the only thing that can refuse it");
		assertTrue(refused.getMessage().contains("1.0.0") && refused.getMessage().contains("1.0.1"),
				"the refusal has to name both versions, so an operator can see which module to replace: "
						+ refused.getMessage());
	}

	@Test
	public void startsBesideTheDrugSafetyModuleItRequires() {
		register(chartSearchRequiringDrugSafety("1.0.0"), drugSafety("1.0.0"));

		assertDoesNotThrow(() -> new ChartSearchAiModuleActivator().willStart());
	}

	/**
	 * A {@code config.xml} naming no drug-safety version is a broken build, beside which core would start this module
	 * whatever drug-safety module it found, so the check refuses it rather than reading it as no requirement.
	 */
	@Test
	public void refusesToStartWhenItsOwnConfigNamesNoDrugSafetyVersion() {
		Module unpinned = chartSearchRequiringDrugSafety("1.0.0");
		unpinned.setRequiredModulesMap(Collections.<String, String> emptyMap());
		register(unpinned, drugSafety("1.0.0"));

		assertThrows(ModuleException.class, () -> new ChartSearchAiModuleActivator().willStart(),
				"a config.xml that names no drug-safety version must not start this module beside any drug-safety module");
	}

	@AfterEach
	public void forgetTheRegisteredModules() {
		for (Map<String, Module> modules : java.util.Arrays.asList(ModuleFactory.getLoadedModulesMap(),
				ModuleFactory.getStartedModulesMap())) {
			modules.remove(CHART_SEARCH_MODULE_ID);
			modules.remove(DRUG_SAFETY_MODULE_ID);
		}
	}

	private static final String CHART_SEARCH_MODULE_ID = "chartsearchai";

	private static final String DRUG_SAFETY_MODULE_ID = "drugsafety";

	/** This module as core holds it once its {@code config.xml} is parsed: requiring the drug-safety module by package. */
	private static Module chartSearchRequiringDrugSafety(String requiredVersion) {
		Module module = new Module("Chart Search AI", CHART_SEARCH_MODULE_ID,
				ChartSearchAiModuleActivator.class.getPackage().getName(), "OpenMRS", "", "1.0.0", null);
		module.setRequiredModulesMap(
				Collections.singletonMap(DrugSafetyConstants.class.getPackage().getName(), requiredVersion));
		return module;
	}

	private static Module drugSafety(String version) {
		return new Module("Drug Safety", DRUG_SAFETY_MODULE_ID, DrugSafetyConstants.class.getPackage().getName(),
				"OpenMRS", "", version, null);
	}

	/** Both modules loaded and started, as core holds them when it calls this module's {@code willStart}. */
	private static void register(Module... modules) {
		for (Module module : modules) {
			ModuleFactory.getLoadedModulesMap().put(module.getModuleId(), module);
			ModuleFactory.getStartedModulesMap().put(module.getModuleId(), module);
		}
	}
}
