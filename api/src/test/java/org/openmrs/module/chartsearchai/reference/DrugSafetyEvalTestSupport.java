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

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.provider.Arguments;

/**
 * The fixtures {@link DrugSafetyEvalTest} shares with {@code DrugSafetyEvalChartTest}, chartsearchai's reading cases of
 * its tests, each declared once (ADR Decision 844).
 */
public abstract class DrugSafetyEvalTestSupport {

	protected static final String DATASET = "evals/drug-reference/drug-safety-eval.json";

	protected static Dataset dataset;

	protected static Dataset dataset() {
		if (dataset == null) {
			try (InputStream in = DrugSafetyEvalTestSupport.class.getClassLoader().getResourceAsStream(DATASET)) {
				if (in == null) {
					throw new IllegalStateException("Eval dataset not found: " + DATASET);
				}
				dataset = new ObjectMapper().readValue(in, Dataset.class);
			}
			catch (IOException e) {
				throw new RuntimeException(e);
			}
		}
		return dataset;
	}

	protected static Stream<Arguments> cases() {
		List<Arguments> args = new ArrayList<Arguments>();
		for (EvalCase c : dataset().cases) {
			args.add(Arguments.of(c.id, c));
		}
		return args.stream();
	}

	protected static Set<String> toSet(List<String> values) {
		return values == null ? Collections.<String> emptySet() : new HashSet<String>(values);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public static class Dataset {

		public List<EvalCase> cases;
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public static class EvalCase {

		public String id;

		public String question;

		/** The question proposes the drugs it names (ADR Decision 845). */
		public boolean proposes;

		public String answer;

		public Integer ageYears;

		public Double weightKg;

		public List<String> activeDrugs;

		public List<String> activeDrugAtcCodes;

		public List<String> allergies;

		public List<String> conditions;

		public List<String> expectWarningTypes;
	}
}
