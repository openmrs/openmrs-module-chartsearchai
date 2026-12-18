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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openmrs.module.chartsearchai.reference.DrugReference;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;

/**
 * A word standing where a question names the drug it asks about, which the interaction data does not recognise — and
 * the names it does carry that the word is closest to (ADR Decision 183).
 *
 * <p><b>The defect.</b> <em>"Can I give her rifampcin?"</em> resolved no drug, so no check ran; the model answered
 * <em>"The records do not address Rifampicin."</em>, and the post-answer pass, reading the model's corrected spelling,
 * raised a Major Rifampicin chip beside an answer saying the records did not address it. <em>"Can I give her
 * tenofovir?"</em> resolved nothing either — the data carries <em>Tenofovir disoproxil</em> and <em>Tenofovir
 * alafenamide</em>, two substances — and was answered <em>"The records do not address tenofovir."</em>, which reads as
 * nothing to worry about.
 *
 * <p><b>Never a guess.</b> Nothing here puts a drug in play: a wrong guess would screen the wrong drug, silently. The
 * statement says no check ran and names what the data carries, and the clinician asks again by that name.
 *
 * <p><b>Which word.</b> The question must fit one of the closed grammars that name a drug's place —
 * {@code QueryScopeRouter.asksWhetherToGiveADrug} or {@code asksWhetherADrugInteractsWithHerMedications} — with the word
 * (one or two of them) in that place, so a question naming no drug is never said to name an unrecognised one. Words that
 * are not names ("this drug", "it") are refused.
 *
 * <p><b>Which suggestions.</b> Of the names the data carries — every entry's name and aliases, folded — those the word
 * is the first word of (<em>insulin</em> → its forms; <em>tenofovir</em> is a question's name for its two since ADR
 * Decision 284, and never reaches here), else, for a word of six letters or more (ADR Decision 439), single-word
 * names within one edit of it (two for a word of eight letters or more; <em>rifampcin</em> → Rifampicin), one per substance, by the row that names it —
 * and only of a substance the data classifies as a medicine (ADR Decision 435).
 */
final class UnrecognisedDrugName {

	/** Words that stand in a drug's place without naming one. */
	private static final Set<String> NOT_A_NAME = new HashSet<String>(Arrays.asList("this", "that", "these", "those",
		"the", "a", "an", "it", "them", "drug", "drugs", "medication", "medications", "medicine", "medicines", "something",
		"anything", "everything", "nothing", "another", "other", "same", "new", "one", "some", "any", "more", "her", "his",
		"their", "him", "you",
		"she", "all", "too", "now", "two", "pain", "help", "food", "water", "fluids", "oxygen", "blood",
		// the verbs giving or stopping a drug, which "Give fluconazole?" put in a bare pair's first place (ADR Decision 502)
		"give", "start", "prescribe", "administer", "add", "use", "go", "ahead", "stop", "hold", "continue", "switch",
		"swap",
		// and what a question asks of a drug: "Fluconazole - red flags?" (ADR Decision 521)
		"red", "flag", "flags", "warning", "warnings",
		// and an order-entry note's words: "Order fluconazole?", "Add fluconazole to her list?" (ADR Decision 531)
		"order", "rx", "list", "proceed", "indicated", "objection", "right", "shall", "put",
		// and what of her a drug would act on: "Will fluconazole interfere with her sleep?", whose "sleep" begins a brand's
		// name (ADR Decision 535)
		"sleep", "appetite", "mood", "memory", "energy", "concentration", "libido", "weight", "breathing", "vision",
		"hearing", "balance", "skin", "heart", "liver", "kidney", "kidneys", "stomach", "bowels", "periods", "period",
		"cycle", "pregnancy", "baby", "breastfeeding", "contraception", "labs", "results", "bp", "pressure",
		// and her pregnancy or breastfeeding asked as her state: "Can she get pregnant?" (ADR Decision 550)
		"pregnant", "breastfeed", "lactating", "lactation", "conceive", "nursing",
		// and a screen's: "Screen fluconazole" (ADR Decision 536)
		"screen", "screening",
		// and a question word, or a dose asked of the drug: "Can I give her mebendazole for worms and what dose?" (ADR
		// Decision 603)
		"how", "what", "which", "when", "why", "who", "whether", "dose", "doses", "dosage", "dosing"));

	private static final int MAX_SUGGESTIONS = 4;

	/** The words naming what follows as the patient's own: "his ARVs", "their tablets" (ADR Decision 250). "Her" is one
	 *  too, except as the patient a verb of {@link #GIVING} gives to — "give her penicillin". */
	private static final Set<String> POSSESSIVES = new HashSet<String>(Arrays.asList("his", "their", "patient's"));

	private static final Set<String> GIVING = new HashSet<String>(Arrays.asList("give", "start", "prescribe", "administer",
		"add", "offer", "put", "get"));

	private final String word;

	private final List<String> suggestions;

	/** Whether the word stands in a switch's place (ADR Decision 261): no pair was the question, so no pair is named. */
	private final boolean inASwitch;

	/** Whether the question called the word hers while none of her orders carries it (ADR Decision 308). */
	private final boolean namedAsHersButNoOrder;

	private UnrecognisedDrugName(String word, List<String> suggestions) {
		this(word, suggestions, false);
	}

	private UnrecognisedDrugName(String word, List<String> suggestions, boolean inASwitch) {
		this(word, suggestions, inASwitch, false);
	}

	private UnrecognisedDrugName(String word, List<String> suggestions, boolean inASwitch, boolean namedAsHersButNoOrder) {
		this.word = word;
		this.suggestions = suggestions;
		this.inASwitch = inASwitch;
		this.namedAsHersButNoOrder = namedAsHersButNoOrder;
	}

