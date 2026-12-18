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

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.openmrs.api.context.Context;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * The fixtures {@link PairChipExtentContextTest} shares with {@code PairChipExtentContextChartTest}, chartsearchai's
 * reading cases of its tests, each declared once (ADR Decision 844).
 */
public abstract class PairChipExtentContextTestSupport extends BaseModuleContextSensitiveTest {

	/** The 16-drug polypharmacy question — the shared constant, not a copy of it, so the 72 this
	 *  class states and the 72 {@code PairChipCapContextTest} shows are one measurement. */
	protected static final String POLYPHARMACY_QUESTION = DrugReferenceTestSupport.POLYPHARMACY_QUESTION;

	protected static final String SCREENING_QUESTION = DrugReferenceTestSupport.SCREENING_QUESTION;

	/** The curated slice whose interaction rows name a partner the file carries no ENTRY for, so a
	 *  pair keys on {@code DrugSafetyValidator.partnerLabel} rather than on a {@code DrugReference} —
	 *  the issue #155/#290 key space, and the one in which a cede recorded along partner-nullness
	 *  would be invisible. Shared with {@code InteractionPartnerGroupingTest} and
	 *  {@code InjectedInteractionNoteCollapseTest}, which state other properties of the same rows. */
	protected static final String PARTNER_WITHOUT_AN_ENTRY =
			"chartsearchai-test/drug-reference-partner-label-variants.json";

	protected DrugSafetyValidator validator;

	/** The same service object the validator resolves through, so a case asserting what a question
	 *  RESOLVES and a case asserting what the pass then STATES cannot be reading two datasets. */
	protected DrugReferenceService service;

	@BeforeEach
	public void setUp() {
		service = DrugReferenceTestSupport.ddinterService();
		validator = DrugReferenceTestSupport.validator(service);
	}

	protected void configureCap(String value) {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_SAFETY_MAX_PAIR_CHIPS, value);
	}

	/** One pass, holding both what the pass reported and what it said about how much it withheld. */
	public static final class Pass {

		public final List<SafetyWarning> chips;

		public final PairChipExtent extent;

		public Pass(List<SafetyWarning> chips, PairChipExtent extent) {
			this.chips = chips;
			this.extent = extent;
		}
	}

	/** Issue #336's own third row in miniature: a chart carrying the ibuprofen the question also
	 *  names, plus one further order the excerpt relates BOTH question drugs to, so the pairs the
	 *  chart arm reports OUTNUMBER the pairs the question-pair arm has to say anything about. That
	 *  inequality is the whole point and the question-pair cede cases that read it need it: where the two counts
	 *  coincide, no assertion can tell the arm DECLINING to speak from the arm counting a ceded pair
	 *  into its own numbers — the cross-arm sum ADR Decision 65 refuses — and, on the partial
	 *  case, none can tell the arm KEEPING the field from the arm yielding it. Measured: on a chart holding
	 *  the ibuprofen alone the partial case reads {@code found: 1} either way. Each order carries its
	 *  name AND its code because that is what {@code PatientClinicalContextBuilder} builds for a
	 *  mapped concept; no case that reads it separates the two legs of {@code hasActiveDrug}, so read this as
	 *  the arrangement's shape rather than as a claim that either leg alone would cede. */
	protected static PatientClinicalContext chartOwningTheQuestionsOnlyPair() {
		return DrugReferenceTestSupport.ctx(60, null,
				DrugReferenceTestSupport.set("Ibuprofen 400mg", "Aspirin 81mg"),
				DrugReferenceTestSupport.set("M01AE01", "N02BA01"), null, null);
	}

	/** One active order, related to nothing its cases' questions name above the floor. Called by the
	 *  SCREENING case that relates no pair and by the drug-in-play cases, so "the two
	 *  arms are measured on one patient" is a fact about this method rather than about two copies of
	 *  a chart that can be edited apart. */
	protected static PatientClinicalContext oneSimvastatinOrder() {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set("Simvastatin"),
				DrugReferenceTestSupport.set("C10AA01"), null, null);
	}

	/** A question about dexamethasone and voxelotor over {@link DrugReferenceTestSupport#DDI_ROUTE_VARIANTS},
	 *  whose four dexamethasone rows share one {@code drugbank_id} and so are one substance — which is
	 *  what puts all four in play from the one question word and makes one clinical pair arrive as four
	 *  entry pairs. */
	protected static final String ROUTE_VARIANT_QUESTION = "Does dexamethasone interact with voxelotor?";
}
