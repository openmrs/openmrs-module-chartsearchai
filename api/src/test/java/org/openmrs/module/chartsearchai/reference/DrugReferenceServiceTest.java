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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Exercises the real {@link DrugReferenceService} against the real bundled
 * {@code /chartsearchai/drug-reference.json} — the CURATED dataset, whose four entries every
 * assertion here names ({@code ibuprofen}, {@code amoxil}, {@code M01AE01}, its age bands). It runs
 * the production load path: the real classpath fallback, the real parser, the real load-time validity
 * pass.
 *
 * <p>The adapter is pinned rather than left to the default, through
 * {@link DrugReferenceTestSupport#curatedService()}, because the default MOVED — since ADR Decision 36
 * it selects the DDInter knowledge base, where {@code ibuprofen}'s entry id is its RxCUI {@code 5640}
 * and no entry carries an age band. Every case here is a statement about the curated file's own shape,
 * so it names that file; what the shipped default is, is
 * {@link ShippedDrugReferenceDefaultTest}'s subject.
 */
public class DrugReferenceServiceTest {

	private DrugReferenceService service() {
		return DrugReferenceTestSupport.curatedService();
	}

	@Test
	public void loadsBundledDataset() {
		List<DrugReference> all = service().getAll();
		assertFalse(all.isEmpty(), "bundled dataset should load via classpath fallback");
		assertTrue(all.stream().anyMatch(r -> "ibuprofen".equals(r.getId())),
				"dataset should contain the ibuprofen entry");
	}

	@Test
	public void findByQueryMatchesPrimaryName() {
		List<DrugReference> hits = service().findByQuery("what is the safe dose of ibuprofen for this child?");
		assertEquals(1, hits.size());
		assertEquals("ibuprofen", hits.get(0).getId());
	}

	@Test
	public void findByQueryMatchesAlias() {
		List<DrugReference> hits = service().findByQuery("is amoxil appropriate here?");
		assertTrue(hits.stream().anyMatch(r -> "amoxicillin".equals(r.getId())),
				"alias 'amoxil' should resolve to amoxicillin");
	}

	@Test
	public void findByQueryNoSpuriousSubstringMatch() {
		// "amox" is a substring of "amoxicillin" but not a whole-word alias, and the
		// prose below names no drug — must not match.
		assertTrue(service().findByQuery("how is the patient doing today?").isEmpty());
	}

	@Test
	public void findByActiveOrdersMatchesAtc() {
		Set<String> atc = new LinkedHashSet<String>();
		atc.add("M01AE01");
		PatientClinicalContext ctx = new PatientClinicalContext(40, Collections.<String> emptySet(),
				atc, Collections.<String> emptySet(), Collections.<String> emptySet());
		List<DrugReference> hits = service().findByActiveOrders(ctx);
		assertTrue(hits.stream().anyMatch(r -> "ibuprofen".equals(r.getId())),
				"ATC M01AE01 should resolve to ibuprofen");
	}

	@Test
	public void findByActiveOrdersNormalizesCaseAndWhitespaceOfOrderCodes() {
		// Active-order ATC codes come from operator-entered concept mappings, so they arrive in
		// arbitrary case/padding. Both sides of the comparison must normalize by the one shared
		// rule (DrugReference.normalizeAtcTokens) — this pins the order side against drift.
		Set<String> atc = new LinkedHashSet<String>();
		atc.add("  m01ae01 ");
		PatientClinicalContext ctx = new PatientClinicalContext(40, Collections.<String> emptySet(),
				atc, Collections.<String> emptySet(), Collections.<String> emptySet());
		List<DrugReference> hits = service().findByActiveOrders(ctx);
		assertTrue(hits.stream().anyMatch(r -> "ibuprofen".equals(r.getId())),
				"a lower-cased, whitespace-padded order code must still resolve to ibuprofen");
	}

	/**
	 * The ATC-only primitive resolves nothing for an order that carries no ATC code, though the union resolves it by
	 * its name: the premise {@code OrderDrivenInjectionResolutionTest}'s cases rest on, over their own order (ADR
	 * Decision 846). An order the union resolves is what makes this fail if the primitive gained a name leg; a
	 * context with no order would stay green.
	 */
	@Test
	public void findByActiveOrdersResolvesNothingForAnOrderKnownByNameAlone() {
		DrugReferenceService service = DrugReferenceTestSupport.ddinterServiceWithGroups();
		PatientClinicalContext context = OrderDrivenInjectionResolutionTestSupport
				.byName(OrderDrivenInjectionResolutionTestSupport.ASPIRIN_ORDER);
		assertTrue(context.getActiveDrugAtcCodes().isEmpty(), "precondition: the order carries no ATC code");
		assertFalse(service.findForActiveOrders(context).isEmpty(), "precondition: the union resolves it, by its name");
		assertTrue(service.findByActiveOrders(context).isEmpty(),
				"so the ATC-only primitive resolves nothing for it");
	}

	@Test
	public void lookupByTokenResolvesAlias() {
		DrugReference ref = service().lookupByToken("advil");
		assertNotNull(ref);
		assertEquals("ibuprofen", ref.getId());
	}

	@Test
	public void lookupByTokenUnknownReturnsNull() {
		assertNull(service().lookupByToken("notadrug"));
	}

	@Test
	public void ageBandSelectionIsAgeGated() {
		DrugReference ibuprofen = service().lookupByToken("ibuprofen");
		assertNotNull(ibuprofen);
		// A 5-year-old falls in the 2-11 band; a published adult-band exists too.
		assertNotNull(ibuprofen.bandForAge(5));
		assertEquals(1200, (long) ibuprofen.bandForAge(5).getMaxDailyDoseMg());
		// Age unknown -> no band (so dosing is never surfaced without an age).
		assertNull(ibuprofen.bandForAge(null));
	}

	@Test
	public void delegatesToTheConfiguredSource() {
		// The service loads from its DrugReferenceSource (the format GP selects which one).
		// Inject a source via the seam and confirm getAll() returns exactly its entries.
		DrugReference entry = new DrugReference();
		entry.setId("test-drug");
		entry.setName("Test Drug");
		entry.setAliases(Collections.singletonList("test drug"));
		DrugReferenceService svc = new DrugReferenceService();
		svc.setSource(() -> Collections.singletonList(entry));
		assertEquals(1, svc.getAll().size());
		assertEquals("test-drug", svc.getAll().get(0).getId());
	}
}
