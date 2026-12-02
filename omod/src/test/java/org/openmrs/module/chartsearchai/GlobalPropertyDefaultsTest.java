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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.openmrs.module.drugsafety.DrugSafetyConstants;

/**
 * The global-property defaults a constant asserts and {@code config.xml} declares have to be the same
 * string, because the load-time validity check decides whether to be LOUD by comparing the configured
 * value with the declared default: an untouched default is the normal state of every install and must be
 * silent, while an operator naming a file that was then not read is issue #156's defect and must not be.
 *
 * <p>Two paths, one string each, and the module never creates either file — so a drift between the two
 * declarations makes every install loud (if the constant goes stale) or every misconfiguration silent (if
 * {@code config.xml} does), and both failures are invisible: the load still works, and the count still
 * looks healthy. That is the same class of silent-and-plausible failure the check exists to find, one
 * level up, which is why it is pinned rather than left to review.
 *
 * <p>{@code config.xml} is read as the omod's own resource, so this reads what ships. The drug-safety module's, which
 * declares the screen's settings since they moved there (ADR Decision 800), is read from its source: Maven filters that
 * file, so a default carrying a placeholder fails here rather than being compared unfiltered.
 */
public class GlobalPropertyDefaultsTest {

	@Test
	public void hubEndpointIsDeclaredButNotEnabledWithoutConfiguration() throws Exception {
		assertEquals("", declaredDefaults().get(ChartSearchAiConstants.GP_HUB_ENDPOINT_URL));
	}

	@Test
	public void everyDefaultTheValidityCheckComparesAgainstIsTheOneConfigXmlDeclares() throws Exception {
		Map<String, String> declared = declaredDefaults();

		assertEquals(DrugSafetyConstants.DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH,
				declared.get(DrugSafetyConstants.GP_DRUG_REFERENCE_DATA_FILE_PATH),
				"DrugReferenceValidity treats this value as 'the operator changed nothing', so a drift "
						+ "here makes every install warn about its own default");
		assertEquals(DrugSafetyConstants.DEFAULT_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH,
				declared.get(DrugSafetyConstants.GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH),
				"and the groups dataset is the case that was confirmed live on issue #156: the module "
						+ "never creates this file, so every untouched install falls back");
		assertEquals(DrugSafetyConstants.DEFAULT_DRUG_REFERENCE_SOURCE_FORMAT,
				declared.get(DrugSafetyConstants.GP_DRUG_REFERENCE_SOURCE_FORMAT),
				"the format default is the same comparison, and is also what an unrecognised value "
						+ "falls back to");
	}

	/**
	 * A BEHAVIOUR flag whose two declarations must agree, which is a different reason from the three
	 * above rather than a fourth instance of theirs. Those are compared by the validity check to
	 * decide whether to be loud; this one decides what an install RENDERS. The constant is what
	 * {@code getBooleanGlobalProperty} falls back to where no property is set — every contextless test
	 * in this build — while {@code config.xml}'s value is what OpenMRS writes into a real install. Let
	 * them drift and the api suite pins one rendering while every install ships the other, with
	 * nothing failing: exactly the silent-and-plausible shape this class exists for.
	 *
	 * <p>Written as a comparison of the STRINGS both sides publish rather than of a parsed boolean, so
	 * a {@code config.xml} value that is neither {@code true} nor {@code false} fails here rather than
	 * being quietly read as off.
	 */
	@Test
	public void theRecordNumberFlagShipsTheDefaultItsConstantAsserts() throws Exception {
		assertEquals(String.valueOf(ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_CITE_ORDER_RECORDS),
				declaredDefaults().get(ChartSearchAiConstants.GP_DRUG_SAFETY_CITE_ORDER_RECORDS),
				"issue #379's record number is off until an install asks for it, and the constant every "
						+ "contextless test falls back to has to say the same thing config.xml ships");
	}

