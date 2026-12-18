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

import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a consumer outside this package reads of a {@link SafetyWarning} that the warning keeps off the wire: each of
 * its package-private readers, under the reader's own name, returning what the reader returns (ADR Decision 847).
 *
 * <p>These are readings, not the warning's accessors. Every public zero-argument accessor of the warning is a key the
 * wire publishes ({@code ChartSearchAiSafetyWarningSeverityWireTest}); a reading is no accessor of the warning's, so
 * that test asks no key of it, and what keeps a reading off the wire is who reads it: {@code ArchitectureGuardTest}
 * holds its readers in the api to four named classes of chartsearchai's, each rendering the side's findings, and the
 * wire test keeps it out of the controller (ADR Decisions 826, 838, 847). A static method on the warning itself would
 * have done as much, as {@link SafetyWarning#pairsOf} does for a count it computes, but under the reader's own name it
 * would make a method reference to the reader ambiguous inside the package. The two dates are copies, so that a reader
 * outside the package cannot change the warning's own.
 */
public final class SafetyWarningReadings {

	private SafetyWarningReadings() {
	}

	/** {@link SafetyWarning#alreadyOrdered()} of {@code finding}. */
	public static AlreadyOrderedDrug alreadyOrdered(SafetyWarning finding) {
		return finding.alreadyOrdered();
	}

	/** {@link SafetyWarning#carriesUnratedRelationship()} of {@code finding}. */
	public static boolean carriesUnratedRelationship(SafetyWarning finding) {
		return finding.carriesUnratedRelationship();
	}

	/** {@link SafetyWarning#chartRecords()} of {@code finding}. */
	public static Set<String> chartRecords(SafetyWarning finding) {
		return finding.chartRecords();
	}

	/** {@link SafetyWarning#classPartnerRows()} of {@code finding}. */
	public static List<DrugReference> classPartnerRows(SafetyWarning finding) {
		return finding.classPartnerRows();
	}

	/** {@link SafetyWarning#currentOrderDisplays()} of {@code finding}. */
	public static List<String> currentOrderDisplays(SafetyWarning finding) {
		return finding.currentOrderDisplays();
	}

	/** {@link SafetyWarning#isACrossReactivityFinding()} of {@code finding}. */
	public static boolean isACrossReactivityFinding(SafetyWarning finding) {
		return finding.isACrossReactivityFinding();
	}

	/** {@link SafetyWarning#isARecordedAllergyToItsOwnDrug()} of {@code finding}. */
	public static boolean isARecordedAllergyToItsOwnDrug(SafetyWarning finding) {
		return finding.isARecordedAllergyToItsOwnDrug();
	}

	/** {@link SafetyWarning#isARecordedAllergyToItsSubstance()} of {@code finding}. */
	public static boolean isARecordedAllergyToItsSubstance(SafetyWarning finding) {
		return finding.isARecordedAllergyToItsSubstance();
	}

	/** {@link SafetyWarning#matchedOrderDisplays()} of {@code finding}. */
	public static List<String> matchedOrderDisplays(SafetyWarning finding) {
		return finding.matchedOrderDisplays();
	}

	/** {@link SafetyWarning#matchedOrderNames()} of {@code finding}. */
	public static List<String> matchedOrderNames(SafetyWarning finding) {
		return finding.matchedOrderNames();
	}

	/** {@link SafetyWarning#orderScheduledStart()} of {@code finding}, a copy. */
	public static Date orderScheduledStart(SafetyWarning finding) {
		Date start = finding.orderScheduledStart();
		return start == null ? null : new Date(start.getTime());
	}

	/** {@link SafetyWarning#partnerOrderCounts()} of {@code finding}. */
	public static Map<String, Integer> partnerOrderCounts(SafetyWarning finding) {
		return finding.partnerOrderCounts();
	}

	/** {@link SafetyWarning#partnerOrdersUnderOtherNames()} of {@code finding}. */
	public static Map<String, Integer> partnerOrdersUnderOtherNames(SafetyWarning finding) {
		return finding.partnerOrdersUnderOtherNames();
	}

	/** {@link SafetyWarning#partnerRows()} of {@code finding}. */
	public static Map<String, List<DrugReference>> partnerRows(SafetyWarning finding) {
		return finding.partnerRows();
	}

	/** {@link SafetyWarning#partnerScheduledStarts()} of {@code finding}, in its order, each date a copy. */
	public static Map<String, Date> partnerScheduledStarts(SafetyWarning finding) {
		Map<String, Date> copies = new LinkedHashMap<String, Date>();
		for (Map.Entry<String, Date> start : finding.partnerScheduledStarts().entrySet()) {
			copies.put(start.getKey(), start.getValue() == null ? null : new Date(start.getValue().getTime()));
		}
		return Collections.unmodifiableMap(copies);
	}

	/** {@link SafetyWarning#statesAProposedDrugIsAlreadyOrdered()} of {@code finding}. */
	public static boolean statesAProposedDrugIsAlreadyOrdered(SafetyWarning finding) {
		return finding.statesAProposedDrugIsAlreadyOrdered();
	}

	/** {@link SafetyWarning#statesOrdersSharingASubstance()} of {@code finding}. */
	public static boolean statesOrdersSharingASubstance(SafetyWarning finding) {
		return finding.statesOrdersSharingASubstance();
	}

	/** {@link SafetyWarning#subjectRows()} of {@code finding}. */
	public static List<DrugReference> subjectRows(SafetyWarning finding) {
		return finding.subjectRows();
	}
}
