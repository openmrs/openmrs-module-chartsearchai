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

import java.io.IOException;

import org.junit.jupiter.api.Test;

/**
 * An injected {@code safety_finding} states what the finding LICENSES, and that follows the severity
 * the chip already carries.
 *
 * <p><b>Why this exists (issue #283).</b> The severity of an interaction is decided deterministically
 * — {@link DrugReference.Interaction#getSeverity()} travels onto the chip through
 * {@link SafetyWarning#getSeverity()} (issue #207) — but nothing downstream said what a given rating
 * licenses. The record handed to the model carried the severity as a WORD inside prose, and the
 * system prompt instructed that a finding naming the drug is "evidence against giving it" with no
 * gradation, so a Minor row produced the same refusal a Major one does. Measured on the standalone,
 * `main` @ b0cfe545: "Is gentamicin appropriate for this patient?" answered *"No — gentamicin should
 * not be given"* on a finding whose own mechanism text ends "No special precautions are necessary."
 *
 * <p><b>Why the ratings split where they do.</b> {@code major} withholds and {@code moderate},
 * {@code minor} and {@code unknown} are cautions — ADR Decision 109, which moved {@code moderate}.
 * <b>Unrated is not low-rated</b> — a null severity is a curated hand-authored rule, which
 * {@code DrugSafetyValidator.severityPriority} already sorts ABOVE {@code major} for exactly that
 * reason — so an unrated rule must license withholding, and this is the case a "no rating means
 * nothing serious" reading would get backwards.
 *
 * <p><b>Scope: every finding, and that is the correction rather than the starting point.</b> The
 * clause was first scoped to interaction findings, on the reasoning that a contraindication licenses
 * withholding without needing to say so. It does not, because the prompt's evidence-against claim is
 * now CONDITIONAL on the finding saying it, so a finding matching neither antecedent falls through to
 * whichever branch the model reaches for. Measured on the standalone against {@code main} @ b0cfe545,
 * one Severe recorded Aspirin allergy and one NSAID cross-reactivity chip: <em>"No — ibuprofen should
 * not be taken"</em> became <em>"Ibuprofen can be given, with one caution"</em>, 3 of 3, and came back
 * once the contraindication stated its strength.
 */
public class SafetyFindingSeverityStrengthTest {

	/**
	 * {@code ratedAReasonToWithhold} asks {@code ratingLicensesWithholding} and adds nothing but the
	 * exclusion of an unrated rule (issue #471, review round 1 of PR #474). A boundary of its own — its
	 * pre-#471 shape was a second {@code >= severityRank("moderate")} — is how the two came apart once
	 * already, and the parallel copy that equals today's boundary ({@code >= severityRank("major")})
	 * leaves every behavioural case green, so the BODY is pinned. A reword that keeps the rule re-reads
	 * this case; one that adds a second boundary is the drift it exists to stop.
	 */
	@Test
	public void theModulesOwnWithholdingAnswerAsksTheOneRatingBoundaryAndNoSecond() throws IOException {
		SourceScan scan = new SourceScan("src/main/java/org/openmrs/module/chartsearchai/reference/"
				+ "DrugSafetyValidator.java");
		String body = scan.text(scan.body("static boolean ratedAReasonToWithhold(String severity)"))
				.replaceAll("\\s+", " ");
		assertEquals("{ return severityRank(severity) >= 0 && ratingLicensesWithholding(severity); }", body,
				"the module's own withholding answer (ADR Decision 108) must be ratingLicensesWithholding "
						+ "less the unrated rule, and never a boundary beside it — a second one lets the "
						+ "module compose a withholding answer for a finding its record states as a caution");
	}
}
