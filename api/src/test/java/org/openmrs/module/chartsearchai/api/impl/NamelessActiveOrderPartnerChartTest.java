/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetyValidator;
import org.openmrs.module.chartsearchai.reference.NamelessActiveOrderPartnerTestSupport;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContextBuilder;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;

/**
 * chartsearchai's case of the defect {@code NamelessActiveOrderPartnerTest} describes: the code-only display of
 * an active drug order the module cannot NAME reaching the chart as a citable record.
 *
 * <p>Context-sensitive on purpose, and driven through the real
 * {@link PatientClinicalContextBuilder#build(Patient)}: the defect is in what
 * the builder puts into the context, so a hand-built {@code ActiveDrugOrder} would bypass the entire
 * change. Patient 7's single active drug order (order 111, drug "ASPIRIN", concept 88) is the
 * arrangement, made nameless the only way the platform allows.
 *
 * <p>Its reading cases each run a test of {@code NamelessActiveOrderPartnerTest} as that test runs, and assert what the
 * reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class NamelessActiveOrderPartnerChartTest extends NamelessActiveOrderPartnerTestSupport {

	/**
	 * What the MODEL is handed for such an order, which is the half {@code validate} never executes.
	 *
	 * <p>The code-only display is not only a chip label: {@code DrugReferenceInjector.renderActiveOrder}
	 * puts it into the chart as a citable record, so this pins the exact string a clinician and the
	 * model both read. Before issue #290 such an order DID reach the chips — one per code, which is the
	 * defect this class exists for — but never this record, because it was absent
	 * from the list the reconciliation walks. So the model could deny a medication the chart held, which
	 * is the #118 divergence the reconciliation exists to repair.
	 *
	 * <p><b>The exposure this once recorded rather than fixed, and what closed it.</b>
	 * {@code RESOURCE_TYPE_ACTIVE_DRUG_ORDER} groups as {@code REFERENCE_GROUP_CHART}, so unlike
	 * {@code drug_reference} and {@code safety_finding} its grounding verdict IS published on the wire.
	 * A record naming no drug cannot entail a medication claim, so a citation of THIS record was graded
	 * and published {@code grounded=false} — reaching a client as "Unsupported". #290 accepted that
	 * because the alternative was the order being invisible, and #294 carried it forward, measured it
	 * and then closed it.
	 *
	 * <p>The measurement confirmed the exposure: a codes-only record's citation published
	 * {@code grounded=false} on a real query — asked whether the patient has an active order whose drug
	 * the chart does not name, the model says so, cites the record, and the judge refuses it, on a
	 * sentence the record supports. Gated on entailment there: Tier-1 cosine accepted the same
	 * citation at both the shipped and the advised floor. ADR Decision 38's owed-measurement section
	 * carries the arrangement and the regime split.
	 *
	 * <p><b>The remedy is not in this class's reach and does not change what it pins.</b> The record's
	 * text is unchanged — this case's assertion stands byte for byte — and the injector now also stamps
	 * the mapping with whether that text names a drug, which the grounding pass reads to publish NO
	 * verdict for such a citation in either mode. So the display is still what a clinician and the
	 * model read; what moved is what a client is told about a citation of it.
	 * {@code CodesOnlyActiveOrderGroundingContextTest} is the composed-path half and
	 * {@code CitationGroundingVerifierTest}'s codes-only cases are the tier-by-tier one.
	 */
	@Test
	public void theCodeOnlyDisplayIsWhatReachesTheChartAsACitableRecord() {
		mapOrderedConceptToAtc(NAPROXEN_ATC, KETOPROFEN_ATC);
		makeTheOrderNameless();

		PatientClinicalContext context = PatientClinicalContextBuilder.build(patient);
		PatientChart result = DrugReferenceChartTestSupport.injector(DrugReferenceTestSupport.curatedService())
				.injectRecords(DrugReferenceChartTestSupport.oneRecordChart(), context,
					"what are her active medications?");

		List<RecordMapping> orders = DrugReferenceChartTestSupport.injectedActiveOrders(result);
		assertEquals(1, orders.size(),
				"the unrepresented order must be injected as exactly one record: " + result.getText());
		assertEquals("Active drug order: [ATC M01AE02, M01AE04].", orders.get(0).getText());
		assertEquals("e1f95924-697a-11e3-bd76-0800271c1b75", orders.get(0).getResourceUuid(),
				"and it must carry the real Order uuid — with no names, uuid is the ONLY way the"
						+ " reconciliation can substantiate this order");
	}

	/**
	 * The reading case of
	 * {@code NamelessActiveOrderPartnerTest.aPartlyCoveredNamelessOrderKeepsTheDatasetNameAndStillRaisesOneChip}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartlyCoveredNamelessOrderKeepsTheDatasetNameAndStillRaisesOneChip() {
		DrugSafetyValidator withGroups = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
		mapOrderedConceptToAtc(ASPIRIN_ATC, UNCOVERED_NSAID_ATC);
		makeTheOrderNameless();

		PatientClinicalContext context = PatientClinicalContextBuilder.build(patient);
		withGroups.validate("", KeptRequests.keep(reading(QUESTION)), context);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code NamelessActiveOrderPartnerTest.aRealDisplayWithNoMatchTokensStillOutranksTheDatasetName}
	 * (ADR Decision 844).
	 */
	@Test
	public void aRealDisplayWithNoMatchTokensStillOutranksTheDatasetName() {
		DrugSafetyValidator withGroups = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
		PatientClinicalContext.ActiveDrugOrder noTokens = new PatientClinicalContext.ActiveDrugOrder(
				"order-uuid-no-tokens", "Aspirin 81mg", java.util.Collections.<String> emptySet(),
				DrugReferenceTestSupport.set(ASPIRIN_ATC, UNCOVERED_NSAID_ATC));

		withGroups.validate("", KeptRequests.keep(reading(QUESTION)),
				DrugReferenceTestSupport.ctx(60, null, null,
						DrugReferenceTestSupport.set(ASPIRIN_ATC, UNCOVERED_NSAID_ATC), null, null,
						java.util.Arrays.asList(noTokens)));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of
	 * {@code NamelessActiveOrderPartnerTest.aCodeOnlyOrderDoesNotTakeTheNamingOfAPartnerFromANamedOne}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCodeOnlyOrderDoesNotTakeTheNamingOfAPartnerFromANamedOne() {
		DrugSafetyValidator withGroups = DrugReferenceTestSupport
				.validator(DrugReferenceTestSupport.ddinterServiceWithGroups());
		PatientClinicalContext.ActiveDrugOrder nameless = DrugReferenceTestSupport
				.codesOnlyOrderDisplayedAs("order-nameless", "[ATC N02BA99]",
					DrugReferenceTestSupport.set(UNCOVERED_NSAID_ATC));
		PatientClinicalContext.ActiveDrugOrder named = DrugReferenceTestSupport.activeOrder(
			"order-named", "Aspirin 81mg", DrugReferenceTestSupport.set("aspirin 81mg"),
			DrugReferenceTestSupport.set(ASPIRIN_ATC, UNCOVERED_NSAID_ATC));

		withGroups.validate("", KeptRequests.keep(reading(QUESTION)),
				DrugReferenceTestSupport.ctx(60, null,
						DrugReferenceTestSupport.set("Aspirin 81mg"),
						DrugReferenceTestSupport.set(ASPIRIN_ATC, UNCOVERED_NSAID_ATC), null, null,
						java.util.Arrays.asList(nameless, named)));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}
}
