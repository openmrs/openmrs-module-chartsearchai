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

/**
 * The drug-safety module's settings: the master switch, the knowledge-base source and files, the screen's arms and its
 * severity floor, the derived tier and the weight reading. Each keeps the {@code chartsearchai.*} name it had when the
 * screen was part of chartsearchai, so an install upgrading to the two modules keeps every value it set (ADR Decision
 * 800); their defaults are pinned to this module's {@code config.xml} by {@code GlobalPropertyDefaultsTest}.
 */
public final class DrugSafetyConstants {

	private DrugSafetyConstants() {
	}

	// ---------------------------------------------------------------------
	// Drug reference + post-answer drug-safety validation (additive, opt-in).
	// See DrugReferenceService, DrugReferenceInjector, DrugSafetyValidator.
	// ---------------------------------------------------------------------

	/** Master switch for both the DrugReference resource type and the DrugSafetyValidator. Default off. */
	public static final String GP_DRUG_REFERENCE_ENABLED = "chartsearchai.drugReference.enabled";

	public static final boolean DEFAULT_DRUG_REFERENCE_ENABLED = false;

	/** Path (relative to the OpenMRS application data directory) to the drug-reference dataset.
	 *  When absent, the dataset bundled on the module classpath is used. */
	public static final String GP_DRUG_REFERENCE_DATA_FILE_PATH = "chartsearchai.drugReference.dataFilePath";

	/**
	 * The value {@code config.xml} declares as this global property's default — a path inside the
	 * application data directory that the module never creates, so an install that has configured
	 * nothing falls back to the bundled dataset. Held as a constant because that is the difference
	 * between an untouched default (fine, and silent) and an operator naming a file that was then not
	 * read (issue #156, which is loud): see {@code DrugReferenceValidity}. Pinned against
	 * {@code config.xml} by {@code GlobalPropertyDefaultsTest} — a drift here would silently make every
	 * install loud or every misconfiguration silent.
	 *
	 * <p>It is the upstream release's OWN filename, and that is what makes a knowledge-base refresh a
	 * file copy rather than a configuration change: dropping a newer {@code ddi_knowledge_base.json}
	 * from the openmrs-ddi-knowledge-base project into {@code <appdata>/chartsearchai/} is enough for it
	 * to be read in place of the bundled one, with no global property to edit and so no chance of the
	 * path and the format disagreeing. Do not rename it to match the bundled resource
	 * ({@code ddi-knowledge-base.json}): the two names are deliberately different, one naming what an
	 * operator downloads and the other what the module ships.
	 */
	public static final String DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH = "chartsearchai/ddi_knowledge_base.json";

	/** Selects the drug-reference data adapter: {@code ddinter} (the default — the bundled DDInter
	 *  knowledge base), {@code json} (the curated seed) or {@code atc} (consume a WHO ATC
	 *  classification export by pointing dataFilePath at it). See ADR Decision 24. */
	public static final String GP_DRUG_REFERENCE_SOURCE_FORMAT = "chartsearchai.drugReference.sourceFormat";

	/**
	 * Value of {@link #GP_DRUG_REFERENCE_SOURCE_FORMAT} that selects the curated source — the NAME of a
	 * format, which is a different fact from {@link #DEFAULT_DRUG_REFERENCE_SOURCE_FORMAT}'s "and it is
	 * the one in force when nobody chose". They were one constant, and the two uses only looked alike
	 * while the default happened to be {@code json}: anything naming the curated format through the
	 * default would start naming whatever the default became. <b>That has now happened</b> — the default
	 * is {@link #DRUG_REFERENCE_SOURCE_DDINTER} — so this is no longer a precaution: every remaining use
	 * of the default constant means "whatever is in force when nobody chose", and every site meaning the
	 * curated parser names it here. Its sibling formats each have their own name constant; this is the
	 * one that was missing.
	 */
	public static final String DRUG_REFERENCE_SOURCE_JSON = "json";

	/** Value of {@link #GP_DRUG_REFERENCE_SOURCE_FORMAT} that selects the ATC classification source. */
	public static final String DRUG_REFERENCE_SOURCE_ATC = "atc";

