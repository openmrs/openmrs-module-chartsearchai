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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The slice of a patient's clinical state the drug-reference feature needs:
 * age (for dose-band selection and age-gated injection), weight in kg (for the
 * weight-aware per-dose overdose check; {@code null} = unknown, check skipped),
 * the names/ATC codes of active drug orders (for interaction checks and
 * order-driven injection), the active drug orders themselves — names and codes attributed to the
 * order they came from, both for reconciling the safety layer's read against the serialized chart
 * (see {@code DrugReferenceInjector.unrepresentedActiveOrders}) and so the interaction screen can
 * exclude a subject's own order from witnessing it, each also carrying what the chart records about
 * where the drug is APPLIED (issue #234 — see
 * {@link ActiveDrugOrder#getAdministrationTerms()}) — lowercased text tokens
 * from active allergies and conditions (for contraindication checks), and the names the loaded
 * reference data gives those same active drugs (issue #136 — see
 * {@link #getActiveDrugReferenceNames()}).
 *
 * <p>This is a pure value object so the injector and validator can be unit-tested
 * with hand-built contexts, while production builds one from a {@code Patient} via
 * {@link PatientClinicalContextBuilder}. Keeping the OpenMRS-{@code Context} reads in
 * a separate builder is what lets the matching/validation logic run without a
 * live OpenMRS context. The reference names are the one field the builder cannot fill, since they
 * come from the drug dataset rather than from the patient; they are attached afterwards by
 * {@link DrugReferenceService#withReferenceNames}, and a context without them behaves exactly as
 * every context did before #136.
 */
public class PatientClinicalContext {

	private final Integer ageYears;

	private final Double weightKg;

	private final Set<String> activeDrugNames;

	/**
	 * {@link #activeDrugNames}, each in {@link DrugReference#foldedLower} form — the haystack side of
	 * {@link #hasActiveDrug}'s scan, folded once when this context is built rather than once per
	 * comparison (issue #330). Beside the raw set and not instead of it:
	 * {@link #getActiveDrugNames()} is read by {@code DrugReferenceService.findForActiveOrders} and by
	 * the chip sentences, which need the name the chart records.
	 *
	 * <p>Derived through {@link DrugReference#foldedAll}, which is where a collection's folded view is
	 * expressed, and a {@code List} because that method returns one — its other caller needs index
	 * alignment with the raw list. Nothing here does: {@link #hasActiveDrug} iterates this and ORs, so
	 * a duplicate would be unobservable and the shape is not load-bearing. Only the ORDER of the two
	 * derivations is: this reads {@link #activeDrugNames} after {@code lower} has normalised it, so the
	 * folded view is of what this context stores rather than of what a caller passed.
	 */
	private final List<String> foldedActiveDrugNames;

	private final Set<String> activeDrugAtcCodes;

	private final Set<String> allergyTokens;

	private final Set<String> conditionTokens;

	/**
	 * Each allergy token to the uuids of the chart records it was read OFF — the provenance
	 * {@link #allergyRecordsNaming} answers, and the counterpart map for {@link #conditionTokens} is
	 * below (issue #305).
	 *
	 * <p>Keyed on the token in the form {@link #allergyTokens} holds it, because that is the form a
	 * witness comes back in: {@link #recordsMatching} returns elements OF that set, so a key produced
	 * any other way would miss on every allergen the chart spelled with a capital letter. One rule,
	 * applied by {@link #lowerKeys} beside the {@link #lower} that produces the haystack itself — the
	 * two must move together.
	 *
	 * <p>A SET of uuids per token, not one: two recorded allergies whose names normalize alike are one
	 * key here, and either record is a record of the fact a rule matching that token states.
	 */
	private final Map<String, Set<String>> allergyRecordUuids;

	/** Each condition token to the uuids of the chart records it was read off — {@link #allergyRecordUuids}'s
	 *  counterpart, and everything that javadoc says binds it. */
	private final Map<String, Set<String>> conditionRecordUuids;

	private final List<ActiveDrugOrder> activeDrugOrders;

	private final boolean activeDrugIdentitiesComplete;

	private final Set<String> activeDrugReferenceNames;

	/** Whether the two chart lists a contraindication rule is put to — allergies and conditions — were
	 *  actually READ, as opposed to read and found empty. {@link PatientClinicalContextBuilder} swallows
	 *  a failure of either read and degrades that dimension to an empty set, which is right for a chip
	 *  (a finding it cannot substantiate is a finding it must not raise) and wrong for the injected
	 *  record's NEGATIVE half, which would otherwise tell the model this patient records none of a
	 *  drug's contraindications because the module could not look (issue #208 item 2). Every other
	 *  reader is unaffected and should stay that way: this says nothing about whether the lists are
	 *  empty, only about whether the emptiness means anything. */
	private final boolean contraindicationRecordsRead;

	/** @see #activeDrugOrderReadCompleted() */
	private final boolean activeDrugOrderReadCompleted;

	/** @see #activeDrugOrderUnaccountedFor() */
	private final boolean activeDrugOrderUnaccountedFor;

	public PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens) {
		this(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens, null);
	}

	/**
	 * Full form, carrying the active drug orders as individually-identified orders in addition to
	 * the flattened name/ATC sets the matching uses. The flattened sets stay independent of this
	 * list: they are what the {@link #hasActiveDrug} predicate and every class-based check read, so a
	 * caller supplying only them still gets every match those make. What such a caller does NOT get is
	 * attribution — which order a name or a code came from — so the interaction screen falls back to
	 * the weaker guard documented on {@code DrugSafetyValidator.activeOrdersOtherThan} (names since
	 * #118, ATC codes since #132), and nothing can be reconciled against the chart.
	 */
	public PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens,
			List<ActiveDrugOrder> activeDrugOrders) {
		this(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens,
				activeDrugOrders, null);
	}

	/**
	 * Widest form, additionally carrying the reference data's own names for the drugs the active
	 * orders name — see {@link #getActiveDrugReferenceNames()}. Not public: those names are resolved
	 * against the loaded dataset, which this value object deliberately knows nothing about, so they
	 * arrive through {@link DrugReferenceService#withReferenceNames} rather than being assembled by a
	 * caller.
	 */
	private PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens,
			List<ActiveDrugOrder> activeDrugOrders, Set<String> activeDrugReferenceNames) {
		this(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens,
				activeDrugOrders, activeDrugReferenceNames, true, true);
	}

	/**
	 * As above, additionally recording whether the allergy and condition reads SUCCEEDED and whether
	 * the ACTIVE ORDER read did — see {@link #contraindicationRecordsRead}. Package-private and defaulted to {@code true} everywhere
	 * else on purpose: only {@link PatientClinicalContextBuilder}, which performs those reads, is in a
	 * position to say otherwise, and a caller assembling a context by hand knows what it put in it.
	 *
	 * <p>It states the READ and not {@link #activeDrugOrdersRead()}, which since issue #413 is the
	 * narrower conjunction. For a caller assembling a context by hand the two coincide, there being no
	 * order for it to have dropped; the builder is the one caller that must say which it means.
	 */
	PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens,
			List<ActiveDrugOrder> activeDrugOrders, Set<String> activeDrugReferenceNames,
			boolean contraindicationRecordsRead, boolean activeDrugOrderReadCompleted) {
		this(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens,
				activeDrugOrders, activeDrugReferenceNames, contraindicationRecordsRead,
				activeDrugOrderReadCompleted, false, null, null);
	}

	/**
	 * Widest form of all, additionally carrying which chart RECORD each recorded allergy and condition
	 * token was read off — see {@link #allergyRecordsNaming} (issue #305).
	 *
	 * <p>Package-private and defaulted to nothing everywhere else for the reason
	 * {@code contraindicationRecordsRead} is: only {@link PatientClinicalContextBuilder} performs those
	 * reads, so only it holds the answer, and a caller assembling a context by hand states no
	 * provenance rather than a wrong one. The maps are handed in UN-normalized — keyed on the raw
	 * strings the builder collected — and re-keyed here through the same rule that produces the token
	 * sets themselves, so the keys and the haystack cannot come apart.
	 */
	PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens,
			List<ActiveDrugOrder> activeDrugOrders, Set<String> activeDrugReferenceNames,
			boolean contraindicationRecordsRead, boolean activeDrugOrderReadCompleted,
			boolean activeDrugOrderUnaccountedFor,
			Map<String, Set<String>> allergyRecordUuids, Map<String, Set<String>> conditionRecordUuids) {
		this(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens,
				activeDrugOrders, activeDrugReferenceNames, contraindicationRecordsRead,
				activeDrugOrderReadCompleted, activeDrugOrderUnaccountedFor, allergyRecordUuids,
				conditionRecordUuids, true);
	}

	PatientClinicalContext(Integer ageYears, Double weightKg, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens,
			List<ActiveDrugOrder> activeDrugOrders, Set<String> activeDrugReferenceNames,
			boolean contraindicationRecordsRead, boolean activeDrugOrderReadCompleted,
			boolean activeDrugOrderUnaccountedFor,
			Map<String, Set<String>> allergyRecordUuids, Map<String, Set<String>> conditionRecordUuids,
			boolean activeDrugIdentitiesComplete) {
		this.activeDrugIdentitiesComplete = activeDrugIdentitiesComplete;
		this.allergyRecordUuids = lowerKeys(allergyRecordUuids);
		this.conditionRecordUuids = lowerKeys(conditionRecordUuids);
		this.contraindicationRecordsRead = contraindicationRecordsRead;
		this.activeDrugOrderReadCompleted = activeDrugOrderReadCompleted;
		this.activeDrugOrderUnaccountedFor = activeDrugOrderUnaccountedFor;
		this.ageYears = ageYears;
		this.weightKg = weightKg;
		this.activeDrugNames = lower(activeDrugNames);
		this.foldedActiveDrugNames = DrugReference.foldedAll(this.activeDrugNames);
		this.activeDrugAtcCodes = upper(activeDrugAtcCodes);
		this.allergyTokens = lower(allergyTokens);
		this.conditionTokens = lower(conditionTokens);
		this.activeDrugOrders = activeDrugOrders == null ? Collections.<ActiveDrugOrder> emptyList()
				: Collections.unmodifiableList(new ArrayList<ActiveDrugOrder>(activeDrugOrders));
		this.activeDrugReferenceNames = lower(activeDrugReferenceNames);
	}

	/**
	 * @return a copy of this context carrying {@code referenceNames} as the reference data's own names
	 *         for the drugs its active orders name. Everything else is preserved.
	 */
	PatientClinicalContext withActiveDrugReferenceNames(Set<String> referenceNames) {
		// The record-provenance maps travel with everything else. They are already in their normalized
		// form here, and lowerKeys is idempotent over that form for the reason normalizeName is, so
		// re-keying a copy is a no-op rather than a second normalization. Dropping them instead would be
		// silent and fail-open — the finding would simply cite nothing, on the path that resolves the
		// reference names for EVERY request.
		PatientClinicalContext copy = new PatientClinicalContext(ageYears, weightKg, activeDrugNames, activeDrugAtcCodes,
				allergyTokens, conditionTokens, activeDrugOrders, referenceNames,
				contraindicationRecordsRead, activeDrugOrderReadCompleted, activeDrugOrderUnaccountedFor,
				allergyRecordUuids, conditionRecordUuids, activeDrugIdentitiesComplete);
		// And what the builder records after construction, already normalized, for the same fail-open reason: a copy
		// dropping them states no allergy's severity (ADR Decision 226), which the validator reads off this copy. ADR
		// Decision 223's non-drug set travels too, though its reader does not take the copy today.
		copy.nonDrugAllergyTokens.addAll(nonDrugAllergyTokens);
		copy.allergySeverities = allergySeverities;
		copy.allergySpellings = allergySpellings;
		return copy;
	}

	/** False if an active order was omitted because it had no readable identity. */
	boolean activeDrugIdentitiesComplete() {
		return activeDrugIdentitiesComplete;
	}

	/** @return whether the allergy and condition lists were read at all — see
	 *          {@link #contraindicationRecordsRead}. A reader that makes a NEGATIVE claim out of their
	 *          emptiness has to ask; a reader that only acts on what IS in them does not. */
	public boolean contraindicationRecordsRead() {
		return contraindicationRecordsRead;
	}

	/**
	 * @return whether the patient's active orders were read AND can all be accounted for. Since issue
	 *         #413 those are two things: the read itself failing is one way to {@code false}
	 *         ({@link #activeDrugOrderReadCompleted()}), and the other
	 *         is an order whose coded {@code Drug} could not be read being left off the list
	 *         entirely, nothing else naming it and no ATC code covering it
	 *         ({@link #activeDrugOrderUnaccountedFor()}). Those two are the CAUSES and this is the
	 *         stamp; a reader publishing a verdict asks this one, and only the operator message that
	 *         has to name a remedy asks them. A per-order degradation
	 *         that keeps the order on the list does NOT move this, which is the residue ADR Decision
	 *         91 names. The sibling of
	 *         {@link #contraindicationRecordsRead()} on the other side of the join, and a second
	 *         flag rather than a widening of that one because the two answer different readers:
	 *         the injector asks the first before stating what this patient's RECORDS do not
	 *         contain, and her prescriptions are not those records.
	 *
	 *         <p>{@code false} makes an empty order list uninterpretable rather than false, the
	 *         same distinction its sibling draws: {@code getActiveOrders} is
	 *         {@code @Authorized(GET_ORDERS)} in core, so a role granted this module's own
	 *         privilege without that one reads nothing and looks exactly like a patient on no
	 *         medication. {@code DrugSafetyValidator.standingChartAlerts} is the reader that
	 *         cannot survive that confusion, an unscreenable chart being its WHOLE payload. Since
	 *         issue #247 the answer path asks it too, through {@link #chartReadForSafety()}.
	 */
	public boolean activeDrugOrdersRead() {
		return activeDrugOrderReadCompleted && !activeDrugOrderUnaccountedFor;
	}

	/**
	 * @return whether the {@code getActiveOrders} call itself completed — the FIRST of the two ways
	 *         {@link #activeDrugOrdersRead()} can answer {@code false}, and the only one before issue
	 *         #413. This is the one gated by core's {@code Get Orders}.
	 *
	 *         <p><b>A cause, not a stamp.</b> Nothing may publish it and nothing may build a verdict
	 *         out of this ACCESSOR: {@link #chartReadForSafety()} is the conjunction of the two
	 *         STAMPS, which it reaches through {@link #activeDrugOrdersRead()}. The flag itself is
	 *         emphatically not inert — it is a term of that verdict, and {@code false} here forces it
	 *         false; what must not happen is a second reader re-deriving a verdict from the cause
	 *         instead of the stamp, which would state a different answer about one chart. Its one
	 *         reader is {@code DrugSafetyValidator.standingChartAlerts}, whose operator MESSAGE is
	 *         already excepted from the one-spelling rule below because naming which read failed is a
	 *         different question from whether any did.
	 *
	 *         <p>An earlier wording of this paragraph said {@code chartReadForSafety()} "is the
	 *         conjunction of the two stamps and this moves none of it", which is false of the flag and
	 *         was the reason the distinction needed stating (issue
	 *         <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/421">#421</a>).
	 *         A maintainer taking it at face value would treat the flag as diagnostic-only and change
	 *         how a copy path sets or defaults it, believing the verdict and the {@code screened} key
	 *         could not move; they do move, silently and fail-OPEN — the standing surface certifying
	 *         an unread chart as screened beside an empty alert list, which is the confusion issue
	 *         #247 introduced the stamp to prevent. That the flag moves the verdict is pinned by
	 *         {@code StandingChartAlertsTest.bothChartReadStampsSurviveTheEnrichmentThePassApplies}.
	 *
	 *         <p><b>A second reader is what the imperative forbids, and
	 *         {@code ArchitectureGuardTest.noSecondClassNamesTheOrderReadCause} is what forbids it.</b>
	 *         That case's javadoc is the home for the measurement behind it, for the source-scan form
	 *         it rejects and for what it does not reach; an earlier wording of this paragraph said no
	 *         guard could express the rule at all, and restating its reasoning here is how the two
	 *         would come apart. What is this side's own: the accessor is package-private, so the
	 *         compiler already confines the population of possible readers to this package.
	 */
	boolean activeDrugOrderReadCompleted() {
		return activeDrugOrderReadCompleted;
	}

	/**
	 * @return whether an order was left off the list although the read itself completed — the coded
	 *         {@code Drug} of an order nothing else could name having failed to read (issue #413). The
	 *         SECOND of the two ways {@link #activeDrugOrdersRead()} answers {@code false}, and the
	 *         one with no privilege to grant for it.
	 *
	 *         <p>A cause and not a stamp, on the same terms as
	 *         {@link #activeDrugOrderReadCompleted()}. The two are independent, so a pass can report
	 *         both, and the message that reads them states each it finds rather than the first.
	 *
	 *         <p>{@code false} here is not a certificate that every order is accounted for: the
	 *         DEGRADED order — one that lost its coded name but kept its concept's, so it stays on the
	 *         list — moves neither this nor the stamp, which is the residue ADR Decision 91 names.
	 */
	boolean activeDrugOrderUnaccountedFor() {
		return activeDrugOrderUnaccountedFor;
	}

	/**
	 * @return whether both stamped reads this context was built from completed —
	 *         {@link #contraindicationRecordsRead()} AND {@link #activeDrugOrdersRead()}. Not every
	 *         read the builder makes: age and weight are unstamped and outside this verdict.
	 *
	 *         <p><b>The whole pass, never one side of it</b> (issue
	 *         <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/247">#247</a>).
	 *         The two stamps exist because their readers differ — the injector asks the first before
	 *         stating what this patient's RECORDS do not contain — but a reader publishing a single
	 *         verdict must ask both, and a records-only verdict reads {@code true} on a request where
	 *         the order read failed and the interaction arms are blind. That is the shape ADR
	 *         Decision 79 records one surface over, where a role without {@code Get Orders} was
	 *         handed {@code screened: true} beside an empty alert list.
	 *
	 *         <p><b>This is the one spelling of that conjunction.</b>
	 *         {@code DrugSafetyValidator.standingChartAlerts} gates on it and
	 *         {@code DrugReferenceInjector} states it on the answer, so the two surfaces cannot come
	 *         to disagree about whether one chart was read. What does NOT go through it is the
	 *         standing surface's operator MESSAGE, which enumerates the sides separately on purpose:
	 *         naming which read failed is a different question from whether any did.
	 *
	 *         <p>It is not {@code StandingChartAlerts.isScreened()}; that comparison has one home,
	 *         {@code ChartSearchService.ChartAnswer.getChartReadForSafety()}.
	 */
	public boolean chartReadForSafety() {
		return contraindicationRecordsRead && activeDrugOrdersRead();
	}

	/** Pre-weight constructor, retained for test convenience (production uses the weight-carrying
	 *  form): equivalent to an unknown weight. */
	public PatientClinicalContext(Integer ageYears, Set<String> activeDrugNames,
			Set<String> activeDrugAtcCodes, Set<String> allergyTokens, Set<String> conditionTokens) {
		this(ageYears, null, activeDrugNames, activeDrugAtcCodes, allergyTokens, conditionTokens);
	}

	/** Through the shared {@link DrugReference#normalizeName} rule, not a second trim-and-lower-case:
	 *  {@link #hasActiveDrug} compares a rule token against {@link #activeDrugReferenceNames} by
	 *  IDENTITY, and {@code DrugSafetyValidator.namesEntry} asks that same question of an entry's own
	 *  aliases, so the two sides have to normalize alike or the reference-name arm silently stops
	 *  matching what that test says it matches. */
	private static Set<String> lower(Set<String> in) {
		if (in == null) {
			return Collections.emptySet();
		}
		Set<String> out = new LinkedHashSet<String>();
		for (String s : in) {
			String normalized = DrugReference.normalizeName(s);
			if (normalized != null) {
				out.add(normalized);
			}
		}
		return Collections.unmodifiableSet(out);
	}

	/**
	 * The key half of {@link #lower}, for the record-provenance maps — the SAME
	 * {@link DrugReference#normalizeName} rule, applied to each key, so a map key is always a member
	 * of the token set {@code lower} produced from the same raw strings.
	 *
	 * <p>Written beside {@code lower} and not folded into it because the two take different shapes,
	 * and kept beside it because they are one rule: a widening of that normalization has to reach
	 * both, or a witness stops being a key and every finding silently cites nothing. Values are
	 * unioned rather than replaced, since two raw spellings can normalize onto one key.
	 */
	private static Map<String, Set<String>> lowerKeys(Map<String, Set<String>> in) {
		if (in == null || in.isEmpty()) {
			return Collections.emptyMap();
		}
		Map<String, Set<String>> out = new LinkedHashMap<String, Set<String>>();
		for (Map.Entry<String, Set<String>> entry : in.entrySet()) {
			String normalized = DrugReference.normalizeName(entry.getKey());
			if (normalized == null || entry.getValue() == null || entry.getValue().isEmpty()) {
				continue;
			}
			Set<String> uuids = out.get(normalized);
			if (uuids == null) {
				uuids = new LinkedHashSet<String>();
				out.put(normalized, uuids);
			}
			uuids.addAll(entry.getValue());
		}
		// The VALUES are wrapped too, not just the map: recordsOf hands one straight to a caller, and
		// an unmodifiable map of mutable sets is a value object only on the outside. Sealed in place
		// rather than into a second map — the accumulation above is complete by now, so there is
		// nothing left to add to.
		for (Map.Entry<String, Set<String>> entry : out.entrySet()) {
			entry.setValue(Collections.unmodifiableSet(entry.getValue()));
		}
		return Collections.unmodifiableMap(out);
	}

	private static Set<String> upper(Set<String> in) {
		// The active-order side of every ATC comparison must normalize by the same shared rule as
		// the reference side (entry codes / group prefixes), or matching silently drifts apart.
		if (in == null) {
			return Collections.emptySet();
		}
		return Collections.unmodifiableSet(DrugReference.normalizeAtcTokens(in));
	}

	/** @return the patient's age in years, or {@code null} when unknown. */
	public Integer getAgeYears() {
		return ageYears;
	}

	/** @return the patient's most recent weight in kg, or {@code null} when unknown/stale. */
	public Double getWeightKg() {
		return weightKg;
	}

	/** @return lowercased names the patient's active drug orders carry — the flattened union of each
	 *          order's {@link ActiveDrugOrder#getNames()}, not their displays alone: a coded drug's
	 *          name, the free text a clinician typed for a non-coded one (issue #293), and a concept's
	 *          name all reach it. */
	public Set<String> getActiveDrugNames() {
		return activeDrugNames;
	}

	/**
	 * @return lowercased names the loaded reference data gives the drugs {@link #getActiveDrugNames()}
	 *         and {@link #getActiveDrugAtcCodes()} resolve to — the aliases of those entries. Empty
	 *         unless the context came through {@link DrugReferenceService#withReferenceNames}, which
	 *         is what production's two entry points apply and what a hand-built test context does not
	 *         have; empty is equivalent to the pre-issue-#136 behaviour, never to "unknown".
	 *
	 *         <p>Held separately from {@link #getActiveDrugNames()} rather than folded into it because
	 *         the two are matched by DIFFERENT rules and must stay distinguishable: an order's display
	 *         name is a localized string scanned under {@link DrugReference#matchesOrderName}'s rule
	 *         (since issue #330 {@link #hasActiveDrug} reaches it through the folded arity), while
	 *         these are canonical reference names compared by identity. Folding them together would
	 *         scan a rule token across a combination product's alias, which is exactly the wrong
	 *         answer — see {@link #hasActiveDrug}.
	 */
	public Set<String> getActiveDrugReferenceNames() {
		return activeDrugReferenceNames;
	}

	/**
	 * @return uppercased ATC codes mapped from the patient's active drug orders — the UNION over every
	 *         order, which is what the class-based arms and
	 *         {@link DrugReferenceService#findByActiveOrders} want (neither asks which order a code came
	 *         from). Held independently rather than derived from {@link #getActiveDrugOrders()}: a
	 *         caller may supply only the flattened sets (issue #118 deliberately kept that fallback), so
	 *         this set can hold codes no {@link ActiveDrugOrder} accounts for. In production it no
	 *         longer can: since issue #290 an order the module cannot name still reaches the per-order
	 *         list, and one with no codes contributes none here either, so the two agree. Deriving this
	 *         from the list would still drop the flattened caller's codes; one that needs to know
	 *         WHICH order a code belongs to reads {@link ActiveDrugOrder#getAtcCodes()} instead.
	 */
	public Set<String> getActiveDrugAtcCodes() {
		return activeDrugAtcCodes;
	}

	/** @return the patient's active drug orders as individually-identified orders, in the order
	 *          {@code OrderService} returned them; empty when none or when the caller supplied
	 *          only the flattened name/ATC sets. */
	public List<ActiveDrugOrder> getActiveDrugOrders() {
		return activeDrugOrders;
	}

	/** @return lowercased allergen text of the patient's active allergies — the coded allergen's name
	 *          in the current locale and the non-coded allergen, which is all
	 *          {@link PatientClinicalContextBuilder} reads (see {@link #containsToken} for why the
	 *          allergy's comment and reactions are deliberately not among them). */
	public Set<String> getAllergyTokens() {
		return allergyTokens;
	}

	/**
	 * The {@link #getAllergyTokens} of allergies recorded as NOT to a drug — food, environment, other — in the same
	 * normalized form, so a recorded allergy the drug data does not identify is reported only where it is a drug's (ADR
	 * Decision 223). Written once, by {@link PatientClinicalContextBuilder}; empty for a context built otherwise, which
	 * then reads every unidentified allergy as possibly a drug's — the conservative reading.
	 */
	private final Set<String> nonDrugAllergyTokens = new LinkedHashSet<String>();

	/** Called by {@link PatientClinicalContextBuilder} alone, with the raw tokens it added for non-drug allergies. */
	void recordNonDrugAllergyTokens(Set<String> rawTokens) {
		nonDrugAllergyTokens.addAll(lower(rawTokens));
	}

	/** @return the allergy tokens of allergies recorded as not to a drug (ADR Decision 223), never null. */
	public Set<String> getNonDrugAllergyTokens() {
		return Collections.unmodifiableSet(nonDrugAllergyTokens);
	}

	/**
	 * Each allergen token's recorded severity words — {@code severe}, {@code moderate} or {@code mild}, as core's severity
	 * global properties map the allergy's severity concept (ADR Decision 226) — keyed as {@link #allergyRecordsNaming} is.
	 * Written once, by {@link PatientClinicalContextBuilder}; empty for a context built otherwise, and for an allergy
	 * recorded with no severity, or one the install maps to none of the three.
	 */
	private Map<String, Set<String>> allergySeverities = Collections.emptyMap();

	/** Called by {@link PatientClinicalContextBuilder} alone, keyed on the raw tokens it added. */
	void recordAllergySeverities(Map<String, Set<String>> rawSeverities) {
		allergySeverities = lowerKeys(rawSeverities);
	}

	/**
	 * Each allergen token as the chart spells it — "NSAID", where {@link #getAllergyTokens} holds "nsaid" — keyed as
	 * {@link #allergyRecordsNaming} is, the first spelling of a key winning (ADR Decision 227). Written once, by
	 * {@link PatientClinicalContextBuilder}; empty for a context built otherwise, whose tokens are then shown as they are.
	 */
	private Map<String, String> allergySpellings = Collections.emptyMap();

	/** Called by {@link PatientClinicalContextBuilder} alone, with the raw tokens it added. */
	void recordAllergySpellings(Set<String> rawTokens) {
		Map<String, String> spellings = new LinkedHashMap<String, String>();
		for (String raw : rawTokens) {
			String normalized = DrugReference.normalizeName(raw);
			if (normalized != null && !spellings.containsKey(normalized)) {
				spellings.put(normalized, raw);
			}
		}
		allergySpellings = Collections.unmodifiableMap(spellings);
	}

	/** @return {@code allergen} — one of {@link #getAllergyTokens} — as the chart spells it, else {@code allergen} itself. */
	public String allergySpelling(String allergen) {
		String spelling = allergySpellings.get(allergen);
		return spelling == null ? allergen : spelling;
	}

	/** @return the severity words recorded for {@code allergen}'s allergy records, never null — see {@link #allergySeverities}. */
	Set<String> allergySeveritiesNaming(String allergen) {
		return recordsOf(allergySeverities, allergen);
	}

	/** @return lowercased text of the patient's active conditions. */
	public Set<String> getConditionTokens() {
		return conditionTokens;
	}

	/**
	 * @return true when any active-order name, any reference name of a drug those orders resolve to,
	 *         or any active-order ATC code matches the given interaction rule. Both callers — the chip
	 *         decision in {@link DrugSafetyValidator} and, since issue #357, the relevance predicate in
	 *         {@code DrugReferenceInjector} that now decides TWO boundaries (which rules are promoted,
	 *         and which of the rest the chart still names ahead of the dataset tail) rather than one —
	 *         reach every one of those arms only through here, which is what keeps the chips and the
	 *         rendered prose agreeing about which orders a rule matches.
	 *
	 *         <p><b>The order-name arm</b> goes through {@link DrugReference#matchesOrderName}'s rule —
	 *         since issue #330 through its folded arity {@link DrugReference#matchesFoldedOrderName},
	 *         both operands being fixed for the pass, which is the same rule and the same allowance —
	 *         not bare containment, which reported drugs the patient had never taken because drug
	 *         names nest ("tiotropium" contains "opium"; issue #86), and not the prose rule either,
	 *         because an order's display name is localized and inflected (see there). Since issue
	 *         #293 this set
	 *         also holds the free text a clinician typed for a non-coded order, which CAN be prose; the
	 *         matcher is unchanged and the cost of applying it to prose is recorded on
	 *         {@code PatientClinicalContextBuilder.addDrugName}.
	 *
	 *         <p><b>The reference-name arm</b> (issue #136) exists because a rule carries ONE token for
	 *         its partner while the reference data knows that drug by several names, and the chart may
	 *         use any of them: every DDInter rule about aspirin carries the token {@code aspirin}, its
	 *         entry's own name is {@code Acetylsalicylic acid}, and an order under the latter matched no
	 *         rule at all — a Major warfarin interaction silently absent. So the patient's orders are
	 *         resolved to their entries once per pass and those entries' names come in on
	 *         {@link #getActiveDrugReferenceNames()}.
	 *
	 *         <p>That arm is exact IDENTITY, deliberately not a second boundary scan, and the
	 *         difference is not cosmetic: an entry's alias list carries combination-product names, so
	 *         {@code salicylic acid / urea} is an alias of the Urea entry as well as of the Salicylic
	 *         acid one, and scanning a rule's token across those names would report a patient on urea
	 *         alone as being on salicylic acid — issue #86's fabricated drug arriving by a new route.
	 *         Identity asks the same question {@code DrugSafetyValidator.identifies} asks of the
	 *         reference side, so the two agree about when a rule names a given drug, and over the
	 *         order-NAME leg it makes this arm provably equal to resolving the rule's token to its
	 *         partner entries and matching THEIR names against the order name — the formulation issue
	 *         #136 proposed, at one dataset sweep per pass instead of one per rule. (Equal, not merely
	 *         equal in measurement: an entry supplies a name here exactly when the order name resolves
	 *         it, which is the same predicate that formulation applies to the partner. Where the two
	 *         differ is the ATC leg, which this one also reaches — an order mapped to an entry's exact
	 *         level-5 code is that substance, so the entry's names are the patient's names too.)
	 *
	 *         <p><b>The reference-name arm is asked FIRST</b> since issue #330, though which of the two
	 *         answers comes back is immaterial — both return true — and the order is not part of the
	 *         contract. It is one hash lookup, against a scan of every order the patient is on.
	 */
	public boolean hasActiveDrug(String nameToken, String atcCode) {
		String n = normalizedToken(nameToken);
		if (!n.isEmpty()) {
			// The identity arm first: it is one hash lookup and the name arm below is a scan of every
			// order the patient is on, so asking the cheap question second cost the whole scan whenever
			// the answer was yes. Which of the two answers is immaterial — both arms return true, and
			// both operands are pure — so this is an ordering, not a change of rule (issue #330).
			if (activeDrugReferenceNames.contains(DrugReference.normalizeName(n))) {
				return true;
			}
			// BOTH operands of the scan below are fixed for the pass — the order names since this
			// context was built, the token for this call — so each is folded once above the loop
			// rather than once per comparison (issue #330).
			// Emptiness before the fold, so a chart with no readable drug order pays neither the
			// allocation nor the NFD scan — which is what the pre-#330 code did by simply not entering
			// the loop, and this arm is asked once per above-floor rule of every in-play entry.
			if (!foldedActiveDrugNames.isEmpty()) {
				DrugReference.FoldedName token = DrugReference.fold(n);
				for (String folded : foldedActiveDrugNames) {
					if (DrugReference.matchesFoldedOrderName(folded, token)) {
						return true;
					}
				}
			}
		}
		String normalizedAtc = DrugReference.normalizeAtcToken(atcCode);
		return normalizedAtc != null && activeDrugAtcCodes.contains(normalizedAtc);
	}

	/** @return true when any allergy token contains the given (lowercased) contraindication token — see
	 *          {@link #containsToken}, which is where the bare-containment rule and the measurement
	 *          behind it live, and {@link #allergensMatching} for WHICH tokens it matched. */
	boolean hasAllergyToken(String token) {
		return containsToken(allergyTokens, token);
	}

	/**
	 * @return WHICH recorded allergens {@link #hasAllergyToken} matched — its witnesses, in the order
	 *         the chart lists them, empty exactly when that returns false. The allergy list's
	 *         counterpart of {@link DrugReference#aliasesIn} / {@link DrugReference#aliasesNaming}, and
	 *         here for the same reason those are (issue #223): the boolean says a curated token reached
	 *         the allergy list, and it does not say by WHICH record — which is what decides whether the
	 *         rule reports the allergen arm's fact, because the token may have reached a record about a
	 *         different drug entirely ({@code opium} inside an allergen recorded as {@code Tiotropium}).
	 *         Only the record actually matched can be put to the drug.
	 *
	 *         <p>Through {@link #recordsMatching}, which shares {@link #containsToken}'s own primitives
	 *         rather than re-expressing the scan, so the witnesses and the boolean cannot drift — the
	 *         rule CLAUDE.md states for {@code matchesDrugName}/{@code aliasesNaming}. Read by
	 *         {@code DrugSafetyValidator.aMatchedRecordNamesTheEntry}, which pairs each witness with
	 *         {@link DrugReference#matchesDrugName}: the entry side of that question is about the
	 *         reference dataset, which this value object deliberately knows nothing about, so it is asked
	 *         there and not here. That method is read by {@code contraindicationRank} for the chip's rank
	 *         and by {@code DrugReferenceInjector.corroborated} for the injected record's reading (issue
	 *         #269), which is why it carries a name of its own.
	 */
	List<String> allergensMatching(String token) {
		return recordsMatching(allergyTokens, token);
	}

	/** @return true when any condition token contains the given (lowercased) contraindication token —
	 *          see {@link #containsToken}, which is where the bare-containment rule lives, and where the
	 *          measurement behind it lives for the condition list as well as the allergy one (issue
	 *          #309). {@link #conditionsMatching} is WHICH tokens it matched. */
	boolean hasConditionToken(String token) {
		return containsToken(conditionTokens, token);
	}

	/**
	 * @return WHICH recorded conditions {@link #hasConditionToken} matched — its witnesses, in the order
	 *         the chart lists them, empty exactly when that returns false. The condition list's
	 *         counterpart of {@link #allergensMatching}, and here for the reason that one is: the
	 *         boolean says a curated token reached the condition list and does not say by WHICH record,
	 *         and the token may have reached a record about a different finding entirely ({@code liver}
	 *         inside a condition recorded as {@code Status Post Cesarean Delivery}).
	 *
	 *         <p>Read by {@code DrugSafetyValidator.aMatchedConditionCarriesTheToken}, which puts each
	 *         witness to {@link DrugReference#containsWord} for the injected record's patient-specific
	 *         reading (issue #309). The BOUNDARY question is asked there and not here for the reason
	 *         {@link #allergensMatching}'s own second question is: this value object knows about the
	 *         chart and deliberately not about the rules a matcher applies to it.
	 */
	List<String> conditionsMatching(String token) {
		return recordsMatching(conditionTokens, token);
	}

	/**
	 * @return the uuids of the chart records the recorded allergen {@code allergen} was read off —
	 *         where {@code allergen} is a WITNESS, one of the values {@link #allergensMatching}
	 *         returned. Empty where this context states no provenance at all (every caller that
	 *         assembled it by hand) and where the string is not one of this chart's allergens.
	 *
	 *         <p>Issue #305 is why it exists. A finding raised on a recorded allergy asserts a fact
	 *         about the chart, and the record that fact is IN is what the clinician needs to reach;
	 *         before this the module knew which record made the chip fire and threw the knowledge
	 *         away, leaving the click-through to whether the model happened to cite it.
	 *
	 *         <p>Keyed on the witness rather than resolved by a second scan, which is what makes the
	 *         provenance and the witness one fact rather than two answers that agree today — the rule
	 *         {@link #recordsMatching} states of the witnesses and the boolean. See
	 *         {@link #allergyRecordUuids} for the normalization that keeps that true.
	 */
	Set<String> allergyRecordsNaming(String allergen) {
		return recordsOf(allergyRecordUuids, allergen);
	}

	/** @return the uuids of the chart records the recorded condition {@code condition} was read off —
	 *          {@link #allergyRecordsNaming}'s counterpart for the condition list, and everything that
	 *          javadoc says binds it. Two named entry points over one rule, exactly as
	 *          {@link #allergensMatching} and {@link #conditionsMatching} are. */
	Set<String> conditionRecordsNaming(String condition) {
		return recordsOf(conditionRecordUuids, condition);
	}

	/** The one lookup behind {@link #allergyRecordsNaming} and {@link #conditionRecordsNaming},
	 *  standing to them as {@link #recordsMatching} stands to the two witness accessors. */
	private static Set<String> recordsOf(Map<String, Set<String>> records, String value) {
		Set<String> uuids = value == null ? null : records.get(value);
		return uuids == null ? Collections.<String> emptySet() : uuids;
	}

	/**
	 * The one witness scan behind {@link #allergensMatching} and {@link #conditionsMatching}, standing
	 * to them exactly as {@link #containsToken} stands to {@link #hasAllergyToken} and
	 * {@link #hasConditionToken} — one rule, one expression of it, two named entry points that say
	 * which recorded list is being asked about.
	 *
	 * <p>Shares {@link #containsToken}'s own primitives rather than re-expressing the scan, so the
	 * witnesses and the boolean cannot drift — the rule CLAUDE.md states for
	 * {@code matchesDrugName}/{@code aliasesNaming}. That is what makes "the boolean is true" and "these
	 * are the records that made it true" the same fact rather than two scans that agree today.
	 */
	private static List<String> recordsMatching(Collection<String> haystack, String token) {
		if (!matchableToken(token)) {
			return Collections.emptyList();
		}
		String folded = foldedToken(token);
		List<String> out = new ArrayList<String>();
		for (String value : haystack) {
			if (containsFolded(value, folded)) {
				out.add(value);
			}
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * @return whether {@code token} is something this class could match a record AGAINST at all — the
	 *         emptiness half of {@link #containsToken}, extracted so a second reader can ask it without
	 *         re-deriving it (issue #208 item 2: the injected record has to tell "the chart does not
	 *         record this" apart from "the module cannot evaluate this rule", and a blank token is the
	 *         second). Both emptiness checks live here, including the post-fold one {@link #containsToken} documents.
	 */
	static boolean matchableToken(String token) {
		return !normalizedToken(token).isEmpty() && !foldedToken(token).isEmpty();
	}

	/**
	 * @return {@code token} in the form this class matches a record AGAINST, before folding — the
	 *         unfolded half of {@link #foldedToken}, named so that a caller putting the SAME token to a
	 *         different matcher can ask for the same string rather than writing the normalization again.
	 *
	 *         <p>Issue #309 is why it has a name. Its condition leg finds witnesses here and then puts
	 *         the token to {@link DrugReference#containsWord}; with the two normalizations written
	 *         independently they disagreed, and a rule whose token carried stray whitespace found its
	 *         witness and then failed to match it. One expression, so a later widening of this — NFKC,
	 *         punctuation — cannot reach one side and not the other.
	 *
	 *         <p>Null-tolerant, returning the empty string, because every caller would otherwise pair it
	 *         with a null guard of its own and they had already grown two shapes. An empty result is what
	 *         {@link #matchableToken} refuses anyway, so a null token reaches no matcher either way.
	 *
	 *         <p><b>The rule token family, not only this class's own matchers.</b>
	 *         {@code DrugSafetyValidator.namesNamingOrder} puts a token to
	 *         {@link DrugReference#matchesOrderName} rather than to anything here, and needs the same
	 *         pre-fold form for the same reason: {@code containsBoundedToken} folds but never trims.
	 */
	static String normalizedToken(String token) {
		return token == null ? "" : token.trim();
	}

	/**
	 * Deliberately still bare containment, unlike the order-name arm above (issue #86): these
	 * haystacks are free text — an allergen name, a condition in the clinician's own wording — where a
	 * curated rule is meant to match a fragment ({@code penicillin} inside {@code benzylpenicillin},
	 * which both boundary rules refuse), so a boundary rule here would silently stop matching
	 * the rules that exist. <b>Two other examples stood here until 2026-09-03 and were deleted rather
	 * than reworded, because measurement refuted them</b>: {@code peptic ulcer} inside "history of
	 * peptic ulcer disease" is ACCEPTED by {@link DrugReference#containsWord} and by
	 * {@link DrugReference#matchesOrderName} alike, and {@code nsaid} inside "NSAIDs" is accepted by
	 * the order-name rule (its two-letter tail allowance covers the plural) and refused only by
	 * {@code containsWord}. Neither is a case for bare containment; the one above is, and it is
	 * #223's own measured witness below. The nesting risk is the same in principle ({@code opium} against an
	 * allergen recorded as "Tiotropium") and this javadoc used to ask for its own measurement over
	 * allergy text rather than the order-name corpus that settled #86.
	 *
	 * <p><b>That measurement was made (issue #223)</b>, and it is why this stayed as it is. Over the
	 * shipped 19 MB KB's 5169 published names as the allergen corpus, of the ten rules the bundled
	 * curated file publishes, moving this match to the drug-NAME rule loses 5 real allergen names and
	 * every one is on the CLASS token {@code penicillin} ({@code benzylpenicillin},
	 * {@code phenoxymethylpenicillin}, {@code procaine benzylpenicillin} …); the three tokens that name
	 * their own entry lose nothing. So the token shapes really do want different rules, and what moved
	 * instead are the two decisions the nesting risk had made dangerous — which chip sentence a
	 * self-named rule may speak in ({@code DrugSafetyValidator.contraindicationRank}, issue #223) and
	 * whether an injected record may state its clause as the chart's own reading
	 * ({@code DrugReferenceInjector.corroborated}, issue #269). Both read
	 * {@link #allergensMatching} for the witnesses this method does not report.
	 *
	 * <p>What that corpus bounds, stated rather than implied: published reference NAMES, the shape a
	 * coded allergen carries. It is not the localized dictionary {@link PatientClinicalContextBuilder}
	 * actually reads a coded allergen's name out of (unreachable when this was measured), and not free
	 * text at all, which is what a {@code nonCodedAllergen} is. It bounds the CLASS-token loss, which is
	 * what the decision turned on; re-measure on the dictionary before reopening it.
	 *
	 * <p><b>The CONDITION list was measured too (issue #309), and it did NOT stay as it is.</b> The
	 * question the ticket asked was whether a plausible curated condition token nests inside a plausible
	 * recorded condition the way {@code opium} nests inside {@code Tiotropium}. It does, and the false
	 * matches are clinical. Measured over the OpenMRS 3.7.1 reference-application demo dictionary,
	 * through this method and the real {@link PatientClinicalContextBuilder} normalization, against two
	 * corpora: the 704 distinct concepts actually RECORDED in that database's {@code conditions} table
	 * (853 rows), and the 2581 Diagnosis/Finding/Symptom concepts that table's {@code condition_coded}
	 * CAN hold. Both are {@code en} locale-preferred concept names, which is what
	 * {@code PatientClinicalContextBuilder.addConceptName} reads through {@code Concept.getName()} — so
	 * these bound an {@code en} deployment, and #141's {@code Pénicilline G} paragraph above is the
	 * standing reminder that a francophone one reads different strings for the same concepts.
	 *
	 * <p>The hazard, over the candidate corpus, as (values matched / matched only inside a longer word),
	 * under {@link DrugReference#containsWord}: {@code liver} 30/20, every one of the twenty a
	 * deliver/delivery form ({@code Status Post Cesarean Delivery}, {@code Preterm Delivery});
	 * {@code deficiency} 14/7, every one an immunoDEFICIENCY; {@code mania} 8/6
	 * ({@code Leishmaniasis}, {@code Kleptomania}); {@code psoriasis} 4/2 ({@code Large plaque
	 * parapsoriasis}, a different disease); {@code renal} 7/1 ({@code Malignant tumor of adrenal
	 * gland}); {@code gi} 112/111. A hepatic or renal contraindication is the most
	 * ordinary curated condition rule there is, so this is not an exotic shape.
	 *
	 * <p><b>What the fix could NOT be, and this is the part worth keeping.</b> The ticket proposed a
	 * token-shape validity rule — "a condition token too short or too generic to be safe". No threshold
	 * over the TOKEN separates safe from unsafe: taking every contiguous word run of a corpus value as a
	 * plausible token (13908 distinct over the candidate corpus, 4968 over the recorded one), the
	 * hazardous ones occur at 35 distinct character lengths spanning 1 to 46 and at every word count
	 * from 1 to 6, and the longest — {@code traumatic intracranial subarachnoid hemorrhage} — nests
	 * inside {@code Nontraumatic intracranial subarachnoid hemorrhage}, which is to say inside its own
	 * NEGATION. Hazard is a property of the (token, recorded value) PAIR, and the loader holds no
	 * condition corpus to pair against. A length rule is still defensible as a REPORTED loader finding
	 * (at one to three characters a single-word token is hazardous 61-100% of the time on both corpora),
	 * and it was declined because it warns rather than fixes, is silent on five of the six witnesses
	 * above (every one but {@code gi} is five characters or more), and is silent by construction on
	 * every shipped dataset — ADR Decision 73 carries the three together.
	 *
	 * <p><b>What the fix IS: a boundary, asked of the match rather than of the token.</b>
	 * {@code DrugSafetyValidator.aMatchedConditionCarriesTheToken} — the third leg of
	 * {@code corroboratedByTheChart}, carrying its own residue. The ticket's premise, that a condition
	 * has no corroborating question because no arm resolves it to a reference substance, is true of the
	 * two ALLERGY legs and does not settle the matter: what redeems a condition match is whether the
	 * token reached the record as a WORD of it. This match itself is untouched and stays bare, for the
	 * reason the paragraph above gives.
	 *
	 * <p>The LOSS of that boundary rule over the two corpora above is ZERO, and <b>what that zero is a
	 * loss OF is ONE token, whose matches are counted per corpus and never summed into a total</b> —
	 * 5 of the 2581 candidate values and 1 of the 704 recorded ones. State it that way wherever it is
	 * published, because "all four tokens verified" reads as four confirmations and it is one, and a
	 * single total reads as a larger evidence base than either corpus supplies (issue #243's rule; the
	 * unbounded form had reached every document carrying this claim before it was measured, and the
	 * summed form that replaced it then reached every one of them too).
	 * "The curated condition population" below means the one this repo SHIPS; an
	 * operator's own file is by definition unmeasured, which is what the loader-rule paragraph is about.
	 * The four condition tokens the bundled seed publishes ({@code gi bleed}, {@code peptic
	 * ulcer}, {@code severe hepatic}, {@code renal impairment} — the TOKENS, and not the four strings
	 * #309's own body names in their place: two of those are these rules' {@code note} fields
	 * ({@code active gastrointestinal bleeding}, {@code active peptic ulcer disease}) and the other two
	 * ({@code avoid in CKD stage 4 or worse}, {@code avoid in severe hepatic impairment}) are neither a
	 * token nor a note of any rule the seed ships, so a token set re-derived from the ticket finds two
	 * of its four strings nowhere) match 1 value over the recorded corpus and 5 over the
	 * candidate one, and every one of those matched values carries its token as a whole word.
	 * Per token, and this is the part the aggregate hides: {@code peptic ulcer} accounts for ALL of
	 * them — 5 candidate, 1 recorded, none mid-word — while {@code gi bleed}, {@code severe hepatic}
	 * and {@code renal impairment} match nothing at all in either corpus, so the claim is vacuously
	 * true for three of the four and neither corpus says anything about what the boundary rule would
	 * do to them. Not a total of six: the recorded
	 * concepts are a subset of the candidate ones, so those counts overlap and must not be summed. That
	 * is the proxy issue #223 used to settle the allergy side, run for conditions — with the same
	 * weakness that proxy always had, three of these four tokens being as unmeasured against a coded
	 * corpus as an operator's own file is. Measured 2026-09-03 by driving each corpus value through
	 * {@link #hasConditionToken} and then through
	 * {@code DrugSafetyValidator.aMatchedConditionCarriesTheToken}, over the rules
	 * {@code DrugSafetyValidator.isConditionRule} selects from the shipped curated seed.
	 *
	 * <p><b>Both corpora are CODED concept names, and the rule DOES cost the free-text half — including
	 * on the shipped seed's own tokens.</b> A condition a clinician types as {@code GI bleeding} is
	 * hedged against {@code gi bleed}, and {@code peptic ulceration} against {@code peptic ulcer}: an
	 * INFLECTION, the commonest shape in free text and one neither corpus can exhibit. Neither of the
	 * module's two allowances reaches them — 0 letters for prose and 2 for an order name, against tails
	 * of three and five — and inventing a third at a call site is what issue #260 forbids, so what
	 * would actually close this is morphology rather than a wider tail. The other shape is a prefix or
	 * suffix compound that is clinically the same finding: {@code edema} 13/7, {@code carcinoma} 8/2
	 * ({@code Adenocarcinoma}), {@code arthritis} 10/3 ({@code Osteoarthritis of knee}),
	 * {@code cerebral} 10/2, {@code ulcer} 21/2. Both are hedged rather than dropped — the section
	 * asserts nothing and denies nothing, the contraindication is still listed and the chip still fires
	 * — and both are cases rather than sentences:
	 * {@code ConditionRuleBoundaryCorroborationChartTest.anInflectionOfAShippedTokenIsHedged} and
	 * {@code .aClinicallyRightCompoundIsHedgedToo}.
	 *
	 * <p><b>That the chip survives is a residue as well as a mitigation, and it must not be cited as
	 * only the second.</b> On the HAZARD case the surviving chip's SENTENCE is the false claim: for a
	 * patient whose one recorded condition is {@code Status Post Cesarean Delivery}, the injected record
	 * and the {@code safety_finding} hedge, and the chip still reads
	 * "… is contraindicated by an active condition: acute hepatitis or liver failure" — an unqualified
	 * assertion about the chart. Measured 2026-09-03 by driving
	 * {@code DrugSafetyValidator.validate} over
	 * {@code chartsearchai-test/drug-reference-condition-token-nesting.json}. #309 fixed the
	 * model-facing half only, and issue #374 publishes the chip's own answer as
	 * {@code restsOnAnUncorroboratedChartMatch}, so the surface no longer WITHHOLDS it. Tightening
	 * this match was never the remedy and still is not (it is fail-open — see the boundary rule's
	 * free-text cost above). ADR Decisions 73 and 92.
	 *
	 * <p>That the corpora cannot reach free text is a property of the source: that database's
	 * {@code condition_non_coded} column holds ONE placeholder string across all 853 rows, so a
	 * condition recorded in the clinician's own wording — the shape the fragment rationale above is
	 * really about — is unmeasured on both sides of this rule, and the two inflections above are
	 * reasoned from the rule rather than counted. This repo does not carry that dictionary, so none of
	 * these figures is re-derivable here; what is stated is which population each is over. What CAN be
	 * pinned here is the token set the zero-cost claim is ABOUT, and it is:
	 * {@code ConditionRuleBoundaryCorroborationTest.theShippedSeedPublishesExactlyTheFourConditionTokensTheMeasurementWasOver}.
	 *
	 * <p>Exposure today is confined to hand-authored
	 * contraindication rules: neither the {@code ddinter} nor the {@code atc} source emits any, and the
	 * allergy contraindication arm ({@code DrugSafetyValidator.addAllergyContraindications}) resolves
	 * allergens through {@link DrugReferenceService#findImpliedSubstances}, and so through
	 * {@link DrugReferenceService#lookupByToken} beneath it, which is boundary-aware.
	 * Boundary-aware is not the same as correct, though, and this is not a clean contrast: since issue
	 * #176 that resolver prefers an entry the allergen NAMES over one whose alias merely occurs inside the
	 * allergen, which settles the fragment case for every name the KB itself publishes, but an allergen
	 * recorded as free text that names no entry at all still resolves by containment or not at all.
	 * What it does rule out is this method's failure mode — a token matching mid-word.
	 *
	 * <p><b>Diacritics are folded on both sides (issue #141)</b>, through the one shared
	 * {@link DrugReference#foldDiacritics}. This was the matcher #129/#138 did not reach: that work
	 * folded {@link DrugReference#containsBoundedToken}, the order-name scan, and scoped itself there,
	 * leaving this one comparing raw code points. On what was the SHIPPED DEFAULT source format
	 * until ADR Decision 36 ({@code sourceFormat=json}) the curated Amoxicillin entry's {@code penicillin} allergy token
	 * therefore missed an allergen recorded as {@code Pénicilline G} — a real fr locale-preferred name
	 * in the 3.7.1 dictionary, and {@link PatientClinicalContextBuilder} reads the concept name in the
	 * CURRENT locale, so a francophone deployment reaches it by default. Measured 2026-08-05 over that
	 * dictionary's 1219 allergen-candidate names: 11 gained, 0 lost, all of them
	 * {@code penicillin}/{@code paracetamol} spellings. Folding is the WHOLE change — containment
	 * already tolerates the trailing {@code -e}/{@code -s} of {@code Pénicillines}, so no boundary or
	 * inflection rule comes with it, and the fragment matching above is untouched.
	 *
	 * <p><b>Not the allergen's comment or reactions.</b> This javadoc used to say the allergy haystack
	 * was "an allergen name plus its comments"; it never was —
	 * {@link PatientClinicalContextBuilder} reads {@code codedAllergen}'s name and
	 * {@code nonCodedAllergen} and never calls {@code Allergy.getComment()} or
	 * {@code getReactions()}. Reading the comment is not a free widening either, which is why the claim
	 * was corrected rather than made true: a comment can NEGATE ("tolerated penicillin, no reaction"),
	 * and the same strings feed {@code lookupByToken}, so a comment would be read as the allergen
	 * itself and fabricate an allergy. A reaction is a symptom, not a drug. The fragment rationale
	 * above survives on {@code nonCodedAllergen}, which is genuinely free text.
	 *
	 * <p><b>Package-private, and taking a {@link Collection} rather than a {@code Set}</b> since the
	 * subject-matter scoping of the active-order contraindication arm: that gate asks whether the
	 * finding a rule FIRED ON is part of what the response is about, and it must ask it with the same
	 * matcher the firing used, or "did not match" and "is not what was asked about" drift apart. One
	 * definition — never a second copy here. That caller's haystack is PROSE rather than recorded
	 * values, and lower-cased on the way in, because {@link #containsFolded} folds a value but does not
	 * case-fold it.
	 */
	static boolean containsToken(Collection<String> haystack, String token) {
		if (!matchableToken(token)) {
			// A token of nothing but combining marks folds to empty AFTER the fold, not before — and the
			// empty string is contained in everything, so both emptiness checks live in matchableToken.
			return false;
		}
		String folded = foldedToken(token);
		for (String value : haystack) {
			if (containsFolded(value, folded)) {
				return true;
			}
		}
		return false;
	}

	/** The needle {@link #containsToken} scans for, folded once — shared with
	 *  {@link #recordsMatching}, and so with both witness accessors over it, so the booleans and their
	 *  witnesses fold alike, and with
	 *  {@link #matchableToken}, whose whole subject is whether this expression comes out empty. */
	private static String foldedToken(String token) {
		// Through DrugReference.foldedLower, not a second spelling of it: that method is "named once so
		// that a caller preparing them itself cannot apply half of it or apply the two in the other
		// order", and this was the hand-written copy its javadoc warns against (issue #330).
		return DrugReference.foldedLower(normalizedToken(token));
	}

	/** The one comparison behind {@link #containsToken} and {@link #recordsMatching} — and so behind
	 *  all four of the accessors over them: a recorded value contains an already-folded token. Extracted rather than written twice, so the witnesses
	 *  cannot come to disagree with the boolean about what matched. */
	private static boolean containsFolded(String value, String foldedToken) {
		return DrugReference.foldDiacritics(value).contains(foldedToken);
	}

	/**
	 * One of the patient's active drug orders, identified well enough to be reconciled against the
	 * serialized chart and, when the chart cannot substantiate it, rendered as a citable record:
	 * the {@code Order} uuid (the identity querystore indexes its {@code drug_order} document
	 * under, so the two reads can be matched exactly), the display name, and every name that
	 * identifies the order in record text.
	 *
	 * <p>Also carries the ATC codes the order's own concept maps to, so a code can be attributed back
	 * to the order that contributed it (issue #132). Without that, {@link #getActiveDrugAtcCodes()} is
	 * the only place codes live and "one order carrying two codes" is indistinguishable from "two
	 * orders each carrying one" — which let a single order witness an interaction between the two
	 * reference entries its own codes resolve to (see
	 * {@code DrugSafetyValidator.activeOrdersOtherThan}). Kept as an association rather than gathered
	 * separately: {@link PatientClinicalContextBuilder} already reads these codes off the order's
	 * concept in the same single {@code getActiveOrders} pass that fills the names.
	 *
	 * <p>Deliberately carries no dosing. The whole point of the reconciliation is that this module
	 * must not hold one fact and present it two ways, and a second dose-rendering path beside
	 * querystore's is exactly that. The display name already carries the strength in real data
	 * ("Simvastatin Co 20mg"), and the citation resolves to the order itself for the rest.
	 *
	 * <p><b>One class of order is identified LESS well than the above, deliberately</b> (issue #290):
	 * {@link #namedByCodesOnly} stands in for an order no name could be read for, so its display is a
	 * list of its own ATC codes and it has no names at all. Of the identity described above it carries
	 * only the uuid: no name identifies it in record text, so the reconciliation can match it by uuid
	 * alone, and its display carries no strength because it is not a drug name. Ask
	 * {@link #hasKnownName()} before letting the display DISPLACE a name some other source supplied;
	 * labelling something that has no other name is what the display is for. It is still far
	 * better than the alternative it replaced: such an order used to be omitted entirely while its codes
	 * still reached {@link #getActiveDrugAtcCodes()}, which made one prescription look like one partner
	 * per code the loaded dataset could not name — a covered code is keyed on its substance either way,
	 * so that half is unchanged and deliberate.
	 *
	 * <p><b>Beside its identity it carries one thing about the prescription itself</b> (issue #234):
	 * where the chart says the drug is applied, as {@link #getAdministrationTerms()}. It is on every
	 * rung including the code-only one, and it is read by exactly one arm — see that accessor and
	 * {@link #namedByCodesOnly(String, String, Set, Set)}, which records why the rung it cannot reach
	 * carries it anyway.
	 */
	public static final class ActiveDrugOrder {

		private final String uuid;

		private final String display;

		private final Set<String> names;

		private final Set<String> atcCodes;

		/**
		 * The uuid of the concept this order was written against — the SAME concept
		 * {@link #getAtcCodes()} was read off, which is the order's drug's concept where the order
		 * carries a coded {@code Drug} and the order's own concept otherwise. Null where the module
		 * could not read one, and null on every order a caller built through the public constructors:
		 * only {@link PatientClinicalContextBuilder} records it.
		 *
		 * <p>Issue #353. The reference dataset bridges dictionary concepts to substances
		 * ({@link DrugReference#getBridgedConcepts()}), and this is the other half of that join — the
		 * key that does not depend on which of a concept's names the session's locale elects.
		 * Deliberately NOT folded into {@link #getNames()}: that set is matched against chart prose,
		 * and it is {@code DrugSafetyValidator.recordsANameOf}'s operand, so a uuid in it would both
		 * match free text and make the issue #349 bridge believe the chart named the substance.
		 */
		private final String conceptUuid;

		/** The administration the chart records for THIS order — the names its route concept publishes
		 *  and the names its drug's dosage-form concept publishes, whichever of the two is recorded
		 *  (issue #234). */
		private final Set<String> administrationTerms;

		/** Whether {@link #display} is a name for this order, as opposed to a stand-in the module
		 *  synthesized because it could not read one — see {@link #namedByCodesOnly}. Asked, rather
		 *  than inferred from {@link #names} being empty, because that is a PROXY: a caller may hand
		 *  this a real display with no match tokens, and the answer decides whether a real drug name
		 *  gets displaced on a chip (issue #290, {@code OrderPartner.nameByOrder}). */
		private final boolean nameKnown;

		/** @see #getScheduledStart() */
		private final Date scheduledStart;

		/** @see #getStartedOn() */
		private final Date startedOn;

		/** @see #getConceptNames() */
		private final Set<String> conceptNames;

		/** @see #getPrescription() */
		private final String prescription;

		/** An order whose concept carries no ATC map — the majority in practice: only 85 of the 616
		 *  Drug-class concepts in the 3.7.1 reference demo dictionary carry one (measured 2026-08-04,
		 *  the same count {@code DrugReferenceService.findForActiveOrders} cites) — so the code-carrying
		 *  form is not the only legitimate one. Equivalent to no codes, never to "unknown codes". */
		public ActiveDrugOrder(String uuid, String display, Set<String> names) {
			this(uuid, display, names, null);
		}

		public ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes) {
			this(uuid, display, names, atcCodes, null);
		}

		/**
		 * An order carrying the ADMINISTRATION the chart records for it — issue #234.
		 *
		 * <p>A separate overload rather than a fifth argument on the two above, so that every existing
		 * caller keeps the "nothing is recorded" reading it already had, which is the reading that
		 * narrows nothing.
		 */
		public ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms) {
			this(uuid, display, names, atcCodes, administrationTerms, true);
		}

		/**
		 * An order the module could not read a name for, standing in with its ATC codes (issue #290).
		 *
		 * <p>Its {@link #getNames()} is empty on purpose — that set is matched against chart prose, and
		 * a code in it would match free text — so this order cannot be found by name anywhere, and the
		 * #118 reconciliation substantiates it by uuid alone. A separate factory rather than a fifth
		 * argument on the public constructor, so that no existing caller can produce this state by
		 * accident and the one place that does is named.
		 */
		static ActiveDrugOrder namedByCodesOnly(String uuid, String display, Set<String> atcCodes) {
			return namedByCodesOnly(uuid, display, atcCodes, null);
		}

		/**
		 * As {@link #namedByCodesOnly(String, String, Set)}, for an order that records where it is
		 * applied even though no name for it could be read (issue #234). Two overloads rather than one
		 * for the reason the constructors above have three: a caller that says nothing about
		 * administration must keep meaning "nothing is recorded".
		 *
		 * <p><b>Nothing READS those terms on an order built here today, and that is a property of the
		 * builder rather than of this class.</b> The site narrowing they exist for is applied in
		 * {@code DrugSafetyValidator.addPartnersForUnmappedOrders}, which resolves a partner from an
		 * order's NAMES — and this rung has none. {@link PatientClinicalContextBuilder} only reaches it
		 * for an order carrying ATC codes, which the same builder folds into
		 * {@link PatientClinicalContext#getActiveDrugAtcCodes()}, so such an order is grouped by the
		 * code walk and never offered to that leg at all. They are carried anyway because this class
		 * records what the chart says about an order and not what some arm currently asks of it; a
		 * hand-built context can put a code-only order outside the flattened set, and a future rung
		 * that reads administration off the code walk would otherwise find the field empty for exactly
		 * the orders it was added for.
		 */
		static ActiveDrugOrder namedByCodesOnly(String uuid, String display, Set<String> atcCodes,
				Set<String> administrationTerms) {
			return namedByCodesOnly(uuid, display, atcCodes, administrationTerms, null);
		}

		/**
		 * As {@link #namedByCodesOnly(String, String, Set, Set)}, recording the concept the order was
		 * written against (issue #353). An order the module could read no NAME for can still be joined
		 * to the reference data by its concept, which is exactly the population that join exists for.
		 */
		static ActiveDrugOrder namedByCodesOnly(String uuid, String display, Set<String> atcCodes,
				Set<String> administrationTerms, String conceptUuid) {
			return namedByCodesOnly(uuid, display, atcCodes, administrationTerms, conceptUuid, null);
		}

		/**
		 * As {@link #namedByCodesOnly(String, String, Set, Set, String)}, for an order that has not
		 * started ({@link #getScheduledStart()}, issue #553).
		 */
		static ActiveDrugOrder namedByCodesOnly(String uuid, String display, Set<String> atcCodes,
				Set<String> administrationTerms, String conceptUuid, Date scheduledStart) {
			return namedByCodesOnly(uuid, display, atcCodes, administrationTerms, conceptUuid, scheduledStart, null);
		}

		/**
		 * As {@link #namedByCodesOnly(String, String, Set, Set, String, Date)}, recording when a started order
		 * started ({@link #getStartedOn()}, ADR Decision 621).
		 */
		static ActiveDrugOrder namedByCodesOnly(String uuid, String display, Set<String> atcCodes,
				Set<String> administrationTerms, String conceptUuid, Date scheduledStart, Date startedOn) {
			return new ActiveDrugOrder(uuid, display, null, atcCodes, administrationTerms, false,
					conceptUuid, scheduledStart, startedOn);
		}

		/**
		 * As the public constructors, additionally recording the concept the order was written against
		 * (issue #353). Package-private and not a fourth public constructor: only
		 * {@link PatientClinicalContextBuilder} can know that the uuid it passes is the concept the ATC
		 * codes beside it were read off, and that agreement is the whole point of the field.
		 */
		static ActiveDrugOrder named(String uuid, String display, Set<String> names,
				Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid) {
			return named(uuid, display, names, atcCodes, administrationTerms, conceptUuid, null);
		}

		/**
		 * As {@link #named(String, String, Set, Set, Set, String)}, for an order that has not started
		 * ({@link #getScheduledStart()}, issue #553).
		 */
		static ActiveDrugOrder named(String uuid, String display, Set<String> names,
				Set<String> atcCodes, Set<String> administrationTerms, String conceptUuid, Date scheduledStart) {
			return named(uuid, display, names, atcCodes, administrationTerms, conceptUuid, scheduledStart, null);
		}

		/**
		 * As {@link #named(String, String, Set, Set, Set, String, Date)}, recording when a started order started
		 * ({@link #getStartedOn()}, ADR Decision 621).
		 */
		static ActiveDrugOrder named(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, String conceptUuid, Date scheduledStart, Date startedOn) {
			return new ActiveDrugOrder(uuid, display, names, atcCodes, administrationTerms, true,
					conceptUuid, scheduledStart, startedOn);
		}

		private ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, boolean nameKnown) {
			this(uuid, display, names, atcCodes, administrationTerms, nameKnown, null);
		}

		private ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, boolean nameKnown, String conceptUuid) {
			this(uuid, display, names, atcCodes, administrationTerms, nameKnown, conceptUuid, null, null);
		}

		private ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, boolean nameKnown, String conceptUuid, Date scheduledStart,
				Date startedOn) {
			this(uuid, display, names, atcCodes, administrationTerms, nameKnown, conceptUuid, scheduledStart, startedOn,
					null);
		}

		private ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, boolean nameKnown, String conceptUuid, Date scheduledStart,
				Date startedOn, Set<String> conceptNames) {
			this(uuid, display, names, atcCodes, administrationTerms, nameKnown, conceptUuid, scheduledStart, startedOn,
					conceptNames, null);
		}

		private ActiveDrugOrder(String uuid, String display, Set<String> names, Set<String> atcCodes,
				Set<String> administrationTerms, boolean nameKnown, String conceptUuid, Date scheduledStart,
				Date startedOn, Set<String> conceptNames, String prescription) {
			this.prescription = prescription;
			this.conceptNames = conceptNames == null ? Collections.<String> emptySet()
					: Collections.unmodifiableSet(new LinkedHashSet<String>(conceptNames));
			this.scheduledStart = scheduledStart;
			// A start is stated of a STARTED order alone; one that has not started states its scheduled start instead.
			this.startedOn = scheduledStart == null ? startedOn : null;
			this.conceptUuid = conceptUuid;
			this.nameKnown = nameKnown;
			this.administrationTerms = lower(administrationTerms);
			this.uuid = uuid;
			this.display = display;
			this.names = lower(names);
			// Through the outer class's own normalizer, so a per-order code and the same code in the
			// flattened set are the same string — otherwise attributing one to the other silently
			// stops matching.
			this.atcCodes = upper(atcCodes);
		}

		/** @return the {@code Order} uuid, or {@code null} when unknown. */
		public String getUuid() {
			return uuid;
		}

		/** @return the order's display name, as a record renders it — or, since issue #290, the code-only
		 *          stand-in {@link #namedByCodesOnly} builds for an order no name could be read for, which
		 *          is not a name at all. Ask {@link #hasKnownName()} before treating it as one. */
		public String getDisplay() {
			return display;
		}

		/** @return true when {@link #getDisplay()} is a name this order actually carries, false when it
		 *          is the code-only stand-in {@link #namedByCodesOnly} builds. Ask this before letting
		 *          the display DISPLACE a name another source supplied — that is the one decision it
		 *          exists for ({@code DrugSafetyValidator.OrderPartner.nameByOrder}). Using the display
		 *          to label something that has no other name does NOT need this test, and the chip's
		 *          own "as active order &lt;label&gt;" is that case. */
		public boolean hasKnownName() {
			return nameKnown;
		}

		/** @return lowercased names identifying this order — the coded {@code Drug}'s name, the free
		 *          text a clinician typed for a non-coded order ({@code drugNonCoded}, issue #293),
		 *          and the order concept's name, in that rank; {@link #getDisplay()} is the first of
		 *          them for an order the builder names — a caller may supply a display that is not among
		 *          them at all. Empty on the code-only rung {@link #namedByCodesOnly} builds, and possibly
		 *          empty on a caller-built order carrying a real display and no match tokens — ask
		 *          {@link #hasKnownName()} to tell the two apart, never {@code getNames().isEmpty()},
		 *          which is the proxy
		 *          {@code NamelessActiveOrderPartnerTest.aRealDisplayWithNoMatchTokensStillOutranksTheDatasetName}
		 *          exists to rule out. */
		public Set<String> getNames() {
			return names;
		}

		/** @return the uuid of the concept this order was written against, or null when the module could
		 *          not read one — and null on every order built through this class's public
		 *          constructors, which is the ordinary state of a hand-built context. See
		 *          {@link #conceptUuid} for why it is not one of {@link #getNames()}. */
		public String getConceptUuid() {
			return conceptUuid;
		}

		/** @return the uppercased ATC codes THIS order's concept maps to; empty when it maps to none.
		 *          The per-order half of {@link PatientClinicalContext#getActiveDrugAtcCodes()}, which
		 *          stays the union every class arm and {@link DrugReferenceService#findByActiveOrders}
		 *          legitimately wants. */
		public Set<String> getAtcCodes() {
			return atcCodes;
		}

		/**
		 * @return the administration the chart records for this order, normalized the same way its
		 *         {@link #getNames()} are — EVERY name the order's route concept publishes and every
		 *         name its drug's dosage-form concept publishes, either source or both, empty when
		 *         neither is recorded or neither could be read (issue #234).
		 *
		 *         <p>Since issue #413 the dose-form half is also absent for an order whose coded
		 *         {@code Drug} could not be read at all, the form being recorded on that entity — so
		 *         for such an order this is the route's names alone. The site narrowing below still
		 *         narrows on those wherever the route names a site, and declines only where the dose
		 *         form was the order's one way of saying it — the locally applied presentation the
		 *         "Both sources and not one" paragraph below measures against the 3.7.1 route set.
		 *         Nothing recorded is the reading that narrows nothing, the
		 *         same fail-safe direction {@code PatientClinicalContextBuilder.addAdministration}
		 *         states for a failed read of either source.
		 *
		 *         <p>Every name and not the one {@code Concept.getName()} elects, which returns the
		 *         locale-PREFERRED spelling first: on the 3.7.1 reference dictionary that hides the
		 *         formal spelling of the bilateral eye and ear routes and of the only vaginal one.
		 *         {@code PatientClinicalContextBuilder.addConceptNames} is where that is argued.
		 *
		 *         <p>Both sources and not one: measured on the 3.7.1 reference dictionary, its route set
		 *         has 17 members and none of them names the skin, so a locally applied presentation of
		 *         that kind can only reach this module through the dose FORM. Read by
		 *         {@code DrugReference.codesForRecordedAdministration}, which is the one thing that
		 *         decides what a recorded term means; nothing here interprets it.
		 *
		 *         <p>Empty is "nothing is recorded", never "administered nowhere" — the same reading the
		 *         two constructors above give an order built before this field existed, and the reading
		 *         that narrows nothing.
		 */
		public Set<String> getAdministrationTerms() {
			return administrationTerms;
		}

		/**
		 * @return when this order is scheduled to start, for an order that has NOT started, or
		 *         {@code null} for one that has (issue #553). Core's {@code Order.isActive()} — and the
		 *         {@code getActiveOrders} read this list comes from — call an order active from its
		 *         {@code dateActivated} alone, so an order due to start next month is on this list; core's
		 *         {@code Order.isStarted()} is what says it has not started, and its
		 *         {@code getEffectiveStartDate()} is the date. Written in one place,
		 *         {@link PatientClinicalContextBuilder}, off those two calls and never off
		 *         {@code scheduledDate}.
		 *
		 *         <p>Such an order is still SCREENED — it stays on every list an arm reads, so no finding
		 *         about it is lost — but a finding names it as a scheduled order rather than an active one,
		 *         and a finding about it as a drug in play does not state it as a medication she is already
		 *         taking. {@code docs/adr.md} Decision 126 names what the order-driven arms still state and
		 *         the residue the wording does not reach.
		 */
		public Date getScheduledStart() {
			return scheduledStart;
		}

		/**
		 * @return when this order started, for an order that HAS — core's {@code Order.getEffectiveStartDate()},
		 *         where core's {@code Order.isStarted()} answers true — or {@code null} for one that has not, or
		 *         whose start this context was not given (ADR Decision 621). Written in one place,
		 *         {@link PatientClinicalContextBuilder}, off {@code OrderStart.startedOnOf}. A module answer
		 *         naming the order as one of her active medications states it, so an order left unstopped for years
		 *         is not read as one she takes today.
		 */
		public Date getStartedOn() {
			return startedOn;
		}

		/**
		 * @return every name the concept this order was written against publishes, as the dictionary writes it — its
		 *         synonyms and short name as well as the one {@code Concept.getName()} elects, in every locale — or empty
		 *         where none could be read, and on every order built through this class's public constructors (ADR
		 *         Decision 623). Written in one place, {@link PatientClinicalContextBuilder}.
		 *
		 *         <p>Read only to tell whether a QUESTION names this order — the demo dictionary files "Rifafour" and "RHEZ"
		 *         under "Rifampicin isoniazid pyrazinamide and ethambutol", and a clinician asks by either. Deliberately NOT
		 *         one of {@link #getNames()}: that set is matched against chart prose and decides which reference entries an
		 *         order reaches ({@code DrugReferenceService.findImpliedByDrugName}), which is the change to drug matching
		 *         {@code PatientClinicalContextBuilder.addConceptNames} declines to make.
		 */
		public Set<String> getConceptNames() {
			return conceptNames;
		}

		/** This order, carrying {@code conceptNames} as {@link #getConceptNames()} (ADR Decision 623). */
		ActiveDrugOrder withConceptNames(Set<String> conceptNames) {
			return new ActiveDrugOrder(uuid, display, names, atcCodes, administrationTerms, nameKnown, conceptUuid,
					scheduledStart, startedOn, conceptNames, prescription);
		}

		/**
		 * @return which PRESCRIPTION this order is (ADR Decision 663): the uuid of the first of her active orders this one
		 *         repeats — this order's own uuid where it repeats none — or null where it was not read, which is every
		 *         order built through this class's public constructors. Written in one place,
		 *         {@link PatientClinicalContextBuilder}{@code .stampPrescriptions}, whose javadoc says what a repeat is: one
		 *         orderable by core's own {@code Order.hasSameOrderableAs}, one care setting, one order type and one
		 *         regimen.
		 *
		 *         <p>Two active orders sharing it are one prescription written again — a repeat order whose predecessor was
		 *         never stopped, as the public demo's seed writes one at each visit — and not two in force. Core refuses a
		 *         second active order of one orderable in one care setting, of the default drug order type and with an
		 *         overlapping schedule, unless the client declares it parallel ({@code OrderServiceImpl.saveOrder},
		 *         "Order.cannot.have.more.than.one"), so such pairs come from data written around that rule. A declared
		 *         parallel order is not recorded as one, which is why the regimen must match too. Null is not a prescription
		 *         shared with anything: an order whose prescription was not read is its own.
		 */
		public String getPrescription() {
			return prescription;
		}

		/** This order, carrying {@code prescription} as {@link #getPrescription()} (ADR Decision 663). */
		ActiveDrugOrder withPrescription(String prescription) {
			return new ActiveDrugOrder(uuid, display, names, atcCodes, administrationTerms, nameKnown, conceptUuid,
					scheduledStart, startedOn, conceptNames, prescription);
		}

		/** @return whether this order has started, which is every order {@link #getScheduledStart()}
		 *          states no date for */
		public boolean hasStarted() {
			return scheduledStart == null;
		}

		/**
		 * @return true when {@code lowercasedText} names this order — the fallback for matching an
		 *         order against chart record text when the uuids do not line up. Matched on word
		 *         boundaries, not by plain containment: a short order name ({@code ASA}) otherwise
		 *         reads as named by an unrelated word ({@code Nasal}), which silently suppresses both
		 *         the injection and the WARN and so hides the discrepancy instead of leaving it
		 *         unrepaired.
		 *
		 *         <p>Uses {@link DrugReference#containsWord} (symmetric boundaries) rather than its
		 *         sibling {@code matchesOrderName} (left boundary plus up to two trailing inflection
		 *         letters), because the roles here are the other way round from that one's: it asks
		 *         whether a rule token names the drug in a single order DISPLAY name, whereas this
		 *         asks whether an order name appears in querystore's rendered record PROSE — and
		 *         prose is what the symmetric rule is for. The tail tolerance also runs the wrong way
		 *         for this check: leniency here means deciding an order IS substantiated, which
		 *         suppresses the repair and the WARN together, so the stricter rule is the safe
		 *         direction. See {@code matchesOrderName}'s javadoc for why one matcher cannot serve
		 *         both.
		 *
		 *         <p><b>Both sides in ONE normal form (issue #293).</b> These names had their whitespace
		 *         runs collapsed on the way in ({@code PatientClinicalContextBuilder.addRaw}), and the
		 *         haystack is querystore's verbatim record prose, which renders a recorded value as it
		 *         was typed — so a name a clinician spaced irregularly would otherwise fail to be found
		 *         inside the record that renders that very value, and the order would be reported
		 *         unrepresented against a chart that plainly carries it. Measured: the name
		 *         {@code "warfarin  5mg"} collapses to {@code "warfarin 5mg"} and is not found in
		 *         {@code "drug order: warfarin  5mg, 1 tablet daily"} without this. Collapsed here rather
		 *         than inside {@link DrugReference#containsWord}, which several arms share and whose
		 *         haystacks are not all prose. Through {@link DrugReference#collapseWhitespace}, which is
		 *         the ONE definition of that form — the needle side goes through the same method — so the
		 *         two sides cannot come apart the way two local copies of it could. One pass over the
		 *         drug-order text per active order; the operation is idempotent, so a caller that has
		 *         already normalized loses nothing.
		 */
		public boolean namedIn(String lowercasedText) {
			if (lowercasedText == null || lowercasedText.isEmpty()) {
				return false;
			}
			String haystack = DrugReference.collapseWhitespace(lowercasedText);
			for (String name : names) {
				if (DrugReference.containsWord(haystack, name)) {
					return true;
				}
			}
			return false;
		}

		/**
		 * The uuids of {@code orders}, in order — the identifier a LOG line may carry about a
		 * patient's active orders, and the one a maintainer acts on.
		 *
		 * <p><b>Why a named method rather than the list itself.</b> {@link #toString()} renders an
		 * order as its DISPLAY name beside the uuid — right for a debugger and for an assertion
		 * message, wrong for the server log, where a name says what the patient is prescribed to a
		 * reader holding no chart privilege. Passing the orders straight to {@code log.warn} is what
		 * wrote them there (issue #439) and nothing at the call site said so, so the log-safe
		 * rendering is spelled here, beside the one it must not use. → ADR Decision 102.
		 */
		public static List<String> uuidsOf(Collection<ActiveDrugOrder> orders) {
			List<String> uuids = new ArrayList<String>();
			if (orders == null) {
				return uuids;
			}
			for (ActiveDrugOrder order : orders) {
				uuids.add(order == null ? null : order.getUuid());
			}
			return uuids;
		}

		@Override
		public String toString() {
			return display + " [" + uuid + "]";
		}
	}
}
