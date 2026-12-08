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

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * The request {@link SafetyCheckRequest#NOTHING_ASKED} makes (ADR Decision 837): every answer is what a request
 * gives when it names nothing, covers nothing and asks nothing, each within the contract
 * {@link SafetyCheckRequest} states for it. It holds no state, so one instance serves every pass.
 */
final class NothingAskedRequest implements SafetyCheckRequest {

	static final NothingAskedRequest INSTANCE = new NothingAskedRequest();

	private NothingAskedRequest() {
	}

	@Override
	public Set<DrugReference> namedDrugs() {
		return Collections.emptySet();
	}

	@Override
	public List<DrugReference> companionsOfTheNamedDrug() {
		return Collections.emptyList();
	}

	@Override
	public boolean proposesTheNamedDrugs() {
		return false;
	}

	@Override
	public List<DrugReference> namedDrugsListedAsHers() {
		return Collections.emptyList();
	}

	@Override
	public Set<Object> combinationProductAskedOf() {
		return null;
	}

	@Override
	public boolean asksWhetherAllergicToOneThing() {
		return false;
	}

	@Override
	public String subjectText() {
		return null;
	}

	@Override
	public boolean coversHerActiveOrders() {
		return false;
	}

	@Override
	public boolean coversHerAllergyRecords() {
		return false;
	}

	@Override
	public boolean coversHerConditionRecords() {
		return false;
	}

	@Override
	public boolean screensHerOrdersAgainstEachOther() {
		return false;
	}

	@Override
	public boolean asksOfAGroupOfHers() {
		return false;
	}

	@Override
	public boolean asksOnlyAboutHerInteractions() {
		return false;
	}

	@Override
	public boolean asksWhetherToGiveTheNamedDrugsTogether() {
		return false;
	}
}