	/** Value of {@link #GP_DRUG_REFERENCE_SOURCE_FORMAT} that selects the DDInter-backed source
	 *  (structured drug-drug interactions with severity and mechanism, normalized to RxNorm and
	 *  cross-walked to CIEL). See ADR Decision 24 and the openmrs-ddi-knowledge-base data project. */
	public static final String DRUG_REFERENCE_SOURCE_DDINTER = "ddinter";

	/**
	 * The format in force when nobody chose, which since ADR Decision 36 is the DDInter knowledge base
	 * the module bundles: an install that switches {@link #GP_DRUG_REFERENCE_ENABLED} on and configures
	 * nothing else gets 2283 substances and ~295k severity-rated interaction pairs rather than the
	 * four-drug curated seed. What it does NOT get is dosing or hand-authored allergy/condition rules —
	 * DDInter publishes neither, so {@link #GP_DRUG_SAFETY_WARN_ON_DOSE_EXCESS} has nothing it can fire
	 * on under this default and an install needing dose ceilings selects
	 * {@link #DRUG_REFERENCE_SOURCE_JSON} (or points {@link #GP_DRUG_REFERENCE_DATA_FILE_PATH} at a
	 * dataset that carries them). Pinned, with the bound, by {@code ShippedDrugReferenceDefaultTest}.
	 *
	 * <p><b>An unrecognised value is not this.</b> A typo falls back to {@link #DRUG_REFERENCE_SOURCE_JSON}
	 * — see {@code DrugReferenceService.effectiveFormat}, whose fall-through has to name the parser
	 * {@code sourceFor} falls through to — so it is NOT the same thing as leaving the property unset, and
	 * an install that mistypes {@code ddinter} gets the curated parser applied to whatever
	 * {@code dataFilePath} names. That divergence is reported in both channels
	 * ({@code DrugReferenceValidity.configuredSourceFormatNotUsed}), which is the only reason it is safe
	 * to differ from the default at all.
	 */
	public static final String DEFAULT_DRUG_REFERENCE_SOURCE_FORMAT = DRUG_REFERENCE_SOURCE_DDINTER;

	/** Path (relative to the OpenMRS application data directory) to the curated cross-reactivity
	 *  groups dataset, loaded alongside ANY source format. When absent, the groups bundled on
	 *  the module classpath are used. Closes the ADR Decision 24 cross-branch boundary as data. */
	public static final String GP_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH =
			"chartsearchai.drugReference.crossReactivityGroupsFilePath";

	/** As {@link #DEFAULT_DRUG_REFERENCE_DATA_FILE_PATH}, for the groups dataset: the module never
	 *  creates this file either, so every untouched install serves the bundled groups. */
	public static final String DEFAULT_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH =
			"chartsearchai/cross-reactivity-groups.json";

	/** Flag answer doses above the reference {@code maxDailyDoseMg} for the patient's age band. */
	public static final String GP_DRUG_SAFETY_WARN_ON_DOSE_EXCESS = "chartsearchai.drugSafety.warnOnDoseExcess";

	public static final boolean DEFAULT_DRUG_SAFETY_WARN_ON_DOSE_EXCESS = true;

	/** Cross-check drugs named in the answer against the patient's active orders for interactions. */
	public static final String GP_DRUG_SAFETY_WARN_ON_INTERACTIONS = "chartsearchai.drugSafety.warnOnInteractions";

	public static final boolean DEFAULT_DRUG_SAFETY_WARN_ON_INTERACTIONS = true;

	/** Cross-check the drugs in play — those the question asks about and those the answer names on its own
	 *  authority — against the patient's allergies/conditions for contraindications, and the patient's own
	 *  active orders against those same records (issue #143), scoped to what the response is about:
	 *  either the drug or the recorded finding must be named by the question, the answer or a cited
	 *  record, with a medication-, allergy- or condition-domain question keeping the corresponding
	 *  list in scope. */
	public static final String GP_DRUG_SAFETY_WARN_ON_CONTRAINDICATIONS =
			"chartsearchai.drugSafety.warnOnContraindications";