	/**
	 * @return the unrecognised word standing in {@code question}'s drug place, with its suggestions, or {@code null}
	 *         where the question names no drug's place or names it with something that is not a name. The caller asks
	 *         this only where the question resolved no drug.
	 */
	static UnrecognisedDrugName in(String question, List<DrugReference> entries) {
		String word = wordInADrugsPlace(question);
		if (word == null) {
			// Or two words in a two-drug question's drug places, neither recognised (ADR Decision 382).
			UnrecognisedDrugName two = twoIn(question, entries);
			if (two != null) {
				return two;
			}
			// Or the word the residual reading alone puts in a drug's place — "fluconazol ok?" — where the data finds a near
			// name for it; never one it finds none for, which "Diet ok?" would carry an unchecked statement for (ADR Decision
			// 526).
			String residual = oneThingInADrugsPlace(question);
			if (residual == null || toEatOrDrink(question, residual)) {
				return null;
			}
			List<String> near = suggestionsFor(residual, entries);
			return near.isEmpty() ? null : new UnrecognisedDrugName(asWritten(residual, question), near);
		}
		// "Is her potassium ok?" asks of her result, which her chart answers (ADR Decision 482).
		if (aResultNamedAsHers(QueryScopeRouter.words(question), word)) {
			return null;
		}
		// Something she would eat or drink is offered no drug's name: "Can she drink milk?" is no misspelled milk thistle
		// (ADR Decision 390).
		List<String> suggestions = toEatOrDrink(question, word) ? new ArrayList<String>() : suggestionsFor(word, entries);
		// A word no medicine is near, before a form the shapes read past, is named with it: "green tea" and not "green" (ADR
		// Decision 438). A misspelt medicine before one — "fluconazle cream" — keeps its own word and its suggestion.
		if (suggestions.isEmpty()) {
			String form = QueryScopeRouter.statedForm(QueryScopeRouter.words(
					(" " + question.toLowerCase(java.util.Locale.ROOT) + " ").replaceFirst("(?<=[^\\p{L}])" + java.util.regex.Pattern
							.quote(word) + "(?=[^\\p{L}])", " " + QueryScopeRouter.DRUG_NAME + " ")));
			if (form != null && (" " + String.join(" ", QueryScopeRouter.words(question)) + " ").contains(" " + word + " " + form
					+ " ")) {
				word = word + " " + form;
			}
		}
		UnrecognisedDrugName name = new UnrecognisedDrugName(asWritten(word, question), suggestions);
		name.inAStop = QueryScopeRouter.asksWhetherToStopHerDrug(QueryScopeRouter.words(
				(" " + question.toLowerCase(java.util.Locale.ROOT) + " ").replaceFirst("(?<=[^\\p{L}])" + java.util.regex.Pattern
						.quote(word) + "(?=[^\\p{L}])", " " + QueryScopeRouter.DRUG_NAME + " ")));
		// Named as hers — "his klarizom" — the question says she takes it, and none of her orders is named so (ADR Decision
		// 374), as Decision 308 says it beside a drug.
		name.namedAsHersAlone = QueryScopeRouter.asksAboutHerNamedDrug(QueryScopeRouter.words(
				(" " + question.toLowerCase(java.util.Locale.ROOT) + " ").replaceFirst("(?<=[^\\p{L}])" + java.util.regex.Pattern
						.quote(word) + "(?=[^\\p{L}])", " " + QueryScopeRouter.DRUG_NAME + " ")));
		return name;
	}

	/** Whether {@code word} is a result her chart measures ({@code QueryScopeRouter.namesHerResult}) named as hers — after
	 *  "her", "his" or "their", never after a verb of {@link #GIVING} that gives it her (ADR Decision 482). Only named as
	 *  hers: "give her potassium" proposes the drug. */
	private static boolean aResultNamedAsHers(List<String> words, String word) {
		if (!QueryScopeRouter.namesHerResult(word)) {
			return false;
		}
		int at = words.indexOf(word);
		return at > 0 && ("her".equals(words.get(at - 1)) || "his".equals(words.get(at - 1)) || "their".equals(words.get(at - 1)))
				&& (at < 2 || !GIVING.contains(words.get(at - 2)));
	}

	/** The second word, where two stand in a two-drug question's drug places and the data recognises neither (ADR Decision
	 *  382); {@code null} for one. */
	private String second;

	private List<String> secondSuggestions = new ArrayList<String>();

	/** Whether either of two such words is named as hers — "his klarizom" (ADR Decision 382). */
	private boolean eitherNamedAsHers;

	/** The two words standing in a two-drug question's drug places, or {@code null} (ADR Decision 382). */
	private static UnrecognisedDrugName twoIn(String question, List<DrugReference> entries) {
		int[] at = twoWordsInDrugsPlaces(QueryScopeRouter.words(question));
		if (at == null) {
			return null;
		}
		List<String> words = QueryScopeRouter.words(question);
		String first = String.join(" ", words.subList(at[0], at[0] + at[1]));
		String other = String.join(" ", words.subList(at[2], at[2] + at[3]));
		UnrecognisedDrugName name = new UnrecognisedDrugName(asWritten(first, question), suggestionsFor(first, entries));
		name.second = asWritten(other, question);
		name.secondSuggestions = suggestionsFor(other, entries);
		name.eitherNamedAsHers = namedAsHers(words, at[0]) || namedAsHers(words, at[2]);
		return name;
	}

	/**
	 * Where two spans of one or two words stand in the drug places of a two-drug question — whether the two interact, are
	 * safe together, or one changes the other — as {start, length, start, length}, or {@code null}: each a name, neither a
	 * group of her medications nor her allergies (ADR Decision 382). The question resolved no drug, so neither is one the
	 * data recognises.
	 */
	private static int[] twoWordsInDrugsPlaces(List<String> words) {
		// One-word names before two-word ones, as wordInADrugsPlace reads one, so "his klarizom" is never a name.
		for (int la = 1; la <= 2; la++) {
			for (int lb = 1; lb <= 2; lb++) {
				for (int a = 0; a + la <= words.size(); a++) {
					for (int b = a + la + 1; b + lb <= words.size(); b++) {
						List<String> one = words.subList(a, a + la);
						List<String> two = words.subList(b, b + lb);
						if (!isADrugsName(one) || !isADrugsName(two)) {
							continue;
						}
						List<String> marked = new ArrayList<String>(words.subList(0, a));
						marked.add(QueryScopeRouter.DRUG_NAME);
						marked.addAll(words.subList(a + la, b));
						marked.add(QueryScopeRouter.DRUG_NAME);
						marked.addAll(words.subList(b + lb, words.size()));
						if (QueryScopeRouter.asksAboutTwoDrugsTogether(marked) || QueryScopeRouter.asksWhetherTwoDrugsInteract(marked)
								|| QueryScopeRouter.asksWhetherOneDrugChangesTheOther(marked)) {
							return new int[] { a, la, b, lb };
						}
					}
				}
			}
		}
		return null;
	}

