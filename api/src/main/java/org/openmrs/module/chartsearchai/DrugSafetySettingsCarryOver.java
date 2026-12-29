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

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openmrs.GlobalProperty;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.context.Context;
import org.openmrs.module.drugsafety.ApplicationDataFile;
import org.openmrs.module.drugsafety.DrugSafetySettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Carries the drug-safety settings an install set under chartsearchai's names to the names the drugsafety module reads
 * them by, on every start (ADR Decision 858).
 *
 * <p>chartsearchai declared these 13 settings while the checks were part of it; the checks now live in the drugsafety
 * module, which declares its own and has never read these. Core starts drugsafety first, being required, so its rows
 * exist when {@link ChartSearchAiModuleActivator#started()} calls {@link #carryAll()}, and this version is the one that
 * stops declaring the old names. The carry lives here and not in drugsafety, which knows nothing of chartsearchai.
 *
 * <p>For each setting: where the old row's value differs from the value last carried for it (a marker row of
 * chartsearchai's, which the first start writes, an absent or blank old row included), drugsafety's row takes it and the
 * marker records it. A first start that carries a value over one an operator set for drugsafety warns naming both, the
 * install's value winning since chartsearchai ran with it. So a drugsafety value an
 * operator edits afterwards stays, the old row not having changed, while an old row written again later, by hand or by
 * a content package, is carried at the next start with a warning naming the setting to write instead, whatever value it
 * is given. Only at the first start that sees an old row does a value equal to the default chartsearchai declared carry
 * nothing, since no one chose it there and carrying it would overwrite a value an operator set for drugsafety first. A
 * row blanked or deleted after a start saw it asks for the default, as chartsearchai read a blank or absent setting. A
 * data-file path at chartsearchai's default names the file sitting there, where one does: the old default paths are not
 * drugsafety's, and an operator who refreshed a data file by copying it there keeps reading it, unless, at that first
 * start, an operator has named drugsafety another path. Elsewhere that default asks for the default dataset, which is
 * drugsafety's default path. The old rows stay, their descriptions saying where
 * each moved, so that an earlier chartsearchai, rolled back to, reads its values intact.
 *
 * <p>Nothing here may stop the module starting: core catches only {@code Error} around {@code started()}, so each step
 * runs in its own try, and a failure is logged and leaves that setting for the next start.
 */
final class DrugSafetySettingsCarryOver {

	private static final Logger log = LoggerFactory.getLogger(DrugSafetySettingsCarryOver.class);

	/** The prefix of the marker rows, each recording the value last carried for one moved setting. */
	static final String CARRIED_PREFIX = "chartsearchai.carriedToDrugsafety.";

	/** A setting chartsearchai declared for the checks, the name drugsafety reads it by, and its two defaults. */
	static final class MovedSetting {

		final String oldName;

		final String newName;

		final String oldDefault;

		/** drugsafety's default, for a data-file path; {@code null} for every other setting. */
		final String newDataFileDefault;

		MovedSetting(String oldName, String newName, String oldDefault, String newDataFileDefault) {
			this.oldName = oldName;
			this.newName = newName;
			this.oldDefault = oldDefault;
			this.newDataFileDefault = newDataFileDefault;
		}

		boolean isDataFile() {
			return newDataFileDefault != null;
		}

		/** drugsafety's default for this setting: chartsearchai's for every one but the two data-file paths. */
		String newDefault() {
			return isDataFile() ? newDataFileDefault : oldDefault;
		}

		String markerName() {
			return CARRIED_PREFIX + oldName.substring("chartsearchai.".length());
		}
	}

	/** The 13, with the defaults chartsearchai's {@code config.xml} declared for them before they moved. */
	static final List<MovedSetting> MOVED = Arrays.asList(
		new MovedSetting("chartsearchai.drugReference.enabled", DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "false",
				null),
		new MovedSetting("chartsearchai.drugReference.dataFilePath", DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH,
				"chartsearchai/ddi_knowledge_base.json", DrugSafetySettings.DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH),
		new MovedSetting("chartsearchai.drugReference.sourceFormat", DrugSafetySettings.GP_DRUG_REFERENCE_SOURCE_FORMAT,
				"ddinter", null),
		new MovedSetting("chartsearchai.drugReference.crossReactivityGroupsFilePath",
				DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH, "chartsearchai/cross-reactivity-groups.json",
				DrugSafetySettings.DEFAULT_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH),
		new MovedSetting("chartsearchai.drugSafety.validateAnswers", DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED,
				"true", null),
		new MovedSetting("chartsearchai.drugSafety.warnOnDoseExcess", DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_DOSE_EXCESS,
				"true", null),
		new MovedSetting("chartsearchai.drugSafety.warnOnInteractions",
				DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_INTERACTIONS, "true", null),
		new MovedSetting("chartsearchai.drugSafety.warnOnContraindications",
				DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_CONTRAINDICATIONS, "true", null),
		new MovedSetting("chartsearchai.drugSafety.minInteractionSeverity",
				DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "minor", null),
		new MovedSetting("chartsearchai.drugSafety.derivedFindings", DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS,
				"off", null),
		new MovedSetting("chartsearchai.drugSafety.maxPairChips", DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS,
				"10", null),
		new MovedSetting("chartsearchai.drugSafety.weightConceptUuid",
				DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID, "5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", null),
		new MovedSetting("chartsearchai.drugSafety.weightMaxAgeDays",
				DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_MAX_AGE_DAYS, "90", null));

	/**
	 * The settings chartsearchai keeps beside the checks. Core writes a module's description onto a stored row only
	 * where that row's description is null ({@code Context.checkCoreDataset}), so an install's rows keep naming the
	 * moved settings by their old names until this renames them.
	 */
	static final List<String> KEPT = Arrays.asList(ChartSearchAiConstants.GP_DRUG_REFERENCE_INJECT_FROM_ORDERS,
		ChartSearchAiConstants.GP_DRUG_REFERENCE_INJECT_FROM_QUERY, ChartSearchAiConstants.GP_DRUG_SAFETY_CITE_ORDER_RECORDS,
		ChartSearchAiConstants.GP_DRUG_SAFETY_REPAIR_FINDING_ENUMERATION,
		ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
		ChartSearchAiConstants.GP_DRUG_SAFETY_READ_QUESTIONS_WITH_THE_MODEL,
		ChartSearchAiConstants.GP_DRUG_SAFETY_FINDINGS_RENDERED_BY_CLIENT);

	private DrugSafetySettingsCarryOver() {
	}

	/** Carries every moved setting, renames them in the kept settings' descriptions, and warns of a file left behind. */
	static void carryAll() {
		for (MovedSetting setting : MOVED) {
			try {
				carry(setting);
			}
			catch (RuntimeException e) {
				log.warn("Could not carry {} to {}, the drugsafety module's name for it; the next start tries again",
					setting.oldName, setting.newName, e);
			}
		}
		for (String kept : KEPT) {
			try {
				renameMovedSettingsInTheDescriptionOf(kept);
			}
			catch (RuntimeException e) {
				log.warn("Could not rename the moved drug-safety settings in {}'s description", kept, e);
			}
		}
		for (MovedSetting setting : MOVED) {
			if (setting.isDataFile()) {
				try {
					warnOfAFileLeftAtTheOldDefaultPath(setting);
				}
				catch (RuntimeException e) {
					log.warn("Could not check for a file left at {} under the application data directory",
						setting.oldDefault, e);
				}
			}
		}
	}

	private static void carry(MovedSetting setting) {
		AdministrationService admin = Context.getAdministrationService();
		GlobalProperty old = admin.getGlobalPropertyObject(setting.oldName);
		GlobalProperty marker = admin.getGlobalPropertyObject(setting.markerName());
		String value = old == null ? null : old.getPropertyValue();
		String lastCarried = marker == null ? null : marker.getPropertyValue();
		// The first start that sees a setting records it, absent or blank included, so a value written to the old row
		// afterwards is a later write whatever it is.
		if (marker == null || !Objects.equals(value, lastCarried)) {
			// A row blanked or deleted after a start saw it asks for the default, as chartsearchai read a blank or an
			// absent setting; core stores a blank as null.
			String written = value == null && marker != null ? setting.oldDefault : value;
			String drugsafetyValue = admin.getGlobalProperty(setting.newName);
			String carried = valueToCarry(setting, written, marker != null, drugsafetyValue);
			if (carried != null) {
				admin.setGlobalProperty(setting.newName, carried);
				if (marker != null) {
					log.warn("{} changed after it was carried to {}, so its value was carried again; chartsearchai no"
							+ " longer reads {}: set {} from now on",
						setting.oldName, setting.newName, setting.oldName, setting.newName);
				} else if (drugsafetyValue != null && !drugsafetyValue.equals(carried)
						&& !drugsafetyValue.equals(setting.newDefault())) {
					log.warn("Carried {}'s value, {}, to {}, the setting the drugsafety module reads, over the {} it held,"
							+ " since chartsearchai ran with it; set {} from now on",
						setting.oldName, carried, setting.newName, drugsafetyValue, setting.newName);
				} else {
					log.info("Carried {}'s value to {}, the setting the drugsafety module reads; set {} from now on",
						setting.oldName, setting.newName, setting.newName);
				}
			}
			if (marker == null) {
				marker = new GlobalProperty(setting.markerName(), value,
						"The value of " + setting.oldName + " last carried to " + setting.newName + ", the drugsafety "
								+ "module's setting. chartsearchai carries " + setting.oldName + " again only when its "
								+ "value differs from this one (ADR Decision 858).");
			} else {
				marker.setPropertyValue(value);
			}
			admin.saveGlobalProperty(marker);
		}
		String moved = "Moved to " + setting.newName + ", a setting of the drugsafety module, which reads it in this "
				+ "one's place; chartsearchai no longer reads this setting. The value stays so that an earlier chartsearchai, "
				+ "rolled back to, reads it (ADR Decision 858).";
		if (old != null && !moved.equals(old.getDescription())) {
			old.setDescription(moved);
			admin.saveGlobalProperty(old);
		}
	}

	/**
	 * @param seenBefore whether an earlier start saw the old row, its marker recording what it held then
	 * @param drugsafetyValue what drugsafety's setting holds now, {@code null} where it is unset
	 * @return what drugsafety's setting takes for the old row's {@code value}, or {@code null} for nothing: a value other
	 *         than chartsearchai's default, someone's choice; a data-file path at that default where a file sits at it
	 *         under the application data directory, unless, at the first start that sees the row, an operator has named
	 *         drugsafety another path, whose choice stands; and, once an earlier start has seen the row, its default too,
	 *         the change being a write someone made, a data-file path's taken as drugsafety's default dataset. A
	 *         {@code null} value at the first start that sees the row is read as the default by both modules, so it
	 *         carries nothing.
	 */
	private static String valueToCarry(MovedSetting setting, String value, boolean seenBefore, String drugsafetyValue) {
		if (value == null) {
			return null;
		}
		if (!value.equals(setting.oldDefault)) {
			return value;
		}
		if (setting.isDataFile() && aFileSitsAt(value, setting.oldName)
				&& (seenBefore || drugsafetyValue == null || drugsafetyValue.equals(setting.newDataFileDefault))) {
			return value;
		}
		if (!seenBefore) {
			return null;
		}
		return setting.isDataFile() ? setting.newDataFileDefault : value;
	}

	private static boolean aFileSitsAt(String relativePath, String settingName) {
		try {
			ApplicationDataFile.resolve(relativePath, settingName);
			return true;
		}
		catch (IllegalStateException e) {
			return false;
		}
	}

	private static void renameMovedSettingsInTheDescriptionOf(String keptName) {
		AdministrationService admin = Context.getAdministrationService();
		GlobalProperty kept = admin.getGlobalPropertyObject(keptName);
		if (kept == null || kept.getDescription() == null) {
			return;
		}
		String renamed = kept.getDescription();
		for (MovedSetting setting : MOVED) {
			renamed = Pattern.compile("(?<![\\w.])" + Pattern.quote(setting.oldName) + "(?!\\w)").matcher(renamed)
					.replaceAll(Matcher.quoteReplacement(setting.newName));
		}
		if (!renamed.equals(kept.getDescription())) {
			kept.setDescription(renamed);
			admin.saveGlobalProperty(kept);
		}
	}

	/**
	 * README told operators to refresh a data file by copying it to chartsearchai's default path, with no setting to
	 * edit. drugsafety's default paths differ, so a file copied there after the upgrade is never read, and silently, a
	 * rule staying silent at its default. Warned of on every start while drugsafety's setting names another path.
	 */
	private static void warnOfAFileLeftAtTheOldDefaultPath(MovedSetting setting) {
		if (!aFileSitsAt(setting.oldDefault, setting.newName)) {
			return;
		}
		String named = Context.getAdministrationService().getGlobalProperty(setting.newName);
		String read = named == null ? setting.newDataFileDefault : named;
		if (setting.oldDefault.equals(read)) {
			return;
		}
		log.warn("A file sits at {} under the application data directory, where chartsearchai's drug-safety checks read"
				+ " it by default; the drugsafety module reads {} instead, the path {} names, so that file is not read. "
				+ "Move it to {}, or set {} to {}",
			setting.oldDefault, read, setting.newName, read, setting.newName, setting.oldDefault);
	}
}
