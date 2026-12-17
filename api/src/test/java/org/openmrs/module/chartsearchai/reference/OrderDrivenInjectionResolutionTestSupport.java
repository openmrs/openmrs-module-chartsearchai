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

/**
 * The order {@code OrderDrivenInjectionResolutionTest} arranges and how it puts it on a chart, shared with
 * {@link DrugReferenceServiceTest}, which pins over the same order the premise that test's cases rest on (ADR
 * Decision 846).
 */
public abstract class OrderDrivenInjectionResolutionTestSupport {

	/** The patient's own order, recorded the way a chart records one: a display name with a strength
	 *  appended. The DDInter excerpt's entry is NAMED {@code Acetylsalicylic acid}, which is why
	 *  this order name resolves it at all, while every rule that names it — on the OTHER entries, since
	 *  the parser tokenizes a rule with its partner's {@code rxnorm_name} — carries the token
	 *  {@code aspirin} (issue #136), which is why a chip about it can name a partner the order name does
	 *  not spell. */
	protected static final String ASPIRIN_ORDER = "Acetylsalicylic acid 81mg";

	/** An order known only by its display NAME — the majority shape on the 3.7.1 demo dictionary, where
	 *  the concept carries no {@code WHOATC} map and {@link PatientClinicalContextBuilder} therefore
	 *  contributes no ATC code for it. */
	protected static PatientClinicalContext byName(String orderName) {
		return DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(orderName), null,
				null, null);
	}
}
