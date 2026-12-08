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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The validator's {@code CAUTION_LEAD_TAIL} puts the drug-safety side's sentence terminators inside a character class
 * of its own as they are, since a scorer written in Python mirrors that pattern's text and cannot read
 * {@link Pattern#quote}'s {@code \Q} and {@code \E} (ADR Decision 836). That reads right only while no member means
 * something in a class, so the case reads a caution lead across every member of the set through
 * {@link DrugSafetyValidator#cautionLead}, over the shipped knowledge base: a member that broke the class would end no
 * lead's sentence, or break the pattern, and the case fails.
 */
public class SentenceTerminatorClassTest {

	@Test
	public void everyTerminatorEndsTheSentenceACautionLeadIsReadIn() {
		DrugSafetyValidator validator = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.shippedServiceWithGroups());
		assertNotNull(validator.cautionLead("Amlodipine can be given, with one caution: check her blood pressure."),
				"precondition: the validator reads a lead that gives the drug with a caution");
		for (char terminator : DrugSafetyText.sentenceTerminators().toCharArray()) {
			String across = "Amlodipine can be given" + terminator + " One caution: check her blood pressure.";
			assertNull(validator.cautionLead(across), "the terminator ends the sentence the lead is read in: " + across);
		}
	}
}
