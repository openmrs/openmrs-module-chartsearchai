/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.drugsafety.reference;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a question says about this patient's own orders and the drugs it proposes, read beside her chart: whether it
 * proposes a drug, which drugs it lists before a proposal, which of her orders it names, whether it asks of a group of
 * hers. The drug-safety screen reads the question this way and so does the answering module's injector, through the
 * same methods, so the two cannot read one question two ways. Moved here from chartsearchai's
 * {@code DrugReferenceInjector} with the screen (ADR Decision 800); the reasoning each method's javadoc cites is
 * unchanged.
 */
public final class QuestionReading {

	private QuestionReading() {
	}

	/** Whether {@code question} asks whether its one drug interacts with her medications (ADR Decision 181), or changes an
	 *  effect of a group of them, answered from the same findings (ADR Decision 281). */
	public static boolean asksWhetherItInteracts(String question, List<DrugReference> questionDrugs) {
		if (questionDrugs.isEmpty()) {
			return false;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		return QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(words)
				|| QueryScopeRouter.asksWhetherADrugChangesHerMedications(words)
				|| QueryScopeRouter.asksWhichOfHerMedicationsInteractWith(words);
	}

	/** Whether {@code question} asks about its one drug as the medication she takes — whether she is on it, whether it
	 *  interacts with her medications, or about it beside them (ADR Decisions 202, 292) — and not whether to give it, which
	 *  is a question about adding it. Of the words alone: her orders decide whether it is hers. */
	static boolean asksAboutOneDrugAsHerOwn(String question, List<DrugReference> questionDrugs) {
		return asksWhetherItInteracts(question, questionDrugs) || asksWhetherSheIsOnIt(question, questionDrugs)
				|| asksAboutItBesideHerMedications(question, questionDrugs);
	}

	/**
	 * The other substances EVERY one of her started orders that carry the one substance {@code questionDrugs} resolve to
	 * carries with it, one entry each from {@code orderEntries}, where the question asks about it as her own medication
	 * ({@link #asksAboutOneDrugAsHerOwn}); empty otherwise. "Her lopinavir" is her lopinavir/ritonavir order, whose ritonavir
	 * carries most of what that order interacts with, and she takes no lopinavir without it (ADR Decision 292); a drug she
	 * also takes alone is that drug. One answer for both readers: the drug-in-play arm puts them in play, and {@code
	 * DrugReferenceInjector.aboutHerOwnMedication} states their findings.
	 */
	public static List<DrugReference> companionsOfHerOwn(DrugReferenceService service, String question,
			List<DrugReference> questionDrugs, List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (service == null || context == null || orderEntries == null || questionDrugs.isEmpty()) {
			return Collections.emptyList();
		}
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		// and whether it is safe with them, of a drug she takes — "Is ritonavir safe with his ARVs?" drew none of his
		// lopinavir's findings, so its answer over his ARVs could not be stated (ADR Decision 652). Her orders below decide
		// whether it is hers; a drug she does not take has none.
		if (asked.size() != 1 || !asksAboutOneDrugAsHerOwn(question, questionDrugs)
				&& !QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(
					DrugClassTerms.withHerGroupsAsHerMedications(question, service.getCrossReactivityGroups()), questionDrugs))) {
			return Collections.emptyList();
		}
		Set<PatientClinicalContext.ActiveDrugOrder> orders = new HashSet<PatientClinicalContext.ActiveDrugOrder>();
		for (DrugReference row : questionDrugs) {
			for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(service, row, orderEntries,
					context)) {
				if (order.hasStarted()) {
					orders.add(order);
				}
			}
		}
		Map<Object, DrugReference> companions = new LinkedHashMap<Object, DrugReference>();
		if (orders.isEmpty()) {
			return Collections.emptyList();
		}
		for (DrugReference entry : orderEntries) {
			Object substance = entry.substanceGroupKey();
			if (!asked.contains(substance) && !companions.containsKey(substance)
					&& DrugSafetyValidator.ordersOfSubstance(service, entry, orderEntries, context).containsAll(orders)) {
				companions.put(substance, entry);
			}
		}
		return new ArrayList<DrugReference>(companions.values());
	}

	/** Whether {@code question} asks whether she is on its one drug now (ADR Decision 202). */
	public static boolean asksWhetherSheIsOnIt(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherSheIsOnADrug(wordsBesideItsNames(question, questionDrugs));
	}

	/** Whether {@code question} asks about its one drug beside her other medications — whether it is safe with them, which
	 *  of them it interacts with (ADR Decision 202). */
	public static boolean asksAboutItBesideHerMedications(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksAboutADrugBesideHerMedications(wordsBesideItsNames(question, questionDrugs));
	}

	/**
	 * Whether {@code question} asks whether to GIVE the drug it names — {@code
	 * QueryScopeRouter.asksWhetherToGiveADrug} over the question's words with its own names marked. One
	 * spelling for its callers, which must not disagree: {@code DrugReferenceInjector.answersFromFindings} admits a
	 * proposal by it (issue #469), and {@code DrugSafetyValidator}'s ended-order holder keeps a proposed
	 * drug a proposal by it (issue #472), so a question the module answers from its findings is one
	 * whose drug is never re-referred — and that validator's {@code proposedByTheQuestion} keeps a drug
	 * she holds only as orders that have not started a proposal by it (issue #553), and
	 * {@code DrugSafetyValidator.validate} reads it to say that a drug proposed is already in her orders
	 * (issue #548, ADR Decision 129).
	 */
	public static boolean questionProposes(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherToGiveADrug(wordsBesideItsNames(question, questionDrugs));
	}

	/**
	 * Whether {@code question} asks whether a combination it names as one product, some but not all of whose substances are
	 * {@code herSubstances}, is safe with her medications, not naming it as hers (ADR Decision 421): of a product she is not wholly on that asks
	 * what a proposal asks, as of a drug she is not on (ADR Decision 299); of her own it asks about her medication (ADR
	 * Decision 202).
	 */
	public static boolean proposesAProductPartlyHers(String question, List<DrugReference> questionDrugs, Set<?> herSubstances,
			PatientClinicalContext context) {
		if (combinationAskedAbout(question, questionDrugs, context) == null
				|| !QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(question, questionDrugs))) {
			return false;
		}
		AskedDrug product = askedDrugs(question, questionDrugs, context, false).get(0);
		// Not one named as hers, which asks of an order of it (ADR Decision 377).
		return !namedAsHers(question, product) && !Collections.disjoint(product.substances, herSubstances)
				&& !herSubstances.containsAll(product.substances);
	}

	/**
	 * The question's words with every place it NAMES one of {@code entries} marked
	 * {@code QueryScopeRouter.DRUG_NAME} — the spans
	 * {@link DrugReference#namedOccurrences} reports, the one accessor for WHERE a prose match sits, so
	 * the words marked are exactly the name the question wrote and never another alias's words
	 * ("Aleve Arthritis Pain" is one of diclofenac's names, and removing its words from any diclofenac
	 * question once admitted "… for her arthritis pain").
	 */
	public static List<String> wordsBesideItsNames(String question, List<DrugReference> entries) {
		String folded = DrugReference.foldedLower(question);
		return markedWordsFrom(folded, namedCharacters(folded, entries), 0);
	}

	/** Where {@code folded}, a question, names {@code entry}: by its own names ({@link DrugReference#namedOccurrences}),
	 *  and by a word only a question names it by ({@link QuestionSubstanceTerms}, ADR Decision 268) — so "alcohol" is
	 *  marked where the question resolved Ethanol from it. */
	static List<DrugReference.NamedOccurrence> occurrencesInTheQuestion(DrugReference entry, String folded) {
		List<DrugReference.NamedOccurrence> own = entry.namedOccurrences(folded, 0);
		List<int[]> spans = QuestionSubstanceTerms.spansNaming(folded, entry.getName());
		if (spans.isEmpty()) {
			return own;
		}
		List<DrugReference.NamedOccurrence> all = new ArrayList<DrugReference.NamedOccurrence>(own);
		for (int[] span : spans) {
			all.add(new DrugReference.NamedOccurrence(span[0], span[0], span[1]));
		}
		return all;
	}

	/**
	 * Which characters of {@code folded}, from {@code from} on, are a written NAME of a drug: those {@code named}, and the
	 * gap joining two names into one product's name. One mark per run, so overlapping names ("aspirin" inside
	 * "acetylsalicylic acid (aspirin)") are one name, and two separate mentions are two. Two names joined by nothing but a
	 * hyphen or a slash are one product written as one name — "artemether-lumefantrine", "lopinavir / ritonavir" — and one
	 * mark (ADR Decision 217); joined by a word ("artemether and lumefantrine") they stay two.
	 */
	private static boolean[] joinedNames(String folded, boolean[] named, int from) {
		boolean[] joined = named.clone();
		// A word joined by "&" to a written name, leftward, is part of that product's name (ADR Decision 373).
		for (int k = from; k < folded.length(); k++) {
			if (!named[k] || k > from && named[k - 1]) {
				continue;
			}
			int start = k;
			Matcher m = WORD_JOINED_BY_AN_AMPERSAND.matcher(folded.substring(from, start));
			while (m.find() && !named[from + m.start(1)]) {
				int wordStart = from + m.start(1);
				for (int g = wordStart; g < start; g++) {
					joined[g] = true;
				}
				start = wordStart;
				m = WORD_JOINED_BY_AN_AMPERSAND.matcher(folded.substring(from, start));
			}
		}
		for (int k = from + 1; k < folded.length(); k++) {
			if (named[k] || !named[k - 1]) {
				continue;
			}
			int end = k;
			while (end < folded.length() && !named[end] && JOINING_A_PRODUCTS_NAMES.indexOf(folded.charAt(end)) >= 0) {
				end++;
			}
			String gap = folded.substring(k, end).trim();
			if (end < folded.length() && named[end] && gap.length() == 1 && gap.charAt(0) != ' ') {
				for (int g = k; g < end; g++) {
					joined[g] = true;
				}
			}
		}
		return joined;
	}

	/**
	 * One drug a question asks about, as its words name it (ADR Decision 272): every substance first named inside one of
	 * the runs {@link #wordsBesideItsNames} marks — one, or each ingredient a combination's own name or two joined names
	 * put in play ("co-trimoxazole": sulfamethoxazole and trimethoprim) — with the row a single substance is named by, the
	 * findings' ({@link DrugSafetyValidator#interactionSubject}, ADR Decision 267), and the label an answer names it by: that
	 * row's, or for several substances the question's own name for them.
	 */
	public static final class AskedDrug {

		public final Set<Object> substances;

		public final List<DrugReference> rows;

		public final DrugReference row;

		public final String label;

		/** Where the question names it, in the folded question: a mark's span, or -1 where it names it nowhere. */
		public final int start;

		/** The question's own words for it, or {@code null} where it names it nowhere. */
		public final String written;

		public AskedDrug(Set<Object> substances, List<DrugReference> rows, DrugReference row, String label, int start,
				String written) {
			this.substances = substances;
			this.rows = rows;
			this.row = row;
			this.label = label;
			this.start = start;
			this.written = written;
		}

		public boolean isHers(Set<Object> herSubstances) {
			return herSubstances.containsAll(substances);
		}
	}

	/**
	 * The drugs {@code question} asks about, in the order it names them, one per run of its marked words (ADR Decision
	 * 272) — the unit the question shapes read a drug in, so a combination's name ("co-trimoxazole", "Bactrim") or two
	 * names joined into one product ("lopinavir/ritonavir") is ONE drug asked about, as the shapes read it. Then, unless
	 * {@code namedOnly}, each substance the question names nowhere, last. Without a {@code context}, each single substance
	 * by its first row.
	 */
	public static List<AskedDrug> askedDrugs(String question, List<DrugReference> questionDrugs, PatientClinicalContext context,
			boolean namedOnly) {
		String folded = DrugReference.foldedLower(question);
		boolean[] joined = joinedNames(folded, namedCharacters(folded, questionDrugs), 0);
		final Map<Object, Integer> first = new HashMap<Object, Integer>();
		Map<Object, List<DrugReference>> rows = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference entry : questionDrugs) {
			Object substance = entry.substanceGroupKey();
			rows.computeIfAbsent(substance, k -> new ArrayList<DrugReference>()).add(entry);
			for (DrugReference.NamedOccurrence occurrence : occurrencesInTheQuestion(entry, folded)) {
				Integer seen = first.get(substance);
				if (seen == null || occurrence.getStart() < seen) {
					first.put(substance, occurrence.getStart());
				}
			}
		}
		List<Object> ordered = new ArrayList<Object>(rows.keySet());
		Collections.sort(ordered, Comparator.comparingInt(s -> first.containsKey(s) ? first.get(s) : Integer.MAX_VALUE));
		Map<Integer, List<Object>> byRun = new TreeMap<Integer, List<Object>>();
		List<Object> nowhere = new ArrayList<Object>();
		for (Object substance : ordered) {
			Integer at = first.get(substance);
			if (at == null || at >= joined.length || !joined[at]) {
				nowhere.add(substance);
				continue;
			}
			int start = at;
			while (start > 0 && joined[start - 1]) {
				start--;
			}
			byRun.computeIfAbsent(start, k -> new ArrayList<Object>()).add(substance);
		}
		List<AskedDrug> asked = new ArrayList<AskedDrug>();
		for (Map.Entry<Integer, List<Object>> run : byRun.entrySet()) {
			int start = run.getKey();
			int end = start;
			while (end < joined.length && joined[end]) {
				end++;
			}
			String written = (question.length() == folded.length() ? question : folded).substring(start, end).trim();
			asked.add(askedDrug(run.getValue(), rows, context, written, start));
		}
		if (!namedOnly) {
			for (Object substance : nowhere) {
				asked.add(askedDrug(Collections.singletonList(substance), rows, context, null, -1));
			}
		}
		return asked;
	}

	private static AskedDrug askedDrug(List<Object> substances, Map<Object, List<DrugReference>> rows,
			PatientClinicalContext context, String written, int start) {
		List<DrugReference> all = new ArrayList<DrugReference>();
		for (Object substance : substances) {
			all.addAll(rows.get(substance));
		}
		List<DrugReference> ofTheFirst = rows.get(substances.get(0));
		DrugReference row = context == null ? ofTheFirst.get(0) : DrugSafetyValidator.interactionSubject(ofTheFirst, context);
		String label = substances.size() == 1 || written == null || written.isEmpty() ? row.displayLabel()
				: Character.toUpperCase(written.charAt(0)) + written.substring(1);
		return new AskedDrug(new LinkedHashSet<Object>(substances), all, row, label, start,
				written == null || written.isEmpty() ? null : written);
	}

	/** Whether the word before {@code drug}'s name in {@code question} names it as the patient's own — "her lopinavir" —
	 *  and not as the patient a verb of giving gives it to: "give her lopinavir" (as ADR Decision 250 reads it). */
	public static boolean namedAsHers(String question, AskedDrug drug) {
		if (drug.start <= 0) {
			return false;
		}
		String folded = DrugReference.foldedLower(question);
		// "keep her on nevirapine" names nevirapine as what she takes, as "continue her nevirapine" does (ADR Decision 752)
		if (KEPT_ON.matcher(folded.substring(0, drug.start)).find()) {
			return true;
		}
		String before = wordBefore(folded, drug.start);
		if (!POSSESSIVE_WORDS.contains(before)) {
			return false;
		}
		// Only spaces between them: "for her, ibuprofen or paracetamol" names no drug as hers (ADR Decision 655).
		int end = drug.start;
		while (end > 0 && Character.isWhitespace(folded.charAt(end - 1))) {
			end--;
		}
		if (!folded.substring(0, end).endsWith(before)) {
			return false;
		}
		return !"her".equals(before) || !GIVING_TO_HER.contains(wordBefore(folded, folded.lastIndexOf(before, drug.start)));
	}

	/** "keep her on" right before a drug's name: the drug named as what she takes (ADR Decision 752). */
	private static final Pattern KEPT_ON = Pattern.compile("\\bkeep (?:her|him|them|the patient|this patient) on $");

	/** The word ending before {@code at} in {@code folded}, past the separators between them; "" at its start. */
	private static String wordBefore(String folded, int at) {
		int end = Math.max(0, at);
		while (end > 0 && !Character.isLetterOrDigit(folded.charAt(end - 1))) {
			end--;
		}
		int start = end;
		while (start > 0 && (Character.isLetterOrDigit(folded.charAt(start - 1)) || folded.charAt(start - 1) == '\'')) {
			start--;
		}
		return folded.substring(start, end);
	}

	/** The words naming what follows as the patient's own. */
	private static final Set<String> POSSESSIVE_WORDS = new HashSet<String>(Arrays.asList("her", "his", "their",
		"patient's"));

	/** The verbs whose "her" is the patient given to, never a possessive — in every form a question writes them: "Any
	 *  problem giving her ibuprofen?" (ADR Decision 315). */
	private static final Set<String> GIVING_TO_HER = new HashSet<String>(Arrays.asList("give", "gives", "giving", "gave",
		"start", "starts", "starting", "prescribe", "prescribes", "prescribing", "administer", "administering", "add",
		"adding", "offer", "offering", "put", "putting", "get", "getting"));

	/** Which characters of {@code folded} one of {@code entries} names — the spans
	 *  {@link DrugReference#namedOccurrences} reports. */
	public static boolean[] namedCharacters(String folded, List<DrugReference> entries) {
		boolean[] named = new boolean[folded.length()];
		for (DrugReference entry : entries) {
			for (DrugReference.NamedOccurrence occurrence : occurrencesInTheQuestion(entry, folded)) {
				int start = occurrence.getStart();
				// A one-letter chemical prefix joined by a hyphen is part of the name — "N-acetylcysteine" (ADR Decision
				// 317): left a word of its own, it fitted no question shape.
				if (start >= 2 && folded.charAt(start - 1) == '-' && Character.isLetter(folded.charAt(start - 2))
						&& (start == 2 || !Character.isLetterOrDigit(folded.charAt(start - 3)))) {
					start -= 2;
				}
				for (int k = start; k < occurrence.getEnd(); k++) {
					named[k] = true;
				}
			}
		}
		return named;
	}

	/** The words of {@code folded} from {@code from} on, each run of {@code named} characters marked
	 *  {@code QueryScopeRouter.DRUG_NAME}. */
	private static List<String> markedWordsFrom(String folded, boolean[] named, int from) {
		boolean[] joined = joinedNames(folded, named, from);
		StringBuilder marked = new StringBuilder();
		for (int k = from; k < folded.length(); k++) {
			if (!joined[k]) {
				marked.append(folded.charAt(k));
			} else if (k == from || !joined[k - 1]) {
				marked.append(' ').append(QueryScopeRouter.DRUG_NAME).append(' ');
			}
		}
		return QueryScopeRouter.words(marked.toString());
	}

	/** A word joined by "&" to a product's written name, which the data does not recognise — "eucalyptus" of "eucalyptus &
	 *  diphenhydramine & phenylephrine": part of that name, never a drug of its own (ADR Decision 373). */
	public static final Pattern WORD_JOINED_BY_AN_AMPERSAND = Pattern.compile("(\\p{L}{3,})\\s*&\\s*$");

	/** Where a word of a question may start: a letter or a digit, as {@code QueryScopeRouter.words} reads one. */
	private static final Pattern QUESTION_WORD = Pattern.compile("[\\p{L}\\p{N}]+");

	/**
	 * The drugs {@code question} lists before the one drug it proposes — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/515">#515</a>. <em>"The patient
	 * is currently on Lamivudine, Nevirapine, Stavudine, is it safe to give Amlodipine?"</em> lists the first
	 * three: from the earliest word at which what follows, its drug names marked as
	 * {@link #wordsBesideItsNames} marks them, is a proposal {@code QueryScopeRouter.asksWhetherToGiveADrug}
	 * admits, every entry of {@code questionDrugs} named only before that word and of no substance that
	 * clause names, in the order the question first names them.
	 *
	 * <p>Fail-CLOSED, as that grammar is: a question with no such trailing clause, or one that is that clause
	 * alone, lists nothing. It asks nothing of the words before the clause — "is currently on", "takes" — so
	 * every drug named there counts, the definition issue #515's decision gives.
	 */
	public static List<DrugReference> listedBeforeTheProposal(String question, List<DrugReference> questionDrugs) {
		ListedProposal found = listedProposal(question, questionDrugs);
		return found == null ? Collections.<DrugReference> emptyList() : found.listed;
	}

	/** {@link #listedBeforeTheProposal}'s reading, with where the proposal it found starts. */
	public static final class ListedProposal {

		/** Where the proposal starts, in the question {@link DrugReference#foldedLower} folded. */
		public final int from;

		public final List<DrugReference> listed;

		ListedProposal(int from, List<DrugReference> listed) {
			this.from = from;
			this.listed = listed;
		}
	}

	/** {@link #listedBeforeTheProposal}'s one scan, or {@code null} where it lists nothing for want of a proposal. */
	public static ListedProposal listedProposal(String question, List<DrugReference> questionDrugs) {
		if (question == null || questionDrugs.size() < 2) {
			return null;
		}
		String folded = DrugReference.foldedLower(question);
		boolean[] named = namedCharacters(folded, questionDrugs);
		Matcher word = QUESTION_WORD.matcher(folded);
		while (word.find()) {
			int from = word.start();
			// Never a question asking whether NOT to give the drug: the list answer opens "No if the patient is on …",
			// which would answer it backwards (ADR Decision 181).
			if (from == 0 || named[from]
					// The shapes alone: a closing FRAGMENT is no whole question, which is all the residual reading reads (ADR
					// Decision 409) — "safe with nevirapine" read as one listed the fluconazole before it.
					|| !QueryScopeRouter.fitsAProposalShape(markedWordsFrom(folded, named, from))
					|| QueryScopeRouter.asksWhetherNotToGiveADrug(markedWordsFrom(folded, named, from))) {
				continue;
			}
			Set<Object> proposed = new HashSet<Object>();
			final Map<DrugReference, Integer> firstNamed = new LinkedHashMap<DrugReference, Integer>();
			for (DrugReference entry : questionDrugs) {
				for (DrugReference.NamedOccurrence occurrence : occurrencesInTheQuestion(entry, folded)) {
					if (occurrence.getStart() >= from) {
						proposed.add(entry.substanceGroupKey());
					} else if (!firstNamed.containsKey(entry)
							|| occurrence.getStart() < firstNamed.get(entry).intValue()) {
						firstNamed.put(entry, Integer.valueOf(occurrence.getStart()));
					}
				}
			}
			List<DrugReference> listed = new ArrayList<DrugReference>();
			for (DrugReference entry : firstNamed.keySet()) {
				if (!proposed.contains(entry.substanceGroupKey())) {
					listed.add(entry);
				}
			}
			Collections.sort(listed, new Comparator<DrugReference>() {

				@Override
				public int compare(DrugReference a, DrugReference b) {
					return firstNamed.get(a).compareTo(firstNamed.get(b));
				}
			});
			return new ListedProposal(from, listed);
		}
		return null;
	}

	/** How many of her orders {@code finding} relates the drug to — each order a chip names, or the one pair a chip
	 *  naming none states; what {@code DrugReferenceInjector.screenSummary}, {@code DrugReferenceInjector.cautionSummary}, the warnings line and the screen's
	 *  chip cap ({@code DrugSafetyValidator}) all count. A chip collapsing two substances of ONE combination order names
	 *  both and is one caution about one order: {@link SafetyWarning#namedOrderCount()} says so (ADR Decision 676). */
	public static int pairsOf(SafetyWarning finding) {
		int named = finding.namedPartners().size();
		int orders = finding.namedOrderCount();
		return Math.max(1, orders > 0 ? Math.min(orders, named) : named);
	}

	/**
	 * Her active orders a question names by their OWN names — a display or concept name the reference data does not carry,
	 * such as a local brand — in the question's order, each with the name it was named by (ADR Decision 265). A name the
	 * data carries is the existing resolution's, so it is never one of these. A name is matched as written up to its first
	 * word with a digit, so "Cotrimoxazole 960mg" is named by "cotrimoxazole".
	 */
	public static Map<PatientClinicalContext.ActiveDrugOrder, String> herOrdersNamedIn(String question,
			PatientClinicalContext context, DrugReferenceService service) {
		final Map<PatientClinicalContext.ActiveDrugOrder, Integer> at = new HashMap<PatientClinicalContext.ActiveDrugOrder, Integer>();
		Map<PatientClinicalContext.ActiveDrugOrder, String> named = new HashMap<PatientClinicalContext.ActiveDrugOrder, String>();
		if (question == null || context == null || service == null) {
			return named;
		}
		String folded = DrugReference.foldedLower(question);
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			if (!order.hasStarted()) {
				continue;
			}
			Set<String> names = new LinkedHashSet<String>(order.getNames());
			// And every other name its concept publishes: "Can I give him Rifafour?" of an order the dictionary also names
			// so (ADR Decision 623).
			names.addAll(order.getConceptNames());
			if (order.hasKnownName() && order.getDisplay() != null) {
				names.add(order.getDisplay());
				// And the display's first word alone, a brand's name before a form or strength — "Clarithromycine" of
				// "Clarithromycine Co 500mg", as the question writes it (ADR Decision 335).
				String first = order.getDisplay().trim().split("\\s+")[0];
				if (first.length() >= 4 && first.matches("\\p{L}+")) {
					names.add(first);
				}
			}
			for (String name : names) {
				String stem = nameBeforeItsStrength(name);
				if (stem.length() < 3) {
					continue;
				}
				// Where the question names it before whether the data carries it: the second asks the whole dataset, and a
				// question naming none of her orders — the commonest — then asks it nothing (issue #256's laziness).
				int index = DrugReference.wordIndex(folded, DrugReference.foldedLower(stem), 0);
				if (index < 0 || !service.findImpliedByQuery(stem).isEmpty()) {
					continue;
				}
				if (!at.containsKey(order) || index < at.get(order)) {
					at.put(order, index);
					named.put(order, stem);
				}
			}
		}
		List<PatientClinicalContext.ActiveDrugOrder> ordered = new ArrayList<PatientClinicalContext.ActiveDrugOrder>(named.keySet());
		Collections.sort(ordered, Comparator.comparingInt(at::get));
		Map<PatientClinicalContext.ActiveDrugOrder, String> inOrder =
				new LinkedHashMap<PatientClinicalContext.ActiveDrugOrder, String>();
		for (PatientClinicalContext.ActiveDrugOrder order : ordered) {
			inOrder.put(order, named.get(order));
		}
		return inOrder;
	}

	/** {@link #wordsBesideItsNames(String, List)}, with the name of each of {@code ownNamed} marked a drug's name too. */
	public static List<String> wordsBesideItsNames(String question, List<DrugReference> entries, List<AskedDrug> ownNamed) {
		String folded = DrugReference.foldedLower(question);
		boolean[] named = namedCharacters(folded, entries);
		for (AskedDrug drug : ownNamed) {
			if (drug.start >= 0 && drug.written != null) {
				for (int k = drug.start; k < drug.start + DrugReference.foldedLower(drug.written).length() && k < named.length;
						k++) {
					named[k] = true;
				}
			}
		}
		return markedWordsFrom(folded, named, 0);
	}

	/** {@code name} up to its first word carrying a digit — "Cotrimoxazole 960mg" is "Cotrimoxazole" — trimmed. */
	private static String nameBeforeItsStrength(String name) {
		if (name == null) {
			return "";
		}
		StringBuilder stem = new StringBuilder();
		for (String word : name.trim().split("\\s+")) {
			if (word.matches(".*\\d.*")) {
				break;
			}
			stem.append(stem.length() == 0 ? "" : " ").append(word);
		}
		return stem.toString().trim();
	}

	/**
	 * Whether {@code question} names two of her orders by their own names ({@link #herOrdersNamedIn}) in a two-drug shape —
	 * whether they may be given together, interact, or what one does beside the other — and nothing else (ADR Decision 265).
	 */
	public static boolean asksAboutTwoOfHerOrdersByName(String question, PatientClinicalContext context,
			DrugReferenceService service) {
		Map<PatientClinicalContext.ActiveDrugOrder, String> named = herOrdersNamedIn(question, context, service);
		// Two drugs, however many times each was ordered (ADR Decision 625).
		if (byDisplay(named.keySet()).size() != 2) {
			return false;
		}
		List<String> words = wordsMarking(question, named.values());
		return QueryScopeRouter.asksAboutTwoDrugsTogether(words) || QueryScopeRouter.asksWhetherTwoDrugsInteract(words)
				|| QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words);
	}

	/** How a question asks about ONE of her orders named by its own name (ADR Decision 273). */
	public enum OneOfHerOrdersAsked {
		/** Whether to give it — "Can I give him Zolvimix?" — which adding it again would duplicate. */
		PROPOSED,
		/** Whether it interacts with her medications — "Does Zolvimix interact with his medications?". */
		INTERACTS,
		/** Whether it is safe, or what interacts with it — "Is his Klarizom safe?" (ADR Decisions 374, 378). */
		ABOUT_IT,
		/** Whether to stop it — "Can I stop his Klarizom?" (ADR Decision 335). */
		STOPPED
	}

	/**
	 * Whether {@code question} names exactly one of her orders by its own name ({@link #herOrdersNamedIn}), and asks whether
	 * to give it or whether it interacts with her medications, and nothing else (ADR Decision 273); {@code null} otherwise.
	 */
	public static OneOfHerOrdersAsked asksAboutOneOfHerOrdersByName(String question, PatientClinicalContext context,
			DrugReferenceService service) {
		Map<PatientClinicalContext.ActiveDrugOrder, String> named = herOrdersNamedIn(question, context, service);
		// One order, or several of one drug — the demo re-orders a drug at each visit (ADR Decision 623).
		if (!oneDrugIn(named.keySet())) {
			return null;
		}
		List<String> words = wordsMarking(question, named.values());
		// Whether it is safe, or what interacts with it, answered as her medication and what the check relates it to (ADR
		// Decisions 374, 378).
		return QueryScopeRouter.asksWhetherToGiveADrug(words) ? OneOfHerOrdersAsked.PROPOSED
				: QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(words) ? OneOfHerOrdersAsked.INTERACTS
				: QueryScopeRouter.asksWhichOfHerMedicationsInteractWith(words)
						|| QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(words) ? OneOfHerOrdersAsked.ABOUT_IT
				: QueryScopeRouter.asksWhetherToStopHerDrug(words) ? OneOfHerOrdersAsked.STOPPED : null;
	}

	/**
	 * Whether {@code question} asks of the interactions or safety of a group of her own medications it names — resolved,
	 * "his ARVs", "his statins", or not, "his BP meds" — and of nothing else beside it (ADR Decisions 630, 631). By its own
	 * words: "ARVs" is no word of medication the router reads a screen by, so "Do any of his ARVs interact with each other?"
	 * is none of its screens. Never one asking of her allergies or conditions as well, nor whether her medications duplicate
	 * one another, which their own answers give, nor of something else of hers beside them.
	 */
	public static boolean asksOfTheSafetyOfAGroupOfHers(String question, List<CrossReactivityGroup> carried) {
		// What to avoid giving her with or because of a group of hers, by the router's closed grammar, is what to avoid giving
		// with it: "her" given the drug is no thing of hers, nor "because" a word asking of something besides them (ADR
		// Decision 796).
		if (question != null && QueryScopeRouter.asksWhatNotToTakeWithAGroupOfHers(question)) {
			question = TO_AVOID_GIVING_HER_WITH.matcher(question).replaceAll("$1 with");
		}
		List<String> groups = DrugClassTerms.herMedicationGroupsNamed(question, carried);
		boolean unresolved = DrugClassTerms.unresolvedGroupOfHers(question, carried) != null;
		if (groups.isEmpty() && !unresolved) {
			return false;
		}
		// Nor a question of their record — when they were started or changed, why they were stopped, who prescribed them —
		// which asks nothing of their interactions, whatever word of a change it carries: "Why were his ARVs and TB drugs
		// stopped?" was answered with what the check relates between them (ADR Decision 637).
		if (OF_THEIR_RECORD.matcher(question).lookingAt() && !OF_INTERACTIONS.matcher(question).find()
				&& !OF_THEIR_SAFETY.matcher(question).find()) {
			return false;
		}
		boolean several = groups.size() + (unresolved ? 1 : 0) > 1;
		// One group of hers all right with another, or with her other medications: "Are his TB drugs ok with his ARVs?",
		// "Are his BP meds safe with his other drugs?" (ADR Decision 637)
		boolean allRightWithHers = several && ALL_RIGHT_WITH_ANOTHER_OF_HERS.matcher(question).find()
				|| ALL_RIGHT_WITH_HER_OTHER_MEDICATIONS.matcher(question).find();
		boolean ofTheirSafety = QueryScopeRouter.isInteractionScreening(question)
				|| QueryScopeRouter.asksOnlyToScreenHerMedications(question) || QueryScopeRouter.asksOnlyAboutInteractions(question)
				|| QueryScopeRouter.asksWhatAContraindicationAnswers(question)
				// and one group of hers asked to be all right with another or with her other medications, which no safety word
				// of the router's reads (ADR Decision 637)
				|| allRightWithHers;
		boolean ofNothingElse = !QueryScopeRouter.asksAboutAllergies(question)
				&& !QueryScopeRouter.asksAboutConditions(question) && !QueryScopeRouter.asksAboutDuplicateTherapy(question)
				// nor something else asked beside them: "Does her diet interact with her ARVs?" (ADR Decision 492)
				&& !QueryScopeRouter.asksOfSomethingElseWithHerMedications(question);
		// Decision 630's groups alone are read as Decision 630 reads them, so nothing it answered over them changes: what
		// follows a possessive of its own, and nothing joined to them.
		if (!unresolved && DrugClassTerms.onlyGroupsOfDecision630(groups)) {
			// and no other class named beside them, proposed — "Is it safe to give a statin with his TB drugs?" — which is no
			// question of the groups alone (ADR Decision 637)
			// and every other word one a question of her medications alone is made of: "Any interactions if he eats grapefruit
			// with his ARVs?", "… between his ARVs and herbal medicines?" were given the screen of his ARVs (ADR Decision 656)
			return ofTheirSafety && ofNothingElse && !DrugClassTerms.namesSomethingElseOfHers(question, carried, false)
					&& DrugClassTerms.namedIn(DrugClassTerms.withHerGroupsAsHerMedications(question, carried), carried) == null
					&& namesNothingBesideHerGroups(question, carried);
		}
		ofNothingElse &= !DrugClassTerms.namesSomethingElseOfHers(question, carried);
		// Read with her groups as her medications, so what else it names is seen by the rules reading a question about them
		// (ADR Decision 631): "Can I add an NSAID to his blood thinners?" proposes an NSAID, "Does grapefruit juice interact
		// with his statins?" asks of grapefruit juice, "Is klarizom safe with his statins?" of a word in a drug's place.
		String asHers = DrugClassTerms.withHerGroupsAsHerMedications(question, carried);
		if (DrugClassTerms.namedIn(asHers, carried) != null || UnrecognisedDrugName.namesAWordInADrugsPlace(asHers)
				|| QueryScopeRouter.asksOfSomethingElseWithHerMedications(asHers)) {
			return false;
		}
		// Nor what is asked of beside them, named before them — "Do klarizom and his ARVs interact?", "Does grapefruit clash
		// with his statins?" — whose subject is not hers.
		Matcher subject = THE_SUBJECT.matcher(asHers);
		while (subject.find()) {
			if (!MAY_STAND_BEFORE_THEM.matcher(subject.group(1)).matches()) {
				return false;
			}
		}
		Matcher joinedTo = JOINED_TO_THEM.matcher(asHers);
		while (joinedTo.find()) {
			if (!MAY_JOIN_THEM.matcher(joinedTo.group(1)).matches()) {
				return false;
			}
		}
		// Nor what they are asked of with, where that is anything but her medications, each other or anything: "Do his statins
		// interact with food?", "… with any food?", "… with each other and with grapefruit?" ask of food.
		Matcher with = WITH_WHAT.matcher(asHers);
		while (with.find()) {
			if (!WHAT_THEY_MAY_INTERACT_WITH.matcher(asHers.substring(with.end())).lookingAt()) {
				return false;
			}
		}
		ofTheirSafety |= QueryScopeRouter.isInteractionScreening(asHers);
		// Of their interactions, by its words — never "Why were his statins stopped?", "Is his statin dose safe?" or "When
		// were his ARVs and TB drugs changed?", which a safety word alone admits.
		boolean ofTheirInteractions = OF_INTERACTIONS.matcher(question).find()
				|| several && ONE_WITH_ANOTHER_OF_HERS.matcher(question).find() || allRightWithHers;
		return ofTheirSafety && ofTheirInteractions && ofNothingElse && namesNothingBesideHerGroups(question, carried);
	}

	/** Whether {@code question}, each group of hers it names read as her medications — a group the module cannot resolve
	 *  as well, "his previous ARVs" — names nothing else (ADR Decision 656). */
	private static boolean namesNothingBesideHerGroups(String question, List<CrossReactivityGroup> carried) {
		String unresolved = DrugClassTerms.unresolvedGroupOfHers(question, carried);
		// Nor a group of drugs joined to Decision 630's groups by "and" alone, which unresolvedGroupOfHers leaves unsaid: "her
		// ARVs and contraceptives" asked of contraceptives too, and was answered with what the check relates among her ARVs
		// (ADR Decision 705). Beside another class it is said to be unresolved, as before.
		if (unresolved == null && DrugClassTerms.groupOfDrugsJoinedToHers(question, carried) != null) {
			return false;
		}
		String read = unresolved == null ? question : question.replaceAll("(?i)" + Pattern.quote(unresolved), "medications");
		// What she should not take with them, by the router's closed grammar: its negation asks nothing besides them (ADR
		// Decision 757). Never a negation elsewhere, which no word list here may read past.
		if (QueryScopeRouter.asksWhatNotToTakeWithAGroupOfHers(read)) {
			read = NEGATION_OF_WHAT_NOT_TO_TAKE.matcher(read).replaceAll(" ");
		}
		return QueryScopeRouter.namesNothingBesideHerMedications(DrugClassTerms.withHerGroupsAsHerMedications(read, carried));
	}

	/** Who is to be given what to avoid, and why, in {@link QueryScopeRouter#asksWhatNotToTakeWithAGroupOfHers}'s clinician
	 *  form: "avoid giving her because of" (ADR Decision 796). */
	private static final Pattern TO_AVOID_GIVING_HER_WITH = Pattern.compile("(?i)\\b(avoid (?:giving|prescribing|combining|using|"
		+ "starting))(?: (?:she|her|he|him|they|them|the patient|this patient))? (?:with|alongside|because of)\\b");

	/** The negation {@link QueryScopeRouter#asksWhatNotToTakeWithAGroupOfHers} reads (ADR Decision 757). */
	private static final Pattern NEGATION_OF_WHAT_NOT_TO_TAKE = Pattern.compile(
		"(?i)\\b(?:not|shouldn['\u2019]?t|mustn['\u2019]?t|must)\\b");

	/**
	 * Whether {@code question} names a group of her medications — "his BP meds", "his TB drugs" — and is no question the
	 * module answers over that group (ADR Decision 637): it then asks of something the screen of all her medications does not
	 * answer — a class proposed beside them, food, their record — and that screen is not run for it, by the router's safety
	 * words or the model's reading. On the demo replica "Is it safe to give him an NSAID with his BP meds?" and "When were his
	 * BP meds last changed?" were each given his whole screen.
	 */
	public static boolean namesAGroupOfHersNotAskedOf(String question, List<CrossReactivityGroup> carried) {
		return question != null && (!DrugClassTerms.herMedicationGroupsNamed(question, carried).isEmpty()
				|| DrugClassTerms.unresolvedGroupOfHers(question, carried) != null)
				&& !asksOfTheSafetyOfAGroupOfHers(question, carried);
	}

	/**
	 * Whether the screen of her medications runs for {@code question} as a question of a group of hers alone: admitted by
	 * {@link #asksOfTheSafetyOfAGroupOfHers}, and, with her groups read as her medications, naming no other drug class and
	 * no word in a drug's place the data does not recognise — "Do klarizom and his ARVs interact?" runs none (ADR Decisions
	 * 183, 631).
	 */
	public static boolean screensAGroupOfHers(String question, DrugReferenceService service) {
		List<CrossReactivityGroup> carried = service.getCrossReactivityGroups();
		if (!asksOfTheSafetyOfAGroupOfHers(question, carried)) {
			return false;
		}
		String asHers = DrugClassTerms.withHerGroupsAsHerMedications(question, carried);
		return DrugClassTerms.namedIn(asHers, carried) == null && !namesAWordBesideHerGroups(question, service);
	}

	/** Whether a word {@code question} stands where a drug's name would, which the data does not recognise, is a word of
	 *  its own beside her groups — "klarizom" of "Do klarizom and his ARVs interact?" — rather than one of her groups'
	 *  words, "ARVs" of "Do his TB drugs and ARVs interact?" (ADR Decision 631). */
	public static boolean namesAWordBesideHerGroups(String question, DrugReferenceService service) {
		UnrecognisedDrugName unrecognised = UnrecognisedDrugName.in(question, service.getAll());
		if (unrecognised == null || unrecognised.word() == null) {
			return false;
		}
		String asHers = DrugClassTerms.withHerGroupsAsHerMedications(question, service.getCrossReactivityGroups());
		return asHers.toLowerCase(java.util.Locale.ROOT).contains(unrecognised.word().toLowerCase(java.util.Locale.ROOT));
	}

	/** A second thing joined to her medications as asked of with them — group 1, the word right before the joining word —
	 *  "Do klarizom and his medications interact?", "Do grapefruit/his medications interact?", "Is grapefruit alongside his
	 *  medications a risk?"; two groups of hers read "his medications and his medications" (ADR Decision 631). */
	private static final Pattern JOINED_TO_THEM = Pattern.compile("(?i)([\\p{L}'-]+)(?: ?[&/+,] ?| ,? ?(?:and|plus|alongside|"
			+ "beside|together with|taken with|affects?) )(?:(?:any|all|some|each) of )?(?:his|her|their|the patient's|"
			+ "this patient's) medications\\b");

	/** The word joined to her medications that leaves the question about them alone: the rewrite's own "medications", and
	 *  the words that point at them — never "drugs", which names drugs not hers (ADR Decision 631). */
	private static final Pattern MAY_JOIN_THEM = Pattern.compile("(?i)(?:medications|his|her|their|each|any|all|both|either|"
			+ "them|take|taking|taken|give|giving|given|use|using|used|continue|continuing|combine|combining|combined)");

	/** What a question asks interacts with her medications — group 1, the word right before the verb — "Does grapefruit
	 *  clash with his medications?"; never the one asking, "Can you check …" (ADR Decision 631). */
	private static final Pattern THE_SUBJECT = Pattern.compile("(?i)\\b([\\p{L}'-]+) (?:clash|interact|interfere)\\w* with "
			+ "(?:(?:any|all|some|each) of )?(?:his|her|their|the patient's|this patient's) medications\\b");

	/** The word before "interact with her medications" that leaves the question about them alone (ADR Decision 631). */
	private static final Pattern MAY_STAND_BEFORE_THEM = Pattern.compile("(?i)(?:his|her|their|this|each|one|any|all|drug|"
			+ "both|either|these|those|they|he|she|there|it|medications|interactions?|significant|important|serious|major|known|"
			+ "potential|possible|clinically|relevant|notable|harmful|dangerous)");

	/** Each "with" a question carries, whose object {@link #WHAT_THEY_MAY_INTERACT_WITH} reads (ADR Decision 631). */
	private static final Pattern WITH_WHAT = Pattern.compile("(?i)\\bwith ");

	/** What her medications may be asked of with and stay the question's only subject: her own medications, each other,
	 *  anything at all — never "any food", "anything he eats" or "the drugs I am about to prescribe" (ADR Decision 631). */
	private static final Pattern WHAT_THEY_MAY_INTERACT_WITH = Pattern.compile("(?i)(?:(?:(?:any|all|some|each|either|both|"
			+ "none|one) of )?(?:his|her|their|the patient's|this patient's) |each other\\b|one another\\b|"
			+ "(?:anything|something|everything)(?: else)?(?! [\\p{L}])|(?:them|it)\\b|(?:any |all |the )?other (?:medications|meds|"
			+ "medicines|drugs|orders)(?! [\\p{L}])|(?:one )?another(?! [\\p{L}]))");

	/** The words asking of interactions: "interact", "clash", "together", "combine", "DDIs" (ADR Decision 631). */
	private static final Pattern OF_INTERACTIONS = Pattern.compile("\\b(?:interact\\w*|clash\\w*|ddis?|together|combin\\w*|"
			+ "mix\\w*|compatib\\w*|contraindicat\\w*|concurrent\\w*|at the same time|each other|one another|between)\\b",
		Pattern.CASE_INSENSITIVE);

	/** The openers of a question of her medications' record: when, why, who, how long — none asking of their safety, "When
	 *  is it safe to restart his ARVs with his TB drugs?" (ADR Decision 637). */
	private static final Pattern OF_THEIR_RECORD = Pattern.compile("(?i)\\s*(?:when|why|who|since when|how long)\\b");

	/** What may stand between two names of one product's written name: a hyphen, a dash or a slash, spaced or not. */
	private static final String JOINING_A_PRODUCTS_NAMES = " -/\u2013&";
	/** Asked to be all right, as safe, ok or fine — and to be taken, given or continued so: "safe to give", "fine to take his
	 *  TB drugs", "given safely" (ADR Decision 637). */
	private static final String ALL_RIGHT = "(?:(?:safe|ok|okay|fine|alright|all right|compatible)(?: to (?:take|give|use|"
			+ "continue|combine|restart|start)(?: [^?]*?)?)?|safely)";
	/** One group of hers asked to be all right with another — "Are his TB drugs ok with his ARVs?", "Is it fine to take his
	 *  TB drugs with his ARVs?" (ADR Decision 637). */
	private static final Pattern ALL_RIGHT_WITH_ANOTHER_OF_HERS = Pattern.compile("(?i)\\b" + ALL_RIGHT
			+ " (?:with|alongside|beside) (?:his|her|their)\\b");

	/** One group of hers asked to be all right with her other medications — "Are his BP meds safe with his other drugs?"
	 *  (ADR Decision 637). */
	private static final Pattern ALL_RIGHT_WITH_HER_OTHER_MEDICATIONS = Pattern.compile("(?i)\\b" + ALL_RIGHT
			+ " (?:with|alongside|beside) (?:(?:any|all) of )?(?:his|her|their) (?:other|remaining|current other) "
			+ "(?:medications|meds|medicines|drugs|pills|tablets|treatments?)\\b");

	/** A word of safety in a question of her medications' record: "When is it safe to …" (ADR Decision 637). */
	private static final Pattern OF_THEIR_SAFETY = Pattern.compile("(?i)\\b(?:safe|safely|safety|unsafe|risk\\w*|danger\\w*|"
			+ "ok|okay|fine|alright|compatible|harm\\w*|problem\\w*)\\b");

	/** One group of hers taken or safe with another, "Can he take his TB drugs with his ARVs?" — asking of their
	 *  interactions where two groups are named (ADR Decision 631). */
	private static final Pattern ONE_WITH_ANOTHER_OF_HERS = Pattern.compile("\\b(?:with|alongside|beside) (?:his|her|their)\\b",
		Pattern.CASE_INSENSITIVE);

	/** Whether {@code orders} are one order, or several of one drug: one display among them (ADR Decision 623). */
	private static boolean oneDrugIn(Collection<PatientClinicalContext.ActiveDrugOrder> orders) {
		return !orders.isEmpty() && byDisplay(orders).size() == 1;
	}

	/** {@code orders} grouped by display, in their order: one drug per group, however many times it was ordered (ADR
	 *  Decisions 623, 625). */
	public static Map<String, List<PatientClinicalContext.ActiveDrugOrder>> byDisplay(
			Collection<PatientClinicalContext.ActiveDrugOrder> orders) {
		Map<String, List<PatientClinicalContext.ActiveDrugOrder>> grouped =
				new LinkedHashMap<String, List<PatientClinicalContext.ActiveDrugOrder>>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			grouped.computeIfAbsent(order.getDisplay() == null ? "" : order.getDisplay().trim(),
				d -> new ArrayList<PatientClinicalContext.ActiveDrugOrder>()).add(order);
		}
		return grouped;
	}

	/**
	 * The label of the one drug {@code question} asks about where it is a combination named by one name — "co-trimoxazole",
	 * "Bactrim" — so the lead names what was asked about while each line names the ingredient its finding is about (ADR
	 * Decision 282); else {@code null}.
	 */
	public static String combinationAskedAbout(String question, List<DrugReference> questionDrugs,
			PatientClinicalContext context) {
		if (questionDrugs == null || questionDrugs.isEmpty()) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		return asked.size() == 1 && asked.get(0).substances.size() > 1 && asked.get(0).written != null ? asked.get(0).label
				: null;
	}

	/** The words of {@code question} with each of {@code stems} marked a drug's name, where it stands. */
	public static List<String> wordsMarking(String question, Collection<String> stems) {
		String folded = DrugReference.foldedLower(question);
		boolean[] marked = new boolean[folded.length()];
		for (String stem : stems) {
			String word = DrugReference.foldedLower(stem);
			for (int index = DrugReference.wordIndex(folded, word, 0); index >= 0;
					index = DrugReference.wordIndex(folded, word, index + 1)) {
				for (int k = index; k < index + word.length() && k < marked.length; k++) {
					marked[k] = true;
				}
			}
		}
		return markedWordsFrom(folded, marked, 0);
	}
}