	/**
	 * The derived tier's switch (issues #391 and #473, ADR Decision 111), for the same reason as the record
	 * number flag above: the constant is what every contextless test falls back to, and
	 * {@code config.xml}'s value is what an install runs. A drift would pin one install in the api suite
	 * and ship another.
	 */
	@Test
	public void theDerivedFindingsSwitchShipsTheDefaultItsConstantAsserts() throws Exception {
		assertEquals(DrugSafetyConstants.DEFAULT_DRUG_SAFETY_DERIVED_FINDINGS,
				declaredDefaults().get(DrugSafetyConstants.GP_DRUG_SAFETY_DERIVED_FINDINGS),
				"the derived tier is off until an install asks for it");
	}

	/**
	 * The module-composed answer's switch (issue #562, ADR Decision 131), for the same reason again: the api
	 * suite reads the constant, an install runs {@code config.xml}'s value, and flipping one of them alone
	 * would ship a default nothing in the build exercised.
	 */
	@Test
	public void theAnswerFromFindingsSwitchShipsTheDefaultItsConstantAsserts() throws Exception {
		assertEquals(String.valueOf(ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS),
				declaredDefaults().get(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS),
				"the constant every contextless test falls back to has to say what config.xml ships");
	}

	@Test
	public void providerSettingsAreDeclaredWithTheRegistryDefaults() throws Exception {
		Map<String, String> declared = declaredDefaults();
		assertEquals("bundled", declared.get("chartsearchai.providers.enabled"));
		assertEquals("bundled", declared.get("chartsearchai.providers.default"));
	}

	/**
	 * @return every {@code <property>} that declares a {@code <defaultValue>} in this module's {@code config.xml} or
	 *         in the drug-safety module's, which no property may be declared in both of
	 */
	private static Map<String, String> declaredDefaults() throws Exception {
		Map<String, String> defaults;
		try (InputStream in = GlobalPropertyDefaultsTest.class.getResourceAsStream("/config.xml")) {
			assertNotNull(in, "config.xml should be on the omod classpath");
			defaults = defaultsDeclaredIn(in);
		}
		Path drugSafety = drugSafetyConfigXml();
		try (InputStream in = Files.newInputStream(drugSafety)) {
			for (Map.Entry<String, String> declared : defaultsDeclaredIn(in).entrySet()) {
				assertFalse(declared.getValue().contains("${"), drugSafety + " declares " + declared.getKey()
						+ "'s default as a placeholder, which Maven fills in and this source read does not");
				assertNull(defaults.put(declared.getKey(), declared.getValue()), declared.getKey()
						+ " is declared in both modules' config.xml, so which default an install gets depends on "
						+ "which module started first");
			}
		}
		return defaults;
	}

	private static Map<String, String> defaultsDeclaredIn(InputStream in) throws Exception {
		Map<String, String> defaults = new LinkedHashMap<String, String>();
		NodeList properties = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in)
				.getElementsByTagName("globalProperty");
		for (int i = 0; i < properties.getLength(); i++) {
			Element property = (Element) properties.item(i);
			NodeList name = property.getElementsByTagName("property");
			NodeList value = property.getElementsByTagName("defaultValue");
			if (name.getLength() > 0 && value.getLength() > 0) {
				defaults.put(name.item(0).getTextContent().trim(), value.item(0).getTextContent().trim());
			}
		}
		return defaults;
	}

	/** The drug-safety module's {@code config.xml}, found by walking up from the working directory, which surefire sets
	 *  to this module's. */
	private static Path drugSafetyConfigXml() {
		for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
			Path candidate = dir.resolve("drugsafety/omod/src/main/resources/config.xml");
			if (Files.isRegularFile(candidate)) {
				return candidate;
			}
		}
		throw new IllegalStateException("no drugsafety/omod/src/main/resources/config.xml above "
				+ Paths.get("").toAbsolutePath() + ", so the drug-safety settings' defaults cannot be compared");
	}
}
