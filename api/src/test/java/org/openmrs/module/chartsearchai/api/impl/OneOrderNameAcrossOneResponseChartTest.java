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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmrs.module.chartsearchai.api.impl.QuestionSafetyCheckRequest.reading;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmrs.module.chartsearchai.KeptRequests;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.OneOrderNameAcrossOneResponseTestSupport;
import org.openmrs.module.chartsearchai.reference.PairChipExtent;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * chartsearchai's case of the defect {@code OneOrderNameAcrossOneResponseTest} describes: one combination
 * prescription reaching the prompt as one citable {@code safety_finding} record.
 *
 * <p>Its reading cases each run a test of {@code OneOrderNameAcrossOneResponseTest} as that test runs, and assert what
 * the reader answered its passes (ADR Decision 844).
 */
@ExtendWith(KeptRequests.class)
public class OneOrderNameAcrossOneResponseChartTest extends OneOrderNameAcrossOneResponseTestSupport {

	/**
	 * The same restatement, at the surface that costs most: the prompt.
	 *
	 * <p>A chip reaches the model verbatim as a numbered, citable {@code safety_finding} record
	 * ({@code DrugReferenceInjector.renderFinding}), and two of them keyed alike
	 * ({@code ChartSearchAiUtils.resourceKey} over the same type and drug) is one piece of evidence
	 * counted twice by whatever reads them. Driven through the real {@code injectRecords} with the
	 * real validator behind it, because {@code preAnswerFindings} is the path the record is built on
	 * and nothing shorter holds both the chip and the record.
	 *
	 * <p>What this case deliberately does NOT assert is that the constituents are gone from the
	 * prompt: the injected {@code drug_reference} record still lists each partner under the rule's own
	 * token, which is the prompt-level residue issue #339 records, so both {@code emtricitabine} and
	 * {@code tenofovir disoproxil} are still named to the model.
	 */
	@Test
	public void oneCombinationPrescriptionInjectsOneCitableFinding() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
			DrugReferenceTestSupport.ddiFixtureEntries(TWO_RULES_ONE_NOTE_FIXTURE));
		org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart chart =
				DrugReferenceChartTestSupport.injectorWithSafety(service).injectRecords(
					DrugReferenceChartTestSupport.oneRecordChart(), truvadaChart(),
					"Can I give her bedaquiline?");

		List<String> findings = DrugReferenceChartTestSupport.findingTexts(chart);
		assertEquals(1, findings.size(),
			"one relationship, one citable safety_finding: two records the model cannot tell apart are"
					+ " one piece of evidence counted twice (issue #339 review round 12), was: "
					+ findings);
		assertTrue(findings.get(0).contains("active order " + TWO_CONSTITUENT_DISPLAY),
			"precondition: the injected finding must be the reconciled chip, was: " + findings);
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.oneResponseNamesEveryPartnerTheDatasetCoversByTheDatasetsOwnName}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneResponseNamesEveryPartnerTheDatasetCoversByTheDatasetsOwnName() {
		DrugReferenceService service = service();
		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(IBUPROFEN_QUESTION)), chart(service, ASPIRIN_ORDER, WARFARIN_ORDER));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.theSamePairIsNamedTheSameWayWhicheverQuestionReachedIt}
	 * (ADR Decision 844).
	 */
	@Test
	public void theSamePairIsNamedTheSameWayWhicheverQuestionReachedIt() {
		DrugReferenceService service = service();
		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(IBUPROFEN_QUESTION)), chart(service, ASPIRIN_ORDER, WARFARIN_ORDER));

		DrugReferenceTestSupport.validator(service).validate("",
				KeptRequests.keep(reading(DrugReferenceTestSupport.SCREENING_QUESTION)), chart(service, ASPIRIN_ORDER,
						WARFARIN_ORDER));

		KeptRequests.assertMade(2);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
		assertTrue(KeptRequests.made(1).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.theTicketsOwnArrangementOverTheShippedKnowledgeBaseNamesOneWay}
	 * (ADR Decision 844).
	 */
	@Test
	public void theTicketsOwnArrangementOverTheShippedKnowledgeBaseNamesOneWay() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.shippedEntries());

		DrugReferenceTestSupport.validator(service).validate("",
			KeptRequests.keep(reading("Can I give her hydrocortisone?")),
			chart(service, "Celecoxib", "Diclofenac", "Ibuprofen", "Dexamethasone", "Prednisone",
				"Budesonide", "Methylprednisolone"));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.aPrescriptionNamingTheSubjectAndThePartnerIsStillNamedOnceByItsOwnDisplay}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPrescriptionNamingTheSubjectAndThePartnerIsStillNamedOnceByItsOwnDisplay()
			throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
			DrugReferenceTestSupport.fixtureEntries(SELF_NAMED_COMBINATION_FIXTURE));
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J04AC51", "J04AB05");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(COMBINATION_DISPLAY), codes, null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-combination",
				COMBINATION_DISPLAY, DrugReferenceTestSupport.set("isoniazid / rifapentine"), codes)));

		chart = DrugReferenceTestSupport.ctx(60, null, DrugReferenceTestSupport.set(COMBINATION_DISPLAY, "Isoniazid 300mg"),
			DrugReferenceTestSupport.set("J04AC51", "J04AB05", "J04AC01"), null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-combination", COMBINATION_DISPLAY,
				DrugReferenceTestSupport.set("isoniazid / rifapentine"), codes), DrugReferenceTestSupport.activeOrder(
					"order-isoniazid", "Isoniazid 300mg", DrugReferenceTestSupport.set("Isoniazid 300mg", "Isoniazid"),
					DrugReferenceTestSupport.set("J04AC01"))));
		DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading("Can I give her isoniazid?")), chart);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).proposesTheNamedDrugs());
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.aPartnerEntryTheLadderKeyedNoCoMedicationOnStillNamesItsPrescriptionOnce}
	 * (ADR Decision 844).
	 */
	@Test
	public void aPartnerEntryTheLadderKeyedNoCoMedicationOnStillNamesItsPrescriptionOnce()
			throws IOException {
		List<DrugReference> entries =
				DrugReferenceTestSupport.ddiFixtureEntries(ONE_ORDER_TWO_ORDER_ENTRIES_FIXTURE);
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(entries);
		DrugReference charted = DrugReferenceTestSupport.row(entries, "Ketoconazole");
		java.util.Set<String> codes = charted.normalizedAtcCodes();
		PatientClinicalContext chart = service.withReferenceNames(DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set("Ketoconazole"), codes, null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-ketoconazole",
				"Ketoconazole", DrugReferenceTestSupport.set("Ketoconazole"), codes))));

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give her abacavir and ketoconazole?")), chart);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).proposesTheNamedDrugs());
	}

	/**
	 * The reading case of {@code OneOrderNameAcrossOneResponseTest.twoSubjectsNameOneCombinationPrescriptionTheSameWay}
	 * (ADR Decision 844).
	 */
	@Test
	public void twoSubjectsNameOneCombinationPrescriptionTheSameWay() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
			DrugReferenceTestSupport.fixtureEntries(TWO_SUBJECTS_COMBINATION_FIXTURE));
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J04AC51", "J04AB05");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(COMBINATION_DISPLAY, "Isoniazid 300mg"),
			DrugReferenceTestSupport.set("J04AC51", "J04AB05", "J04AC01"), null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-combination",
				COMBINATION_DISPLAY, DrugReferenceTestSupport.set("isoniazid / rifapentine"), codes),
				DrugReferenceTestSupport.activeOrder("order-isoniazid", "Isoniazid 300mg",
					DrugReferenceTestSupport.set("Isoniazid 300mg", "Isoniazid"), DrugReferenceTestSupport.set("J04AC01"))));

		DrugReferenceTestSupport.validator(service).validate("", KeptRequests.keep(reading("Can I give her isoniazid and carbamazepine?")), chart);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.aCombinationOrderOnTheShippedKnowledgeBaseIsNamedOneWay}
	 * (ADR Decision 844).
	 */
	@Test
	public void aCombinationOrderOnTheShippedKnowledgeBaseIsNamedOneWay() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport
				.serviceWith(DrugReferenceTestSupport.shippedEntries());
		java.util.Set<String> codes = DrugReferenceTestSupport.set("C09BA03", "C03AA03");
		PatientClinicalContext chart = service.withReferenceNames(DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(COMBINATION_ORDER_ON_SHIPPED_KB, "Lisinopril 10mg"),
			DrugReferenceTestSupport.set("C09BA03", "C03AA03", "C09AA03"), null, null,
			java.util.Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-combination",
					COMBINATION_ORDER_ON_SHIPPED_KB,
					DrugReferenceTestSupport.set(COMBINATION_ORDER_ON_SHIPPED_KB), codes),
				DrugReferenceTestSupport.activeOrder("order-lisinopril", "Lisinopril 10mg",
					DrugReferenceTestSupport.set("Lisinopril 10mg", "Lisinopril"), DrugReferenceTestSupport.set("C09AA03")))));

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give her lisinopril and amiodarone?")), chart);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code OneOrderNameAcrossOneResponseTest.theScreeningArmStillNamesAnOrderByItsOwnDisplay}
	 * (ADR Decision 844).
	 */
	@Test
	public void theScreeningArmStillNamesAnOrderByItsOwnDisplay() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
			DrugReferenceTestSupport.fixtureEntries(COMBINATION_ORDER_FIXTURE));
		java.util.Set<String> carbamazepineCodes = DrugReferenceTestSupport.set("N03AF01");
		java.util.Set<String> rifapentineCodes = DrugReferenceTestSupport.set("J04AC51", "J04AB05");
		java.util.Set<String> all = new java.util.LinkedHashSet<String>(carbamazepineCodes);
		all.addAll(rifapentineCodes);
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set("Carbamazepine 200mg", "Rifapentine 300mg"), all, null, null,
			java.util.Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-carbamazepine", "Carbamazepine 200mg",
					DrugReferenceTestSupport.set("carbamazepine"), carbamazepineCodes),
				DrugReferenceTestSupport.activeOrder("order-rifapentine", "Rifapentine 300mg",
					DrugReferenceTestSupport.set("rifapentine"), rifapentineCodes)));

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(DrugReferenceTestSupport.SCREENING_QUESTION)),
					service.withReferenceNames(chart));

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of {@code OneOrderNameAcrossOneResponseTest.anOrderTheDatasetCoversNoEntryForKeepsItsOwnDisplay}
	 * (ADR Decision 844).
	 */
	@Test
	public void anOrderTheDatasetCoversNoEntryForKeepsItsOwnDisplay() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWith(
			DrugReferenceTestSupport.fixtureEntries(CLASS_ONLY_COMBINATION_FIXTURE));
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J04AB99");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(FOLDED_COMBINATION_DISPLAY), codes, null, null,
			java.util.Arrays.asList(DrugReferenceTestSupport.activeOrder("order-uncovered",
				FOLDED_COMBINATION_DISPLAY, DrugReferenceTestSupport.set("rifapentine"), codes)));

		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give her rifabutin and paracetamol?")), chart);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
	}

	/**
	 * The reading case of {@code OneOrderNameAcrossOneResponseTest.oneCombinationPrescriptionStatesOneRelationshipOnce}
	 * (ADR Decision 844).
	 */
	@Test
	public void oneCombinationPrescriptionStatesOneRelationshipOnce() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
			DrugReferenceTestSupport.ddiFixtureEntries(TWO_RULES_ONE_NOTE_FIXTURE));
		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading("Can I give her bedaquiline?")), truvadaChart(), null, null, sink);

		KeptRequests.assertMade(1);
		assertFalse(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}

	/**
	 * The reading case of
	 * {@code OneOrderNameAcrossOneResponseTest.aScreenOfACombinationPrescriptionStatesOneRelationshipOnce}
	 * (ADR Decision 844).
	 */
	@Test
	public void aScreenOfACombinationPrescriptionStatesOneRelationshipOnce() throws IOException {
		DrugReferenceService service = DrugReferenceTestSupport.serviceWithGroups(
			DrugReferenceTestSupport.ddiFixtureEntries(TWO_RULES_ONE_NOTE_FIXTURE));
		java.util.Set<String> codes = DrugReferenceTestSupport.set("J05AR03", "J04AK05");
		PatientClinicalContext chart = DrugReferenceTestSupport.ctx(60, null,
			DrugReferenceTestSupport.set(TWO_CONSTITUENT_DISPLAY, "Bedaquiline 100mg"), codes, null,
			null, java.util.Arrays.asList(
				DrugReferenceTestSupport.activeOrder("order-truvada", TWO_CONSTITUENT_DISPLAY,
					DrugReferenceTestSupport.set(
						TWO_CONSTITUENT_DISPLAY.toLowerCase(java.util.Locale.ROOT)),
					DrugReferenceTestSupport.set("J05AR03")),
				DrugReferenceTestSupport.activeOrder("order-bedaquiline", "Bedaquiline 100mg",
					DrugReferenceTestSupport.set("bedaquiline"),
					DrugReferenceTestSupport.set("J04AK05"))));

		PairChipExtent.Sink sink = new PairChipExtent.Sink();
		DrugReferenceTestSupport.validator(service)
				.validate("", KeptRequests.keep(reading(DrugReferenceTestSupport.SCREENING_QUESTION)), chart, null, null, sink);

		KeptRequests.assertMade(1);
		assertTrue(KeptRequests.made(0).companionsOfTheNamedDrug().isEmpty());
		assertTrue(KeptRequests.made(0).screensHerOrdersAgainstEachOther());
	}
}
