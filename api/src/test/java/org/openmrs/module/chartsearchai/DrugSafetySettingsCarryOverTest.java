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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openmrs.GlobalProperty;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.GlobalPropertyListener;
import org.openmrs.api.context.Context;
import org.openmrs.module.drugsafety.DrugReferenceService;
import org.openmrs.module.drugsafety.DrugReferenceValidity;
import org.openmrs.module.drugsafety.DrugSafetySettings;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;
import org.openmrs.util.OpenmrsUtil;

/**
 * The drug-safety settings an install set under chartsearchai's names reach the drugsafety module's names when
 * chartsearchai starts (ADR Decision 858). Every case drives the activator's {@code started()}, as core calls it once
 * drugsafety, a module chartsearchai requires, has started.
 */
public class DrugSafetySettingsCarryOverTest extends BaseModuleContextSensitiveTest {

	/**
	 * Each setting chartsearchai declared for the drug-safety checks, spelled as an install stored it, with the name
	 * drugsafety reads it by, the default chartsearchai declared, and a value an operator might have set instead.
	 */
	private static final String[][] MOVED = {
			{ "chartsearchai.drugReference.enabled", DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "false", "true" },
			{ "chartsearchai.drugReference.dataFilePath", DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH,
					"chartsearchai/ddi_knowledge_base.json", "site/interactions.json" },
			{ "chartsearchai.drugReference.sourceFormat", DrugSafetySettings.GP_DRUG_REFERENCE_SOURCE_FORMAT, "ddinter",
					"json" },
			{ "chartsearchai.drugReference.crossReactivityGroupsFilePath",
					DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH,
					"chartsearchai/cross-reactivity-groups.json", "site/groups.json" },
			{ "chartsearchai.drugSafety.validateAnswers", DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED, "true",
					"false" },
			{ "chartsearchai.drugSafety.warnOnDoseExcess", DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_DOSE_EXCESS, "true",
					"false" },
			{ "chartsearchai.drugSafety.warnOnInteractions", DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_INTERACTIONS,
					"true", "false" },
			{ "chartsearchai.drugSafety.warnOnContraindications",
					DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_CONTRAINDICATIONS, "true", "false" },
			{ "chartsearchai.drugSafety.minInteractionSeverity",
					DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY, "minor", "major" },
			{ "chartsearchai.drugSafety.derivedFindings", DrugSafetySettings.GP_DRUG_SAFETY_DERIVED_FINDINGS, "off",
					"major" },
			{ "chartsearchai.drugSafety.maxPairChips", DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS, "10", "25" },
			{ "chartsearchai.drugSafety.weightConceptUuid", DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID,
					"5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "5090AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" },
			{ "chartsearchai.drugSafety.weightMaxAgeDays", DrugSafetySettings.GP_DRUG_SAFETY_WEIGHT_MAX_AGE_DAYS, "90",
					"30" } };

	private static final int OLD = 0, NEW = 1, OLD_DEFAULT = 2, SET = 3;

	@TempDir
	Path applicationData;

	private String previousApplicationData;

	private final List<GlobalPropertyListener> listeners = new ArrayList<>();

	@BeforeEach
	public void pointTheApplicationDataDirectoryAtAnEmptyFolder() {
		previousApplicationData = OpenmrsUtil.getApplicationDataDirectory();
		OpenmrsUtil.setApplicationDataDirectory(applicationData.toString());
	}

	@AfterEach
	public void restore() {
		for (GlobalPropertyListener listener : listeners) {
			admin().removeGlobalPropertyListener(listener);
		}
		OpenmrsUtil.setApplicationDataDirectory(previousApplicationData);
	}

	@Test
	public void everyValueAnInstallSetIsReadByDrugsafetyAndTheOldRowsKeepTheirs() {
		for (String[] setting : MOVED) {
			admin().setGlobalProperty(setting[OLD], setting[SET]);
		}

		start();

		for (String[] setting : MOVED) {
			assertEquals(setting[SET], admin().getGlobalProperty(setting[NEW]),
				setting[OLD] + "'s value must be what drugsafety reads as " + setting[NEW]);
			GlobalProperty old = admin().getGlobalPropertyObject(setting[OLD]);
			assertEquals(setting[SET], old.getPropertyValue(),
				setting[OLD] + " must keep its value, so that a chartsearchai rolled back to reads it intact");
			assertTrue(old.getDescription().contains(setting[NEW]),
				setting[OLD] + "'s description must say where it moved: " + old.getDescription());
		}
	}

	@Test
	public void anOldRowAtChartsearchaisDefaultLeavesWhatAnOperatorSetForDrugsafety() {
		for (String[] setting : MOVED) {
			admin().setGlobalProperty(setting[OLD], setting[OLD_DEFAULT]);
		}
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");

		start();

		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED),
			"an old row no one changed carries no choice, so drugsafety's own value stands");
		for (String[] setting : MOVED) {
			if (!setting[NEW].equals(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED)) {
				assertNull(admin().getGlobalPropertyObject(setting[NEW]),
					setting[OLD] + " at chartsearchai's default must leave " + setting[NEW] + " to drugsafety's default");
			}
		}
	}

	@Test
	public void anInstallWithoutTheOldRowsGainsNoDrugsafetyRows() {
		start();

		for (String[] setting : MOVED) {
			assertNull(admin().getGlobalPropertyObject(setting[NEW]), setting[NEW] + " must not be written from nothing");
		}
	}

	@Test
	public void aDrugsafetyValueChangedAfterTheCarryStaysAtTheNextStart() {
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "25");
		start();
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS, "30");

		start();

		assertEquals("30", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS),
			"the old row did not change, so nothing is carried over the operator's later choice");
	}

	@Test
	public void anOldRowChangedAfterTheCarryIsCarriedAgainWithAWarningNamingDrugsafetysSetting() {
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "25");
		start();
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "40");

		List<String> warnings;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			warnings = capture.messagesAt(Level.WARN);
		}

		assertEquals("40", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS),
			"a content package or an operator writing the old name later must still reach drugsafety");
		assertTrue(warnings.stream().anyMatch(message -> message.contains("chartsearchai.drugSafety.maxPairChips")
				&& message.contains(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS)),
			"the warning must name the setting to write from now on: " + warnings);
	}

	/**
	 * An old row put back to chartsearchai's default after a value was carried is a write someone made, as any later
	 * write is: the checks switched off by a carried {@code false} come back on when the old row is set back.
	 */
	@Test
	public void anOldRowPutBackToChartsearchaisDefaultAfterACarryIsCarriedAgain() {
		admin().setGlobalProperty("chartsearchai.drugSafety.validateAnswers", "false");
		admin().setGlobalProperty("chartsearchai.drugReference.enabled", "true");
		start();
		assertEquals("false", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"precondition: the operator's false was carried");
		admin().setGlobalProperty("chartsearchai.drugSafety.validateAnswers", "true");
		admin().setGlobalProperty("chartsearchai.drugReference.enabled", "false");

		List<String> warnings;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			warnings = capture.messagesAt(Level.WARN);
		}

		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"the checks the old row switched back on must be on");
		assertEquals("false", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED));
		assertTrue(warnings.stream().anyMatch(message -> message.contains("chartsearchai.drugSafety.validateAnswers")
				&& message.contains(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED)),
			"the warning must name the setting to write from now on: " + warnings);
	}

	/**
	 * An old row blanked or deleted after a value was carried asks for the default, as chartsearchai read a blank or
	 * absent setting: the carried {@code false} gives way, and so does a carried pair cap.
	 */
	@Test
	public void anOldRowBlankedOrDeletedAfterACarryAsksForTheDefault() {
		admin().setGlobalProperty("chartsearchai.drugSafety.validateAnswers", "false");
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "25");
		start();
		assertEquals("false", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"precondition: the operator's false was carried");
		admin().setGlobalProperty("chartsearchai.drugSafety.validateAnswers", "");
		admin().purgeGlobalProperty(admin().getGlobalPropertyObject("chartsearchai.drugSafety.maxPairChips"));

		start();

		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"a blanked old row asks for the default, so the checks are on again");
		assertEquals("10", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS),
			"a deleted old row asks for the default too");
		start();
		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"and a further start, nothing having changed, carries nothing over it");
	}

	/**
	 * The first start records an old row it finds absent or blank, so a value written to it afterwards, the default
	 * included, is a later write and lands, as a value written over one it found would.
	 */
	@Test
	public void aDefaultWrittenAfterAFirstStartFoundTheOldRowAbsentOrBlankIsCarried() {
		admin().setGlobalProperty("chartsearchai.drugSafety.warnOnInteractions", "");
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED, "false");
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_INTERACTIONS, "false");
		start();
		admin().setGlobalProperty("chartsearchai.drugSafety.validateAnswers", "true");
		admin().setGlobalProperty("chartsearchai.drugSafety.warnOnInteractions", "true");

		List<String> warnings;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			warnings = capture.messagesAt(Level.WARN);
		}

		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED),
			"a value written to an old row the first start found absent is a later write");
		assertEquals("true", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_WARN_ON_INTERACTIONS),
			"and so is one written to an old row it found blank");
		assertTrue(warnings.stream().anyMatch(message -> message.contains("chartsearchai.drugSafety.validateAnswers")
				&& message.contains(DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED)),
			"the warning must name the setting to write from now on: " + warnings);
	}

	/**
	 * The first start carries a value an install set over one an operator set for drugsafety, since it is what the
	 * install ran with, and warns naming both, so the operator's value is not lost unseen.
	 */
	@Test
	public void aFirstStartCarryingOverADrugsafetyValueAnOperatorSetWarnsNamingBoth() {
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "25");
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS, "30");

		List<String> warnings;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			warnings = capture.messagesAt(Level.WARN);
		}

		assertEquals("25", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS),
			"the value the install ran with is carried");
		assertTrue(warnings.stream().anyMatch(message -> message.contains(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS)
				&& message.contains("30") && message.contains("25")),
			"the warning must name the operator's value it replaced: " + warnings);
	}

	/**
	 * At the first start, an old data-file path at chartsearchai's default with a file sitting there names that file for
	 * drugsafety only where no operator has named another: a drugsafety path set first stands.
	 */
	@Test
	public void aDrugsafetyDataFilePathAnOperatorSetFirstStandsBesideAFileAtTheOldDefaultPath() throws IOException {
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "chartsearchai/ddi_knowledge_base.json");
		write("chartsearchai/ddi_knowledge_base.json");
		admin().setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH, "site/mine.json");

		start();

		assertEquals("site/mine.json", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH),
			"an untouched old path carries no choice over the operator's");
	}

	/**
	 * A data-file path put back to chartsearchai's default after another path was carried asks for the default
	 * dataset: where no file sits at the old default path, drugsafety's setting returns to drugsafety's default, and
	 * where one does, it names that file.
	 */
	@Test
	public void aDataFilePathPutBackToChartsearchaisDefaultAfterACarryNamesTheDefaultDataset() throws IOException {
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "site/interactions.json");
		admin().setGlobalProperty("chartsearchai.drugReference.crossReactivityGroupsFilePath", "site/groups.json");
		start();
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "chartsearchai/ddi_knowledge_base.json");
		admin().setGlobalProperty("chartsearchai.drugReference.crossReactivityGroupsFilePath",
			"chartsearchai/cross-reactivity-groups.json");
		write("chartsearchai/cross-reactivity-groups.json");

		start();

		assertEquals(DrugSafetySettings.DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH,
			admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH),
			"no file sits at chartsearchai's default path, so the default dataset is drugsafety's");
		assertEquals("chartsearchai/cross-reactivity-groups.json",
			admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH),
			"a file sits there, so drugsafety reads it");
	}

	@Test
	public void aDataFilePathAtChartsearchaisDefaultIsCarriedOnlyWhereAFileSitsThere() throws IOException {
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "chartsearchai/ddi_knowledge_base.json");
		admin().setGlobalProperty("chartsearchai.drugReference.crossReactivityGroupsFilePath",
			"chartsearchai/cross-reactivity-groups.json");
		write("chartsearchai/cross-reactivity-groups.json");

		start();

		assertNull(admin().getGlobalPropertyObject(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH),
			"no file sits at chartsearchai's default path, so drugsafety's default stands");
		assertEquals("chartsearchai/cross-reactivity-groups.json",
			admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH),
			"an operator who refreshed the groups by copying a file to the old default path keeps reading it");
	}

	@Test
	public void aDataFilePathAnInstallSetIsCarriedWhetherOrNotAFileSitsThere() {
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "site/interactions.json");

		start();

		assertEquals("site/interactions.json",
			admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH),
			"the operator named that path, and drugsafety reports a file it cannot read as chartsearchai did");
	}

	@Test
	public void theFirstLoadAfterCarryingDefaultsRaisesNoFindingAboutAFileNotRead() {
		for (String[] setting : MOVED) {
			admin().setGlobalProperty(setting[OLD], setting[OLD_DEFAULT]);
		}
		admin().setGlobalProperty("chartsearchai.drugReference.enabled", "true");

		start();

		DrugReferenceService firstLoad = new DrugReferenceService();
		firstLoad.getAll();
		firstLoad.getCrossReactivityGroups();
		List<String> rules = new ArrayList<>();
		firstLoad.getLoadStatus().getFindings().forEach(finding -> rules.add(finding.getRule()));
		firstLoad.getCrossReactivityLoadStatus().getFindings().forEach(finding -> rules.add(finding.getRule()));
		assertTrue(firstLoad.getLoadStatus().isLoaded(), "the shipped knowledge base must load: " + rules);
		assertTrue(!rules.contains(DrugReferenceValidity.CONFIGURED_DATA_FILE_NOT_READ),
			"an untouched install must stay silent about its data files: " + rules);
	}

	@Test
	public void aPairThatFailsLeavesTheOthersCarriedTheStartRunningAndItselfForTheNextStart() {
		admin().setGlobalProperty("chartsearchai.drugSafety.maxPairChips", "25");
		admin().setGlobalProperty("chartsearchai.drugSafety.minInteractionSeverity", "major");
		listen(new GlobalPropertyListener() {

			@Override
			public boolean supportsPropertyName(String propertyName) {
				return DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS.equals(propertyName);
			}

			@Override
			public void globalPropertyChanged(GlobalProperty newValue) {
				throw new IllegalStateException("a listener of another module refusing the save");
			}

			@Override
			public void globalPropertyDeleted(String propertyName) {
			}
		});

		List<String> failed;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			failed = capture.messagesAt(Level.WARN);
		}

		assertEquals("major", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY),
			"one failing pair must not stop the others");
		assertTrue(failed.stream().anyMatch(message -> message.contains("chartsearchai.drugSafety.maxPairChips")),
			"the failure must be logged against its pair: " + failed);
		removeListeners();
		List<String> retried;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName(), Level.INFO)) {
			start();
			retried = capture.messagesAt(Level.INFO);
		}
		assertTrue(retried.stream().anyMatch(message -> message.contains("chartsearchai.drugSafety.maxPairChips")
				&& message.contains(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS)),
			"the pair that failed is carried at the next start: " + retried);
		assertTrue(retried.stream().noneMatch(message -> message.contains("chartsearchai.drugSafety.minInteractionSeverity")),
			"a pair carried already is not carried again: " + retried);
		assertEquals("25", admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_WARNINGS));
	}

	@Test
	public void aFileLeftAtAnOldDefaultPathThatDrugsafetyDoesNotReadIsWarnedAboutAtEveryStart() throws IOException {
		write("chartsearchai/ddi_knowledge_base.json");

		for (int start = 1; start <= 2; start++) {
			List<String> warnings;
			try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
				start();
				warnings = capture.messagesAt(Level.WARN);
			}
			assertTrue(warnings.stream().anyMatch(message -> message.contains("chartsearchai/ddi_knowledge_base.json")
					&& message.contains(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH)
					&& message.contains(DrugSafetySettings.DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH)),
				"start " + start + " must say the file is not read and where drugsafety reads: " + warnings);
		}
	}

	@Test
	public void aFileAtAnOldDefaultPathThatDrugsafetyReadsRaisesNoWarning() throws IOException {
		write("chartsearchai/ddi_knowledge_base.json");
		admin().setGlobalProperty("chartsearchai.drugReference.dataFilePath", "chartsearchai/ddi_knowledge_base.json");

		List<String> warnings;
		try (LogCapture capture = LogCapture.on(DrugSafetySettingsCarryOver.class.getName())) {
			start();
			warnings = capture.messagesAt(Level.WARN);
		}

		assertEquals("chartsearchai/ddi_knowledge_base.json",
			admin().getGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_DATA_FILE_PATH));
		assertTrue(warnings.stream().noneMatch(message -> message.contains("chartsearchai/ddi_knowledge_base.json")),
			"drugsafety reads that file, so there is nothing to warn about: " + warnings);
	}

	@Test
	public void theSettingsChartsearchaiKeepsNameDrugsafetysSettingsInTheirStoredDescriptions() {
		GlobalProperty kept = new GlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS, "true",
				"Answers from the findings. Requires chartsearchai.drugSafety.validateAnswers and "
						+ "chartsearchai.drugReference.enabled.");
		admin().saveGlobalProperty(kept);

		start();

		assertEquals("Answers from the findings. Requires " + DrugSafetySettings.GP_DRUG_SAFETY_CHECKS_ENABLED + " and "
				+ DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED + ".",
			admin().getGlobalPropertyObject(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS).getDescription(),
			"core rewrites only a NULL stored description, so the start renames the moved settings in it");
	}

	private void start() {
		new ChartSearchAiModuleActivator().started();
	}

	private void listen(GlobalPropertyListener listener) {
		admin().addGlobalPropertyListener(listener);
		listeners.add(listener);
	}

	private void removeListeners() {
		for (GlobalPropertyListener listener : listeners) {
			admin().removeGlobalPropertyListener(listener);
		}
		listeners.clear();
	}

	private void write(String relativePath) throws IOException {
		Path file = applicationData.resolve(relativePath);
		Files.createDirectories(file.getParent());
		Files.write(file, "[]".getBytes(StandardCharsets.UTF_8));
	}

	private static AdministrationService admin() {
		return Context.getAdministrationService();
	}
}