	/** Whether {@code span} may be a drug's name standing in a two-drug question: a name, no possessive, and neither a group
	 *  of her medications nor her allergies (ADR Decision 382). */
	private static boolean isADrugsName(List<String> span) {
		String joined = String.join(" ", span);
		for (String w : span) {
			if (POSSESSIVES.contains(w) || "her".equals(w)) {
				return false;
			}
		}
		return isAName(span) && !joined.contains("allerg") && !QueryScopeRouter.namesAMedicationGroup(joined);
	}

	/** The verbs that make the word in a drug's place something she would eat or drink (ADR Decision 390). */
	private static final Set<String> EATING_OR_DRINKING = new HashSet<String>(Arrays.asList("eat", "eats", "eating", "drink",
		"drinks", "drinking"));

	/** Whether {@code question} has her eat or drink {@code word} — the word follows one of {@link #EATING_OR_DRINKING},
	 *  an article or "some" between them at most (ADR Decision 390). */
	private static boolean toEatOrDrink(String question, String word) {
		List<String> words = QueryScopeRouter.words(question);
		List<String> named = QueryScopeRouter.words(word);
		for (int i = 0; i + named.size() <= words.size(); i++) {
			if (!words.subList(i, i + named.size()).equals(named)) {
				continue;
			}
			int before = i - 1;
			while (before >= 0 && Arrays.asList("a", "an", "some", "any").contains(words.get(before))) {
				before--;
			}
			if (before >= 0 && EATING_OR_DRINKING.contains(words.get(before))) {
				return true;
			}
		}
		return false;
	}

	/** Whether the word stands in the place of a drug the question asks whether to stop (ADR Decision 335): what was not
	 *  done is a stop of an order none of hers is named for, not an interaction check. */
	private boolean inAStop;

	/** Whether the question names the word as hers, where it stands alone in a drug's place (ADR Decision 374). */
	private boolean namedAsHersAlone;

	/** Whether the question proposes giving the drug it names together with the word (ADR Decision 602). */
	private boolean proposedTogether;

	/**
	 * @return the unrecognised word standing in the OTHER drug's place of a two-drug question whose one drug the data does
	 *         recognise — {@code questionDrugs}, one substance — with its suggestions, or {@code null} where no two-drug shape
	 *         puts a word there, or the word is no name (ADR Decision 250). <em>"Is penicillin safe with her
	 *         methotrexate?"</em>: the data names no drug "penicillin", so the pair was never checked, and the model answered
	 *         "The records do not address …" beside a Major rating for every penicillin it carries.
	 */
	static UnrecognisedDrugName besideANamedDrug(String question, List<DrugReference> questionDrugs,
			List<DrugReference> entries, PatientClinicalContext context) {
		List<String> words = DrugReferenceInjector.wordsBesideItsNames(question, questionDrugs);
		for (int length = 1; length <= 2; length++) {
			for (int i = 0; i + length <= words.size(); i++) {
				List<String> span = words.subList(i, i + length);
				if (span.contains(QueryScopeRouter.DRUG_NAME)) {
					continue;
				}
				List<String> marked = new ArrayList<String>(words.subList(0, i));
				marked.add(QueryScopeRouter.DRUG_NAME);
				marked.addAll(words.subList(i + length, words.size()));
				// A switch to or from it too (ADR Decision 261): "Can I replace her stavudine with tenofovir?".
				boolean inASwitch = QueryScopeRouter.asksWhetherToSwitchADrug(marked)
						|| QueryScopeRouter.asksWhetherToGiveADrugInsteadOfAnother(marked);
				if (!inASwitch && !QueryScopeRouter.asksAboutTwoDrugsTogether(marked)
						&& !QueryScopeRouter.asksWhetherTwoDrugsInteract(marked)
						&& !QueryScopeRouter.asksWhetherOneDrugChangesTheOther(marked)) {
					continue;
				}
				String word = String.join(" ", span);
				// A word one of the named drug's own names carries — a combination name — is no drug apart from it: the
				// question may be naming that combination, which the module cannot tell, so the model answers. A word one of
				// her active orders' names carries is her drug, checked through the order: "Is warfarin safe with her
				// cotrimoxazole?" of a patient on "Cotrimoxazole 960mg" was checked, whatever the data calls it.
				// And a word the question names as hers — "her ARVs" — is something she takes, all of which was checked.
				// A group named as hers — "her ARVs" — was checked as her orders; a NAME called hers that none of her read orders
				// carries — "his klarizom" of a patient on no Klarizom — was checked as nothing, and is said so (ADR Decision 308).
				boolean hers = namedAsHers(words, i);
				// "Her allergies" is her allergy list, never a drug's name (ADR Decision 327).
				if (word.contains("allerg")) {
					return null;
				}
				// A group proposed beside it is in that place, its words of medication no words of the question: "Does his
				// fluconazole interact with TB drugs?" of a patient on none (ADR Decision 645).
				boolean groupProposed = !hers && QueryScopeRouter.namesAMedicationGroup(word) && aGroupProposed(words, i, span);
				if (!groupProposed && (!isAName(span) || carriesAWordOfTheQuestion(span, question)) || namedByOneOf(questionDrugs, word)
						|| namesOneOfHerOrders(context, word)
						|| hers && (QueryScopeRouter.namesAMedicationGroup(word) || context == null
								|| !context.activeDrugOrdersRead())) {
					return null;
				}
				UnrecognisedDrugName beside = new UnrecognisedDrugName(asWritten(word, question), suggestionsFor(word, entries),
						inASwitch, hers);
				// Nor the reason or effect a question asks of what its drug does to her, where no drug is near the word:
				// "Should I hold her aspirin due to her nosebleeds?" is her nosebleeds, never an order of hers named so, and
				// "None of this patient's active orders is named "nosebleeds"" answered nothing asked (ADR Decision 614). A
				// misspelt drug in that place — "… because of her warfrin" — is near a name, and is still said to be unchecked.
				if (!beside.hasSuggestions() && QueryScopeRouter.asksWhatADrugDoesToHer(words)) {
					return null;
				}
				// Fail-closed: never where the question also says what the drug is for, which this answer would leave unsaid.
				beside.proposedTogether = !inASwitch && QueryScopeRouter.asksWhetherToGiveDrugsTogether(marked)
						&& !marked.contains("for");
				return beside;
			}
		}
		return null;
	}

