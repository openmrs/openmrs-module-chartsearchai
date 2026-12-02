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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What an answering module composes with off a {@link SafetyWarning} and the wire never carries: a chip's unpublished
 * readings, and the copies of it stamped for one statement.
 *
 * <p>{@code SafetyWarning} keeps every one of these package-private, and that is a contract, not a habit: each public
 * zero-argument accessor of a chip names a key on the wire, with the value the accessor reads (issue #340), and these are
 * deliberately not published — each accessor's own javadoc says why. chartsearchai's injector and answer statements read
 * them, and since the screen moved to this module they read them from another one (ADR Decision 800), so they reach
 * them here: static, and taking the chip, the shape that wire contract excludes by design because a per-chip wire field
 * takes no argument.
 *
 * <p>Each method is the chip's own accessor and nothing more, so the meaning of a reading is on that accessor and is not
 * restated here.
 */
public final class SafetyWarningReadings {

	private SafetyWarningReadings() {
	}

	/** @see SafetyWarning#carriesUnratedRelationship() */
	public static boolean carriesUnratedRelationship(SafetyWarning warning) {
		return warning.carriesUnratedRelationship();
	}

	/** @see SafetyWarning#reconciledPartnerNoteName(DrugReference.Interaction) */
	public static String reconciledPartnerNoteName(SafetyWarning warning, DrugReference.Interaction rule) {
		return warning.reconciledPartnerNoteName(rule);
	}

	/** @see SafetyWarning#matchedOrderNames() */
	public static List<String> matchedOrderNames(SafetyWarning warning) {
		return warning.matchedOrderNames();
	}

	/** @see SafetyWarning#matchedOrderDisplays() */
	public static List<String> matchedOrderDisplays(SafetyWarning warning) {
		return warning.matchedOrderDisplays();
	}

	/** @see SafetyWarning#currentOrderDisplays() */
	public static List<String> currentOrderDisplays(SafetyWarning warning) {
		return warning.currentOrderDisplays();
	}

	/** @see SafetyWarning#orderDisplayPrintedAs(String) */
	public static String orderDisplayPrintedAs(SafetyWarning warning, String printed) {
		return warning.orderDisplayPrintedAs(printed);
	}

	/** @see SafetyWarning#partnerScheduledStarts() */
	public static Map<String, String> partnerScheduledStarts(SafetyWarning warning) {
		return warning.partnerScheduledStarts();
	}

	/** @see SafetyWarning#partnerOrderCounts() */
	public static Map<String, Integer> partnerOrderCounts(SafetyWarning warning) {
		return warning.partnerOrderCounts();
	}

	/** @see SafetyWarning#partnerOrdersUnderOtherNames() */
	public static Map<String, Integer> partnerOrdersUnderOtherNames(SafetyWarning warning) {
		return warning.partnerOrdersUnderOtherNames();
	}

	/** @see SafetyWarning#classPartnerRows() */
	public static List<DrugReference> classPartnerRows(SafetyWarning warning) {
		return warning.classPartnerRows();
	}

	/** @see SafetyWarning#orderScheduledStart() */
	public static String orderScheduledStart(SafetyWarning warning) {
		return warning.orderScheduledStart();
	}

	/** @see SafetyWarning#isARecordedAllergyToItsOwnDrug() */
	public static boolean isARecordedAllergyToItsOwnDrug(SafetyWarning warning) {
		return warning.isARecordedAllergyToItsOwnDrug();
	}

	/** @see SafetyWarning#isACrossReactivityFinding() */
	public static boolean isACrossReactivityFinding(SafetyWarning warning) {
		return warning.isACrossReactivityFinding();
	}

	/** @see SafetyWarning#isARecordedAllergyToItsSubstance() */
	public static boolean isARecordedAllergyToItsSubstance(SafetyWarning warning) {
		return warning.isARecordedAllergyToItsSubstance();
	}

	/** @see SafetyWarning#asStatedInTheAnswer() */
	public static SafetyWarning asStatedInTheAnswer(SafetyWarning warning) {
		return warning.asStatedInTheAnswer();
	}

	/** @see SafetyWarning#asAboutAnotherOfHerMedications() */
	public static SafetyWarning asAboutAnotherOfHerMedications(SafetyWarning warning) {
		return warning.asAboutAnotherOfHerMedications();
	}

	/** @see SafetyWarning#asCrossReactivityBesideHerStatedConflicts() */
	public static SafetyWarning asCrossReactivityBesideHerStatedConflicts(SafetyWarning warning) {
		return warning.asCrossReactivityBesideHerStatedConflicts();
	}

	/** @see SafetyWarning#withFindingCitation(Integer) */
	public static SafetyWarning withFindingCitation(SafetyWarning warning, Integer citation) {
		return warning.withFindingCitation(citation);
	}

	/** @see SafetyWarning#subjectRows() */
	public static List<DrugReference> subjectRows(SafetyWarning warning) {
		return warning.subjectRows();
	}

	/** @see SafetyWarning#restrictedTo(Predicate) */
	public static SafetyWarning restrictedTo(SafetyWarning warning, Predicate<SafetyWarning> keep) {
		return warning.restrictedTo(keep);
	}

	/** @see SafetyWarning#rowsOfPartner(String) */
	public static List<DrugReference> rowsOfPartner(SafetyWarning warning, String partner) {
		return warning.rowsOfPartner(partner);
	}

	/** @see SafetyWarning#partnerRows() */
	public static Map<String, List<DrugReference>> partnerRows(SafetyWarning warning) {
		return warning.partnerRows();
	}

	/** @see SafetyWarning#statesOrdersSharingASubstance() */
	public static boolean statesOrdersSharingASubstance(SafetyWarning warning) {
		return warning.statesOrdersSharingASubstance();
	}

	/** @see SafetyWarning#statesAProposedDrugIsAlreadyOrdered() */
	public static boolean statesAProposedDrugIsAlreadyOrdered(SafetyWarning warning) {
		return warning.statesAProposedDrugIsAlreadyOrdered();
	}

	/** @see SafetyWarning#alreadyOrdered() */
	public static AlreadyOrderedDrug alreadyOrdered(SafetyWarning warning) {
		return warning.alreadyOrdered();
	}

	/** @see SafetyWarning#chartRecords() */
	public static Set<String> chartRecords(SafetyWarning warning) {
		return warning.chartRecords();
	}
}
