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

import java.io.File;

import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.BaseModuleActivator;
import org.openmrs.module.DaemonToken;
import org.openmrs.module.DaemonTokenAware;
import org.openmrs.module.Module;
import org.openmrs.module.ModuleException;
import org.openmrs.module.ModuleFactory;
import org.openmrs.module.chartsearchai.api.AuditLogPurgeTask;
import org.openmrs.module.chartsearchai.api.impl.LlmProvider;
import org.openmrs.module.chartsearchai.api.impl.PrewarmBootstrapService;
import org.openmrs.module.chartsearchai.api.impl.PrewarmRefreshExecutor;
import org.openmrs.module.chartsearchai.api.impl.WarmupExecutor;
import org.openmrs.module.drugsafety.DrugSafetyConstants;
import org.openmrs.scheduler.SchedulerService;
import org.openmrs.scheduler.TaskDefinition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ChartSearchAiModuleActivator extends BaseModuleActivator implements DaemonTokenAware {

	private static final Logger log = LoggerFactory.getLogger(ChartSearchAiModuleActivator.class);

	private static final String PURGE_TASK_NAME = "Chart Search AI - Audit Log Purge";

	/** Name of the scheduled task registered by pre-querystore versions, whose task class
	 *  ({@code EmbeddingIndexTask}) no longer exists. Removed on startup so upgraded deployments do
	 *  not retain a TaskDefinition pointing at a deleted class. Package-private so the activator's
	 *  test references the same literal. */
	static final String LEGACY_BACKFILL_TASK_NAME = "Chart Search AI - Embedding Backfill";

	private static final long DAILY_INTERVAL_SECONDS = 86400L;

	@Override
	public void setDaemonToken(DaemonToken token) {
		try {
			Context.getRegisteredComponent("chartSearchAi.warmupExecutor", WarmupExecutor.class)
					.setDaemonToken(token);
		}
		catch (APIException e) {
			log.warn("Could not propagate DaemonToken to WarmupExecutor", e);
		}
		try {
			Context.getRegisteredComponent("chartSearchAi.prewarmRefreshExecutor",
					PrewarmRefreshExecutor.class).setDaemonToken(token);
		}
		catch (APIException e) {
			log.warn("Could not propagate DaemonToken to PrewarmRefreshExecutor", e);
		}
		PrewarmBootstrapService prewarm = null;
		try {
			prewarm = Context.getRegisteredComponent(
					"chartSearchAi.prewarmBootstrapService", PrewarmBootstrapService.class);
			prewarm.setDaemonToken(token);
		}
		catch (APIException e) {
			log.warn("Could not propagate DaemonToken to PrewarmBootstrapService", e);
		}
		// Autostart is best-effort and MUST NOT break module startup: it reads a GP and launches a
		// background sweep, either of which could throw if invoked before services are fully ready.
		// Kept in its own broad catch (separate from token propagation above) so a failure here never
		// prevents the token from being set or the module from starting.
		if (prewarm != null) {
			try {
				maybeAutostartPrewarm(prewarm);
			}
			catch (Exception e) {
				log.warn("Prewarm autostart failed (module startup continues)", e);
			}
		}
	}

	/** Resumes/starts the prewarm sweep on startup when chartsearchai.prewarm.autostart is true (the
	 *  enabled gate is enforced inside {@link PrewarmBootstrapService#trigger}). */
	private void maybeAutostartPrewarm(PrewarmBootstrapService prewarm) {
		boolean autostart = ChartSearchAiUtils.getBooleanGlobalProperty(
				ChartSearchAiConstants.GP_PREWARM_AUTOSTART, ChartSearchAiConstants.DEFAULT_PREWARM_AUTOSTART);
		if (autostart) {
			prewarm.trigger(PrewarmBootstrapService.SCOPE_ALL, "start");
		}
	}

	/**
	 * Refuses to start beside a drug-safety module of any version but the one this module's {@code config.xml}
	 * requires. The two are built and released together, and this module's answers are built against that one
	 * screen. A {@code require_module} version is only a minimum, because core's {@code requiredModulesStarted}
	 * compares with {@code >=}, so this check is what refuses a newer one (ADR Decision 800). Core calls this after
	 * it has checked that the required modules are started, and stops this module with the message as its startup
	 * error.
	 *
	 * @throws ModuleException when the drug-safety module's version is not exactly the one required, or the
	 *             {@code config.xml} names none
	 */
	@Override
	public void willStart() {
		String drugSafetyPackage = DrugSafetyConstants.class.getPackage().getName();
		Module self = ModuleFactory.getModuleByPackage(ChartSearchAiModuleActivator.class.getPackage().getName());
		String required = self == null ? null : self.getRequiredModuleVersion(drugSafetyPackage);
		Module drugSafety = ModuleFactory.getModuleByPackage(drugSafetyPackage);
		String found = drugSafety == null ? null : drugSafety.getVersion();
		if (required == null || !required.equals(found)) {
			throw new ModuleException("Chart Search AI requires the drug-safety module at "
					+ (required == null ? "the version its config.xml names, and it names none" : "version " + required
							+ " exactly")
					+ ", and found " + (found == null ? "none" : "version " + found)
					+ ". Install the drugsafety omod built with this chartsearchai omod.");
		}
	}

	@Override
	public void started() {
		log.info("Chart Search AI Module started");
		validateConfiguration();
		removeLegacyBackfillTask();
		registerAuditLogPurgeTask();
	}

	@Override
	public void stopped() {
		log.info("Chart Search AI Module stopping");
		try {
			LlmProvider llmProvider = Context.getRegisteredComponent("llmProvider", LlmProvider.class);
			if (llmProvider != null) {
				llmProvider.shutdown();
			}
		}
		catch (Exception e) {
			log.warn("Error closing LLM provider", e);
		}
		try {
			Context.getRegisteredComponent("chartSearchAi.prewarmRefreshExecutor",
					PrewarmRefreshExecutor.class).shutdown();
		}
		catch (Exception e) {
			log.warn("Error shutting down prewarm refresh executor", e);
		}
		log.info("Chart Search AI Module stopped");
	}

	private void validateConfiguration() {
		String engineType = Context.getAdministrationService()
				.getGlobalProperty(ChartSearchAiConstants.GP_LLM_ENGINE);
		boolean isRemote = ChartSearchAiConstants.LLM_ENGINE_REMOTE.equalsIgnoreCase(
				engineType != null ? engineType.trim() : "");

		if (!isRemote) {
			validateModelFile(ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH, "LLM");
		}
		// chartsearchai no longer owns an embedding model — grounding embeds via querystore's
		// provider (#51), so there is no ONNX model/vocab to validate here.
		warnIfCustomSystemPrompt();
	}

	/**
	 * A custom system prompt REPLACES the built-in one, so it drops every rule the built-in prompt
	 * carries — and the built-in prompt is iterated on with the pipeline. Logged once per startup
	 * when the property is set.
	 *
	 * <p><strong>Why a log line and not the property's own description.</strong> OpenMRS writes a
	 * module's {@code config.xml} description onto a {@code global_property} row only when that row
	 * is being CREATED, or when it exists with a NULL description ({@code Context.checkCoreDataset}).
	 * The row is created by this module's own first startup, from {@code config.xml}, description
	 * included — so every install that has ever run chartsearchai already has a non-null description
	 * and will never receive a revised one. That is broader than "sites that set the property": it is
	 * every upgraded install, whether or not anyone touched this GP.
	 *
	 * <p>Asked of {@link LlmProvider#isCustomSystemPrompt(String)} rather than re-derived, so the
	 * warning cannot come to disagree with what the pipeline actually sends.
	 *
	 * <p>In its own catch, for the reason {@code setDaemonToken} gives above: this is best-effort and
	 * buys nothing but a log line, so it must never be the thing that stops the module starting.
	 * openmrs-core catches only {@code Error} around {@code started()}, so an unchecked exception
	 * here would escape and cost the audit-purge registration below it.
	 *
	 * <p>What it does NOT cover: the property is read fresh on every generation, so a prompt set
	 * through the admin UI takes effect immediately and is not warned about until the next restart.
	 */
	private void warnIfCustomSystemPrompt() {
		try {
			String custom = Context.getAdministrationService()
					.getGlobalProperty(ChartSearchAiConstants.GP_SYSTEM_PROMPT);
			if (LlmProvider.isCustomSystemPrompt(custom)) {
				log.warn("Chart Search AI: '{}' is set, so this deployment uses a custom system prompt "
						+ "and NOT the module's built-in one. A custom prompt replaces the built-in "
						+ "prompt wholesale rather than adding to it, so it does not carry rules added "
						+ "since it was written — including the rule that an answer naming a drug from "
						+ "an ended drug order must say the order is no longer in force (issue #315). "
						+ "Re-derive the custom prompt from the built-in one, or clear the property to "
						+ "use the built-in prompt.", ChartSearchAiConstants.GP_SYSTEM_PROMPT);
			}
		}
		catch (Exception e) {
			log.warn("Could not check whether a custom system prompt is configured", e);
		}
	}

	private void validateModelFile(String globalProperty, String label) {
		String configuredPath = Context.getAdministrationService()
				.getGlobalProperty(globalProperty);
		if (configuredPath == null || configuredPath.trim().isEmpty()) {
			log.warn("Chart Search AI: {} model path not configured. "
					+ "Set '{}' before using the module.", label, globalProperty);
			return;
		}

		try {
			String resolvedPath = ChartSearchAiUtils.resolveModelPath(
					configuredPath.trim(), globalProperty);
			File modelFile = new File(resolvedPath);
			if (!modelFile.canRead()) {
				log.warn("Chart Search AI: {} model file is not readable: {}",
						label, resolvedPath);
			} else {
				log.info("Chart Search AI: {} model file validated: {}", label, resolvedPath);
			}
		}
		catch (IllegalStateException e) {
			log.warn("Chart Search AI: {} model file validation failed: {}",
					label, e.getMessage());
		}
	}

	/**
	 * Removes the "Chart Search AI - Embedding Backfill" scheduled task left behind by
	 * pre-querystore versions. Its task class ({@code EmbeddingIndexTask}) was deleted when
	 * chartsearchai stopped maintaining its own embedding store, so an upgraded deployment would
	 * otherwise keep a {@link TaskDefinition} pointing at a class that no longer loads.
	 *
	 * <p>Idempotent and best-effort: a no-op on fresh installs, and if the scheduler cannot remove
	 * the task (e.g. a JobRunr job left stuck in a {@code DELETED} state), it logs a WARN and leaves
	 * the harmless task in place rather than failing module startup.
	 */
	void removeLegacyBackfillTask() {
		SchedulerService schedulerService = Context.getSchedulerService();
		TaskDefinition existing = schedulerService.getTaskByName(LEGACY_BACKFILL_TASK_NAME);
		if (existing == null) {
			return;
		}
		try {
			// deleteTask both stops the task and removes its definition. Do NOT call shutdownTask
			// first: on the platform-2.9 JobRunr scheduler, deleteTask internally shuts the task
			// down, so a prior shutdownTask leaves the underlying job already DELETED and the
			// internal shutdown then throws IllegalJobStateChangeException (DELETED -> DELETED),
			// aborting the delete and leaving the legacy task behind.
			schedulerService.deleteTask(existing.getId());
			log.info("Removed legacy embedding backfill task (its EmbeddingIndexTask class no longer exists)");
		}
		catch (Exception e) {
			// Non-fatal: the leftover task is harmless (it cannot run — its class is gone), so a
			// failed auto-removal must not noise up startup with an ERROR/stack. WARN with an
			// actionable next step. (Platform-2.9's JobRunr scheduler can leave a job stuck in a
			// DELETED state that deleteTask cannot re-delete; the task can be removed by hand.)
			log.warn("Could not auto-remove the legacy '{}' scheduled task (its EmbeddingIndexTask "
					+ "class no longer exists). It is harmless and cannot run; delete it manually from "
					+ "Manage Scheduler if desired. Cause: {}", LEGACY_BACKFILL_TASK_NAME, e.toString());
		}
	}

	private void registerAuditLogPurgeTask() {
		SchedulerService schedulerService = Context.getSchedulerService();

		TaskDefinition existing = schedulerService.getTaskByName(PURGE_TASK_NAME);
		if (existing != null) {
			log.debug("Audit log purge task already registered");
			return;
		}

		TaskDefinition task = new TaskDefinition();
		task.setName(PURGE_TASK_NAME);
		task.setDescription("Deletes AI chart search audit log entries older than the "
				+ "configured retention period (chartsearchai.auditLogRetentionDays, "
				+ "default 90 days). Set retention to 0 to disable purging.");
		task.setTaskClass(AuditLogPurgeTask.class.getName());
		task.setRepeatInterval(DAILY_INTERVAL_SECONDS);
		task.setStartOnStartup(true);

		try {
			schedulerService.saveTaskDefinition(task);
			log.info("Registered audit log purge task");
		}
		catch (Exception e) {
			log.error("Failed to register audit log purge task", e);
		}
	}
}