	/**
	 * @return whether the question proposes giving the drug it names together with this word — "Can I give him fluconazole
	 *         with his klarizom?" — so that drug's proposal is answerable apart from the word (ADR Decision 602)
	 */
	boolean proposedTogether() {
		return proposedTogether;
	}

	/**
	 * Whether {@code span} carries a word the wording rules know around a drug (ADR Decision 537), so is no name standing
	 * beside the named drug: "Fluconazole PO ok?" put "PO ok" there, "She was started on fluconazole today - issues?" "was
	 * started", and Decision 479 withheld every chip beside them. A name the question writes with a hyphen is one word,
	 * whatever its parts: "co-zorblatine" is no "co".
	 */
	private static boolean carriesAWordOfTheQuestion(List<String> span, String question) {
		if (span.size() > 1 && question.toLowerCase().contains(String.join("-", span))) {
			return false;
		}
		for (String w : span) {
			if (QueryScopeRouter.isAWordOfTheQuestion(w)) {
				return true;
			}
		}
		return false;
	}

	/** Whether the data finds a near name for the word — or, of two, for either (ADR Decision 384): a word it finds none for
	 *  may be no drug at all ("oranges"), and the question takes the chart answer, this statement after it — or whether a
	 *  name of one of her orders is near it (ADR Decision 623). */
	boolean hasSuggestions() {
		return !suggestions.isEmpty() || !secondSuggestions.isEmpty() || !herOrdersNear.isEmpty();
	}

	/** Her orders a name of which the word is near, each as {@link #offerHerOrdersNear} words it (ADR Decision 623). */
	private final List<String> herOrdersNear = new ArrayList<String>();

