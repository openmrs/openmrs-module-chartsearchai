/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.IntSupplier;

import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.SafetyCheckRequest;

/**
 * The requests a reading case's passes made through the reader, kept in the order they were made (ADR Decision 844).
 * A reading case wraps each {@code QuestionSafetyCheckRequest.reading(question)} in {@link #keep}, makes its host's
 * passes, and then asserts what the reader answered each of them. A class of reading cases registers this with
 * {@code @ExtendWith}, which empties the list before each case.
 *
 * <p>Where only the side's tests count what a pass spends, a case wraps the reader in {@link #measure} instead, and
 * asserts over the reader's own share of that count what its host asserts over the whole pass's.
 *
 * <p>It keeps them in static lists, so the cases run one at a time, as the build runs every test: two run side by side
 * would keep each other's requests.
 */
public final class KeptRequests implements BeforeEachCallback {

	private static final List<SafetyCheckRequest> MADE = new ArrayList<SafetyCheckRequest>();

	private static final List<int[]> SHARES = new ArrayList<int[]>();

	@Override
	public void beforeEach(ExtensionContext context) {
		MADE.clear();
		SHARES.clear();
	}

	/** {@code maker}, keeping each request it makes. */
	public static SafetyCheckRequest.Maker keep(SafetyCheckRequest.Maker maker) {
		return (references, orderEntries, context) -> {
			SafetyCheckRequest request = maker.make(references, orderEntries, context);
			MADE.add(request);
			SHARES.add(null);
			return request;
		};
	}

	/**
	 * {@code maker}, keeping each request it makes, with what {@code counter} counts while the reader builds the request
	 * and while it gives each answer: the reader's share of the count, wherever the reader spends it.
	 */
	public static SafetyCheckRequest.Maker measure(SafetyCheckRequest.Maker maker, IntSupplier counter) {
		return (references, orderEntries, context) -> {
			int[] share = new int[1];
			int before = counter.getAsInt();
			SafetyCheckRequest request = maker.make(references, orderEntries, context);
			share[0] += counter.getAsInt() - before;
			SafetyCheckRequest measured = (SafetyCheckRequest) Proxy.newProxyInstance(KeptRequests.class.getClassLoader(),
				new Class<?>[] { SafetyCheckRequest.class }, (proxy, method, args) -> {
					int from = counter.getAsInt();
					try {
						return method.invoke(request, args);
					}
					catch (InvocationTargetException e) {
						throw e.getCause();
					}
					finally {
						share[0] += counter.getAsInt() - from;
					}
				});
			MADE.add(measured);
			SHARES.add(share);
			return measured;
		};
	}

	/** What the {@code index}th request's reader spent of its case's count, from 0; only for a {@link #measure}d maker. */
	public static int share(int index) {
		return SHARES.get(index)[0];
	}

	/**
	 * Asserts that the case's passes made {@code count} requests, as many as its host's made when the case was
	 * written.
	 */
	public static void assertMade(int count) {
		assertEquals(count, MADE.size(), "the requests this case's passes made through the reader");
	}

	/** The {@code index}th request the case's passes made, from 0. */
	public static SafetyCheckRequest made(int index) {
		return MADE.get(index);
	}

	/** The names of {@code entries}, in their order. */
	public static List<String> namesOf(Collection<DrugReference> entries) {
		List<String> names = new ArrayList<String>();
		for (DrugReference entry : entries) {
			names.add(entry.getName());
		}
		return names;
	}
}
