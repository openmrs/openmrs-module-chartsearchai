/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety.reference;

import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * The drug-safety screen's package-private test seams, for the tests in chartsearchai's reference package that drive the
 * screen beside chartsearchai's injector: {@code DrugReferenceTestSupport}, which builds both modules' fixtures, and the
 * tests whose subject is the injector. A test whose subject is the screen is declared in the screen's package and reaches
 * the seams itself (ADR Decision 800).
 *
 * <p>Declared in the screen's own package under chartsearchai's {@code src/test}, as {@code SafetyWarningFixtures} is in
 * the omod's (ADR Decision 92): it reaches the seams with no production change, a split package across two artifacts
 * being legal on the plain classpath surefire gives these tests.
 *
 * <p>Each method is the seam and nothing more, so what a seam means is on the seam and is not restated here. It carries
 * only the seams a test in that other package reaches, so it cannot become a second way into the screen.
 */
public final class DrugSafetyTestSeams {

	private DrugSafetyTestSeams() {
	}

	/** @see PatientClinicalContext#PatientClinicalContext(Integer, Double, Set, Set, Set, Set, List, Set, boolean, boolean) */
	public static PatientClinicalContext patientClinicalContext(Integer ageYears, Double weightKg,
			Set<String> activeDrugNames, Set<String> activeDrugAtcCodes, Set<String> allergyTokens,
			Set<String> conditionTokens, List<PatientClinicalContext.ActiveDrugOrder> activeDrugOrders,
			Set<String> activeDrugReferenceNames, boolean contraindicationRecordsRead,
			boolean activeDrugOrderReadCompleted) {
		return new PatientClinicalContext(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens,
				conditionTokens, activeDrugOrders, activeDrugReferenceNames, contraindicationRecordsRead,
				activeDrugOrderReadCompleted);
	}

	/** @see PatientClinicalContext.ActiveDrugOrder#named(String, String, Set, Set, Set, String) */
	public static PatientClinicalContext.ActiveDrugOrder named(String uuid, String display, Set<String> names,
			Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, names, atcCodes, administrationTerms,
				conceptUuid);
	}

	/** @see PatientClinicalContext.ActiveDrugOrder#named(String, String, Set, Set, Set, String, Date) */
	public static PatientClinicalContext.ActiveDrugOrder named(String uuid, String display, Set<String> names,
			Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid, Date scheduledStart) {
		return PatientClinicalContext.ActiveDrugOrder.named(uuid, display, names, atcCodes, administrationTerms,
				conceptUuid, scheduledStart);
	}

	/** @see PatientClinicalContext.ActiveDrugOrder#namedByCodesOnly(String, String, Set) */
	public static PatientClinicalContext.ActiveDrugOrder namedByCodesOnly(String uuid, String display,
			Set<String> atcCodes) {
		return PatientClinicalContext.ActiveDrugOrder.namedByCodesOnly(uuid, display, atcCodes);
	}

	/** @see PatientClinicalContext#hasAllergyToken(String) */
	public static boolean hasAllergyToken(PatientClinicalContext context, String token) {
		return context.hasAllergyToken(token);
	}

	/** @see PatientClinicalContextBuilder#codeOnlyDisplay(Set) */
	public static String codeOnlyDisplay(Set<String> normalizedCodes) {
		return PatientClinicalContextBuilder.codeOnlyDisplay(normalizedCodes);
	}

	/** @see DrugSafetyValidator#validate(String, String, PatientClinicalContext) */
	public static List<SafetyWarning> validate(DrugSafetyValidator validator, String answer, String question,
			PatientClinicalContext context) {
		return validator.validate(answer, question, context);
	}

	/** @see DrugSafetyValidator#setDrugReferenceService(DrugReferenceService) */
	public static void setDrugReferenceService(DrugSafetyValidator validator, DrugReferenceService service) {
		validator.setDrugReferenceService(service);
	}

	/** @see DrugSafetyValidator#isConditionRule(DrugReference.Contraindication) */
	public static boolean isConditionRule(DrugReference.Contraindication contraindication) {
		return DrugSafetyValidator.isConditionRule(contraindication);
	}

	/** @see DrugSafetyValidator#selfNamedAllergyRule(DrugReference, DrugReference.Contraindication) */
	public static boolean selfNamedAllergyRule(DrugReference reference, DrugReference.Contraindication contraindication) {
		return DrugSafetyValidator.selfNamedAllergyRule(reference, contraindication);
	}

	/** @see DrugReference#isNamed(String) */
	public static boolean isNamed(DrugReference reference, String token) {
		return reference.isNamed(token);
	}

	/** @see DrugReferenceService#setSource(DrugReferenceSource) */
	public static void setSource(DrugReferenceService service, DrugReferenceSource source) {
		service.setSource(source);
	}

	/** @see DrugReferenceService#setEntries(List) */
	public static void setEntries(DrugReferenceService service, List<DrugReference> entries) {
		service.setEntries(entries);
	}

	/** @see DrugReferenceService#setCrossReactivityGroups(List) */
	public static void setCrossReactivityGroups(DrugReferenceService service, List<CrossReactivityGroup> groups) {
		service.setCrossReactivityGroups(groups);
	}

	/** @see DrugReferenceService#findByQuery(String) */
	public static List<DrugReference> findByQuery(DrugReferenceService service, String question) {
		return service.findByQuery(question);
	}

	/** @see DrugReferenceService#findByActiveOrders(PatientClinicalContext) */
	public static List<DrugReference> findByActiveOrders(DrugReferenceService service, PatientClinicalContext context) {
		return service.findByActiveOrders(context);
	}

	/** @see DrugReferenceService#findNamedSubstances(String, List) */
	public static List<DrugReference> findNamedSubstances(DrugReferenceService service, String drugName,
			List<DrugReference> implied) {
		return service.findNamedSubstances(drugName, implied);
	}

	/** @see AtcDrugReferenceSource#parse(InputStream) */
	public static List<DrugReference> parseAtc(InputStream in) throws IOException {
		return AtcDrugReferenceSource.parse(in);
	}

	/** @see DdiDrugReferenceSource#parse(InputStream) */
	public static List<DrugReference> parseDdi(InputStream in) throws IOException {
		return DdiDrugReferenceSource.parse(in);
	}

	/** @see JsonDrugReferenceSource#parse(InputStream) */
	public static List<DrugReference> parseJson(InputStream in) throws IOException {
		return JsonDrugReferenceSource.parse(in);
	}
}
