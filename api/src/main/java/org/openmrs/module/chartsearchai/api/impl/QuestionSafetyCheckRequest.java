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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.DrugReferenceService;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.SafetyCheckRequest;

/**
 * The request a clinician's question makes of the drug-safety check (ADR Decision 826). Each answer is
 * the reading of the question the check used to make itself, moved here unchanged: the same grammar
 * ({@link QueryScopeRouter}, {@link UnrecognisedDrugName} and the question readers of
 * {@link DrugReferenceInjector}), the same arguments and the same null handling.
 *
 * <p>Made once per pass by the maker {@link #reading} gives chartsearchai's callers of the check, which
 * hands it to the check in place of the question (ADR Decision 837). The pass makes it after it has resolved
 * her active orders and given her context their reference names: {@link #namedDrugs()} resolves the question's drugs
 * against those orders, and {@link #companionsOfTheNamedDrug()}, {@link #combinationProductAskedOf()}
 * and {@link #screensHerOrdersAgainstEachOther()} read that context. Every answer but
 * {@link #namedDrugs()} is computed when the check first asks for it, and every one but
 * {@link #subjectText()}, a lowercasing, is then held. So a pass reads each part of the question once,
 * and a pass that never reaches an arm never reads that arm's part.
 * A per-pass object, never a field of the validator, for issue #172's reason: the validator is a Spring
 * singleton.
 */
public final class QuestionSafetyCheckRequest implements SafetyCheckRequest {

	private final String question;

	private final DrugReferenceService service;

	private final List<DrugReference> orderEntries;

	private final PatientClinicalContext context;

	private final Set<DrugReference> questionDrugs;

	private List<DrugReference> companions;

	private Boolean proposes;

	private List<DrugReference> listed;

	private boolean productRead;

	private Set<Object> product;

	private Boolean allergicToOneThing;

	private Boolean coversActiveOrders;

	private Boolean coversAllergyRecords;

	private Boolean coversConditionRecords;

	private Boolean screensHerOrders;

	private Boolean groupOfHers;

	private Boolean onlyInteractions;

	private Boolean drugsTogether;

	/**
	 * @param question the clinician's question, or null from a caller that has none
	 * @param service the reference data the question's drugs are resolved against
	 * @param orderEntries her active orders resolved to their reference entries, the pass's own
	 * @param context her context with those entries' reference names, the pass's own
	 */
	QuestionSafetyCheckRequest(String question, DrugReferenceService service, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		this.question = question;
		this.service = service;
		this.orderEntries = orderEntries;
		this.context = context;
		// The question's own words too, which no entry carries as a name: "alcohol" (ADR Decision 268).
		this.questionDrugs = Collections.unmodifiableSet(
			new LinkedHashSet<DrugReference>(QuestionSubstanceTerms.findImpliedByQuestion(service, question, orderEntries)));
	}

	/**
	 * The maker that reads {@code question} into the request, for a caller of the check to hand it in place of the
	 * question (ADR Decision 837).
	 *
	 * @param question the clinician's question, or null from a caller that has none
	 */
	public static SafetyCheckRequest.Maker reading(String question) {
		return (references, orderEntries, context) -> new QuestionSafetyCheckRequest(question, references, orderEntries,
				context);
	}

	@Override
	public Set<DrugReference> namedDrugs() {
		return questionDrugs;
	}

	@Override
	public List<DrugReference> companionsOfTheNamedDrug() {
		if (companions == null) {
			companions = DrugReferenceInjector.companionsOfHerOwn(service, question,
				new ArrayList<DrugReference>(questionDrugs), orderEntries, context);
		}
		return companions;
	}

	@Override
	public boolean proposesTheNamedDrugs() {
		if (proposes == null) {
			proposes = DrugReferenceInjector.questionProposes(question, new ArrayList<DrugReference>(questionDrugs));
		}
		return proposes;
	}

	@Override
	public List<DrugReference> namedDrugsListedAsHers() {
		if (listed == null) {
			listed = DrugReferenceInjector.listedBeforeTheProposal(question, new ArrayList<DrugReference>(questionDrugs));
		}
		return listed;
	}

	@Override
	public Set<Object> combinationProductAskedOf() {
		if (!productRead) {
			product = DrugReferenceInjector.productAskedSafeWithHerMedications(question,
				new ArrayList<DrugReference>(questionDrugs), context);
			productRead = true;
		}
		return product;
	}

	@Override
	public boolean asksWhetherAllergicToOneThing() {
		if (allergicToOneThing == null) {
			allergicToOneThing = question != null && QueryScopeRouter.asksWhetherAllergicToOneNamedThing(question);
		}
		return allergicToOneThing;
	}

	@Override
	public String subjectText() {
		return question != null && !question.trim().isEmpty() ? question.toLowerCase(Locale.ROOT) : null;
	}