	/**
	 * Where the data finds no near name for the one word, the names of her started orders — their own, or another their
	 * concept publishes — within an edit of it, each offered with the order it names: <em>"Did you mean RHEZ, this
	 * patient's active order Rifampicin isoniazid pyrazinamide and ethambutol?"</em> (ADR Decision 623). On the demo replica
	 * "Can I give him RHZE?" of a patient on that order, short name RHEZ, went to the model as a word near no drug, and the
	 * model answered "No — the records do not address the safety of giving RHZE": a "No" of a drug he already takes.
	 *
	 * <p>Her orders' few names, not the data's thousands, so a word of four letters is read for a misspelling here where
	 * {@link #suggestionsFor} waits for six (ADR Decision 439): one edit of a four-letter word reaches many of the data's
	 * names, and rarely one of hers. Never a guess either: no check runs, and the clinician asks again by the name.
	 */
	void offerHerOrdersNear(PatientClinicalContext context, String question) {
		if (context == null || second != null || hasSuggestions() || toEatOrDrink(question, word)) {
			return;
		}
		String w = DrugReference.foldedLower(word).trim();
		if (w.length() < 4 || w.indexOf(' ') >= 0) {
			return;
		}
		int most = w.length() >= 8 ? 2 : 1;
		Map<String, String> near = new LinkedHashMap<String, String>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			if (!order.hasStarted() || !order.hasKnownName() || order.getDisplay() == null) {
				continue;
			}
			for (String name : herNamesFor(order)) {
				String n = name == null ? "" : DrugReference.foldedLower(name).trim();
				if (n.length() < 4 || n.indexOf(' ') >= 0) {
					continue;
				}
				int distance = editDistance(w, n);
				if (distance > 0 && distance <= most) {
					String asWritten = conceptNameAsWritten(order, n);
					near.putIfAbsent(asWritten + "\n" + order.getDisplay().trim(),
						asWritten + ", this patient's active order " + order.getDisplay().trim());
				}
			}
		}
		for (String offered : near.values()) {
			if (herOrdersNear.size() < MAX_SUGGESTIONS) {
				herOrdersNear.add(offered);
			}
		}
	}

	/** The name of {@code order} folding to {@code folded}, as the dictionary or the order writes it. */
	private static String conceptNameAsWritten(PatientClinicalContext.ActiveDrugOrder order, String folded) {
		for (String name : order.getConceptNames()) {
			if (DrugReference.foldedLower(name).trim().equals(folded)) {
				return name.trim();
			}
		}
		String display = order.getDisplay().trim();
		return DrugReference.foldedLower(display).equals(folded) ? display : folded;
	}

	/** Her order's name, as the question writes it, where the other word stands beside it (ADR Decision 628); else
	 *  {@code null}. */
	private String besideHers;

	/**
	 * Of two words in a two-drug question's places, where exactly one names one of her orders, the other as a word
	 * standing beside her drug (ADR Decision 628); {@code null} otherwise. "Is Septrin safe with Rifafour?" of a patient on
	 * Septrin and not Rifafour named his order and a word the data does not recognise: the first named her order, so the
	 * reading was dropped whole, and the module answered with his whole screen.
	 */
	UnrecognisedDrugName besideHerOrder(PatientClinicalContext context) {
		if (second == null) {
			return null;
		}
		boolean firstIsHers = namesOneOfHerOrders(context, word);
		boolean secondIsHers = namesOneOfHerOrders(context, second);
		if (firstIsHers == secondIsHers) {
			return null;
		}
		UnrecognisedDrugName other = firstIsHers ? new UnrecognisedDrugName(second, secondSuggestions)
				: new UnrecognisedDrugName(word, suggestions);
		other.besideHers = firstIsHers ? word : second;
		return other;
	}

	/** Whether the unrecognised word names one of her active orders — her drug, checked through the order whatever the data
	 *  calls it, so never said to be unrecognised (ADR Decisions 250, 265). */
	boolean namesOneOfHerOrders(PatientClinicalContext context) {
		return namesOneOfHerOrders(context, word) || second != null && namesOneOfHerOrders(context, second);
	}

	/** {@link #statementBeside} — or, for a switch, {@link #statement}: the new drug is checked against her other
	 *  medications, not against the one it replaces, so no pair is what went unchecked (ADR Decision 261). */
	String statementFor(String namedDrug) {
		return inASwitch ? statement() : statementBeside(namedDrug);
	}

	/** Whether the word at {@code i} of {@code words} is named as the patient's own — "her ARVs", never "give her X". */
	private static boolean namedAsHers(List<String> words, int i) {
		if (i == 0) {
			return false;
		}
		String before = words.get(i - 1);
		return POSSESSIVES.contains(before) || "her".equals(before) && !(i > 1 && GIVING.contains(words.get(i - 2)));
	}

	/** Whether one of her active orders' names — or another its concept publishes (ADR Decision 623) — carries
	 *  {@code word} as a word of it. */
	private static boolean namesOneOfHerOrders(PatientClinicalContext context, String word) {
		if (context == null) {
			return false;
		}
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			for (String name : herNamesFor(order)) {
				if (name != null && DrugReference.containsWord(DrugReference.foldedLower(name), DrugReference.foldedLower(word))) {
					return true;
				}
			}
		}
		return false;
	}

	/** The names {@code order} is known by: its own, and every other its concept publishes (ADR Decision 623). */
	private static Set<String> herNamesFor(PatientClinicalContext.ActiveDrugOrder order) {
		Set<String> names = new java.util.LinkedHashSet<String>(order.getNames());
		names.addAll(order.getConceptNames());
		return names;
	}

	/** Whether one of {@code entries}' names carries {@code word} as a word of it. */
	private static boolean namedByOneOf(List<DrugReference> entries, String word) {
		for (DrugReference entry : entries) {
			for (String alias : entry.getAliases()) {
				if (DrugReference.containsWord(alias, word)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Whether {@code question} stands a word in a drug's place — see {@link #in} — without reading the data for
	 * suggestions. The screening arm asks it: such a question is about that drug and not a screen of her own orders, so
	 * no chip about two of her orders may stand beside "No interaction check was run" (ADR Decision 183).
	 */
	static boolean namesAWordInADrugsPlace(String question) {
		return question != null && (wordInADrugsPlace(question) != null
				|| twoWordsInDrugsPlaces(QueryScopeRouter.words(question)) != null);
	}

	/** The words saying what NOT to give, which ask of her medications as a whole whatever else the question names: "Any
	 *  drugs that I should not give her?" (ADR Decisions 489, 514). */
	private static final Set<String> NEGATIONS = new HashSet<String>(Arrays.asList("not", "never", "avoid", "shouldn't",
		"shouldnt", "cannot", "can't", "cant", "don't", "dont", "no"));

	/**
	 * Whether one word of {@code question}, read where a drug's name would stand, makes it a question of giving that one
	 * thing or of how it relates to her medications — by the residual readings too, which {@link #wordInADrugsPlace} leaves
	 * out because they name no unrecognised drug (ADR Decision 409). Such a question asks of that thing, never of her
	 * medications as a whole, so the model is not asked whether it does (ADR Decision 514): "amox ok?" was read as YES and
	 * answered with the screen of her orders. Never a question saying what not to give, nor one naming her medications as a
	 * whole.
	 */
	static boolean asksOfOneThingInADrugsPlace(String question) {
		return oneThingInADrugsPlace(question) != null || asksOfSeveralWordsInADrugsPlace(question);
	}

	/** The words that stand for a drug, or for her, in a drug's place without naming anything else: "the drug", "something",
	 *  "another one" (ADR Decision 564). */
	private static final Set<String> STANDS_FOR_A_DRUG = new HashSet<String>(Arrays.asList("this", "that", "these", "those",
		"the", "a", "an", "it", "them", "drug", "drugs", "medication", "medications", "medicine", "medicines", "med", "meds",
		"something", "anything", "everything", "nothing", "another", "other", "same", "new", "one", "some", "any", "more", "her",
		"his", "their", "him", "you", "she", "he", "they", "all", "too", "else"));

	/**
	 * Whether two or more words, read together where a drug's name would stand, make {@code question} one of giving that
	 * thing or of how it relates to her medications, as one word there does for {@link #asksOfOneThingInADrugsPlace} (ADR
	 * Decision 564): "Can i give him high blood pressure?" was read by the model as YES and answered with the screen of his
	 * orders. Each word must name something — none of them a word standing for a drug or for her, a determiner, a word
	 * the question is read by, or a medication group's — so "Is the drug ok with her meds?" is still
	 * read. Never the word {@link #in} offers suggestions for, which stays one word (ADR Decision 526).
	 */
	private static boolean asksOfSeveralWordsInADrugsPlace(String question) {
		if (question == null) {
			return false;
		}
		List<String> words = QueryScopeRouter.words(question);
		if (!Collections.disjoint(words, NEGATIONS) || namesHerMedicationsAsAWhole(words)) {
			return false;
		}
		// Any number of words, never a cap: "really high blood pressure" was four, and a cap of three left it to the model
		// (ADR Decision 565).
		for (int length = 2; length <= words.size(); length++) {
			for (int i = 0; i + length <= words.size(); i++) {
				if (!namesSomethingElse(words.subList(i, i + length))) {
					continue;
				}
				List<String> marked = new ArrayList<String>(words.subList(0, i));
				marked.add(QueryScopeRouter.DRUG_NAME);
				marked.addAll(words.subList(i + length, words.size()));
				if (QueryScopeRouter.asksWhetherToGiveADrug(marked)
						|| QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(marked)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Whether {@code words} name her medications as a whole, which a question then asks of: "Are any of her meds a bad
	 *  combination?" (ADR Decisions 514, 564). */
	private static boolean namesHerMedicationsAsAWhole(List<String> words) {
		for (int i = 0; i + 1 < words.size(); i++) {
			if (("her".equals(words.get(i)) || POSSESSIVES.contains(words.get(i)))
					&& QueryScopeRouter.namesAMedicationGroup(words.get(i + 1))) {
				return true;
			}
		}
		return false;
	}

	/** Whether every word of {@code span} names something other than a drug asked of or her: see {@link
	 *  #asksOfSeveralWordsInADrugsPlace}. */
	private static boolean namesSomethingElse(List<String> span) {
		for (String w : span) {
			if (!w.matches("\\p{L}[\\p{L}\\-]*") || STANDS_FOR_A_DRUG.contains(w) || DETERMINERS.contains(w)
					|| POSSESSIVES.contains(w) || QueryScopeRouter.isAWordOfTheQuestion(w)
					|| QueryScopeRouter.namesAMedicationGroup(w)) {
				return false;
			}
		}
		return true;
	}

	/** The word {@link #asksOfOneThingInADrugsPlace} reads in a drug's place, or {@code null} (ADR Decisions 514, 526). */
	private static String oneThingInADrugsPlace(String question) {
		if (question == null) {
			return null;
		}
		List<String> words = QueryScopeRouter.words(question);
		if (words.size() < 2 || !Collections.disjoint(words, NEGATIONS)) {
			return null;
		}
		if (namesHerMedicationsAsAWhole(words)) {
			return null;
		}
		for (int i = 0; i < words.size(); i++) {
			List<String> span = words.subList(i, i + 1);
			if (!isAName(span) || QueryScopeRouter.namesAMedicationGroup(words.get(i))) {
				continue;
			}
			List<String> marked = new ArrayList<String>(words);
			marked.set(i, QueryScopeRouter.DRUG_NAME);
			if (QueryScopeRouter.asksWhetherToGiveADrug(marked) || QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(marked)) {
				return words.get(i);
			}
		}
		return null;
	}

	private static String wordInADrugsPlace(String question) {
		List<String> words = QueryScopeRouter.words(question);
		for (int length = 1; length <= 2; length++) {
			for (int i = 0; i + length <= words.size(); i++) {
				List<String> span = words.subList(i, i + length);
				List<String> marked = new ArrayList<String>(words.subList(0, i));
				marked.add(QueryScopeRouter.DRUG_NAME);
				marked.addAll(words.subList(i + length, words.size()));
				// A question that is the span and nothing else names no drug's place: "Interaction check" fits the shape of a
				// drug's name asked alone, which is a shape only of a name the data recognises (ADR Decision 349).
				if (marked.size() == 1) {
					continue;
				}
				// Nor a word of medication — "her treatment", "her regimen" — which names her medications and no drug (ADR
				// Decision 416): read as a drug's name, "Are there any issues with her treatment?" stood the screen down. A group
				// she is not said to take, proposed — "an antacid", "TB treatment" — is a drug the check cannot resolve, said so
				// (ADR Decision 551): the model read "Can I give her an antacid?" as asking of her medications, and the screen
				// of her orders answered it.
				// The word after an article is the name the shape puts there: "an antacid" (ADR Decision 551).
				int at = span.size() == 2 && ARTICLES.contains(span.get(0)) ? i + 1 : i;
				List<String> named = words.subList(at, i + length);
				String joined = String.join(" ", named);
				boolean group = false;
				if (QueryScopeRouter.namesAMedicationGroup(joined)) {
					group = aGroupProposed(words, at, named);
					if (!group) {
						continue;
					}
				}
				// Or whether to stop it, named as hers (ADR Decision 335) — or whether her drug is safe, or what interacts with
				// it (ADR Decision 374).
				// The shapes alone: the residual reading is of a name the data recognises (ADR Decision 396). A group proposed
				// is a drug's place by the residual reading too, since its words already say it names drugs: "Is TB treatment
				// ok with her meds?" (ADR Decision 551).
				if (!QueryScopeRouter.fitsAProposalShape(marked)
						&& !QueryScopeRouter.fitsAnInteractsShape(marked)
						// Or whether it is safe with her medications, a closed shape of its own, of any name (ADR Decision 629):
						// "Is vitamin C safe with his medications?" was answered by the model beside every chip of his screen.
						&& !(!group && QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(marked))
						&& !QueryScopeRouter.asksWhetherToStopHerDrug(marked)
						&& !(QueryScopeRouter.asksAboutHerNamedDrug(marked)
								&& !QueryScopeRouter.namesAMedicationGroup(String.join(" ", span)))
						&& !(group && (QueryScopeRouter.asksWhetherToGiveADrug(marked)
								|| QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(marked)
								|| QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(marked)
								|| QueryScopeRouter.asksAboutADrugBesideHerMedications(marked)))) {
					continue;
				}
				// Two words the question parts with punctuation are never one name: "Any interactions with his ARVs, klarizom?"
				// was told "arvs klarizom" is no drug name. After a group of hers, the word after it is the one in the drug's
				// place (ADR Decision 657).
				if (!group && span.size() == 2 && !writtenTogether(span, question)) {
					if (QueryScopeRouter.namesAMedicationGroup(span.get(0)) && isAName(span.subList(1, 2))) {
						return span.get(1);
					}
					continue;
				}
				return group ? joined : isAName(span) ? String.join(" ", span) : null;
			}
		}
		return null;
	}

	/** Whether {@code question} writes the words of {@code span} one after another, spaces or hyphens alone between them. */
	private static boolean writtenTogether(List<String> span, String question) {
		StringBuilder pattern = new StringBuilder("(?i)(?<![\\p{L}\\p{N}])");
		for (int w = 0; w < span.size(); w++) {
			pattern.append(w == 0 ? "" : "[\\s-]+").append(Pattern.quote(span.get(w)));
		}
		return Pattern.compile(pattern.append("(?![\\p{L}\\p{N}])").toString()).matcher(question).find();
	}

	/** {@code word} as the question spells it — "TDF", not the tokenizer's "tdf"; "co-trimoxazole", not its "co trimoxazole"
	 *  (ADR Decision 245) — where it can be found there. */
	private static String asWritten(String word, String question) {
		Matcher m = Pattern.compile("(?i)(?<![\\p{L}\\p{N}])"
				+ Pattern.quote(word).replace(" ", "\\E[\\s-]+\\Q") + "(?![\\p{L}\\p{N}])").matcher(question);
		return m.find() ? m.group() : word;
	}

	/** The words that pick out which of a group, never a group's own name: "what drugs", "which antibiotics" (ADR Decision
	 *  551). */
	private static final Set<String> DETERMINERS = new HashSet<String>(Arrays.asList("what", "which", "whose", "each", "every",
		"both", "several", "many", "few", "such", "different", "usual", "regular", "daily", "current", "active", "existing",
		"prescribed", "her", "these", "those", "no", "other", "another", "any", "some", "all", "more", "most", "less"));

	/** The singular words of medication, which in a question qualify the noun after them — "drug interactions", "medication
	 *  list" — and never name a group proposed (ADR Decision 551). */
	private static final Set<String> ADJECTIVAL_HEADS = new HashSet<String>(Arrays.asList("drug", "medication", "medicine",
		"med"));

	/** The words of the question that name a kind of treatment before a group's noun: "TB treatment", "ARV drugs". */
	private static final Set<String> GROUP_KINDS = new HashSet<String>(Arrays.asList("tb", "arv"));

	/** The articles a drug's name may follow in its place. */
	private static final Set<String> ARTICLES = new HashSet<String>(Arrays.asList("a", "an", "some", "any"));

	/**
	 * Whether the group whose first word is at {@code at} is named as hers (ADR Decision 551): a possessive before it, or
	 * before the kinds it lists — "her TB and HIV meds". "Her" after a verb of giving gives her the group — "give her an
	 * antibiotic" — but where the question asks of drugs together, they are hers: "Is it safe to give her TB drugs
	 * together?".
	 */
	/** Whether {@code named}, at {@code at} of {@code words} and naming a group of medications, is a group proposed — "an
	 *  antacid", "TB drugs" — and not her medications: never a singular word of medication, which qualifies the noun after
	 *  it ("significant drug interactions"), her medications as a whole, nor a group named as hers (ADR Decisions 551,
	 *  645). */
	private static boolean aGroupProposed(List<String> words, int at, List<String> named) {
		String joined = String.join(" ", named);
		return leadsWithNames(named) && !ADJECTIVAL_HEADS.contains(named.get(named.size() - 1))
				&& !QueryScopeRouter.namesEveryMedicationSheTakes(joined) && !groupNamedAsHers(words, at);
	}

	private static boolean groupNamedAsHers(List<String> words, int at) {
		int j = at - 1;
		while (j >= 1 && "and".equals(words.get(j))) {
			j -= 2;
		}
		if (j < 0) {
			return false;
		}
		String before = words.get(j);
		boolean together = words.contains("together") || String.join(" ", words).matches(".*\\b(?:each other|one another)\\b.*");
		return POSSESSIVES.contains(before) || "her".equals(before) && (together || !(j > 0 && GIVING.contains(words.get(j - 1))));
	}

	/** Whether every word of {@code span} before its last is a name's — "TB treatment", never "an antacid" or "her
	 *  treatment", whose first word is an article's or hers (ADR Decision 551). */
	private static boolean leadsWithNames(List<String> span) {
		for (String w : span.subList(0, span.size() - 1)) {
			if (NOT_A_NAME.contains(w) || POSSESSIVES.contains(w) || DETERMINERS.contains(w) || !w.matches("\\p{L}[\\p{L}\\-]*")
					// nor a word the question is read by — "Are there drug-drug interactions?" is no group "there drug" — but
					// for the kinds of treatment it lists as words of her medications: "TB treatment".
					|| QueryScopeRouter.isAWordOfTheQuestion(w) && !GROUP_KINDS.contains(w)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAName(List<String> span) {
		for (int k = 0; k < span.size(); k++) {
			String w = span.get(k);
			// A word after the first may carry a digit after its letter — "vitamin B6", "vitamin B12", "vitamin D3" (ADR
			// Decision 629): the digit kept "Can I give him vitamin B6?" from reading as a name, and his screen answered it.
			if (NOT_A_NAME.contains(w) || !w.matches(k == 0 ? "\\p{L}[\\p{L}\\-]*" : "\\p{L}[\\p{L}\\p{N}\\-]*")) {
				return false;
			}
		}
		// Three letters, for the abbreviations clinicians write: "TDF", "ddI", "ORS".
		return String.join("", span).length() >= 3;
	}

	/**
	 * The names of {@code entries} the word begins, else those within an edit of it — one per substance, and only of a
	 * substance the data classifies as a medicine, an ATC code on one of its rows (ADR Decision 435). The data also carries
	 * foods, herbs and allergen extracts under no ATC code, and a word naming something to eat found one of those as its
	 * near name — "milk" Milk thistle, "peanuts" Peanut, the allergen extract — so the module answered "Can I give her
	 * milk?" with "Did you mean Milk thistle?" and no answer about her.
	 */
	private static List<String> suggestionsFor(String word, List<DrugReference> entries) {
		String w = DrugReference.foldedLower(word).trim();
		Set<Object> medicines = new HashSet<Object>();
		for (DrugReference entry : entries) {
			if (entry.getAtcCodes() != null && !entry.getAtcCodes().isEmpty()) {
				medicines.add(entry.substanceGroupKey());
			}
		}
		Map<Object, DrugReference> prefixed = new LinkedHashMap<Object, DrugReference>();
		Map<Object, DrugReference> near = new LinkedHashMap<Object, DrugReference>();
		// A name clipped short, "clarithro", "flucon": the one-word names it begins, offered only where nothing nearer is
		// (ADR Decision 490). Five letters or more, as a misspelling is read in a word of six.
		Map<Object, DrugReference> clipped = new LinkedHashMap<Object, DrugReference>();
		// A word of five letters is one edit from too many names of what the data carries — "sugar" from "sular", a brand of
		// nisoldipine — so a misspelling is read in a word of six letters or more (ADR Decision 439).
		int best = w.length() >= 8 ? 2 : w.length() >= 6 ? 1 : 0;
		for (DrugReference entry : entries) {
			if (!medicines.contains(entry.substanceGroupKey())) {
				continue;
			}
			List<String> names = new ArrayList<String>();
			if (entry.getName() != null) {
				names.add(entry.getName());
			}
			if (entry.getAliases() != null) {
				names.addAll(entry.getAliases());
			}
			for (String name : names) {
				String n = DrugReference.foldedLower(name).trim();
				// A name the word begins is suggested only where it names ONE substance: "Hyoscine butylbromide / Paracetamol"
				// is a name of acetaminophen's row, and suggesting Acetaminophen for "hyoscine butylbromide" names the
				// wrong drug.
				if (n.startsWith(w + " ") && n.indexOf('/') < 0 && !n.contains(" and ") && !n.contains(" with ")) {
					keepCanonical(prefixed, entry);
				} else if (w.length() >= 5 && n.indexOf(' ') < 0 && n.length() > w.length() && n.startsWith(w)) {
					keepCanonical(clipped, entry);
				} else if (best > 0 && n.indexOf(' ') < 0) {
					int distance = editDistance(w, n);
					if (distance > 0 && distance <= best) {
						if (distance < best) {
							best = distance;
							near.clear();
						}
						keepCanonical(near, entry);
					}
				}
			}
		}
		List<String> labels = new ArrayList<String>();
		for (DrugReference row : (!prefixed.isEmpty() ? prefixed : !near.isEmpty() ? near : clipped).values()) {
			if (labels.size() < MAX_SUGGESTIONS && !labels.contains(row.displayLabel())) {
				labels.add(row.displayLabel());
			}
		}
		return labels;
	}

	/** One row per substance: the one {@code DrugReference.canonicalRow} elects among those seen. */
	private static void keepCanonical(Map<Object, DrugReference> bySubstance, DrugReference entry) {
		Object key = entry.substanceGroupKey();
		DrugReference seen = bySubstance.get(key);
		bySubstance.put(key, seen == null ? entry : DrugReference.canonicalRow(seen, entry));
	}

	/** Optimal-string-alignment distance: insertions, deletions, substitutions and adjacent transpositions. */
	static int editDistance(String a, String b) {
		if (Math.abs(a.length() - b.length()) > 2) {
			return Integer.MAX_VALUE;
		}
		int[][] d = new int[a.length() + 1][b.length() + 1];
		for (int i = 0; i <= a.length(); i++) {
			d[i][0] = i;
		}
		for (int j = 0; j <= b.length(); j++) {
			d[0][j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			for (int j = 1; j <= b.length(); j++) {
				int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
				d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
				if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
					d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
				}
			}
		}
		return d[a.length()][b.length()];
	}

	/**
	 * <em>"No interaction check was run: "rifampcin" is not a drug name the interaction data recognises. Did you mean
	 * Rifampicin (rifampin)? Ask again with the name it carries."</em> — or without the suggestion where there is none.
	 */
	String statement() {
		if (second != null) {
			// Two words, neither recognised: the pair was never checked (ADR Decision 382).
			List<String> both = new ArrayList<String>(suggestions);
			for (String suggestion : secondSuggestions) {
				if (!both.contains(suggestion)) {
					both.add(suggestion);
				}
			}
			return withSuggestions(new StringBuilder(eitherNamedAsHers
					? "None of this patient's active orders is named \"" + word + "\" or \"" + second + "\".\n" : "")
					.append("No interaction check was run for \"").append(word).append("\" and \"").append(second)
					.append("\": neither is a drug name the interaction data recognises."), both);
		}
		if (besideHers != null) {
			return statementBeside(besideHers);
		}
		if (inAStop) {
			return withSuggestions(new StringBuilder("None of this patient's active orders is named \"").append(word)
					.append("\", so there is no order of it to stop."), herOrdersNear);
		}
		return withSuggestions(new StringBuilder(namedAsHersAlone
				? "None of this patient's active orders is named \"" + word + "\".\n" : "")
				.append("No interaction check was run: \"").append(word)
				.append("\" is not a drug name the interaction data recognises."));
	}

	/**
	 * <em>"No interaction check was run for "penicillin" and Methotrexate: "penicillin" is not a drug name the interaction
	 * data recognises. Did you mean …?"</em> — {@link #statement} for a two-drug question whose other drug, {@code
	 * namedDrug}, the data does recognise, so that what was not checked is the pair (ADR Decision 250).
	 */
	/** The word the question puts in a drug's place, as it writes it. */
	String word() {
		return word;
	}

	String statementBeside(String namedDrug) {
		return withSuggestions(new StringBuilder(namedAsHersButNoOrder
				? "None of this patient's active orders is named \"" + word + "\".\n" : "")
				.append("No interaction check was run for \"").append(word).append("\" and ")
				.append(namedDrug).append(": \"").append(word).append("\" is not a drug name the interaction data recognises."));
	}

	private String withSuggestions(StringBuilder sb) {
		return withSuggestions(sb, herOrdersNear.isEmpty() ? suggestions : herOrdersNear);
	}

	private static String withSuggestions(StringBuilder sb, List<String> suggestions) {
		if (!suggestions.isEmpty()) {
			sb.append(" Did you mean ");
			for (int i = 0; i < suggestions.size(); i++) {
				if (i > 0) {
					sb.append(i == suggestions.size() - 1 ? " or " : ", ");
				}
				sb.append(suggestions.get(i));
			}
			sb.append("? Ask again with the name it carries.");
		}
		return sb.toString();
	}
}