	public static final boolean DEFAULT_DRUG_SAFETY_WARN_ON_CONTRAINDICATIONS = true;

	/** Minimum source-assigned severity ({@code unknown} &lt; {@code minor} &lt; {@code moderate} &lt;
	 *  {@code major}) a rule-based interaction must carry to raise a warning chip. Rules without a
	 *  severity (e.g. the curated seed's hand-authored rules) are always shown, as are class-based and
	 *  contraindication chips. {@code unknown} shows every rated rule; the default {@code minor}
	 *  filters exactly DDInter's Unknown-severity rows, which carry no mechanism text (14% of the
	 *  full knowledge base) and dilute the chips that matter. See issue #84. */
	public static final String GP_DRUG_SAFETY_MIN_INTERACTION_SEVERITY =
			"chartsearchai.drugSafety.minInteractionSeverity";

	public static final String DEFAULT_DRUG_SAFETY_MIN_INTERACTION_SEVERITY = "minor";

	/**
	 * Whether the knowledge base's DERIVED tier raises {@code condition-mediated} findings (issues #391
	 * Part B and #473, ADR Decision 111): {@link #DERIVED_FINDINGS_MAJOR} states a chain whose rated side
	 * is {@code Major}, {@link #DERIVED_FINDINGS_OFF} states none. Ships OFF, on evidence: the chains are
	 * a text match over drug-disease notes, and one of them links metformin to Heart Failure through a
	 * sentence naming it only as a contraindication — which puts a false causal chip on metformin beside
	 * every common ACE inhibitor and beta-blocker. Its precision over the bundled knowledge base is
	 * measured, by model adjudication rather than clinician review, in ADR Decision 111 (issue #480).
	 * {@code all} is not offered (#391 proposed it): the loader keeps no non-{@code Major}
	 * rated side. Any value other than {@code major} reads as off, the default.
	 */
	public static final String GP_DRUG_SAFETY_DERIVED_FINDINGS = "chartsearchai.drugSafety.derivedFindings";

	public static final String DERIVED_FINDINGS_OFF = "off";

	public static final String DERIVED_FINDINGS_MAJOR = "major";

	public static final String DEFAULT_DRUG_SAFETY_DERIVED_FINDINGS = DERIVED_FINDINGS_OFF;

	/** Concept UUID (a kg-valued numeric concept) used to read the patient's most recent weight for
	 *  the weight-aware per-dose overdose check. The value {@link #DRUG_SAFETY_WEIGHT_CONCEPT_DISABLED}
	 *  disables the weight-aware arm; blank/absent falls back to the default like every other GP
	 *  (OpenMRS normalizes a blanked GP value to null, so blank cannot mean "off"). Default: the
	 *  reference (CIEL) "Weight (kg)" concept, 5089 — CIEL identifiers are the concept id padded
	 *  with 'A' to the standard 36-character uuid length (live-verified against a real CIEL
	 *  dictionary). */
	public static final String GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID = "chartsearchai.drugSafety.weightConceptUuid";

	public static final String DEFAULT_DRUG_SAFETY_WEIGHT_CONCEPT_UUID =
			"5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	/** Sentinel value of {@link #GP_DRUG_SAFETY_WEIGHT_CONCEPT_UUID} that disables the weight-aware
	 *  arm (case-insensitive). An explicit sentinel — not blank — because a blanked GP reads back as
	 *  null and is indistinguishable from an absent one without a privilege-gated object read. */
	public static final String DRUG_SAFETY_WEIGHT_CONCEPT_DISABLED = "none";

	/** Maximum age, in days, of a weight observation for it to drive the per-dose overdose check —
	 *  pediatric weight changes fast, and a stale (lower) weight would over-report mg/kg (a false
	 *  positive, the direction this feature never takes). */
	public static final String GP_DRUG_SAFETY_WEIGHT_MAX_AGE_DAYS = "chartsearchai.drugSafety.weightMaxAgeDays";

	public static final int DEFAULT_DRUG_SAFETY_WEIGHT_MAX_AGE_DAYS = 90;
}