	@Override
	public boolean coversHerActiveOrders() {
		if (coversActiveOrders == null) {
			// A choice of drug asked of the module is about her medications whatever word names the drugs — "painkiller"
			// is no medication cue (ADR Decision 293).
			coversActiveOrders = QueryScopeRouter.asksAboutMedications(question)
					|| QueryScopeRouter.asksWhichDrugToGiveHer(question)
					// And any screen of her medications, in whatever words — "her treatment" (ADR Decision 417).
					|| QueryScopeRouter.asksOnlyToScreenHerMedications(question)
					// And about a drug named as hers, by whatever name — her own order, a brand the data does not carry
					// (ADR Decision 374).
					|| question != null && QueryScopeRouter.asksAboutADrugNamedAsHersByAnyName(question);
		}
		return coversActiveOrders;
	}

	@Override
	public boolean coversHerAllergyRecords() {
		if (coversAllergyRecords == null) {
			// Not her whole allergy list where the question names the one thing it asks whether she is allergic to: a
			// recorded allergy is then what it is about only where the question names it (ADR Decision 386).
			coversAllergyRecords = QueryScopeRouter.asksAboutAllergies(question)
					&& !QueryScopeRouter.asksWhetherAllergicToOneNamedThing(question);
		}
		return coversAllergyRecords;
	}

	@Override
	public boolean coversHerConditionRecords() {
		if (coversConditionRecords == null) {
			coversConditionRecords = QueryScopeRouter.asksAboutConditions(question);
		}
		return coversConditionRecords;
	}

	@Override
	public boolean screensHerOrdersAgainstEachOther() {
		if (screensHerOrders == null) {
			screensHerOrders = screensHerOrders(question, questionDrugs, context, service);
		}
		return screensHerOrders;
	}

	@Override
	public boolean asksOfAGroupOfHers() {
		if (groupOfHers == null) {
			groupOfHers = question != null && service != null && DrugReferenceInjector.screensAGroupOfHers(question, service);
		}
		return groupOfHers;
	}

	@Override
	public boolean asksOnlyAboutHerInteractions() {
		if (onlyInteractions == null) {
			onlyInteractions = QueryScopeRouter.asksOnlyAboutInteractions(question)
					&& QueryScopeRouter.isInteractionScreening(question);
		}
		return onlyInteractions;
	}

	@Override
	public boolean asksWhetherToGiveTheNamedDrugsTogether() {
		if (drugsTogether == null) {
			drugsTogether = QueryScopeRouter.asksWhetherToGiveDrugsTogether(
				DrugReferenceInjector.wordsBesideItsNames(question, new ArrayList<DrugReference>(questionDrugs)));
		}
		return drugsTogether;
	}

	/**
	 * Whether the screening arm screens her orders against each other for {@code question} — the ONE answer to that
	 * question, which the injector's statement that the screen related nothing asks too (ADR Decision 416): the two
	 * disagreed, and "Are there any issues with her treatment?" was answered "No interactions were found among this
	 * patient's active medications" by a screen that never ran. A question naming no drug that asks to be screened, unless a
	 * word stands in a drug's place — a drug's name the data does not carry — where the question is about that drug; and
	 * where the question names one or two of her orders by their own names, which the reference data does not carry, the
	 * screen is what relates them (ADR Decisions 265, 273, 382).
	 */
	static boolean screensHerOrders(String question, Collection<DrugReference> questionDrugs, PatientClinicalContext context,
			DrugReferenceService service) {
		if (!questionDrugs.isEmpty()) {
			return false;
		}
		// Never for a question naming a group of hers the module does not answer over that group: what it asks of — a class
		// proposed beside them, food, their record — is no pair of all her medications (ADR Decision 637).
		if (service != null && DrugReferenceInjector.namesAGroupOfHersNotAskedOf(question, service.getCrossReactivityGroups())) {
			return false;
		}
		boolean wordInADrugsPlace = UnrecognisedDrugName.namesAWordInADrugsPlace(question);
		boolean oneOfHerOrdersByName = wordInADrugsPlace
				&& DrugReferenceInjector.asksAboutOneOfHerOrdersByName(question, context, service) != null;
		// Two words in a two-drug question's drug places stand in them too (ADR Decision 382): where they are two of her
		// orders by their own names, the screen is still what relates them.
		boolean twoOfHerOrdersByName = DrugReferenceInjector.asksAboutTwoOfHerOrdersByName(question, context, service);
		// And a question of the interactions of a group of her medications named by a class, "Do his statins interact with
		// anything?", whose class word neither the router's screen shapes nor its cues know as hers, nor is a word in a
		// drug's place: it is answered over the screen's findings among that group (ADR Decision 631).
		// Only where the module answers it over that group, from the findings of her read chart.
		boolean aGroupOfHersAsked = service != null && context != null && context.chartReadForSafety()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& DrugReferenceInjector.screensAGroupOfHers(question, service);
		return (QueryScopeRouter.isInteractionScreening(question) || twoOfHerOrdersByName || oneOfHerOrdersByName
				|| aGroupOfHersAsked) && (oneOfHerOrdersByName || twoOfHerOrdersByName || !wordInADrugsPlace || aGroupOfHersAsked);
	}
}
