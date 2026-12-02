/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety;

import org.openmrs.module.BaseModuleActivator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The drug-safety module's lifecycle. Its knowledge base loads lazily on the first read of it, as it did inside
 * chartsearchai (issue #149), so starting the module loads nothing.
 */
public class DrugSafetyActivator extends BaseModuleActivator {

	private static final Logger log = LoggerFactory.getLogger(DrugSafetyActivator.class);

	@Override
	public void started() {
		log.info("Drug Safety module started");
	}

	@Override
	public void stopped() {
		log.info("Drug Safety module stopped");
	}
}
