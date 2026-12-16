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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The patient's active orders are resolved ONCE per injection pass, not once by the injector and
 * again by the {@code validate} it calls (issue #255).
 *
 * <p>{@code DrugReferenceInjector.injectRecords} resolves
 * {@code DrugReferenceService.findForActiveOrders} for its own promotion predicate, for
 * {@code matchingEntries}' candidate set (issue #151) and for the reference names it attaches — and
 * then calls {@code preAnswerFindings}, whose {@code validate} resolved the very same list again.
 * A second derivation of a value the pass already holds, which is the shape
 * {@code CLAUDE.md} prescribes removing rather than caching: "wherever a caller already holds the
 * resolved list, pass it down rather than resolving again".
 */
public class ActiveOrderResolutionPerPassTest extends ActiveOrderResolutionPerPassTestSupport {

	/**
	 * The resolved list cannot be mutated by whoever is holding it.
	 *
	 * <p>Not defensive programming, and not a property of this list in isolation: since issue #255 the
	 * list one caller holds is the SAME object another reasons over — {@code injectRecords} hands its
	 * resolution to the {@code validate} it calls and then goes on rendering from it — so an arm that
	 * sorted or filtered it in place would change what the injector puts in the chart, after the fact.
	 *
	 * <p>Two measurements are why this case exists rather than a comment, and both were taken BEFORE
	 * the remedy. The hazard was invisible to the suite: with the list still mutable, a
	 * {@code Collections.reverse} placed after {@code validate}'s own reads — where only the injector's
	 * later rendering is damaged — left the whole api suite green. And the remedy was invisible too:
	 * with {@link DrugReferenceService#findForActiveOrders} returning a bare {@code ArrayList} again,
	 * the suite is green as well, so before this case the wrapper was a contract three comments
	 * asserted and nothing enforced, which the next change could delete for free. Neither holds now,
	 * which is the point: that reverse throws today, and removing the wrapper reddens this case.
	 *
	 * <p>Through the real service over real parsed data, and {@code Collections.reverse} is here
	 * because it is the exact mutation that measurement used.
	 */
	@Test
	public void theResolvedActiveOrdersCannotBeMutatedByAHolder() {
		DrugReferenceService service = service();
		List<DrugReference> resolved = service.findForActiveOrders(chartWithOrders());

		assertFalse(resolved.isEmpty(), "the arrangement must resolve some active orders, or an "
				+ "unmodifiable EMPTY list would satisfy this case while saying nothing");
		assertThrows(UnsupportedOperationException.class, () -> resolved.add(resolved.get(0)),
			"a caller could add to the resolved active-order list (issue #255). That list is handed "
					+ "from injectRecords to the validate it calls and is still rendered from after "
					+ "validate returns, so it must not be mutable by either of them.");
		assertThrows(UnsupportedOperationException.class, () -> Collections.reverse(resolved),
			"a caller could reorder the resolved active-order list (issue #255) — the mutation that "
					+ "was measured to change what the injector renders while leaving the whole api "
					+ "suite green.");
	}
}
