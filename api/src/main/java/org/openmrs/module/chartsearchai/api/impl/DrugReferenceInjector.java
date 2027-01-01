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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.AnswerChip;
import org.openmrs.module.drugsafety.AlreadyOrderedDrug;
import org.openmrs.module.drugsafety.CrossReactivityGroup;
import org.openmrs.module.drugsafety.DateFormatUtil;
import org.openmrs.module.drugsafety.DrugClassNames;
import org.openmrs.module.drugsafety.DrugReference;
import org.openmrs.module.drugsafety.DrugReferenceLoad;
import org.openmrs.module.drugsafety.DrugReferenceService;
import org.openmrs.module.drugsafety.DrugSafetySettings;
import org.openmrs.module.drugsafety.DrugSafetyText;
import org.openmrs.module.drugsafety.DrugSafetyValidator;
import org.openmrs.module.drugsafety.ListedDrugsWithNoActiveOrder;
import org.openmrs.module.drugsafety.OrderStart;
import org.openmrs.module.drugsafety.PairChipExtent;
import org.openmrs.module.drugsafety.PatientClinicalContext;
import org.openmrs.module.drugsafety.PatientClinicalContextBuilder;
import org.openmrs.module.drugsafety.SafetyWarning;
import org.openmrs.module.drugsafety.SafetyWarningReadings;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Part 1 of the drug-reference feature: injects matching {@link DrugReference}
 * entries into the serialized chart as additional numbered records the LLM can
 * cite, so it can ground reference facts (dosing, prose warnings,
 * contraindications, interactions) the same way it grounds chart records.
 *
 * <p>Injection is appended <em>after</em> the retrieved chart records, continuing
 * the citation numbering. A {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_REFERENCE} record
 * carries that resource type so the frontend can render its citation chip distinctly (a side
 * panel, not a chart-tab navigation). That is NOT true of every injected type — an
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_ACTIVE_DRUG_ORDER} record is deliberately the
 * opposite, carrying the patient's real {@code Order} uuid precisely so a client CAN navigate to
 * it like any other chart citation (see below).
 *
 * <p>Since issue #354 one injected kind stands for no record at ALL — a
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_CLASS_NOTE} reports that the QUESTION named a
 * drug class no ENTRY of this dataset is indexed by, so there is nothing for a client to navigate to
 * and its
 * {@code resourceUuid} names the class rather than a row. That field is LOAD-BEARING and not merely
 * a label: {@link org.openmrs.module.chartsearchai.ChartSearchAiUtils#unresolvedDrugClass} reads the
 * response's own {@code unresolvedDrugClass} statement out of it, so writing anything but the bare
 * class name there changes what a client is told. It is raised only where the question resolved no
 * substance, so it never appears beside a {@code drug_reference} record.
 *
 * <p><strong>Adding another kind of injected record?</strong> Its resource type must also be
 * classified by {@link org.openmrs.module.chartsearchai.ChartSearchAiUtils#referenceGroup}, which
 * decides whether a client presents a citation as evidence about the patient or as module-supplied
 * reference material. That method fails safe to <em>chart evidence</em> for types it does not
 * recognise — the wrong default for module-supplied material — so an unclassified injected type is
 * published to clinicians as if it came from the patient's own record, with no error raised. The
 * reflective guard in {@code ChartSearchAiReferenceGroupTest} catches a new
 * {@code RESOURCE_TYPE_*} constant, but it cannot see a bare string literal written here.
 *
 * <p>That one classification also decides whether the citation can be grounding-verified (issue
 * #122): reference material is demote-only, so its verdict is never {@code true}, while chart
 * evidence is graded normally so far as PROVENANCE decides it. Two further axes this classification
 * does not reach each leave a chart-evidence citation ungraded all the same: who made the CLAIM (a
 * citation the MODULE attached, issue #305, drawn by ADR Decision 80 rather than by this javadoc),
 * and whether the RECORD names the drug of the order it is about — the stamp this class writes onto
 * its own {@code active_drug_order} mapping, ADR Decision 93. Both
 * consequences of the classification follow from the single provenance judgement and
 * both are asserted by that guard — they used to be two separate registrations, and the second was
 * missed when {@code safety_finding} was added. Since issue #201 it decides a third thing: a
 * reference-group citation publishes no verdict at all, serializing {@code grounded: null} however
 * it was graded. So classifying a new injected type as reference material silently removes its
 * citations from the grounding signal a client sees — which is correct for module-supplied prose
 * and wrong for the patient's own record, and is one more reason to decide on provenance rather
 * than on "the module injected it". Since issue #229 it also decides prompt COST: the record and
 * character totals {@code ChartSearchAiUtils.referenceSlice} measures, and the audit row carries,
 * are the reference-group ones — so classifying a new injected type here also puts it into the
 * figure an operator reads as this module's share of the context window.
 *
 * <p>The kinds injected today are not all module-supplied: a {@code drug_reference} entry, a
 * {@code safety_finding} and, since issue #354, a {@code drug_class_note} present as reference
 * material, while an {@link ChartSearchAiConstants#RESOURCE_TYPE_ACTIVE_DRUG_ORDER} record is the
 * patient's own active order (read from {@code OrderService} when the chart cannot substantiate it —
 * see {@link #unrepresentedActiveOrders}) and so deliberately presents as chart evidence. For that
 * one the fail-safe default happens to be the correct classification; the decision is recorded
 * explicitly in the guard test rather than left to the default. Read the list off that guard's own
 * recorded decisions rather than off this sentence, which is prose and can go stale.
 *
 * <p>Matching is deterministic and age-gated:
 * <ul>
 *   <li><b>Question-driven</b> — an alias hit against the query text.</li>
 *   <li><b>Patient-driven</b> — the reference entries the patient's active orders resolve to, which
 *       since issue #151 is whatever {@code DrugReferenceService.findForActiveOrders} answers (an ATC
 *       code hit OR any name the order carries — its coded drug's, the free text a clinician typed,
 *       or its concept's) rather than the ATC hit alone, so this layer and
 *       {@link DrugSafetyValidator} cannot disagree about which orders the patient has.</li>
 * </ul>
 * Numeric dosing is rendered only when an age band matches the patient's age, so
 * a pediatric maximum is never surfaced for an adult query; contraindication and
 * interaction facts (which are not age-specific) are still rendered.
 */
@Service("chartSearchAi.drugReferenceInjector")
public class DrugReferenceInjector {

	private static final Logger log = LoggerFactory.getLogger(DrugReferenceInjector.class);

	/**
	 * Per-entry character budget for the rendered {@code Interactions:} section. Bounds the
	 * grounding text a single reference line contributes to the prompt so a broad dataset cannot
	 * overflow the LLM context window; the deterministic {@link DrugSafetyValidator} still reads
	 * every interaction off the entry, so nothing is lost from safety checking. How many the record
	 * does not name is reported on the {@link RecordMapping} as a field — never as a text tail, which
	 * the model recited into answers (issue #117). Note that this budget is not the only reason a
	 * partner goes unnamed, nor usually the main one: the last segment of {@code render} represents the
	 * whole dataset tail with a single partner whenever anything patient-specific was shown, and with at
	 * most {@link #MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC} of them when nothing was, so most of
	 * that count is normally "not relevant to this patient" rather than "did not fit".
	 *
	 * <p>Two guarantees override the budget, so the rendered length is the cap plus a bounded
	 * overshoot rather than a hard ceiling — see {@code render}: every partner the patient is
	 * actually on is represented, and the dataset tail renders alongside them in the compact
	 * {@code name (Severity)} form — one partner where anything patient-specific was shown, up to
	 * {@link #MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC} where nothing was (issue #355). Breadth
	 * is all the tail is there for either way.
	 * <b>Represented is not the same as rendered in full</b>, and the two segments that represent her
	 * own partners differ in how: a PROMOTED note takes its full text while the budget allows and the
	 * compact {@code name (Severity)} form when it will not fit, while a note the floor filtered takes
	 * its full text only if it is the first of its segment (issue #357 — the rest state the rating
	 * alone, because at the shipped floor they would otherwise all state one sentence).
	 *
	 * <p><b>Per record, and nothing bounds how many records there are.</b> N records cost N times
	 * this. That is a deliberate standing decision rather than an omission — issue #229 asked for a
	 * cap in the shape of {@code drugsafety.maxPairWarnings} and it was declined; ADR Decision 57 is canonical for
	 * the measurement and the argument, and is not restated here. What replaces it is a durable
	 * observable: {@code ChartSearchAiUtils.referenceSlice} measures the assembled chart and the
	 * figure reaches the audit row, so the cost is readable per answer without a log level.
	 */
	static final int MAX_INTERACTION_RENDER_CHARS = 1500;

	/**
	 * How many dataset-tail partners the record NAMES when nothing patient-specific was shown — when no
	 * partner of this entry is one the patient is on at all, whether by a rule the severity floor
	 * admits or by one it filtered. That is {@link OrderedInteractions#nothingPatientSpecific()}, the
	 * condition issue #357 put in place of "nothing promoted", and this is the arrangement that issue
	 * left to issue #355 (see {@link #renderTier} for the partition and api/impl/CLAUDE.md for the division).
	 *
	 * <p><b>A note on the provenance labels below and in this change's other measurements.</b> Where one
	 * names {@code origin/main at 85da86fb}, that is the tree it was TAKEN on — issue #357's fix, the
	 * base this change was re-based onto. {@code origin/main} has advanced since (issue #354's fix,
	 * {@code a2c73956}), and each figure was re-run there and is unchanged, because #354 touches
	 * neither {@code render}'s interaction segments nor {@code orderedInteractionNotes}. Re-measure
	 * rather than trusting that where a later base touches either.
	 *
	 * <p><b>Issue #355.</b> Until it, that case spent the whole {@link #MAX_INTERACTION_RENDER_CHARS}
	 * budget on FULL mechanism paragraphs for whichever partners sat at the head of the entry's
	 * dataset order, on the rationale that with nothing patient-specific "the general material IS its
	 * content". Measured live on the 3.7.1 standalone (2026-09-01, full 19 MB KB): a patient on three
	 * ARVs asked "Can I give this patient Metformin for diabetes?" and got a 1512-character Metformin
	 * record that was nothing but mechanism prose about ketoconazole, ketoprofen, ketorolac,
	 * ketotifen and labetalol — the head of that entry's partner list, an alphabetical accident —
	 * which the model recited. The question was patient-specific; what the record answered with was
	 * dataset position. The mechanism text is the actionable half only for a partner the patient is
	 * actually on, and issue #117 records this model garbling long verbatim copies while reciting
	 * them, so every irrelevant paragraph offered is a paragraph of mangled clinical prose a
	 * clinician may be shown.
	 *
	 * <p><b>That live chart no longer reaches this branch, and the defect it showed is still live on
	 * one that does.</b> Re-measured 2026-09-02 through the real {@code DdiDrugReferenceSource.parse}
	 * of the shipped knowledge base and the real {@code injectRecords} on {@code origin/main} at
	 * {@code 85da86fb}: DDInter files all three ARVs as {@code Unknown}-rated partners of Metformin, so
	 * since issue #357 they are the chart-named segment, {@code tailStart} is 3, and that record is 215
	 * characters. The reproduction above stands as the record of what was seen; what closes that
	 * particular chart is #357. The defect this constant addresses is what remains: a chart naming NO
	 * partner of the entry, which is the ordinary case, since a question about a drug the patient is not
	 * on is the ordinary question. Its witness, measured the same day through the real
	 * {@code injectRecords} over the bundled 16-drug DDInter excerpt for a patient on no active order
	 * asking about Ibuprofen: 1432 characters on {@code origin/main}, two full mechanism paragraphs
	 * about lisinopril and metformin, neither of them hers, against 193 characters naming five partners
	 * on this head.
	 *
	 * <p><b>Why a handful rather than the ONE the other branch renders.</b> There, a patient-specific
	 * segment has already carried the patient-specific content and the tail only has to say that
	 * others exist.
	 * Here the tail IS the record, and a single name reads as this drug's only interaction — which is
	 * what the test replaced by issue #355 warned the obvious simplification would do to every entry
	 * the patient has no overlap with, the common case. The value is a judgement and not a
	 * measurement: enough that the section reads as an open list, few enough that the tail costs on
	 * the order of a hundred characters against the 1500 this branch used to spend.
	 *
	 * <p><b>What the suite does and does not decide about it</b> (re-measured 2026-09-02 on the tree
	 * that merges issue #357's three-segment partition, by mutating this line and running
	 * {@code mvn -o clean install} from the repository root, from clean, once per value). At 1 and at 2
	 * the suite reddens — the entry-stripping argument above, made concrete. At 3, 4, 5 and 6 it is
	 * green. So the lowest value the suite admits is 3, it does not distinguish 3 from 5, and no case
	 * bounds it from above at 5 either: do not read 5 as pinned. An earlier wording of this paragraph
	 * put the bound "somewhere under 3", inferred from the one value between 1 and 3 that it had not
	 * run.
	 *
	 * <p><b>Mutate the line and read the failures; do not trust a list of them.</b> An earlier version
	 * of this paragraph enumerated the cases, and the enumeration went stale inside this very change —
	 * giving {@link #SEVERITY_DESCENDING} its naming key moved a nameless rule to the back of the
	 * tail, so a case that reddened at 1 before the key stopped reddening after it, while the comment
	 * still named it.
	 *
	 * <p>A COUNT and not a budget, because the budget is still applied beside it: see {@code render}
	 * for why both are needed.
	 *
	 * <p><b>A consequence outside this class, measured and not closed.</b> The compact form fits MORE
	 * partner names into a much smaller record — re-measured 2026-09-02 through the real
	 * {@code injectRecords} over the bundled 16-drug DDInter excerpt, for a patient on no active order
	 * asking about Ibuprofen: the record names 2 partners in 1432 characters on {@code origin/main} at
	 * {@code 85da86fb} and 5 in 193 on this head, with {@code withheldInteractions} 13 and 10 — and
	 * every name in a record this module INJECTED is part
	 * of the corpus {@code DrugSafetyValidator.isEchoOfAttributableRecord} treats as something the
	 * model may merely have repeated back (issue #105). <b>That corpus is not citation-gated</b>:
	 * since issue #360 it is every recitable reference record in the chart whether the answer cited it
	 * or not ({@code DrugSafetyValidator.isRecitableReferenceMaterial}), so the widening recorded here
	 * reaches an uncited answer too. So a mention that used to be read as a proposal can now be read
	 * as an echo, and <b>this change is what silences it, on the CITED answer and on the uncited one
	 * alike.</b> Measured 2026-09-02 through the real {@code injectRecords} and the real
	 * {@code DrugSafetyValidator.validate}, with the real bundled cross-reactivity groups, over that
	 * excerpt: a patient allergic to warfarin and on no active order asked "Can she take ibuprofen?"
	 * raises a recorded-allergy contraindication chip on the merge base and none on this head — and
	 * the two answer shapes, "Ibuprofen interacts with warfarin [2]" and the same sentence without the
	 * bracket, move together in both trees — chip raised in both shapes on {@code origin/main} at
	 * {@code 85da86fb}, in neither on this head. What moved is which partners the record names: the
	 * base's record names lisinopril and metformin, this head's names methotrexate, warfarin, aspirin,
	 * lisinopril and metformin. Issue #360 is why
	 * the BRACKET no longer makes a difference — it is what stopped that corpus being citation-gated,
	 * two sentences above — and it is not why the chip is gone; an earlier wording of this paragraph
	 * attributed the uncited half to it, which would tell a reader that half was settled upstream and
	 * needed no checking here. That is issue #105's contract rather than a gap opened here, and it IS
	 * pinned —
	 * {@code ActiveOrderContraindicationChartTest.aRecitedPartnerThePatientIsNotTakingGainsNoContraindicationCheck}
	 * asserts exactly that shape, a drug the patient is allergic to but not taking, recited out of an
	 * injected record, raising no chip. What issue #355 changes is only which drugs the record names,
	 * so the contract reaches more of them. Recorded because the widening is this change's; issue #360
	 * is closed and its fix is on main, so this is a settled contract rather than a deferral — do not
	 * read it as an unpinned loss.
	 *
	 * <p>One more consequence for a reader of the audit table: {@code reference_slice_chars} falls
	 * sharply for a record with nothing patient-specific to show, so rows either side of this change are
	 * not comparable in that column.
	 *
	 * <p><b>A pre-existing naming collision (issue #196) that issue #355's own verify table read as
	 * closed by this constant, and is not — recorded here, not fixed.</b> The shipped
	 * KB files two different DrugBank substances, {@code Ketoconazole} and {@code Levoketoconazole},
	 * under one {@code rxnorm_name} ({@code ketoconazole}) — one of the families
	 * {@code DdiDrugReferenceSource.substanceIds} withholds a substance id for, because more than one
	 * DrugBank id shares the name; that method's javadoc carries the measurement over the shipped KB. {@code DdiDrugReferenceSource} builds each row's match
	 * token from that shared {@code rxnorm_name}, so {@code DrugSafetyValidator.partnerLabel} names
	 * both rows alike and {@code DrugReferenceInjector.onePerPartner} folds them onto whichever is
	 * rated more severely — repairing that is issue #196's, and neither {@code partnerLabel} nor
	 * {@code onePerPartner} nor {@code DdiDrugReferenceSource} was touched to record this.
	 *
	 * <p>Issue #355's own verify-table row (d) called that collision "fixed absent" on Metformin, on the
	 * reasoning that DDInter rates the fold's survivor Moderate and five Major partners sit ahead of it,
	 * so a severity-descending capped tail would drop it. <b>That reasoning does not reach the
	 * arrangement row (d) was taken on, and the merge with issue #357 is where that became visible.</b>
	 * Re-measured 2026-09-02 through the real {@code DdiDrugReferenceSource.parse} of the shipped
	 * knowledge base (2283 entries) and the real {@code injectRecords}, for a patient on Lamivudine
	 * 150mg / Nevirapine 200mg / Stavudine 30mg — the three drugs the ticket's own reproduction puts on
	 * the chart — asking "Can I give this patient Metformin?", the record is 215 characters with
	 * {@code withheldInteractions} 662 and reads
	 * {@code Interactions: lamivudine (Unknown severity interaction (DDInter 2.0; no mechanism
	 * description on file).); nevirapine (Unknown); stavudine (Unknown); ketoconazole (Moderate).} The
	 * same question about Lisinopril gives 213 characters, {@code withheldInteractions} 728, and
	 * {@code ketoconazole (Major)} in the same slot (since issue #564 that slot renders after
	 * {@link #DATASET_TAIL_LEAD} rather than inside the list; ADR Decision 132). Both outputs are
	 * BYTE-IDENTICAL on
	 * {@code origin/main} at {@code 85da86fb} and on this head.
	 *
	 * <p>So on that chart the three ARVs are the CHART-NAMED segment issue #357 added, {@code tailStart}
	 * is 3, and the tail renders its single dataset-order representative — this constant is not consulted
	 * and neither is the severity ordering beside it. {@code ketoconazole} is named, at
	 * {@code Levoketoconazole}'s rating under {@code ketoconazole}'s name, which is the collision. What
	 * the compact form still withholds is a mechanism paragraph naming {@code levoketoconazole} by
	 * itself: {@code name (Severity)} carries no such paragraph, so the record ends up with nothing that
	 * distinguishes the two rows the fold collapsed. That absence is what row (d) recorded; it is
	 * reached by the one-representative rule rather than by this cap. Issue #355 changes which drugs get
	 * named where nothing patient-specific was shown, and does not touch the rating a fold prints — so
	 * this is issue #196's to repair, and the arrangement is issue #357's.
	 */
	static final int MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC = 5;

	/** The lead of the reading's first section: a clause this patient's chart records. */
	static final String RECORDED_READING_LEAD = " Recorded for this patient: ";

	/** The lead of the reading's second section: a clause this patient's chart does NOT record. */
	static final String NOT_RECORDED_READING_LEAD = " Not recorded for this patient: ";

	/** The lead of the reading's third section (issue #269): a clause the patient's chart matched, but
	 *  which nothing corroborates — see {@link #contraindicationSections} and {@link #corroborated}.
	 *
	 *  <p>It asserts no contraindication and denies none, and is worded as a CONTRAST for issue #244's
	 *  reason: the record says what the match rests on and leaves the sentence a fact about the EVIDENCE.
	 *  It does speak ABOUT the chart — "Matched in this patient's chart" — which is what puts it on the
	 *  {@code drugSafety} switches' side of {@link #render}'s divide, with the two sections beside it
	 *  ({@code InjectedContraindicationCorroborationToggleContextTest}).
	 *
	 *  <p><b>What it must not be is a CATEGORICAL about the chart.</b> An
	 *  earlier wording said "not by a recorded allergy to this drug", and that is a categorical the
	 *  chart can contradict: both of {@link #corroborated}'s ALLERGY legs can miss a recorded allergy
	 *  that really does name the drug, because the first sees only the witnesses of THIS rule's token
	 *  and the second is narrowed by {@link DrugReferenceService#findImpliedSubstances}. Its condition
	 *  leg (issue #309) can miss a recorded condition the same way — a prefix or suffix compound IS the
	 *  finding the rule is about and carries the token inside a longer word — so the non-categorical
	 *  FRAMING carries over to that section. <b>The WORDS do not, and that is a trade rather than a
	 *  fit</b>: for a condition rule the token names no drug, so "a record of this drug" names a
	 *  corroboration the module never attempts. See {@link #FINDING_UNCORROBORATED_MATCH}, whose
	 *  javadoc argues the trade, and ADR Decision 73, which records it. Measured on a
	 *  curated arrangement — an entry aliasing {@code ketoconazole} and ruling on another of its own
	 *  names, beside an allergy recorded as {@code Ketoconazole} that {@code matchesDrugName} accepts —
	 *  the record denied an allergy the chart holds. It claims no MECHANISM either, for the same
	 *  reason: neither leg fails only by a mid-word accident.
	 *
	 *  <p>Three constants rather than three literals so that every assertion about a section can read
	 *  the words a model reads. That is NOT what makes a reword visible — a suite that reads all three
	 *  from here compares a constant to itself, which was measured: rewording this one left the whole
	 *  api suite green. What makes a reword visible is one case asserting the LITERALS,
	 *  {@code InjectedContraindicationCorroborationTest.theThreeSectionLeadsAreTheWordsAModelReads} —
	 *  the arrangement {@code ChartSearchAiAuditSearchModeTest} uses for the four search-mode spellings
	 *  and for the same reason. */
	static final String UNCORROBORATED_READING_LEAD =
			" Matched in this patient's chart but not corroborated as a record of this drug: ";

	/** The lead of the dataset tail's own section (issue #564), rendered only where the record ALSO
	 *  shows something patient-specific — where nothing is, the tail is the whole record and there is
	 *  nothing of hers to keep it apart from, so {@code render}'s other branch leaves it in
	 *  {@code Interactions:}.
	 *
	 *  <p>Until #564 the one representative was the last item of the SAME list as her own partners,
	 *  with the same punctuation, and the model read the list whole: captured live on the 3.7.1
	 *  standalone, a patient whose active orders include lidocaine, metoclopramide, neomycin and
	 *  tiotropium, asked whether to start clarithromycin, was answered with all five of
	 *  {@code Interactions: lidocaine (Unknown …); metoclopramide (Unknown); neomycin (Unknown);
	 *  tiotropium (Unknown); ivosidenib (Major).} as "the following interactions", so the answer's only
	 *  rated interaction was a Major with a drug she does not take.
	 *
	 *  <p>It states what the MODULE established — {@code namesActiveDrug} is false for every rule in the
	 *  tail — and never that she is not on the drug: the match can miss a prescription it cannot read,
	 *  and {@link #UNCORROBORATED_READING_LEAD}'s javadoc records why a categorical about the chart was
	 *  dropped from that lead.
	 *  "Other interactions" rather than a noun for the partner, because the slot can hold an
	 *  operator-authored rule with no token and no ATC, which renders as a paragraph naming no drug.
	 *  ADR Decision 132. */
	static final String DATASET_TAIL_LEAD = " Other interactions, not matched to this patient's active medications: ";

	/** querystore's resource type for a drug-order document (its {@code DrugOrderRecordSerializer}
	 *  contract), which the chart carries through unchanged. The type the active-order
	 *  reconciliation looks for, and the type it asks the chart's completeness declaration about.
	 *
	 *  <p>Reads {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_ORDER} rather than spelling the
	 *  string again, because since issue #317 this filter and
	 *  {@code QueryStoreChartBuilder}'s order-currency scoping have to agree: the substantiation test
	 *  below AND-s the rendered prose with the builder's own order read, and that read is attached
	 *  only to records of the type the builder recognised. Spelled apart, a change to one would leave
	 *  the other's half of the AND with no mapping to look at — no error, no count out of place, just
	 *  a condition that quietly stops narrowing. */
	private static final String QUERYSTORE_DRUG_ORDER_TYPE = ChartSearchAiConstants.RESOURCE_TYPE_DRUG_ORDER;

	@Autowired
	private DrugReferenceService drugReferenceService;

	/** Test seam: production wires {@link DrugReferenceService} via {@link Autowired}. */
	void setDrugReferenceService(DrugReferenceService drugReferenceService) {
		this.drugReferenceService = drugReferenceService;
	}

	@Autowired
	private DrugSafetyValidator drugSafetyValidator;

	/** Test seam: production wires {@link DrugSafetyValidator} via {@link Autowired}. */
	void setDrugSafetyValidator(DrugSafetyValidator drugSafetyValidator) {
		this.drugSafetyValidator = drugSafetyValidator;
	}

	/**
	 * The deterministic safety findings this question raises, as citable records.
	 *
	 * <p>Rationale, measured. {@link DrugSafetyValidator} computes the safety join correctly every
	 * time, but it runs <em>after</em> the answer, so the model is asked to re-derive a conclusion the
	 * module already holds — and it does not. The eval README records 0 joins across 21 baseline
	 * cells; on 2026-07-30 two live cases abstained with the evidence rendered, cited and provably
	 * readable (a patient on simvastatin asked about clarithromycin, 0/6; a patient with a severe
	 * aspirin allergy asked about ibuprofen, 0/4, while quoting the NSAID family list back verbatim
	 * when asked). Supplying more evidence is measurably not the lever, and three prompt variants
	 * regressed. So the finding becomes a record: reporting a line already in front of it is something
	 * the model does reliably.
	 *
	 * <p>Computed by calling {@code validate} with an EMPTY answer — the production path, unmodified.
	 * That makes the drugs in play exactly the question-named ones (the answer contributes none), and
	 * runs the contraindication and interaction passes while contributing no dose-excess warning,
	 * which is correct: a dose warning is about a dose the answer proposes, and there is no answer yet.
	 * No second definition of any safety rule is introduced.
	 *
	 * <p>A question that names no drug is therefore not automatically finding-free. Two checks in
	 * {@code validate} have no drug in play at all, and both reach this pass:
	 * <ul>
	 *   <li>the patient's own active orders screened against EACH OTHER when the question asks to be
	 *       screened for interactions (issue #113) — that gate reads the QUESTION only;</li>
	 *   <li>the patient's own active orders checked against their own allergy and condition records
	 *       (issue #143, {@code DrugSafetyValidator.addActiveOrderContraindications}) — whose SUBJECTS
	 *       read only the chart, and whose bound reads the response's subject matter. It does read the
	 *       drugs-in-play set, but only to skip what the loop above has already covered; see the
	 *       parenthetical below.</li>
	 * </ul>
	 * The first cannot differ between this pre-answer pass and the post-answer chips pass. The second
	 * CAN, and only in the safe direction: this pass calls {@code validate} with an EMPTY answer, so
	 * its subject matter is the question alone, while the chips pass adds the answer and the records it
	 * cited — a superset of the same texts, with the three question-derived widenings identical either
	 * way. Every test {@code SubjectMatter} applies is monotone in those texts, so the findings of this
	 * pass are a SUBSET of the chips beside the answer. That is the direction this property exists for:
	 * a finding in the prompt is never asserted without a chip beside the answer. The converse — a chip
	 * whose record was not in the prompt — the drug-in-play arm above has always allowed, since a drug
	 * only the ANSWER names cannot be known before there is an answer. Pinned by the drugsafety module's
	 * {@code SubjectMatterScopedContraindicationTest
	 * .aCallersPreAnswerFindingsAreASubsetOfTheChipsBesideTheAnswer}, over an arrangement whose
	 * pre-answer set is deliberately NON-empty — the first version of that case asserted zero findings
	 * and then iterated them, so it pinned nothing. (The #143 arm skips a drug already in play, so a
	 * question naming one of the patient's own orders moves that chip from this arm to the drug-in-play
	 * loop rather than adding or dropping one — the same chips, from a different arm.)
	 *
	 * <p><b>A THIRD channel carries this patient's own contraindication findings into the prompt, and
	 * it is neither of those.</b> {@link #contraindicationSections} marks a rendered clause "Recorded
	 * for this patient" on an injected {@code drug_reference} record, off
	 * {@code DrugSafetyValidator.recordedContraindicationKind} and — since issue #269 for a self-named
	 * allergy rule, and since issue #309 for a condition rule — {@link #corroborated}, which NARROWS
	 * that match rather than adding a second route to
	 * the marking: a clause the match reaches and corroboration does not takes a third section instead,
	 * claiming nothing about the patient. That method's javadoc
	 * used to call the marking exact — "which is exactly when the ledger raises a chip for that key" —
	 * and the order leg no longer satisfies it: {@link #matchingEntries} admits an active order that
	 * merely SHARES a class with a question-named drug, such an entry is not in the drugs-in-play set,
	 * so its chip goes through {@code SubjectMatter} while the clause is marked regardless. The
	 * statement the record makes is still true (the chart does record it), and the residue is bounded:
	 * no two entries of the bundled curated file share a level-4 subgroup or the shipped NSAID group,
	 * and the {@code ddinter} and {@code atc} sources publish no contraindication rules at all, so it
	 * takes a deployment-authored dataset relating two entries. Stated rather than left to be
	 * rediscovered, because it is the one place a patient-specific contraindication can still reach the
	 * prompt with no chip beside it, and a wider curated file is the documented expansion path.
	 *
	 * <p>The list is empty whenever the deterministic layer finds nothing, so a question that nothing
	 * bears on gains no record and its abstention survives by construction rather than by prompt
	 * wording — the direction issue #107 guards.
	 */
	List<SafetyWarning> preAnswerFindings(PatientClinicalContext context, String question) {
		return preAnswerFindings(context, question, null);
	}

	/**
	 * As {@link #preAnswerFindings(PatientClinicalContext, String)}, for a caller that has already
	 * resolved the patient's active orders to their reference entries and so can spare the validator
	 * deriving them a second time (issue #255). {@link #injectRecords} passes a non-null list through
	 * the overload below, which also hands over the chart's records; the two-argument overload above
	 * reaches this one too.
	 *
	 * @param orderEntries that resolution, or {@code null} to let the validator resolve for itself.
	 *        It must be the resolution of {@code context}'s own orders; see the validator's own
	 *        parameter javadoc for why the list travels and the enriched CONTEXT deliberately does
	 *        not.
	 */
	List<SafetyWarning> preAnswerFindings(PatientClinicalContext context, String question,
			List<DrugReference> orderEntries) {
		return preAnswerFindings(context, question, orderEntries, null);
	}

	/**
	 * As above, additionally handing the validator the chart's records — which {@link #injectRecords}
	 * holds and every other caller does not. With an empty answer nothing the validator reads off
	 * them for its echo test or its subject matter can fire, so what they add is the one thing it
	 * reads off a record regardless of the answer: whether the chart holds a drug in play only as an
	 * order no longer in force (issue #472), so the record the model reads states the same referent
	 * as the chip beside the answer.
	 */
	List<SafetyWarning> preAnswerFindings(PatientClinicalContext context, String question,
			List<DrugReference> orderEntries, List<RecordMapping> chartMappings) {
		return preAnswerFindings(context, question, orderEntries, chartMappings, null);
	}

	/**
	 * As above, additionally handing the pass a sink it states the drugs the question lists that her chart
	 * holds no active order for into (issue #515) — {@link #injectRecords}' call, which stamps them on the
	 * chart it builds. Through the validator's seven-argument seam, which supplies the scope its six-argument one
	 * does (ADR Decision 847).
	 */
	List<SafetyWarning> preAnswerFindings(PatientClinicalContext context, String question,
			List<DrugReference> orderEntries, List<RecordMapping> chartMappings,
			ListedDrugsWithNoActiveOrder.Sink listedSink) {
		return preAnswerFindings(context, question, orderEntries, chartMappings, listedSink, null);
	}

	/**
	 * As above, additionally handing the validator a sink for its interaction extent — {@link #injectRecords}'
	 * call, which composes an answer from the pairs below the severity floor where nothing else was found (ADR
	 * Decision 142).
	 */
	List<SafetyWarning> preAnswerFindings(PatientClinicalContext context, String question,
			List<DrugReference> orderEntries, List<RecordMapping> chartMappings,
			ListedDrugsWithNoActiveOrder.Sink listedSink, PairChipExtent.Sink pairExtentSink) {
		// Gated on the SAME toggle that gates the chips, because the two must never disagree. The
		// validator's entry points that take a Patient check this GP; the context-taking one used here does
		// not, so without this an operator setting drugsafety.checksEnabled=false would switch the chips off
		// while findings kept flowing into the prompt — the answer asserting "not safe due to a Major
		// interaction [232]" with no chip beside it. That is precisely the chip-versus-prose divergence
		// this whole change exists to remove, reappearing silently and only under a non-default config.
		if (drugSafetyValidator == null || !DrugSafetySettings.areChecksEnabled()) {
			return Collections.emptyList();
		}
		return drugSafetyValidator.validate("", QuestionSafetyCheckRequest.reading(question), context, chartMappings,
				orderEntries, pairExtentSink, listedSink);
	}

	/**
	 * Production entry point: injects reference records into {@code chart} for the
	 * given patient and question when the feature is enabled. Reads the patient's
	 * clinical context (active orders) for patient-driven matching. Returns the
	 * chart unchanged when the feature is off or nothing matches. Fails safe: the
	 * injection is an additive enrichment, so any unexpected error degrades to the
	 * unmodified chart rather than failing the query.
	 *
	 * <p><b>There is deliberately no three-argument overload beside this one</b> (issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/247">#247</a>). The
	 * sink was added by widening this signature in place rather than by adding an arity, because
	 * this repo has already measured what the alternative does: {@code DrugSafetyValidator.validate}
	 * kept its narrower arity when the pair-extent sink arrived, and the test doubles overriding it
	 * went silently inert on the production path — "the rest passed while stubbing nothing, and two
	 * of them were still doing so after a review of the commit that added the overload". Widening
	 * in place turned every double overriding this method into a compile error instead of a green
	 * test that stubs nothing.
	 *
	 * <p><b>No tally of them is published — not here, not in the ADR — and the omission is the
	 * correction.</b> Two counts were published and both were wrong, each by the same derivation:
	 * grepping the change's diff for removed {@code public PatientChart inject(PatientChart, Patient,
	 * String)} declarations. That literal cannot see a double written with the fully-qualified
	 * return and parameter types, so it files those under CALL SITES — the side of the split the
	 * argument rests on being NOT evidence. What the decision turns on is the UNIT and not the
	 * size: a double OVERRIDING this method is evidence, because an overload would leave it
	 * compiling and silently inert on the production path; a plain three-argument CALL SITE is
	 * not, because an overload would leave it compiling and correct. Both populations move with
	 * the test tree in any case. To measure either, restore the test tree to its pre-widening
	 * state against the widened signature and compile — javac reports each double as "does not
	 * override or implement a method from a supertype" and each call site as "cannot be applied to
	 * given types". Never by grep.
	 *
	 * @param readStatus a caller-supplied one-slot accumulator the pass states its chart-read
	 *        verdict into, or {@code null} from a caller that does not publish it.
	 *        {@link ChartReadStatus} is the mechanism;
	 *        {@code ChartSearchService.ChartAnswer.getChartReadForSafety()} is canonical for what
	 *        each of its three answers means.
	 *        It is the caller's per-call object and never a field: this bean is a Spring singleton
	 *        (issue #172). Recorded as soon as the context exists and BEFORE the injection runs, so
	 *        a pass that throws while rendering still reports the read that did happen; a pass that
	 *        returns before building a context, or throws while building one, states nothing.
	 */
	public PatientChart inject(PatientChart chart, Patient patient, String question,
			ChartReadStatus readStatus) {
		return injectKeepingWhatBearsOn(chart, patient, question, readStatus, null);
	}

	/**
	 * Which of the findings about the one drug a question names bear on what it asks of that drug — the rash it causes, a
	 * reason to stop it — as the model judges them (ADR Decision 613). Supplied by {@code LlmInferenceService}, which holds
	 * the model; the injector asks it only of a question {@link QueryScopeRouter#asksWhatADrugDoesToHer} reads.
	 */
	public interface FindingRelevance {

		/**
		 * @param question the clinician's question
		 * @param findings each finding's detail, as the model will read it
		 * @return the indexes into {@code findings} that bear on the question, or {@code null} where no judgement could be
		 *         made — every finding then stands as before
		 */
		Set<Integer> bearingOn(String question, List<String> findings);
	}

	/**
	 * {@link #inject(PatientChart, Patient, String, ChartReadStatus)}, keeping of the findings about the drug a question
	 * asks what it does to her only those {@code relevance} judges to bear on it (ADR Decision 613). {@code null} judges
	 * nothing. A name of its own and not a second arity of {@code inject}, which keeps one so a test double written
	 * against a stale signature fails to compile (issue #247); {@code LlmInferenceService} calls it only for a chart
	 * {@code inject} stamped {@link PatientChart#asksWhatADrugDoesToHer}, which a substituted injector never does.
	 */
	public PatientChart injectKeepingWhatBearsOn(PatientChart chart, Patient patient, String question,
			ChartReadStatus readStatus, FindingRelevance relevance) {
		try {
			if (chart == null || !DrugSafetySettings.isDrugReferenceEnabled()) {
				return chart;
			}
			PatientClinicalContext context = PatientClinicalContextBuilder.build(patient);
			// Stated as soon as the context exists and BEFORE the injection runs (issue #247): the
			// read is what this reports, so a pass that throws while rendering has still read the
			// chart and must still say so. Above this line there is nothing to report — no context
			// was built — and the sink's own null is the honest answer there.
			if (readStatus != null) {
				readStatus.record(context.chartReadForSafety());
			}
			// The order history is read only where a question asks whether she has ever taken a drug (ADR Decision 154),
			// so every other question costs what it did.
			return injectRecords(chart, context, question, () -> PatientClinicalContextBuilder.buildOrderHistory(patient),
				relevance);
		}
		catch (RuntimeException e) {
			log.warn("Drug-reference injection failed; leaving the chart unmodified — the answer path is never broken",
					e);
			return chart;
		}
	}

	/**
	 * Pure injection over an explicit clinical context — no OpenMRS context read —
	 * so the matching/rendering logic is unit-testable. Honours the
	 * {@code injectFromQuery} / {@code injectFromOrders} toggles.
	 */
	PatientChart injectRecords(PatientChart chart, PatientClinicalContext rawContext, String question) {
		return injectRecords(chart, rawContext, question, null);
	}

	/**
	 * {@link #injectRecords(PatientChart, PatientClinicalContext, String)}, with {@code orderHistory} supplying every
	 * drug order the patient ever had ({@code PatientClinicalContextBuilder.buildOrderHistory}) for the one answer that
	 * needs it, read only if asked (ADR Decision 154). {@code null} composes no such answer.
	 */
	PatientChart injectRecords(PatientChart chart, PatientClinicalContext rawContext, String question,
			Supplier<PatientClinicalContext> orderHistory) {
		return injectRecords(chart, rawContext, question, orderHistory, null);
	}

	/** {@link #injectRecords(PatientChart, PatientClinicalContext, String, Supplier)}, judging the findings of a question
	 *  asking what one drug does to her with {@code relevance} (ADR Decision 613). */
	PatientChart injectRecords(PatientChart chart, PatientClinicalContext rawContext, String question,
			Supplier<PatientClinicalContext> orderHistory, FindingRelevance relevance) {
		// A giving verb misspelt is the verb, for every reading of the question's text below (ADR Decision 527).
		question = QueryScopeRouter.withMisspeltVerbsSpelled(question);
		// The same resolution DrugSafetyValidator.validate applies, for the same reason
		// (issue #136): orderedInteractionNotes decides which interactions to promote through
		// PatientClinicalContext.hasActiveDrug, so a context without the reference names here would
		// promote a different set of partners than the chips name — the exact chip-versus-prose split
		// that method's javadoc exists to rule out.
		// Resolved once and kept, and since issue #255 once for the whole PASS: this list is handed to
		// the validate below rather than derived a second time there. orderedInteractionNotes
		// groups a partner by the active-order ENTRY the rule names (issue #190 item 2), which is the
		// chip's own key, so these entries have to be the same resolution the names above come from —
		// two resolutions is how the record and the chip come to disagree about which rows are one
		// partner, which is the very thing that grouping exists to settle. Since issue #151 the same
		// list is also the order-driven leg's candidate set, which used to resolve itself and by a
		// narrower key — see matchingEntries.
		List<DrugReference> orderEntries = drugReferenceService.findForActiveOrders(rawContext);
		PatientClinicalContext context = drugReferenceService.withReferenceNames(rawContext, orderEntries);
		// A group of medications she takes, asked of after "interact with" without "her", is hers: "Do his statins interact
		// with TB drugs?" of a patient on TB drugs was answered by nothing the module states, and "Does his simvastatin
		// interact with TB drugs?" by every interaction of his simvastatin (ADR Decision 640).
		List<CrossReactivityGroup> carriedGroups = drugReferenceService.getCrossReactivityGroups();
		String asRead = DrugClassTerms.withAGroupSheTakesNamedAsHers(question, carriedGroups, group -> {
			java.util.function.Predicate<Set<String>> inGroup = DrugClassTerms.membersOf(group, carriedGroups);
			if (inGroup == null) {
				return false;
			}
			for (DrugReference entry : orderEntries) {
				if (inGroup.test(entry.normalizedAtcCodes())) {
					return true;
				}
			}
			return false;
		});
		// Read again as so read, as a supposed allergy's proposal is below, and the question stamped, so what reads it after the
		// injection reads it so: the raw question read as no question of drug safety and published none of the chips its
		// answer stated (ADR Decision 644).
		if (asRead != null && !asRead.equals(question)) {
			PatientChart read = injectRecords(chart, rawContext, asRead, orderHistory, relevance);
			read.markQuestionAsRead(asRead);
			return read;
		}
		// The resolved context, which is what every other consumer in this method is handed. It is the
		// SAME answer rawContext would give for this particular reader, and that is worth stating rather
		// than leaving to be discovered: which row this response names a substance by is ranked off
		// getActiveDrugNames() — every name the orders carry, not the displays alone (issue #293) —
		// while withReferenceNames adds only
		// getActiveDrugReferenceNames() and copies the rest through. So passing rawContext here is
		// currently indistinguishable (measured by mutation, 2026-08-14: the whole suite stays green),
		// and the reason to pass this one is that a later change to what the ranking reads must not have
		// to notice that the injector was feeding it a different context from everything else.
		// Resolved ONCE for the pass and handed down, never derived twice (issue #151): matchingEntries
		// scopes both its legs with this list, and since issue #354 this method also reads its
		// EMPTINESS — a question that resolves no substance is the one that may have named a class.
		// An allergy the question SUPPOSES beside its proposal is no drug in play and no allergy of hers: the proposal is
		// answered without it, closing that the check weighs only her recorded allergies (ADR Decision 410).
		QueryScopeRouter.SupposedAllergy supposed = QueryScopeRouter.supposedAllergy(question);
		if (supposed != null) {
			PatientChart asked = injectRecords(chart, rawContext, supposed.proposal, orderHistory);
			if (asked.getModuleAnswer() != null) {
				asked.markModuleAnswer(asked.getModuleAnswer() + "\n" + SUPPOSED_ALLERGY_NOT_WEIGHED_OPENING + supposed.allergen
						+ ").");
			}
			return asked;
		}
		// A statement about her opening the question is no part of what the check weighs: the question after it is answered,
		// closing that the check weighs only her chart (ADR Decision 419). Not a statement naming a drug, which lists it (#515).
		QueryScopeRouter.LeadingStatement opening = QueryScopeRouter.leadingStatement(question);
		if (opening != null && QuestionSubstanceTerms.findImpliedByQuestion(drugReferenceService, opening.statement,
				orderEntries).isEmpty()) {
			PatientChart asked = injectRecords(chart, rawContext, opening.question, orderHistory);
			if (asked.getModuleAnswer() != null) {
				asked.markModuleAnswer(asked.getModuleAnswer() + "\n" + STATEMENT_NOT_WEIGHED_OPENING + opening.statement + ").");
			}
			return asked;
		}
		List<DrugReference> questionDrugs = QuestionSubstanceTerms.findImpliedByQuestion(drugReferenceService, question,
				orderEntries);
		// Her orders the question names by their own names beside a drug the data names, each one drug asked about (ADR
		// Decision 583).
		List<AskedDrug> ownNamed = herOrdersAskedByTheirOwnNames(question, questionDrugs, orderEntries, context);
		// A question naming a drug only to ask of its record in her chart is handed the model as a question asking nothing of
		// drug safety is: the pass runs as for one naming no drug and asking nothing — her orders' records reconciled, no
		// reference record, no finding about the drug (ADR Decision 399).
		if (!questionDrugs.isEmpty()
				&& QueryScopeRouter.asksOnlyAboutADrugsRecord(wordsBesideItsNames(question, questionDrugs))) {
			PatientChart asked = injectRecords(chart, rawContext, "", orderHistory);
			asked.markAsksOnlyAboutADrugsRecord();
			return asked;
		}
		// Read once for the whole chart, beside the other once-per-injection global-property reads
		// below, rather than inside the loop-bearing method it gates.
		boolean fromQuery = ChartSearchAiUtils.getBooleanGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_REFERENCE_INJECT_FROM_QUERY,
				ChartSearchAiConstants.DEFAULT_DRUG_REFERENCE_INJECT_FROM_QUERY);
		Map<DrugReference, SubstanceRendering> matched =
				matchingEntries(orderEntries, question, context, questionDrugs, fromQuery);
		// The class this question named when it named one and resolved NO substance — issue #354. One
		// rule in two conjuncts: the note is the question-driven leg's own material, so it needs both
		// that the leg RAN and that it resolved nothing. `questionDrugs` and not `matched` because
		// that is the thing the rule is about; with fromQuery true the two happen to agree (a question
		// resolving nothing collects nothing on either leg, relatedToAny being false for an empty
		// list), so nothing observes the difference today and a third collecting leg would end that.
		String namedClass = fromQuery && questionDrugs.isEmpty()
				? DrugClassTerms.namedDrugClass(question, drugReferenceService)
				: null;
		// Handed the resolution above rather than left to derive it again (issue #255): validate used to
		// resolve the same orders again, and this method already holds that answer.
		ListedDrugsWithNoActiveOrder.Sink listed = new ListedDrugsWithNoActiveOrder.Sink();
		PairChipExtent.Sink pairExtent = new PairChipExtent.Sink();
		List<SafetyWarning> findings = preAnswerFindings(context, question, orderEntries, chart.getMappings(),
				listed, pairExtent);
		// A question asking of something else beside her medications — a food, an activity, her own state — hands the model
		// no finding, as it publishes no chip (ADR Decisions 473, 552): "Can she exercise on her meds?" carried her allergy to
		// one of her orders into the prompt, and the model answered that she should not exercise. A question about her
		// medications themselves keeps her allergy to one of them (issue #110).
		// Never a question naming one of her orders by its own name, which is her drug asked of (ADR Decision 273).
		if (questionDrugs.isEmpty() && QueryScopeRouter.asksOfSomethingElseWithHerMedications(question)
				&& asksAboutOneOfHerOrdersByName(question, context, drugReferenceService) == null
				&& !QueryScopeRouter.asksAboutADrugNamedAsHersByAnyName(question)) {
			findings = new ArrayList<SafetyWarning>();
		}
		// A question asking whether she has ever taken the drug it names carries no finding about GIVING it (ADR
		// Decision 151): the model answered such a question with the proposal's verdict, "Acetaminophen can be given,
		// but there are cautions", from those findings. The same test the published chips are put to. Whether she was given
		// two drugs together is her history as well (ADR Decision 468).
		List<String> historyQuestionDrugRows = !questionDrugs.isEmpty()
				&& (QueryScopeRouter.asksWhetherSheHasTakenADrug(wordsBesideItsNames(question, questionDrugs))
						|| QueryScopeRouter.asksWhetherSheWasGivenTwoDrugsTogether(wordsBesideItsNames(question, questionDrugs)))
						? rowIds(questionDrugs)
						: Collections.<String> emptyList();
		if (!historyQuestionDrugRows.isEmpty()) {
			List<SafetyWarning> kept = new ArrayList<SafetyWarning>(findings.size());
			for (SafetyWarning finding : findings) {
				if (!isAboutGivingTheDrugAHistoryQuestionNames(finding, historyQuestionDrugRows)) {
					kept.add(finding);
				}
			}
			findings = kept;
		}
		// A question asking what one drug does to her — the rash it causes, a reason to stop it — keeps only the findings
		// the model judges to bear on that, and hands the model no reference record and no answer of the module's (ADR
		// Decision 613, the owner's direction that an answer carries nothing the question did not ask). "Should I stop his
		// nevirapine because of the rash?" was answered "No — Nevirapine should not be given because it interacts with
		// active order Rifampin". That the drug is in her orders more than once describes no effect of it, so it is never
		// put to the model. No judgement — a failed or absent engine — leaves every finding as it was.
		Set<String> bearing = null;
		boolean asksWhatItDoes = !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhatADrugDoesToHer(wordsBesideItsNames(question, questionDrugs));
		if (relevance != null && asksWhatItDoes) {
			List<SafetyWarning> judged = new ArrayList<SafetyWarning>(findings.size());
			List<String> details = new ArrayList<String>(findings.size());
			for (SafetyWarning finding : findings) {
				if (!finding.isAboutItsOwnOrders()) {
					judged.add(finding);
					details.add(finding.getDetail());
				}
			}
			Set<Integer> kept = judged.isEmpty() ? Collections.<Integer> emptySet() : relevance.bearingOn(question, details);
			if (kept != null) {
				List<SafetyWarning> bearingFindings = new ArrayList<SafetyWarning>(kept.size());
				bearing = new HashSet<String>();
				for (int f = 0; f < judged.size(); f++) {
					if (kept.contains(Integer.valueOf(f))) {
						bearingFindings.add(judged.get(f));
						bearing.add(judged.get(f).getDetail());
					}
				}
				findings = bearingFindings;
				matched = new LinkedHashMap<DrugReference, SubstanceRendering>();
			}
		}
		List<PatientClinicalContext.ActiveDrugOrder> unrepresented = unrepresentedActiveOrders(chart, context);
		// Whether the interaction SCREEN ran over a pair of this patient's own medications and related
		// none of them — issue #401, and the one thing this injection has to say when it has nothing
		// else. Four conjuncts and none is decoration:
		//
		//   - the question ASKS to be screened and resolved no drug of its own, which is the composite
		//     gate DrugSafetyValidator's screening arm stands on. `questionDrugs` is the resolution this
		//     method already holds (issue #151), so the emptiness half is read and not re-derived; the
		//     cue half is QueryScopeRouter's medication-safety classification; QueryStore owns retrieval scope.
		//   - the reference data resolved at least two distinct SUBSTANCES among her active orders, so
		//     there was a PAIR to screen. Off `orderEntries`, the same list validate was handed, but
		//     counted through DrugReference.substanceGroupKey and never as ROWS: this KB files one
		//     substance as several presentation rows, so a row count is "N of something" — the defect
		//     #145/#162/#174/#186 are seven instances of. Measured on
		//     InteractionScreenSilenceNoteTest's own fixture, where Methylprednisolone is two rows of
		//     one drugbank_id: a row count says a two-medication chart had THREE checked, and one
		//     prescription of a two-row substance would look like a pair with nothing to compare.
		//     One order is not a pair, and a note claiming a screen ran over it would state something
		//     the module did not do — the distinction PairChipExtent draws between a completed
		//     negative screen and a question nobody screened.
		//   - the orders were READ. A chart the module could not read is not a chart that relates
		//     nothing, and this is the same stamp the injector's other negative claims stand on.
		//   - and the injection has nothing else to put in the prompt. That bound is deliberate and
		//     narrower than the note's own claim, which is true of any screen that related nothing:
		//     with a finding, a monograph or a class note in the slice the model has material to
		//     describe, and the failure this note exists to stop is the model describing an EMPTY slice
		//     as the records not addressing interactions. A screen that related nothing beside a
		//     contraindication finding therefore states no note — a stated residue, not an oversight — except
		//     beside her own records conflicting with her orders on a safety question with the interaction
		//     checks on (ADR Decision 236): they relate no pair either, and the module's answer to such a
		//     screen cites the note for what the screen found before it states them.
		//     The finding that two of her orders share a substance (issue #477) does not count as
		//     something here: it relates no pair, so beside it the screen still ran and related nothing,
		//     and without the note the model can present the duplicate as the interaction it found.
		//
		// → ADR Decision 87; InteractionScreenSilenceNoteTest.
		// The validator's own answer to "which substances are hers", so the composed "No" below and the
		// drug-in-play arm's referent cannot key it differently (issue #402). The referent narrows it, to the
		// substances an order of hers establishes and by presentation, and this does not — see
		// answersFromFindings.
		Set<Object> screenedSubstances = DrugSafetyValidator.substancesOf(orderEntries);
		// Resolved once and read by both the note's gate and the early return below, so the two cannot
		// come to disagree about whether this injection had anything to say.
		boolean nothingResolved = matched.isEmpty() && findings.isEmpty() && namedClass == null;
		boolean screenRelatedNothing = matched.isEmpty() && namedClass == null
				&& (nothingButOrdersSharingASubstance(findings)
						// Her own conflicts beside it, on any screen question: stated after it (ADR Decisions 236, 303).
						|| warnsOnInteractions() && nothingButOrdersSharingASubstanceOrHerOwnConflicts(findings))
				// Only where the screen ran: the validator's own answer, never one derived here (ADR Decision 416).
				&& QuestionSafetyCheckRequest.screensHerOrders(question, questionDrugs, context, drugReferenceService)
				&& screenedSubstances.size() >= 2 && context.activeDrugOrdersRead();
		// A question listing drugs her chart holds no active order for is stated even where nothing else
		// resolved (issue #515), so its chart is rebuilt to carry the stamp.
		// A screen of a patient with no active drug at all resolves nothing either, and is still answered (ADR Decision
		// 162) — so it does not return early with the chart unstamped.
		boolean screenOfNoMedications = questionDrugs.isEmpty() && QueryScopeRouter.asksOnlyToScreenHerMedications(question)
				&& hasNoActiveDrug(context);
		// Nor does a question whether she is allergic to any of her medications, answered where nothing was found too (ADR
		// Decision 295).
		boolean allergyToHerMedications = questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherAllergicToHerMedications(question) && context != null
				&& context.chartReadForSafety();
		// Nor does a question asking for her drug allergies, answered from her allergy records (ADR Decision 366).
		boolean herDrugAllergiesAsked = questionDrugs.isEmpty() && namedClass == null
				&& QueryScopeRouter.asksForHerDrugAllergies(question) && context != null
				&& context.contraindicationRecordsRead()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS);
		// Nor does a duplicate-therapy question, answered where nothing was found too — one order with no finding raises
		// nothing else (ADR Decision 294).
		boolean duplicateQuestion = questionDrugs.isEmpty() && QueryScopeRouter.asksAboutDuplicateTherapy(question)
				&& context != null && context.chartReadForSafety();
		// Nor does whether, or which of, her antiretrovirals or TB drugs she is on, answered where nothing resolved too: on a
		// slice scoped to such a question no order of hers is missing, and nothing else stops the return (ADR Decision 666).
		boolean herArvOrTbGroupAsked = questionDrugs.isEmpty() && namedClass == null && context != null
				&& context.chartReadForSafety() && DrugClassTerms.arvOrTbGroupNamed(question) != null
				&& (QueryScopeRouter.asksWhetherSheIsOnADrugClass(question)
						|| QueryScopeRouter.asksWhichOfADrugClassSheIsOn(question));
		// Nor does a screen of ONE order, which has nothing to pair it with (ADR Decision 178).
		boolean screenOfOneOrder = questionDrugs.isEmpty() && findings.isEmpty()
				&& QueryScopeRouter.asksOnlyToScreenHerMedications(question) && hasOneActiveOrder(context, screenedSubstances);
		// A word standing where the question names its drug, which the data does not recognise (ADR Decision 183): said so,
		// and never a guess at which drug was meant. Only where nothing resolved and no drug class was named.
		// Nor a word naming a group of her medications, which the group's own answer reads: "Do his TB drugs and ARVs
		// interact?" was told "ARVs" is no drug name the data recognises (ADR Decision 631).
		UnrecognisedDrugName unrecognised = questionDrugs.isEmpty() && namedClass == null && drugReferenceService != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
								? UnrecognisedDrugName.in(question, drugReferenceService.getAll()) : null;
		if (unrecognised != null && asksOfTheSafetyOfAGroupOfHers(question, drugReferenceService.getCrossReactivityGroups())
				&& !namesAWordBesideHerGroups(question, drugReferenceService)) {
			unrecognised = null;
		}
		// A word naming one of her orders is her drug, checked through the order (ADR Decision 265).
		if (unrecognised != null && unrecognised.namesOneOfHerOrders(context)) {
			// Unless the other of two words names none: it stands beside her drug, and the pair was never checked (ADR
			// Decision 628).
			unrecognised = unrecognised.besideHerOrder(context);
		}
		// And a word near a name of one of her orders is offered that order (ADR Decision 623).
		if (unrecognised != null) {
			unrecognised.offerHerOrdersNear(context, question);
		}
		// Nor does whether to stop one of her orders named by its own name, answered where nothing was found too — her only
		// order raises nothing to pair it with (ADR Decision 335).
		// And one of her orders named by its own name, proposed or asked whether it interacts (ADR Decision 336).
		boolean stopOfHerOrderByName = questionDrugs.isEmpty()
				&& asksAboutOneOfHerOrdersByName(question, context, drugReferenceService) != null;
		boolean groupOfHersNotAskedOf = questionDrugs.isEmpty()
				&& (namesAGroupOfHersNotAskedOf(question, drugReferenceService.getCrossReactivityGroups())
						// and a question of a group of hers that no screen of the group answers, for a word or a class asked
						// of beside it: a plain-English rewrite dropped "klarizom" of "Can I give klarizom to him with his
						// ARVs, any interactions?" and the screen of his ARVs answered it (ADR Decision 644)
						|| asksOfTheSafetyOfAGroupOfHers(question, drugReferenceService.getCrossReactivityGroups())
								&& !screensAGroupOfHers(question, drugReferenceService));
		if (nothingResolved && unrepresented.isEmpty() && !screenRelatedNothing && !screenOfNoMedications
				&& !screenOfOneOrder && !allergyToHerMedications && !herDrugAllergiesAsked && !duplicateQuestion
				&& !herArvOrTbGroupAsked
				&& listed.stated().isEmpty() && unrecognised == null
				&& !stopOfHerOrderByName
				// Nor a question the model judged, whose findings it found none bear on: still the chart built for it, naming
				// the drug asked about, or the model's reading takes it for one naming none (ADR Decision 613).
				&& bearing == null) {
			// The record each of her orders is, though nothing here resolved: it is a fact about her chart, and the
			// statement of her conflicting orders on an allergy question cites it (ADR Decisions 124, 168). Every
			// order has its own record here, so the chart's own index is the one to number off.
			chart.markOrderRecordNumbers(orderRecordNumbers(new DrugOrderRecords(chart.getMappings()), context));
			// And a group of hers named and not asked of, which is a fact about the question whatever resolved: unstamped, the
			// model read "Any interactions between his rifampcin and his ARVs?" as one of his medications and his whole
			// screen answered it (ADR Decision 637).
			if (groupOfHersNotAskedOf) {
				chart.markNamesAGroupOfHersNotAskedOf();
			}
			return chart;
		}

		// The records alone: the withheld-types opening is the stamp's, carried below, not text to copy.
		StringBuilder text = new StringBuilder(chart.getRecordsText());
		List<RecordMapping> mappings = new ArrayList<RecordMapping>(chart.getMappings());
		int index = mappings.size() + 1;

		// The patient's own records first, before the module's reference material and the findings
		// derived from it — the order the REST layer also renders references in (chart evidence
		// before reference material), so the clinician reads evidence then conclusion.
		for (PatientClinicalContext.ActiveDrugOrder order : unrepresented) {
			String rendered = renderActiveOrder(order);
			// The ONE place RecordMapping.orderDrugNamed is written (issue #294). This record's text is
			// the order's display wrapped by renderActiveOrder, so whether it names a drug is whether
			// the DISPLAY does — DrugSafetyValidator.displayNamesADrug, which is canonical for that
			// question and asked of the ORDER, never of the string just rendered. Its answer decides
			// whether a citation of this record can be graded at all: the code-only stand-in of issue
			// #290 asserts no drug, so neither grounding tier is asked a question that is the
			// citation's own, and the verdict published was #201's defect one group over. Stamped
			// here, where the order is still in hand, because the grading pass sees only the mapping.
			mappings.add(new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_ACTIVE_DRUG_ORDER,
					order.getUuid(), null, rendered, null, 0, null, null, null, null, null, null, null, null, null,
					null, null, null, Boolean.valueOf(DrugSafetyValidator.displayNamesADrug(order))));
			text.append("[").append(index).append("] ").append(rendered).append("\n");
			index++;
		}

		// Decided ONCE for the whole chart, not per record: it reads two global properties, and every
		// other GP read in this class is hoisted to a once-per-injection site for the same reason
		// LlmInferenceService gives for trusting the chart over a re-read — a flag that flips mid-loop
		// would leave record [7] carrying a patient-specific reading and record [8] not.
		ContraindicationReading reading = new ContraindicationReading(context);
		for (Map.Entry<DrugReference, SubstanceRendering> match : matched.entrySet()) {
			DrugReference ref = match.getKey();
			RenderedReference rendered =
					render(ref, orderEntries, reading, match.getValue(), findings);
			// The rendering's own bookkeeping rides on the mapping, not in the line — see
			// RenderedReference. The chart line and the mapping text stay byte-identical, so the
			// grounding verifier still compares against exactly what the model read.
			// Through the WIDEST constructor since issue #276, which is why the arguments between the
			// withheld count and the ceilings are spelled null here. None of them is this site
			// WRITING a stamp — each null is exactly what every shorter rung would have defaulted it
			// to, and exactly what a record about a reference entry asserts: no date, `orderActive`
			// "the module cannot say" (issue #317), no `orderStopDate` (issue #315), no finding rating
			// (issue #337), and `derivedFrom`
			// empty, "derived from no chart record of this patient's" (issue #305). `orderDrugNamed`
			// null is #294's "cannot say", and THAT stamp is written in the mapping above this one;
			// the others are written elsewhere again, which is why this comment names what each null
			// asserts rather than where its stamp lives.
			mappings.add(new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE,
					ref.getId(), null, rendered.text, rendered.source, rendered.withheldInteractions,
					null, null, null, null, null, null, null, null, null, null, null, rendered.dosingCeilings, null));
			text.append("[").append(index).append("] ").append(rendered.text).append("\n");
			index++;
		}

		// Resolved HERE and not earlier: the reconciliation above may have appended an
		// `active_drug_order` record for an order the chart carried none for, and that record is the
		// one an attribution to that order must cite (issue #379). Once for the whole injection, like
		// every other per-chart answer in this method — and only where a finding will read it, since
		// the findings loop below is its one consumer and the early return above admits arrangements
		// that raise none (an unrepresented order, a matched entry or the class note alone).
		//
		// Gated, and OFF on a stock install. What the flag withholds is the rendered marker and
		// nothing else: an empty map makes every item render exactly as it did before #379, per the
		// same additive path an unresolvable attribution already takes, so no second rendering branch
		// exists to drift. The reconciliation's own reading of the same walk is not gated — it decides
		// whether to WARN and inject, which is issue #118's question and is not what is unmeasured
		// here. Read beside the other once-per-injection global-property reads rather than inside
		// renderFinding, so one chart cannot number record [7] and not record [8].
		//
		// The INDEX behind both this and issue #305's finding provenance is built once, here, and is
		// NOT gated: #305's citation reads it on every install, and building it twice would be two
		// walks of one mapping list for one question (issue #151's shape). Only the order-record
		// RENDERING below is gated.
		DrugOrderRecords findingRecords = findings.isEmpty() ? null : new DrugOrderRecords(mappings);
		Map<String, Integer> orderRecordNumbers = findingRecords == null
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_CITE_ORDER_RECORDS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_CITE_ORDER_RECORDS)
				? Collections.<String, Integer>emptyMap()
				: orderRecordNumbers(findingRecords, context);

		// After the reference records, so a finding's citation number always follows the reference it
		// was derived from — the clinician reads cause then conclusion in chart order.
		// Each finding's record number, in injection order, for the module-composed answer below
		// (issue #469) — the numbers this loop is about to assign, never re-derived afterwards.
		List<Integer> findingNumbers = new ArrayList<Integer>(findings.size());
		// Her orders' records for an interaction finding's PROVENANCE (ADR Decision 554) — ungated, because it reaches
		// the published reference list and never the prompt, so it is the gated map where the flag resolved one and the
		// same resolution otherwise, never a second rule.
		Map<String, Integer> provenanceOrderRecords = findingRecords == null || !orderRecordNumbers.isEmpty()
				? orderRecordNumbers
				: orderRecordNumbers(findingRecords, context);
		Map<Object, List<DrugReference>> stopped = stoppedAndNotHers(question, questionDrugs, orderEntries,
			chart.getMappings(), context);
		for (SafetyWarning finding : findings) {
			findingNumbers.add(Integer.valueOf(index));
			String rendered = renderFinding(finding, orderRecordNumbers,
				strengthOnRestart(finding, stoppedDrugsOf(finding, stopped), stopped, context));
			// The rating travels STRUCTURALLY beside the record as well as inside its prose (issue
			// #337). Inside is where the model reads it; beside is where a consumer compares against
			// it, so "which rating did this finding state" has one answer rather than one per parse.
			// resourceKey is NOT a substitute for it: one screening question raises several findings
			// of one type about one drug, so five records of this loop can share a single key.
			// The orders the finding names travel the same way and for the same reason (issue #516):
			// ADR Decision 100's completion names the orders of the findings an answer CITES, and a
			// marker reaches this record, never the chip.
			// And, since issue #515, whether the clause this record ends in withholds, and the rows of the
			// substance it is about — both off the finding in hand, the one place either is written. And,
			// since issue #555, the rows each order it names was resolved to, in the order it names them;
			// and since issue #553 when each partner it names that has not started starts. And, since issue
			// #560, whether it carries no rating of its own — which its record says, in FINDING_NO_SEVERITY
			// or a condition-mediated detail's own last clause.
			mappings.add(new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING,
					ChartSearchAiUtils.resourceKey(finding.getType(), finding.getDrug()), null, rendered,
					null, 0, null, null, ratingThisRecordStates(finding, rendered),
					withholds(strengthClause(finding)), Boolean.valueOf(carriesNoRating(finding)),
					rowIds(SafetyWarningReadings.subjectRows(finding)),
					finding.namedPartners(), SafetyWarning.orderNamesOf(finding), partnerRowIds(finding),
					SafetyWarningReadings.partnerScheduledStarts(finding),
					chartRecordNumbers(finding, findingRecords, provenanceOrderRecords)));
			text.append("[").append(index).append("] ").append(rendered).append("\n");
			index++;
		}
		// Every finding rendered, by its record number, before the answer's composers narrow the list: what an answer to a
		// question about two drugs cites is looked up here (ADR Decision 615).
		List<SafetyWarning> renderedFindings = new ArrayList<SafetyWarning>(findings);
		List<Integer> renderedNumbers = new ArrayList<Integer>(findingNumbers);

		// LAST, after the findings: the note is about what this response could not RESOLVE, so it reads
		// after everything it did — including a finding the screening arm may have raised on this same
		// question, which is why the note's wording denies nothing about the response. Appending here
		// moves no existing citation index. It can only stand alone or beside the order-driven records
		// and the findings — namedClass is non-null only where questionDrugs is empty, and with no
		// question drugs neither injection leg collects anything (relatedToAny is false for an empty
		// questionDrugs), so `matched` is empty whenever this fires.
		if (namedClass != null) {
			String rendered = renderDrugClassNote(namedClass);
			mappings.add(new RecordMapping(index, ChartSearchAiConstants.RESOURCE_TYPE_DRUG_CLASS_NOTE,
					// The CLASS, bare. Not a resourceKey composite: the mapping already publishes
					// `drug_class_note` as its resourceType, so prefixing the type again would put
					// `drug_class_note:NSAID` in front of a client rendering this field as a label. It
					// names no row, deliberately — there is nothing here to navigate to. And it is what
					// ChartSearchAiUtils.unresolvedDrugClass publishes as the response's own statement
					// of the class, so this string reaches a client whether or not the model cites the
					// record: keep it the bare class name.
					namedClass, null, rendered));
			text.append("[").append(index).append("] ").append(rendered).append("\n");
			index++;
		}

		// LAST for the reason the class note is: it is about what this response's SCREEN did rather
		// than about any entry, so it reads after everything the response resolved — which, when it
		// fires, is nothing. Its gate is resolved above, once, beside the resolutions it reads.
		Integer screenNoteIndex = null;
		if (screenRelatedNothing) {
			screenNoteIndex = Integer.valueOf(index);
			String rendered = renderInteractionScreenNote(screenedSubstances.size(), pairExtent.stated());
			mappings.add(new RecordMapping(index,
					ChartSearchAiConstants.RESOURCE_TYPE_INTERACTION_SCREEN_NOTE,
					// No resourceKey: the note stands for no entry and names no drug, so there is
					// nothing for a client to navigate to — the same reason the class note carries the
					// bare class and not a composite. Unlike that one it has no wire key of its own
					// either: PairChipExtent already states this arm's own count on the response, and a
					// second statement of one fact is what this subsystem keeps having to un-say.
					null, null, rendered));
			text.append("[").append(index).append("] ").append(rendered).append("\n");
			index++;
		}

		// The drug-reference character total is here because that slice's SIZE is the thing issue #163
		// is about and the REST response cannot show it: the response returns only CITED references,
		// so a question injecting one near-duplicate record per route variant looked identical from
		// outside while spending several times the prompt budget. A count alone did not settle it
		// either — what crowds out chart records is characters — so an operator (or a verification
		// pass) can read both off one line.
		//
		// TWO character totals since issue #229, deliberately, because they answer two questions and
		// neither is the other's approximation. `referenceCharacters` is #163's: the drug-reference
		// ENTRIES' own text, which is what a near-duplicate-per-route-variant defect inflates, and it
		// is pinned to EXCLUDE the findings rendered beside them
		// (ReferenceRecordSubstanceCollapseTest). The slice is #229's: every record
		// ChartSearchAiUtils.referenceGroup calls reference material, which is the prompt budget the
		// module's own material spends and the figure the audit row carries. Both are printed and
		// labelled, so an operator correlating this line with a row is never comparing two
		// populations under one name — which is what happens if either number replaces the other.
		//
		// Guarded on isDebugEnabled because both totals are full walks of the mapping list evaluated
		// as ARGUMENTS, i.e. before SLF4J is consulted — one of them already was before this change,
		// and adding the second doubled it. The guard is not here for the cost, which is small enough
		// that quoting a figure would mean quoting the method and arrangement that produced it; it is
		// here because this codebase already uses the idiom where a log argument does real work
		// (ChartSearchServiceRouter, QueryStoreChartBuilder), and a discarded walk is easier to
		// notice than to justify.
		if (log.isDebugEnabled()) {
			ChartSearchAiUtils.ReferenceSlice slice = ChartSearchAiUtils.referenceSlice(mappings);
			// The class note is enumerated beside the other three since issue #354, for the reason the
			// paragraph above gives: it is counted into the SLICE, so leaving it out of the enumeration
			// leaves an operator reading a non-zero slice with every named count at zero and no name for
			// the difference.
			log.debug("Injected {} active-order, {} drug-reference ({} chars), {} safety-finding and {} "
					+ "drug-class-note record(s) — reference slice {} record(s), {} chars — into chart "
					+ "for question '{}'",
					unrepresented.size(), matched.size(), referenceCharacters(mappings), findings.size(),
					namedClass == null ? 0 : 1, slice.getRecords(), slice.getCharacters(), question);
		}
		// Read only where there is something it could decide, and HERE rather than where the answer is
		// used, so that with the property off none of the composition runs at all (issue #469).
		String moduleAnswer = null;
		// The one sentence the answer opens with that a client shows, the rest collapsed under it (ADR Decision 517).
		String summary = null;
		// A class proposed is summed up by what her chart holds in it, a sentence that is no one line of the answer, so it is
		// set after the leads are folded into a bottom line that is (ADR Decision 585).
		String classBottomLine = null;
		// Decision 204's and 206's answers, assigned where their branches decide them, so each is composed once.
		String belowFloorAboutHerOwn;
		String noPairAboutHerOwn;
		String switchAnswer;
		// Which two composers answered, for the sentence a client shows of them (ADR Decisions 600, 601).
		boolean answeredAsASwitch = false;
		boolean answeredAsAListedPair = false;
		// Whether a composer answered whose chips are the findings it states: several drugs asked about together (ADR
		// Decision 619), a drug proposed with one of hers, two of hers asked about together, two drugs the data relates at
		// no reported rating (ADR Decision 620).
		boolean chipsFollowTheAnswer = false;
		String pairAnswer;
		String aboutThePair;
		String twoOrdersByName;
		String oneOrderByName;
		String twoProposalsAnswer;
		// A question about a drug: the findings the validator drew apart as about her OTHER medications decide nothing below,
		// and are stated after the answer (ADR Decision 296). The whole list is restored for what is stamped after it.
		// And a finding about none of the substances the question names — her other orders' allergies, her own orders sharing
		// a substance, two of her other orders together — is no answer to it, and is stated nowhere (ADR Decision 387).
		Set<Object> askedSubstances = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			askedSubstances.add(entry.substanceGroupKey());
		}
		// Her own drug asked of is the combination order she takes it in, and its other substances are what that order
		// carries (ADR Decision 292).
		if (!askedSubstances.isEmpty()) {
			for (DrugReference companion : companionsOfHerOwn(drugReferenceService, question, questionDrugs, orderEntries,
					context)) {
				askedSubstances.add(companion.substanceGroupKey());
			}
		}
		if (!askedSubstances.isEmpty()) {
			List<SafetyWarning> related = new ArrayList<SafetyWarning>();
			List<Integer> relatedNumbers = new ArrayList<Integer>();
			for (int n = 0; n < findings.size(); n++) {
				if (!isAboutNoneOf(findings.get(n), askedSubstances)) {
					related.add(findings.get(n));
					relatedNumbers.add(findingNumbers.get(n));
				}
			}
			findings = related;
			findingNumbers = relatedNumbers;
		}
		List<SafetyWarning> allFindings = findings;
		List<Integer> allFindingNumbers = findingNumbers;
		List<SafetyWarning> apart = new ArrayList<SafetyWarning>();
		List<Integer> apartNumbers = new ArrayList<Integer>();
		if (!questionDrugs.isEmpty()) {
			List<SafetyWarning> kept = new ArrayList<SafetyWarning>();
			List<Integer> keptNumbers = new ArrayList<Integer>();
			for (int n = 0; n < findings.size(); n++) {
				SafetyWarning finding = findings.get(n);
				boolean aboutHerOther = finding.isAboutAnotherOfHerMedications()
						&& SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType());
				(aboutHerOther ? apart : kept).add(finding);
				(aboutHerOther ? apartNumbers : keptNumbers).add(findingNumbers.get(n));
			}
			findings = kept;
			findingNumbers = keptNumbers;
		}
		// Her active orders the drug data does not identify — once, for every composition below (ADR Decision 161).
		List<PatientClinicalContext.ActiveDrugOrder> unidentified = context == null
				? Collections.<PatientClinicalContext.ActiveDrugOrder> emptyList()
				: DrugSafetyValidator.unresolvedActiveOrders(drugReferenceService, context,
						orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries);
		// One drug asked about against her allergies: what the check found between them (ADR Decision 327).
		String againstHerAllergies = composeAgainstHerAllergies(question, questionDrugs, findings, findingNumbers,
				orderRecordNumbers, orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
				context);
		// A combination product proposed that carries a substance she already takes: what the check found about it, no
		// verdict (ADR Decision 330).
		String productCarryingHers = againstHerAllergies != null ? null
				: composeProductCarryingHerDrug(question, questionDrugs, screenedSubstances, findings, findingNumbers,
						orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers, context);
		// Which interactions stopping a drug she is not on would end: none, and there is no order of it to stop (ADR
		// Decision 333). Of her own drug the question is what interacts with it, answered below.
		String nothingToStop = nothingToStop(question, questionDrugs, screenedSubstances, context);
		// A combination named as hers that she takes only some of: not hers, what of it she takes, and what the check found
		// about it with no verdict — or, asked whether to stop it, that there is no order of it (ADR Decision 377).
		String heldInPart = nothingToStop != null ? null
				: composeProductHeldInPart(question, questionDrugs, screenedSubstances, findings, findingNumbers,
						orderRecordNumbers,
						// Her orders' records even where no finding was raised to index them, as Decision 302's answer cites
						// them.
						!orderRecordNumbers.isEmpty() ? orderRecordNumbers
								: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings),
										context),
						orderEntries, context);
		// Whether to keep taking both of two drugs, one or neither of them hers: which she is not on, and what relates the two
		// (ADR Decision 380). Both hers is Decision 203's answer, below.
		String continuingTwo = nothingToStop != null || heldInPart != null ? null
				: composeContinuingTwo(question, questionDrugs, screenedSubstances, findings, findingNumbers, orderRecordNumbers,
						!orderRecordNumbers.isEmpty() ? orderRecordNumbers
								: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings),
										context),
						orderEntries, context);
		// A drug she already takes, asked after a list of medications: answered as that drug asked alone is, then what the
		// list adds (ADR Decision 556). Unchanged for any other question.
		HerOwnAfterAList afterAList = herOwnDrugAfterAList(question, questionDrugs, screenedSubstances);
		List<DrugReference> herOwnAsked = afterAList == null ? questionDrugs : afterAList.drugs;
		String herOwnQuestion = afterAList == null ? question : afterAList.question;
		// What the check relates the drug asked to among her orders: after a list, the drug-in-play arm's statement about that
		// drug alone, since the question's own extent counts the listed drugs' pairs too (ADR Decisions 149, 557).
		PairChipExtent herOwnExtent = afterAList == null ? pairExtent.stated()
				: pairExtent.statedFor(herOwnAsked.get(0).substanceGroupKey());
		// And, after a list, the listed drugs her orders do not resolve to, whose findings the list's lines state.
		Set<Object> theListsOwn = afterAList == null ? null
				: listedNotHers(question, questionDrugs, screenedSubstances, herOwnAsked).keySet();
		if (heldInPart != null) {
			moduleAnswer = heldInPart;
		} else if (continuingTwo != null) {
			moduleAnswer = continuingTwo;
		} else if (nothingToStop != null) {
			moduleAnswer = nothingToStop;
			// It states no finding, and publishes none (ADR Decisions 651, 654).
			chipsFollowTheAnswer = true;
		} else if (againstHerAllergies != null) {
			moduleAnswer = againstHerAllergies;
		} else if (productCarryingHers != null) {
			moduleAnswer = productCarryingHers;
		} else if (!findings.isEmpty()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& answersFromFindings(question, questionDrugs, screenedSubstances, findings,
						context.chartReadForSafety())) {
			// The records each line's orders ARE, cited by the line whatever citeOrderRecords says: that flag
			// gates what the MODEL reads (ADR Decision 77), and no model reads this answer (ADR Decision 140).
			// A screen asked only about her interactions states them and not her contraindications, which the validator
			// drew apart (ADR Decision 190); the answer then says it covers interactions.
			boolean interactionsOnly = questionDrugs.isEmpty() && QueryScopeRouter.asksOnlyAboutInteractions(question);
			List<SafetyWarning> stated = findings;
			List<Integer> statedNumbers = findingNumbers;
			if (interactionsOnly) {
				stated = new ArrayList<SafetyWarning>();
				statedNumbers = new ArrayList<Integer>();
				for (int n = 0; n < findings.size(); n++) {
					if (!SafetyWarning.TYPE_CONTRAINDICATION.equals(findings.get(n).getType())) {
						stated.add(findings.get(n));
						statedNumbers.add(findingNumbers.get(n));
					}
				}
			}
			List<String> groupLines = questionDrugs.isEmpty() ? duplicateTherapyLines(orderEntries, context,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers)
					: Collections.<String> emptyList();
			moduleAnswer = composeFromFindings(stated, statedNumbers, orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
					!questionDrugs.isEmpty(), pairExtent.stated(), Lead.of(question, questionDrugs),
					interactionsOnly ? BELOW_FLOOR_SCOPE : SCREEN_SCOPE, groupLines,
					combinationAskedAbout(question, questionDrugs, context), questionDrugs.isEmpty());
			// Its bottom line (ADR Decision 517): a screen's, as composed; a proposal's "No"; or its cautions.
			if (moduleAnswer != null) {
				String first = moduleAnswer.split("\n", -1)[0];
				summary = !questionDrugs.isEmpty() ? proposalBottomLine(moduleAnswer)
						: first.equals(screenSummary(stated, groupLines.size(), null)) ? first : null;
			}
			// The question named it as hers, and she is not on it — admitted here only so (ADR Decision 260), or named it so in a
			// shape admitted anyway, "Does her ibuprofen interact with her other medications?" (ADR Decision 292); or asked
			// whether she is on it, and she is not (ADR Decision 287).
			if (moduleAnswer != null && !questionDrugs.isEmpty()
					&& (QueryScopeRouter.asksAboutADrugNamedAsHers(wordsBesideItsNames(question, questionDrugs))
							|| asksWhetherSheIsOnIt(question, questionDrugs)
							|| QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(wordsBesideItsNames(question,
								questionDrugs)) && namedAsHers(question, askedDrugs(question, questionDrugs, context, false).get(0)))) {
				moduleAnswer = askedDrugs(question, questionDrugs, context, false).get(0).label
						+ NOT_HER_MEDICATION + "\n" + moduleAnswer;
			}
		} else if (!findings.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& !aboutHerOwnMedication(herOwnQuestion, herOwnAsked, screenedSubstances, findings,
						itsOwnOrderDisplays(herOwnAsked, orderEntries, context),
						companionsOfHerOwn(drugReferenceService, herOwnQuestion, herOwnAsked, orderEntries, context)).isEmpty()) {
			// A safety question about a drug she already takes: its findings, counted and stated (ADR Decision 193), and those of
			// the other substances of the combination order she takes it in (ADR Decision 292).
			Set<String> itsOwnOrders = itsOwnOrderDisplays(herOwnAsked, orderEntries, context);
			List<DrugReference> companions = companionsOfHerOwn(drugReferenceService, herOwnQuestion, herOwnAsked, orderEntries,
				context);
			List<Integer> about = aboutHerOwnMedication(herOwnQuestion, herOwnAsked, screenedSubstances, findings, itsOwnOrders,
				companions);
			Map<String, Integer> herRecords = orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context)
					: orderRecordNumbers;
			// A product named whole — her combination order — is named as asked, with her orders of each of its substances
			// (ADR Decision 372).
			AskedDrug asProduct = namesOneProduct(herOwnQuestion, herOwnAsked) ? askedDrugs(herOwnQuestion, herOwnAsked, context, true)
					.get(0) : null;
			boolean product = asProduct != null && asProduct.substances.size() > 1;
			String herOrders = product ? herStartedOrdersOf(asProduct, orderEntries, context, herRecords)
					: herStartedOrdersOf(herOwnAsked.get(0), orderEntries, context, herRecords);
			List<String> companionLabels = new ArrayList<String>();
			for (DrugReference companion : companions) {
				companionLabels.add(DrugSafetyValidator.interactionSubject(Collections.singletonList(companion), context)
						.displayLabel());
			}
			moduleAnswer = composeAboutHerOwnMedication(findings, findingNumbers, about, orderRecordNumbers, herRecords,
					itsOwnOrders, herOrders,
					herOrders.isEmpty() ? herScheduledOrdersOf(herOwnAsked.get(0), orderEntries, context, herRecords) : "",
					product ? asProduct.label
							: companions.isEmpty() ? null : DrugSafetyValidator.interactionSubject(herOwnAsked, context)
									.displayLabel(),
					companionLabels);
			if (afterAList != null) {
				moduleAnswer = withWhatTheListAdds(moduleAnswer, question, questionDrugs, herOwnAsked, screenedSubstances,
						findings, findingNumbers, about, pairExtent.stated(), false, orderRecordNumbers, herRecords, context);
			}
		} else if (context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				// Her orders' records even where no finding was raised to index them: this answer can have none (ADR
				// Decision 204), and its lead cites the order.
				&& (belowFloorAboutHerOwn = composeBelowFloorAboutHerOwnMedication(herOwnQuestion, herOwnAsked,
						screenedSubstances, findings, findingNumbers, herOwnExtent, theListsOwn, false, mappings, orderEntries,
						context, reading.states(), orderRecordNumbers,
						!orderRecordNumbers.isEmpty() ? orderRecordNumbers
								: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings),
										context))) != null) {
			// Her own drug, which the check relates to her other orders only below the severity floor (ADR Decision 204) — after
			// a list, with what the list adds (ADR Decision 557). Where that is a finding line, the statement is scoped to her
			// own medications, so the two say different things about different drugs (ADR Decision 558); otherwise it is
			// Decision 204's own, word for word, and never followed by one.
			if (afterAList == null) {
				moduleAnswer = belowFloorAboutHerOwn;
			} else {
				Map<String, Integer> herRecords = herOwnRecords(orderRecordNumbers, findingRecords, mappings, context);
				String scoped = withWhatTheListAdds(composeBelowFloorAboutHerOwnMedication(herOwnQuestion, herOwnAsked,
						screenedSubstances, findings, findingNumbers, herOwnExtent, theListsOwn, true, mappings, orderEntries,
						context, reading.states(), orderRecordNumbers, herRecords), question, questionDrugs, herOwnAsked,
						screenedSubstances, findings, findingNumbers, Collections.<Integer> emptyList(), pairExtent.stated(),
						false, orderRecordNumbers, herRecords, context);
				moduleAnswer = scoped != null && Arrays.asList(scoped.split("\n", -1)).contains(LISTED_NOT_HERS_HEADING)
						? scoped
						: withWhatTheListAdds(belowFloorAboutHerOwn, question, questionDrugs, herOwnAsked, screenedSubstances,
								findings, findingNumbers, Collections.<Integer> emptyList(), pairExtent.stated(), true,
								orderRecordNumbers, herRecords, context);
			}
		} else if (context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (noPairAboutHerOwn = composeNoPairAboutHerOwnMedication(herOwnQuestion, herOwnAsked, screenedSubstances,
						findings, findingNumbers, herOwnExtent, theListsOwn, mappings, orderEntries, context,
						reading.states(), unidentified, orderRecordNumbers,
						!orderRecordNumbers.isEmpty() ? orderRecordNumbers
								: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings),
										context))) != null) {
			// Her own drug, which the check relates to none of her other orders (ADR Decision 206) — after a list, with what the
			// list adds (ADR Decision 557).
			moduleAnswer = afterAList == null ? noPairAboutHerOwn
					: withWhatTheListAdds(noPairAboutHerOwn, question, questionDrugs, herOwnAsked, screenedSubstances,
							findings, findingNumbers, Collections.<Integer> emptyList(), pairExtent.stated(), false,
							orderRecordNumbers, herOwnRecords(orderRecordNumbers, findingRecords, mappings, context), context);
		} else if (!findings.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& !twoOfHerOwnAskedTogether(question, questionDrugs, screenedSubstances, findings, orderEntries, context).isEmpty()
				&& composeTwoOfHerOwn(question, questionDrugs, findings, findingNumbers,
						twoOfHerOwnAskedTogether(question, questionDrugs, screenedSubstances, findings, orderEntries, context),
						orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						orderEntries, context) != null) {
			// Two drugs she already takes, asked about together: that both are hers, and what relates them (ADR Decision 203).
			moduleAnswer = composeTwoOfHerOwn(question, questionDrugs, findings, findingNumbers,
					twoOfHerOwnAskedTogether(question, questionDrugs, screenedSubstances, findings, orderEntries, context),
					orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
					orderEntries, context);
			// It states what relates the two alone, so each against her other orders is no chip of it (ADR Decision 620).
			chipsFollowTheAnswer = moduleAnswer != null;
		} else if (!findings.isEmpty() && context != null && questionDrugs.isEmpty()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (twoOrdersByName = composeTwoOfHerOrdersByName(question, findings, findingNumbers, orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						orderEntries, context)) != null) {
			// Two of her orders named by their own names: what the check relates between them (ADR Decision 265).
			moduleAnswer = twoOrdersByName;
		} else if ((!findings.isEmpty() || asksAboutOneOfHerOrdersByName(question, context, drugReferenceService) != null)
				&& context != null && questionDrugs.isEmpty()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (oneOrderByName = composeOneOfHerOrdersByName(question, findings, findingNumbers, orderRecordNumbers,
						!orderRecordNumbers.isEmpty() ? orderRecordNumbers
								: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings),
										context),
						orderEntries, context)) != null) {
			// One of her orders named by its own name: her medication, and what the check relates it to (ADR Decision 273).
			moduleAnswer = oneOrderByName;
		} else if (!findings.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (aboutThePair = composeAboutThePair(question, questionDrugs, screenedSubstances, findings, findingNumbers,
						orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						orderEntries, context)) != null) {
			// What the interaction between two drugs is: the findings relating them, whole (ADR Decision 264).
			moduleAnswer = aboutThePair;
		} else if (!findings.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& theOneOfTwoDrugsNotHers(question, questionDrugs, ownNamed, screenedSubstances, findings) != null) {
			// Two drugs asked about together, one hers: the other is the proposal (ADR Decision 196).
			moduleAnswer = composeTogetherWithHerOwn(question, questionDrugs, ownNamed, screenedSubstances, findings,
					findingNumbers,
					orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
					pairExtent.stated(), context, orderEntries);
			// It states the proposed drug's findings alone, so a finding relating her own orders is no chip of it (ADR
			// Decision 620).
			chipsFollowTheAnswer = moduleAnswer != null;
		} else if (context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (switchAnswer = composeSwitch(question, questionDrugs, screenedSubstances, findings, findingNumbers,
						orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						pairExtent.stated(), orderEntries, context)) != null) {
			// One of her drugs switched to another: the new drug against her medications other than the one it replaces
			// (ADR Decision 219).
			moduleAnswer = switchAnswer;
			answeredAsASwitch = true;
		} else if (context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (pairAnswer = composeWhetherTwoDrugsNotHersInteract(question, questionDrugs, screenedSubstances, findings,
						findingNumbers, orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						orderEntries, context)) != null) {
			// Whether two drugs, neither hers, interact: "Yes" where the data relates them (ADR Decision 220); whether one
			// changes the other's effect: what relates them, and neither "Yes" nor "No" (ADR Decision 286).
			moduleAnswer = pairAnswer;
		} else if (context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()
				&& (twoProposalsAnswer = composeTwoProposalsTogether(question, questionDrugs, screenedSubstances, findings,
						findingNumbers, orderRecordNumbers,
						orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
						pairExtent.stated(), mappings, orderEntries, context)) != null) {
			// Two drugs proposed together, neither hers: each answered as its own proposal (ADR Decision 222).
			moduleAnswer = twoProposalsAnswer;
			// One of them named as hers, which she takes none of, is given no answer of its own, so neither are its findings
			// against her medications a chip: only what the answer states is (ADR Decision 655).
			for (AskedDrug drug : askedDrugs(question, questionDrugs, context, true)) {
				chipsFollowTheAnswer |= believedHers(question, drug, screenedSubstances);
			}
		} else if (onlyHerOwnOrdersSharingASubstance(findings) && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()) {
			boolean proposes = proposesADrugNotHers(question, questionDrugs, screenedSubstances);
			// A combination named as one product is answered as one drug, named as asked, over what the drug-in-play arm
			// stated of each of its substances: two substances open the question-pair arm, which states no rows below the
			// floor (ADR Decision 304).
			String product = combinationAskedAbout(question, questionDrugs, context);
			PairChipExtent extent = product == null ? pairExtent.stated() : productExtent(pairExtent, questionDrugs);
			// And a question whether it interacts with her medications, or which of them it interacts with: which orders
			// the data lists it against, and how rated, with no word on withholding (ADR Decision 320).
			// And whether she is on a drug she is not on, answered as whether it interacts, after saying she is not (ADR
			// Decision 365).
			boolean onIt = !proposes && asksWhetherSheIsOnIt(question, questionDrugs)
					&& !askedDrugs(question, questionDrugs, context, false).isEmpty()
					&& !askedDrugs(question, questionDrugs, context, false).get(0).isHers(screenedSubstances);
			boolean relates = !proposes && (asksWhetherItInteracts(question, questionDrugs) || onIt);
			moduleAnswer = composeFromBelowFloor(proposes, relates, questionDrugs, screenedSubstances, extent, mappings,
					context, product);
			if (moduleAnswer == null) {
				// A question whether the drug interacts with her medications is answered where the check related it to
				// none of them: "relates X to none of …" answers it as it answers a proposal (ADR Decision 181). Not
				// below the floor, whose sentence is about withholding and leaves "does it interact?" unanswered.
				moduleAnswer = composeFromNoPair(proposes || asksWhetherItInteracts(question, questionDrugs) || onIt, questionDrugs,
						screenedSubstances, orderEntries, extent, mappings, matched, context, reading.states(), unidentified,
						product);
			}
			if (moduleAnswer == null) {
				// And a drug asked about beside a group of hers, which a patient with no orders has none of: "What monitoring
				// is needed if I add rifampicin to her ARVs?" is asked beside her medications (ADR Decision 809).
				moduleAnswer = composeFromNoActiveOrders(proposes || relates
						|| asksOfADrugBesideAGroupOfHers(question, questionDrugs, orderEntries), questionDrugs, mappings, matched,
						context, reading.states(), product);
			}
			if (moduleAnswer == null) {
				moduleAnswer = composeFromNoIdentifiedOrders(proposes, questionDrugs, screenedSubstances, mappings, matched,
						context, reading.states(), unidentified.size(), product);
			}
			if (moduleAnswer != null && onIt && !context.getActiveDrugOrders().isEmpty()) {
				moduleAnswer = askedDrugs(question, questionDrugs, context, false).get(0).label + NOT_HER_MEDICATION + "\n"
						+ moduleAnswer;
			}
			// A finding that her own orders share a substance says nothing about the drug proposed, so it does not
			// stop the answer; it is stated after it (ADR Decision 159).
			moduleAnswer = withHerOwnOrdersSharingASubstance(moduleAnswer, findings, findingNumbers, orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers);
		}
		if (moduleAnswer == null && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()) {
			moduleAnswer = composeAfterAList(question, questionDrugs, screenedSubstances, orderEntries, findings,
					findingNumbers, orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
					pairExtent, mappings, matched, context, reading.states(), unidentified, stopped);
			// Its bottom line as the drug asked alone records it (ADR Decision 561).
			summary = moduleAnswer == null ? null : proposalBottomLine(moduleAnswer);
		}
		// Three or more drugs asked about together, hers or not: which she takes, what relates them, and each she does not take
		// answered as its proposal (ADR Decision 309).
		if (moduleAnswer == null && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()) {
			moduleAnswer = composeSeveralDrugsTogether(question, questionDrugs, screenedSubstances, findings, findingNumbers,
					orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
					pairExtent.stated(), context);
			chipsFollowTheAnswer = moduleAnswer != null;
		}
		// A drug proposed beside one of hers that the data relates to her orders only without a rating, or to none: her drug is
		// named, then the answer its proposal alone gets, over the drug-in-play arm's own statement of it (ADR Decision 306).
		if (moduleAnswer == null && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()) {
			moduleAnswer = composeProposedBesideHerOwnUnrated(question, questionDrugs, screenedSubstances, findings,
					pairExtent, mappings, orderEntries, matched, context, reading.states(), unidentified);
		}
		// The class a question names, where it is a drug group this module carries (ADR Decision 298) or an ATC group (ADR
		// Decision 368), and how a sentence names it.
		CrossReactivityGroup askedGroup = namedClass == null ? null
				: DrugClassNames.groupNamedBy(namedClass, drugReferenceService.getCrossReactivityGroups());
		String askedAtcGroup = namedClass == null ? null : DrugClassTerms.atcGroupOf(namedClass);
		Predicate<Set<String>> askedClass = askedGroup != null ? askedGroup::containsAnyCodeForDuplicateTherapy
				: askedAtcGroup != null ? codes -> DrugClassMembersStatement.filedUnder(codes, askedAtcGroup) : null;
		String carried = askedGroup != null ? " in the drug group this module carries as " + askedGroup.getName()
				: askedAtcGroup != null ? " in the " + DrugClassMembersStatement.groupPhrase(askedAtcGroup)
						+ (DrugClassMembersStatement.namesSeveralGroups(askedAtcGroup) ? "" : " (" + namedClass + ")")
				: null;
		// Whether, or which of, her antiretrovirals or TB drugs she is on, where the question names no class: her orders in that
		// group by their ATC codes, as Decision 630 reads her groups (ADR Decision 666). The model called co-trimoxazole both.
		boolean asksWhichOfAClass = QueryScopeRouter.asksWhichOfADrugClassSheIsOn(question);
		String askedHerGroup = askedClass == null && namedClass == null && questionDrugs.isEmpty()
				&& (asksWhichOfAClass || QueryScopeRouter.asksWhetherSheIsOnADrugClass(question))
						? DrugClassTerms.arvOrTbGroupNamed(question) : null;
		Predicate<Set<String>> askedHerGroupMembers = askedHerGroup == null ? null
				: DrugClassTerms.membersOf(askedHerGroup, drugReferenceService.getCrossReactivityGroups());
		// A question whether her medications duplicate one another: what the screen found, each a line, and what the check
		// does not cover (ADR Decision 232); found none, what it compared, and never "No" (ADR Decision 294). Naming a class,
		// about that class (ADR Decision 530).
		if (moduleAnswer == null && context != null && questionDrugs.isEmpty()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety() && QueryScopeRouter.asksAboutDuplicateTherapy(question)) {
			Map<String, Integer> herOrderRecords = orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context)
					: orderRecordNumbers;
			moduleAnswer = askedClass == null ? null
					: composeDuplicateTherapyInClass(askedClass, carried, askedGroup != null ? "drug group" : "class",
							findings, findingNumbers, orderRecordNumbers, herOrderRecords, orderEntries, context);
			boolean aboutTheClass = moduleAnswer != null;
			if (moduleAnswer == null) {
				moduleAnswer = composeDuplicateTherapy(findings, findingNumbers, orderRecordNumbers, herOrderRecords,
						duplicateTherapyLines(orderEntries, context, herOrderRecords), context, screenedSubstances.size(),
						unidentified.size());
			}
			// Duplicates found open with the sentence naming them (ADR Decision 517), as an answer about a class does with
			// its own (ADR Decision 530).
			summary = moduleAnswer != null && (aboutTheClass || moduleAnswer.startsWith(DUPLICATES_FOUND_OPENING))
					? moduleAnswer.split("\n", -1)[0] : null;
		}
		// Two drugs asked about together that the interaction data relates in no way, at any rating: that, and which she takes
		// (ADR Decision 302).
		if (moduleAnswer == null && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety()) {
			// Her orders' records even where no finding was raised to index them, as Decision 204's answer cites them.
			moduleAnswer = composeTwoDrugsTheDataDoesNotRelate(question, questionDrugs, screenedSubstances, findings,
					findingNumbers, orderRecordNumbers,
					!orderRecordNumbers.isEmpty() ? orderRecordNumbers
							: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings), context),
					mappings, orderEntries, context);
			answeredAsAListedPair = moduleAnswer != null;
			// It states no finding about her own drugs against her other orders (ADR Decision 618), so their chips go too,
			// whatever the question's wording (ADR Decision 620).
			chipsFollowTheAnswer |= answeredAsAListedPair;
		}
		// Whether she is on any drug of a group this module carries: her orders in it (ADR Decision 298), or of a class an ATC
		// group IS, by that group (ADR Decision 368).
		Predicate<Set<String>> onClass = askedClass != null ? askedClass : askedHerGroupMembers;
		String onCarried = askedClass != null ? carried
				: askedHerGroupMembers != null ? " among the " + DrugClassTerms.spokenName(askedHerGroup, true)
						+ " this module reads by their ATC codes" : null;
		if (moduleAnswer == null && onClass != null && questionDrugs.isEmpty()
				&& (QueryScopeRouter.asksWhetherSheIsOnADrugClass(question) || asksWhichOfAClass)
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			// One name per ORDER, so two orders of one drug count as two (ADR Decision 379).
			List<String> inIt = eachOrderFiledUnder(onClass, orderEntries, context);
			// Beside an order the drug data does not identify, what holds of the orders it identifies, Decision 161's line
			// naming the rest (ADR Decision 597).
			if (inIt == null && noneItIdentifiesIsIn(onClass, unidentified, orderEntries, context)) {
				moduleAnswer = NONE_IT_IDENTIFIES_OPENING + onCarried.trim() + ".";
			}
			if (inIt != null) {
				// Whether she is on MORE than one: "Yes —" only for two or more; one is stated, and neither "Yes" nor "No"
				// (ADR Decision 379). Which of them she is on is answered with no "Yes" at all (ADR Decision 666).
				boolean moreThanOne = QueryScopeRouter.asksWhetherSheIsOnMoreThanOneOfADrugClass(question);
				String yes = asksWhichOfAClass ? "" : "Yes — ";
				String named = DrugSafetyValidator.joinPartners(collapsedByName(inIt));
				moduleAnswer = inIt.isEmpty() ? "None of this patient's active medication orders is" + onCarried + "."
						: inIt.size() == 1 ? (moreThanOne || asksWhichOfAClass ? "One" : "Yes — one")
								+ " of this patient's active medication orders is" + onCarried + ": " + named + "."
						: yes + inIt.size() + " of this patient's active medication orders are" + onCarried + ": " + named
								+ ".";
			}
		}
		// A drug class proposed: the module chooses no drug of it and rates none — it states that the class was not resolved
		// to a substance, her orders in it and her recorded drug allergies in it (ADR Decision 347).
		if (moduleAnswer == null && namedClass != null && questionDrugs.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety() && context.contraindicationRecordsRead()
				&& QueryScopeRouter.proposesADrugClass(question,
					DrugClassTerms.termsOf(namedClass, drugReferenceService.getCrossReactivityGroups()))) {
			moduleAnswer = composeClassProposal(namedClass, askedGroup, orderEntries, context, false);
			classBottomLine = moduleAnswer == null ? null : classProposalBottomLine(moduleAnswer);
		}
		// Whether she is allergic to a class: her recorded drug allergies in it (ADR Decision 367).
		if (moduleAnswer == null && namedClass != null && questionDrugs.isEmpty() && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety() && context.contraindicationRecordsRead()
				&& QueryScopeRouter.asksWhetherAllergicToADrugClass(question,
					DrugClassTerms.termsOf(namedClass, drugReferenceService.getCrossReactivityGroups()))) {
			moduleAnswer = composeClassProposal(namedClass, askedGroup, orderEntries, context, true);
		}
		// Her drug allergies, asked for: listed from her allergy records, as the chart spells each (ADR Decision 366).
		if (moduleAnswer == null && herDrugAllergiesAsked) {
			moduleAnswer = recordedDrugAllergiesLine(context);
		}
		// Whether she is allergic to any of her medications: what her allergy findings say of them (ADR Decision 295).
		if (moduleAnswer == null && allergyToHerMedications
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			moduleAnswer = composeAllergyToHerMedications(findings, findingNumbers, orderRecordNumbers,
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers, context,
					unidentified.size());
		}
		// A screen of her medications that related nothing is answered with what the screen established (ADR Decision
		// 162): the screen note's own words, or, with no active orders at all, that there are none to check.
		if (moduleAnswer == null && context != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& context.chartReadForSafety() && questionDrugs.isEmpty()
				&& QueryScopeRouter.asksOnlyToScreenHerMedications(question)) {
			moduleAnswer = composeFromAScreenThatRelatedNothing(question, screenNoteIndex, screenedSubstances.size(),
					pairExtent.stated(), findings,
					findingNumbers, orderRecordNumbers,
					// A screen that raised no finding still cites the orders of the pairs it names (ADR Decision 589), so
					// the index the findings would have built is built for it.
					orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords != null ? findingRecords
							: new DrugOrderRecords(mappings), context) : orderRecordNumbers,
					context, unidentified.size());
			// Opened by the screen note, it opens with its bottom line (ADR Decisions 512, 517).
			String noPair = screenSummary(findings, 0, noPairOpener(pairExtent.stated()));
			summary = moduleAnswer != null && moduleAnswer.startsWith(noPair + "\n") ? noPair : null;
		}
		// A word with no near name in the data may be no drug at all — "Can I give her oranges?" — so the question takes the
		// chart answer, and the statement follows it (ADR Decision 384); a near name keeps the module's "Did you mean".
		String uncheckedWord = null;
		// One drug asked about beside a group of hers the module resolves, answered over the two (ADR Decision 632).
		boolean besideAResolvedGroup = false;
		Set<String> besideTheGroupStated = null;
		// Each finding a group answer states over fewer of her orders than it names, as stated (ADR Decision 633).
		Map<String, SafetyWarning> findingsAsStated = new HashMap<String, SafetyWarning>();
		// Whether the answer is that no interaction check was run, which names no order as not checked (ADR Decision 567).
		boolean noCheckWasRun = false;
		if (moduleAnswer == null && unrecognised != null) {
			if (unrecognised.hasSuggestions()) {
				moduleAnswer = unrecognised.statement();
				noCheckWasRun = true;
			} else {
				uncheckedWord = unrecognised.statement();
			}
		}
		// A two-drug question whose one drug the data recognises and whose other it does not: said so, of the pair (ADR
		// Decision 250), where nothing above answered it.
		if (moduleAnswer == null && namedClass == null && drugReferenceService != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			List<AskedDrug> named = askedDrugs(question, questionDrugs, context, false);
			UnrecognisedDrugName beside = named.size() == 1
					? UnrecognisedDrugName.besideANamedDrug(question, questionDrugs, drugReferenceService.getAll(), context) : null;
			if (beside != null) {
				beside.offerHerOrdersNear(context, question);
			}
			if (beside != null && beside.hasSuggestions()) {
				moduleAnswer = beside.statementFor(named.get(0).label);
				// No check of the pair ran, so the named drug against her other orders is no chip of it either: only what
				// the answer states is (ADR Decision 626).
				chipsFollowTheAnswer = true;
				// The word names a group this module carries — "penicillin", as Decision 363 reads it — so her recorded drug
				// allergies in it are stated, as the question naming the group alone states them (ADR Decision 599).
				CrossReactivityGroup group = DrugClassNames.groupNamedBy(beside.word(),
					drugReferenceService.getCrossReactivityGroups());
				String allergies = group == null || context == null || !context.contraindicationRecordsRead() ? null
						: composeClassProposal(group.getName(), group, orderEntries, context, true);
				if (allergies != null) {
					moduleAnswer = moduleAnswer + "\n" + allergies;
				}
			} else if (beside != null && beside.proposedTogether() && namedAsHers(question, named.get(0))
					&& !named.get(0).isHers(screenedSubstances)) {
				// Named as hers, and she is not on it: never proposed, so given no verdict of its own against her medications,
				// and no chip — no check of the pair ran (ADR Decision 655).
				moduleAnswer = beside.statementFor(named.get(0).label);
				chipsFollowTheAnswer = true;
			} else if (beside != null) {
				// Proposed with it, the drug the data recognises is answered as its own proposal after the statement (ADR
				// Decision 602): the model answered "Can I give him fluconazole with his klarizom?" with "The records do not
				// address …" beside a Moderate finding against his nevirapine.
				String itsOwn = beside.proposedTogether() && context != null && context.chartReadForSafety()
						? composeProposedBesideAWord(named.get(0), screenedSubstances, findings, findingNumbers,
							orderRecordNumbers,
							orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers,
							pairExtent.stated())
						: null;
				if (itsOwn != null) {
					moduleAnswer = beside.statementFor(named.get(0).label) + "\n" + itsOwn;
				} else {
					uncheckedWord = beside.statementFor(named.get(0).label);
				}
			}
		}
		// One drug asked about beside a group of her medications the module resolves: what the check relates between the two,
		// its chips what it states (ADR Decision 632, superseding Decision 313 for such a group).
		if (!questionDrugs.isEmpty() && context != null && context.chartReadForSafety()
				&& !context.getActiveDrugOrders().isEmpty()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				&& asksOfADrugBesideAGroupOfHers(question, questionDrugs, orderEntries)) {
			List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
			Set<String> stated = new HashSet<String>();
			// Never a product she takes part of, not named as hers: that she already takes part of it is stated of it, "Is
			// rifampicin/isoniazid safe with her ARVs?" of a patient on rifampicin (ADR Decision 421).
			boolean partlyHers = asked.size() == 1 && !Collections.disjoint(asked.get(0).substances, screenedSubstances)
					&& !screenedSubstances.containsAll(asked.get(0).substances) && !namedAsHers(question, asked.get(0));
			String besideTheGroup = asked.size() != 1 || partlyHers ? null : composeHerMedicationGroups(question, findings, findingNumbers,
				orderRecordNumbers, orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context)
						: orderRecordNumbers, orderEntries, context, stated, findingsAsStated, asked.get(0));
			if (besideTheGroup != null) {
				moduleAnswer = besideTheGroup;
				summary = null;
				besideTheGroupStated = stated;
				besideAResolvedGroup = true;
			}
		}
		// What the validator drew apart as about her other medications follows the answer it decided nothing of (ADR Decision
		// 296).
		if (moduleAnswer != null && !apart.isEmpty()) {
			Map<String, Integer> herRecords = orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context)
					: orderRecordNumbers;
			StringBuilder lines = new StringBuilder(moduleAnswer).append("\n").append(ABOUT_HER_OTHER_MEDICATIONS_LEAD);
			for (int n = 0; n < apart.size(); n++) {
				lines.append("\n").append(findingLine(apart.get(n), apartNumbers.get(n), orderRecordNumbers, herRecords,
						false));
			}
			moduleAnswer = lines.toString();
		}
		findings = allFindings;
		findingNumbers = allFindingNumbers;
		// A group of her medications asked about by name — "his ARVs and TB drugs", "his TB drugs", "his ARVs with each
		// other" — is answered over that group alone, and its chips are what the answer states (ADR Decision 630, the
		// owner's direction that an answer carries nothing beyond what was asked; it supersedes Decisions 221 and 572).
		Set<String> groupStated = null;
		// A class named as hers, "his statins", is that group (ADR Decision 631).
		// Only where the screen the answer is drawn from ran: never "relates none" of a group no check looked at.
		if (questionDrugs.isEmpty() && (namedClass == null
				|| asksOfAClassOfHers(question, drugReferenceService.getCrossReactivityGroups()))
				&& QuestionSafetyCheckRequest.screensHerOrders(question, questionDrugs, context, drugReferenceService)
				&& uncheckedWord == null && !noCheckWasRun && context != null
				&& context.chartReadForSafety()
				&& ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
					ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			Set<String> stated = new HashSet<String>();
			String groupAnswer = composeHerMedicationGroups(question, findings, findingNumbers, orderRecordNumbers,
				orderRecordNumbers.isEmpty() ? orderRecordNumbers(findingRecords, context) : orderRecordNumbers, orderEntries,
				context, stated, findingsAsStated);
			if (groupAnswer != null) {
				moduleAnswer = groupAnswer;
				summary = null;
				classBottomLine = null;
				groupStated = stated;
			}
		}
		// An order the drug data does not identify no longer gives the question up (ADR Decision 161): the answer says
		// which, and that it was not checked. History questions are answered below under their own gate, unchanged.
		// On a screen, stated with what else it did not check, on one line, below (ADR Decision 496).
		List<PatientClinicalContext.ActiveDrugOrder> unidentifiedOnAScreen = null;
		// Not where no check was run at all: a list of orders not checked reads as though the rest were (ADR Decision 567).
		if (moduleAnswer != null && !unidentified.isEmpty() && !noCheckWasRun) {
			if (questionDrugs.isEmpty()) {
				unidentifiedOnAScreen = unidentified;
			} else {
				moduleAnswer = moduleAnswer + "\n" + unidentifiedOrdersLine(unidentified, false);
			}
		}
		// And a recorded drug allergy the data does not identify was compared with nothing: said so, never left to read as
		// checked (ADR Decision 223) — after a question that check bears on, and no other (ADR Decision 388).
		if (moduleAnswer != null && context != null
				&& anAllergyCheckBearsOn(question, questionDrugs, namedClass, drugReferenceService)) {
			List<String> unchecked = new ArrayList<String>();
			// Each as the chart spells it (ADR Decision 227).
			for (String allergen : DrugSafetyValidator.unresolvedDrugAllergens(drugReferenceService, context)) {
				unchecked.add(context.allergySpelling(allergen));
			}
			if (!unchecked.isEmpty()) {
				moduleAnswer = moduleAnswer + "\n" + uncheckedAllergiesLine(unchecked, questionDrugs);
			}
		}
		if (moduleAnswer == null && !historyQuestionDrugRows.isEmpty() && orderHistory != null
				&& ChartSearchAiUtils.getBooleanGlobalProperty(
						ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			PatientClinicalContext history = orderHistory.get();
			moduleAnswer = composeNoOrderEver(drugReferenceService, questionDrugs, history,
					history == null ? Collections.<DrugReference> emptyList() : drugReferenceService.findForActiveOrders(history),
					chart.getMappings(), context);
		}
		// A judged question is the model's, handed only what bears on it (ADR Decision 613).
		if (bearing != null) {
			moduleAnswer = null;
		}
		// A dose the data can weigh is the model's to answer, whatever was composed (ADR Decision 269).
		boolean theDoseIsTheModels = !questionDrugs.isEmpty()
				&& QueryScopeRouter.statesADose(wordsBesideItsNames(question, questionDrugs)) && aDoseCanBeWeighed();
		// A finding about a drug the question says was stopped is not handed to the model, which refused the drug proposed on
		// its account: the module states it after the answer (issue #577, ADR Decision 859). The other records keep their
		// numbers.
		String stoppedStatement = null;
		if (moduleAnswer == null || theDoseIsTheModels) {
			stoppedStatement = withoutTheStoppedDrugs(renderedFindings, renderedNumbers, stopped, mappings, text,
				context);
		}
		PatientChart injected = new PatientChart(text.toString(), Collections.unmodifiableList(mappings),
				chart.getFocusIndices());
		if (asksWhatItDoes) {
			injected.markAsksWhatADrugDoesToHer();
		}
		if (bearing != null) {
			injected.markFindingsBearingOnTheQuestion(bearing);
		}
		// What the interaction of two drugs is, or whether one changes the other, answered by the module: only the findings
		// its answer states bear on it, and only they are published as chips (ADR Decision 615, the owner's direction that an
		// answer carries nothing the question did not ask). "How do isoniazid and stavudine interact?" stated that pair's
		// finding beside chips of each drug against her other medications. A drug of the two that is not hers is weighed for
		// her, and its findings against her medications are lines of the answer (ADR Decision 425), so they stand.
		// So does every answer chipsFollowTheAnswer marks: each leaves out what is about her own drugs alone, so its chips do
		// too (ADR Decisions 619, 620).
		if (bearing == null && moduleAnswer != null && !questionDrugs.isEmpty()
				&& (chipsFollowTheAnswer
						|| QueryScopeRouter.asksAboutThePairsInteraction(wordsBesideItsNames(question, questionDrugs))
						|| QueryScopeRouter.asksWhetherOneDrugChangesTheOther(wordsBesideItsNames(question, questionDrugs))
						// and whether the two interact, trimmed to the pair as well (ADR Decision 616)
						|| QueryScopeRouter.asksWhetherTwoDrugsInteract(wordsBesideItsNames(question, questionDrugs))
						// and whether to stop one drug: "Should I stop his dapsone?" of a patient on none was told there is no
						// order of it to stop beside six chips of dapsone against his medications (ADR Decision 651)
						|| QueryScopeRouter.asksWhetherItIsSafeToStopHerDrug(wordsBesideItsNames(question, questionDrugs))
						|| QueryScopeRouter.asksWhetherToStopHerDrug(wordsBesideItsNames(question, questionDrugs)))) {
			Set<Integer> cited = ChartSearchAiUtils.citedIndexes(moduleAnswer);
			Set<String> stated = new HashSet<String>();
			for (int f = 0; f < renderedFindings.size(); f++) {
				if (cited.contains(renderedNumbers.get(f))) {
					stated.add(renderedFindings.get(f).getDetail());
				}
			}
			// An answer stating no finding — two drugs the data does not relate — publishes none (ADR Decision 618).
			injected.markFindingsBearingOnTheQuestion(stated);
		}
		// A duplicate-therapy question: only the findings its answer cites (ADR Decision 654). Answered that no two of her
		// medications duplicate each other, it carried the screen's interaction chips, none of them a duplicate.
		if (bearing == null && moduleAnswer != null && QueryScopeRouter.asksAboutDuplicateTherapy(question)) {
			Set<Integer> cited = ChartSearchAiUtils.citedIndexes(moduleAnswer);
			Set<String> stated = new HashSet<String>();
			for (int f = 0; f < renderedFindings.size(); f++) {
				if (cited.contains(renderedNumbers.get(f))) {
					stated.add(renderedFindings.get(f).getDetail());
				}
			}
			injected.markFindingsBearingOnTheQuestion(stated);
		}
		// A drug the question names as hers that she is not on, where the model answers: what the clinician believes she takes
		// is never proposed (ADR Decision 655), so its findings against her medications are not published, only those
		// against the other drugs the question names, each hers as the order she takes it in (ADR Decision 659). "Is
		// fluconazole safe with her ARVs and her simvastatin?" carried simvastatin's interactions with five of her orders.
		if (bearing == null && moduleAnswer == null && questionDrugs.size() > 1) {
			List<AskedDrug> named = askedDrugs(question, questionDrugs, context, false);
			Set<String> unpublished = new HashSet<String>();
			for (AskedDrug drug : named) {
				if (!believedHers(question, drug, screenedSubstances)) {
					continue;
				}
				Set<Object> others = new HashSet<Object>();
				for (AskedDrug other : named) {
					if (other != drug) {
						others.addAll(other.substances);
						others.addAll(ofHerOrders(other, orderEntries, context));
					}
				}
				for (SafetyWarning finding : renderedFindings) {
					if (isAbout(finding, drug.substances) && !hasPartnerOf(finding, others)) {
						unpublished.add(finding.getDetail());
					}
				}
			}
			if (!unpublished.isEmpty()) {
				Set<String> published = new HashSet<String>();
				for (SafetyWarning finding : renderedFindings) {
					if (!unpublished.contains(finding.getDetail())) {
						published.add(finding.getDetail());
					}
				}
				injected.markFindingsBearingOnTheQuestion(published);
			}
		}
		// A group of her medications asked about: only what its answer states (ADR Decision 630).
		if (besideTheGroupStated != null) {
			injected.markFindingsBearingOnTheQuestion(besideTheGroupStated);
		}
		if (groupStated != null) {
			injected.markFindingsBearingOnTheQuestion(groupStated);
		}
		// A group of hers named and not asked of: the model is not to read it as her medications (ADR Decision 637).
		if (groupOfHersNotAskedOf) {
			injected.markNamesAGroupOfHersNotAskedOf();
		}
		if ((besideTheGroupStated != null || groupStated != null) && !findingsAsStated.isEmpty()) {
			injected.markFindingsAsStated(new HashMap<String, Object>(findingsAsStated));
		}
		// Stamped on the chart the injector built and on no other, because only this pass knows what
		// it resolved (issue #469). A chart this method returns early is one it resolved nothing on,
		// and states none. Whether the answer is USED is LlmInferenceService's to decide.
		// A proposal that said what the drug is for: the check weighed none of it, and the answer says so rather than read
		// as a word on that use (ADR Decision 213).
		// A choice of drug asked of the module — "Which pain medication is safe for her?" — is answered with the screen of
		// what she takes, under a lead saying it chooses none and clears none, and with the purpose it did not weigh (ADR
		// Decision 293).
		boolean choice = moduleAnswer != null && questionDrugs.isEmpty() && QueryScopeRouter.asksWhichDrugToGiveHer(question);
		if (choice) {
			moduleAnswer = CHOOSES_NO_DRUG_LEAD + "\n" + moduleAnswer;
		}
		// Which of her medications are high risk, likewise, under a lead saying it rates no risk (ADR Decision 300).
		if (moduleAnswer != null && questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhichOfHerMedicationsAreHighRisk(question)) {
			moduleAnswer = RATES_NO_RISK_LEAD + "\n" + moduleAnswer;
		}
		// Which drugs to avoid in her: her recorded drug allergies and the screen, under a lead saying it lists none to avoid
		// (ADR Decision 324). Not where her allergy records were not read: the allergy line would be a guess.
		if (moduleAnswer != null && questionDrugs.isEmpty() && QueryScopeRouter.asksWhichDrugsToAvoid(question)) {
			moduleAnswer = context == null || !context.contraindicationRecordsRead() ? null
					: listsNoDrugToAvoidLine(context) + "\n" + moduleAnswer;
		}
		// Whether to stop her drug: what relates it to her other medications, under a lead saying the check weighs no stopping
		// (ADR Decision 335).
		if (moduleAnswer != null && !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherItIsSafeToStopHerDrug(wordsBesideItsNames(question, questionDrugs))
				&& !moduleAnswer.contains(" is not one of this patient's active medications, so there is no order of it to stop")) {
			moduleAnswer = WEIGHS_NO_STOPPING_LEAD + "\n" + moduleAnswer;
		}
		// What to monitor with her medications, likewise: the screen, under a lead saying it sets no monitoring (ADR
		// Decision 297).
		if (moduleAnswer != null && questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhatToMonitorWithHerMedications(question)) {
			moduleAnswer = SETS_NO_MONITORING_LEAD + "\n" + moduleAnswer;
		}
		// A drug the question names as hers, and she is not on it: said before the answer, wherever the answer came from
		// (ADR Decision 315). Where she has no active order at all, the answer already says so.
		List<AskedDrug> askedOnce = moduleAnswer == null || questionDrugs.isEmpty() || context == null
				|| context.getActiveDrugOrders().isEmpty() ? Collections.<AskedDrug> emptyList()
						: askedDrugs(question, questionDrugs, context, false);
		if (askedOnce.size() == 1) {
			AskedDrug named = askedOnce.get(0);
			if (namedAsHers(question, named) && Collections.disjoint(named.substances, screenedSubstances)
					&& !moduleAnswer.startsWith(named.label + " is not")) {
				moduleAnswer = named.label + NOT_HER_MEDICATION + "\n" + moduleAnswer;
			}
		}
		// One drug asked about beside a group of her medications the question names: answered as beside her medications,
		// under a lead saying the check cannot tell which of her orders the group means (ADR Decision 313).
		// Only one the module cannot resolve: "cannot tell which … are the "ARVs"" is false of a group it resolves, beside
		// which something else asked of keeps this answer (ADR Decision 646).
		String group = besideAResolvedGroup || moduleAnswer == null || questionDrugs.isEmpty() || context == null
				|| context.getActiveDrugOrders().isEmpty() ? null : QueryScopeRouter.groupOfHerMedicationsNamed(question);
		boolean resolvedGroupOnly = false;
		if (group != null && !DrugClassTerms.herMedicationGroupsNamed(question, drugReferenceService.getCrossReactivityGroups())
				.isEmpty()) {
			group = DrugClassTerms.unresolvedGroupOfHers(question, drugReferenceService.getCrossReactivityGroups());
			resolvedGroupOnly = group == null;
		}
		boolean ofTheDrugBesideThem = !questionDrugs.isEmpty() && (asksWhetherItInteracts(question, questionDrugs)
				|| QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(question, questionDrugs)));
		if (group != null && ofTheDrugBesideThem) {
			moduleAnswer = GROUP_NOT_IDENTIFIED_OPENING + group + GROUP_NOT_IDENTIFIED_CLOSING
					+ askedDrugs(question, questionDrugs, context, false).get(0).label + " against all of them.\n" + moduleAnswer;
		} else if (resolvedGroupOnly && (ofTheDrugBesideThem || !questionDrugs.isEmpty()
				// and whether it is safe to give it with them, a proposal beside a group it resolves (ADR Decision 769)
				&& QueryScopeRouter.asksWhetherItIsSafeToGiveADrugWithHerGroup(wordsBesideItsNames(question, questionDrugs)))) {
			// Beside groups it resolves, what else the question asks of, or the drug being one of them, kept the drug against
			// all her medications, which is said (ADR Decision 646).
			moduleAnswer = ALL_HER_MEDICATIONS_OPENING + askedDrugs(question, questionDrugs, context, false).get(0).label
					+ ALL_HER_MEDICATIONS_CLOSING + "\n" + moduleAnswer;
		}
		String purpose = moduleAnswer == null ? null
				: choice ? QueryScopeRouter.statedPurposeOfAChoice(question)
				: questionDrugs.isEmpty() ? null
				: QueryScopeRouter.statedPurposeAsWritten(question, wordsBesideItsNames(question, questionDrugs));
		if (purpose != null) {
			moduleAnswer = moduleAnswer + "\n" + PURPOSE_NOT_WEIGHED_OPENING + purpose + ").";
		}
		// How to manage an interaction, or an alternative to a drug: what the check found, under a lead saying it advises
		// neither (ADR Decision 418).
		if (moduleAnswer != null && !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksHowToManageAnInteraction(wordsBesideItsNames(question, questionDrugs))) {
			moduleAnswer = MANAGES_NO_INTERACTION_LEAD + "\n" + moduleAnswer;
		} else if (moduleAnswer != null && !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksForAnAlternativeTo(wordsBesideItsNames(question, questionDrugs))) {
			moduleAnswer = CHOOSES_NO_ALTERNATIVE_LEAD + "\n" + moduleAnswer;
		}
		// Which of two to stop, or which causes their interaction: what relates them, under a lead choosing neither (ADR
		// Decision 411).
		if (moduleAnswer != null && !questionDrugs.isEmpty() && !moduleAnswer.startsWith(COMPARES_NO_DRUGS_LEAD)
				&& QueryScopeRouter.asksWhichOfTwoToStop(wordsBesideItsNames(question, questionDrugs))) {
			moduleAnswer = COMPARES_NO_DRUGS_LEAD + "\n" + moduleAnswer;
		}
		// A lead a question takes folds its limit into the bottom line, so the one sentence a client shows keeps it, and
		// stays whole under it (ADR Decision 517).
		// The lines the summary states whole, so a client is not shown them again under it (ADR Decision 560).
		Set<String> linesStatedWhole = new LinkedHashSet<String>();
		if (moduleAnswer != null && summary != null) {
			String[] folded = withLeadsFoldedIntoTheBottomLine(moduleAnswer, summary, linesStatedWhole);
			if (folded != null) {
				moduleAnswer = folded[0];
				summary = folded[1];
			} else {
				summary = null;
			}
		}
		if (moduleAnswer != null && summary == null && classBottomLine != null) {
			summary = classBottomLine;
			// Its two lines, her orders and her allergies in the class, are stated whole by it, so a client is not shown
			// them again under it (ADR Decisions 560, 591).
			String[] classLines = moduleAnswer.split("\n", -1);
			linesStatedWhole.add(classLines[1]);
			linesStatedWhole.add(classLines[2]);
		}
		// And when the drug would be given, or a condition the question names, which no finding weighs (ADR Decision 394).
		if (moduleAnswer != null && QueryScopeRouter.statesATiming(question)) {
			moduleAnswer = moduleAnswer + "\n" + TIMING_NOT_WEIGHED;
		}
		// And a screen asked of the QT interval, which no finding weighs (ADR Decision 587, the owner's direction).
		if (moduleAnswer != null && questionDrugs.isEmpty() && QueryScopeRouter.namesTheQtInterval(question)) {
			moduleAnswer = moduleAnswer + "\n" + QT_NOT_WEIGHED;
		}
		// And how long it would be given (ADR Decision 419).
		if (moduleAnswer != null && QueryScopeRouter.statesADuration(question)) {
			moduleAnswer = moduleAnswer + "\n" + DURATION_NOT_WEIGHED;
		}
		String condition = moduleAnswer == null || questionDrugs.isEmpty() ? null
				: QueryScopeRouter.statedConditionAsWritten(question, wordsBesideItsNames(question, questionDrugs));
		if (condition != null) {
			moduleAnswer = moduleAnswer + "\n" + CONDITION_NOT_WEIGHED_OPENING + condition + ").";
		}
		// A form named beside the drug: the findings are the drug's and weigh no form, so no verdict rests on them and the
		// answer says the form was not weighed (ADR Decision 334).
		String form = moduleAnswer == null || questionDrugs.isEmpty() ? null
				: QueryScopeRouter.statedForm(wordsBesideItsNames(question, questionDrugs));
		if (form != null) {
			List<AskedDrug> formed = askedDrugs(question, questionDrugs, context, false);
			String withheld = formed.size() == 1 ? WITHHOLD_LEAD_OPENING + formed.get(0).label + WITHHOLD_LEAD_CLOSING : null;
			if (withheld != null && moduleAnswer.startsWith(withheld)) {
				moduleAnswer = FOUND_LEAD_OPENING + formed.get(0).label + ":" + moduleAnswer.substring(withheld.length());
			}
			moduleAnswer = moduleAnswer + "\n" + FORM_NOT_WEIGHED_OPENING + form + ").";
		}
		// A dose the question states is no part of what the findings weigh, so where the data publishes dose ceilings the
		// model answers such a question, the dosing record injected (ADR Decision 269). Where it publishes none, no one can
		// weigh the dose: the module answers as it answers the question without it, and the answer says the dose was not
		// checked (ADR Decision 322) — the model, asked instead, wrote a clearance.
		if (theDoseIsTheModels) {
			moduleAnswer = null;
		}
		// A word taken into a product's name that no drug answers was not checked, and the answer says so (ADR Decision 373).
		if (moduleAnswer != null) {
			for (String word : unrecognisedWordsInAProduct(question, questionDrugs)) {
				moduleAnswer = moduleAnswer + "\n" + notCheckedInTheProduct(word);
			}
		}
		// What was not covered for this patient — the orders the drug data does not identify — closes the answer; what kinds of
		// finding the check does not cover never does (ADR Decision 573).
		// Whether the answer closed on a scope line before it is dropped: that line made it more than one line, which is what
		// gives an answer the sentence a client shows and "Show details" under it (ADR Decision 574).
		boolean closedOnAScopeLine = moduleAnswer != null && closesOnAScopeLine(moduleAnswer);
		if (moduleAnswer != null) {
			moduleAnswer = withWhatWasNotChecked(moduleAnswer, unidentifiedOnAScreen);
		}
		// Every answer of more than one line has one sentence a client shows, the rest collapsed under it (ADR Decisions
		// 519, 529). With no bottom line of its own: what the answer states before its findings, in short, then a count of
		// the findings it cites, so none under it is out of view uncounted — apart from its words, which a client
		// collapses whole under it.
		// And an answer the scope line alone made more than one line keeps them (ADR Decision 574): "The interaction data
		// gives no rated reason to withhold Ibuprofen." in view, the data it rests on under "Show details".
		if (moduleAnswer != null && summary == null && (moduleAnswer.contains("\n") || closedOnAScopeLine)) {
			List<SafetyWarning> cited = new ArrayList<SafetyWarning>();
			Set<Integer> markers = ChartSearchAiUtils.citedIndexes(moduleAnswer);
			for (int i = 0; i < findings.size(); i++) {
				if (markers.contains(findingNumbers.get(i))) {
					cited.add(findings.get(i));
				}
			}
			summary = answeredAsASwitch ? switchBottomLine(moduleAnswer, new HashSet<Integer>(findingNumbers)) : null;
			if (summary == null) {
				// Whether two drugs interact is answered by its second line, the listing between them, so that line is
				// stated with the first before what else was found is counted (ADR Decision 601).
				String[] parts = moduleAnswer.split("\n", 3);
				String stated = answeredAsAListedPair && parts.length > 2 && parts[1].startsWith("The interaction data lists ")
						? parts[0] + " " + parts[1] + "\n" + parts[2] : moduleAnswer;
				summary = statedThenCounted(stated, new HashSet<Integer>(findingNumbers), cited, linesStatedWhole);
			}
			moduleAnswer = openedWithItsBottomLine(moduleAnswer, summary);
		}
		if (moduleAnswer != null) {
			injected.markModuleAnswer(moduleAnswer);
			if (summary != null) {
				injected.markModuleAnswerSummary(summary);
				injected.markModuleAnswerLinesStatedWhole(linesStatedWhole);
				// What a client collapses under it: the rest where the answer opens with it, else the whole answer.
				String details = moduleAnswer.startsWith(summary + "\n") ? moduleAnswer.substring(summary.length() + 1)
						: moduleAnswer;
				boolean statesLimits = false;
				for (String line : details.split("\n", -1)) {
					statesLimits |= saysWhatWasNotChecked(line);
				}
				injected.markModuleAnswerDetailsStateLimits(statesLimits);
			}
		}
		// And, for the same reason, the drugs the question lists that her chart holds no active order for
		// (issue #515), which LlmInferenceService states after the answer.
		injected.markListedDrugsWithNoActiveOrder(listed.stated());
		// And whether the question states a dose of the drug it asks about, which the findings never weigh (ADR Decision
		// 274), so LlmInferenceService says after the answer that it was not checked.
		// And the substances the question names, so the chips it publishes are about them (ADR Decision 387) — or, naming one
		// of her orders by its own name, the substances that order carries (ADR Decision 392).
		Set<Object> stampedSubstances = new LinkedHashSet<Object>(askedSubstances);
		if (stampedSubstances.isEmpty() && orderEntries != null && context != null) {
			for (PatientClinicalContext.ActiveDrugOrder named : herOrdersNamedIn(question, context, drugReferenceService)
					.keySet()) {
				for (DrugReference entry : orderEntries) {
					if (DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context).contains(named)) {
						stampedSubstances.add(entry.substanceGroupKey());
					}
				}
			}
		}
		injected.markQuestionSubstances(stampedSubstances);
		// And whether the screen of her orders ran, the validator's own answer, so LlmInferenceService asks the model to
		// read a question it did not run for (ADR Decision 489) without deriving its own.
		injected.markScreenedHerOrders(QuestionSafetyCheckRequest.screensHerOrders(question, questionDrugs, context,
			drugReferenceService));
		// And a word in its drug place the data has no near name for, stated after the chart answer (ADR Decision 384).
		injected.markUncheckedWordStatement(moduleAnswer == null ? uncheckedWord : null);
		injected.markStatesADose(!questionDrugs.isEmpty()
				&& QueryScopeRouter.statesADose(wordsBesideItsNames(question, questionDrugs))
				// or beside a class proposed (ADR Decision 347)
				|| namedClass != null && QueryScopeRouter.statesADoseOfADrugClass(question,
					DrugClassTerms.termsOf(namedClass, drugReferenceService.getCrossReactivityGroups())));
		// And, where the question names a class whose ATC group IS that class, which of her orders the data files there —
		// none only where every order of hers was read and identified (ADR Decision 275).
		String classGroup = DrugClassTerms.atcGroupOf(namedClass);
		injected.markOrdersInTheNamedClass(classGroup,
				classGroup == null ? null : ordersFiledUnder(classGroup, orderEntries, context));
		// And each drug the question names by a name the label printed for it is not built from — "glibenclamide", which
		// the data labels Glyburide — so LlmInferenceService says which drug that label is (ADR Decision 277).
		injected.markNamedAsAsked(namedAsAsked(question, questionDrugs, context));
		// And the rows of the drug a question asks whether she has ever taken (ADR Decision 151), so LlmInferenceService
		// publishes no chip about giving it beside that question either.
		injected.markHistoryQuestionDrugRows(historyQuestionDrugRows);
		// And the drugs the question proposes that her orders already carry (issue #548), off the findings
		// that say so and nothing else, so LlmProvider's clause after the question is stated exactly where
		// such a finding is in the prompt.
		injected.markDrugsAlreadyOrdered(drugsAlreadyOrdered(findings));
		// And the line of each finding about the drug the question proposes against one of her orders (ADR Decision
		// 147), which LlmInferenceService states after a model's answer that does not cite it.
		// The record each of her orders is (ADR Decision 168), which the module's own sentences after a model's answer
		// cite — so ungated, as the composed answer's numbers are, and numbered where no finding was raised too: the
		// statement of her conflicting orders on an allergy question cites them for the chips the answer's own check
		// raises, whatever this pass raised (ADR Decisions 124, 168).
		Map<String, Integer> herOrderRecords = orderRecordNumbers.isEmpty()
				? orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings), context)
				: orderRecordNumbers;
		injected.markProposalOwnOrderFindingLines(proposalOwnOrderFindingLines(question, questionDrugs, findings,
				findingNumbers, herOrderRecords));
		injected.markOrderRecordNumbers(herOrderRecords);
		// And the findings about a drug the question says was stopped, where a model answers (issue #577).
		injected.markStoppedDrugStatement(stoppedStatement);
		// Carry the query-scoped stamp across the reconstruction. LlmInferenceService.searchStreaming
		// derives its KV-cache decision from PatientChart.isQueryScoped() precisely so a mode-flip /
		// GP-read race cannot mis-scope the persist; a fresh PatientChart defaults the flag to false,
		// so dropping it here would silently re-arm exactly that hazard for question-dependent slices
		// (the medications path — the flagship scoped intent — is also the likeliest drug-ref match).
		if (chart.isQueryScoped()) {
			injected.markQueryScoped();
		}
		// And the preFilter stamp, for the same reason one level along: the audit row's search mode
		// is derived from these two flags, so a rebuild that dropped this one would file a
		// focus-hinted prompt as a plain full chart — the wrong-signal failure issue #178 is about.
		if (chart.isPreFiltered()) {
			injected.markPreFiltered();
		}
		// Same reasoning for the completeness stamp: it is what tells a consumer whether a record's
		// ABSENCE from this chart is meaningful, and a fresh PatientChart declares nothing. Dropping
		// it would silently turn the rebuilt slice into one whose absences look uninformative.
		injected.markCompleteFor(chart.getCompleteResourceTypes());
		// And the withheld types: a rebuild that dropped them would show the model a chart with
		// a refused type's records missing and nothing saying why.
		injected.markWithheldTypes(chart.getWithheldTypes());
		return injected;
	}

	/**
	 * The patient's active drug orders that {@code chart} carries no drug-order record for — the
	 * reconciliation of the drug-safety layer's {@code OrderService} read against the serialized
	 * chart the answer is grounded in (issue #118). WARNs when it finds any: the two reads
	 * disagreeing is an anomaly an operator needs to see, and it was previously silent.
	 *
	 * <p>Why this exists. The safety layer reads active orders straight from {@code OrderService}
	 * ({@link PatientClinicalContextBuilder}); the answer is grounded only in the querystore chart.
	 * That independence is a strength — it is what kept the chips correct when the index was behind
	 * — but nothing compared the two, so a divergence surfaced to the clinician as the module
	 * contradicting itself: a chip naming "active order simvastatin" beside an answer stating "No
	 * active medications are recorded." (3.7.1 standalone, HEAD {@code 13690b1}; three phrasings,
	 * so not phrasing sensitivity). Injecting the orders the chart cannot substantiate degrades the
	 * divergence into a missing-record repair instead: the model has the medication list in front of
	 * it, which is the mechanism #110 established for the safety findings.
	 *
	 * <p>Index drift was only the trigger, and fixing it belongs to querystore, which owns
	 * indexing. The same divergence is reachable from a query racing an in-flight index write, a
	 * failed indexing advice, or a partial reindex, so the reconciliation is not conditioned on any
	 * cause.
	 *
	 * <p>An order is substantiated by a chart record carrying its {@code Order} uuid (querystore
	 * indexes its {@code drug_order} document under exactly that — its
	 * {@code DrugOrderRecordSerializer} contract, so the match is exact), or failing that by a
	 * drug-order record whose text names the drug and that is not a record of an order that has
	 * ENDED. Since issue #379 that is not a walk of its own: substantiated is defined AS
	 * {@link DrugOrderRecords#numbersFor} answering with anything, so this test and the citation
	 * reading beside it are built from one index of the chart rather than from two walks of it. They
	 * are not the same RULE — {@link DrugOrderRecords#citableNumberFor} refuses more, and says why.
	 *
	 * <p>The name fallback is deliberate insurance in the
	 * conservative direction: were the uuid contract to change, uuid-only matching would report
	 * every order as missing on every query, and a WARN that fires always reports nothing. A
	 * <em>live</em> drug-order record naming the drug already tells the model the patient has an
	 * order for it, so there is nothing for the answer to deny and nothing to repair.
	 *
	 * <p><b>That argument is about THIS question only, and issue #379 added one it does not cover.</b>
	 * Over-matching is free where the answer is "do not WARN, do not inject"; it is a false claim where
	 * the answer is a citation naming WHICH prescription a record is. So the citation reading applies a
	 * refusal of its own rather than borrowing this leg unchanged —
	 * {@link DrugOrderRecords#citableNumberFor}, which carries the measured case.
	 *
	 * <p>That insurance is unavailable for one class of order, and it is worth naming because the
	 * failure it guards against would be silent for it: an order no name could be read for
	 * ({@code ActiveDrugOrder.namedByCodesOnly}, issue #290) carries no names, so {@code namedIn} can
	 * never be true and it is matched by uuid ALONE. It is still reconciled — before #290 it never
	 * reached this list at all — but if the uuid contract drifts, this class of order is where the
	 * drift shows up as a permanent repair rather than as a caught discrepancy.
	 *
	 * <p>Issue #413 adds a partially insured member beside it: an order whose coded {@code Drug}
	 * could not be read keeps whatever its concept and free text name it with, so {@code namedIn} can
	 * still be true. What it can miss is chart prose that renders the prescription under the DRUG's
	 * name, which is the spelling querystore's order text prefers — and misses it only where the
	 * concept is named differently, the two coinciding often enough that the standard dataset's own
	 * order 111 matches either way. So the name fallback is sometimes narrower for such an order than
	 * for a healthy one, without being unavailable.
	 *
	 * <p><strong>Two ways that fallback used to over-match, both fixed, both of which suppressed the
	 * WARN as well as the repair</strong> — so the discrepancy became invisible rather than merely
	 * unrepaired, which is worse than not having the check.
	 *
	 * <p>First, the corpus was every {@code drug_order} record's text regardless of whether the
	 * record described a LIVE order. querystore indexes stopped and discontinued orders too (they
	 * are not voided). So in the renewal shape — stop Simvastatin 20mg, start Simvastatin 40mg, the
	 * replacement's document missing under drift — the stopped record's text named the drug, the new
	 * order counted as substantiated, and the answer reading "Stopped: …" correctly reported no
	 * active medication beside a chip naming one. Issue #118 verbatim, through the ordinary revise
	 * flow. Only records describing a live order now substantiate one — decided by the module's own
	 * order read where it has an answer ({@link RecordMapping#getOrderActive()}, issue #317) and by
	 * the rendered text where it does not ({@link #describesEndedOrder}). The first is what covers
	 * the same renewal shape when the old order lapsed by its {@code auto_expire_date} instead of
	 * being stopped, which querystore renders no marker for and prose therefore cannot see.
	 *
	 * <p>Second, the match itself was a plain substring test, so a short order name was found inside
	 * an unrelated word — an active {@code ASA} order read as substantiated by
	 * {@code "Drug order: Nasal spray"} — and a sibling record could mask an order whose name is a
	 * substring of it ({@code Aspirin} inside {@code Aspirin/Dipyridamole}).
	 * {@code ActiveDrugOrder.namedIn} now shares {@link DrugReference#containsWord} — the existing
	 * symmetric-boundary rule, which is also the rule alias-in-prose matching applies (since issue #330
	 * {@code matchesText} reaches it through the folded arity {@code foldedWordMatch} rather than
	 * through this method, which is the same rule and the same allowance) — rather than introducing a
	 * third matcher beside it and {@code matchesOrderName}. Which of those two it borrows is a real
	 * decision, not a coin toss; {@code namedIn}'s javadoc records why the symmetric one is the
	 * correct and the safe choice for this direction.
	 *
	 * <p>Only reconciled when the chart claims to carry every drug-order record
	 * ({@link PatientChart#isCompleteFor}). A query-scoped slice — the DEFAULT chart mode — omits
	 * everything outside the question's typed scope by design, so absence there says nothing about
	 * the index; treating it as drift would WARN and inject a medication list on nearly every
	 * query. A medications question does scope the slice to drug orders, which is precisely the
	 * question that produced the observed contradiction, so the default mode is still covered.
	 */
	static List<PatientClinicalContext.ActiveDrugOrder> unrepresentedActiveOrders(PatientChart chart,
			PatientClinicalContext context) {
		if (chart == null || context == null || context.getActiveDrugOrders().isEmpty()
				|| !chart.isCompleteFor(QUERYSTORE_DRUG_ORDER_TYPE)) {
			return Collections.emptyList();
		}

		// One RULE with issue #379's record numbering, over an index each builds for the mapping list
		// it asks about: substantiated is exactly "this chart holds a record that IS this order", which
		// is that resolution answering with anything. Sharing the rule rather than writing a second one
		// is what stops the two coming apart about which records are this order.
		DrugOrderRecords records = new DrugOrderRecords(chart.getMappings());

		List<PatientClinicalContext.ActiveDrugOrder> unrepresented =
				new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			if (records.numbersFor(order).isEmpty()) {
				unrepresented.add(order);
			}
		}
		if (!unrepresented.isEmpty()) {
			// WARN, not INFO: the two reads disagreeing means the chart the answer is grounded in is
			// behind the authoritative order list, which an operator must be able to see. The chart
			// comes from the querystore index, so the usual cause is that index being behind — a
			// querystore concern, named here so the log points at the right module.
			// By UUID and never by name (issue #439): an order is on this list because of what this
			// patient is prescribed, and the uuid is the identifier the line is FOR — querystore
			// indexes the drug-order document under it. Through the named rendering and not the list,
			// whose toString carries the display name. → ADR Decision 102.
			log.warn("Active-order reconciliation: {} of {} active drug order(s) have no drug-order record "
					+ "in the retrieved chart, so the answer could deny a medication the drug-safety "
					+ "chips name; injecting them as records. The chart is built from the querystore "
					+ "index, so this normally means that index is behind the OrderService read "
					+ "(querystore owns indexing). Unrepresented order(s): {}",
					unrepresented.size(), context.getActiveDrugOrders().size(),
					PatientClinicalContext.ActiveDrugOrder.uuidsOf(unrepresented));
		}
		return unrepresented;
	}

	/**
	 * The chart's own records, indexed so that ONE walk answers "which numbered record IS this
	 * uuid" for every caller that asks it — {@link #unrepresentedActiveOrders}, which needs only
	 * whether there is one for an order (issue #118); {@link #orderRecordNumbers}, which needs WHICH
	 * (issue #379); and {@link #chartRecordNumbers}, which asks it of a chart record a finding fired
	 * on (issue #305). The readings differ and {@link #numberOfRecord}'s javadoc is where that is
	 * drawn.
	 *
	 * <p><b>One resolution read several ways, and not several resolutions that agree.</b> Before #379
	 * this walk lived inside the reconciliation and threw the identity of the matching record away, so
	 * a second walk was the only way to recover it — and the two could then disagree about which
	 * records substantiate an order, which is the shape issue #151 forbids. Substantiated is now
	 * defined AS {@link #numbersFor} answering with anything.
	 *
	 * <p>One WALK and not one instance: the reconciliation asks about the chart as it ARRIVED and
	 * everything after it about the chart with the reconciliation's own records appended, so there are
	 * two instances over two mapping lists — and since issue #305 the second is built once at the
	 * injection site and HANDED to both of its readers, rather than each building one. A per-call
	 * local either way, which is issue #172's rule met by the shape.
	 *
	 * <p><b>It carries no {@code isCompleteFor} gate</b>, deliberately. That gate answers "is an
	 * ABSENCE meaningful", which is the reconciliation's question and not this one: a query-scoped
	 * chart can carry the drug-order record an order is, and gating on completeness would refuse to
	 * cite a record that is sitting in the prompt. What it costs is not quantified here — a
	 * medications question does declare the drug-order type complete, so the population it changes is
	 * the scoped charts that do not.
	 */
	private static final class DrugOrderRecords {

		/** Resource uuid to the numbers of EVERY record carrying it, in the order the mapping list
		 *  holds them. Type-agnostic: a resource uuid is globally unique, so a record carrying this
		 *  order's uuid IS this order however it is typed.
		 *
		 *  <p><b>Uncollapsed, since issue #379's second round.</b> It was one number per uuid — the
		 *  last, where a chart carried two — with a companion set of the uuids that had been handed
		 *  over more than once, because a map read for a count it has already collapsed cannot answer
		 *  one. <b>The reading that forces the list rather than that count is
		 *  {@link #recordsOfActiveOrders}</b>, which has to name every record under an order's uuid so
		 *  none of them is left citable as a NEIGHBOUR. Said exactly, because the citation's own veto
		 *  reads naturally as the reason and is not: {@link #numberOfRecord} asks whether exactly one
		 *  record carries the uuid, which the contested set answered, so the veto composes with the
		 *  old representation unchanged. Mutate each reading of this field and read the failures. */
		private final Map<String, List<Integer>> recordsByResourceUuid =
				new LinkedHashMap<String, List<Integer>>();

		/** Record number to lowercased text, for the records that may substantiate a LIVE order — one
		 *  ENTRY per admitted record, NOT one concatenated buffer. A record boundary is a real
		 *  boundary: an order name must be found inside ONE record that names it, never spanning two.
		 *  That distinction became load-bearing when {@code ActiveDrugOrder.namedIn} began collapsing
		 *  whitespace runs in its haystack (issue #293) — the separator this used to append was a
		 *  newline, which the collapse turns into a space, so a multi-word name could match across the
		 *  join and substantiate an order neither record names. Fail-OPEN, since substantiated means
		 *  the WARN and the injected record are both suppressed. Measured: one order named
		 *  {@code "Warfarin 5mg"} against records {@code "Drug order: Warfarin"} and
		 *  {@code "5mg tablet, 1 daily"} was reported substantiated. */
		private final Map<Integer, String> liveDrugOrderTexts = new LinkedHashMap<Integer, String>();

		private DrugOrderRecords(List<RecordMapping> mappings) {
			for (RecordMapping mapping : mappings == null
					? Collections.<RecordMapping>emptyList() : mappings) {
				if (mapping.getResourceUuid() != null) {
					// Every record is kept, in mapping-list order, so the readings below can each decide
					// what a second one means. Three successive attempts to write down which records
					// share this key were each measured false, so none is written here: instrument the
					// constructor and read the types it admits.
					List<Integer> carrying = recordsByResourceUuid.get(mapping.getResourceUuid());
					if (carrying == null) {
						carrying = new ArrayList<Integer>(1);
						recordsByResourceUuid.put(mapping.getResourceUuid(), carrying);
					}
					carrying.add(Integer.valueOf(mapping.getIndex()));
				}
				if (QUERYSTORE_DRUG_ORDER_TYPE.equals(mapping.getResourceType())
						&& mapping.getText() != null) {
					// Only records describing a LIVE order may substantiate one. A stopped or
					// discontinued order's record names the drug while saying the patient is no longer
					// on it, so counting it would answer "the chart already covers this order" with a
					// record that in fact tells the model the opposite.
					//
					// Two tests, AND-ed (issue #317). The chart builder now reads OrderService and
					// records, per drug-order record, whether that order is in force; a record is
					// admitted only where the prose and that answer both leave it live. Neither
					// overrules the other and each can only exclude more, which is what makes adding
					// the second safe: it cannot re-admit anything the prose already refused.
					//
					// Each covers what the other cannot. Prose cannot see an order that lapsed by its
					// auto_expire_date, because querystore renders no marker for one — the limitation
					// describesEndedOrder's own javadoc records, and the one that turns a lapsed record
					// into a substantiation for the live order that replaced it. And wherever the read
					// has no answer at all — SerializedRecord.getOrderActive() enumerates when, and is
					// the ONLY place that does — the text is the only evidence there is, which is also
					// what leaves the name fallback intact for the drifted-uuid record it was added
					// for.
					String lower = mapping.getText().toLowerCase(Locale.ROOT);
					if (!describesEndedOrder(lower) && !Boolean.FALSE.equals(mapping.getOrderActive())) {
						liveDrugOrderTexts.put(Integer.valueOf(mapping.getIndex()), lower);
					}
				}
			}
		}

		/**
		 * @return the number of the chart record carrying {@code resourceUuid}, or {@code null} where
		 *         this chart carries none — or carries MORE than one, which it refuses rather than
		 *         answering with the last (issue #305).
		 *
		 *         <p>A second reader of {@link #recordsByResourceUuid}, which that field's javadoc
		 *         already licenses: a resource uuid is globally unique, so a record carrying one IS
		 *         that resource however it is typed. Sharing the index rather than walking the
		 *         mappings again is the one-RULE constraint the record-numbering bullet in
		 *         {@code api/impl/CLAUDE.md} states; what is NOT shared is the READING —
		 *         {@link #numbersFor} is issue #118's fail-open substantiation boolean, so the last
		 *         record costs it nothing, and citing is an affirmative claim about WHICH record.
		 *         <b>ADR Decision 80 is canonical for that argument.</b>
		 *
		 *         <p><b>The third reader now follows the split, and did not until issue #379's second
		 *         round.</b> {@link #citableNumberFor} is issue #379's order-record citation — as
		 *         affirmative as this one — and its uuid leg read {@link #numbersFor}'s, the fail-open
		 *         one, so on a chart carrying two records under one order uuid it cited the last
		 *         indexed while this one cited neither. Decision 80 recorded that as owed against
		 *         Decision 77's measurement; the measurement has been run and the leg now asks this
		 *         method. The two affirmative claims are one reading again.
		 */
		// The null guard is defensive and discriminates nothing — the map is null-safe on get and the
		// constructor stores no null key — as its two siblings on this index also are.
		private Integer numberOfRecord(String resourceUuid) {
			List<Integer> carrying = resourceUuid == null ? null
					: recordsByResourceUuid.get(resourceUuid);
			return carrying == null || carrying.size() != 1 ? null : carrying.get(0);
		}

		/**
		 * @return the numbers of the chart records that ARE {@code order} — the uuid-matched record
		 *         alone where there is one, else every live drug-order record naming it, asked per
		 *         record so that a name cannot be assembled across a record boundary.
		 *
		 *         <p>The uuid leg answers alone rather than being unioned with the name leg: querystore
		 *         indexes a {@code drug_order} document under its {@code Order} uuid, so a uuid match
		 *         is the exact answer and a sibling record that merely NAMES the same drug is not a
		 *         second answer to the same question. The name leg is the drifted-uuid insurance issue
		 *         #118 added.
		 *
		 *         <p><b>Fail-open, and that is what separates it from {@link #numberOfRecord}.</b> A
		 *         second record under one uuid costs this question nothing, so the uuid leg ANSWERS
		 *         rather than refusing — with every such record, its only caller reading
		 *         {@code isEmpty()}. Narrow it to that method's reading and an order two records carry
		 *         becomes UNREPRESENTED, so issue #118 WARNs and injects a duplicate record for a
		 *         prescription the chart already holds twice; {@code ActiveOrderReconciliationTest
		 *         .anActiveOrderTwoOfTheChartsRecordsCarryTheUuidOfIsStillNotInjected} is that case,
		 *         and its records deliberately do not NAME the drug — with the name there the name leg
		 *         answers too and the narrowing is invisible.
		 */
		private List<Integer> numbersFor(PatientClinicalContext.ActiveDrugOrder order) {
			List<Integer> own = recordsCarrying(order);
			if (!own.isEmpty()) {
				return own;
			}
			List<Integer> named = new ArrayList<Integer>();
			for (Map.Entry<Integer, String> record : liveDrugOrderTexts.entrySet()) {
				if (order.namedIn(record.getValue())) {
					named.add(record.getKey());
				}
			}
			return named;
		}

		/** @return whether this chart holds a record that IS {@code order} — one of its own uuid
		 *          records, however many carry that uuid.
		 *
		 *          <p><b>ONE predicate, asked at two sites that must agree.</b>
		 *          {@link #citableNumberFor} takes its uuid leg exactly where this is true, and
		 *          {@link #recordsSeveralOrdersName} skips contesting exactly where it is true. They
		 *          are not two questions that happen to coincide: narrow one alone and an order is
		 *          left out of the contest set and then takes the NAME leg, so one record is cited as
		 *          two different prescriptions in one clause — the rendered symptom
		 *          {@code .oneRecordTwoPrescriptionsWouldBothCiteIsCitedByNeither} is named for,
		 *          though that case does not reach this arrangement and stays green. Narrow either
		 *          site alone and {@code .anOrderWhoseUuidTwoRecordsCarryStillContestsNothingItsNeighbourNames}
		 *          reddens; narrowing the citation side reddens
		 *          {@code .anOrderWhoseUuidTwoRecordsCarryDoesNotFallBackToARecordThatMerelyNamesIt}
		 *          with it. Spelled once so neither can be narrowed on its own. */
		private boolean isOneOfItsOwnRecords(PatientClinicalContext.ActiveDrugOrder order) {
			return !recordsCarrying(order).isEmpty();
		}

		/** @return the numbers of every record carrying {@code order}'s own uuid, EMPTY where it has
		 *          none or has no uuid — the one lookup {@link #numbersFor},
		 *          {@link #isOneOfItsOwnRecords} and {@link #recordsOfActiveOrders} share, so they
		 *          cannot come to disagree about which records an order IS. The READING of that list
		 *          is each caller's own.
		 *
		 *          <p><b>The stored list itself, not a copy or an unmodifiable view.</b> Wrapping would
		 *          put an allocation per ORDER on a path reached whatever
		 *          {@code chartsearchai.drugSafety.citeOrderRecords} says — the issue #118
		 *          reconciliation, which has gates of its own but not that one. What it costs is that
		 *          {@link #numbersFor} can hand the list onward, stated next.
		 *
		 *          <p><b>{@link #numbersFor} hands this list OUT of the class</b>, on its uuid leg,
		 *          where its name leg returns a fresh one. So a consumer that REMOVED FROM or ADDED TO
		 *          that result would mutate the index in place and flip {@link #numberOfRecord}'s
		 *          reading, turning both affirmative refusals into a confident citation. Reordering it
		 *          is a different matter and is unobservable: every read of a list from here asks
		 *          {@code isEmpty()} or unions it, and {@link #numberOfRecord} indexes it only at size
		 *          one — measured by reversing the stored order, which leaves the whole build green.
		 *          Nothing would catch a SIZE change either: replacing the uuid leg with the singleton
		 *          it returned before issue #379's second round is green too. Its one consumer asks
		 *          {@code isEmpty()}; a second that needs more owes the copy. */
		private List<Integer> recordsCarrying(PatientClinicalContext.ActiveDrugOrder order) {
			List<Integer> carrying = order.getUuid() == null ? null
					: recordsByResourceUuid.get(order.getUuid());
			return carrying == null ? Collections.<Integer> emptyList() : carrying;
		}

		/**
		 * @return the numbers of EVERY record carrying any of {@code orders}' own uuids — the records
		 *         that ARE one of this patient's active prescriptions, and so are not citable as any
		 *         other (issue #379).
		 *
		 *         <p><b>Every record and not one per order.</b> Asked one number per order, it left
		 *         the OTHER record, where two carried one uuid, still
		 *         in every neighbouring order's candidate set — free to be cited, by an order that
		 *         merely NAMES it, as the prescription it is not. That defeats the rule
		 *         {@code .aRecordAnotherOrderIsCannotBeCitedForThisOne} pins at one record apiece,
		 *         on the same collapse {@link #numberOfRecord} refuses for issue #305; the case that
		 *         reddens for either single-element pick is
		 *         {@code .aRecordOneOrdersUuidIsCannotBeCitedByANeighbourWhereTwoRecordsCarryThatUuid}.
		 */
		private Set<Integer> recordsOfActiveOrders(
				List<PatientClinicalContext.ActiveDrugOrder> orders) {
			Set<Integer> claimed = new HashSet<Integer>();
			for (PatientClinicalContext.ActiveDrugOrder order : orders) {
				claimed.addAll(recordsCarrying(order));
			}
			return claimed;
		}

		/**
		 * @return the number of the ONE chart record that may be CITED as {@code order}, or null where
		 *         the module cannot say which — the stricter reading of {@link #numbersFor}, and the
		 *         one a {@code safety_finding}'s attribution takes (issue #379).
		 *
		 *         <p><b>It is stricter for a reason the boolean does not have.</b> Issue #118's name
		 *         leg is fail-OPEN by design: it exists to suppress a WARN and an injected record where
		 *         a live drug-order record already tells the model the patient has an order for the
		 *         drug, and over-matching there costs nothing. Citing is an affirmative claim about
		 *         WHICH prescription, so the same over-match becomes false. ADR Decision 77 carries the
		 *         measured case, and {@code .aRecordAnotherOrderIsCannotBeCitedForThisOne} reproduces it.
		 *
		 *         <p><b>The two exclusions it applies are not the same kind of reasoning, and that is why
		 *         one FILTERS and the other VETOES.</b> {@code claimedByUuid} is definitive — a record
		 *         carrying another active order's uuid IS that order — so it is struck from this order's
		 *         candidate set before anything is counted, leaving a neighbouring record the only thing
		 *         this order can be. {@code contested} is not: a record several orders name might be any
		 *         of them, so it stays IN the candidate set (it is a live possibility for this order,
		 *         and a second candidate is already an answer of null) and is refused only as an
		 *         ANSWER. Swap the two treatments and read the failure: with {@code contested} filtering,
		 *         an order that names a contested record AND an uncontested one is left holding the
		 *         uncontested one alone, and cites it — a record it has no more claim on than the
		 *         contested one it was refused.
		 *
		 *         <p>It refuses a record claimed by an ACTIVE order and no other. A second index
		 *         document for an order this patient no longer has is not in that set, so the name leg
		 *         can still reach it; that is #118's fail-open leg and no test states the cell.
		 *
		 *         <p>Neither exclusion reaches the uuid leg, and both are about rival ORDERS: a record
		 *         carrying this order's uuid IS this order, so it cannot be claimed by anyone else and
		 *         no count of who NAMES it can unseat it.
		 *
		 *         <p><b>Rival RECORDS are a third refusal and the leg's own</b> (issue #379's second
		 *         round, the residue ADR Decision 80 recorded as owed against Decision 77's
		 *         measurement). Two records of this chart carrying one order's uuid are both that
		 *         order, and the quoted sentence says nothing about WHICH — so the leg asks
		 *         {@link #numberOfRecord}, issue #305's reading of the same index, and the two
		 *         affirmative claims this class makes are one reading.
		 *
		 *         <p><b>It VETOES rather than falling through to the name leg.</b>
		 *         {@link #numbersFor} already states the reason of this index — <em>a sibling record
		 *         that merely NAMES the same drug is not a second answer to the same question</em> —
		 *         so demoting would union the two legs at exactly the moment the module knows least.
		 *         {@code .anOrderWhoseUuidTwoRecordsCarryDoesNotFallBackToARecordThatMerelyNamesIt} is
		 *         the case that separates the two shapes.
		 *
		 * @param claimedByUuid the numbers of the records some active order carries the uuid OF, from
		 *        {@link #recordsOfActiveOrders} — all of them, never one per order
		 * @param contested the numbers no name-leg answer may be, from {@link #recordsSeveralOrdersName}
		 */
		private Integer citableNumberFor(PatientClinicalContext.ActiveDrugOrder order,
				Set<Integer> claimedByUuid, Set<Integer> contested) {
			if (isOneOfItsOwnRecords(order)) {
				// This chart holds a record of this order, so the order is one of those records and
				// nothing else. numberOfRecord answers where exactly one carries the uuid and refuses
				// where more do; either way the name leg below is not a second answer to it. The same
				// predicate decides recordsSeveralOrdersName's skip, and must — its javadoc says why.
				return numberOfRecord(order.getUuid());
			}
			Integer only = null;
			for (Map.Entry<Integer, String> record : liveDrugOrderTexts.entrySet()) {
				if (!order.namedIn(record.getValue()) || claimedByUuid.contains(record.getKey())) {
					continue;
				}
				if (only != null) {
					return null;
				}
				only = record.getKey();
			}
			return only == null || contested.contains(only) ? null : only;
		}

		/**
		 * @return the numbers of the live drug-order records that MORE THAN ONE of {@code orders} names
		 *         — the records no name-leg citation may be, because the module cannot say which of the
		 *         orders reaching it a model should read that record as.
		 *
		 *         <p><b>Over CANDIDACY and not over what the orders resolved TO</b> (issue #379 round
		 *         two). The first version of this rule counted the numbers orders came back with, so a
		 *         record two orders both name was still handed to one of them whenever the other's own
		 *         resolution returned null — which is exactly the arrangement where the module knows
		 *         LESS, not more. {@code .aRecordTwoOrdersNameIsCitedByNeitherEvenWhereOnlyOneOfThemResolvedIt}
		 *         is that cell.
		 *
		 *         <p><b>Only the orders the uuid leg could not answer for contest anything.</b> An order
		 *         the chart carries a uuid record of IS that record — or, where two carry its uuid, is
		 *         one of those two and still none of the others — so it is not a rival claimant to
		 *         any other — counting its name matches too would refuse a number that is not in
		 *         question, and {@code .anOrderTheChartRecordsUnderAnotherUuidIsCitedByTheRecordThatNamesIt}
		 *         is the shape that would lose one.
		 *
		 *         <p>Counted per ORDER and never per display, which is
		 *         {@code .oneRecordTwoPrescriptionsWouldBothCiteIsCitedByNeither} — measured, because the
		 *         case NAMED for that property, {@code .twoPrescriptionsSharingADisplayAndOneRecordCiteNeither},
		 *         is not the one a per-display count reddens: its two orders spell one display, so a
		 *         per-display key collides there too and it stays green.
		 */
		private Set<Integer> recordsSeveralOrdersName(
				List<PatientClinicalContext.ActiveDrugOrder> orders) {
			Set<Integer> named = new HashSet<Integer>();
			Set<Integer> contested = new HashSet<Integer>();
			for (PatientClinicalContext.ActiveDrugOrder order : orders) {
				if (isOneOfItsOwnRecords(order)) {
					continue;
				}
				for (Map.Entry<Integer, String> record : liveDrugOrderTexts.entrySet()) {
					if (order.namedIn(record.getValue()) && !named.add(record.getKey())) {
						contested.add(record.getKey());
					}
				}
			}
			return contested;
		}
	}

	/**
	 * The numbers of the chart records a finding FIRED ON — issue #305's provenance, resolved off the
	 * same uuid index the order-record numbering reads — and, for an INTERACTION finding, the records of
	 * the active orders it is about (ADR Decision 554), by {@link #orderRecordsOf}, the join the module's
	 * own composed lines cite her orders by. An interaction's evidence is her ORDER: Decision 77 numbers
	 * one only inside a bridge clause, which an order displaying the substance's own name never states,
	 * so without this a finding about her Isoniazid order published no record of that order at all.
	 *
	 * <p>What it answers is not a rendering: nothing about it reaches the prompt, and
	 * {@code renderFinding} never sees it. It rides on the {@code safety_finding} mapping, which is
	 * what {@code LlmInferenceService.extractCitedReferences} surfaces as a citation whenever the model
	 * cites the finding — so the clinician reaches the recorded allergy or condition behind a claim
	 * whether or not the model thought to cite it. That is why this is ungated where the order-record
	 * clause is gated: the clause changes what the MODEL reads, so its effect on generation is a
	 * question an A/B has to settle (ADR Decision 77 carries the arms), while this changes only the
	 * published reference list and has no generation behaviour to settle.
	 *
	 * <p>ASCENDING by record number, deliberately: two chart rows spelling one allergy are folded into
	 * one recorded allergen by {@code DrugSafetyValidator.resolvedAlike}, and their uuids then arrive
	 * in whatever order {@code PatientService} returned the allergies in. Sorting makes THIS list a
	 * function of the chart rather than of that order. It is not the order a client sees:
	 * {@code LlmInferenceService.extractCitedReferences} sorts the reference list by DATE, so a dated
	 * provenance record is reordered against an undated one.
	 *
	 * <p>THIS layer refuses two ways: a uuid this chart carries no record for, and a uuid it carries
	 * more than one record for. It is also empty for anything {@code SafetyWarning.chartRecords()} was
	 * already empty for — and what THAT covers is not restated here, because the whole list across
	 * both layers is enumerated in one place, {@code RecordMapping.getDerivedFrom()}. (A draft of this
	 * paragraph restated it and dropped one of the five, which is exactly what that declaration exists
	 * to stop.) Additive in every case: the record is injected as it was before issue #305.
	 *
	 * <p>The {@code records == null} half of the guard is defensive and unreached: the index is null
	 * only where {@code findings} is empty, and the one call site is inside the loop over those
	 * findings. It is not one of the refusals above — no arrangement produces it — and is kept for the
	 * reason its neighbours in this class are, so a second caller cannot introduce it silently.
	 */
	private static List<Integer> chartRecordNumbers(SafetyWarning finding, DrugOrderRecords records,
			Map<String, Integer> herOrderRecords) {
		if (records == null) {
			return Collections.emptyList();
		}
		Set<Integer> numbers = SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
				? orderRecordsOf(finding, herOrderRecords)
				: new TreeSet<Integer>();
		for (String recordUuid : SafetyWarningReadings.chartRecords(finding)) {
			Integer number = records.numberOfRecord(recordUuid);
			if (number != null) {
				numbers.add(number);
			}
		}
		return new ArrayList<Integer>(numbers);
	}

	/**
	 * The chart record number each active order's DISPLAY may be cited by, keyed on that display —
	 * issue #379, and what turns a finding's {@code "<Substance> from <order display>"} attribution
	 * into one the model can cite instead of joining for itself. Resolved once per injection that
	 * raises a finding — its one consumer — and never per record.
	 *
	 * <p><b>Keyed on the display because that is the string the bridge carries</b>, and it is the very
	 * string {@code DrugSafetyValidator.addChartOrderBridge} put there — {@code order.getDisplay()}
	 * trimmed — so this is string IDENTITY and not a second, looser join. It recovers order → RECORD,
	 * which is a different question from the substance → order resolution the drug-safety instruction
	 * file reserves to {@code DrugSafetyValidator.chartOrderBridges}: no bridge is re-derived here and
	 * no silence test is re-asked.
	 *
	 * <p><b>The ways the answer is no, named rather than counted — the count went stale the moment
	 * issue #379's second round added one.</b> One order the drifted-uuid name leg matched in two
	 * records at once; one record two orders NAME; one order whose uuid TWO of the chart's records
	 * carry — each of them {@link DrugOrderRecords#citableNumberFor}, which is where every rule about a
	 * RECORD's claimant now sits; and, here, one DISPLAY two orders do not resolve ALIKE by, which is
	 * a rule about the clause ITEM rather than about a record. Alike is not "to different records": the two orders may
	 * resolve to different records ({@code .twoOrdersOfTheSameDisplayAreNamedOnce}), or one may resolve
	 * while the other resolves to NOTHING
	 * ({@code .aDisplayWhoseOtherOrderCanCiteNothingStatesNoNumberWhicheverComesFirst}), and the
	 * second half is invisible to the first's equality test — a null takes the {@code continue} before
	 * the display is put, so there is never a second value to compare. Each half needs its own case.
	 * In each case the module cannot say which record a model should read, and naming one would put a
	 * citation it cannot stand behind into a citable record stating a clinical call — so it names
	 * none, per ITEM: an unambiguous neighbour in the same clause keeps its number. An order the chart
	 * holds no record for is not one of them; it simply has no candidate.
	 *
	 * <p><b>And each half has to be read where striking the DISPLAY differs from striking the map
	 * ENTRY</b> — which is what {@code ambiguous} buys, and what nothing discriminated until review
	 * round 3 of PR #382: substituting {@code byDisplay.remove(display)} for either
	 * {@code ambiguous.add(display)} left the whole api suite green, a smaller edit than the deletion
	 * the cases were written against. The null branch needs the unresolvable order FIRST, where the
	 * removal is a no-op the surviving order's put then undoes — so its case asserts both orders of
	 * the active list, a sequence this module does not choose. The equality branch needs a THIRD order
	 * of the display ({@code .aDisplayStruckByOneSiblingIsNotRestoredByAThird}), where the removal is
	 * undone by a put that finds no value left to disagree with; at two orders the second put is the
	 * last one and the two strikes are indistinguishable.
	 *
	 * <p><b>The record-side rule is asked of CANDIDACY, not of the numbers orders resolved TO</b>
	 * (issue #379 round two). A resolved-number injectivity check here — which is what this method
	 * carried first — cannot see a record two orders both name where one of them resolved to nothing,
	 * so it handed that record to the survivor. Moving the question to
	 * {@link DrugOrderRecords#recordsSeveralOrdersName} made that check dead: with it in place no two
	 * orders can come back with one number, measured by deleting the check and running the suite.
	 *
	 * <p>A blank display is skipped so the map cannot hold a key nothing will look up —
	 * {@code chartOrderClause} keys on {@code SafetyWarning.ChartOrderBridge.getOrderDisplay()}, and
	 * {@code DrugSafetyValidator.displayNamesADrug} requires a non-blank display before an order can be
	 * bridged at all, so such an order has no item to number. It is NOT what prevents an NPE — the
	 * null-safe read below that is — and saying so keeps the clause from looking better defended than
	 * it is; it discriminates no test.
	 *
	 * <p>A null {@code context} states nothing, which is the same answer an empty order list gives and
	 * is the shape {@link #unrepresentedActiveOrders} already guards: {@link #injectRecords} runs to
	 * completion without one — the question-driven leg needs no orders — and dereferencing it here
	 * would be caught by {@code inject}'s degrade-to-the-unmodified-chart and silently drop the whole
	 * injection.
	 *
	 * @param records the index over the chart's records AS THEY STAND — which must be built after the
	 *        reconciliation has appended its own {@code active_drug_order} records, so an order that
	 *        had no record resolves to the one just injected for it (each carries that order's uuid).
	 *        Taken as a parameter rather than built here since issue #305, because the finding
	 *        provenance beside it reads the same index and two constructions would be two walks of one
	 *        mapping list — the two-resolutions-that-agree shape issue #151 forbids.
	 */
	private static Map<String, Integer> orderRecordNumbers(DrugOrderRecords records,
			PatientClinicalContext context) {
		if (context == null || records == null) {
			return Collections.emptyMap();
		}
		List<PatientClinicalContext.ActiveDrugOrder> orders = context.getActiveDrugOrders();
		// The records that are some order's OWN, by uuid. Resolved in a pass of its own before anything
		// is cited, because the name leg's candidates are judged against it — see citableNumberFor.
		// Never accumulated as the citing walk goes: an order asked BEFORE the one whose uuid record it
		// would be struck by is then judged against an incomplete set and cites that record, which
		// .aDisplayWhoseOtherOrderCanCiteNothingStatesNoNumberWhicheverComesFirst reddens on.
		//
		// EVERY record under an order's uuid and not one per order: recordsOfActiveOrders carries what
		// asking for one number per order missed.
		Set<Integer> claimedByUuid = records.recordsOfActiveOrders(orders);
		// One record cannot be two prescriptions, asked of every record an order could BE and not of the
		// ones orders came back with — see recordsSeveralOrdersName, which carries what the second
		// reading missed.
		Set<Integer> contested = records.recordsSeveralOrdersName(orders);
		OrderRecordNumbers byDisplay = new OrderRecordNumbers();
		Set<String> ambiguous = new HashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			String display = order.getDisplay() == null ? null : order.getDisplay().trim();
			if (DrugSafetyText.isBlank(display)) {
				continue;
			}
			Integer number = records.citableNumberFor(order, claimedByUuid, contested);
			if (number != null) {
				byDisplay.everyRecordOf.computeIfAbsent(display, d -> new TreeSet<Integer>()).add(number);
			}
			if (number == null) {
				// Two effects, and only the first is obvious: this order's item states no number, AND
				// the display is struck, so a SIBLING order spelling it that did resolve cannot number
				// an item that covers this one too. The equality branch below cannot reach that second
				// case — nothing is put here, so there is never a second value for it to compare.
				ambiguous.add(display);
				continue;
			}
			// The `already.equals` half discriminates nothing: dropping that conjunct alone leaves the
			// api suite green at this head AND at this branch's merge base, so it is pre-existing
			// rather than made dead by the uncollapsing. Why no two orders reach one number is this
			// method's own paragraph on recordsSeveralOrdersName, not restated here. Its NEGATION is
			// live; mutate the two halves apart.
			//
			// Two prescriptions that SPELL one display are one item in the clause, so where they are
			// different records that item can state neither number — the display is all the model has to
			// look the item up by. Not the same rule as the record-side refusal above: this one is about
			// the ITEM's key, which is why it survives that rule catching everything on the record side.
			Integer already = byDisplay.put(display, number);
			if (already != null && !already.equals(number)) {
				ambiguous.add(display);
			}
		}
		byDisplay.keySet().removeAll(ambiguous);
		return byDisplay;
	}

	/**
	 * What {@link #orderRecordNumbers} resolves: as a map, the ONE record each display is, for an item that names an order
	 * by its display and so can state one number; and {@link #everyRecordOf}, every record an order spelling that display
	 * resolved to, for a composed line, which is about every such order. Three prescriptions spelling "Nevirapine" are
	 * three records, so the map numbers none of them, and a line about nevirapine cites all three (ADR Decision 539) — each
	 * an order the line is about, which no model reads as one item. Every number in it passed
	 * {@code DrugOrderRecords.citableNumberFor}, so a record the module cannot say is that order is in neither.
	 */
	private static final class OrderRecordNumbers extends LinkedHashMap<String, Integer> {

		private static final long serialVersionUID = 1L;

		private final Map<String, Set<Integer>> everyRecordOf = new LinkedHashMap<String, Set<Integer>>();
	}

	/**
	 * {@code text} with each partner {@code finding} names counted ({@link #countedPartners}) where it follows
	 * {@link DrugSafetyValidator#ACTIVE_ORDER_INTERACTION_PHRASE} exactly as the finding joins them — the detail the module
	 * wrote, so where the names sit is known rather than searched for (ADR Decision 555). Text that does not spell them
	 * there is returned unchanged.
	 */
	static String withOrderCounts(String text, SafetyWarning finding) {
		if (text == null || SafetyWarningReadings.partnerOrderCounts(finding).isEmpty()) {
			return text;
		}
		int at = text.indexOf(DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE);
		String joined = DrugSafetyValidator.joinPartners(finding.namedPartners());
		int start = at + DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE.length();
		int end = start + joined.length();
		if (at < 0 || joined.isEmpty() || !text.startsWith(joined, start)
				|| end < text.length() && " .,;—".indexOf(text.charAt(end)) < 0) {
			return text;
		}
		return text.substring(0, start)
				+ DrugSafetyValidator.joinPartners(countedPartners(finding.namedPartners(), SafetyWarningReadings.partnerOrderCounts(finding)))
				+ text.substring(end);
	}

	/** Each of {@code partners}, with <em>" (2 orders)"</em> after one {@code counts} counts — the form ADR Decision 379
	 *  gives a drug several orders carry. */
	private static List<String> countedPartners(List<String> partners, Map<String, Integer> counts) {
		List<String> named = new ArrayList<String>(partners.size());
		for (String partner : partners) {
			Integer count = counts.get(partner);
			named.add(count == null ? partner : partner + " (" + count + " orders)");
		}
		return named;
	}

	/** Every record {@code display}'s orders resolved to where {@code numbers} carries them ({@link OrderRecordNumbers}),
	 *  else its one number, else none. */
	private static Collection<Integer> everyRecordOf(Map<String, Integer> numbers, String display) {
		if (numbers instanceof OrderRecordNumbers) {
			Set<Integer> every = ((OrderRecordNumbers) numbers).everyRecordOf.get(display);
			return every == null ? Collections.<Integer> emptySet() : every;
		}
		Integer number = numbers.get(display);
		return number == null ? Collections.<Integer> emptySet() : Collections.singleton(number);
	}

	/** Lowercased marker querystore renders a drug order's END date under. It emits
	 *  {@code ". Stopped: <date>"} for {@code getDateStopped()} <strong>only</strong> — measured by
	 *  running its {@code DrugOrderRecordSerializer} rather than reading it, and pinned by
	 *  {@code QuerystoreOrderTextMarkerTest.anAutoExpireDateAloneIsNotVisibleInTheRenderedText}.
	 *  This javadoc used to say "for both {@code getDateStopped()} and {@code getAutoExpireDate()}",
	 *  which is false and is the sentence that makes an order lapsed by its duration look, in the
	 *  text, exactly like one still being taken. That gap is why the reconciliation no longer relies
	 *  on this marker alone (issue #317). */
	private static final String QUERYSTORE_STOPPED_MARKER = ". stopped:";

	/** Lowercased marker for a DISCONTINUE order — the record of a drug ENDING. Keyed on the
	 *  {@code Action} VALUE, never on the {@code ". Action: "} label alone: querystore renders that
	 *  label on every drug-order record and {@code Order.action} defaults to {@code NEW}, so keying
	 *  on the label would treat every agreeing chart as drifted and fire the WARN on every query. */
	private static final String QUERYSTORE_DISCONTINUE_MARKER = ". action: discontinue";

	/**
	 * Whether {@code lowerRecordText} describes an order that has ENDED, so it must not substantiate
	 * a currently-active order of the same drug.
	 *
	 * <p><strong>This is no longer the only test</strong> (issue #317). Its one caller admits a record
	 * to the substantiation corpus only when this method AND {@link RecordMapping#getOrderActive()}
	 * both leave it live — the second being the module's own {@code OrderService} read, carried down
	 * from {@code QueryStoreChartBuilder.toSerializedRecords}. Conjunction, not precedence: neither
	 * can overrule the other, and each can only ever exclude more. So this method still decides on its
	 * own for every record the read cannot speak for — {@code SerializedRecord.getOrderActive()} is
	 * the one place those are enumerated, deliberately, so this javadoc cannot go stale as that list
	 * grows — and the read decides on its own for the order that lapsed by its
	 * {@code auto_expire_date}, which querystore renders no marker for.
	 *
	 * <p>Why prose was the only test until then, and why the second one is not the route this javadoc
	 * used to anticipate. querystore also carries the structural signal in its {@code QueryDocument}
	 * metadata ({@code putOrderBaseFields} puts {@code action}, {@code date_stopped} and
	 * {@code auto_expire_date} there), and that metadata was dropped upstream. But reading it would
	 * have meant re-deriving {@code Order.isActive()} — voided, activated, discontinued, expired —
	 * from three fields in a second implementation, and it would still rest on metadata surviving
	 * querystore's index round-trip, which is not exercised by this module's tests. Reading
	 * {@code OrderService} instead asks the same authority the drug-safety layer reads, so the chart
	 * and the chips answer off the same data rather than off the index and the database respectively.
	 * They do not share a call site — the safety layer screens with {@code getActiveOrders}, the chart
	 * with {@code Order.isActive()} — so this is agreement between two predicates, not agreement by
	 * construction, and it is pinned as such rather than assumed:
	 * {@code DrugOrderCurrencyMarkTest.theTwoPredicatesTheModuleAsksAgreeOnEveryOrderEitherCanEvaluate}
	 * drives both over one patient's whole drug-order list and asserts they classify each order
	 * alike, so a core change that splits them reddens a test instead of splitting the chart's prose
	 * from the chips built beside it. It excludes the one row where they differ by construction —
	 * {@code Order.isActive()} throws where the SQL answers — and asserts that exclusion.
	 *
	 * <p>Because it keys on rendered prose, the markers are pinned against the REAL querystore
	 * serializer's output in {@code QuerystoreOrderTextMarkerTest} — a wording change there fails
	 * loudly instead of silently reopening issue #118.
	 *
	 * <p><strong>What this method cannot see, and what now covers it.</strong> Running that serializer
	 * (rather than reading it) showed querystore does NOT render an auto-expire date into the text: an
	 * order that lapsed by {@code autoExpireDate} passing carries no end marker at all, so on this
	 * test alone it went on substantiating the live order that replaced it. It no longer does — the
	 * caller AND-s this with {@link RecordMapping#getOrderActive()}, and that answer excludes it
	 * (issue #317); {@code AuthoritativeEndedOrderSubstantiationTest} pins the exclusion. What is
	 * still true, and is why this method's own contract matters, is that the TEXT carries no end
	 * marker for such an order — {@code QuerystoreOrderTextMarkerTest} pins that, so it fails loudly
	 * if querystore ever starts rendering one, at which point this method covers auto-expiry on its
	 * own and that test's expectation flips.
	 */
	static boolean describesEndedOrder(String lowerRecordText) {
		return lowerRecordText != null
				&& (lowerRecordText.contains(QUERYSTORE_STOPPED_MARKER)
						|| lowerRecordText.contains(QUERYSTORE_DISCONTINUE_MARKER));
	}

	/**
	 * One unrepresented active order as a chart line. Shaped like querystore's own drug-order text
	 * ({@code "Drug order: <drug>. Dose: …"}) so the model reads it as the chart record it stands in
	 * for, and stated as plain fact: a hedge inside the record ("no matching record was retrieved")
	 * is the shape that made the model put an abstention clause in front of its own evidence in
	 * #110. The provenance is carried by the record's resource type and the WARN above, where an
	 * operator looks for it, rather than by prose in front of a clinician.
	 *
	 * <p><strong>Since #317 the resemblance is no longer exact, and since #315 that matters.</strong>
	 * A real {@code drug_order} record carries {@code PatientChartSerializer}'s order-status field
	 * WHERE THE MODULE COULD ESTABLISH IT — the field is absent on every null case that accessor
	 * enumerates, including a failed order read, which drops it from every record on the chart. So
	 * the two line shapes are not reliably distinguished by the field; this line carries none for an
	 * order that has started, because it stands in for an order the chart has no record of (for one
	 * that has not, see the #553 paragraph below). The
	 * #118 reconciliation means it routinely sits BESIDE an ended record naming the same drug — that
	 * is what {@code AuthoritativeEndedOrderSubstantiationTest} arranges — and #315's prompt rule
	 * fires on the ended record's field, and this line has no field for it to fire on. That is not
	 * the only difference between the two lines — the record-type prefix differs too — but it is
	 * the one the rule reads. Measured on exactly that chart, both question shapes, the #315 prompt
	 * and the base alike: the answer cites THIS line and calls the drug current, and neither arm
	 * attaches "no longer in force" to it (n=2 per cell, one arrangement, one local model — enough to
	 * refute the failure mode, not enough to call it impossible). Recorded because the next person to
	 * change either the field or this line's shape needs to know they are load-bearing together; ADR
	 * Decision 47 carries it as a residue rather than a guarantee.
	 *
	 * <p><strong>Since issue #553 an order that has not started renders otherwise</strong>:
	 * {@code "Scheduled drug order: <display>. Order status: scheduled to start <date>."}, the status a
	 * real record of it carries ({@code PatientChartSerializer.scheduledOrderStatus}), so the stand-in does
	 * not call a drug due to start next month an active one. The display is still the only drug name the
	 * line carries, so {@code RecordMapping.orderDrugNamed} is decided as before.
	 */
	static String renderActiveOrder(PatientClinicalContext.ActiveDrugOrder order) {
		// An order that has not started is not an active drug order in any sense a clinician reads (issue
		// #553): it says what it is, and states the status its own chart record would carry.
		if (!order.hasStarted()) {
			return "Scheduled drug order: " + order.getDisplay()
					+ PatientChartSerializer.scheduledOrderStatus(order.getScheduledStart()) + ".";
		}
		return "Active drug order: " + order.getDisplay() + ".";
	}

	/**
	 * Deduplicated union of question-driven and patient-driven matches, query matches first — <b>one
	 * entry per SUBSTANCE</b>, not one per reference row (issue #163, see {@code collect}).
	 *
	 * <p>The rendered row is carried together with the substance's whole row GROUP rather than the group
	 * being re-derived at the render site, because the group is gone by then: a renderer handed only the
	 * surviving row could not tell a substance filed as one row from a substance filed as four whose
	 * siblings the chart never named. Two things are read off it there and neither changes which row is
	 * rendered — {@link #rowAttribution} says which row that is, and {@link #otherRowDosing} says what the
	 * others publish. See {@link SubstanceRendering}.
	 *
	 * <p>Order-driven injection is <em>relevance-scoped</em>: an active-order reference is injected only
	 * when the question is about a specific drug clinically related to that order (sharing an ATC
	 * chemical subgroup or a curated cross-reactivity group — a real duplicate-therapy /
	 * cross-reactivity concern). An active medication unrelated to the asked-about drug — or a
	 * question that names no drug at all — is not injected: it would be noise that helps the
	 * clinician in no way. The safety validator reads active orders directly, so the chips never
	 * depend on this injection; the answer's medication awareness comes from the chart's own
	 * drug-order records, and from {@link #unrepresentedActiveOrders} for any the chart is missing.
	 *
	 * <p><b>Which orders are candidates is the caller's answer, not this method's (issue #151).</b> The
	 * order leg resolved its own candidates through {@code DrugReferenceService.findByActiveOrders} —
	 * the ATC-only primitive — while {@code DrugSafetyValidator.validate} has screened
	 * {@code findForActiveOrders} (ATC ∪ name ∪ bridged concept) since issue #148 extracted that union
	 * into a method of its own (its name leg carries issue #147's recorded-name matcher). The split
	 * is not merely an inconsistency; it made this leg ask its two questions off two different keys:
	 * an order's RELEVANCE came from the reference ENTRY's own ATC codes ({@link #relatedToAny} reads
	 * {@code order.atcSubgroups()}), while its MEMBERSHIP came from the ORDER's concept mappings. Only
	 * the second is sparse — a dictionary maps a minority of drug concepts to ATC, while the knowledge
	 * base publishes ATC for most of its entries — so an order the relevance rule would have admitted
	 * at once could not be a candidate to be asked about. See
	 * {@code OrderDrivenInjectionResolutionTest}, which pins the shape rather than a coverage figure
	 * (the figure is a property of a deployment's dictionary and rots; the shape does not). Taking the
	 * list the caller already resolved fixes the key and removes the second resolution in one move: the
	 * injector cannot now disagree with the chips about which orders the patient has, because it no
	 * longer has an opinion of its own.
	 *
	 * <p>The gate is deliberately NOT widened with it, so this is a change of candidates and not of
	 * policy. What reaches the prompt is still only what the question's own drug is in a family with —
	 * see that test's unrelated-order and no-drug-question cases, which are what distinguish this from
	 * "inject every active order".
	 *
	 * <p><b>Two consequences of a wider candidate set that are not "one more record".</b> Neither is new
	 * in kind — both were already reachable through an ATC-mapped order — but both are now the common
	 * case rather than the rare one, so they are stated here rather than discovered.
	 * <ul>
	 *   <li>{@link #collect} folds over a SUPERSET, so a substance the question leg represented by a
	 *       route-qualified row can now be represented by the route-unspecified one — a different
	 *       {@code resourceId} on the wire and a different row's rules rendered. The direction is
	 *       monotone and is the one issue #163 asks for ({@link DrugReference#canonicalRow} never moves
	 *       AWAY from {@code DrugReference.namesNoRoute()}).
	 *       <p>Since issue #250 that fold has a second rung, so "monotone" no longer means it moves only
	 *       toward {@code namesNoRoute()}: it may also move LATERALLY, between two rows that agree on it,
	 *       toward the row the data files the substance under. All three moves the rung makes over the
	 *       shipped KB are of that kind. The consequence stated above is unchanged and now covers the
	 *       lateral case too — a different {@code resourceId} and a different row's rules rendered,
	 *       without any change in route-qualification.</p>
	 *       <p><b>Read "{@code namesNoRoute()}" here as the predicate and never as the raw string.</b>
	 *       Issue #250's second half corrected that predicate to say that a trailing parenthetical which
	 *       IS the name the data files the row's family under qualifies nothing, so an elected row may
	 *       now CARRY a trailing parenthetical while answering true. TWO shipped families elect such a
	 *       row — the influenza A/Vietnam antigen and the tick-borne encephalitis vaccine — and only the
	 *       first ALSO holds a plain sibling, which is the narrower class
	 *       {@code DrugReference.namesNoRoute()}'s javadoc and
	 *       {@code SubstanceNameRowTest.everyFamilyElectingAQualifiedRowOverAPlainSiblingIsNamedRatherThanCounted}
	 *       are about; do not read a figure for one as a figure for the other. This record's rendered row
	 *       moves for the A/Vietnam family, from a name carrying no parenthetical to one that does. The
	 *       invariant this bullet rests on is unchanged under the predicate; what it is NOT is a claim
	 *       about the shape of the string. The version of that invariant stated on raw syntax lives in
	 *       {@code SubstanceNameRowTest.aFamilyWithAnUnqualifiedRowElectsOneAndNoOtherRowSpeaksForIt}.</p>
	 *       <p>This used to add "and it makes this record agree with the chip layer's subject rather
	 *       than diverge from it". That was true when written and is <b>not</b> true now, which is
	 *       issues #237/#259: since issue #194 anchored a chip's subject on the CHART and issue #206
	 *       gave every arm one answer, the chip layer's subject is {@code interactionSubject}'s and
	 *       moving toward {@code namesNoRoute()} moves this record AWAY from it wherever the patient's
	 *       own record names a qualified row. What reconciles them is {@link #rowAttribution}, which
	 *       says which row this record is — deliberately rather than changing which row it renders,
	 *       for the coverage reason recorded there.</p></li>
	 *   <li>An order that IS the question's drug shares every subgroup with itself, so the order leg
	 *       collects it. Under the default configuration that is invisible — the question leg collected
	 *       it first — but with {@code injectFromQuery=false} the order leg is now what supplies it on a
	 *       dictionary that maps no ATC codes. That is the behaviour {@code docs/drug-kb-demo.md}'s
	 *       path-7 recipe documents as the feature, previously reachable only where the concept happened
	 *       to be mapped; no self-identity skip is added here for that reason.</li>
	 * </ul>
	 *
	 * @param orderEntries the reference entries the patient's active orders resolve to, already resolved
	 *        by {@link #injectRecords}. Never null — {@code findForActiveOrders} answers an empty list
	 *        for a null context, which is what makes this the same guard the removed {@code context !=
	 *        null} was. No null check is added for it deliberately: a null here would be swallowed by
	 *        {@code inject}'s catch and drop the WHOLE injection, question-driven records and safety
	 *        findings included, behind one WARN, so the coupling is pinned by a test that goes red
	 *        instead ({@code OrderDrivenInjectionResolutionTest
	 *        .aNullClinicalContextStillInjectsTheQuestionsOwnDrug})
	 * @param question the clinician's query, which drives the question leg and scopes the order leg
	 * @param questionDrugs the reference entries {@code question} puts in play, resolved ONCE by
	 *        {@link #injectRecords} and handed down rather than derived again here — issue #151's
	 *        rule, taken for this leg since issue #354 because the caller now needs the same answer
	 *        to decide whether the question named a drug CLASS instead. Through
	 *        {@link DrugReferenceService#findImpliedByQuery} and not the bare {@code findByQuery}
	 *        (issue #209), and through the same accessor {@code DrugSafetyValidator}'s drugs-in-play
	 *        set uses, so a record can never be injected for a substance no chip arm is checking:
	 *        prose carrying one alias of two substances injected a citable record for each, so a
	 *        question about hydrocortisone injected {@code Hydrocortisone butyrate} as well, an ester
	 *        nobody named. It is needed whatever {@code fromQuery} says, because it also scopes the
	 *        order leg
	 * @param fromQuery whether the question-driven leg is enabled
	 *        ({@code GP_DRUG_REFERENCE_INJECT_FROM_QUERY}), read ONCE per injection by the caller for
	 *        the reason the contraindication reading is: a flag that flipped mid-injection would
	 *        leave one record carrying a different reading from the next
	 * @param context the patient's clinical context AFTER
	 *        {@link DrugReferenceService#withReferenceNames}, whose active-order NAMES anchor which row
	 *        this response names each substance by. May be null — "nothing known about the patient",
	 *        which ranks no row above another and so leaves {@link DrugReference#canonicalRow} deciding
	 *        exactly as it did before issues #237/#259; it is the same latitude
	 *        {@code orderEntries} has, and {@code ReferenceRecordRowAttributionChartTest
	 *        .aNullContextStatesNoAttributionAtAll} pins it
	 * @return the row each record RENDERS ({@link DrugReference#canonicalRow} over the rows this method
	 *         decided to inject), mapped to what the renderer needs to know about the substance's other
	 *         rows — see {@link SubstanceRendering}, which carries the rows this pass resolved and which
	 *         of them this response names the substance by. In insertion order — query matches first —
	 *         because every citation index in the injected chart depends on it.
	 */
	Map<DrugReference, SubstanceRendering> matchingEntries(List<DrugReference> orderEntries, String question,
			PatientClinicalContext context, List<DrugReference> questionDrugs, boolean fromQuery) {
		// One record per SUBSTANCE, not per reference row (issue #163). A per-call local, never a field —
		// issue #172's rule, for the reasons DrugReferenceService's class javadoc gives, NOT the
		// getAll() hot-reload this used to cite, which does not exist. The one that applies here is the
		// first: this bean is a Spring singleton, so a field memo would be one unsynchronized map shared
		// by every concurrent request.
		//
		// The substance's ROWS are kept rather than folded as they arrive (issues #237/#259): the row
		// this record RENDERS is still canonicalRow's, but which row this RESPONSE names the substance by
		// is DrugSafetyValidator.interactionSubject's answer over the whole group, and a pairwise fold
		// cannot produce it — that ranking takes a maximum over the group, so folding it two rows at a
		// time is a local variant of a decision drugsafety's CLAUDE.md says has exactly one definition.
		Map<Object, List<DrugReference>> bySubstance = new LinkedHashMap<Object, List<DrugReference>>();

		if (fromQuery) {
			for (DrugReference ref : questionDrugs) {
				collect(bySubstance, ref);
			}
		}

		boolean fromOrders = ChartSearchAiUtils.getBooleanGlobalProperty(
				ChartSearchAiConstants.GP_DRUG_REFERENCE_INJECT_FROM_ORDERS,
				ChartSearchAiConstants.DEFAULT_DRUG_REFERENCE_INJECT_FROM_ORDERS);
		if (fromOrders && !orderEntries.isEmpty()) {
			List<CrossReactivityGroup> groups = drugReferenceService.getCrossReactivityGroups();
			for (DrugReference ref : orderEntries) {
				// Only when the question names a drug this active order is clinically related to. A
				// question naming no drug has no relevance anchor, so nothing is injected here
				// (relatedToAny returns false for an empty questionDrugs).
				if (relatedToAny(ref, questionDrugs, groups)) {
					collect(bySubstance, ref);
				}
			}
		}

		// The row each record renders, mapped to the row this response NAMES its substance by. A
		// LinkedHashMap so the record order is the collection order the two legs produced, which is what
		// every citation index in this chart depends on. Keyed on the rendered row — DrugReference
		// defines no equals, so this is identity, and one substance contributes exactly one rendered row.
		// WHICH ROWS the subject is chosen among is a different question from which rows are injected,
		// and it must be the wider one. The two gates above decide what reaches the prompt; a substance
		// is called what this RESPONSE calls it whatever those gates say. Building the subject group from
		// the collected rows instead was a real defect: with injectFromOrders=false — or with an order
		// the relevance rule discards — the group loses the very row the chart names, so
		// interactionSubject takes its rows.size() == 1 short cut, answers the rendered row, and the
		// record falls silent in exactly the case issues #237/#259 are about. That is the "narrowed row
		// group" hazard DrugSafetyValidator.interactionSubject's own javadoc names, and it would have
		// made the clause configuration-dependent — the thing rowAttribution's javadoc argues must not
		// happen. So the group is questionDrugs plus every order-resolved row, ungated: the same INPUTS
		// DrugSafetyValidator.resolvedSubstanceRows folds for the chips in this same pre-answer pass.
		//
		// The inputs, not the grouping — the two key differently and saying otherwise would mislead the
		// next reader who widens this. `collect` falls back to getId() where a source publishes no
		// substance name, while `groupFor` falls back to substanceGroupKey()'s row identity, so two rows
		// sharing an id are ONE group here and TWO there. Nothing downstream can act on the difference:
		// rowAttribution refuses to speak at all when substanceKey() is null, which is exactly that case.
		//
		// Built only when something is being injected: its sole consumer is the loop below, so with no
		// matched substance it would walk every active order into a map nobody reads.
		Map<DrugReference, SubstanceRendering> subjects =
				new LinkedHashMap<DrugReference, SubstanceRendering>();
		if (bySubstance.isEmpty()) {
			return subjects;
		}
		Map<Object, List<DrugReference>> subjectRows = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference ref : questionDrugs) {
			collect(subjectRows, ref);
		}
		for (DrugReference ref : orderEntries) {
			collect(subjectRows, ref);
		}

		for (Map.Entry<Object, List<DrugReference>> substance : bySubstance.entrySet()) {
			List<DrugReference> injected = substance.getValue();
			// The substance's rows as the whole pass resolved them, falling back to the injected ones for
			// a substance no leg above put in the wider map — which cannot happen today, since every row
			// reaching bySubstance came from one of the two lists, and is written as a fallback rather
			// than an assertion because a future third leg would otherwise silently get a null group.
			List<DrugReference> group = subjectRows.get(substance.getKey());
			List<DrugReference> rows = group == null ? injected : group;
			DrugReference rendered = DrugReference.canonicalRow(injected);
			subjects.put(rendered,
					new SubstanceRendering(rows, chartAnchoredSubject(rendered, rows, context)));
		}
		return subjects;
	}

	/**
	 * What one injected record needs to know about the substance it stands for that its own row cannot
	 * tell it — the rows the pass resolved, and which of them this response names the substance by.
	 *
	 * <p>Both are facts about the row GROUP, and the group is gone by the time {@code render} holds one
	 * row of it: a renderer handed only the surviving row cannot tell a substance filed as one row from
	 * one filed as four whose siblings the chart never named. They are computed together, once, by
	 * {@link #matchingEntries} — so the two things this record says about its siblings (which row it is,
	 * and what the others publish) are answers over ONE row set and cannot disagree about what that set
	 * is.
	 */
	static final class SubstanceRendering {

		/** Every row of the substance THIS PASS resolved — {@code findImpliedByQuery}'s rows and the
		 *  patient's own order-resolved ones, ungated by the injection toggles for the reason
		 *  {@link #matchingEntries} gives. Never empty: the rendered row is always one of them. */
		final List<DrugReference> rows;

		/** The row this response names the substance by when the patient's own record is what chose it,
		 *  else null — {@link #chartAnchoredSubject}'s answer, read only by {@link #rowAttribution}. */
		final DrugReference subject;

		SubstanceRendering(List<DrugReference> rows, DrugReference subject) {
			this.rows = rows;
			this.subject = subject;
		}
	}

	/**
	 * @return the row {@code rows}' substance is named by in this response when the patient's own record
	 *         is what chose it, else {@code null} — "the chart names no row of this substance in
	 *         particular", which is the common case and the one {@link #rowAttribution} must stay silent
	 *         on.
	 *
	 *         <p><b>Why the chart is asked directly (issue #250).</b>
	 *         {@link DrugSafetyValidator#interactionSubject} composes two rankings — the chart's claim
	 *         first, then {@link DrugReference#canonicalRow} among the rows tied on it — and both steps
	 *         answer, always, so its answer alone cannot say WHICH step decided. This used to infer that
	 *         by comparing its row against the fold's: where they agreed, no recorded name had
	 *         out-claimed any other row. That was a PROXY, and it held only while the fold could not
	 *         reach the row the chart names. Issue #250's second rung made the fold reach exactly that
	 *         row for three shipped substances, and the proxy then read agreement as "the chart chose
	 *         nothing" — suppressing this clause on the arrangement that needs it most, where the record
	 *         renders one row and every chip beside it names another. So the question is now put to the
	 *         chart itself ({@link DrugSafetyValidator#recordNamesMoreStrongly}, asked of the row this
	 *         record RENDERS): does the patient's own record claim the subject more strongly than the row
	 *         published here? That is what this clause's sentence asserts, and unlike the proxy it cannot
	 *         drift as the fold's rungs change. Still a READ of the existing accessors and not a third
	 *         ranking — the composition that decides a subject stays in one place.
	 *
	 *         <p>It matters because {@code rowAttribution}'s sentence says "the row this patient's record
	 *         names". Widening the group to every row the pass resolved (see the caller) makes the fold
	 *         able to move the subject off the rendered row on its own — a question naming one
	 *         route-qualified row while the patient is on an order whose display name ties every row, for
	 *         instance — and calling that "the row this patient's record names" is a claim about a chart
	 *         that said no such thing.
	 *
	 *         <p><b>KNOWN RESIDUE, stated rather than discovered.</b> Answering null here is silence, not
	 *         agreement, and one divergence survives it: a question resolving only a qualified row renders
	 *         that row's record, while the chip layer — whose group is the wider union — names the
	 *         substance by the row the fold elects. The chart chose neither, so this stays quiet and the
	 *         two surfaces still differ with nothing saying so. That is issue #237's shape surviving in
	 *         the one case this method deliberately does not speak to, and
	 *         {@code ReferenceRecordRowAttributionChartTest.aSubjectTheFoldMovedRatherThanTheChartIsAttributed
	 *         ToNobody} pins the silence rather than blessing the divergence.
	 *
	 *         <p>Its MECHANISM changed with issue #250 even though the residue did not, so do not read the
	 *         older account of it: this used to compare the fold over the SUBJECT group against the row
	 *         rendered from the narrower INJECTED set, and the divergence was partly an artefact of the
	 *         comparison straddling two row sets. It no longer straddles them — the rendered row is passed
	 *         in — so what is left is the honest core of it: where no recorded name claims either row, no
	 *         sentence can truthfully say the chart preferred one, whatever the fold decided.
	 *
	 *         <p>Closing it needs a SECOND sentence rather than a wider guard: the existing one would be
	 *         false there, because no recorded name chose the row, so the choice is between a differently
	 *         worded clause for the fold-moved case and leaving it. That is a wording decision with no
	 *         measurement behind it yet, and this module does not invent clinician-facing vocabulary on a
	 *         guess — see {@code DrugSafetyValidator.ceilingAttribution}, whose wording was settled by
	 *         issue #244 against measured alternatives.
	 */
	private static DrugReference chartAnchoredSubject(DrugReference rendered, List<DrugReference> rows,
			PatientClinicalContext context) {
		DrugReference subject = DrugSafetyValidator.interactionSubject(rows, context);
		return DrugSafetyValidator.recordNamesMoreStrongly(subject, rendered, context) ? subject : null;
	}

	/**
	 * Record {@code ref} among the rows of its substance, from which the caller picks the one this
	 * record renders ({@link DrugReference#canonicalRow}) and the one this response names the substance
	 * by ({@link DrugSafetyValidator#interactionSubject}), and which it then carries whole so the record
	 * can state what the others publish ({@link #otherRowDosing}).
	 *
	 * <p>The rows are KEPT rather than folded as they arrive (issues #237/#259). The first two choices
	 * were a pairwise fold here until the second was needed, and only the first can be made that way:
	 * {@code canonicalRow} is associative over pairs, while the subject ranking takes a MAXIMUM over the
	 * group's claims and then folds among the rows tied on it, which two rows at a time cannot compute.
	 * Approximating it pairwise would be a local variant of a decision drugsafety's CLAUDE.md gives exactly one
	 * definition, and it is the variant that answers differently on precisely the families this is for.
	 *
	 * <p><b>Why the key is the substance (issue #163).</b> This map was keyed on {@code ref.getId()}, and
	 * route/formulation variants of one substance deliberately carry DISTINCT ids — the {@code ddinter}
	 * parser falls back to the DDInter id when the RxCUI is shared, precisely so citations stay
	 * unambiguous — so one question word injected one near-duplicate record per variant, each rendering
	 * up to {@link #MAX_INTERACTION_RENDER_CHARS} of interaction prose. That is prompt budget spent
	 * several times over on one drug (issues #95, #99), and several differently-worded copies of one fact
	 * handed to a model that miscopies them (#142). Invisible from the REST response, which returns only
	 * CITED references, which is why it survived several live verification passes.
	 *
	 * <p><b>The id remains the fallback</b>, rather than {@link DrugReference#substanceGroupKey()}'s
	 * object identity, because THIS map's job includes what the id was originally chosen for: the
	 * surviving entry's id becomes the injected {@link RecordMapping}'s resourceId, so two records
	 * sharing an id would make a citation ambiguous. A source publishing no substance name (the curated
	 * {@code json} file, the {@code atc} adapter) therefore keeps exactly the de-duplication it had.
	 *
	 * <p><b>What the collapse gives up</b>, measured rather than assumed. The surviving row's rules are
	 * the ones the record renders, and a sibling can carry a partner the survivor does not: over the
	 * shipped KB, 80 of the 121 multi-row substances have at least one such partner, 2627 in total, a few
	 * of them lopsided ({@code Olopatadine} 112 partners against its family's 397) — measured 2026-08-06,
	 * re-measure before relying on the figures.
	 *
	 * <p><b>What that costs, per leg, because the two legs differ.</b> For the QUESTION-driven leg it
	 * costs breadth only: the substance is then also a drug in play, so a partner the patient is on whose
	 * rule clears the severity floor raises a chip whatever row carries it (the chips read every row off
	 * {@code getAll()}, and since issue #162 they read the substance's rows as one subject), and since
	 * issue #110 that chip is injected as its own citable safety-finding record carrying the rule's
	 * mechanism note verbatim. What the sibling rows lose there is the dataset tail — which
	 * {@code render} already reduces to one compact representative, in its own section under
	 * {@link #DATASET_TAIL_LEAD} (issue #564), whenever a relevant partner is promoted.
	 *
	 * <p>For the ORDER-driven leg no chip stands behind it, and that is worth stating rather than being
	 * covered by the sentence above. That leg needs {@link #relatedToAny}, hence a question that named a
	 * drug, and the substance it injects is an ACTIVE ORDER rather than a drug in play — so
	 * {@link DrugSafetyValidator}'s drug-in-play arm does not see it, and the one arm that does cover
	 * (active order, active order) pairs is gated on the question naming NO drug, which excludes this
	 * leg by construction. A rule between two of the patient's own medications that sits only on a
	 * sibling row is therefore prose this record no longer carries and no chip replaces. Narrower than
	 * it sounds — it needs the question's drug to be ATC-related to one order and that order's substance
	 * to be multi-row — but it is a real reduction in what the prompt carries, not a re-presentation of
	 * it. Less narrow since issue #151 than when that was written: the leg's candidate set is now every
	 * order the reference data RESOLVES — by ATC code or by display name — rather than the ATC-mapped
	 * subset of them, so a deployment whose dictionary maps few drug concepts reaches this residue where
	 * it previously could not reach the leg at all.
	 *
	 * <p>Issue #174's {@code orderedInteractionNotes} sweep did NOT close that residue and was never
	 * going to: it collapses several rules of ONE entry that name one PARTNER, which is the other
	 * axis. Widening this map to read every row of a substance is the change that would close it, and
	 * it is a different one — the surviving entry's id is this record's citation id, so a record
	 * assembled from several rows would have to choose one and then cite prose the chosen row does not
	 * carry.
	 */
	private static void collect(Map<Object, List<DrugReference>> bySubstance, DrugReference ref) {
		Object substance = ref.substanceKey();
		Object key = substance != null ? substance : ref.getId();
		List<DrugReference> rows = bySubstance.get(key);
		if (rows == null) {
			bySubstance.put(key, rows = new ArrayList<DrugReference>());
		}
		// Both legs can reach one row (a question naming a drug the patient is also on), and a row
		// listed twice would make it its own sibling — a substance whose rows all fold to one name, which
		// is exactly the shape rowAttribution must stay silent on. Identity, not equals: DrugReference
		// defines none, and these are the same objects from the same parsed dataset either way.
		if (!containsSame(rows, ref)) {
			rows.add(ref);
		}
	}

	/** @return whether {@code rows} already holds THIS object. {@link DrugReference} defines no
	 *          {@code equals}, so {@code contains} would answer this anyway — written out because the
	 *          answer being identity is the point rather than an accident of the class, and a later
	 *          {@code equals} on {@link DrugReference} must not silently merge two rows here. */
	private static boolean containsSame(List<DrugReference> rows, DrugReference ref) {
		for (DrugReference row : rows) {
			if (row == ref) {
				return true;
			}
		}
		return false;
	}

	/** @return true when {@code order} shares an ATC level-4 subgroup — or, failing that, a curated
	 *          cross-reactivity group — with any of {@code questionDrugs}: a genuine class/family
	 *          relationship (duplicate therapy / cross-reactivity) that makes the active-order
	 *          reference relevant to the question.
	 *
	 *          <p>Every code here is the ENTRY's own, never the order's: {@code order} is the reference
	 *          row the patient's order resolved to, and {@code atcSubgroups()} reads what the knowledge
	 *          base publishes for it. That is why widening the candidate set to name-resolved orders
	 *          (issue #151) needed nothing here — an entry reached by name carries the same codes as one
	 *          reached by code, since they are the same rows — and it is why an entry the KB gives no
	 *          ATC code and no curated group is unrelated to everything and injects nothing. That last
	 *          case is now the reachable one rather than a formality: an ATC-keyed candidate set could
	 *          only ever contain entries with codes, while a name-keyed one routinely resolves entries
	 *          the KB classifies nowhere (in the full 19 MB DDInter KB, {@code Tiotropium} and
	 *          {@code Ipratropium} both publish no ATC code at all — measured 2026-08-13 through
	 *          {@link DrugReference#normalizedAtcCodes}). Such an order is silent here, exactly as an
	 *          unrelated one is, and the curated {@link CrossReactivityGroup} file cannot rescue it
	 *          either — {@link CrossReactivityGroup#groupsOf} answers nothing for an entry with no
	 *          codes, since a group is defined by ATC prefixes. Only the entry's own data can. */
	private static boolean relatedToAny(DrugReference order, List<DrugReference> questionDrugs,
			List<CrossReactivityGroup> groups) {
		Set<String> orderSubgroups = order.atcSubgroups();
		List<CrossReactivityGroup> orderGroups = CrossReactivityGroup.groupsOf(order, groups);
		if (orderSubgroups.isEmpty() && orderGroups.isEmpty()) {
			return false;
		}
		for (DrugReference q : questionDrugs) {
			if (!Collections.disjoint(orderSubgroups, q.atcSubgroups())
					|| CrossReactivityGroup.sharedGroup(orderGroups, q) != null) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The prefix every injected safety-finding chart line carries — the token
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT}'s record-type rule keys on ("Records beginning with
	 * "Safety finding" ARE about this patient"). Shared with that prompt's format demonstration for
	 * the same reason {@code LlmProvider.FOCUS_HINT_LABEL} is shared: if the demonstration and the
	 * real line drift, the few-shot teaches a record shape the model never sees at inference time,
	 * and the verdict lead demonstrated on it (#112) stops transferring to the real finding. Pinning
	 * both sides to independent literals would let that drift ship green.
	 */
	public static final String FINDING_PREFIX = "Safety finding — ";

	/**
	 * The prefix the injected knowledge-base entry and the drug-class note carry — the token
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT}'s other record-type rule keys on ({@code Records
	 * beginning with "Drug reference" are clinical reference data, not this patient's data}).
	 *
	 * <p>A constant since issue #354, and for the reason {@link #FINDING_PREFIX} is one: the lead is
	 * now spelled at more than one site — the entry renderer and the drug-class note — and those two
	 * records must read under the same prompt sentence or one of them arrives framed as the patient's
	 * own data. javac inlines the constant, so no behavioural assertion can tell a copy from a
	 * reference; {@code DrugClassQuestionNoteChartTest.theNoteReadsUnderThePromptsReferenceMaterialRule}
	 * asserts the note begins with it, and the prompt's own sentence names the same token.
	 *
	 * <p>It is the LEAD and not the TYPE: a record wearing it may carry any reference-group resource
	 * type, and since #354 two do. Not every reference-material record wears it — a
	 * {@code safety_finding} is reference material and carries {@link #FINDING_PREFIX} instead,
	 * because the prompt says the opposite thing about the two.
	 */
	public static final String REFERENCE_PREFIX = "Drug reference — ";

	/**
	 * What an injected finding licenses, stated in the record itself (issue #283) — the clause for a
	 * finding that is a reason to withhold the drug, which is every contraindication and every
	 * interaction {@link DrugSafetyValidator#licensesWithholding} answers for. Public, and shared with
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT}'s graded safety rule and its format demonstration,
	 * for the reason {@link #FINDING_PREFIX} is: the rule tells the model to follow the call the
	 * finding STATES, so a reworded clause here with a copy of the old wording in the prompt would
	 * leave the model matching on a sentence no record carries any more — and every test green.
	 */
	public static final String STRENGTH_WITHHOLD = " This finding is a reason to withhold it.";

	/**
	 * The counterpart clause for a finding that is not (issue #283): the strength a Minor or
	 * Unknown-rated interaction actually licenses, and the only finding that ever carries it. Shared
	 * with the prompt for the reason {@link #STRENGTH_WITHHOLD} is.
	 */
	public static final String STRENGTH_CAUTION =
			" This finding is a caution to note, not a reason to withhold it.";

	/**
	 * The REFERENT the two current-medication clauses state beside their strength (issue #348, ADR
	 * Decision 72), spelled once so that {@link #COMPOSED_CURRENT_MEDICATION_REFERENT} states the very
	 * words the record's clause does.
	 */
	private static final String CURRENT_MEDICATION = "a medication this patient is already taking";

	/**
	 * {@link #STRENGTH_WITHHOLD}'s counterpart for a finding about a medication the patient is ALREADY
	 * TAKING (issue #348) — the same strength, stated as the act it actually licenses.
	 *
	 * <p><b>What went wrong.</b> Asked a question that names no drug and proposes nothing, a Major
	 * interaction between two of the patient's own prescriptions was answered <em>"No — Salicylic acid
	 * should not be given: it interacts with active order Methotrexate, a Major problem [61]."</em>
	 * Nobody asked whether to give salicylic acid; she is on it. "Withhold" names an act that
	 * presupposes a proposal, and {@code LlmProvider.DEFAULT_SYSTEM_PROMPT} turns that literal into
	 * "open with \"No\" and what to avoid", so the model manufactured the missing proposal. The
	 * ticket's own title blames the pronoun, and that reading does not survive the reproduction: the
	 * model resolved "it" to the record's own subject, correctly. What has no referent is the ACT.
	 *
	 * <p><b>A clause and not words beside one, because the additive shape is measured inert.</b> ADR
	 * Decision 44 added a clause to this very record type and measured six runs byte-identical, and
	 * its own reasoning says why — "The clause introduces no new call for {@code
	 * DEFAULT_SYSTEM_PROMPT} to teach". What moved a call, 3 of 3 with the chip byte-identical, was
	 * changing the clause the prompt DOES key on (ADR Decision 37). So this REPLACES the strength
	 * clause for these findings, and {@code LlmProvider} teaches it in these exact words.
	 *
	 * <p><b>It must not reproduce the phrase {@link #STRENGTH_WITHHOLD} names its class with.</b> A
	 * counterpart carrying "a reason to withhold it" anywhere in it — even negated, which is the shape
	 * {@link #STRENGTH_CAUTION} already has — is matched by the refusal branch's antecedent read
	 * shallowly, which is the hazard ADR Decision 37 records for that pair. So the act is named
	 * positively and the word does not appear. Pinned as a literal in
	 * {@code CurrentMedicationFindingStrengthTest.theTwoClausesAreTheWordsAModelReads}, together with
	 * the absence of that phrase.
	 *
	 * <p>Public, and shared with the prompt verbatim, for the reason {@link #STRENGTH_WITHHOLD} is.
	 * The frame ("This finding is …", full stop) is what
	 * {@code SafetyVerdictSeverityGradationTest.clauseCore} reads to quote a class back at the
	 * paragraph, so it is load-bearing rather than stylistic.
	 */
	public static final String STRENGTH_CHANGE_CURRENT_MEDICATION =
			" This finding is a reason to change " + CURRENT_MEDICATION + ".";

	/**
	 * {@link #STRENGTH_CAUTION}'s counterpart for the same findings (issue #348).
	 *
	 * <p>Written in the same change as {@link #STRENGTH_CHANGE_CURRENT_MEDICATION} rather than after
	 * it, because scoping the counterpart to the withholding class alone is FAIL-OPEN: a Minor or
	 * Unknown-rated pair of the patient's own prescriptions would keep {@link #STRENGTH_CAUTION},
	 * whose prompt branch opens by stating that <em>the drug can be given</em> — a presence-shaped
	 * permission about a drug she is already taking, which is the direction issue #107's arm C
	 * measured inverting the call 5 of 6 times.
	 */
	public static final String STRENGTH_CAUTION_CURRENT_MEDICATION = " This finding is a caution about "
			+ CURRENT_MEDICATION + ", not a reason to change it.";

	/**
	 * What a module-composed answer states, in place of its record's strength clause, for a
	 * CONTRAINDICATION about a medication she already takes — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/469">#469</a>, ADR
	 * Decision 113. That clause is prompt-facing and stays out of the answer, but it was the only
	 * place such a finding's record said she takes the drug: the words the order-driven arm writes
	 * into a detail — "The patient has a recorded allergy to X.", a class sentence, "X is
	 * contraindicated by an active condition: " before a rule's own note — do not. So the line keeps
	 * the clause's REFERENT and drops its call.
	 *
	 * <p><b>It names no drug</b>, as the clause it stands in for names none. The finding's drug is an
	 * entry the order RESOLVED to, which an order's name can imply without naming (drugsafety's CLAUDE.md,
	 * {@code findNamedSubstances}); "X is a medication this patient is already taking" would assert what
	 * only the order's name can, where "this finding is about" asserts only what the arm established.
	 */
	private static final String COMPOSED_CURRENT_MEDICATION_REFERENT = " This finding is about " + CURRENT_MEDICATION
			+ ".";

	/**
	 * {@link #STRENGTH_WITHHOLD}'s counterpart for a finding about a drug this patient's CHART records
	 * only as an order no longer in force (issue #472) — {@code SafetyWarning.isAboutAnEndedOrder()}.
	 *
	 * <p>The same strength, a third referent. {@link #STRENGTH_WITHHOLD} names an act — withholding —
	 * that presupposes a proposal, and on a question that proposed nothing (<em>"Why was her rifampicin
	 * stopped…?"</em>) the answer supplied the missing proposal and refused it: ADR Decision 72's cause,
	 * one referent over. So the act is stated CONDITIONALLY ("should it be proposed again") and the
	 * referent is named in the words the prompt already uses for such a record ("no longer in force",
	 * after {@code PatientChartSerializer.INACTIVE_ORDER_LABEL}), rather than as a new vocabulary.
	 */
	public static final String STRENGTH_WITHHOLD_ENDED_ORDER = " This finding is a reason against giving "
			+ "it should it be proposed again; this patient's chart records its order as no longer in "
			+ "force, not as a current medication.";

	/**
	 * {@link #STRENGTH_CAUTION}'s counterpart for the same findings (issue #472), written in the same
	 * change for the reason {@link #STRENGTH_CAUTION_CURRENT_MEDICATION} was: left alone, a Minor pair
	 * about an ended order keeps the proposal caution, whose prompt branch opens by stating that the
	 * drug CAN be given.
	 */
	public static final String STRENGTH_CAUTION_ENDED_ORDER = " This finding is a caution to weigh should "
			+ "it be proposed again; this patient's chart records its order as no longer in force, not as "
			+ "a current medication.";

	/**
	 * How a contraindication finding's rule reached this patient's chart, stated in the finding
	 * itself where nothing corroborates that match — as a record of the drug for an allergy rule, and
	 * since issue #309 as a whole word for a condition rule (issue #308) — the
	 * {@code safety_finding} counterpart of {@link #UNCORROBORATED_READING_LEAD}, which issue #269
	 * gave the {@code drug_reference} record injected beside it.
	 *
	 * <p><b>Why the two are not one string.</b> They report one fact about one chart and they must
	 * keep saying the same thing, but that lead is a colon-terminated section HEAD whose object is
	 * supplied by the clause after it, so a well-formed sentence cannot be a substring of it — and
	 * deriving one from the other would put the single case that pins that literal
	 * ({@code InjectedContraindicationCorroborationTest.theThreeSectionLeadsAreTheWordsAModelReads})
	 * silently in charge of a second channel it was never written for. What binds them is this
	 * pairing of javadocs; each is pinned in its own file, and
	 * {@code UncorroboratedFindingProvenanceChartTest.theClauseIsTheWordsAModelReads} is this one's.
	 *
	 * <p><b>Three properties of the wording, each load-bearing.</b> It NAMES its subject, so it is not
	 * a dangling participle whose implied subject is the previous sentence's object. It OPENS by
	 * asserting that a record was matched, which is the negation of the antecedent of the opposite
	 * branch in {@code LlmProvider.DEFAULT_SYSTEM_PROMPT} — "when no record addresses the drug or
	 * intervention asked about, the whole answer is one sentence stating that the records do not
	 * address it" — that a clause reading only "not a record of this drug", inside a record type the
	 * same prompt says IS about this patient, would sit close to; a flip to that branch would be
	 * fail-open. And it says what the MODULE established rather than a categorical about the chart,
	 * ADR Decision 42's own measured constraint, because a corroborating leg can miss a record the
	 * chart really holds: either allergy leg an allergy, and since issue #309 the condition leg a
	 * condition, for which a clinician's own inflection is enough.
	 *
	 * <p><b>Its words were written for the allergy case and are reused for the condition one, which is
	 * a trade rather than a fit</b> (issue #309). For a self-named allergy rule the token IS one of the
	 * drug's names, so "a record of this drug" is the question actually asked. For a condition rule the module
	 * never asks whether the token names a drug — its uncertainty is only about the WORDING of the
	 * matched condition — so the sentence names a corroboration it never attempted. Reusing it was chosen over
	 * writing a second clause because prompt wording here is measured rather than argued — ADR
	 * Decision 42 already records this lead's own exact wording as unmeasured — and a new unmeasured
	 * sentence in citable evidence is the larger risk; nothing false about the PATIENT is asserted
	 * either way. ADR Decision 73 records it as an accepted trade rather than an oversight.
	 *
	 * <p><b>Additive, and that is the decision rather than a detail.</b> The finding still states
	 * {@link #STRENGTH_WITHHOLD}, and a third strength class between withholding and a caution — the
	 * obvious fix — was refuted before any code was written. <b>ADR Decision 44 is canonical for what
	 * it costs</b>; the measurements it rests on are not restated here, because three copies of a
	 * rejected-alternative argument is how this repo has come to contradict itself before.
	 *
	 * <p>Package-private, like the three section leads and unlike {@link #STRENGTH_WITHHOLD}, which
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT} carries verbatim in its graded-safety rule and its format
	 * demonstrations; this one has no such consumer. It adds no branch to that prompt, because it introduces no new
	 * call for the prompt to teach; it is evidence the model reads inside a finding the prompt already instructs it to
	 * carry whole. Anything that puts it in the prompt is teaching the prompt a third class, which ADR Decision 44
	 * refused: {@code LlmProvider} and {@code LlmInferenceService} share this package since the move of ADR Decision
	 * 849, so {@code ArchitectureGuardTest.noClassButTheInjectorCarriesTheClausesItKeepsFromThePrompt} holds every
	 * class of the api off it.
	 */
	static final String FINDING_UNCORROBORATED_MATCH =
			" This module matched that record in this patient's chart by its wording alone and could "
					+ "not corroborate it as a record of this drug.";

	/**
	 * How a finding's substances reach THIS patient's chart, stated in the finding itself where the
	 * name each order DISPLAYS does not name them (issue #349; the silence test was every name the
	 * order RECORDS until issue #347, and {@code DrugSafetyValidator.displaysANameOfAny} is where the
	 * change and its residues live) — the lead of a clause whose items follow it, {@code "; "}-joined,
	 * each reading {@code "<Substance> from <order display>"} — and, on an install that sets
	 * {@code chartsearchai.drugSafety.citeOrderRecords}, followed by the number of the chart record
	 * that order IS (issue #379; off by default, and absent in any case where
	 * {@link #orderRecordNumbers} could not resolve one).
	 *
	 * <p><b>What it is for.</b> A finding names its substances in the KNOWLEDGE BASE's vocabulary,
	 * which is right and is #339's settlement. Where the module reached those substances from an active
	 * order through its WHO ATC map alone, every chart record the model can read names that order
	 * something else — a local brand — so the finding is unciteable by construction: nothing in the
	 * prompt connects it to any record of this patient, and the model resolves that by disclaiming.
	 * Measured on the 3.7.1 standalone (issue #349, three runs, identical): a Major
	 * {@code Simvastatin x Clarithromycin} chip off orders named {@code Zolvimix} and {@code Klarizom}
	 * beside an answer reading "The records do not address interactions between the patient's current
	 * medications." Nothing else in that prompt could have supplied the connection — a screening
	 * question names no drug, so {@link #matchingEntries} scopes in no {@code drug_reference} record,
	 * and the chart already substantiated both orders, so {@link #unrepresentedActiveOrders} injected
	 * none either.
	 *
	 * <p><b>Why the wording is a RESOLUTION and not an identity.</b> "Clarithromycin from Zolvimix"
	 * says this module read that substance off that order, which is true of a combination brand
	 * carrying several substances' codes. It deliberately does not say the prescription IS the
	 * substance, nor that the substance's class classifies the prescription — the false claim #339's
	 * reverted rounds 5-6 made by naming a constituent, in this very text, which {@link #renderFinding}
	 * copies verbatim into a citable record carrying {@link #STRENGTH_WITHHOLD}. So the clause is
	 * additive beside the printed name rather than a second answer to which name to print, and nothing
	 * in {@code DrugSafetyValidator}'s naming ladder is consulted or re-decided.
	 *
	 * <p><b>The lead ENDS a sentence and the items are their own</b>, which is a fidelity decision
	 * rather than a style one. {@code ReferenceProseFidelityCheck} treats a record sentence reproduced
	 * WHOLE as faithful however the answer goes on, and covers the seam and not a clause's interior; the
	 * lead alone clears that check's {@code MIN_REPRODUCED_WORDS} floor, so joined to the items by a
	 * colon it would put its own invariant boilerplate inside a sentence whose interior carries order
	 * displays the live model is on record paraphrasing and misspelling. Ending it restores the exit for
	 * the half that never varies. The items' own interior is still uncovered, and that is inherent to
	 * carrying variable content rather than something a wording fixes.
	 *
	 * <p><b>Flat, {@code "; "}-joined and number-agnostic.</b> One item and three items read alike, so
	 * no branch decides between "order" and "orders" — and a substance the pass resolved from two
	 * orders gets one item per order rather than a conjunction the prose would have to inflect. The
	 * legibility cost is real and is the same trade #339 settled: on a combination brand two items can
	 * name one prescription twice, which is a reading rather than a false claim.
	 *
	 * <p>Package-private, like the three section leads and unlike {@link #STRENGTH_WITHHOLD}, which
	 * {@code LlmProvider.DEFAULT_SYSTEM_PROMPT} carries verbatim; this clause has no such consumer, which
	 * {@code ArchitectureGuardTest.noClassButTheInjectorCarriesTheClausesItKeepsFromThePrompt} holds. It teaches the
	 * prompt no new call — it is evidence inside a record the prompt already instructs the model to carry whole,
	 * exactly as {@link #FINDING_UNCORROBORATED_MATCH} is.
	 *
	 * <p><b>{@code DrugSafetyValidator.StatedInteractionChips} does NOT key on it.</b> Adding it to
	 * that key was tried and reverted in review: the key decides which chips are emitted, so it
	 * reaches {@code PairChipExtent}'s counts and, through {@code ChartSearchAiUtils.resourceKey},
	 * whether two injected findings share one resource uuid — a bridge must not be able to change
	 * which chips exist. That reason used to be stated as "this clause is prompt-facing, and keying on
	 * it would let it decide wire content"; since issue #347 the bridges ARE published, as each chip's
	 * {@code chartOrderBridges} key, and the reason above is the one that survives it. A collapsed chip
	 * therefore carries the survivor's bridge, on the wire as well as here, which is the same residue
	 * ADR Decision 63 already accepts for that collapse ("what it gives up is WHICH constituent").
	 * The chip's detail and its rank are
	 * untouched, which is issue #283's own scoping;
	 * {@code InteractionFindingChartOrderBridgeTest.theChipDetailIsTheWordsItAlwaysWas} pins it, and
	 * {@code .theClauseIsTheWordsAModelReads} pins these words.
	 */
	static final String FINDING_CHART_ORDER_LEAD =
			" This module resolved the substances named here from this patient's own active orders. ";

	/**
	 * One deterministic finding as a chart line. The detail text is reused verbatim — it is the same
	 * string the chip carries, so the prose and the chip cannot describe the same finding differently —
	 * and the finding then states what it licenses, so the answer's opening
	 * call rests on what the deterministic layer decided rather than on the model's reading of a
	 * severity word inside the prose (#283). Every finding states one; see {@link #strengthClause} for
	 * why silence is not a third answer.
	 *
	 * <p><b>Of the chip THIS pass raised</b> — so the sentence above is about a pass and not about a
	 * request. Between issue #236 and issue #238 the two could differ for one arm — the question-pair
	 * arm; {@code DrugSafetyValidator.SubstanceSubjects} and ADR Decision 49 record which and why, and
	 * ADR Decision 53 records issue #238 closing it — and that is deliberately not restated here.
	 *
	 * <p>"Verbatim" is of the detail, not of the whole line: a detail that does not already end a
	 * sentence gains a full stop, so the clause after it reads as its own sentence rather than running
	 * on. That is {@link DrugSafetyText#endSentence}, shared with the chip's own fold rather than
	 * copied, and it is the only way the record's copy of the detail differs from the chip's.
	 *
	 * <p>Since issue #308 a contraindication finding whose match against the chart nothing
	 * CORROBORATES also states how it was matched, between the detail and the strength clause — see
	 * {@link #FINDING_UNCORROBORATED_MATCH}, and {@code SafetyWarning.restsOnAnUncorroboratedChartMatch}
	 * for where that answer is decided. Not "reached the chart by bare containment": that is one LEG of
	 * the union and it is the chip rank's condition, not this one, so a rule at the demoted rank whose
	 * substance some other recorded allergy reaches carries no clause. It is a second clause and not a
	 * second CALL — the strength clause is unchanged, so everything the paragraph above says about the
	 * answer's opening call still holds.
	 *
	 * <p>Since issue #349 an INTERACTION finding whose substances the chart records only under other
	 * names also states which of this patient's active orders each was resolved from, ahead of both
	 * clauses above — see {@link #FINDING_CHART_ORDER_LEAD} for why the finding is otherwise unciteable,
	 * and {@code DrugSafetyValidator.chartOrderBridges} for which orders may be named. It adds words and
	 * moves no call: the strength clause is unchanged and the chip's own detail is untouched. Since
	 * issue #379 each of those attributions also names the NUMBER of the record its order is, which is
	 * why this method takes that resolution as a parameter rather than deriving it — it is a fact about
	 * the chart being built, and only {@link #injectRecords} holds it.
	 *
	 * <p>The full-stop guard asks about every clause {@link #findingBody} can append, and only the
	 * strength half is known to fire. Only a
	 * contraindication can carry provenance and {@link #strengthClause} answers one unconditionally for
	 * that type, so a provenance clause never arrives without a strength beside it; and only an
	 * interaction or a condition-mediated finding can carry a BRIDGE, for each of which that method
	 * answers one unconditionally too. Said
	 * rather than left to be rediscovered — mutating the guard (in {@link #findingBody} since issue
	 * #469) to {@code !clauseFollows} alone leaves the whole api suite green, and so does dropping the
	 * bridge term. Since issue #402 it also asks about {@link #FINDING_NO_SEVERITY}, which
	 * {@link #statesNoSeverity} admits only for an unrated finding; the one declared type {@link #strengthClause}
	 * states nothing for is the overdose finding, which cannot reach this method today. All of them are
	 * kept because
	 * the clauses are independent by construction, and a type carrying one without a strength is the
	 * shape {@link #strengthClause} already warns a future caller it must write for.
	 */
	/**
	 * {@code chips}, each naming the record number its own finding has in the prompt where exactly one injected
	 * {@code safety_finding} record is it ({@link AnswerChip#getFindingCitation()}, ADR Decision 138). A record is a
	 * chip's where it carries the chip's {@code <type>:<drug>} key and opens with what {@link #renderFinding} writes
	 * first — {@link #FINDING_PREFIX}, the drug and the finding's detail, from which every record is written. A chip
	 * two records open alike, or none, names nothing, rather than a number that may be another finding's.
	 */
	public static List<AnswerChip> withFindingCitations(List<AnswerChip> chips, List<RecordMapping> mappings) {
		if (chips == null || chips.isEmpty()) {
			return chips;
		}
		List<RecordMapping> findings = ChartSearchAiUtils.safetyFindingMappings(mappings);
		List<AnswerChip> out = new ArrayList<AnswerChip>(chips.size());
		for (AnswerChip chip : chips) {
			SafetyWarning warning = chip.getWarning();
			String key = ChartSearchAiUtils.resourceKey(warning.getType(), warning.getDrug());
			String opening = FINDING_PREFIX + warning.getDrug() + ": " + warning.getDetail();
			Integer match = null;
			int matches = 0;
			for (RecordMapping finding : findings) {
				if (key.equals(finding.getResourceUuid()) && finding.getText() != null
						&& finding.getText().startsWith(opening)) {
					matches++;
					match = Integer.valueOf(finding.getIndex());
				}
			}
			out.add(matches == 1 ? chip.withFindingCitation(match) : chip);
		}
		return out;
	}

	static String renderFinding(SafetyWarning finding, Map<String, Integer> orderRecordNumbers) {
		return renderFinding(finding, orderRecordNumbers, strengthClause(finding));
	}

	private static String renderFinding(SafetyWarning finding, Map<String, Integer> orderRecordNumbers, String strength) {
		return FINDING_PREFIX + finding.getDrug() + ": "
				+ findingBody(finding, orderRecordNumbers, !strength.isEmpty()) + strength;
	}

	/**
	 * What the record of a finding carrying NO severity rating states about that — issue #402's residue
	 * (a), ADR Decision 123. The prompt asks the answer to carry each finding's severity, and a record
	 * stating none left the model to supply one: measured on the live gate, on {@code main} as on the
	 * branch, an unrated cross-reactivity contraindication was reported as "Major" and an unrated
	 * duplicate-therapy finding as "Unknown severity" — a rating the knowledge base does use, for other
	 * rows. Between the detail and the strength clause, so the call stays sentence-final.
	 *
	 * <p><b>It must not open the way a strength clause opens</b>, which is "This finding". An answer
	 * copying the detail and the call but not this sentence would otherwise match one word past the
	 * detail's end, into the call, and then differ inside a record sentence — so
	 * {@code ReferenceProseFidelityCheck} would publish a faithful answer as an unfaithful rendering
	 * ({@code ReferenceProseFidelityTest.anAnswerLeavingOutOnlyTheNoSeveritySentenceIsNotReported}). The
	 * first wording, "This finding has no severity of its own.", did exactly that.
	 *
	 * <p>Appended by {@link #findingBody}, so a module-composed answer's line carries it too and states
	 * the finding in its record's own words. The chip's detail does not.
	 */
	static final String FINDING_NO_SEVERITY = " No severity is rated for this finding.";

	/**
	 * Whether {@code finding}'s record states {@link #FINDING_NO_SEVERITY}: a finding with no rating of
	 * its own — every contraindication, a class-only relationship, an authored unrated rule, the
	 * several-orders finding, the finding that her orders share a substance. Not a FOLDED chip, whose
	 * severity is its rule's. Not a condition-mediated finding, whose detail already ends by saying it has
	 * no severity of its own ({@code DrugSafetyValidator.CONDITION_MEDIATED_PROVENANCE}) and which names
	 * each partner WITH its rating.
	 */
	private static boolean statesNoSeverity(SafetyWarning finding) {
		return carriesNoRating(finding) && !SafetyWarning.TYPE_CONDITION_MEDIATED.equals(finding.getType());
	}

	/**
	 * Whether {@code finding} carries no rating of its own — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/560">#560</a>, the writer of
	 * {@code RecordMapping.getFindingUnrated()}. Every such record says so: {@link #statesNoSeverity}
	 * appends {@link #FINDING_NO_SEVERITY}, and a condition-mediated finding's detail already ends by saying
	 * it has no severity of its own. A FOLDED chip's severity is its rule's, so it carries the rule's rating
	 * and none where the rule is unrated.
	 */
	private static boolean carriesNoRating(SafetyWarning finding) {
		return finding.getSeverity() == null;
	}

	/**
	 * The lead of a module-composed answer whose finding about the PROPOSED drug withholds it — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/469">#469</a>. The drug
	 * is spelled between the two halves.
	 *
	 * <p><b>It states what the finding states and no more</b>: that this module's check found a reason
	 * to withhold the drug — the words of {@link #STRENGTH_WITHHOLD} — and never "should not be given",
	 * a clinical directive the finding does not make. The difference is not cosmetic: what withholds
	 * is the finding's STRENGTH, read off a rating or a relationship, and never a judgement about this
	 * patient. It opens "No" because that is the call the prompt tells the model to lead with on this very clause, and because every shape
	 * {@code QueryScopeRouter.asksWhetherToGiveADrug} admits is a question "No" answers.
	 */
	public static final String WITHHOLD_LEAD_OPENING =
			"No — this module's drug-safety check found a reason to withhold ";

	public static final String WITHHOLD_LEAD_CLOSING = ".";

	/**
	 * {@link #WITHHOLD_LEAD_OPENING} without its "No", for a question asking whether NOT to give the drug —
	 * {@code QueryScopeRouter.asksWhetherNotToGiveADrug}, ADR Decision 181. "No" answers <em>"Is there any reason not to
	 * give her rifampicin?"</em> the other way round, so the lead states the finding and answers neither way.
	 */
	public static final String NEUTRAL_WITHHOLD_LEAD_OPENING = "This module's drug-safety check found a reason to withhold ";

	/** What follows a drug a question names as hers when she is not on it (ADR Decision 260). */
	static final String NOT_HER_MEDICATION = " is not one of this patient's active medications.";

	/** How the module opens an answer to a question whose "No" would read backwards, where no rating makes the reason to
	 *  withhold one: what the check found, and no verdict (ADR Decision 257). */
	public static final String FOUND_LEAD_OPENING = "What this module's drug-safety check found about ";

	/** Which way a proposal's composed answer may open (ADR Decision 181). */
	enum Lead {
		/** "Can I give her X?" — "No" answers it. */
		GIVE,
		/** "Is there any reason not to give her X?" — "No" would answer it backwards, so the lead says neither. And "Is she
		 *  on X?" of a drug she is not on, which the line before the lead answers (ADR Decision 287). */
		NOT_GIVE,
		/** "Does X interact with her medications?" — "Yes" answers it where an interaction finding is about X. */
		INTERACTS;

		static Lead of(String question, List<DrugReference> questionDrugs) {
			if (questionDrugs.isEmpty()) {
				return GIVE;
			}
			List<String> words = wordsBesideItsNames(question, questionDrugs);
			// Whether it changes an effect of a group of hers: neither "Yes" nor "No" (ADR Decision 281). Nor whether she is
			// on it, where the answer has said she is not before the lead (ADR Decision 287).
			// Nor which of hers it interacts with (ADR Decision 319).
			return QueryScopeRouter.asksWhetherNotToGiveADrug(words)
					|| QueryScopeRouter.asksWhetherADrugChangesHerMedications(words)
					|| QueryScopeRouter.asksWhichOfHerMedicationsInteractWith(words)
					|| QueryScopeRouter.asksWhetherSheIsOnADrug(words) ? NOT_GIVE
					: QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(words)
							|| QueryScopeRouter.asksAboutADrugNamedAsHers(words) ? INTERACTS : GIVE;
		}
	}

	/** Whether {@code question} asks whether its one drug interacts with her medications (ADR Decision 181), or changes an
	 *  effect of a group of them, answered from the same findings (ADR Decision 281). */
	static boolean asksWhetherItInteracts(String question, List<DrugReference> questionDrugs) {
		if (questionDrugs.isEmpty()) {
			return false;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		return QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(words)
				|| QueryScopeRouter.asksWhetherADrugChangesHerMedications(words)
				|| QueryScopeRouter.asksWhichOfHerMedicationsInteractWith(words);
	}

	/** How the lead of an answer about her own drug names the other substances of the combination order she takes it in
	 *  (ADR Decision 292). */
	static final String TAKEN_WITH_OPENING = ", taken with ";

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
	 * also takes alone is that drug. One answer for both readers: the drug-in-play arm puts them in play, and {@link
	 * #aboutHerOwnMedication} states their findings.
	 */
	static List<DrugReference> companionsOfHerOwn(DrugReferenceService service, String question,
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
	static boolean asksWhetherSheIsOnIt(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherSheIsOnADrug(wordsBesideItsNames(question, questionDrugs));
	}

	/** Whether {@code question} asks about its one drug beside her other medications — whether it is safe with them, which
	 *  of them it interacts with (ADR Decision 202). */
	static boolean asksAboutItBesideHerMedications(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksAboutADrugBesideHerMedications(wordsBesideItsNames(question, questionDrugs));
	}

	/** Whether {@code question} asks about its drug beside a group of her medications it names — "Can she take ibuprofen
	 *  with her cold medicine?" — which, of her own drug, is answered as her own drug is (ADR Decisions 381, 383). */
	static boolean asksAboutItBesideAGroupOfHerMedications(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty() && QueryScopeRouter.groupOfHerMedicationsNamed(question) != null
				&& QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(question, questionDrugs));
	}

	/**
	 * Her STARTED orders of {@code drug}'s substance, each cited by the record {@code herOrderRecords} gives its display —
	 * <em>" (Prednisone Co 5mg [15])"</em> — for the lead of {@link #composeAboutHerOwnMedication} where no finding named
	 * them (ADR Decision 202). Resolved by {@link DrugSafetyValidator#ordersOfSubstance}, the chips' own resolution; an
	 * order whose display names no drug, or that has not started, is not named as an active medication. Empty where none
	 * is.
	 */
	private String herStartedOrdersOf(DrugReference drug, List<DrugReference> orderEntries, PatientClinicalContext context,
			Map<String, Integer> herOrderRecords) {
		return herStartedOrdersAmong(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, drug, orderEntries, context),
			herOrderRecords);
	}

	/** {@link #herStartedOrdersOf(DrugReference, List, PatientClinicalContext, Map)} of each substance {@code drug} holds,
	 *  each order once — a combination asked about by one name (ADR Decision 272). */
	private String herStartedOrdersOf(AskedDrug drug, List<DrugReference> orderEntries, PatientClinicalContext context,
			Map<String, Integer> herOrderRecords) {
		if (drug.substances.size() == 1) {
			return herStartedOrdersOf(drug.row, orderEntries, context, herOrderRecords);
		}
		List<PatientClinicalContext.ActiveDrugOrder> orders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference row : drug.rows) {
			if (!asked.add(row.substanceGroupKey())) {
				continue;
			}
			for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(drugReferenceService, row,
					orderEntries, context)) {
				if (!orders.contains(order)) {
					orders.add(order);
				}
			}
		}
		return herStartedOrdersAmong(orders, herOrderRecords);
	}

	private static String herStartedOrdersAmong(List<PatientClinicalContext.ActiveDrugOrder> orders,
			Map<String, Integer> herOrderRecords) {
		// Each display once, with how many of her orders carry it where that is more than one (ADR Decision 206) — the
		// way the finding that her orders share the drug counts them.
		Map<String, List<PatientClinicalContext.ActiveDrugOrder>> byDisplay =
				new LinkedHashMap<String, List<PatientClinicalContext.ActiveDrugOrder>>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			if (!order.hasStarted() || !DrugSafetyValidator.displayNamesADrug(order)) {
				continue;
			}
			byDisplay.computeIfAbsent(order.getDisplay().trim(), d -> new ArrayList<PatientClinicalContext.ActiveDrugOrder>())
					.add(order);
		}
		List<String> named = new ArrayList<String>();
		for (Map.Entry<String, List<PatientClinicalContext.ActiveDrugOrder>> display : byDisplay.entrySet()) {
			Integer number = herOrderRecords.get(display.getKey());
			int count = display.getValue().size();
			// And when they started (ADR Decision 621).
			String start = whenTheyStarted(display.getValue());
			named.add(display.getKey() + (number == null ? "" : " [" + number + "]") + (count > 1 ? ", " + count + " orders" : "")
					+ (start == null ? "" : ", " + start));
		}
		return named.isEmpty() ? "" : " (" + DrugSafetyValidator.joinPartners(named) + ")";
	}

	/** The displays of her orders of each substance {@code questionDrugs} resolve, started or not (ADR Decision 206) — one
	 *  substance, or each of a product's the question names whole (ADR Decision 372); every caller asks it of a question
	 *  that resolves one drug. */
	private Set<String> itsOwnOrderDisplays(List<DrugReference> questionDrugs, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		Set<String> displays = new LinkedHashSet<String>();
		Set<Object> seen = new HashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			if (!seen.add(entry.substanceGroupKey())) {
				continue;
			}
			for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(drugReferenceService,
					entry, orderEntries, context)) {
				if (order.getDisplay() != null) {
					displays.add(order.getDisplay().trim());
				}
			}
		}
		return displays;
	}

	/**
	 * Whether {@code finding} is the drug in two or more of her own orders (issue #477), which relates it to none of her
	 * OTHER orders (ADR Decision 206): an interaction-typed finding with no rating and no partner SUBSTANCE ({@code
	 * SafetyWarning.partnerRows()}), every order of which is one of {@code itsOwnOrders}. Not a rated rule whose partner
	 * order carries the drug too — Rose Rifadupla's rifampicin "interacts with active order Rifampicin isoniazid
	 * pyrazinamide and ethambutol — Major" is an interaction with another substance of that order, and counts as one.
	 */
	private static boolean namesOnlyItsOwnOrders(SafetyWarning finding, Set<String> itsOwnOrders) {
		if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) || finding.namedPartners().isEmpty()
				|| itsOwnOrders.isEmpty() || finding.getSeverity() != null || !SafetyWarningReadings.partnerRows(finding).isEmpty()) {
			return false;
		}
		for (String partner : finding.namedPartners()) {
			if (partner == null || !itsOwnOrders.contains(partner.trim())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Her orders of {@code drug}'s substance that have NOT started, each cited by its record and said to be scheduled
	 * with its date in the one spelling the chart line and the findings share ({@link
	 * OrderStart#scheduledToStart(java.util.Date)}) — <em>"Rifampicin 150mg [3] is scheduled to start
	 * 2026-10-28"</em> — for a lead that must not call the drug one of her active medications (ADR Decision 202).
	 * Empty where none is.
	 */
	private String herScheduledOrdersOf(DrugReference drug, List<DrugReference> orderEntries,
			PatientClinicalContext context, Map<String, Integer> herOrderRecords) {
		List<String> named = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(drugReferenceService, drug,
				orderEntries, context)) {
			if (order.hasStarted() || !DrugSafetyValidator.displayNamesADrug(order)) {
				continue;
			}
			String display = order.getDisplay().trim();
			Integer number = herOrderRecords.get(display);
			String item = display + (number == null ? "" : " [" + number + "]") + " is "
					+ OrderStart.scheduledToStart(order.getScheduledStart());
			if (!named.contains(item)) {
				named.add(item);
			}
		}
		return String.join("; ", named);
	}

	/** What a composed answer's count calls a condition-mediated finding, by the chip's own type name (ADR Decision
	 *  559). */
	private static final String CHAIN_CAUTION = " " + SafetyWarning.TYPE_CONDITION_MEDIATED + " caution";

	private static final String CHAIN_CAUTIONS = CHAIN_CAUTION + "s";

	/**
	 * Whether {@code finding} is a CONDITION-MEDIATED chain (ADR Decision 111) — never a rating of a pair, so a composed
	 * answer counts it apart from the interaction cautions and states it with what it is not (ADR Decision 559).
	 */
	private static boolean isAChain(SafetyWarning finding) {
		return SafetyWarning.TYPE_CONDITION_MEDIATED.equals(finding.getType());
	}

	/**
	 * The markers of the chart records a composed line's finding is about — each active order its arm
	 * matched the finding's drugs against ({@code SafetyWarning.matchedOrderDisplays()}), by every number
	 * {@link #orderRecordNumbers} resolved for an order spelling that display ({@link #everyRecordOf}, ADR Decision 539),
	 * ascending, skipping a number the
	 * line already cites (ADR Decision 140). A model's answer cites her order where it reports the
	 * finding; this cites it for the module's, so the clinician reaches the prescription and the chips
	 * pass, which is scoped by the chart records an answer cites, reads the same subject matter. An
	 * order with no citable record cites nothing, as in {@link #chartOrderClause}.
	 */
	private static String orderRecordMarkers(SafetyWarning finding, Map<String, Integer> herOrderRecords,
			Set<Integer> alreadyCited) {
		Set<Integer> numbers = orderRecordsOf(finding, herOrderRecords);
		numbers.removeAll(alreadyCited);
		StringBuilder markers = new StringBuilder();
		for (Integer number : numbers) {
			markers.append(" [").append(number).append("]");
		}
		return markers.toString();
	}

	/**
	 * The chart records of the active orders {@code finding} is about — each order its arm matched the finding's drugs
	 * against ({@code SafetyWarning.matchedOrderDisplays()}), by every number {@link #orderRecordNumbers} resolved for an
	 * order spelling that display ({@link #everyRecordOf}, ADR Decision 539), ascending and mutable. Its displays and
	 * never its substance labels, which name a combination's other substance and so every order of it (ADR Decision
	 * 664). ONE join for both its
	 * readers — a composed line's markers ({@link #orderRecordMarkers}) and an interaction finding's provenance
	 * ({@link #chartRecordNumbers}, ADR Decision 554) — so the record a module answer cites for an order and the record a
	 * cited finding publishes for it cannot differ. An order with no citable record contributes nothing.
	 */
	private static Set<Integer> orderRecordsOf(SafetyWarning finding, Map<String, Integer> herOrderRecords) {
		Set<Integer> numbers = new TreeSet<Integer>();
		for (String name : SafetyWarningReadings.matchedOrderDisplays(finding)) {
			numbers.addAll(everyRecordOf(herOrderRecords, name == null ? null : name.trim()));
		}
		return numbers;
	}

	/**
	 * The module's answer to a proposal that raised NO finding but relates the drug to her orders through rows the
	 * severity floor filtered (ADR Decision 142), or {@code null} where the model answers. <em>"Can I give her
	 * clarithromycin?"</em> over four DDInter rows rated Unknown, none with a mechanism, was answered by the model
	 * <em>"No — Clarithromycin should not be given"</em> under one wording and with no verdict under another, and
	 * its citations decided which of her allergy conflicts were raised beside it.
	 *
	 * <p>It states those rows and a bottom line scoped to them (ADR Decision 144): <em>"The interaction data gives no
	 * rated reason to withhold Clarithromycin: it lists 4 of this patient's orders against it — Lidocaine, … — none
	 * with a severity or mechanism on file."</em>, citing the drug's reference record, where the rows are, and each
	 * order's record, then {@link #BELOW_FLOOR_SCOPE} on a line of its own. "No mechanism" only where every row's
	 * source says so ({@code BelowFloorPair.mechanismOnFile()}); a rated row below a raised floor is named with its
	 * rating. Never a clearance: it does not say the drug can be given, nor that nothing else relates it.
	 *
	 * <p>Fail-closed: one drug, proposed ({@link #questionProposes}) and not hers; the extent stated and carrying
	 * at least one pair; every pair rated, on orders that have all started, each with a record
	 * {@link #orderRecordNumbers} can cite; and the drug's own reference record in the chart. Anything short of
	 * that keeps the model call.
	 */
	private static String composeFromBelowFloor(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, PairChipExtent extent, List<RecordMapping> mappings,
			PatientClinicalContext context) {
		return composeFromBelowFloor(proposes, false, questionDrugs, herSubstances, extent, mappings, context, null);
	}

	/**
	 * As above; {@code product}, where not null, is a combination the question names as one product, answered as one
	 * drug by that name and citing each of its substances' records (ADR Decision 304). Where {@code relates}, the question
	 * asks whether the drug interacts with her medications, or which of them it interacts with: the answer names the
	 * orders the data lists it against, and says nothing of withholding, which was not asked (ADR Decision 320).
	 */
	private static String composeFromBelowFloor(boolean proposes, boolean relates, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, PairChipExtent extent, List<RecordMapping> mappings,
			PatientClinicalContext context, String product) {
		if (extent == null || extent.getBelowFloor() == null || extent.getBelowFloor().isEmpty()) {
			return null;
		}
		List<RecordMapping> records = proposedDrugsRecords(proposes || relates, questionDrugs, herSubstances, mappings,
				product != null);
		if (records == null) {
			return null;
		}
		// A pair on an order that has not started is stated, and that order said to be scheduled (ADR Decision 307): the
		// sentence counts her orders and calls none of them active.
		BelowFloorRows rows = BelowFloorRows.of(extent, true);
		if (rows == null) {
			return null;
		}
		if (product != null) {
			rows.drug = product;
		}
		int scheduled = 0;
		for (String display : rows.orders) {
			for (PatientClinicalContext.ActiveDrugOrder order : context == null
					? Collections.<PatientClinicalContext.ActiveDrugOrder> emptyList() : context.getActiveDrugOrders()) {
				if (!order.hasStarted() && order.getDisplay() != null && order.getDisplay().trim().equals(display.trim())) {
					scheduled++;
					break;
				}
			}
		}
		// One sentence with a bottom line scoped to the interaction data (ADR Decision 144), the scope it does not
		// cover on a line of its own. It cites the data and not her orders (ADR Decision 146): the claim is the
		// data's, and her order records say nothing of the drug asked about.
		int n = rows.orders.size();
		// In a clinician's words, not the data's: "rows" was the dataset's term for what a clinician reads as the drug
		// being listed against her orders (ADR Decision 144, reworded on the owner's decision 2026-10-13).
		// Her MEDICATIONS: the count is of distinct order displays, so three drugs in nine orders are 3 (ADR Decision 534).
		// "the data", not "it": the clause follows the bottom line alone where that line is cut from this sentence (ADR
		// Decision 534), and an "it" there reads as the drug.
		// Each named, as the answer about a drug she is not on names them, where every one has a name (ADR Decision 593).
		String named = namedOrders(rows.orders, context);
		String against = "the data lists " + rows.drug + " against " + (n == 1 ? "one" : String.valueOf(n))
				+ " of this patient's medications" + named
				+ (scheduled == 0 ? "" : scheduled == n ? (n == 1 ? ", " : ", all ") + "scheduled and not yet started"
						: " (" + (scheduled == 1 ? "one" : String.valueOf(scheduled)) + " of them scheduled and not yet started)")
				+ ", ";
		String rated = !rows.allUnknown ? "rated " + rows.ratings() + ", below the level this module reports as a finding"
				: (n == 1 ? "with no severity" : "none with a severity") + (rows.noMechanism ? " or mechanism" : "") + " on file";
		if (relates && !proposes) {
			return "The interaction data lists " + rows.drug + " against " + (n == 1 ? "one" : String.valueOf(n))
					+ " of this patient's medications, " + joinedAsAList(rows.orders)
					+ (scheduled == 0 ? "" : scheduled == n ? (n == 1 ? ", " : ", all ") + "scheduled and not yet started"
							: " (" + (scheduled == 1 ? "one" : String.valueOf(scheduled)) + " of them scheduled and not yet started)")
					+ ", " + rated + "." + recordMarkers(records) + "\n" + BELOW_FLOOR_SCOPE;
		}
		return "The interaction data gives no rated reason to withhold " + rows.drug + ": " + against
				+ (!rows.allUnknown ? "rated " + rows.ratings() + ", below the level this module reports as a finding"
						: (n == 1 ? "with no severity" : "none with a severity") + (rows.noMechanism ? " or mechanism" : "")
								+ " on file")
				+ "." + recordMarkers(records) + "\n" + BELOW_FLOOR_SCOPE;
	}

	/**
	 * What the drug-in-play arm stated of a combination product's substances together — its pairs found and reported
	 * summed, its rows below the floor joined — or {@code null} where it stated nothing of one of them (ADR Decision 304).
	 * Never published: {@code PairChipExtent.Sink.stated()} is, as before.
	 */
	private static PairChipExtent productExtent(PairChipExtent.Sink pairs, List<DrugReference> questionDrugs) {
		Set<Object> substances = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			substances.add(entry.substanceGroupKey());
		}
		return pairs.statedForAll(substances);
	}

	/** " [a] [b]" — each of {@code records}' numbers, as a line cites them. */
	private static String recordMarkers(List<RecordMapping> records) {
		StringBuilder markers = new StringBuilder();
		for (RecordMapping record : records) {
			markers.append(" [").append(record.getIndex()).append("]");
		}
		return markers.toString();
	}

	/**
	 * Each injected finding about the drug {@code question} proposes against one of this patient's own active orders,
	 * by its record number, with the line a client reads for it (ADR Decision 147): {@link #briefDetail} of its detail,
	 * the sentence ended. A finding qualifies where it is an INTERACTION stating a proposal clause
	 * ({@link #STRENGTH_WITHHOLD} or {@link #STRENGTH_CAUTION}) and every subject row is of a substance the question
	 * proposes. That last is what keeps out a question-pair finding relating the drug to one the question merely
	 * LISTS, which her chart need not hold: such a finding states both of its drugs' rows. Every other interaction a
	 * proposal raises is the drug-in-play arm's against her own orders. The drugs proposed are every drug the question names where {@link #questionProposes} admits it, else
	 * those it does not list before its proposal ({@link #listedBeforeTheProposal}), else, where it asks whether its
	 * drugs may be given together ({@code QueryScopeRouter.asksWhetherToGiveDrugsTogether}, ADR Decision 169), every drug
	 * it names — and then a finding is one only where it names an order of hers ({@link SafetyWarning#namedPartners()}),
	 * since the finding relating the drugs it names to each other has every subject row proposed and is about none.
	 *
	 * <p>Each line cites its finding and the records of her orders it is about ({@link #orderRecordMarkers}, the
	 * composed answer's rule), before the line's last terminator — ADR Decision 170 — so the clinician can open them.
	 */
	private static Map<Integer, String> proposalOwnOrderFindingLines(String question, List<DrugReference> questionDrugs,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> herOrderRecords) {
		Set<Object> proposed = new HashSet<Object>();
		boolean together = false;
		if (questionProposes(question, questionDrugs)) {
			for (DrugReference entry : questionDrugs) {
				proposed.add(entry.substanceGroupKey());
			}
		} else if (!questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherToGiveDrugsTogether(wordsBesideItsNames(question, questionDrugs))) {
			together = true;
			for (DrugReference entry : questionDrugs) {
				proposed.add(entry.substanceGroupKey());
			}
		} else {
			List<DrugReference> listed = listedBeforeTheProposal(question, questionDrugs);
			if (!listed.isEmpty()) {
				for (DrugReference entry : questionDrugs) {
					proposed.add(entry.substanceGroupKey());
				}
				for (DrugReference entry : listed) {
					proposed.remove(entry.substanceGroupKey());
				}
			}
		}
		Map<Integer, String> lines = new LinkedHashMap<Integer, String>();
		if (proposed.isEmpty()) {
			return lines;
		}
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			String clause = strengthClause(finding);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					|| !(STRENGTH_WITHHOLD.equals(clause) || STRENGTH_CAUTION.equals(clause))
					|| SafetyWarningReadings.subjectRows(finding).isEmpty() || (together && finding.namedPartners().isEmpty())) {
				continue;
			}
			boolean aboutTheProposal = true;
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				aboutTheProposal &= proposed.contains(row.substanceGroupKey());
			}
			if (aboutTheProposal) {
				Integer number = numbers.get(i);
				String markers = " [" + number + "]" + orderRecordMarkers(finding, herOrderRecords,
						Collections.singleton(number));
				lines.put(number, withMarkersBeforeItsEnd(
						DrugSafetyText.endSentence(withOrderCounts(briefDetail(finding), finding)), markers));
			}
		}
		return lines;
	}

	/** {@code sentence}, which {@link DrugSafetyText#endSentence} ended, with {@code markers} before that last
	 *  terminator — where a citation marker sits in the answer's own prose. */
	private static String withMarkersBeforeItsEnd(String sentence, String markers) {
		if (sentence.isEmpty()) {
			return markers.trim();
		}
		int end = sentence.length() - 1;
		return sentence.substring(0, end) + markers + sentence.charAt(end);
	}

	/**
	 * The pairs below the severity floor as the below-floor answer states them (ADR Decisions 144, 146): her orders by
	 * display, to count; the ratings, in the order the pairs state them; whether
	 * every pair is rated Unknown; whether the data says of every one that no mechanism is on file
	 * ({@code BelowFloorPair.mechanismOnFile()}). {@link #of} answers {@code null} where a pair cannot be stated —
	 * unrated, or on an order that has not started, which "this patient's orders" would misdescribe.
	 */
	private static final class BelowFloorRows {

		private final List<String> orders = new ArrayList<String>();

		private final Set<String> ratings = new LinkedHashSet<String>();

		private boolean allUnknown = true;

		private boolean noMechanism = true;

		private String drug;

		static BelowFloorRows of(PairChipExtent extent) {
			return of(extent, false);
		}

		/** As above; {@code scheduledToo} admits a pair on an order that has not started, which the caller then says is
		 *  scheduled (ADR Decision 307). */
		static BelowFloorRows of(PairChipExtent extent, boolean scheduledToo) {
			BelowFloorRows rows = new BelowFloorRows();
			for (PairChipExtent.BelowFloorPair pair : extent.getBelowFloor()) {
				if (!scheduledToo && !pair.onStartedOrdersOnly() || pair.herOrders().isEmpty()
						|| DrugSafetyText.isBlank(pair.getSeverity())) {
					return null;
				}
				String severity = pair.getSeverity().trim();
				rows.allUnknown &= "unknown".equalsIgnoreCase(severity);
				rows.noMechanism &= Boolean.FALSE.equals(pair.mechanismOnFile());
				rows.ratings.add(severity);
				for (String display : pair.herOrders()) {
					if (!rows.orders.contains(display)) {
						rows.orders.add(display);
					}
				}
				rows.drug = pair.getDrug();
			}
			return rows;
		}

		/** The ratings the pairs state, joined "Minor", "Minor and Unknown". */
		String ratings() {
			return joinedAsAList(new ArrayList<String>(ratings));
		}
	}

	/**
	 * {@code answer} without any closing line on what kinds of finding the check does not cover ({@link #isAScopeLine}), and
	 * with the active orders the drug data does not identify named on a line of their own where there are any (ADR Decision
	 * 573, after Decisions 161, 562). Those lines described the module's check, the same on every answer, which is the
	 * documentation's to state; the unidentified orders are this patient's, and stay.
	 *
	 * @param unidentified the orders the drug data does not identify, on a screen; {@code null} or empty where none
	 */
	static String withWhatWasNotChecked(String answer, List<PatientClinicalContext.ActiveDrugOrder> unidentified) {
		// No answer closes on what kinds of finding the check does not cover: that describes the module, the same on every
		// answer, and is the documentation's to state (ADR Decision 573, as Decision 562 made the missing condition rules).
		// What was not covered for THIS patient is still said: the orders the data does not identify, on their own line.
		List<String> lines = new ArrayList<String>();
		for (String line : answer.split("\n", -1)) {
			if (!isAScopeLine(line)) {
				lines.add(line);
			}
		}
		String kept = String.join("\n", lines);
		if (unidentified == null || unidentified.isEmpty()) {
			return kept;
		}
		return kept + "\n" + unidentifiedOrdersLine(unidentified, true);
	}

	/** Whether {@code line} is one of the closing lines saying what kinds of finding the check does not cover, which every
	 *  composer writes as {@link #BELOW_FLOOR_SCOPE} or {@link #SCREEN_SCOPE} (ADR Decision 573). */
	static boolean isAScopeLine(String line) {
		return BELOW_FLOOR_SCOPE.equals(line) || SCREEN_SCOPE.equals(line);
	}

	/** What a below-floor answer's bottom line does not cover, stated under it (ADR Decision 144). */
	static final String BELOW_FLOOR_SCOPE =
			"Interactions the data does not rate, and anything beyond drug interactions, are not covered.";

	/**
	 * {@code ", A, B and C"} — the displays of the orders a below-floor drug is listed against, named (ADR Decision 593) —
	 * or {@code ""} where any of them is an order the module could read no name for, whose stand-in display is its codes
	 * and is counted, never printed (ADR Decision 189).
	 */
	private static String namedOrders(List<String> displays, PatientClinicalContext context) {
		if (displays.isEmpty()) {
			return "";
		}
		for (String display : displays) {
			if (DrugSafetyText.isBlank(display)) {
				return "";
			}
			for (PatientClinicalContext.ActiveDrugOrder order : context == null
					? Collections.<PatientClinicalContext.ActiveDrugOrder> emptyList() : context.getActiveDrugOrders()) {
				if (!order.hasKnownName() && order.getDisplay() != null && order.getDisplay().trim().equals(display.trim())) {
					return "";
				}
			}
		}
		return ", " + joinedAsAList(displays);
	}

	/** {@code items} joined "A", "A and B", "A, B and C". */
	private static String joinedAsAList(List<String> items) {
		StringBuilder joined = new StringBuilder();
		for (int i = 0; i < items.size(); i++) {
			if (i > 0) {
				joined.append(i == items.size() - 1 ? " and " : ", ");
			}
			joined.append(items.get(i));
		}
		return joined.toString();
	}

	/**
	 * The module's answer to a proposal the reference data relates to NONE of her orders, at any rating (issue #592,
	 * ADR Decision 143), or {@code null} where the model answers: <em>"The interaction check relates Mebendazole to
	 * none of this patient's 1 active medication. [n]"</em>, citing the drug's reference record. The model answered
	 * such a proposal "The records do not address Mebendazole.", which reads exactly like a drug the module never
	 * looked up, while the response's own {@code interactionPairs} said the check ran and related nothing.
	 *
	 * <p><b>It is a statement about the CHECK and the one negative ANSWER the module composes.</b> {@link
	 * #answersFromFindings} refuses "no interactions were found" because it is true only of checks that ran over
	 * everything; this sentence claims the interaction check alone, and only where that check did run over her whole
	 * list: an extent stated with {@code found == 0} and an empty {@code belowFloor} — the drug's rows compared against
	 * every substance her orders resolve, at every rating, {@code belowFloorPairs} being the complement of the
	 * above-floor grouping — on a chart read for safety. Since ADR Decision 161 an order the data does not identify no
	 * longer keeps the call: the count is then of the orders it does identify, and the answer's closing line names the
	 * rest as not checked. Never "can be given", never "safe", never a claim that the patient has no interactions. <b>Its
	 * residue</b>: an order resolved to only SOME of its substances (a combination the data files under one
	 * constituent) passes {@code everyActiveOrderResolves}, so its other substances were not compared — ADR Decision
	 * 108's residue. The count is of her active ORDERS, the prescriptions her medication list shows, so a combination
	 * prescription counts once.
	 *
	 * <p>Fail-closed, as {@link #composeFromBelowFloor} is, through the same {@link #proposedDrugsRecord}: one drug,
	 * proposed and not hers, whose reference record is in the chart; her orders resolve at least one substance; and
	 * every one of them has started, since the sentence calls them her active medications. The contraindication arms
	 * are on ({@code contraindicationsChecked}, the injection's {@code ContraindicationReading}), so "no finding"
	 * includes her allergy records. And
	 * the data must speak to the pair in BOTH directions: the proposed drug carries interaction rows of its own —
	 * otherwise the check compared it against nothing (an {@code atc} install carries none, and a drug can carry none
	 * in any source); and no row of her orders' entries names it ({@link DrugSafetyValidator#anyRuleIdentifiesAny}),
	 * because the drug-in-play arm reads the proposed drug's rows alone and a curated file need not file a pair under
	 * both of its drugs.
	 * It cites the drug's record alone: the sentence relates none of her orders, so citing them would put them in the
	 * chips pass's subject matter for a statement about none of them.
	 *
	 * <p>The drug is named by {@link DrugSafetyValidator#interactionSubject} over the rows the record was rendered
	 * for — the row this response names the substance by, which is what {@code SubstanceSubjects.subjectOf} answers
	 * for a chip and for {@link #composeFromBelowFloor}'s lines.
	 */
	private static String composeFromNoPair(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<DrugReference> orderEntries, PairChipExtent extent,
			List<RecordMapping> mappings, Map<DrugReference, SubstanceRendering> matched, PatientClinicalContext context,
			boolean contraindicationsChecked, List<PatientClinicalContext.ActiveDrugOrder> unidentified) {
		return composeFromNoPair(proposes, questionDrugs, herSubstances, orderEntries, extent, mappings, matched, context,
				contraindicationsChecked, unidentified, null);
	}

	/** As above, for a combination the question names as one {@code product} where not null (ADR Decision 304). */
	private static String composeFromNoPair(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<DrugReference> orderEntries, PairChipExtent extent,
			List<RecordMapping> mappings, Map<DrugReference, SubstanceRendering> matched, PatientClinicalContext context,
			boolean contraindicationsChecked, List<PatientClinicalContext.ActiveDrugOrder> unidentified, String product) {
		if (extent == null || extent.getFound() != 0 || extent.getBelowFloor() == null
				|| !extent.getBelowFloor().isEmpty() || herSubstances.isEmpty()) {
			return null;
		}
		// With the contraindication arms off an allergy to the drug proposed raises nothing, so "no finding" no
		// longer says her records were checked — the model, which reads them, answers instead. The injection's own
		// ContraindicationReading, decided once for it, so this answer and its records read the toggles alike.
		if (!contraindicationsChecked) {
			return null;
		}
		// An order scheduled for later is not yet one of her ACTIVE medications: where she has one, the sentence counts her
		// medication orders and says which are scheduled (ADR Decision 310), as Decision 307's answer does.
		int scheduled = 0;
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			scheduled += order.hasStarted() ? 0 : 1;
		}
		List<RecordMapping> records = proposedDrugsRecords(proposes, questionDrugs, herSubstances, mappings, product != null);
		if (records == null) {
			return null;
		}
		RecordMapping record = records.get(0);
		// The proposed drug carries interaction rows, so the check compared it against something; and no row of her
		// orders names it, which the arm — reading the proposed drug's rows alone — does not ask (see the javadoc).
		boolean carriesInteractions = false;
		for (DrugReference row : questionDrugs) {
			carriesInteractions |= !row.getInteractions().isEmpty();
		}
		if (!carriesInteractions || DrugSafetyValidator.anyRuleIdentifiesAny(orderEntries, questionDrugs)) {
			return null;
		}
		DrugReference subject = product != null ? null : subjectOfRecord(record, matched, context);
		if (subject == null && product == null) {
			return null;
		}
		// Her medications are her PRESCRIPTIONS, the list a clinician reads, so a combination prescription is one
		// of them however many substances it resolves to. Each has started (above) and resolves (the caller's
		// branch), so the check compared the drug against what each resolves to — see the javadoc's residue.
		// Beside orders the data does not identify, the count is of those it does: the drug was compared against
		// them and no others, and the closing line names the rest (ADR Decision 161).
		// Repeat orders of one prescription are one medication (ADR Decision 663), the ones the data identifies among them
		// too (ADR Decision 665). Counted so only where every order has started: that clause counts ORDERS, and is left as
		// it was.
		List<PatientClinicalContext.ActiveDrugOrder> identified = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			boolean unread = false;
			for (PatientClinicalContext.ActiveDrugOrder other : unidentified) {
				unread |= other == order;
			}
			if (!unread) {
				identified.add(order);
			}
		}
		int n = scheduled == 0 ? DrugSafetyValidator.prescriptionCount(identified) : identified.size();
		String medications = scheduled > 0
				? (n == 1 ? " medication order" : " medication orders")
						+ (scheduled == n ? (n == 1 ? ", scheduled and not yet started" : ", all scheduled and not yet started")
								: " (" + (scheduled == 1 ? "one" : String.valueOf(scheduled)) + " of them scheduled and not yet started)")
				: n == 1 ? " active medication" : " active medications";
		return "The interaction check relates " + (product != null ? product : subject.displayLabel())
				+ (unidentified.isEmpty() ? " to none of this patient's " + n + medications
						: " to none of the " + n + medications + " the drug data identifies for this patient")
				+ "." + recordMarkers(records);
	}

	/**
	 * Her orders were read and she has active orders, every one of them started, and the drug data identifies none:
	 * nothing of hers resolved to a substance, and each order is one {@code DrugSafetyValidator.unresolvedActiveOrders}
	 * named (ADR Decision 215). Started, because the answer calls them her active medication orders.
	 */
	private static boolean noneOfHerOrdersIdentified(PatientClinicalContext context, int identifiedSubstances,
			int unidentified) {
		return context != null && context.activeDrugOrdersRead() && identifiedSubstances == 0
				&& !context.getActiveDrugOrders().isEmpty() && unidentified == context.getActiveDrugOrders().size()
				&& !DrugSafetyValidator.anyHasNotStarted(context.getActiveDrugOrders());
	}

	/** <em>"The drug data identifies none of this patient's 5 active medication orders, "</em> (ADR Decision 215). */
	private static String noneIdentifiedOpening(PatientClinicalContext context) {
		int n = context.getActiveDrugOrders().size();
		return n == 1 ? "The drug data does not identify this patient's one active medication order, "
				: "The drug data identifies none of this patient's " + n + " active medication orders, ";
	}

	/**
	 * The module's answer to a proposal for a patient whose active orders the drug data identifies NONE of (ADR Decision
	 * 215), or {@code null} where the model answers: <em>"The drug data identifies none of this patient's 5 active
	 * medication orders, so the interaction check had none to relate Rifampicin (rifampin) to. [n]"</em>, citing the drug's
	 * reference record; the closing line Decision 161 adds then names each order as not checked. Between {@link
	 * #composeFromNoActiveOrders}, which needs no order at all, and {@link #composeFromNoPair}, which needs one the data
	 * identifies, a patient on vaccinations alone reached the model, which answered "The records do not address the safety
	 * of giving rifampicin" or recited the dataset's partners for the drug. A statement about the CHECK on the same
	 * conjuncts as theirs — her orders read, the contraindication arms on, one drug proposed whose record is in the chart —
	 * and never "can be given", never "safe".
	 */
	private static String composeFromNoIdentifiedOrders(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<RecordMapping> mappings, Map<DrugReference, SubstanceRendering> matched,
			PatientClinicalContext context, boolean contraindicationsChecked, int unidentified, String product) {
		if (!contraindicationsChecked || !herSubstances.isEmpty()
				|| !noneOfHerOrdersIdentified(context, herSubstances.size(), unidentified)) {
			return null;
		}
		List<RecordMapping> records = proposedDrugsRecords(proposes, questionDrugs, herSubstances, mappings, product != null);
		if (records == null) {
			return null;
		}
		DrugReference subject = product != null ? null : subjectOfRecord(records.get(0), matched, context);
		if (subject == null && product == null) {
			return null;
		}
		return noneIdentifiedOpening(context) + "so the interaction check had none to relate "
				+ (product != null ? product : subject.displayLabel()) + " to." + recordMarkers(records);
	}

	/**
	 * The module's answer to a proposal for a patient with NO active medication orders (ADR Decision 158), or
	 * {@code null} where the model answers: <em>"This patient has no active medication orders, so the interaction check
	 * had none to relate Warfarin to. [n]"</em>, citing the drug's reference record. {@link #composeFromNoPair} declines
	 * there — her orders resolve no substance, and the drug-in-play arm states no extent over an empty list — and the
	 * model, left with the drug's record alone, answered "No — Warfarin has major interactions with ketoprofen,
	 * ketorolac, lepirudin, levofloxacin, and lomefloxacin": the dataset's partners for the drug, rendered under
	 * {@code DATASET_TAIL_LEAD} as not this patient's, read as hers.
	 *
	 * <p>Like {@link #composeFromNoPair} it is a statement about the CHECK — what it had to compare the drug against —
	 * and never "can be given", never "safe". Fail-closed on the same conjuncts: the caller's branch requires no
	 * finding and a chart read for safety, so her orders were READ and none is active, rather than unread; the
	 * contraindication arms are on ({@code contraindicationsChecked}), so "no finding" includes her allergy records; and
	 * {@link #proposedDrugsRecord} requires one drug, proposed, whose reference record is in the chart. The context
	 * must carry no active drug at all — no order, no flattened name, no flattened code — since a context carrying
	 * codes without per-order structure still records medications. Its residue is Decision 143's: a medication the
	 * chart records only as an observation, never as an order, is not one the check reads. It cites the drug's
	 * record alone.
	 */
	private static String composeFromNoActiveOrders(boolean proposes, List<DrugReference> questionDrugs,
			List<RecordMapping> mappings, Map<DrugReference, SubstanceRendering> matched, PatientClinicalContext context,
			boolean contraindicationsChecked, String product) {
		if (!contraindicationsChecked || !context.getActiveDrugOrders().isEmpty()
				|| !context.getActiveDrugNames().isEmpty() || !context.getActiveDrugAtcCodes().isEmpty()) {
			return null;
		}
		List<RecordMapping> records = proposedDrugsRecords(proposes, questionDrugs, Collections.<Object> emptySet(), mappings,
				product != null);
		if (records == null) {
			return null;
		}
		DrugReference subject = product != null ? null : subjectOfRecord(records.get(0), matched, context);
		if (subject == null && product == null) {
			return null;
		}
		return "This patient has no active medication orders, so the interaction check had none to relate "
				+ (product != null ? product : subject.displayLabel()) + " to." + recordMarkers(records);
	}

	/**
	 * The module's answer to a proposal that follows a list of drugs the question says she is on (ADR Decision 149),
	 * or {@code null} where the model answers. <em>"The patient is currently on Lamivudine, Nevirapine, Stavudine, is
	 * it safe to give metformin?"</em>, asked of a chart holding none of the three, was answered by the model <em>"The
	 * records do not address the safety of giving Metformin."</em> — the sentence ADR Decisions 142 and 143 replaced
	 * for a proposal asked alone, and the module answered metformin alone from the rows relating it to her orders.
	 *
	 * <p>It states what {@link #composeFromBelowFloor} or {@link #composeFromNoPair} states for the drug proposed
	 * alone, over the drug-in-play arm's own statement about that drug ({@code PairChipExtent.Sink.statedFor}), then
	 * a line that its check against the listed drugs her orders do not resolve to raised no finding — none where her
	 * orders resolve them all, since the first line already covers her orders — on the lines' second place so that the
	 * below-floor answer's scope still closes what it covers. Never a word on the listed drugs' own findings: they are
	 * not about the drug proposed, and their chips are not published (ADR Decision 148).
	 *
	 * <p>Fail-closed, beyond the two compositions' own gates: the question lists drugs before its proposal
	 * ({@link #listedBeforeTheProposal}) and proposes one substance besides them; the question's own pairs stated
	 * and every one reported ({@code found == reported}), since a pair the cap withheld may be the drug proposed's
	 * and would raise no finding; and the drug-in-play arm's statement about the drug proposed has {@code found == 0}.
	 *
	 * <p>A finding about a drug other than the one proposed ({@code SafetyWarning.isAboutADrugOtherThanTheOneProposed})
	 * is neither stated nor a reason to keep the model call, whatever it withholds (ADR Decision 150): it is about her
	 * listed regimen, and its chip is not published (ADR Decision 148). Where a finding IS about the drug proposed,
	 * {@link #composeListFindings} answers instead, and this method's own line, which says the check raised none, is
	 * never written. A finding that her own orders share a substance is about neither, and is stated after either answer
	 * ({@link #withHerOwnOrdersSharingASubstance}, ADR Decision 165).
	 */
	private static String composeAfterAList(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<DrugReference> orderEntries, List<SafetyWarning> findings,
			List<Integer> findingNumbers, Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords,
			PairChipExtent.Sink pairExtent, List<RecordMapping> mappings, Map<DrugReference, SubstanceRendering> matched,
			PatientClinicalContext context, boolean contraindicationsChecked, List<PatientClinicalContext.ActiveDrugOrder> unidentified,
			Map<Object, List<DrugReference>> stopped) {
		List<DrugReference> listed = listedBeforeTheProposal(question, questionDrugs);
		PairChipExtent questionPairs = pairExtent.stated();
		if (listed.isEmpty() || questionPairs == null || questionPairs.getFound() != questionPairs.getReported()) {
			return null;
		}
		// A finding about a drug other than the one proposed is neither stated nor a reason to keep the model call
		// (ADR Decision 150): it is about her listed regimen, and its chip is not published (ADR Decision 148). Nor is a
		// finding that her own orders share a substance, which is about no drug proposed: it is stated after the answer
		// (ADR Decision 165), as it is for a drug asked alone (ADR Decisions 159, 160).
		List<Integer> aboutTheProposal = new ArrayList<Integer>();
		List<SafetyWarning> herOwnSharing = new ArrayList<SafetyWarning>();
		List<Integer> herOwnSharingNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			if (SafetyWarningReadings.statesOrdersSharingASubstance(findings.get(i))) {
				herOwnSharing.add(findings.get(i));
				herOwnSharingNumbers.add(findingNumbers.get(i));
			} else if (!findings.get(i).isAboutADrugOtherThanTheOneProposed()) {
				aboutTheProposal.add(Integer.valueOf(i));
			}
		}
		Map<Object, List<DrugReference>> listedRows = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference entry : listed) {
			if (!listedRows.containsKey(entry.substanceGroupKey())) {
				listedRows.put(entry.substanceGroupKey(), new ArrayList<DrugReference>());
			}
			listedRows.get(entry.substanceGroupKey()).add(entry);
		}
		List<DrugReference> proposed = new ArrayList<DrugReference>();
		for (DrugReference entry : questionDrugs) {
			if (!listedRows.containsKey(entry.substanceGroupKey())) {
				proposed.add(entry);
			}
		}
		if (proposed.isEmpty()) {
			return null;
		}
		if (!aboutTheProposal.isEmpty()) {
			return withHerOwnOrdersSharingASubstance(composeListFindings(proposed, herSubstances, listedRows, stopped.keySet(),
					findings, aboutTheProposal, findingNumbers, orderRecordNumbers, herOrderRecords, context),
					herOwnSharing, herOwnSharingNumbers, orderRecordNumbers, herOrderRecords);
		}
		PairChipExtent own = pairExtent.statedFor(proposed.get(0).substanceGroupKey());
		if (own == null || own.getFound() != 0) {
			return null;
		}
		String alone = composeFromBelowFloor(true, proposed, herSubstances, own, mappings, context);
		if (alone == null) {
			alone = composeFromNoPair(true, proposed, herSubstances, orderEntries, own, mappings, matched, context,
					contraindicationsChecked, unidentified);
		}
		if (alone == null) {
			return null;
		}
		// Both compositions passed proposedDrugsRecord, so the record is there and the proposed rows one substance.
		DrugReference subject = subjectOfRecord(proposedDrugsRecord(true, proposed, herSubstances, mappings), matched,
				context);
		if (subject == null) {
			return null;
		}
		// A listed drug her orders resolve to is one of her orders, which the first line already checked the drug
		// against; naming it here would state that check twice.
		List<String> names = new ArrayList<String>();
		for (Map.Entry<Object, List<DrugReference>> rows : listedRows.entrySet()) {
			if (!herSubstances.contains(rows.getKey())) {
				names.add(DrugSafetyValidator.interactionSubject(rows.getValue(), context).displayLabel());
			}
		}
		if (!names.isEmpty()) {
			String listLine = "The check of " + subject.displayLabel() + " against " + joinedAsAList(names)
					+ ", also named in the question, raised no finding.";
			int firstLineEnd = alone.indexOf('\n');
			alone = firstLineEnd < 0 ? alone + "\n" + listLine
					: alone.substring(0, firstLineEnd) + "\n" + listLine + alone.substring(firstLineEnd);
		}
		return withHerOwnOrdersSharingASubstance(alone, herOwnSharing, herOwnSharingNumbers, orderRecordNumbers,
				herOrderRecords);
	}

	/**
	 * The module's answer to a proposal after a list whose findings about the drug proposed answer it (ADR Decision
	 * 150), or {@code null} where the model answers. <em>"The patient is currently on Lamivudine / zidovudine,
	 * Efavirenz, Trimethoprim and sulfamethoxazole is it safe to give Fluconazole?"</em> was answered by the model
	 * <em>"Fluconazole can be given, with two cautions"</em>, leaving out the Major the data rates fluconazole with
	 * efavirenz, which her chart does not hold.
	 *
	 * <p>One brief line per finding about the drug proposed ({@link #briefDetail}), strongest first and, within a
	 * strength, those against her own orders before those against a drug the question lists. The lead is the
	 * strongest call a line licenses: Decision 108's "No" where a finding withholds the drug against one of her
	 * orders; <em>"No if the patient is on Efavirenz — this module's drug-safety check found a reason to withhold Fluconazole
	 * against it."</em> where every withholding finding is against a listed drug she does not hold, since her chart
	 * does not say she is on it; else the sentence the drug asked alone opens with, {@link #cautionSummary} (ADR
	 * Decision 561).
	 *
	 * <p>A finding against a listed drug the question says was STOPPED (issue #577) never leads as one against a drug she
	 * may be on: {@link #stoppedSentence} says it applies only if that drug is restarted, in the lead where nothing else
	 * withholds the drug proposed, else on a line of its own. The finding's own line stands either way. Whether her chart
	 * lets the question's word stand is {@link #stoppedAndNotHers}'s to say, and never decided again here.
	 *
	 * <p>Fail-closed: the proposed rows are one substance, not hers; every finding about it is an INTERACTION
	 * stating a proposal clause, and one that withholds is one the data RATES a reason to withhold
	 * ({@link #licensesTheModulesNo}) — a contraindication, an unrated rule or a referent clause keeps the model call,
	 * as Decision 108 has it for a drug asked alone.
	 */
	private static String composeListFindings(List<DrugReference> proposed, Set<Object> herSubstances,
			Map<Object, List<DrugReference>> listedRows, Set<Object> stoppedKeys, List<SafetyWarning> findings,
			List<Integer> aboutTheProposal, List<Integer> findingNumbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, PatientClinicalContext context) {
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : proposed) {
			asked.add(entry.substanceGroupKey());
		}
		if (asked.size() != 1 || !Collections.disjoint(asked, herSubstances)) {
			return null;
		}
		// Per finding: the listed substances it is against that her orders do not resolve to — empty for one against
		// her own orders.
		final Map<Integer, List<Object>> againstListed = new HashMap<Integer, List<Object>>();
		// A contraindication about the drug proposed — her allergy covering it — is stated, and makes no verdict: the lead
		// says what the check found, as for the drug asked alone (ADR Decision 389).
		boolean noVerdict = false;
		// Each clause as the module's own answer reads it: a finding about a listed drug her chart holds only as an ended
		// order carries the strength it rates (ADR Decisions 321, 428).
		for (Integer i : aboutTheProposal) {
			SafetyWarning finding = findings.get(i);
			String clause = moduleClause(finding);
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType()) && !SafetyWarningReadings.subjectRows(finding).isEmpty()
					&& strengthRank(clause) >= 0) {
				noVerdict = true;
				againstListed.put(i, new ArrayList<Object>());
				continue;
			}
			// A chain is a caution, stated as the drug asked alone states it (ADR Decision 559).
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !isAChain(finding)
					|| SafetyWarningReadings.subjectRows(finding).isEmpty()
					|| !(STRENGTH_CAUTION.equals(clause)
							|| STRENGTH_WITHHOLD.equals(clause) && licensesTheModulesNo(finding))) {
				return null;
			}
			List<Object> partners = new ArrayList<Object>();
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				Object key = row.substanceGroupKey();
				if (listedRows.containsKey(key) && !herSubstances.contains(key) && !partners.contains(key)) {
					partners.add(key);
				}
			}
			againstListed.put(i, partners);
		}
		List<Integer> order = new ArrayList<Integer>(aboutTheProposal);
		Collections.sort(order, Comparator.<Integer> comparingInt(i -> strengthRank(moduleClause(findings.get(i))))
				.thenComparingInt(i -> againstListed.get(i).isEmpty() ? 0 : 1));
		boolean withholdsAgainstHerOrders = false;
		List<Object> withholdingListed = new ArrayList<Object>();
		Set<Object> withholdingStopped = new LinkedHashSet<Object>();
		Set<Object> cautionedStopped = new LinkedHashSet<Object>();
		List<SafetyWarning> currentOrdered = new ArrayList<SafetyWarning>();
		List<String> lines = new ArrayList<String>(order.size() + 1);
		// Two findings about one combination order say which of its substances each is about, as the drug asked alone's lines
		// do (ADR Decisions 288, 556): bare, they printed one line twice.
		List<SafetyWarning> ordered = new ArrayList<SafetyWarning>(order.size());
		for (Integer i : order) {
			ordered.add(findings.get(i));
		}
		Map<SafetyWarning, String> substances = interactingSubstancesOfSharedOrders(ordered);
		for (Integer i : order) {
			SafetyWarning finding = findings.get(i);
			List<Object> partners = againstListed.get(i);
			boolean withholds = STRENGTH_WITHHOLD.equals(moduleClause(finding))
					&& SafetyWarning.TYPE_INTERACTION.equals(finding.getType());
			if (!partners.isEmpty() && stoppedKeys.containsAll(partners)) {
				(withholds ? withholdingStopped : cautionedStopped).addAll(partners);
			} else {
				currentOrdered.add(finding);
				if (withholds && partners.isEmpty()) {
					withholdsAgainstHerOrders = true;
				}
				for (Object key : partners) {
					if (withholds && !withholdingListed.contains(key)) {
						withholdingListed.add(key);
					}
				}
			}
			// The one rendering the drug asked alone's lines take, so a finding reads alike after a list (ADR Decision 556).
			lines.add(findingLine(finding, findingNumbers.get(i), orderRecordNumbers, herOrderRecords, true,
					substances.get(finding)));
		}
		// The drug proposed, never the first finding's own subject: a finding about a listed drug her chart holds only as an
		// ended order is stated from that drug (ADR Decision 428).
		String drug = DrugSafetyValidator.interactionSubject(proposed, context).displayLabel();
		// And each listed drug the check raised nothing against, named, so a drug the question lists is never passed over
		// in silence (ADR Decision 389).
		Set<Object> related = new HashSet<Object>();
		for (List<Object> keys : againstListed.values()) {
			related.addAll(keys);
		}
		List<String> nothingAgainst = new ArrayList<String>();
		for (Map.Entry<Object, List<DrugReference>> rows : listedRows.entrySet()) {
			if (!herSubstances.contains(rows.getKey()) && !related.contains(rows.getKey())) {
				nothingAgainst.add(DrugSafetyValidator.interactionSubject(rows.getValue(), context).displayLabel());
			}
		}
		if (!nothingAgainst.isEmpty()) {
			lines.add("The check of " + drug + " against " + joinedAsAList(nothingAgainst)
					+ ", also named in the question, raised no finding.");
		}
		cautionedStopped.removeAll(withholdingStopped);
		String stopped = (stoppedSentence("a reason to withhold ", drug, withholdingStopped, listedRows, context)
				+ stoppedSentence("a caution for ", drug, cautionedStopped, listedRows, context)).trim();
		boolean stoppedLeads = !withholdsAgainstHerOrders && !noVerdict && withholdingListed.isEmpty();
		if (!stopped.isEmpty() && !stoppedLeads) {
			lines.add(stopped);
		}
		if (withholdsAgainstHerOrders) {
			lines.add(0, WITHHOLD_LEAD_OPENING + drug + WITHHOLD_LEAD_CLOSING);
		} else if (noVerdict) {
			lines.add(0, FOUND_LEAD_OPENING + drug + ":");
		} else if (!withholdingListed.isEmpty()) {
			List<String> names = new ArrayList<String>();
			for (Object key : withholdingListed) {
				names.add(DrugSafetyValidator.interactionSubject(listedRows.get(key), context).displayLabel());
			}
			lines.add(0, "No if the patient is on " + joinedAsAlternatives(names) + " — this module's drug-safety check found "
					+ "a reason to withhold " + drug + (names.size() == 1 ? " against it." : " against each."));
		} else if (!stopped.isEmpty()) {
			// One line, so a client showing the lead alone never shows her cautions without the finding on the stopped drug.
			lines.add(0, currentOrdered.isEmpty() ? stopped : cautionSummary(currentOrdered, drug) + " " + stopped);
		} else {
			// The one sentence the drug asked alone opens with, so a client shows it alone and nothing under it says the
			// count again (ADR Decision 561): counted by PAIR (ADR Decisions 545, 548), a chain apart (ADR Decision 559).
			lines.add(0, cautionSummary(ordered, drug));
		}
		return String.join("\n", lines);
	}

	/**
	 * The rows of each listed drug the question says was stopped ({@link #stoppedBeforeTheProposal}, issue #577), by
	 * substance, where her chart lets the question's word stand: her active orders were read, none resolves to the
	 * substance, and no order record not known to have ended names it. Decided here once an injection, and not by the
	 * drug-safety check, which is not told what the question says was stopped (ADR Decision 859).
	 */
	private static Map<Object, List<DrugReference>> stoppedAndNotHers(String question, List<DrugReference> questionDrugs,
			List<DrugReference> orderEntries, List<RecordMapping> chartMappings, PatientClinicalContext context) {
		if (context == null || !context.activeDrugOrdersRead()) {
			return Collections.emptyMap();
		}
		Map<Object, List<DrugReference>> stopped = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference entry : stoppedBeforeTheProposal(question, questionDrugs)) {
			stopped.computeIfAbsent(entry.substanceGroupKey(), substance -> new ArrayList<DrugReference>()).add(entry);
		}
		if (stopped.isEmpty()) {
			return stopped;
		}
		stopped.keySet().removeAll(DrugSafetyValidator.substancesOf(
			orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries));
		for (RecordMapping record : chartMappings) {
			if (record.getText() != null && record.isDrugOrder() && !Boolean.FALSE.equals(record.getOrderActive())) {
				String text = record.getText().toLowerCase(Locale.ROOT);
				stopped.values().removeIf(rows -> rows.stream().anyMatch(row -> row.matchesText(text)));
			}
		}
		return stopped;
	}

	/**
	 * The substances of {@code stopped} that {@code finding} is about, on either side of a pair of drugs the question
	 * names; none for a finding about her current medication, or about an order her chart records as ended, which states
	 * the stronger thing itself (ADR Decision 110).
	 */
	private static List<Object> stoppedDrugsOf(SafetyWarning finding, Map<Object, List<DrugReference>> stopped) {
		List<Object> substances = new ArrayList<Object>();
		if (stopped.isEmpty() || finding.isAboutACurrentMedication() || finding.isAboutAnEndedOrder()) {
			return substances;
		}
		for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
			Object substance = row.substanceGroupKey();
			if (stopped.containsKey(substance) && !substances.contains(substance)) {
				substances.add(substance);
			}
		}
		return substances;
	}

	/** The names of {@code substances}, each as the check names its substance. */
	private static List<String> namesOf(Collection<Object> substances, Map<Object, List<DrugReference>> rows,
			PatientClinicalContext context) {
		List<String> names = new ArrayList<String>();
		for (Object substance : substances) {
			names.add(DrugSafetyValidator.interactionSubject(rows.get(substance), context).displayLabel());
		}
		return names;
	}

	/**
	 * {@link #strengthClause}, or for a finding about {@code stoppedDrugs}, drugs the question says were stopped, the same
	 * strength as holding only if one is restarted. No model reads it, {@link #withoutTheStoppedDrugs} taking the record
	 * out where one answers, so no prompt branch quotes it. It never says "no longer in force", which is what a record of
	 * an ended order says.
	 */
	private static String strengthOnRestart(SafetyWarning finding, List<Object> stoppedDrugs,
			Map<Object, List<DrugReference>> stopped, PatientClinicalContext context) {
		String clause = strengthClause(finding);
		if (stoppedDrugs.isEmpty() || clause.isEmpty()) {
			return clause;
		}
		return (Boolean.TRUE.equals(withholds(clause)) ? " This finding is a reason to withhold" : " This finding is a caution")
				+ " only if " + joinedAsAlternatives(namesOf(stoppedDrugs, stopped, context))
				+ ", which the question says was stopped, is restarted.";
	}

	/**
	 * Takes each finding about a drug the question says was stopped out of {@code mappings} and {@code text}, by the
	 * {@code numbers} its record was given.
	 *
	 * @return what the module states of them after the model's answer, each in its brief detail under the drug that was
	 *         stopped, or {@code null} where there is none
	 */
	private static String withoutTheStoppedDrugs(List<SafetyWarning> findings, List<Integer> numbers,
			Map<Object, List<DrugReference>> stopped, List<RecordMapping> mappings, StringBuilder text,
			PatientClinicalContext context) {
		Map<String, List<String>> found = new LinkedHashMap<String, List<String>>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			List<Object> stoppedDrugs = stoppedDrugsOf(finding, stopped);
			if (stoppedDrugs.isEmpty()) {
				continue;
			}
			for (Iterator<RecordMapping> records = mappings.iterator(); records.hasNext();) {
				RecordMapping record = records.next();
				if (record.getIndex() == numbers.get(i).intValue()) {
					String line = "[" + record.getIndex() + "] " + record.getText() + "\n";
					int at = text.lastIndexOf(line);
					text.delete(at, at + line.length());
					records.remove();
				}
			}
			found.computeIfAbsent(namesOf(stoppedDrugs, stopped, context).get(0), drug -> new ArrayList<String>())
					.add(DrugSafetyText.endSentence(withOrderCounts(briefDetail(finding), finding)));
		}
		List<String> statements = new ArrayList<String>();
		for (Map.Entry<String, List<String>> drug : found.entrySet()) {
			statements.add("The question says " + drug.getKey() + " was stopped. This module's drug-safety check found what "
					+ "follows, which applies only if it is restarted: " + String.join(" ", drug.getValue()));
		}
		return statements.isEmpty() ? null : String.join(" ", statements);
	}


	/**
	 * What the check found of {@code drug} against listed drugs the question says were stopped (issue #577), and that it
	 * applies only if one is restarted, with a space after it; empty where it found nothing. The stop is stated as the
	 * question's word, never as the chart's: "no longer in force" is what a record says.
	 */
	private static String stoppedSentence(String found, String drug, Set<Object> stopped,
			Map<Object, List<DrugReference>> listedRows, PatientClinicalContext context) {
		if (stopped.isEmpty()) {
			return "";
		}
		List<String> names = namesOf(stopped, listedRows, context);
		return "This module's drug-safety check found " + found + drug + " against " + joinedAsAList(names)
				+ (names.size() == 1 ? ", which the question says was stopped: it applies only if " + names.get(0) + " is"
						: ", which the question says were stopped: it applies only if one of them is")
				+ " restarted. ";
	}

	/**
	 * The proposal a question makes after listing medications, where the drug it proposes is ONE substance her orders carry,
	 * or {@code null} for every other question (ADR Decision 556). <em>"The patient is currently on Lamivudine / zidovudine,
	 * Efavirenz, Trimethoprim and sulfamethoxazole is it safe to give Rifampicin?"</em>, asked of a patient on two rifampicin
	 * combinations, put four substances in play, so {@link #aboutHerOwnMedication}, which answers one, declined; {@link
	 * #composeListFindings}, which answers a drug she is not on, declined too; and the model answered "can be given" beside a
	 * Major, never saying she takes it. The list is split off the question by {@link #listedBeforeTheProposal}'s own scan,
	 * and the proposal is the question's own words from where that scan found it — never where folding changed the
	 * question's length, since its position is read in the folded text.
	 */
	private static HerOwnAfterAList herOwnDrugAfterAList(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances) {
		if (questionDrugs == null || questionDrugs.isEmpty()) {
			return null;
		}
		ListedProposal found = listedProposal(question, questionDrugs);
		if (found == null || found.listed.isEmpty() || DrugReference.foldedLower(question).length() != question.length()) {
			return null;
		}
		Set<Object> listed = new HashSet<Object>();
		for (DrugReference entry : found.listed) {
			listed.add(entry.substanceGroupKey());
		}
		List<DrugReference> proposed = new ArrayList<DrugReference>();
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			if (!listed.contains(entry.substanceGroupKey())) {
				proposed.add(entry);
				asked.add(entry.substanceGroupKey());
			}
		}
		return asked.size() == 1 && herSubstances.containsAll(asked)
				? new HerOwnAfterAList(question.substring(found.from), proposed) : null;
	}

	/** {@link #herOwnDrugAfterAList}'s answer: the proposal's own words, and the drug it proposes. */
	private static final class HerOwnAfterAList {

		final String question;

		final List<DrugReference> drugs;

		HerOwnAfterAList(String question, List<DrugReference> drugs) {
			this.question = question;
			this.drugs = drugs;
		}
	}

	/**
	 * {@code answer}, {@link #composeAboutHerOwnMedication}'s statement about a drug she takes asked after a list (ADR
	 * Decision 556), with what the list adds, as {@link #composeListFindings} states it for a drug she is not on: a line for
	 * each finding relating the drug to a listed drug her orders do not resolve to, from either side — <em>"Rifampicin
	 * (rifampin) interacts with Nevirapine, also named in the question — Major."</em>, or <em>"Nevirapine interacts with
	 * active order Rifampin — Major."</em> — strongest first under {@link #LISTED_NOT_HERS_HEADING}, since the lead counts
	 * her other active medications; then that the check raised nothing against each other such listed drug — both before
	 * the answer's scope line, so it still closes what it covers; then, after it, her own orders sharing a substance (ADR
	 * Decision 165). Every other finding about a listed drug stays unstated, as after any list (ADR Decision 150).
	 *
	 * <p>{@code null}, so the model answers, where {@code noFindingLines} and the list would add a finding line (Decision
	 * 204's lead, ADR Decision 557), or where "raised no finding" could be a guess: the question-pair arm's cap
	 * withheld a pair ({@code questionPairs}, Decision 150's guard), or a finding about a listed drug names a partner no arm
	 * resolved to a substance.
	 */
	private static String withWhatTheListAdds(String answer, String question, List<DrugReference> questionDrugs,
			List<DrugReference> proposed, Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			List<Integer> about, PairChipExtent questionPairs, boolean noFindingLines, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, PatientClinicalContext context) {
		if (answer == null) {
			return null;
		}
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : proposed) {
			asked.add(entry.substanceGroupKey());
		}
		Map<Object, List<DrugReference>> notHers = listedNotHers(question, questionDrugs, herSubstances, proposed);
		// A finding the answer already cites is stated: never a second time.
		Set<Integer> cited = ChartSearchAiUtils.citedIndexes(answer);
		List<Integer> againstTheList = new ArrayList<Integer>();
		List<SafetyWarning> sharing = new ArrayList<SafetyWarning>();
		List<Integer> sharingNumbers = new ArrayList<Integer>();
		Set<Object> related = new HashSet<Object>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (about.contains(Integer.valueOf(i)) || cited.contains(numbers.get(i))) {
				continue;
			}
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				sharing.add(finding);
				sharingNumbers.add(numbers.get(i));
				continue;
			}
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				continue;
			}
			// A listed drug and the drug asked, on either side: the question's own pair ("… interacts with Nevirapine, also
			// named in the question"), or the listed drug against her order of the drug asked ("Nevirapine interacts with
			// active order Rifampin"), whose partner's rows say which substance of that order it is.
			Set<Object> sides = new HashSet<Object>();
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				sides.add(row.substanceGroupKey());
			}
			// The question-pair arm puts both drugs on the finding's subject rows and names no partner: both sides are
			// known. A finding about ONE listed drug whose partner no arm resolved to a substance — a class-only
			// relationship, which names no partner at all — may be about the drug asked: which, the module cannot say, so it
			// says nothing rather than "raised no finding".
			boolean aboutAListedDrug = !Collections.disjoint(sides, notHers.keySet());
			if (aboutAListedDrug && sides.size() < 2 && finding.namedPartners().isEmpty()) {
				return null;
			}
			for (String partner : finding.namedPartners()) {
				List<DrugReference> rows = finding.rowsOfPartner(partner);
				if (rows.isEmpty() && aboutAListedDrug) {
					return null;
				}
				for (DrugReference row : rows) {
					sides.add(row.substanceGroupKey());
				}
			}
			Set<Object> listedPartners = new HashSet<Object>(notHers.keySet());
			listedPartners.retainAll(sides);
			if (!Collections.disjoint(sides, asked) && !listedPartners.isEmpty()) {
				// A line with no chip beside it would leave the answer and the chips disagreeing: a finding still stamped as
				// about another drug is one Decision 148 withholds, so the model answers instead.
				if (finding.isAboutADrugOtherThanTheOneProposed() && !finding.isAboutAnotherOfHerMedications()) {
					return null;
				}
				againstTheList.add(Integer.valueOf(i));
				related.addAll(listedPartners);
			}
		}
		// Beneath Decision 204's "no rated reason to change it", a rated finding against a listed drug reads as contradicting
		// it: the model answers instead (ADR Decision 557).
		if (noFindingLines && !againstTheList.isEmpty()) {
			return null;
		}
		final List<SafetyWarning> all = findings;
		Collections.sort(againstTheList, Comparator.<Integer> comparingInt(i -> strengthRank(strengthClause(all.get(i)))));
		List<String> added = new ArrayList<String>();
		for (Integer i : againstTheList) {
			added.add(findingLine(findings.get(i), numbers.get(i), orderRecordNumbers, herOrderRecords, true));
		}
		if (!added.isEmpty()) {
			// Not among the lead's count of her other active medications: a heading of their own.
			added.add(0, LISTED_NOT_HERS_HEADING);
		}
		List<String> nothingAgainst = new ArrayList<String>();
		for (Map.Entry<Object, List<DrugReference>> rows : notHers.entrySet()) {
			if (!related.contains(rows.getKey())) {
				nothingAgainst.add(DrugSafetyValidator.interactionSubject(rows.getValue(), context).displayLabel());
			}
		}
		// A pair the question-pair arm's cap withheld may be one of these, and would raise no finding (ADR Decision 150's
		// guard): then nothing is said to be unrelated, and the model answers.
		if (!nothingAgainst.isEmpty()
				&& (questionPairs == null || questionPairs.getFound() != questionPairs.getReported())) {
			return null;
		}
		if (!nothingAgainst.isEmpty()) {
			added.add("The check of " + DrugSafetyValidator.interactionSubject(proposed, context).displayLabel()
					+ " against " + joinedAsAList(nothingAgainst) + ", also named in the question, raised no finding.");
		}
		List<String> lines = new ArrayList<String>(Arrays.asList(answer.split("\n", -1)));
		int at = lines.size();
		String last = lines.get(lines.size() - 1);
		if (BELOW_FLOOR_SCOPE.equals(last) || SCREEN_SCOPE.equals(last)) {
			at--;
		}
		lines.addAll(at, added);
		return withHerOwnOrdersSharingASubstance(String.join("\n", lines), sharing, sharingNumbers, orderRecordNumbers,
				herOrderRecords);
	}

	/**
	 * The drugs {@code question} lists before {@code proposed} that her orders do not resolve to, each substance's rows in
	 * the order the question lists them — the drugs {@link #withWhatTheListAdds} states the list's findings against.
	 */
	private static Map<Object, List<DrugReference>> listedNotHers(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<DrugReference> proposed) {
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : proposed) {
			asked.add(entry.substanceGroupKey());
		}
		Map<Object, List<DrugReference>> notHers = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference entry : listedBeforeTheProposal(question, questionDrugs)) {
			Object key = entry.substanceGroupKey();
			if (!herSubstances.contains(key) && !asked.contains(key)) {
				if (!notHers.containsKey(key)) {
					notHers.put(key, new ArrayList<DrugReference>());
				}
				notHers.get(key).add(entry);
			}
		}
		return notHers;
	}

	/**
	 * Whether {@code finding} is the list's business rather than the drug asked's, after a list ({@code theListsOwn} the
	 * listed drugs her orders do not resolve to, {@code null} with no list): the drug asked is on neither of its sides, or
	 * a listed drug she is not on is on the other (ADR Decision 557). The first is never stated, as after any list (ADR
	 * Decision 150); the second is {@link #withWhatTheListAdds}' to state. Its sides are its subject rows and the rows its
	 * arm resolved for each partner. A finding with no subject rows is never the list's: the composer's own gate decides
	 * it. One about a listed drug whose partner has no rows makes {@link #withWhatTheListAdds} fail closed.
	 */
	private static boolean isTheListsOwn(SafetyWarning finding, Set<Object> asked, Set<Object> theListsOwn) {
		// A finding with no subject rows cannot be placed: the composer's own gate decides it.
		if (theListsOwn == null || SafetyWarningReadings.statesOrdersSharingASubstance(finding) || SafetyWarningReadings.subjectRows(finding).isEmpty()) {
			return false;
		}
		Set<Object> sides = new HashSet<Object>();
		for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
			sides.add(row.substanceGroupKey());
		}
		for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
			for (DrugReference row : rows) {
				sides.add(row.substanceGroupKey());
			}
		}
		return Collections.disjoint(sides, asked) || !Collections.disjoint(sides, theListsOwn);
	}

	/** {@code orderRecordNumbers}, or her orders' records resolved where no finding indexed them. */
	private static Map<String, Integer> herOwnRecords(Map<String, Integer> orderRecordNumbers,
			DrugOrderRecords findingRecords, List<RecordMapping> mappings, PatientClinicalContext context) {
		return !orderRecordNumbers.isEmpty() ? orderRecordNumbers
				: orderRecordNumbers(findingRecords != null ? findingRecords : new DrugOrderRecords(mappings), context);
	}

	/** What heads the lines {@link #withWhatTheListAdds} states about the drugs a question lists that her orders do not
	 *  resolve to, so they are not read as counted under the lead's count of her other active medications. */
	public static final String LISTED_NOT_HERS_HEADING = "Against the drugs the question names that this patient has no active "
			+ "order for:";

	/** {@code items} joined "A", "A or B", "A, B or C". */
	private static String joinedAsAlternatives(List<String> items) {
		StringBuilder joined = new StringBuilder();
		for (int i = 0; i < items.size(); i++) {
			if (i > 0) {
				joined.append(i == items.size() - 1 ? " or " : ", ");
			}
			joined.append(items.get(i));
		}
		return joined.toString();
	}

	/** What an answer that no order of hers carried the drug does not cover, stated under it (ADR Decision 154). */
	static final String NO_ORDER_EVER_SCOPE = "A drug recorded only in a note, or given outside this chart, is not covered.";

	/**
	 * The module's answer to a question whether she has ever taken one drug that no order of hers, active or ended,
	 * ever carried (ADR Decision 154), or {@code null} where the model answers. <em>"has she ever taken aspirin?"</em>,
	 * asked of Susan, whose chart has never held it, was answered "The records do not address aspirin."
	 *
	 * <p>It states what her orders establish and no more: <em>"This patient's chart records no Mebendazole order,
	 * active or ended."</em>, then {@link #NO_ORDER_EVER_SCOPE}. Only the negative: where an order did carry the drug
	 * the model answers from the order's record, which it cites.
	 *
	 * <p>Fail-closed: the question names ONE substance; her order history was read in full
	 * ({@code activeDrugOrdersRead()} of the history context, which a failed read or an order whose coded drug could
	 * not be read takes off); every order in it resolves to the reference data
	 * ({@link DrugSafetyValidator#everyActiveOrderResolves}, asked of the whole history), since an order it cannot name
	 * may be the drug; none of those orders' substances is the drug's; and no record of the chart built for the
	 * question names the drug ({@link DrugReference#matchesText}) outside the module's own reference material, since
	 * such a record — a note, an observation — may record it given without an order, which the scope line would
	 * otherwise only disclaim. That last reads the chart the question was given, which in query-scoped mode is a slice
	 * and not every record: a note the slice did not carry is not seen, the residue the scope line states.
	 */
	private static String composeNoOrderEver(DrugReferenceService service, List<DrugReference> questionDrugs,
			PatientClinicalContext history,
			List<DrugReference> historyEntries, List<RecordMapping> chartRecords, PatientClinicalContext context) {
		Set<Object> asked = new HashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		if (asked.size() != 1 || history == null || !history.activeDrugOrdersRead()
				|| !DrugSafetyValidator.everyActiveOrderResolves(service, history, historyEntries)) {
			return null;
		}
		String drug = DrugSafetyValidator.interactionSubject(questionDrugs, context).displayLabel();
		if (!Collections.disjoint(asked, DrugSafetyValidator.substancesOf(historyEntries))) {
			return composeOrdersCarrying(service, asked, drug, history, chartRecords);
		}
		for (RecordMapping record : chartRecords) {
			if (ChartSearchAiConstants.REFERENCE_GROUP_REFERENCE.equals(
					ChartSearchAiUtils.referenceGroup(record.getResourceType()))) {
				continue;
			}
			for (DrugReference entry : questionDrugs) {
				if (entry.matchesText(record.getText())) {
					return null;
				}
			}
		}
		return "This patient's chart records no " + drug + " order, active or ended.\n" + NO_ORDER_EVER_SCOPE;
	}

	/**
	 * The module's answer to a question whether she has ever taken a drug that orders of hers DID carry (ADR Decision
	 * 155), or {@code null} where the model answers: <em>"This patient's chart records 1 Metoclopramide order:"</em>, then
	 * one line per order — its display, whether it is in force by the record's own stamp, when it was ordered and, for one
	 * that ended, when — citing the order's chart record. <em>"Has she ever taken Metoclopramide?"</em>, asked of Susan,
	 * who is on it, was answered "Yes — Metoclopramide was ordered on 2026-08-03 [8]", which did not say she still is.
	 *
	 * <p>Which orders carry the drug is asked of each order alone, through {@link DrugReferenceService#findForActiveOrders}
	 * over a context of that one order — the resolution the negative answer's test reads over the whole history — and
	 * never through {@code DrugSafetyValidator.resolvesFrom}, whose name leg is deliberately wider than the candidate set.
	 * Each such order must have a {@code drug_order} record in the question's chart, whose
	 * {@code RecordMapping.getOrderActive()} is not {@code null}: the line states that stamp, its date the record's own
	 * ({@code getDate()}) and its end {@code getOrderStopDate()} — never a reading of the record's text, and never a date
	 * the stamps do not carry.
	 */
	private static String composeOrdersCarrying(DrugReferenceService service, Set<Object> asked, String drug,
			PatientClinicalContext history, List<RecordMapping> chartRecords) {
		List<String> lines = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : history.getActiveDrugOrders()) {
			PatientClinicalContext alone = new PatientClinicalContext(null, null, order.getNames(), order.getAtcCodes(),
					Collections.<String> emptySet(), Collections.<String> emptySet(),
					Collections.singletonList(order));
			if (Collections.disjoint(asked, DrugSafetyValidator.substancesOf(service.findForActiveOrders(alone)))) {
				continue;
			}
			RecordMapping record = null;
			for (RecordMapping candidate : chartRecords) {
				if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_ORDER.equals(candidate.getResourceType())
						&& order.getUuid() != null && order.getUuid().equals(candidate.getResourceUuid())) {
					record = candidate;
					break;
				}
			}
			if (record == null || record.getOrderActive() == null) {
				return null;
			}
			StringBuilder line = new StringBuilder(order.getDisplay()).append(" — ");
			if (record.getOrderActive().booleanValue()) {
				line.append("active");
			} else {
				line.append(record.getOrderStopDate() == null ? "no longer active"
						: "ended " + isoDay(record.getOrderStopDate()));
			}
			if (record.getDate() != null) {
				line.append(", ordered ").append(isoDay(record.getDate()));
			}
			lines.add(line.append(". [").append(record.getIndex()).append("]").toString());
		}
		if (lines.isEmpty()) {
			return null;
		}
		return "This patient's chart records " + lines.size() + " " + drug + (lines.size() == 1 ? " order:" : " orders:")
				+ "\n" + String.join("\n", lines);
	}

	/** {@code date} as the calendar day the chart states it on, {@code yyyy-MM-dd} in the server's zone. */
	private static String isoDay(java.util.Date date) {
		return DateFormatUtil.formatDate(date);
	}

	/** The row the response names the substance of {@code record} by — {@link DrugSafetyValidator#interactionSubject}
	 *  over the rows the record was rendered for — or {@code null} where no rendering is that record's. */
	private static DrugReference subjectOfRecord(RecordMapping record, Map<DrugReference, SubstanceRendering> matched,
			PatientClinicalContext context) {
		for (Map.Entry<DrugReference, SubstanceRendering> rendered : matched.entrySet()) {
			if (rendered.getKey().getId() != null && rendered.getKey().getId().equals(record.getResourceUuid())) {
				return DrugSafetyValidator.interactionSubject(rendered.getValue().rows, context);
			}
		}
		return null;
	}

	/**
	 * The drug-reference record of the one drug {@code questionDrugs} resolve, or {@code null} — the gate the two
	 * compositions of a proposal that raised no finding share ({@link #composeFromBelowFloor}, {@link
	 * #composeFromNoPair}): the drugs are ONE substance, not one of hers ({@code herSubstances}), and the question
	 * proposes it ({@code proposes}: {@link #questionProposes}, or the proposal after a list that {@link
	 * #composeAfterAList} hands its drug alone); and that drug's own reference record is in the chart, which the
	 * answer cites.
	 */
	private static RecordMapping proposedDrugsRecord(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<RecordMapping> mappings) {
		List<RecordMapping> records = proposedDrugsRecords(proposes, questionDrugs, herSubstances, mappings, false);
		return records == null ? null : records.get(0);
	}

	/**
	 * As {@link #proposedDrugsRecord}, and for a combination the question names as ONE product ({@code oneProduct}, ADR
	 * Decision 304) each of its substances' records, in the order the question's drugs list them — every one in the
	 * chart, none of them hers — or {@code null}.
	 */
	private static List<RecordMapping> proposedDrugsRecords(boolean proposes, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<RecordMapping> mappings, boolean oneProduct) {
		Set<Object> asked = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		if (asked.isEmpty() || asked.size() != 1 && !oneProduct || !Collections.disjoint(asked, herSubstances) || !proposes) {
			return null;
		}
		List<RecordMapping> records = new ArrayList<RecordMapping>();
		for (Object substance : asked) {
			List<DrugReference> ofIt = new ArrayList<DrugReference>();
			for (DrugReference entry : questionDrugs) {
				if (entry.substanceGroupKey().equals(substance)) {
					ofIt.add(entry);
				}
			}
			RecordMapping found = null;
			List<String> rows = rowIds(ofIt);
			for (RecordMapping mapping : mappings) {
				if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(mapping.getResourceType())
						&& rows.contains(mapping.getResourceUuid())) {
					found = mapping;
					break;
				}
			}
			if (found == null) {
				return null;
			}
			records.add(found);
		}
		return records;
	}

	/**
	 * Whether this injection's findings answer the question, so that no model need restate them —
	 * issue <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/469">#469</a>, ADR
	 * Decision 108. Asked once per injection, off the resolutions this pass already holds.
	 *
	 * <p><b>The module answers only with what a finding POSITIVELY states, and never with a clearance
	 * or a negative.</b> "Can be given", or "no interactions were found", is true only if every arm ran
	 * over a chart that was read in full and could resolve every record in it, which nothing here can
	 * establish — an unread allergy list, an allergen recorded as a class or a brand the data does not
	 * carry, a switched-off arm each made such an answer false, and each was found one after another.
	 * So those questions keep the model call. The one negative answer the module composes is not this method's:
	 * {@link #composeFromNoPair} states what the INTERACTION check established where it related the proposed
	 * drug to none of her orders (issue #592, ADR Decision 143) — a claim about that check alone — and
	 * {@link #composeFromNoActiveOrders} states that it had nothing to compare the drug against, for a patient
	 * with no active medication orders (ADR Decision 158).
	 *
	 * <p><b>And the "No" is licensed by an INTERACTION, never by a contraindication.</b> An interaction
	 * finding is a relationship the dataset RATES between two substances this module resolved; a
	 * contraindication finding is a curated rule's token matched against her records' free text, under a
	 * note the rule's author wrote. Review drove three false categorical "No"s through contraindications
	 * in turn — a token inside a longer word ({@code opium} in {@code Tiotropium}, flagged uncorroborated),
	 * a class token doing the same without the flag ({@code egg} in {@code Eggplant}), and a note reading
	 * "dose adjustment required" under the lead's earlier wording, "should not be given". A contraindication a question also raised
	 * is still stated as a line of the answer; it does not decide the answer. The shapes answered are three:
	 * <ul>
	 * <li>A question PROPOSING one drug she is not already taking, admitted by
	 *     {@code QueryScopeRouter.asksWhetherToGiveADrug} with the drug's own name marked, where an
	 *     interaction the data rates as a reason to withhold it relates it to one of her orders
	 *     ({@link #STRENGTH_WITHHOLD} — the proposal clause, which only the drug-in-play arm states
	 *     before there is an answer, and still the one it states for a drug her chart holds only as
	 *     an ended order, since this question proposes it — issue #472). Not already taking it, because the "No" composed here refuses a
	 *     PROPOSAL, and for a drug she does take the drug-in-play arm states the current-medication
	 *     clause instead (issue #402, ADR Decision 123) — asked of {@code herSubstances}, the
	 *     substances this pass resolved her orders to. That is wider than the arm's referent, which keeps
	 *     the proposal clause for a drug her orders resolve to without establishing she takes it, and for
	 *     one a question may be proposing in a presentation she does not take; the model answers such a
	 *     question, as it did before issue #402.</li>
 * <li>The same proposal where every finding is an interaction CAUTION about that drug
 *     ({@link #cautionsOnlyAbout}, ADR Decision 140), answered under {@link #cautionSummary} with each finding
 *     briefly. That is not the clearance this method refuses: it never says the drug can be given, nor that
 *     nothing else was found.</li>
	 * <li>A request to screen her own medications against each other, admitted by
	 *     {@code QueryScopeRouter.asksOnlyToScreenHerMedications}, naming no drug the dataset resolved,
	 *     where the screen related at least one pair: an INTERACTION finding, since a medication
	 *     question also raises the order-driven arm's allergy finding and an answer of that alone says
	 *     nothing of what the screen found — and not the finding that two of her orders share a
	 *     substance ({@code SafetyWarning.statesOrdersSharingASubstance}, issue #477), which relates no
	 *     pair either.</li>
	 * </ul>
	 *
	 * <p>All need {@code chartRead}: the chart-read verdict this pass stamped. An order read and written under a name
	 * the data does not carry (a warfarin brand it lacks, a vaccine, infant formula) leaves "not already taking"
	 * unanswerable — the module cannot tell her "Marevan" is the warfarin proposed — and a screen with only part of
	 * her list to relate. Until ADR Decision 161 that kept the model call, and the model, left with the same chart,
	 * answered worse; now the answer closes by naming each such order as not checked
	 * ({@link #unidentifiedOrdersLine}). An order resolved to only SOME of its substances — a combination the data
	 * files under one constituent — passes, with the rest unseen; ADR Decision 108 names that residue.
	 */
	private static boolean answersFromFindings(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, boolean chartRead) {
		if (!chartRead) {
			return false;
		}
		if (questionDrugs.isEmpty()) {
			if (!QueryScopeRouter.asksOnlyToScreenHerMedications(question)) {
				return false;
			}
			for (SafetyWarning finding : findings) {
				// A PAIR the screen related — see this method's javadoc (issue #477).
				if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
						&& !SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
					return true;
				}
			}
			return false;
		}
		Set<Object> asked = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		// One substance, or one combination product written as one name (ADR Decision 217); two drugs named apart keep
		// the model call, each needing its own answer.
		// A drug the question names as hers but she is not on is answered as whether it interacts with her medications,
		// after saying she is not on it (ADR Decision 260); so is whether she is on one she is not, under a lead saying
		// neither "Yes" nor "No" (ADR Decision 287).
		if (asked.size() != 1 && !namesOneProduct(question, questionDrugs) || !Collections.disjoint(asked, herSubstances)
				|| !proposesADrugNotHers(question, questionDrugs, herSubstances) && !asksWhetherItInteracts(question, questionDrugs)
						&& !QueryScopeRouter.asksAboutADrugNamedAsHers(wordsBesideItsNames(question, questionDrugs))
						&& !asksWhetherSheIsOnIt(question, questionDrugs)) {
			return false;
		}
		for (SafetyWarning finding : findings) {
			// An INTERACTION the data RATES a reason to withhold — never an unrated rule, nor a class
			// relationship folded onto a lower-rated row, both of which withhold only because they are
			// not cautions. It is about the drug proposed and not one of her own: the screening arm
			// stands down for a question that resolved a drug, and the drug-in-play arm's finding about
			// two of her own orders (issue #477) is unrated, so this test refuses it. Not a
			// contraindication: see this method's javadoc.
			if (licensesTheModulesNo(finding)) {
				return true;
			}
		}
		// A question whose "No" would read backwards, about a drug an interaction withholds without a rating — a drug group
		// folded onto a lower-rated rule — is answered with what the check found and no verdict (ADR Decision 257). A
		// proposal's "No" stays the model's, resting on a rated reason alone, as above.
		if (Lead.of(question, questionDrugs) == Lead.NOT_GIVE
				&& withholdsWithoutARating(asked, notHerOwnOrdersSharingASubstance(findings))) {
			return true;
		}
		// A proposal whose findings make no verdict — a contraindication among them, none a rated reason to withhold — is
		// answered with what the check found and no verdict (ADR Decision 311): the model invented severities for them.
		// Whether it interacts with her medications likewise, answered "Yes" and no reason to withhold claimed (ADR
		// Decision 314). And a question whose "No" would read backwards, which no verdict suits best (ADR Decision 351).
		Lead lead = Lead.of(question, questionDrugs);
		if ((lead == Lead.GIVE || lead == Lead.INTERACTS || lead == Lead.NOT_GIVE)
				&& noVerdictAbout(asked, notHerOwnOrdersSharingASubstance(findings))) {
			return true;
		}
		// Or every finding is an interaction caution about the drug proposed (ADR Decision 140), answered with
		// the cautions and never a clearance — see cautionsOnlyAbout. A finding that her own orders share a
		// substance is about neither the drug nor a pair, so it is set aside here as it is where no finding was
		// raised (ADR Decisions 159, 160), and stated after the cautions by composeFromFindings.
		return cautionsOnlyAbout(asked, notHerOwnOrdersSharingASubstance(findings));
	}

	/** Whether any of {@code findings} {@link #licensesTheModulesNo}. */
	private static boolean anyLicensesTheModulesNo(List<SafetyWarning> findings) {
		for (SafetyWarning finding : findings) {
			if (licensesTheModulesNo(finding)) {
				return true;
			}
		}
		return false;
	}

	/** Whether the loaded dataset publishes a dose ceiling a stated dose could be weighed against — or this pass cannot say,
	 *  which keeps the model call (ADR Decision 322). */
	private boolean aDoseCanBeWeighed() {
		DrugReferenceLoad.Coverage ceilings = drugSafetyValidator == null ? null : drugSafetyValidator.doseCeilingCoverage();
		return ceilings == null || ceilings == DrugReferenceLoad.Coverage.PUBLISHED;
	}

	/**
	 * Whether {@code findings} are about the substance {@code asked} names — interactions and contraindications, at least
	 * one stating {@link #STRENGTH_WITHHOLD}: a contraindication (ADR Decision 311), or an interaction folded with a shared
	 * class that no rating makes a reason to withhold (ADR Decision 312) — none of them {@link #licensesTheModulesNo}, none
	 * about a medication she already takes: a proposal the module answers with what its check found and no verdict.
	 * Fail-closed: any other type or subject keeps the model call.
	 */
	private static boolean noVerdictAbout(Set<Object> asked, List<SafetyWarning> findings) {
		boolean withholds = false;
		for (SafetyWarning finding : findings) {
			boolean interaction = SafetyWarning.TYPE_INTERACTION.equals(finding.getType());
			boolean contra = SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType());
			if (!interaction && !contra || licensesTheModulesNo(finding) || finding.isAboutACurrentMedication()
					|| SafetyWarningReadings.subjectRows(finding).isEmpty()) {
				return false;
			}
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				if (!asked.contains(row.substanceGroupKey())) {
					return false;
				}
			}
			withholds |= STRENGTH_WITHHOLD.equals(moduleClause(finding));
		}
		return withholds;
	}

	/**
	 * Whether {@code findings} are interactions about the substance {@code asked} names, each stating {@link
	 * #STRENGTH_WITHHOLD} or {@link #STRENGTH_CAUTION}, with at least one withholding though none {@link
	 * #licensesTheModulesNo} — a reason to withhold no rating makes, such as a drug group folded onto a Moderate rule (ADR
	 * Decision 257). Fail-closed as {@link #cautionsOnlyAbout} is: any other type, clause or drug keeps the model call.
	 */
	private static boolean withholdsWithoutARating(Set<Object> asked, List<SafetyWarning> findings) {
		boolean withholds = false;
		for (SafetyWarning finding : findings) {
			String clause = moduleClause(finding);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) || licensesTheModulesNo(finding)
					|| !STRENGTH_WITHHOLD.equals(clause) && !STRENGTH_CAUTION.equals(clause) || SafetyWarningReadings.subjectRows(finding).isEmpty()) {
				return false;
			}
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				if (!asked.contains(row.substanceGroupKey())) {
					return false;
				}
			}
			withholds |= STRENGTH_WITHHOLD.equals(clause);
		}
		return withholds;
	}

	/**
	 * Whether {@code findings} are all PROPOSAL cautions about the substance {@code asked} names —
	 * each an INTERACTION or a condition-mediated chain ({@link #isAChain}, ADR Decision 559) stating {@link
	 * #STRENGTH_CAUTION}, each with subject rows of that substance alone (ADR Decision 140). Fail-closed both ways: any
	 * finding of another type (a contraindication), stating another clause (a withholding interaction, a
	 * current-medication or ended-order referent) or about another drug keeps the model call, so {@link
	 * #cautionSummary}, which counts its lines as interaction cautions and chains about that drug, is true of every line
	 * under it.
	 *
	 * <p><b>The two subject-row conditions are defensive and nothing pins them</b>: no finding a single-drug
	 * proposal raises today states a caution clause without subject rows of the drug proposed, so deleting
	 * either leaves the suite green (ADR Decision 140 records the probe). The caution clause is pinned, and so is the
	 * chain's admission ({@code ConditionMediatedComposedAnswerTest}, ADR Decision 559); what dropping the type test
	 * altogether reddens is not recorded.
	 */
	private static boolean cautionsOnlyAbout(Set<Object> asked, List<SafetyWarning> findings) {
		if (findings.isEmpty()) {
			return false;
		}
		for (SafetyWarning finding : findings) {
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !isAChain(finding)
					|| !STRENGTH_CAUTION.equals(moduleClause(finding)) || SafetyWarningReadings.subjectRows(finding).isEmpty()) {
				return false;
			}
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				if (!asked.contains(row.substanceGroupKey())) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * The drug and orders of every finding saying a drug the question proposes is already in her active
	 * orders ({@code SafetyWarning.statesAProposedDrugIsAlreadyOrdered()}), in finding order — what
	 * {@link PatientChart#getDrugsAlreadyOrdered()} states (issue #548). Each is the finding's own
	 * {@code SafetyWarning.alreadyOrdered()}, written where its sentence is.
	 */
	private static List<AlreadyOrderedDrug> drugsAlreadyOrdered(List<SafetyWarning> findings) {
		List<AlreadyOrderedDrug> drugs = new ArrayList<AlreadyOrderedDrug>();
		for (SafetyWarning finding : findings) {
			if (SafetyWarningReadings.statesAProposedDrugIsAlreadyOrdered(finding)) {
				drugs.add(SafetyWarningReadings.alreadyOrdered(finding));
			}
		}
		return drugs;
	}

	/**
	 * Whether {@code finding} is one that licenses the module's "No" — an INTERACTION the data RATES a
	 * reason to withhold. One spelling for its two readers, which must not disagree: {@link
	 * #answersFromFindings} admits a proposal only where some finding answers it, and {@link
	 * #composeFromFindings} puts such a finding under the lead, so the sentence read as the reason for
	 * the "No" is always one that licensed it (issue #469).
	 */
	private static boolean licensesTheModulesNo(SafetyWarning finding) {
		return SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
				&& DrugSafetyValidator.ratedAReasonToWithhold(finding.getSeverity());
	}

	/**
	 * Whether {@code question} asks whether to GIVE the drug it names — {@code
	 * QueryScopeRouter.asksWhetherToGiveADrug} over the question's words with its own names marked. One
	 * spelling for its callers, which must not disagree: {@link #answersFromFindings} admits a
	 * proposal by it (issue #469), and {@code DrugSafetyValidator}'s ended-order holder keeps a proposed
	 * drug a proposal by it (issue #472), so a question the module answers from its findings is one
	 * whose drug is never re-referred — and that validator's {@code proposedByTheRequest} keeps a drug
	 * she holds only as orders that have not started a proposal by it (issue #553), and
	 * {@code DrugSafetyValidator.validate} reads it to say that a drug proposed is already in her orders
	 * (issue #548, ADR Decision 129).
	 */
	static boolean questionProposes(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksWhetherToGiveADrug(wordsBesideItsNames(question, questionDrugs));
	}

	/**
	 * Whether {@code question} asks whether a combination it names as one product, some but not all of whose substances are
	 * {@code herSubstances}, is safe with her medications, not naming it as hers (ADR Decision 421): of a product she is not wholly on that asks
	 * what a proposal asks, as of a drug she is not on (ADR Decision 299); of her own it asks about her medication (ADR
	 * Decision 202).
	 */
	static boolean proposesAProductPartlyHers(String question, List<DrugReference> questionDrugs, Set<?> herSubstances,
			PatientClinicalContext context) {
		return DrugSafetyValidator.isPartlyHers(productAskedSafeWithHerMedications(question, questionDrugs, context),
			herSubstances);
	}

	/**
	 * The substances of the combination {@code question} names as one product and asks is safe with her medications,
	 * where it does not name it as hers; null otherwise. The half of {@link #proposesAProductPartlyHers} that reads the
	 * question, which the drug-safety check takes as a request's answer (ADR Decision 826) and compares with her orders
	 * itself.
	 */
	static Set<Object> productAskedSafeWithHerMedications(String question, List<DrugReference> questionDrugs,
			PatientClinicalContext context) {
		if (combinationAskedAbout(question, questionDrugs, context) == null
				|| !QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		AskedDrug product = askedDrugs(question, questionDrugs, context, false).get(0);
		// Not one named as hers, which asks of an order of it (ADR Decision 377).
		return namedAsHers(question, product) ? null : Collections.unmodifiableSet(product.substances);
	}

	/**
	 * {@link #questionProposes}, or a question whether a drug none of {@code herSubstances} is is safe with her medications
	 * (ADR Decision 299): of a drug she is not on, that asks what a proposal asks. Of her own drug it asks about her
	 * medication (ADR Decision 202), so it is no proposal there, and {@link #questionProposes}'s other readers never see it.
	 */
	static boolean proposesADrugNotHers(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances) {
		if (questionProposes(question, questionDrugs)) {
			return true;
		}
		if (questionDrugs.isEmpty()
				|| !QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(question, questionDrugs))) {
			return false;
		}
		for (DrugReference entry : questionDrugs) {
			if (herSubstances.contains(entry.substanceGroupKey())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The question's words with every place it NAMES one of {@code entries} marked
	 * {@code QueryScopeRouter.DRUG_NAME} — the spans
	 * {@link DrugReference#namedOccurrences} reports, the one accessor for WHERE a prose match sits, so
	 * the words marked are exactly the name the question wrote and never another alias's words
	 * ("Aleve Arthritis Pain" is one of diclofenac's names, and removing its words from any diclofenac
	 * question once admitted "… for her arthritis pain").
	 */
	static List<String> wordsBesideItsNames(String question, List<DrugReference> entries) {
		String folded = DrugReference.foldedLower(question);
		return markedWordsFrom(folded, namedCharacters(folded, entries), 0);
	}

	/** Where {@code folded}, a question, names {@code entry}: by its own names ({@link DrugReference#namedOccurrences}),
	 *  and by a word only a question names it by ({@link QuestionSubstanceTerms}, ADR Decision 268) — so "alcohol" is
	 *  marked where the question resolved Ethanol from it. Each as a {@code {start, end}} span, the form
	 *  {@code QuestionSubstanceTerms.spansNaming} gives, so that a question's words build none of the side's
	 *  occurrences (ADR Decision 847). */
	static List<int[]> occurrencesInTheQuestion(DrugReference entry, String folded) {
		List<int[]> all = new ArrayList<int[]>();
		for (DrugReference.NamedOccurrence own : entry.namedOccurrences(folded, 0)) {
			all.add(new int[] { own.getStart(), own.getEnd() });
		}
		all.addAll(QuestionSubstanceTerms.spansNaming(folded, entry.getName()));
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
	static final class AskedDrug {

		final Set<Object> substances;

		final List<DrugReference> rows;

		final DrugReference row;

		final String label;

		/** Where the question names it, in the folded question: a mark's span, or -1 where it names it nowhere. */
		final int start;

		/** The question's own words for it, or {@code null} where it names it nowhere. */
		final String written;

		AskedDrug(Set<Object> substances, List<DrugReference> rows, DrugReference row, String label, int start,
				String written) {
			this.substances = substances;
			this.rows = rows;
			this.row = row;
			this.label = label;
			this.start = start;
			this.written = written;
		}

		boolean isHers(Set<Object> herSubstances) {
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
	static List<AskedDrug> askedDrugs(String question, List<DrugReference> questionDrugs, PatientClinicalContext context,
			boolean namedOnly) {
		String folded = DrugReference.foldedLower(question);
		boolean[] joined = joinedNames(folded, namedCharacters(folded, questionDrugs), 0);
		final Map<Object, Integer> first = new HashMap<Object, Integer>();
		Map<Object, List<DrugReference>> rows = new LinkedHashMap<Object, List<DrugReference>>();
		for (DrugReference entry : questionDrugs) {
			Object substance = entry.substanceGroupKey();
			rows.computeIfAbsent(substance, k -> new ArrayList<DrugReference>()).add(entry);
			for (int[] occurrence : occurrencesInTheQuestion(entry, folded)) {
				Integer seen = first.get(substance);
				if (seen == null || occurrence[0] < seen) {
					first.put(substance, occurrence[0]);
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
	private static boolean namedAsHers(String question, AskedDrug drug) {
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

	/** Whether {@code question} names {@code drug} as hers and she takes none of it: what the clinician believes she takes,
	 *  never a drug proposed (ADR Decision 655). */
	private static boolean believedHers(String question, AskedDrug drug, Set<Object> herSubstances) {
		return namedAsHers(question, drug) && Collections.disjoint(drug.substances, herSubstances);
	}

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
	private static boolean[] namedCharacters(String folded, List<DrugReference> entries) {
		boolean[] named = new boolean[folded.length()];
		for (DrugReference entry : entries) {
			for (int[] occurrence : occurrencesInTheQuestion(entry, folded)) {
				int start = occurrence[0];
				// A one-letter chemical prefix joined by a hyphen is part of the name — "N-acetylcysteine" (ADR Decision
				// 317): left a word of its own, it fitted no question shape.
				if (start >= 2 && folded.charAt(start - 1) == '-' && Character.isLetter(folded.charAt(start - 2))
						&& (start == 2 || !Character.isLetterOrDigit(folded.charAt(start - 3)))) {
					start -= 2;
				}
				for (int k = start; k < occurrence[1]; k++) {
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

	/** What may stand between two names of one product's written name: a hyphen, a dash or a slash, spaced or not. */
	private static final String JOINING_A_PRODUCTS_NAMES = " -/\u2013&";

	/** A word joined by "&" to a product's written name, which the data does not recognise — "eucalyptus" of "eucalyptus &
	 *  diphenhydramine & phenylephrine": part of that name, never a drug of its own (ADR Decision 373). */
	private static final Pattern WORD_JOINED_BY_AN_AMPERSAND = Pattern.compile("(\\p{L}{3,})\\s*&\\s*$");

	/** What the answer says of such a word (ADR Decision 373): it was not checked. */
	static String notCheckedInTheProduct(String word) {
		return "Not checked: \"" + word + "\", in the product the question names, is not a drug name the interaction data "
				+ "recognises.";
	}

	/** The words {@link #joinedNames} took into a product's name that no drug answers (ADR Decision 373), in the
	 *  question's order. */
	static List<String> unrecognisedWordsInAProduct(String question, List<DrugReference> entries) {
		List<String> words = new ArrayList<String>();
		if (question == null || entries == null || entries.isEmpty()) {
			return words;
		}
		String folded = DrugReference.foldedLower(question);
		boolean[] named = namedCharacters(folded, entries);
		for (int k = 0; k < folded.length(); k++) {
			if (!named[k] || k > 0 && named[k - 1]) {
				continue;
			}
			// Leftward from the start of each name, every word "&" joins to it that is no name itself.
			List<String> before = new ArrayList<String>();
			int start = k;
			Matcher m = WORD_JOINED_BY_AN_AMPERSAND.matcher(folded.substring(0, start));
			while (m.find() && !named[m.start(1)]) {
				before.add(0, m.group(1));
				start = m.start(1);
				m = WORD_JOINED_BY_AN_AMPERSAND.matcher(folded.substring(0, start));
			}
			for (String word : before) {
				if (!words.contains(word)) {
					words.add(word);
				}
			}
		}
		return words;
	}

	/**
	 * Whether {@code question} names its drugs as ONE written name — a single drug, or one combination product whose
	 * substances are joined by a hyphen or a slash (ADR Decision 217) — as {@link #wordsBesideItsNames} marks it.
	 */
	static boolean namesOneProduct(String question, List<DrugReference> questionDrugs) {
		return !questionDrugs.isEmpty()
				&& Collections.frequency(wordsBesideItsNames(question, questionDrugs), QueryScopeRouter.DRUG_NAME) == 1;
	}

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
	static List<DrugReference> listedBeforeTheProposal(String question, List<DrugReference> questionDrugs) {
		ListedProposal found = listedProposal(question, questionDrugs);
		return found == null ? Collections.<DrugReference> emptyList() : found.listed;
	}

	/** What may follow a stop statement and leave it one: when, or why. A CLOSED list, so <em>"stopped smoking"</em> and
	 *  <em>"stopped for two days"</em> state no stop of the drug (issue #577). */
	private static final String STOP_TAIL = "(?:\\s+(?:today|yesterday|recently|already|now|earlier"
			+ "|last\\s+(?:night|week|month|year)|(?:in|since)\\s+(?:\\d{4}|[a-z]+(?:\\s+\\d{4})?)"
			+ "|(?:\\d+|an?|one|two|three|four|five|six|several|a\\s+few)\\s+(?:day|week|month|year)s?\\s+ago"
			+ "|(?:due\\s+to|because\\s+of|owing\\s+to)\\s+[^,;.:?]+))*";

	/** What closes a stop statement: punctuation, or the end of the words before the proposal. */
	private static final String STOP_END = "\\s*(?:\\)|(?=[,;.:])|(?:(?:and|so)\\s*)?$)";

	private static final String STOP_VERB = "(?:stopped|discontinued|ceased)";

	/** The words after a drug's name that say it was stopped: <em>"but it was stopped"</em>, <em>"(discontinued)"</em>,
	 *  <em>", which she stopped last month"</em>. */
	private static final Pattern STOPPED_AFTER_DRUG = Pattern.compile("^\\s*[,(]?\\s*"
			+ "(?:(?:but|which|that|and|though|although)\\s+)?"
			+ "(?:(?:(?:it|this|that|the\\s+(?:drug|medication|medicine|order|prescription))\\s+)?"
			+ "(?:(?:was|is|got|has\\s+been|had\\s+been|has\\s+since\\s+been)\\s+)?"
			+ "(?:(?:already|previously|recently|since|just|now|later|then)\\s+)?" + STOP_VERB
			+ "|" + STOP_VERB + "\\s+(?:taking\\s+)?it"
			+ "|(?:(?:she|he|they)\\s+)?(?:(?:was|has\\s+been|had\\s+been)\\s+taken|came)\\s+off\\s+it"
			+ "|(?:she|he|they|the\\s+patient)\\s+(?:(?:has|had|have)\\s+)?(?:(?:already|since|recently)\\s+)?" + STOP_VERB
			+ "(?:\\s+(?:taking\\s+)?it)?)" + STOP_TAIL + STOP_END);

	/** The words right before a drug's name that say it was stopped: <em>"has stopped taking"</em>, <em>"is no longer
	 *  on"</em>. */
	private static final Pattern STOPPED_BEFORE_DRUG = Pattern.compile("(?:^|\\s)(?:" + STOP_VERB
			+ "|came\\s+off|(?:is|was|has\\s+been)\\s+(?:(?:already|now)\\s+)?(?:taken\\s+)?off"
			+ "|no\\s+longer\\s+(?:on|taking|receiving|using))"
			+ "(?:\\s+(?:taking|using|receiving|the|her|his|their))*\\s+$");

	/** What may follow a drug {@link #STOPPED_BEFORE_DRUG} says was stopped. */
	private static final Pattern AFTER_A_STOPPED_DRUG = Pattern.compile("^" + STOP_TAIL + STOP_END);

	/** Words that take a stop statement back or leave it unmade: a negation, a condition, a plan, a near miss. */
	private static final Pattern STOP_NOT_STATED = Pattern.compile(
			"\\b(?:if|whether|unless|in\\s+case|assum\\w+|suppos\\w+|before|until|would|could|might|may|will|should|shall"
					+ "|plan\\w*|going\\s+to|needs?\\s+to|to\\s+be|wants?\\s+to|consider\\w*|almost|nearly|temporarily|briefly"
					+ "|not|never|cannot|without)\\b|n't\\b|\\bno\\b(?!\\s+longer\\b)");

	/** The words before the proposal, closed by punctuation. */
	private static final Pattern ASKED_ON_ITS_OWN = Pattern.compile("[,;.:)]\\s*(?:(?:and|so|now)\\s+)?$");

	private static final String ASKING_WORD = "(?:is|are|can|could|should|may|might|would|will|shall|do|does)\\b";

	/** A proposal opening with its own asking word. The scan for the proposal takes the EARLIEST word that fits, so one
	 *  that asks later than it opens can have taken the end of the stop statement with it: <em>"stopped | for two days, is
	 *  it safe …"</em>. */
	private static final Pattern OPENS_THE_ASKING = Pattern.compile("^(?:so\\s+|now\\s+)?" + ASKING_WORD);

	private static final Pattern ASKS = Pattern.compile("\\b" + ASKING_WORD);

	/** Words saying a drug was taken up again, or stopped only for a while, anywhere in the question. */
	private static final Pattern STARTED_AGAIN = Pattern.compile(
			"\\b(?:temporar\\w*|brief\\w*|re-?start\\w*|re-?initiat\\w*|re-?introduc\\w*|re-?commenc\\w*|resum\\w*|again|back|still)\\b");

	/** All that may stand between a stop statement and the proposal: punctuation, a joining word, why it was stopped. A
	 *  CLOSED list, so whatever else follows — <em>"stopped, only temporarily"</em>, <em>"stopped. She is taking it now"</em>
	 *  — leaves the drug an ordinary listed one. */
	private static final Pattern NOTHING_MORE_OF_THE_STOP = Pattern.compile("^[\\s,;.:)]*"
			+ "(?:(?:due\\s+to|because\\s+of|owing\\s+to)\\s+[^,;.:?]+[\\s,;.:)]*)?(?:(?:and|so|now)\\b[\\s,;.:)]*)*$");

	/** All that may stand between a stop statement and the next drug named: as {@link #NOTHING_MORE_OF_THE_STOP}, then
	 *  words introducing that drug. */
	private static final Pattern ONLY_THE_NEXT_DRUG = Pattern.compile("^[\\s,;.:)]*"
			+ "(?:(?:due\\s+to|because\\s+of|owing\\s+to)\\s+[^,;.:?]+[\\s,;.:)]+)?"
			+ "(?:(?:and|but|so|now|also|currently|previously|she|he|they|the|patient|her|his|their|is|was|are|were|has|had|been"
			+ "|on|taking|takes|took|receiving|received|using|given|prescribed)\\b[\\s,;.:)(]*)*$");

	/** What separates members of a plain drug list before a plural stop statement (issue #577). */
	private static final Pattern LIST_SEPARATOR = Pattern.compile("^\\s*(?:,\\s*(?:and\\s+)?|and\\s+|/\\s*)$");

	/** Words after two or more listed drugs that state all of them were stopped (issue #577). Requires a plural
	 *  subject or plural verb so singular <em>"but it was stopped"</em> after a list stays fail-closed. */
	private static final Pattern PLURAL_STOPPED_AFTER_DRUGS = Pattern.compile("^\\s*[,(]?\\s*"
			+ "(?:(?:but|(?<relative>which)|and|though|although)\\s+)?"
			+ "(?:(?<pluralSubject>they|both|all(?:\\s+of\\s+them)?|these|those|the\\s+(?:drugs|medications|medicines|orders|prescriptions))\\s+"
			+ "(?:(?:were|are|got|have\\s+been|had\\s+been|have\\s+since\\s+been)\\s+)?"
			+ "|(?:were|are|have\\s+been|had\\s+been|have\\s+since\\s+been)\\s+)"
			+ "(?:(?:already|previously|recently|since|just|now|later|then)\\s+)?" + STOP_VERB
			+ STOP_TAIL + STOP_END);

	/** Punctuation separating an earlier unrelated drug clause from the list clause (issue #577). */
	private static final Pattern CLAUSE_BREAK = Pattern.compile("[;.]");

	/** All that may stand before a drug list that is itself the subject of a stop: <em>"Her A and B were stopped"</em>. */
	private static final Pattern OPENS_WITH_THE_LIST = Pattern.compile(
			"^\\s*(?:both\\s+)?(?:(?:the|her|his|their|(?:the\\s+)?patient's)\\s+)?$");

	/** Words setting the drug after them apart from the ones listed next. */
	private static final Pattern SETS_APART = Pattern.compile(
			"\\b(?:except\\w*|excluding|besides|apart|aside|beyond|other\\s+than|instead)\\b");

	/** Words introducing a drug of its own rather than one more member of the list before it. */
	private static final Pattern INTRODUCES_A_DRUG = Pattern.compile(
			"\\b(?:on|taking|took|takes|had|received|receiving|using|used|given|prescribed)\\b");

	/**
	 * The subset of {@link #listedBeforeTheProposal} the question explicitly says was stopped — issue
	 * <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/577">#577</a>: nevirapine, in <em>"The
	 * patient was on Nevirapine but it was stopped, is it safe to give Rifampicin?"</em>
	 *
	 * <p>Fail-CLOSED, because a drug she takes read as stopped has its withholding finding taken out of the answer's lead:
	 * the stop has to be stated in one of a closed set of shapes, of that one drug, at EVERY mention of its substance. A
	 * negation, a condition, a later restart, a stop of something else (<em>"on Efavirenz and stopped smoking"</em>), one
	 * stop after several drugs (<em>"on Efavirenz and Zidovudine, but it was stopped"</em>) — each leaves the drug an
	 * ordinary listed one.
	 */
	static List<DrugReference> stoppedBeforeTheProposal(String question, List<DrugReference> questionDrugs) {
		ListedProposal found = listedProposal(question, questionDrugs);
		if (found == null || found.listed.isEmpty()) {
			return Collections.emptyList();
		}
		String folded = DrugReference.foldedLower(question);
		String before = folded.substring(0, found.from);
		String proposal = folded.substring(found.from);
		if (STARTED_AGAIN.matcher(folded).find() || !OPENS_THE_ASKING.matcher(proposal).find()
				&& (ASKS.matcher(proposal).find() || !ASKED_ON_ITS_OWN.matcher(before).find())) {
			return Collections.emptyList();
		}
		List<int[]> names = new ArrayList<int[]>();
		for (DrugReference entry : questionDrugs) {
			for (int[] occurrence : occurrencesInTheQuestion(entry, folded)) {
				if (occurrence[0] < found.from) {
					names.add(occurrence);
				}
			}
		}
		Set<Object> notStopped = new HashSet<Object>();
		boolean pluralStopped = allListedStoppedByPluralClause(before, names);
		if (!pluralStopped) {
			for (DrugReference entry : found.listed) {
				for (int[] occurrence : occurrencesInTheQuestion(entry, folded)) {
					if (occurrence[0] < found.from && !statedAsStopped(before, occurrence, names)) {
						notStopped.add(entry.substanceGroupKey());
					}
				}
			}
		}
		List<DrugReference> stopped = new ArrayList<DrugReference>();
		for (DrugReference entry : found.listed) {
			if (!notStopped.contains(entry.substanceGroupKey())) {
				stopped.add(entry);
			}
		}
		return stopped;
	}

	/** Whether {@code text} lists two or more drugs as one uninterrupted clause ending in a plural stop statement
	 *  such as <em>"was on A and B, but they were stopped"</em> (issue #577). Fail-closed: any earlier clause
	 *  break, non-list words between drugs, a second {@code "and"} between them, negation, or {@code "both"} with more
	 *  than two drugs returns false. So does a stop with no pronoun after a list the question introduces: in <em>"is on A,
	 *  B and C were stopped"</em> she still takes A, which only a list opening the question rules out. */
	private static boolean allListedStoppedByPluralClause(String text, List<int[]> names) {
		List<int[]> spans = mergedSpans(names);
		if (spans.size() < 2) {
			return false;
		}
		int firstStart = spans.get(0)[0];
		String lead = text.substring(0, firstStart);
		if (CLAUSE_BREAK.matcher(lead).find() || STOP_NOT_STATED.matcher(lead).find() || SETS_APART.matcher(lead).find()) {
			return false;
		}
		boolean groupClosed = false;
		for (int i = 0; i < spans.size() - 1; i++) {
			String between = text.substring(spans.get(i)[1], spans.get(i + 1)[0]);
			if (groupClosed || !LIST_SEPARATOR.matcher(between).matches()) {
				return false;
			}
			groupClosed = between.contains("and");
		}
		int lastEnd = spans.get(spans.size() - 1)[1];
		String after = text.substring(lastEnd);
		Matcher stop = PLURAL_STOPPED_AFTER_DRUGS.matcher(after);
		if (!stop.find()) {
			return false;
		}
		String subject = stop.group("pluralSubject");
		if (subject == null && stop.group("relative") == null && !OPENS_WITH_THE_LIST.matcher(lead).matches()
				|| "both".equals(subject) && spans.size() != 2) {
			return false;
		}
		return !STOP_NOT_STATED.matcher(after.substring(0, stop.end())).find()
				&& NOTHING_MORE_OF_THE_STOP.matcher(after.substring(stop.end())).find();
	}

	/** Merges overlapping drug-name matches into ordered, disjoint written spans. */
	private static List<int[]> mergedSpans(List<int[]> names) {
		List<int[]> sorted = new ArrayList<int[]>(names);
		sorted.sort(Comparator.<int[]> comparingInt(a -> a[0]).thenComparingInt(a -> a[1]));
		List<int[]> merged = new ArrayList<int[]>();
		for (int[] name : sorted) {
			if (merged.isEmpty() || name[0] >= merged.get(merged.size() - 1)[1]) {
				merged.add(new int[] { name[0], name[1] });
			} else {
				merged.get(merged.size() - 1)[1] = Math.max(merged.get(merged.size() - 1)[1], name[1]);
			}
		}
		return merged;
	}

	/** Whether {@code text}, the words before the proposal, says the drug named at {@code occurrence} was stopped;
	 *  {@code names} is where every drug is named in it. */
	private static boolean statedAsStopped(String text, int[] occurrence, List<int[]> names) {
		int start = occurrence[0];
		int end = occurrence[1];
		// One written name can be several overlapping matches: a row's own name, and an alias inside it.
		for (int[] name : names) {
			if (name[0] < occurrence[1] && name[1] > occurrence[0]) {
				start = Math.min(start, name[0]);
				end = Math.max(end, name[1]);
			}
		}
		int previous = 0;
		int next = text.length();
		for (int[] name : names) {
			if (name[1] <= start) {
				previous = Math.max(previous, name[1]);
			}
			if (name[0] >= end) {
				next = Math.min(next, name[0]);
			}
		}
		String before = text.substring(previous, start);
		String after = text.substring(end, next);
		Matcher stop = STOPPED_AFTER_DRUG.matcher(after);
		boolean stated = stop.find() && (previous == 0 || INTRODUCES_A_DRUG.matcher(before).find());
		if (!stated && STOPPED_BEFORE_DRUG.matcher(before).find()) {
			stop = AFTER_A_STOPPED_DRUG.matcher(after);
			stated = stop.find();
		}
		return stated && !STOP_NOT_STATED.matcher(before).find()
				&& !STOP_NOT_STATED.matcher(after.substring(0, stop.end())).find()
				&& (next == text.length() ? NOTHING_MORE_OF_THE_STOP : ONLY_THE_NEXT_DRUG)
						.matcher(after.substring(stop.end())).find();
	}

	/** {@link #listedBeforeTheProposal}'s reading, with where the proposal it found starts. */
	private static final class ListedProposal {

		/** Where the proposal starts, in the question {@link DrugReference#foldedLower} folded. */
		final int from;

		final List<DrugReference> listed;

		ListedProposal(int from, List<DrugReference> listed) {
			this.from = from;
			this.listed = listed;
		}
	}

	/** {@link #listedBeforeTheProposal}'s one scan, or {@code null} where it lists nothing for want of a proposal. */
	private static ListedProposal listedProposal(String question, List<DrugReference> questionDrugs) {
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
				for (int[] occurrence : occurrencesInTheQuestion(entry, folded)) {
					if (occurrence[0] >= from) {
						proposed.add(entry.substanceGroupKey());
					} else if (!firstNamed.containsKey(entry)
							|| occurrence[0] < firstNamed.get(entry).intValue()) {
						firstNamed.put(entry, Integer.valueOf(occurrence[0]));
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

	/**
	 * Whether {@code findings} holds nothing but the finding that two of her orders share a substance
	 * — empty included (issue #477, {@code SafetyWarning.statesOrdersSharingASubstance}), which
	 * relates no pair. The #401 screen note's gate asks it.
	 */
	private static boolean nothingButOrdersSharingASubstance(List<SafetyWarning> findings) {
		for (SafetyWarning finding : findings) {
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Whether a screen of {@code question} states her own records conflicting with her orders after what it found (ADR
	 * Decision 236): a question asking more than whether her medications interact — "Are her medications safe to take
	 * together?" — where the interaction checks ran. A question asking only about interactions leaves them to their
	 * chips (Decision 190) and keeps the model call, and with the interaction checks off no screen ran to state.
	 */
	private static boolean statesHerOwnConflicts(String question) {
		return !QueryScopeRouter.asksOnlyAboutInteractions(question) && warnsOnInteractions();
	}

	/** Whether the interaction checks are on, so a screen ran. */
	private static boolean warnsOnInteractions() {
		return DrugSafetySettings.warnsOnInteractions();
	}

	/**
	 * As {@link #nothingButOrdersSharingASubstance}, admitting a contraindication about one of her own medications — her
	 * records conflicting with an order of hers, which relates no pair either (ADR Decision 236).
	 */
	private static boolean nothingButOrdersSharingASubstanceOrHerOwnConflicts(List<SafetyWarning> findings) {
		for (SafetyWarning finding : findings) {
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding) && !(SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())
					&& finding.isAboutACurrentMedication())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The module's own answer to a question {@link #answersFromFindings} admitted: one line per
	 * finding, each in its record's own words and cited by its own number — issue #469 — with the one
	 * addition described below for a contraindication about a medication she already takes.
	 *
	 * <p><b>What was asked about comes first</b>: the findings about the drug the question PROPOSED,
	 * or on a screen her interactions, ahead of any other finding about her own medications a widened
	 * question also raised — her allergy to a drug she is prescribed, say — so that such a finding
	 * cannot take the answer's first sentence and leave the question unanswered. One key does both,
	 * because the screening arm stands down for a question that resolved a drug. On a PROPOSAL the
	 * finding that two of her orders share a substance (issue #477) is such a finding, about her own
	 * orders rather than the drug proposed, so it joins that second group; on a screen it is what was
	 * asked about and stays in the first. The validator appends it after every other finding on a
	 * proposal, so in neither the chips nor this answer does it come ahead of a finding about the drug
	 * proposed (ADR Decision 116). Within each
	 * group, strongest first — withhold, change a current medication, then the two cautions, the order
	 * the prompt gives the model for the first three and this module's own choice between the last two
	 * — read off {@link #strengthClause} and never off the severity word; stable, so the injection order
	 * stands within a class except for the key below. A screen's finding that her orders share a
	 * substance (issue #477) is an interaction finding and ranks by strength with the pairs, as the
	 * prompt's ranking sentence has the model rank it, so the two paths open alike.
	 *
	 * <p><b>On a screen that sort and the arm agree</b>: the screening arm inserts the finding that her
	 * orders share a substance among its pairs by the same strength
	 * ({@code DrugSafetyValidator.addOrdersSharingASubstance}), so the chips, the prompt's records and
	 * this answer order it alike, and {@code OrdersSharingASubstanceModuleAnswerContextTest} no longer
	 * reddens without the sort. It stays because the lead is decided by the FIRST line, and that must
	 * not depend on the order the arms happen to run in.
	 *
	 * <p><b>Within the withholding class, a finding that licensed the "No" comes first</b> — {@link
	 * #licensesTheModulesNo}, the test {@link #answersFromFindings} admitted the question by. That same
	 * append order is why this key is needed: a recorded allergy to the proposed drug, or an unrated
	 * rule {@code FINDING_STRENGTH_DESCENDING} ranks above Major, states the same withholding clause
	 * and arrives first, and would otherwise be the sentence read as the reason for a "No" it cannot
	 * license (ADR Decision 108). It is scoped to that class, so a screen's order is untouched
	 * ({@code .aScreensLinesKeepTheOrderTheArmRaisedThemIn}). Issue #469's review item;
	 * {@code LlmInferenceServiceAnswerFromFindingsContextTest}
	 * {@code .theLineUnderTheNoIsTheInteractionThatLicensedIt} and
	 * {@code .aMajorInteractionLeadsAnUnratedRuleUnderTheNo}.
	 *
	 * <p><b>A contraindication about a medication she already takes carries its referent</b>, {@link
	 * #COMPOSED_CURRENT_MEDICATION_REFERENT}, after its body: the strength clause stays out, and it
	 * was the only words of such a record saying she takes the drug (ADR Decision 113). Not an
	 * interaction's line, whose detail already names the partner as her active order. Nor a line whose
	 * chip says her order for the drug has not started ({@code SafetyWarning.orderScheduledStart()},
	 * issue #553): that sentence already says the order is hers, and the referent would say she is taking
	 * a drug she has not started.
	 *
	 * <p><b>A screen's answer chooses nothing.</b> A lead saying which of two medications to change would state a choice
	 * no finding makes, which issue #469 measured the model adding in three cells; a screen's answer opens with its
	 * reasons to change a medication, says where the rest is ({@link #briefScreenLines}, ADR Decision 506) and closes
	 * with {@code screenScope} —
	 * {@link #SCREEN_SCOPE}, or {@link #BELOW_FLOOR_SCOPE} where the question asks only about interactions and its
	 * contraindications are not stated (ADR Decisions 171, 190).
	 *
	 * @return the answer, or {@code null} where a finding states a clause {@link #strengthRank} does not
	 *         rank — no strength clause at all, which no reachable type does today, or an ended-order
	 *         clause (issue #472), which neither admitted shape should carry — so that such a question
	 *         keeps the model call
	 */
	private static String composeFromFindings(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, boolean proposal,
			PairChipExtent pairs, Lead lead, String screenScope) {
		return composeFromFindings(findings, numbers, orderRecordNumbers, herOrderRecords, proposal, pairs, lead, screenScope,
				Collections.<String> emptyList(), null);
	}

	/** As above, its lead naming the drug {@code askedLabel} where it is not {@code null} — a combination the question
	 *  names by one name (ADR Decision 282). */
	private static String composeFromFindings(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, boolean proposal,
			PairChipExtent pairs, Lead lead, String screenScope, String askedLabel) {
		return composeFromFindings(findings, numbers, orderRecordNumbers, herOrderRecords, proposal, pairs, lead, screenScope,
				Collections.<String> emptyList(), askedLabel);
	}

	/** As above; on a screen, {@code groupLines} — {@link #duplicateTherapyLines} — follow its count (ADR Decision 197). */
	private static String composeFromFindings(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, boolean proposal,
			PairChipExtent pairs, Lead lead, String screenScope, List<String> groupLines, String askedLabel) {
		return composeFromFindings(findings, numbers, orderRecordNumbers, herOrderRecords, proposal, pairs, lead, screenScope,
				groupLines, askedLabel, false);
	}

	/** As above; a screen's answer opens with its bottom line ({@link #screenSummary}) where {@code summarize} — a screen of
	 *  her medications, and not the conflicts a screen that related no pair states under its own (ADR Decision 512). */
	private static String composeFromFindings(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, boolean proposal,
			PairChipExtent pairs, Lead lead, String screenScope, List<String> groupLines, String askedLabel,
			boolean summarize) {
		final String[] clauses = new String[findings.size()];
		List<Integer> order = new ArrayList<Integer>(findings.size());
		for (int i = 0; i < findings.size(); i++) {
			clauses[i] = moduleClause(findings.get(i));
			if (strengthRank(clauses[i]) < 0) {
				return null;
			}
			order.add(Integer.valueOf(i));
		}
		Collections.sort(order, Comparator.<Integer> comparingInt(i -> findings.get(i).isAboutACurrentMedication()
				&& (!SafetyWarning.TYPE_INTERACTION.equals(findings.get(i).getType())
						|| proposal && SafetyWarningReadings.statesOrdersSharingASubstance(findings.get(i))) ? 1 : 0)
				.thenComparingInt(i -> strengthRank(clauses[i]))
				.thenComparingInt(i -> STRENGTH_WITHHOLD.equals(clauses[i]) && licensesTheModulesNo(findings.get(i))
						? 0 : 1));
		// The finding the lead is decided by, before the lines are reordered below: the "No" rests on it alone.
		final int leadIndex = order.get(0);
		// Under a proposal's "No", a recorded allergy to the very drug proposed is the first line (ADR Decision 192): it
		// is the most direct reason, and the order above put it after the interactions that license the "No".
		if (proposal && STRENGTH_WITHHOLD.equals(clauses[leadIndex])) {
			List<Integer> allergies = new ArrayList<Integer>();
			for (Integer i : order) {
				if (isAnAllergyToTheDrugProposed(findings.get(i))) {
					allergies.add(i);
				}
			}
			order.removeAll(allergies);
			order.addAll(0, allergies);
		}
		// Brief lines, under a proposal's "No" or count of cautions (ADR Decisions 140, 153) and under a screen's count
		// (ADR Decision 171): the mechanism stays on the chip.
		boolean cautions = proposal && !STRENGTH_WITHHOLD.equals(clauses[leadIndex]);
		List<String> lines = new ArrayList<String>(order.size());
		Map<SafetyWarning, String> substances = interactingSubstancesOfSharedOrders(findings);
		Map<Integer, List<Integer>> grids = proposal ? Collections.<Integer, List<Integer>> emptyMap()
				: interactionGrids(findings, order, substances);
		Set<Integer> merged = new HashSet<Integer>();
		for (List<Integer> grid : grids.values()) {
			merged.addAll(grid.subList(1, grid.size()));
		}
		Set<String> herOwnSharing = new HashSet<String>();
		// Which findings each line states, so a screen can keep its strongest lines whole and count the rest (ADR Decision
		// 492).
		List<List<Integer>> lineFindings = new ArrayList<List<Integer>>(order.size());
		for (Integer i : order) {
			if (merged.contains(i)) {
				continue;
			}
			List<Integer> grid = grids.get(i);
			lineFindings.add(grid != null ? grid : Collections.singletonList(i));
			// A screen's answer opens with no count (ADR Decision 506), so each contraindication line says for itself that
			// it is about a medication she already takes, with no severity rated, where Decision 191 said both once in it.
			lines.add(grid != null ? gridLine(findings, numbers, grid, herOrderRecords)
					: findingLine(findings.get(i), numbers.get(i), orderRecordNumbers, herOrderRecords, true,
							substances.get(findings.get(i))));
			if (grid == null && SafetyWarningReadings.statesOrdersSharingASubstance(findings.get(i))) {
				herOwnSharing.add(lines.get(lines.size() - 1));
			}
		}
		// A finding the data states alike of the forms of a drug asked about by one name is stated once (ADR Decision 291).
		if (proposal && askedLabel != null && merged.isEmpty()) {
			lines = withEachFormStatedOnce(findings, numbers, order, lines, formsOfFindings(findings));
		}
		SafetyWarning first = findings.get(leadIndex);
		// The drug the lead is about: the combination the question asked about by one name, whose lines name each
		// ingredient (ADR Decision 282), else the finding's own.
		String leadDrug = askedLabel != null ? askedLabel : first.getDrug();
		if (proposal && lead == Lead.INTERACTS) {
			// "Does it interact with her medications?" — "Yes" where an interaction finding about the drug is among them, and
			// the withholding call follows where a finding makes it (ADR Decision 181). A reason to withhold no rating makes
			// is no reason claimed (ADR Decision 314). Where none is an interaction — her allergy to it alone — no "Yes":
			// the check raised no interaction, and what it found follows (ADR Decision 398).
			boolean anInteraction = false;
			for (SafetyWarning finding : findings) {
				anInteraction |= SafetyWarning.TYPE_INTERACTION.equals(finding.getType());
			}
			String withholds = STRENGTH_WITHHOLD.equals(clauses[leadIndex]) && anyLicensesTheModulesNo(findings)
					? " This module's drug-safety check found a reason to withhold it." : "";
			if (anInteraction) {
				lines.add(0, "Yes — " + leadDrug + " interacts with this patient's active medications." + withholds);
			} else {
				lines.add(0, FOUND_LEAD_OPENING + leadDrug + ":");
				lines.add(0, "The interaction check raised no interaction finding about " + leadDrug
						+ " against this patient's active medications." + withholds);
			}
		} else if (STRENGTH_WITHHOLD.equals(clauses[leadIndex]) && (lead == Lead.NOT_GIVE && !licensesTheModulesNo(first)
				|| lead == Lead.GIVE && proposal && !anyLicensesTheModulesNo(findings))) {
			// No rated reason to withhold, so no claim of one either: what the check found (ADR Decisions 257, 311). Her own
			// orders sharing a substance are about her medications and not this drug, so they follow under their own lead
			// (ADR Decision 312).
			List<String> aboutHerOwn = new ArrayList<String>();
			for (Iterator<String> line = lines.iterator(); line.hasNext();) {
				String each = line.next();
				if (herOwnSharing.contains(each)) {
					aboutHerOwn.add(each);
					line.remove();
				}
			}
			lines.add(0, FOUND_LEAD_OPENING + leadDrug + ":");
			if (!aboutHerOwn.isEmpty()) {
				lines.add(ABOUT_HER_OTHER_MEDICATIONS_LEAD);
				lines.addAll(aboutHerOwn);
			}
		} else if (STRENGTH_WITHHOLD.equals(clauses[leadIndex])) {
			lines.add(0, (lead == Lead.NOT_GIVE ? NEUTRAL_WITHHOLD_LEAD_OPENING : WITHHOLD_LEAD_OPENING) + leadDrug
					+ WITHHOLD_LEAD_CLOSING);
		} else if (cautions) {
			// Every line but her own orders sharing a substance is an interaction caution about this drug, which
			// cautionsOnlyAbout admitted, so the count is of those lines: the duplicate is not a caution about the
			// drug proposed (ADR Decision 160).
			// As one sentence a client can show alone, rated (ADR Decision 517).
			lines.add(0, cautionSummary(notHerOwnOrdersSharingASubstance(findings), leadDrug));
		} else if (!proposal) {
			// A screen opens with its reasons to change a medication, stated whole; the rest of what it found is one line
			// saying it is in the safety warnings beside the answer, citing each finding so its chip is published in full;
			// and it closes with what it does not cover (ADR Decisions 171, 493, 506).
			lines = briefScreenLines(findings, numbers, clauses, lines, lineFindings, groupLines, pairs, herOrderRecords);
			lines.add(screenScope);
			if (summarize) {
				lines.add(0, screenSummary(findings, groupLines.size(), null));
			}
		}
		return String.join("\n", lines);
	}

	/**
	 * A screen's bottom line, the first line of its answer and ONE sentence (ADR Decisions 512, 517): what the data rates a
	 * reason to withhold, named, then the rest counted — <em>"1 Major interaction — Nelfinavir with Rifampin — plus 4
	 * possible duplicate therapies and 9 cautions."</em>, <em>"No rated interactions; 3 possible duplicate therapies."</em>
	 * A clinician asking a short question reads it for direction, and a client shows it with the rest of the answer, what
	 * was not checked among it, collapsed under it ({@code PatientChart.getModuleAnswerSummary()}). Named by the RATING,
	 * {@link DrugSafetyValidator#ratedAReasonToWithhold}, the module's own rule and never a judgement of this line's: an
	 * interaction so rated, each by its drug and the orders it names, between dashes since a drug's name can carry a
	 * bracket of its own; everything else counted by kind. With none so rated it says so — {@code opener} where a screen
	 * that related no pair has its own words for that. Never a clearance: it says what was FOUND.
	 *
	 * @param drugGroups how many drug-group lines ({@link #duplicateTherapyLines}) the answer states, each a possible
	 *            duplicate therapy
	 * @param opener what to say where nothing is rated a reason to withhold, without its full stop, {@code null} for
	 *            "No Major interactions", or the empty string for the counts alone
	 */
	static String screenSummary(List<SafetyWarning> findings, int drugGroups, String opener) {
		Map<String, List<String>> rated = new LinkedHashMap<String, List<String>>();
		Map<String, Integer> ratedPairs = new LinkedHashMap<String, Integer>();
		int contraindications = 0;
		int unrated = 0;
		int duplicates = drugGroups;
		int cautions = 0;
		int chains = 0;
		for (SafetyWarning finding : findings) {
			int pairs = SafetyWarning.pairsOf(finding);
			String clause = moduleClause(finding);
			if (isAChain(finding)) {
				// A chain rates no pair, so it is counted by chain and by its own name, as a proposal's lead counts it (ADR
				// Decision 559): counted per order it names, it read as that many interaction cautions.
				chains++;
			} else if (SafetyWarningReadings.statesOrdersSharingASubstance(finding) || finding.isAboutItsOwnOrders()) {
				// Her drug in her own orders is a possible duplicate therapy however it was raised, never an unrated
				// interaction (ADR Decision 592).
				duplicates++;
			} else if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())) {
				contraindications++;
			} else if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					&& (DrugSafetyValidator.ratedAReasonToWithhold(finding.getSeverity())
							|| DrugSafetyValidator.statableRating(finding.getSeverity()) != null
									&& !STRENGTH_CAUTION.equals(clause) && !STRENGTH_CAUTION_CURRENT_MEDICATION.equals(clause))) {
				// Under its rating, whatever made it more than a caution: a Moderate pair whose shared group withholds was
				// counted "1 unrated interaction" (ADR Decision 582).
				String rating = finding.getSeverity().trim();
				List<String> labels = rated.get(rating);
				if (labels == null) {
					labels = new ArrayList<String>();
					rated.put(rating, labels);
					ratedPairs.put(rating, 0);
				}
				String asked = DrugSafetyValidator.askedPartnerOf(finding);
				String label = finding.getDrug() + (!finding.namedPartners().isEmpty()
						? " with " + joinedAsAList(new ArrayList<String>(finding.namedPartners()))
						: asked != null ? " with " + asked : "");
				if (!labels.contains(label)) {
					labels.add(label);
				}
				ratedPairs.put(rating, ratedPairs.get(rating) + pairs);
			} else if (STRENGTH_CAUTION.equals(clause) || STRENGTH_CAUTION_CURRENT_MEDICATION.equals(clause)) {
				cautions += pairs;
			} else {
				unrated += pairs;
			}
		}
		List<String> rest = new ArrayList<String>();
		if (contraindications > 0) {
			rest.add(contraindications + (contraindications == 1 ? " contraindication" : " contraindications"));
		}
		if (unrated > 0) {
			rest.add(unrated + (unrated == 1 ? " unrated interaction" : " unrated interactions"));
		}
		if (duplicates > 0) {
			rest.add(duplicates + (duplicates == 1 ? " possible duplicate therapy" : " possible duplicate therapies"));
		}
		if (cautions > 0) {
			rest.add(cautions + (cautions == 1 ? " caution" : " cautions"));
		}
		if (chains > 0) {
			rest.add(chains + (chains == 1 ? CHAIN_CAUTION : CHAIN_CAUTIONS));
		}
		StringBuilder summary = new StringBuilder();
		for (Map.Entry<String, List<String>> rating : rated.entrySet()) {
			int k = ratedPairs.get(rating.getKey());
			summary.append(summary.length() == 0 ? "" : "; ").append(k).append(' ').append(rating.getKey())
					.append(k == 1 ? " interaction — " : " interactions — ").append(String.join("; ", rating.getValue()));
		}
		if (rated.isEmpty() && opener != null && opener.isEmpty()) {
			String counted = joinedAsAList(rest);
			summary.append(counted.isEmpty() ? counted : Character.toUpperCase(counted.charAt(0)) + counted.substring(1));
		} else if (rated.isEmpty()) {
			summary.append(opener != null ? opener : "No Major interactions");
			if (!rest.isEmpty()) {
				summary.append("; ").append(joinedAsAList(rest));
			}
		} else if (!rest.isEmpty()) {
			summary.append(" — plus ").append(joinedAsAList(rest));
		}
		return summary.append('.').toString();
	}

	/** What a screen that related no pair says in its bottom line (ADR Decisions 512, 517), without its full stop: "No
	 *  rated interactions" where the data rates none of the pairs it lists below the floor — or lists none — else that
	 *  none clears the floor. */
	private static String noPairOpener(PairChipExtent screen) {
		List<PairChipExtent.BelowFloorPair> below = screen == null || screen.getBelowFloor() == null
				? Collections.<PairChipExtent.BelowFloorPair> emptyList() : screen.getBelowFloor();
		for (PairChipExtent.BelowFloorPair pair : below) {
			String severity = DrugSafetyText.isBlank(pair.getSeverity()) ? "" : pair.getSeverity().trim();
			if (!severity.isEmpty() && !"unknown".equalsIgnoreCase(severity)) {
				return "No interaction at or above the configured severity level";
			}
		}
		return "No rated interactions";
	}

	/**
	 * A proposal's cautions as the one sentence its answer opens with (ADR Decision 517): <em>"1 interaction caution for
	 * Ibuprofen — Moderate, with Zidovudine."</em>, or, for several, their ratings counted — <em>"3 interaction cautions
	 * for Glyburide — 2 Moderate, 1 Minor."</em> In place of Decision 140's heading, <em>"1 interaction caution for
	 * Ibuprofen:"</em>, which a client could not show alone; never that the drug can be given. Counted by PAIR, as
	 * {@link #screenSummary} counts (ADR Decisions 99, 545): a chip stating one mechanism for several of her orders is
	 * a caution about each — <em>"2 interaction cautions for Ibuprofen — Moderate, with Prednisone and
	 * Dexamethasone."</em> — so the drug asked about is counted alike whichever way it is asked. A condition-mediated chain
	 * ({@link #isAChain}) is counted apart, after them, by its own name and with no rating, since it rates no pair (ADR
	 * Decision 559): <em>"2 interaction cautions for Metformin — 2 Moderate; and 1 condition-mediated caution, with no
	 * severity of its own."</em>; alone, <em>"1 condition-mediated caution for Metformin — no severity of its own, with
	 * Stavudine."</em>
	 */
	static String cautionSummary(List<SafetyWarning> findings, String drug) {
		// A chain is counted apart, after the interactions, and rates nothing (ADR Decision 559).
		List<SafetyWarning> cautions = new ArrayList<SafetyWarning>();
		List<SafetyWarning> chains = new ArrayList<SafetyWarning>();
		for (SafetyWarning finding : findings) {
			(isAChain(finding) ? chains : cautions).add(finding);
		}
		if (cautions.isEmpty() && !chains.isEmpty()) {
			StringBuilder summary = new StringBuilder().append(chains.size())
					.append(chains.size() == 1 ? CHAIN_CAUTION : CHAIN_CAUTIONS).append(" for ").append(drug)
					.append(" — no severity of ").append(chains.size() == 1 ? "its own" : "their own");
			if (chains.size() == 1 && !chains.get(0).namedPartners().isEmpty()) {
				summary.append(", with ").append(joinedAsAList(new ArrayList<String>(chains.get(0).namedPartners())));
			}
			return summary.append('.').toString();
		}
		int count = 0;
		for (SafetyWarning finding : cautions) {
			count += SafetyWarning.pairsOf(finding);
		}
		StringBuilder summary = new StringBuilder().append(count)
				.append(count == 1 ? " interaction caution for " : " interaction cautions for ").append(drug).append(" — ");
		if (cautions.size() == 1) {
			SafetyWarning finding = cautions.get(0);
			String severity = finding.getSeverity();
			summary.append(DrugSafetyText.isBlank(severity) || "unknown".equalsIgnoreCase(severity.trim())
					? "no severity rated" : severity.trim());
			if (!finding.namedPartners().isEmpty()) {
				summary.append(", with ").append(joinedAsAList(new ArrayList<String>(finding.namedPartners())));
			}
		} else {
			Map<String, Integer> byRating = new LinkedHashMap<String, Integer>();
			for (SafetyWarning finding : cautions) {
				String severity = finding.getSeverity();
				String rating = DrugSafetyText.isBlank(severity) || "unknown".equalsIgnoreCase(severity.trim())
						? "with no severity rated" : severity.trim();
				Integer seen = byRating.get(rating);
				byRating.put(rating, (seen == null ? 0 : seen) + SafetyWarning.pairsOf(finding));
			}
			List<String> ratings = new ArrayList<String>();
			for (Map.Entry<String, Integer> rating : byRating.entrySet()) {
				ratings.add(rating.getValue() + " " + rating.getKey());
			}
			summary.append(byRating.size() == 1 && byRating.containsKey("with no severity rated") ? "none with a severity rated"
					: String.join(", ", ratings));
		}
		if (!chains.isEmpty()) {
			summary.append("; and ").append(chains.size()).append(chains.size() == 1 ? CHAIN_CAUTION : CHAIN_CAUTIONS)
					.append(", with no severity of ").append(chains.size() == 1 ? "its own" : "their own");
		}
		return summary.append('.').toString();
	}

	/**
	 * A proposal's bottom line, where its answer opens with one and says more under it (ADR Decision 517): its "No", or the
	 * sentence of its cautions ({@link #cautionSummary}); else {@code null}. One rule for the drug asked alone and after a
	 * list of her medications (ADR Decision 561).
	 */
	private static String proposalBottomLine(String answer) {
		String first = answer.split("\n", -1)[0];
		return (first.startsWith(WITHHOLD_LEAD_OPENING) || first.startsWith(NEUTRAL_WITHHOLD_LEAD_OPENING)
				|| CAUTION_SUMMARY.matcher(first).matches()) && answer.contains("\n") ? first : null;
	}

	/** The shape of {@link #cautionSummary}'s sentence, as an answer's first line. */
	private static final Pattern CAUTION_SUMMARY = Pattern.compile("\\d+ (interaction|"
			+ Pattern.quote(SafetyWarning.TYPE_CONDITION_MEDIATED) + ") cautions? for .+ — .+\\.");

	/**
	 * The one sentence a client shows of {@code answer}, its bottom line {@code summary} with any leads above it folded in
	 * (ADR Decisions 517, 519): any statement it makes first before it, and each lead's limit — <em>"this check does not choose a medication to give this patient, and states none
	 * as safe"</em> — as a bracket at its end, and the recorded allergies of the answer to which drugs to avoid before it;
	 * the answer's own words unchanged, which a client collapses whole under it. {@code null} where a line above it is a
	 * heading, which no sentence can carry. Into {@code linesStatedWhole} it puts the bottom line and every lead it folds
	 * (ADR Decisions 560, 577): every lead carrying no marker, the detail a limit's colon opens and an allergy list it
	 * rewords included.
	 *
	 * @return the answer and its bottom line, or {@code null}
	 */
	private static String[] withLeadsFoldedIntoTheBottomLine(String answer, String summary, Set<String> linesStatedWhole) {
		List<String> lines = new ArrayList<String>(Arrays.asList(answer.split("\n", -1)));
		int at = lines.indexOf(summary);
		if (at < 0) {
			return null;
		}
		if (at == 0) {
			linesStatedWhole.add(summary);
			return new String[] { answer, summary };
		}
		List<String> before = new ArrayList<String>();
		List<String> limits = new ArrayList<String>();
		List<String> leadsStatedWhole = new ArrayList<String>();
		for (String lead : lines.subList(0, at)) {
			// Every sentence of a lead goes into the summary below — a statement before the bottom line, a limit in its
			// bracket, her allergies — so the lead leaves the details (ADR Decision 577): what a limit's colon opened is
			// dropped with it, on the owner's direction. A lead carrying a marker stays: the summary carries none of its.
			if (!ChartSearchAiUtils.INLINE_CITATION.matcher(lead).find()) {
				leadsStatedWhole.add(lead);
			}
			for (String sentence : lead.split("(?<=\\.) ")) {
				if (sentence.startsWith(THIS_CHECK_DOES_NOT)) {
					int colon = sentence.indexOf(':');
					String limit = colon > 0 ? sentence.substring(0, colon) : sentence.substring(0, sentence.length() - 1);
					limits.add("t" + limit.substring(1));
				} else if (sentence.equals(NO_DRUG_ALLERGIES_RECORDED)) {
					before.add(sentence.substring(0, sentence.length() - 1));
				} else if (sentence.startsWith(RECORDED_DRUG_ALLERGIES)) {
					before.add("Drug allergies recorded (" + sentence.substring(RECORDED_DRUG_ALLERGIES.length(),
							sentence.length() - 1) + ")");
				} else if (sentence.endsWith(".")) {
					// Any other statement the answer makes first — "Celecoxib is not one of this patient's active
					// medications." — stays in view, before the bottom line (ADR Decision 519).
					before.add(sentence.substring(0, sentence.length() - 1));
				} else {
					return null;
				}
			}
		}
		linesStatedWhole.addAll(leadsStatedWhole);
		linesStatedWhole.add(summary);
		String body = summary.substring(0, summary.length() - 1);
		if (!before.isEmpty()) {
			body = String.join("; ", before) + "; " + (body.startsWith("No ") || body.startsWith("This ")
					? Character.toLowerCase(body.charAt(0)) + body.substring(1) : body);
		}
		// Apart from the answer's words, which stay the composer's, a client collapsing them whole under it (ADR Decision
		// 518): one rule for every lead, so two wordings of one question read alike.
		return new String[] { answer, body + (limits.isEmpty() ? "" : " (" + String.join("; ", limits) + ")") + "." };
	}

	/** How every lead stating what the check does not do opens. */
	private static final String THIS_CHECK_DOES_NOT = "This check does not ";

	/** {@link #recordedDrugAllergiesLine}'s words with none recorded. */
	private static final String NO_DRUG_ALLERGIES_RECORDED = "No drug allergies are recorded for this patient.";

	/** {@link #recordedDrugAllergiesLine}'s words before the allergies it names. */
	private static final String RECORDED_DRUG_ALLERGIES = "Recorded drug allergies: ";

	/** Whether {@code line} says what an answer did not check or cover (ADR Decisions 517, 519): its "Not checked" line, a
	 *  scope line, a sentence saying something was not checked, or a lead or statement of what the check does not weigh. */
	public static boolean saysWhatWasNotChecked(String line) {
		String lower = line.toLowerCase(Locale.ROOT);
		return lower.contains("not checked") || lower.contains("not covered") || line.startsWith(THIS_CHECK_DOES_NOT)
				|| line.startsWith("This check did not ");
	}

	/** Whether {@code line} of a composed answer is a heading — it ends in a colon, opening the lines under it — which
	 *  states nothing a summary can carry, and whose lines stay under it (ADR Decisions 529, 560). */
	public static boolean isAHeading(String line) {
		return line.trim().endsWith(":");
	}

	/**
	 * {@code answer} opening with {@code summary} on a line of its own where that bottom line is the answer's first
	 * sentence cut at the colon that opens its detail, the rest of the sentence following it (ADR Decision 534): <em>"The
	 * interaction data gives no rated reason to withhold Ibuprofen.\nThe data lists Ibuprofen against 3 of this patient's
	 * medications, …"</em>. A client collapses what follows the bottom line where the answer opens with it, and the whole
	 * answer where it does not, so a bottom line cut from the first sentence was shown again under it. Any other bottom
	 * line — several statements, a count, a sentence it shortened otherwise — leaves the answer as it is: moving such a line
	 * into the answer put its joins ("…?; Ask again") and its dropped labels into the answer's own words.
	 */
	/** Whether any line of {@code answer} is a scope line ({@link #isAScopeLine}), which {@link #withWhatWasNotChecked}
	 *  drops (ADR Decisions 573, 574). */
	/**
	 * The sentence a client shows of {@link #composeSwitch}'s answer (ADR Decision 600): its first line, that the drug
	 * switched from is hers and the switch replaces it, then its second, the new drug's answer against the orders that stay
	 * — each in short — and how many findings are under {@link #SWITCH_REPLACES_LEAD}, counted and never headlined, since
	 * the switch ends them. {@code null} where the answer is not of that shape.
	 */
	static String switchBottomLine(String answer, Set<Integer> findingNumbers) {
		String[] lines = answer.split("\n", -1);
		if (lines.length < 2 || lines[1].isEmpty() || isAHeading(lines[1])) {
			return null;
		}
		String first = inShort(lines[0]);
		String second = inShort(lines[1]);
		if (first.isEmpty() || second.isEmpty()) {
			return null;
		}
		int replaced = 0;
		boolean under = false;
		for (String line : lines) {
			if (SWITCH_REPLACES_LEAD.equals(line)) {
				under = true;
			} else if (under && isAHeading(line)) {
				under = false;
			} else if (under) {
				Set<Integer> markers = ChartSearchAiUtils.citedIndexes(line);
				markers.retainAll(findingNumbers);
				replaced += markers.isEmpty() ? 0 : 1;
			}
		}
		return first + "; " + (second.matches("(?:The|No|This) .*") ? Character.toLowerCase(second.charAt(0)) + second.substring(1)
				: second) + (replaced == 0 ? "" : "; " + replaced + (replaced == 1 ? " finding" : " findings")
						+ " about the order the switch replaces") + ".";
	}

	/** The lead {@link #composeSwitch} states the findings about the order the switch replaces under (ADR Decision 219). */
	static final String SWITCH_REPLACES_LEAD = "About the order the switch replaces:";

	static boolean closesOnAScopeLine(String answer) {
		for (String line : answer.split("\n", -1)) {
			if (isAScopeLine(line)) {
				return true;
			}
		}
		return false;
	}

	static String openedWithItsBottomLine(String answer, String summary) {
		if (summary == null || !summary.endsWith(".")) {
			return answer;
		}
		String cut = summary.substring(0, summary.length() - 1) + ": ";
		if (!answer.startsWith(cut) || answer.length() == cut.length()) {
			return answer;
		}
		String rest = answer.substring(cut.length());
		return summary + "\n" + Character.toUpperCase(rest.charAt(0)) + rest.substring(1);
	}

	/**
	 * The one sentence a client shows of an answer with no bottom line of its own (ADR Decision 529): where it cites
	 * findings, what its first line states, unless that line cites one, then {@link #countedSummary} of them; where it
	 * cites none, every statement it makes — each in short. <em>"Nevirapine is one of this patient's active medications; the
	 * interaction data gives no rated reason to change it; no Major interactions; 1 unrated interaction."</em> A heading,
	 * a sentence that ends in a colon, and a line saying what was not checked state nothing here. "In short" is the
	 * answer's own words, cut where a colon opens the detail, without its markers or an aside that cites or counts: so the
	 * direction a question asked for — that he takes the drug, that a switch is to one he already takes, that nothing was
	 * found — is in view, and nothing in view is not in the answer. Sentences split on {@code
	 * DrugSafetyText.SENTENCE_BOUNDARY}, the module's one rule for where a sentence ends. A line the summary states
	 * whole ({@link #statedWhole}) it states with its markers, and puts into {@code linesStatedWhole} (ADR Decision 560).
	 */
	static String statedThenCounted(String answer, Set<Integer> findingNumbers, List<SafetyWarning> cited,
			Set<String> linesStatedWhole) {
		List<String> said = new ArrayList<String>();
		boolean first = true;
		for (String line : answer.split("\n", -1)) {
			Set<Integer> markers = ChartSearchAiUtils.citedIndexes(line);
			markers.retainAll(findingNumbers);
			// Citing findings, its first line's statement and the count of them: what follows the first line restates
			// what the count says, and kept whole it doubled the sentence.
			if (!cited.isEmpty() && (!markers.isEmpty() || !first)) {
				break;
			}
			first = false;
			if (line.trim().isEmpty() || isAHeading(line) || saysWhatWasNotChecked(line)) {
				continue;
			}
			String whole = statedWhole(line);
			if (whole != null) {
				said.add(whole);
				linesStatedWhole.add(line);
				continue;
			}
			for (String sentence : DrugSafetyText.SENTENCE_BOUNDARY.split(line.trim())) {
				String said1 = inShort(sentence);
				if (!said1.isEmpty()) {
					said.add(said1);
				}
			}
		}
		if (said.isEmpty()) {
			return cited.isEmpty() ? null : countedSummary(cited);
		}
		if (!cited.isEmpty()) {
			// The statements name the drug, so the count does not lead with it again.
			said.add(screenSummary(cited, 0, countsInteractions(cited) ? null : "")
					.replaceAll("\\.$", ""));
		}
		StringBuilder sentence = new StringBuilder(said.get(0));
		for (String part : said.subList(1, said.size())) {
			sentence.append("; ").append(part.matches("(?:The|No|This|These|Neither|None|A|An) .*")
					? Character.toLowerCase(part.charAt(0)) + part.substring(1) : part);
		}
		return sentence.append('.').toString();
	}

	/**
	 * {@code line} as the summary states it whole, its markers after it, or {@code null} where the summary cannot state it
	 * whole (ADR Decision 560): where it is more than one sentence to {@code DrugSafetyText.SENTENCE_BOUNDARY}, which
	 * the summary would join with a semicolon — right for two sentences and wrong for "St. John's Wort", and no test of
	 * the words tells the two apart; where {@link #inShort} drops a word of it; or where a marker sits before one of its
	 * words, citing one of the several things it names, which moved to its end would cite another. Markers set after its
	 * full stop — "… to. [36]" — are its own.
	 */
	private static String statedWhole(String line) {
		String sentence = line.trim();
		String[] pieces = DrugSafetyText.SENTENCE_BOUNDARY.split(sentence);
		for (int i = 1; i < pieces.length; i++) {
			if (!ChartSearchAiUtils.INLINE_CITATION.matcher(pieces[i]).replaceAll("").trim().isEmpty()) {
				return null;
			}
		}
		Matcher marker = ChartSearchAiUtils.INLINE_CITATION.matcher(sentence);
		StringBuilder markers = new StringBuilder();
		int firstMarker = -1;
		while (marker.find()) {
			firstMarker = firstMarker < 0 ? marker.start() : firstMarker;
			markers.append(' ').append(marker.group());
		}
		if (firstMarker >= 0 && WORD.matcher(ChartSearchAiUtils.INLINE_CITATION.matcher(sentence.substring(firstMarker))
				.replaceAll("")).find()) {
			return null;
		}
		String words = MARKER_AND_ITS_SPACE.matcher(sentence).replaceAll("").trim();
		while (words.endsWith(".") || words.endsWith(";") || words.endsWith(",")) {
			words = words.substring(0, words.length() - 1).trim();
		}
		String inShort = inShort(sentence);
		return inShort.isEmpty() || !inShort.equals(words) ? null : inShort + markers;
	}

	/** A marker with the space before it, as {@link #inShort} drops it, so the two read a line's words alike. */
	private static final Pattern MARKER_AND_ITS_SPACE = Pattern.compile("\\s*" + ChartSearchAiUtils.INLINE_CITATION.pattern());

	/** A letter or a digit: a word, where {@link #statedWhole} asks whether one follows a marker. */
	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]");

	/** A sentence of an answer in short (ADR Decision 529): cut where a colon opens its detail, without its markers or a
	 *  bracketed aside that cites or counts (a name in brackets stays, ADR Decision 575), and without its full stop; empty
	 *  where it ends in a colon, which opens something it does not say. */
	private static String inShort(String sentence) {
		String s = sentence.trim();
		if (s.endsWith(":")) {
			return "";
		}
		int colon = s.indexOf(": ");
		if (colon > 0) {
			s = s.substring(0, colon);
		}
		// A bracketed aside that cites or counts — "(Ibuprofen 400mg [2])", "(Efavirenz, 3 orders)", "(J05AG)" — is detail;
		// one that is a name, "(aspirin)", is part of what the sentence says, kept so the summary states the line whole and
		// "Show details" does not repeat it (ADR Decision 575). Asides first, while their markers still mark them, each
		// judged on its own words where it holds a name in brackets (ADR Decision 586).
		s = withoutCitingAsides(s).replaceAll("\\s*\\[\\d+\\]", "").trim();
		while (s.endsWith(".") || s.endsWith(";") || s.endsWith(",")) {
			s = s.substring(0, s.length() - 1).trim();
		}
		return s;
	}

	/** One bracketed aside with no bracket inside it, and the space before it. */
	private static final Pattern INNERMOST_ASIDE = Pattern.compile("\\s*\\(([^()]*)\\)");

	/** What makes an aside one that cites or counts: a marker's bracket, or a number. */
	private static final Pattern CITES_OR_COUNTS = Pattern.compile("[\\[\\p{N}]");

	/**
	 * {@code s} without the bracketed asides that cite or count, each judged on its own words and not on a name in brackets
	 * inside it (ADR Decision 586): <em>"(Hydrocortisone (topical) [3])"</em> is an order cited, dropped whole, where
	 * matching only bracket-free asides kept <em>"(Hydrocortisone (topical))"</em> once its marker was gone. An aside citing
	 * nothing, nested or not — <em>"(aspirin)"</em>, <em>"(Rifampicin (rifampin))"</em> — stays as written. Innermost
	 * first: one that stays is set aside under a mark carrying no digit, so the aside around it is asked of its own words.
	 * When her order started stays, the rest of its aside dropped (ADR Decision 621): <em>"(Isoniazid 300mg [3], started
	 * 2006-04-10)"</em> is <em>"(started 2006-04-10)"</em>.
	 */
	private static String withoutCitingAsides(String s) {
		List<String> kept = new ArrayList<String>();
		String text = s;
		while (true) {
			Matcher aside = INNERMOST_ASIDE.matcher(text);
			if (!aside.find()) {
				break;
			}
			StringBuffer out = new StringBuffer();
			do {
				String replacement = "";
				Matcher start = PatientChartSerializer.STARTED_ON.matcher(aside.group(1));
				if (!CITES_OR_COUNTS.matcher(aside.group(1)).find()) {
					replacement = "\uE000" + (char) (0xE100 + kept.size());
					kept.add(aside.group());
				} else if (start.find()) {
					// When her order started is what the sentence says of it, not detail: it stays, without the rest of
					// the aside (ADR Decision 621).
					replacement = "\uE000" + (char) (0xE100 + kept.size());
					kept.add(" (" + start.group() + ")");
				}
				aside.appendReplacement(out, Matcher.quoteReplacement(replacement));
			} while (aside.find());
			aside.appendTail(out);
			text = out.toString();
		}
		for (int i = kept.size() - 1; i >= 0; i--) {
			text = text.replace("\uE000" + (char) (0xE100 + i), kept.get(i));
		}
		return text;
	}

	/** Whether any of {@code cited} is an interaction, so a count of them says what is rated a reason to withhold. */
	private static boolean countsInteractions(List<SafetyWarning> cited) {
		for (SafetyWarning finding : cited) {
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The one sentence a client shows of an answer with no bottom line of its own, the whole answer collapsed under it
	 * (ADR Decision 519), counting what it cites as {@link #screenSummary} does, so no finding under it is out of view
	 * uncounted: <em>"Lamivudine: 1 contraindication."</em> — the drug first where every finding is about one and the
	 * sentence does not already name it; the interactions' rating said where any is an interaction. Kept apart from the
	 * answer's words, which it does not change.
	 */
	static String countedSummary(List<SafetyWarning> cited) {
		Set<String> drugs = new LinkedHashSet<String>();
		boolean interactions = false;
		for (SafetyWarning finding : cited) {
			drugs.add(finding.getDrug());
			interactions |= SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					&& !SafetyWarningReadings.statesOrdersSharingASubstance(finding);
		}
		String body = screenSummary(cited, 0, interactions ? null : "");
		if (drugs.size() != 1) {
			return body;
		}
		String drug = drugs.iterator().next();
		if (body.contains(drug)) {
			return body;
		}
		return drug + ": " + (Character.isDigit(body.charAt(0)) ? body
				: Character.toLowerCase(body.charAt(0)) + body.substring(1));
	}

	/**
	 * A screen's finding lines as its answer states them (ADR Decisions 493, 506): a line stating a reason to change one of
	 * her medications — a rated reason to withhold, an unrated rule, a contraindication — whole, first; then {@code
	 * groupLines}; then her orders sharing a substance, which the module ranks as a reason to change one of them too,
	 * where there are several as ONE line naming each substance ({@link #sharedSubstancesLine}); then every caution as ONE
	 * line saying they are in the safety warnings beside the answer ({@link #inTheWarningsLine}); then, where {@code
	 * drugsafety.maxPairWarnings} withheld pairs, how many ({@link #notShownLine}). The answer is read by a
	 * clinician who asked a short question, and the chips beside it state every finding in full: an answer that names
	 * its reasons to change a medication and counts the rest by rating answers any wording of a screen — "any major
	 * interactions?", "anything I shouldn't prescribe?" — without reading which one was asked. Where nothing comes before
	 * them and there is one caution line, it is stated whole instead, being no longer than its count. The count cites
	 * every finding it stands for, so the chips pass, which reads the answer's markers, publishes them all, and none is
	 * marked stated.
	 */
	private static List<String> briefScreenLines(List<SafetyWarning> findings, List<Integer> numbers, String[] clauses,
			List<String> lines, List<List<Integer>> lineFindings, List<String> groupLines, PairChipExtent pairs,
			Map<String, Integer> herOrderRecords) {
		List<String> whole = new ArrayList<String>();
		List<Integer> sharing = new ArrayList<Integer>();
		List<String> sharingLines = new ArrayList<String>();
		List<Integer> cautions = new ArrayList<Integer>();
		List<String> cautionLines = new ArrayList<String>();
		for (int n = 0; n < lines.size(); n++) {
			List<Integer> stated = lineFindings.get(n);
			boolean caution = true;
			boolean sharesASubstance = stated.size() == 1 && SafetyWarningReadings.statesOrdersSharingASubstance(findings.get(stated.get(0)));
			for (Integer i : stated) {
				caution &= STRENGTH_CAUTION.equals(clauses[i]) || STRENGTH_CAUTION_CURRENT_MEDICATION.equals(clauses[i]);
			}
			if (sharesASubstance) {
				sharing.add(stated.get(0));
				sharingLines.add(lines.get(n));
			} else if (caution) {
				cautions.addAll(stated);
				cautionLines.add(lines.get(n));
			} else {
				whole.add(lines.get(n));
			}
		}
		List<String> brief = new ArrayList<String>(whole);
		brief.addAll(groupLines);
		if (sharing.size() == 1) {
			brief.addAll(sharingLines);
		} else if (!sharing.isEmpty()) {
			brief.add(sharedSubstancesLine(findings, numbers, sharing, herOrderRecords));
		}
		if (brief.isEmpty() && cautionLines.size() == 1) {
			brief.addAll(cautionLines);
		} else if (!cautions.isEmpty()) {
			brief.add(inTheWarningsLine(findings, numbers, cautions, !brief.isEmpty()));
		}
		int withheld = pairs == null ? 0 : Math.max(0, pairs.getFound() - pairs.getReported());
		if (withheld > 0) {
			brief.add(notShownLine(withheld));
		}
		return brief;
	}

	/** Several of her orders sharing a substance, as one line (ADR Decision 493): <em>"Possible duplicate therapy — each in
	 *  more than one of this patient's active orders: Lamivudine [3] [35]; Stavudine [4] [36]. [117] [118]"</em>, each
	 *  substance followed by the records of the orders it is in (ADR Decision 589), as a finding's own line cites them.
	 *  Semicolons, because a combination's name carries "and" of its own. */
	static String sharedSubstancesLine(List<SafetyWarning> findings, List<Integer> numbers, List<Integer> sharing,
			Map<String, Integer> herOrderRecords) {
		List<String> names = new ArrayList<String>(sharing.size());
		StringBuilder markers = new StringBuilder();
		for (Integer i : sharing) {
			SafetyWarning finding = findings.get(i);
			// Every order each substance is in, a combination cited under each of its substances: "each in more than one"
			// is then seen of each.
			Set<Integer> orders = orderRecordsOf(finding, herOrderRecords);
			for (String display : finding.namedPartners()) {
				orders.addAll(everyRecordOf(herOrderRecords, display == null ? null : display.trim()));
			}
			StringBuilder name = new StringBuilder(finding.getDrug());
			for (Integer order : orders) {
				name.append(" [").append(order).append(']');
			}
			names.add(name.toString());
			markers.append(" [").append(numbers.get(i)).append(']');
		}
		return SHARED_SUBSTANCES_LEAD + String.join("; ", names) + "." + markers;
	}

	/** {@link #sharedSubstancesLine}'s words before the substances it names. */
	static final String SHARED_SUBSTANCES_LEAD = "Possible duplicate therapy — each in more than one of this patient's "
			+ "active orders: ";

	/**
	 * A screen's cautions as one line saying where they are (ADR Decision 506): <em>"Also in the safety warnings beside this
	 * answer: 9 interactions, each a caution (8 Moderate, 1 Minor) — Codeine with Nevirapine; … [121] …"</em> — "Also"
	 * only after another line. Counted as the screen counts pairs, a pair per order a line names; rated by each finding's
	 * own severity, an unrated caution as having none rated. Each drug is named once with every order its cautions name
	 * (ADR Decision 542): a count alone left a clinician who opened the details to find which of her drugs it was in the
	 * chips. Semicolons between cautions, because a combination's name carries "and" of its own.
	 */
	static String inTheWarningsLine(List<SafetyWarning> findings, List<Integer> numbers, List<Integer> cautions,
			boolean also) {
		Map<String, Integer> byRating = new LinkedHashMap<String, Integer>();
		for (String rating : new String[] { "Major", "Moderate", "Minor" }) {
			byRating.put(rating, 0);
		}
		int count = 0;
		boolean allInteractions = true;
		StringBuilder markers = new StringBuilder();
		Set<Integer> cited = new LinkedHashSet<Integer>();
		Map<String, Set<String>> partnersOf = new LinkedHashMap<String, Set<String>>();
		for (Integer i : cautions) {
			SafetyWarning finding = findings.get(i);
			partnersOf.computeIfAbsent(finding.getDrug(), d -> new LinkedHashSet<String>()).addAll(finding.namedPartners());
			int pairs = SafetyWarning.pairsOf(finding);
			count += pairs;
			allInteractions &= SafetyWarning.TYPE_INTERACTION.equals(finding.getType());
			String severity = finding.getSeverity();
			String rating = DrugSafetyText.isBlank(severity) || "unknown".equalsIgnoreCase(severity.trim())
					? "with no severity rated" : severity.trim();
			Integer seen = byRating.get(rating);
			byRating.put(rating, (seen == null ? 0 : seen) + pairs);
			if (cited.add(numbers.get(i))) {
				markers.append(" [").append(numbers.get(i)).append(']');
			}
		}
		List<String> named = new ArrayList<String>(partnersOf.size());
		for (Map.Entry<String, Set<String>> drug : partnersOf.entrySet()) {
			named.add(drug.getValue().isEmpty() ? drug.getKey()
					: drug.getKey() + " with " + String.join(", ", drug.getValue()));
		}
		List<String> ratings = new ArrayList<String>();
		for (Map.Entry<String, Integer> rating : byRating.entrySet()) {
			if (rating.getValue() > 0) {
				ratings.add(rating.getValue() + " " + rating.getKey());
			}
		}
		String noun = allInteractions ? (count == 1 ? "interaction" : "interactions") : (count == 1 ? "finding" : "findings");
		return (also ? ALSO_IN_THE_WARNINGS : IN_THE_WARNINGS) + count + " " + noun
				+ (count == 1 ? ", a caution (" : ", each a caution (") + String.join(", ", ratings) + ") — "
				+ String.join("; ", named) + "." + markers;
	}

	/** How {@link #inTheWarningsLine} opens where no line comes before it. */
	static final String IN_THE_WARNINGS = "In the safety warnings beside this answer: ";

	/** How {@link #inTheWarningsLine} opens after another line. */
	static final String ALSO_IN_THE_WARNINGS = "Also in the safety warnings beside this answer: ";

	/**
	 * How many interactions a screen found and does not show (ADR Decision 506): <em>"3 more interactions, rated no
	 * higher, are not shown."</em> — where {@code drugsafety.maxPairWarnings} withheld pairs, the extent
	 * having found more than it reported. Saying nothing told a clinician the patient had fewer interactions than the
	 * module had found. The screening arm ranks before it caps, so what it withholds is rated no higher than what it
	 * lists.
	 */
	static String notShownLine(int withheld) {
		return withheld + (withheld == 1 ? " more interaction, rated no higher, is"
				: " more interactions, rated no higher, are") + " not shown.";
	}

	/**
	 * {@code composed}, a module answer, without the lines that count or list findings rather than state them — {@link
	 * #inTheWarningsLine} and {@link #sharedSubstancesLine} (ADR Decisions 493, 506). Those lines cite every finding they
	 * stand for, so the chips pass publishes each, and state none of them: the chips beside the answer do, and the
	 * names {@link #inTheWarningsLine} gives each caution (ADR Decision 542) only say which they are. So the check
	 * naming every order a CITED finding covers that the answer leaves unnamed (ADR Decision 100) reads the answer without them, and does not name, under the last line, the orders of findings the answer
	 * only counted. The composer that writes them is the one place that knows their words.
	 */
	public static String withoutCountingLines(String composed) {
		if (composed == null) {
			return null;
		}
		List<String> kept = new ArrayList<String>();
		for (String line : composed.split("\n", -1)) {
			if (!line.startsWith(SHARED_SUBSTANCES_LEAD) && !line.startsWith(IN_THE_WARNINGS)
					&& !line.startsWith(ALSO_IN_THE_WARNINGS)) {
				kept.add(line);
			}
		}
		return String.join("\n", kept);
	}

	/** What a screen's answer does not cover, stated under its findings (ADR Decision 171). A screen states her
	 *  contraindications as well as her interactions, so {@link #BELOW_FLOOR_SCOPE}'s words would be false of it —
	 *  except where the question asks only about interactions, which states none and closes with those (ADR Decision
	 *  190). */
	static final String SCREEN_SCOPE = "Interactions the data does not rate, and anything beyond drug interactions and "
			+ "contraindications, are not covered.";

	/** Her orders were read and she has exactly ONE active order, of at most one substance the data screened — an order
	 *  carrying several substances (a combination) screened those against each other, and is the screen note's, never
	 *  this (ADR Decision 178) — or several started orders that are ONE prescription written again, which is one
	 *  medication ({@link #onePrescription}, ADR Decision 663). */
	private static boolean hasOneActiveOrder(PatientClinicalContext context, Set<Object> screenedSubstances) {
		return hasOneActiveOrder(context, screenedSubstances.size());
	}

	private static boolean hasOneActiveOrder(PatientClinicalContext context, int screened) {
		return context != null && screened <= 1 && context.activeDrugOrdersRead()
				&& onePrescription(context.getActiveDrugOrders());
	}

	/** Whether {@code orders} are one active medication: one order, or several started orders of one prescription
	 *  ({@link DrugSafetyValidator#prescriptionCount}, ADR Decision 663). */
	private static boolean onePrescription(List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return orders.size() == 1 || orders.size() > 1 && DrugSafetyValidator.prescriptionCount(orders) == 1
				&& !DrugSafetyValidator.anyHasNotStarted(orders);
	}

	/** {@code "This patient has one active medication order, NAME (started …), so there is no other active medication to
	 *  "} — or, for repeat orders of one prescription, {@code "… one active medication, NAME (N orders, started …) …"}
	 *  (ADR Decision 663) — followed by {@code verb}; the opening of a screen or a duplicate-therapy question with one
	 *  active medication. A single order that has not started is a scheduled order (issue #553). */
	private static String oneMedicationOpening(List<PatientClinicalContext.ActiveDrugOrder> orders, String verb) {
		PatientClinicalContext.ActiveDrugOrder order = orders.get(0);
		String display = order.getDisplay();
		String name = order.hasKnownName() && !DrugSafetyText.isBlank(display) ? display.trim()
				: "recorded only by its codes";
		// A started order says when, so one left unstopped for years is not read as taken today (ADR Decision 621).
		String start = whenTheyStarted(orders);
		if (orders.size() > 1) {
			return "This patient has one active medication, " + name + " (" + orders.size() + " orders"
					+ (start == null ? "" : ", " + start) + "), so there is no other active medication to " + verb;
		}
		return order.hasStarted()
				? "This patient has one active medication order, " + name + (start == null ? "" : " (" + start + ")")
						+ ", so there is no other active medication to " + verb
				: "This patient has one medication order, " + name + " ("
						+ OrderStart.scheduledToStart(order.getScheduledStart())
						+ "), so there is no other active medication to " + verb;
	}

	/** Her orders were read and she has no active drug in any form — no order, no flattened name or code (issue #118's
	 *  shape still records a medication). */
	private static boolean hasNoActiveDrug(PatientClinicalContext context) {
		return context.activeDrugOrdersRead() && context.getActiveDrugOrders().isEmpty()
				&& context.getActiveDrugNames().isEmpty() && context.getActiveDrugAtcCodes().isEmpty();
	}

	/**
	 * The module's answer to a screen of her medications that related nothing (ADR Decision 162), or {@code null}
	 * where the model answers. Where the screen note was injected — two or more of her substances compared and no
	 * pair related, the note's own gate — the answer is the note's words, cited, then any finding that her own orders
	 * share a substance as a line (ADR Decision 159); the note is a statement about what the SCREEN did, and stating
	 * it whole keeps the floor and the class limit the model dropped when it quoted it. With no active drug in any
	 * form and her orders read: <em>"This patient has no active medication orders, so there are none to check against
	 * each other."</em> With ONE active order, read and raising no finding: <em>"This patient has one active medication
	 * order, Aspirin 81mg, so there is no other active medication to check it against."</em> (ADR Decision 178). With ONE
	 * substance in several orders, each identified and started: <em>"This patient's 2 active medication orders are all
	 * Metronidazole, so there is no other active medication to check it against."</em>, then the finding that they share
	 * it (ADR Decision 228). Anything else — a contraindication finding among them — keeps the model call.
	 */
	private static String composeFromAScreenThatRelatedNothing(String question, Integer screenNoteIndex, int screened,
			PairChipExtent screen, List<SafetyWarning> findings, List<Integer> findingNumbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, PatientClinicalContext context, int unidentified) {
		// Her own records directly conflicting with her orders are no pair the screen relates (ADR Decision 236): on a
		// safety question what the screen found is answered from the rest, and they follow it. A question asking only about
		// interactions states them after it under their own lead (ADR Decision 303): the model answered it "No — X should be
		// changed".
		List<SafetyWarning> contraindications = new ArrayList<SafetyWarning>();
		List<Integer> contraindicationNumbers = new ArrayList<Integer>();
		List<SafetyWarning> rest = new ArrayList<SafetyWarning>();
		List<Integer> restNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			boolean herOwnConflict = SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())
					&& finding.isAboutACurrentMedication();
			(herOwnConflict ? contraindications : rest).add(finding);
			(herOwnConflict ? contraindicationNumbers : restNumbers).add(findingNumbers.get(i));
		}
		String opening = noPairOpening(screenNoteIndex, screened, screen, rest, restNumbers, orderRecordNumbers, herOrderRecords,
				context, unidentified);
		// Opened by the screen note, the answer opens with its bottom line above it (ADR Decision 512); the one-line
		// openings — no order, one order, none identified — are their own bottom line.
		String summary = opening != null && screenNoteIndex != null && onlyHerOwnOrdersSharingASubstance(rest)
				? screenSummary(findings, 0, noPairOpener(screen)) + "\n" : "";
		if (opening == null || contraindications.isEmpty()) {
			return opening == null ? null : summary + opening;
		}
		if (!statesHerOwnConflicts(question)) {
			StringBuilder apart = new StringBuilder(summary).append(opening).append("\n").append(BEYOND_INTERACTIONS_LEAD);
			for (int i = 0; i < contraindications.size(); i++) {
				apart.append("\n").append(findingLine(contraindications.get(i), contraindicationNumbers.get(i),
						orderRecordNumbers, herOrderRecords, false));
			}
			return apart.toString();
		}
		String stated = composeFromFindings(contraindications, contraindicationNumbers, orderRecordNumbers, herOrderRecords,
				false, null, Lead.of(question, Collections.<DrugReference> emptyList()), SCREEN_SCOPE);
		return stated == null ? null : summary + opening + "\n" + stated;
	}

	/**
	 * When {@code orders} started — <em>"started 2006-04-10"</em>, <em>"started 2006-04-10 and 2026-01-05"</em>, a day
	 * several share said once — for a module answer naming them as her active medications (ADR Decision 621), or
	 * {@code null} where any of them has not started or its start was not read: never a start for some of them only.
	 */
	static String whenTheyStarted(List<PatientClinicalContext.ActiveDrugOrder> orders) {
		List<java.util.Date> starts = new ArrayList<java.util.Date>();
		Set<String> days = new HashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			if (order.getStartedOn() == null) {
				return null;
			}
			if (days.add(isoDay(order.getStartedOn()))) {
				starts.add(order.getStartedOn());
			}
		}
		// Oldest first, whatever order the orders came in.
		Collections.sort(starts);
		return starts.isEmpty() ? null : PatientChartSerializer.startedOn(starts);
	}

	/** {@link #composeFromAScreenThatRelatedNothing}'s answer to what the screen found, her own conflicts set apart. */
	private static String noPairOpening(Integer screenNoteIndex, int screened, PairChipExtent screen, List<SafetyWarning> findings,
			List<Integer> findingNumbers, Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords,
			PatientClinicalContext context, int unidentified) {
		if (screenNoteIndex != null && onlyHerOwnOrdersSharingASubstance(findings)) {
			String note = screenNoteAnswerWords(screened, screen, herOrderRecords) + " [" + screenNoteIndex + "]";
			// Several, as one line, as a screen that related pairs states them (ADR Decision 493).
			if (findings.size() > 1) {
				List<Integer> all = new ArrayList<Integer>(findings.size());
				for (int i = 0; i < findings.size(); i++) {
					all.add(Integer.valueOf(i));
				}
				return note + "\n" + sharedSubstancesLine(findings, findingNumbers, all, herOrderRecords);
			}
			return withHerOwnOrdersSharingASubstance(note, findings, findingNumbers, orderRecordNumbers, herOrderRecords);
		}
		if (findings.isEmpty() && hasNoActiveDrug(context)) {
			return "This patient has no active medication orders, so there are none to check against each other.";
		}
		// Orders, and none the data identifies: none could be compared, and the closing line names them (ADR Decision 215).
		if (findings.isEmpty() && noneOfHerOrdersIdentified(context, screened, unidentified)) {
			return noneIdentifiedOpening(context) + "so there are none to check against each other.";
		}
		// ONE order has no pair to screen (ADR Decision 178).
		// Repeat orders of one prescription are one medication too (ADR Decision 663).
		if (findings.isEmpty() && hasOneActiveOrder(context, screened)) {
			return oneMedicationOpening(context.getActiveDrugOrders(), "check it against.");
		}
		// ONE substance in several orders, every order identified and started, has no pair to screen either, and the
		// finding that the orders share it follows (ADR Decision 228).
		if (screenNoteIndex == null && screened == 1 && unidentified == 0 && !findings.isEmpty()
				&& onlyHerOwnOrdersSharingASubstance(findings) && context.activeDrugOrdersRead()
				&& context.getActiveDrugOrders().size() > 1
				&& !DrugSafetyValidator.anyHasNotStarted(context.getActiveDrugOrders())) {
			String start = whenTheyStarted(context.getActiveDrugOrders());
			return withHerOwnOrdersSharingASubstance("This patient's " + context.getActiveDrugOrders().size()
					+ " active medication orders are all " + findings.get(0).getDrug() + (start == null ? "" : " (" + start + ")")
					+ ", so there is no other active medication to check it against.", findings, findingNumbers,
					orderRecordNumbers, herOrderRecords);
		}
		return null;
	}

	/**
	 * The closing line of a composed answer beside active orders the drug data does not identify (ADR Decision 161):
	 * <em>"Not checked: 1 active order the drug data does not identify — Marevan. Whether it is the drug asked about is
	 * not established."</em> — or, after a screen, that they were not screened. Each order by the name it displays, a
	 * display shared by several orders once with their count, and an order recorded only by its codes said so — joined
	 * by semicolons, because a display can carry a comma of its own ("Polio vaccination, oral", on the demo). It
	 * states what the module did NOT check; the lines above it are what it did.
	 */
	/**
	 * Whether a check of her allergies bears on {@code question} (ADR Decision 388): it asks about her allergies, whether to
	 * give a drug — one, two together, one instead of another, a drug class — whether a drug is safe, or for a screen of
	 * her medications not only for their interactions. Not whether she is on a drug of a class, whether to stop, continue
	 * or change the dose of a drug, nor only what interacts: the closing line of Decision 223 says what that check did not
	 * compare, and is no answer to a question it does not bear on.
	 */
	private static boolean anAllergyCheckBearsOn(String question, List<DrugReference> questionDrugs, String namedClass,
			DrugReferenceService service) {
		if (QueryScopeRouter.asksAboutAllergies(question)) {
			return true;
		}
		if (questionDrugs.isEmpty()) {
			if (namedClass != null && service != null) {
				return QueryScopeRouter.proposesADrugClass(question,
					DrugClassTerms.termsOf(namedClass, service.getCrossReactivityGroups()));
			}
			return QueryScopeRouter.isInteractionScreening(question) && !QueryScopeRouter.asksOnlyAboutInteractions(question);
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		return questionProposes(question, questionDrugs) || QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(words)
				|| QueryScopeRouter.asksWhetherToGiveDrugsTogether(words) || QueryScopeRouter.asksWhetherToSwitchADrug(words)
				|| QueryScopeRouter.asksWhetherToGiveADrugInsteadOfAnother(words);
	}

	/**
	 * The closing line of a composed answer beside recorded drug allergies the drug data does not identify (ADR Decision
	 * 223): <em>"Not checked: a recorded allergy the drug data does not identify — penicillins. Whether it covers Amoxicillin
	 * is not established."</em> Each allergy as the chart records it, joined by semicolons; "the drugs asked about" for
	 * several drugs, and "one of this patient's medications" for a screen.
	 */
	static String uncheckedAllergiesLine(List<String> allergens, List<DrugReference> questionDrugs) {
		Set<Object> substances = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			substances.add(entry.substanceGroupKey());
		}
		String covered = questionDrugs.isEmpty() ? "one of this patient's medications"
				: substances.size() == 1 ? questionDrugs.get(0).displayLabel() : "the drugs asked about";
		int k = allergens.size();
		return "Not checked: " + (k == 1 ? "a recorded allergy" : k + " recorded allergies")
				+ " the drug data does not identify — " + String.join("; ", allergens) + ". Whether "
				+ (k == 1 ? "it covers " : "one of them covers ") + covered + " is not established.";
	}

	static String unidentifiedOrdersLine(List<PatientClinicalContext.ActiveDrugOrder> orders, boolean screen) {
		int k = orders.size();
		String head = "Not checked: " + k + (k == 1 ? " active order" : " active orders")
				+ " the drug data does not identify — " + unidentifiedOrderNames(orders) + ". ";
		if (screen) {
			// "Not checked" already says it was not screened (ADR Decision 493).
			return head.trim();
		}
		return head + "Whether " + (k == 1 ? "it" : "one of them") + " is the drug asked about is not established.";
	}

	/** The names {@link #unidentifiedOrdersLine} gives the orders the drug data does not identify, each once with its
	 *  count of orders, joined by semicolons. */
	static String unidentifiedOrderNames(List<PatientClinicalContext.ActiveDrugOrder> orders) {
		return unidentifiedOrderNames(orders, true);
	}

	/** As above, each name's count of orders said only where {@code counted}. */
	static String unidentifiedOrderNames(List<PatientClinicalContext.ActiveDrugOrder> orders, boolean counted) {
		Map<String, Integer> byName = new LinkedHashMap<String, Integer>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			String display = order.getDisplay();
			String name = order.hasKnownName() && !DrugSafetyText.isBlank(display) ? display.trim()
					: "an order recorded only by its codes";
			Integer seen = byName.get(name);
			byName.put(name, seen == null ? 1 : seen + 1);
		}
		List<String> names = new ArrayList<String>(byName.size());
		for (Map.Entry<String, Integer> entry : byName.entrySet()) {
			names.add(counted && entry.getValue() > 1 ? entry.getKey() + " (" + entry.getValue() + " orders)" : entry.getKey());
		}
		return String.join("; ", names);
	}

	/**
	 * One finding as a line of a composed answer: a proposal's brief line or a screen's whole body, any
	 * current-medication referent, the finding's record number and the records of her orders it is about. The one
	 * rendering {@link #composeFromFindings} and {@link #withHerOwnOrdersSharingASubstance} share, so a finding is
	 * stated alike under either.
	 */
	private static String findingLine(SafetyWarning finding, Integer number, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, boolean proposal) {
		return findingLine(finding, number, orderRecordNumbers, herOrderRecords, proposal, null);
	}

	/** As above, with {@code interactingSubstance} — where not null — stated after the body as {@link
	 *  #INTERACTING_SUBSTANCE_OPENING}{@code + substance + "."}: see {@link #interactingSubstancesOfSharedOrders}. */
	private static String findingLine(SafetyWarning finding, Integer number, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, boolean proposal, String interactingSubstance) {
		return findingLine(finding, number, orderRecordNumbers, herOrderRecords, proposal, interactingSubstance, false);
	}

	/** As above; {@code saidOnce} leaves out the two sentences a screen's count says of every contraindication line
	 *  instead ({@link #contraindicationsAllCurrentAndUnrated}, ADR Decision 191). */
	private static String findingLine(SafetyWarning finding, Integer number, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, boolean proposal, String interactingSubstance, boolean saidOnce) {
		return findingLine(finding, number, orderRecordNumbers, herOrderRecords, proposal, interactingSubstance, saidOnce,
				false);
	}

	/** As above; {@code severitySaidOnce} leaves out {@link #FINDING_NO_SEVERITY} on this line whatever its type, the
	 *  answer's count having said it (ADR Decision 194). */
	private static String findingLine(SafetyWarning finding, Integer number, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, boolean proposal, String interactingSubstance, boolean saidOnce,
			boolean severitySaidOnce) {
		boolean currentMedicationContraindication = isCurrentMedicationContraindication(finding);
		boolean onceForThis = saidOnce && SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType());
		// A recorded allergy to the drug itself has no severity to rate, and beside rated lines the sentence read as the
		// least of them (ADR Decision 192). The record the model reads keeps it.
		String line = findingBody(finding, withOrderCounts(proposal ? briefDetail(finding) : finding.getDetail(), finding),
				orderRecordNumbers, true, onceForThis || severitySaidOnce || SafetyWarningReadings.isARecordedAllergyToItsOwnDrug(finding))
				+ (currentMedicationContraindication && !onceForThis ? COMPOSED_CURRENT_MEDICATION_REFERENT : "")
				+ (interactingSubstance == null ? "" : INTERACTING_SUBSTANCE_OPENING + interactingSubstance + ".")
				+ alsoInOtherOrders(finding)
				+ " [" + number + "]";
		return line + orderRecordMarkers(finding, herOrderRecords, ChartSearchAiUtils.citedIndexes(line));
	}

	/**
	 * {@link #SAME_INTERACTION_OPENING} and the other orders standing behind the one partner {@code finding} names by an
	 * order's own display ({@code SafetyWarning.partnerOrdersUnderOtherNames()}), each counted as Decision 555 counts the
	 * one it names — <em>" The same interaction holds of active order Rifampicin isoniazid pyrazinamide and ethambutol (2
	 * orders)."</em> — or nothing (ADR Decision 556). The line cites those orders' records already; this names them. A
	 * finding naming several partners states nothing: which of them the orders stand behind would be a guess.
	 */
	private static String alsoInOtherOrders(SafetyWarning finding) {
		if (SafetyWarningReadings.partnerOrdersUnderOtherNames(finding).isEmpty() || finding.namedPartners().size() != 1) {
			return "";
		}
		List<String> named = new ArrayList<String>();
		for (Map.Entry<String, Integer> other : SafetyWarningReadings.partnerOrdersUnderOtherNames(finding).entrySet()) {
			named.add(other.getKey() + (other.getValue().intValue() > 1 ? " (" + other.getValue() + " orders)" : ""));
		}
		return SAME_INTERACTION_OPENING + DrugSafetyValidator.ACTIVE_ORDER_NOUN + (named.size() > 1 ? "s " : " ")
				+ DrugSafetyValidator.joinPartners(named) + ".";
	}

	/** How a composed line names the other orders carrying the substance of the partner it names by one order's display
	 *  — see {@link #alsoInOtherOrders}. Distinct from {@link #SAME_OF_FORMS_OPENING}, which {@link #withEachFormStatedOnce}
	 *  reads. */
	static final String SAME_INTERACTION_OPENING = " The same interaction holds of ";

	/** How a composed line names the substance of a combination order it is about — see {@link
	 *  #interactingSubstancesOfSharedOrders}. */
	static final String INTERACTING_SUBSTANCE_OPENING = " The interacting substance is ";

	/** How a composed line states that its finding holds alike of another form of the drug asked about — see {@link
	 *  #withEachFormStatedOnce}. */
	static final String SAME_OF_FORMS_OPENING = " The same holds of ";

	/** A line's trailing markers, apart from what it says. */
	private static final Pattern LINE_MARKERS = Pattern.compile("^(.*?)((?: \\[\\d+\\])+)$");

	/**
	 * {@code lines}, the lines of the findings at {@code indexes} of {@code findings} in that order, with each finding that
	 * an earlier one's states word for word but for which of {@code forms} it names — the rows of one drug the question
	 * named by one name, such as the two forms of tenofovir — stated by that earlier line: <em>"… The same holds of
	 * Tenofovir alafenamide."</em>, its finding's marker after the earlier one's and its records' among theirs (ADR Decision
	 * 291). Word for word means the whole finding, its mechanism with it, so a form whose rating or hazard differs keeps a
	 * line of its own, as ADR Decision 175 keeps the substances of one order apart.
	 */
	private static List<String> withEachFormStatedOnce(List<SafetyWarning> findings, List<Integer> numbers,
			List<Integer> indexes, List<String> lines, Collection<String> forms) {
		if (forms.size() < 2 || lines.size() < 2) {
			return lines;
		}
		Map<String, Integer> firstOf = new LinkedHashMap<String, Integer>();
		List<String> bodies = new ArrayList<String>();
		List<String> originals = new ArrayList<String>();
		List<String> named = new ArrayList<String>();
		List<List<String>> alike = new ArrayList<List<String>>();
		List<List<Integer>> findingNumbers = new ArrayList<List<Integer>>();
		List<Set<Integer>> records = new ArrayList<Set<Integer>>();
		for (int k = 0; k < lines.size(); k++) {
			SafetyWarning finding = findings.get(indexes.get(k));
			Matcher markers = LINE_MARKERS.matcher(lines.get(k));
			String form = null;
			for (String candidate : forms) {
				if (lines.get(k).contains(candidate) && (form == null || candidate.length() > form.length())) {
					form = candidate;
				}
			}
			String body = markers.matches() ? markers.group(1) : lines.get(k);
			Integer number = numbers.get(indexes.get(k));
			Set<Integer> itsRecords = new TreeSet<Integer>(markers.matches() ? ChartSearchAiUtils.citedIndexes(markers.group(2))
					: Collections.<Integer> emptySet());
			itsRecords.remove(number);
			String key = null;
			if (form != null && finding.getDetail() != null) {
				key = body.replace(form, "\u0001") + "\u0002" + finding.getDetail().replace(form, "\u0001") + "\u0002"
						+ finding.getType() + "\u0002" + finding.getSeverity();
			}
			Integer earlier = key == null ? null : firstOf.get(key);
			if (earlier != null && !named.get(earlier).equals(form) && !alike.get(earlier).contains(form)) {
				alike.get(earlier).add(form);
				findingNumbers.get(earlier).add(number);
				records.get(earlier).addAll(itsRecords);
				continue;
			}
			if (key != null && earlier == null) {
				firstOf.put(key, bodies.size());
			}
			bodies.add(body);
			originals.add(lines.get(k));
			named.add(form);
			alike.add(new ArrayList<String>());
			findingNumbers.add(new ArrayList<Integer>(Collections.singletonList(number)));
			records.add(itsRecords);
		}
		if (bodies.size() == lines.size()) {
			return lines;
		}
		List<String> out = new ArrayList<String>(bodies.size());
		for (int k = 0; k < bodies.size(); k++) {
			if (alike.get(k).isEmpty()) {
				out.add(originals.get(k));
				continue;
			}
			StringBuilder line = new StringBuilder(bodies.get(k)).append(SAME_OF_FORMS_OPENING)
					.append(DrugSafetyValidator.joinPartners(alike.get(k))).append('.');
			for (Integer number : findingNumbers.get(k)) {
				line.append(" [").append(number).append(']');
			}
			for (Integer record : records.get(k)) {
				line.append(" [").append(record).append(']');
			}
			out.add(line.toString());
		}
		return out;
	}

	/** The names the drugs a question asks about by one name for several substances go by in a line — each of their rows'
	 *  (ADR Decision 291); none for a drug of one substance. */
	private static Set<String> formsOf(Collection<AskedDrug> drugs) {
		Set<String> forms = new LinkedHashSet<String>();
		for (AskedDrug drug : drugs) {
			if (drug.substances.size() > 1) {
				for (DrugReference row : drug.rows) {
					if (row.displayLabel() != null) {
						forms.add(row.displayLabel());
					}
					if (row.getName() != null) {
						forms.add(row.getName());
					}
				}
			}
		}
		return forms;
	}

	/** The drugs {@code findings} are about, by the name each states it under, but her own orders sharing a substance — the
	 *  forms of a drug asked about by one name, where each finding is about one of them (ADR Decision 291). */
	private static Set<String> formsOfFindings(List<SafetyWarning> findings) {
		Set<String> forms = new LinkedHashSet<String>();
		for (SafetyWarning finding : findings) {
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding) && finding.getDrug() != null) {
				forms.add(finding.getDrug());
			}
		}
		return forms;
	}

	/**
	 * The lines of the findings at positions {@code stated} of {@code findings}, in that order, brief where {@code proposal}
	 * is — each naming the substance of her combination order it is about where {@link
	 * #interactingSubstancesOfSharedOrders} names one among them, as {@link #composeFromFindings} and {@link
	 * #composeAboutHerOwnMedication} name it themselves. Every other answer listing a drug's findings against her orders
	 * states them through this (ADR Decision 288): one that did not printed
	 * <em>"Rifampicin (rifampin) interacts with active order Lopinavir / ritonavir 200mg/50mg — Major."</em> twice, once for
	 * each substance of that order.
	 */
	private static List<String> findingLines(List<SafetyWarning> findings, List<Integer> numbers, List<Integer> stated,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, boolean proposal) {
		List<SafetyWarning> ofThem = new ArrayList<SafetyWarning>(stated.size());
		for (Integer i : stated) {
			ofThem.add(findings.get(i));
		}
		Map<SafetyWarning, String> substances = interactingSubstancesOfSharedOrders(ofThem);
		List<String> lines = new ArrayList<String>(stated.size());
		for (Integer i : stated) {
			lines.add(findingLine(findings.get(i), numbers.get(i), orderRecordNumbers, herOrderRecords, proposal,
					substances.get(findings.get(i))));
		}
		return lines;
	}

	/**
	 * The positions in {@code findings} of what a safety question about a drug she already takes is answered with (ADR
	 * Decision 193), or none where the module does not answer it: the question resolves ONE substance, it is one her
	 * orders carry ({@code herSubstances}), it asks whether to give it, whether it interacts or — ADR Decision 202 —
	 * whether she is on it or about it beside her other medications ({@link #asksWhetherSheIsOnIt}, {@link
	 * #asksAboutItBesideHerMedications}), and the check raised an interaction about it relating it to another of her
	 * orders — or, since ADR Decision 208, a contraindication about it. Those findings are every one whose subject is that
	 * substance and that is not about another of her medications; each must state a clause {@link #strengthRank} reads.
	 * Without an interaction or a contraindication about it the model answers — the module states findings, never a
	 * clearance.
	 */
	private static List<Integer> aboutHerOwnMedication(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, Set<String> itsOwnOrders, List<DrugReference> companions) {
		Set<Object> asked = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		// And the other substances of the combination order she takes it in (ADR Decision 292).
		Set<Object> ofItsOrder = new HashSet<Object>(asked);
		for (DrugReference companion : companions) {
			ofItsOrder.add(companion.substanceGroupKey());
		}
		// One substance, or one product named whole whose substances are hers — her combination order (ADR Decision 372).
		// Or about it beside a group of her medications the question names (ADR Decision 383).
		if (asked.size() != 1 && !namesOneProduct(question, questionDrugs) || !herSubstances.containsAll(asked)
				|| !questionProposes(question, questionDrugs) && !asksWhetherItInteracts(question, questionDrugs)
						&& !asksWhetherSheIsOnIt(question, questionDrugs)
						&& !asksAboutItBesideHerMedications(question, questionDrugs)
						&& !asksAboutItBesideAGroupOfHerMedications(question, questionDrugs)) {
			return new ArrayList<Integer>();
		}
		return aboutHerOwnSubstance(findings, ofItsOrder, itsOwnOrders);
	}

	/**
	 * {@link #aboutHerOwnMedication}'s findings, whatever the question: every one whose subject is among {@code ofItsOrder}
	 * and that is not about another of her medications, where one is an interaction relating it to another of her orders or
	 * a contraindication about it, and each states a clause {@link #strengthRank} reads; none otherwise.
	 */
	private static List<Integer> aboutHerOwnSubstance(List<SafetyWarning> findings, Set<Object> ofItsOrder,
			Set<String> itsOwnOrders) {
		List<Integer> about = new ArrayList<Integer>();
		boolean interaction = false;
		boolean contraindication = false;
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (finding.isAboutAnotherOfHerMedications() || SafetyWarningReadings.subjectRows(finding).isEmpty()) {
				continue;
			}
			boolean ofIt = true;
			for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
				ofIt &= ofItsOrder.contains(row.substanceGroupKey());
			}
			if (!ofIt) {
				continue;
			}
			if (strengthRank(strengthClause(finding)) < 0) {
				return new ArrayList<Integer>();
			}
			// A pair: not the finding that her orders already carry it (issue #548), which is typed an interaction too, nor
			// the one that it is in two or more of her orders (issue #477), which relates it to no OTHER order (ADR
			// Decision 206).
			interaction |= SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& SafetyWarningReadings.alreadyOrdered(finding) == null && !namesOnlyItsOwnOrders(finding, itsOwnOrders);
			// Or a contraindication about it — a recorded allergy to the drug she takes, or to its class — which the
			// module states as it states one beside interactions (ADR Decision 208).
			contraindication |= SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType());
			about.add(i);
		}
		return interaction || contraindication ? about : new ArrayList<Integer>();
	}

	/**
	 * The module's answer to a safety question about a drug she already takes (ADR Decision 193): <em>"Ibuprofen is one
	 * of this patient's active medications (Advil 400mg [10]). 8 interactions with this patient's other active
	 * medications:"</em>, then the drug's findings strongest first in a screen's brief lines, then the scope. The order
	 * in the lead is the one the finding that the drug is already in her orders names ({@code
	 * SafetyWarning.alreadyOrdered()}, issue #548); that finding is a proposal's ("adding it would duplicate that
	 * order") and is not stated as a line. Where no finding names them — a question whether it interacts, or whether she
	 * is on it — the lead names {@code herOrders} instead ({@link #herStartedOrdersOf}, ADR Decision 202); where none of
	 * her orders of it has started it says so, with when each starts ({@code herScheduledOrders}). Never a verdict: no
	 * "safe", no "change it".
	 */
	private static String composeAboutHerOwnMedication(List<SafetyWarning> findings, List<Integer> numbers,
			List<Integer> about, Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords,
			Set<String> itsOwnOrders, String herOrders, String herScheduledOrders, String askedLabel,
			List<String> companionLabels) {
		String drug = null;
		String orders = "";
		List<Integer> stated = new ArrayList<Integer>();
		int interactions = 0;
		int contraindications = 0;
		int sharing = 0;
		for (Integer i : about) {
			SafetyWarning finding = findings.get(i);
			drug = drug == null ? finding.getDrug() : drug;
			if (SafetyWarningReadings.alreadyOrdered(finding) != null) {
				// The orders it names, each cited by the record orderRecordNumbers resolved for its display.
				List<String> named = new ArrayList<String>();
				for (String display : finding.namedPartners()) {
					Integer number = herOrderRecords.get(display == null ? null : display.trim());
					named.add(display + (number == null ? "" : " [" + number + "]"));
				}
				orders = named.isEmpty() ? "" : " (" + DrugSafetyValidator.joinPartners(named) + ")";
				continue;
			}
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding) || namesOnlyItsOwnOrders(finding, itsOwnOrders)) {
				sharing++;
			} else if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				interactions += SafetyWarning.pairsOf(finding);
			} else {
				contraindications++;
			}
			stated.add(i);
		}
		final Map<Integer, Integer> rank = new HashMap<Integer, Integer>();
		List<SafetyWarning> statedFindings = new ArrayList<SafetyWarning>();
		for (Integer i : stated) {
			rank.put(i, strengthRank(strengthClause(findings.get(i))));
			statedFindings.add(findings.get(i));
		}
		// The lead has said the drug is hers; where every contraindication is unrated too, the count says that once and
		// the lines say neither (ADR Decision 191's rule).
		boolean saidOnce = contraindicationsAllCurrentAndUnrated(statedFindings);
		Collections.sort(stated, Comparator.comparingInt(rank::get));
		// How many of the interactions carry no rating, said once here and not on each line (ADR Decision 194).
		int unrated = 0;
		for (Integer i : stated) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& !namesOnlyItsOwnOrders(finding, itsOwnOrders) && statesNoSeverity(finding)) {
				unrated += SafetyWarning.pairsOf(finding);
			}
		}
		boolean unratedSaidOnce = unrated > 0;
		List<String> counts = new ArrayList<String>();
		// No interaction count where there is none: "0 interactions" would read as a clearance (ADR Decision 208).
		// Beside another count, "unrated" qualifies its own noun, as in a screen's count (ADR Decision 279).
		boolean several = (interactions > 0 ? 1 : 0) + (contraindications > 0 ? 1 : 0) + (sharing > 0 ? 1 : 0) > 1;
		boolean allUnrated = unrated > 0 && unrated == interactions;
		if (interactions > 0) {
			counts.add(interactions + (allUnrated && several ? " unrated" : "")
				+ (interactions == 1 ? " interaction" : " interactions")
				+ " with this patient's other active medications"
				+ (unrated == 0 || allUnrated && several ? ""
						: allUnrated ? (interactions == 1 ? ", with no severity rated" : ", none with a severity rated")
								: ", " + unrated + " of them with no severity rated"));
		}
		if (contraindications > 0) {
			counts.add(contraindications + (saidOnce && several ? " unrated" : "")
					+ (contraindications == 1 ? " contraindication" : " contraindications")
					+ (!saidOnce || several ? "" : contraindications == 1 ? ", with no severity rated" : ", none with a severity rated"));
		}
		if (sharing > 0) {
			counts.add("its substance in more than one of this patient's orders");
		}
		List<String> lines = new ArrayList<String>();
		// Only a proposal raises the finding that names her orders of it; any other question names them from her orders
		// (ADR Decision 202), so the lead says which prescription the drug is — and where none of them has started, that
		// it is not yet one of her active medications, and when it starts.
		// Named as asked where the order she takes it in carries other substances, whose findings come with it, and the lead
		// says which (ADR Decision 292).
		String named = askedLabel != null ? askedLabel : drug;
		String lead = herOrders.isEmpty() && !herScheduledOrders.isEmpty()
				? named + NOT_YET_STARTED_LEAD + herScheduledOrders
				: named + OWN_MEDICATION_LEAD + (orders.isEmpty() ? herOrders : orders)
						+ (companionLabels.isEmpty() ? ""
								: TAKEN_WITH_OPENING + DrugSafetyValidator.joinPartners(companionLabels) + " in the same order");
		lines.add(lead + ". " + String.join(", and ", counts) + ":");
		// Two findings about one combination order say which of its substances each is about, as a proposal's lines do:
		// bare, "rifampicin interacts with active order Isoniazid / pyrazinamide / rifampin" twice read as the drug
		// interacting with itself (ADR Decision 214).
		// Over the findings relating a pair: that her orders carry the drug relates it to none of them (ADR Decision 206), and,
		// grouped with them, left the substances of her combination unnamed (ADR Decision 556).
		List<SafetyWarning> pairFindings = new ArrayList<SafetyWarning>();
		for (SafetyWarning finding : statedFindings) {
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding) && !namesOnlyItsOwnOrders(finding, itsOwnOrders)) {
				pairFindings.add(finding);
			}
		}
		Map<SafetyWarning, String> substances = interactingSubstancesOfSharedOrders(pairFindings);
		for (Integer i : stated) {
			SafetyWarning finding = findings.get(i);
			lines.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true,
					substances.get(finding), saidOnce,
					unratedSaidOnce && SafetyWarning.TYPE_INTERACTION.equals(finding.getType())));
		}
		lines.add(contraindications > 0 ? SCREEN_SCOPE : BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/**
	 * The module's answer to a question about a drug she already takes that the interaction check relates to her other
	 * orders only BELOW the severity floor (ADR Decision 204), or {@code null} where the model answers: <em>"Nevirapine
	 * is one of this patient's active medications (Nevirapine 200mg [4]). The interaction data gives no rated reason to
	 * change it: it lists Nevirapine against two of this patient's other orders, none with a severity on file. [7]"</em>,
	 * then {@link #BELOW_FLOOR_SCOPE}. {@link #composeFromBelowFloor}'s sentence for a drug proposed, turned to one she
	 * takes — the model answered Mogan Kamwara's own nevirapine "Adding it would duplicate that order" and, under another
	 * wording, "Nevirapine can be given". Never a clearance: the bottom line is the interaction DATA's, and only where
	 * nothing else about the drug was found.
	 *
	 * <p>Fail-closed: one substance, hers, with a started order, asked about in one of Decision 193's or 202's shapes;
	 * no pair above the floor and at least one below it, every one statable ({@code BelowFloorRows}); her allergy
	 * records checked ({@code contraindicationsChecked}); no finding about the drug but the one saying her orders
	 * already carry it, which this lead states; and the drug's own reference record in the chart, which it cites. A
	 * finding that another of her drugs is in several of her orders is stated under the statement, before the scope
	 * (ADR Decision 212).
	 *
	 * <p>Where {@code scopedToHerMedications}, the statement opens <em>"Against this patient's other medications, the
	 * interaction data gives no rated reason to change it: the data lists X against one of them, …"</em>: after a list whose
	 * rated finding against a drug the question names follows it, so the two say different things about different drugs
	 * (ADR Decision 558).
	 */
	private String composeBelowFloorAboutHerOwnMedication(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> findingNumbers, PairChipExtent extent,
			Set<Object> theListsOwn, boolean scopedToHerMedications, List<RecordMapping> mappings,
			List<DrugReference> orderEntries, PatientClinicalContext context, boolean contraindicationsChecked,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords) {
		if (extent == null || extent.getFound() != 0 || extent.getBelowFloor() == null || extent.getBelowFloor().isEmpty()
				|| !contraindicationsChecked) {
			return null;
		}
		Set<Object> asked = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		if (asked.size() != 1 || !herSubstances.containsAll(asked)
				|| !questionProposes(question, questionDrugs) && !asksWhetherItInteracts(question, questionDrugs)
						&& !asksWhetherSheIsOnIt(question, questionDrugs)
						&& !asksAboutItBesideHerMedications(question, questionDrugs)) {
			return null;
		}
		// The finding that her orders already carry the drug is what the lead states. One that it, or ANOTHER of her drugs,
		// is in several of her orders relates it to none of her other orders, so it does not stop the answer and is stated
		// under it, as Decision 206 states the first and Decision 159 the second (ADR Decision 212); any other finding keeps
		// the model call.
		Set<String> itsOwnOrders = itsOwnOrderDisplays(questionDrugs, orderEntries, context);
		List<SafetyWarning> sharing = new ArrayList<SafetyWarning>();
		List<Integer> sharingNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.alreadyOrdered(finding) != null || isTheListsOwn(finding, asked, theListsOwn)) {
				continue;
			}
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding) && !namesOnlyItsOwnOrders(finding, itsOwnOrders)) {
				return null;
			}
			sharing.add(finding);
			sharingNumbers.add(findingNumbers.get(i));
		}
		String herOrders = herStartedOrdersOf(questionDrugs.get(0), orderEntries, context, herOrderRecords);
		if (herOrders.isEmpty()) {
			return null;
		}
		List<String> rowIds = rowIds(questionDrugs);
		RecordMapping record = null;
		for (RecordMapping mapping : mappings) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(mapping.getResourceType())
					&& rowIds.contains(mapping.getResourceUuid())) {
				record = mapping;
				break;
			}
		}
		BelowFloorRows rows = record == null ? null : BelowFloorRows.of(extent);
		if (rows == null) {
			return null;
		}
		int n = rows.orders.size();
		// "other" only where no order it is listed against carries the drug itself: a constituent of its own combination
		// order is not another order (ADR Decision 212).
		boolean other = Collections.disjoint(rows.orders, itsOwnOrders);
		String ofHers = other ? " of this patient's other medications, " : " of this patient's medications, ";
		// Scoped to her own medications where a rated finding against a drug the question lists follows it (ADR Decision 558).
		String statement = rows.drug + OWN_MEDICATION_LEAD + herOrders
				+ (scopedToHerMedications
						? ". Against this patient's " + (other ? "other " : "") + "medications, the interaction data gives no "
								+ "rated reason to change it: the data lists " + rows.drug + " against "
								+ (n == 1 ? "one" : String.valueOf(n)) + " of them" + namedOrders(rows.orders, context) + ", "
						: ". The interaction data gives no rated reason to change it: the data lists "
								+ rows.drug + " against " + (n == 1 ? "one" : String.valueOf(n)) + ofHers.substring(0,
										ofHers.length() - 2)
								// Each named (ADR Decision 593).
								+ namedOrders(rows.orders, context) + ", ")
				+ (!rows.allUnknown ? "rated " + rows.ratings() + ", below the level this module reports as a finding"
						: (n == 1 ? "with no severity" : "none with a severity") + (rows.noMechanism ? " or mechanism" : "")
								+ " on file")
				+ ". [" + record.getIndex() + "]";
		return withHerOwnOrdersSharingASubstance(statement, sharing, sharingNumbers, orderRecordNumbers, herOrderRecords)
				+ "\n" + BELOW_FLOOR_SCOPE;
	}

	/**
	 * The module's answer to a question about a drug she already takes that the interaction check relates to NONE of her
	 * other orders (ADR Decision 206), or {@code null} where the model answers: <em>"Metronidazole is one of this patient's
	 * active medications (Metronidazole, 2 orders). The interaction check relates it to none of this patient's 1 other
	 * active medication. [n]"</em>, then a line for each finding that it is in more than one of her orders. {@link
	 * #composeFromNoPair}'s statement about the CHECK (Decision 143), turned to a drug she takes: the model answered James
	 * Thompson's own metronidazole, and Mark Smith's own chloroquine, "Adding it would duplicate that order". Never a
	 * clearance.
	 *
	 * <p>Fail-closed on {@link #composeFromNoPair}'s conjuncts: one substance, hers, with a started order, asked about in one
	 * of Decision 193's or 202's shapes; the check stated an extent that found no pair at any rating; her allergy records
	 * checked; no finding about it but those saying her orders carry it; every other order of hers started and identified
	 * by the data; the drug carrying interaction rows that no rule of those orders names; and its reference record in the
	 * chart, which it cites. With NO other order of hers it says there is none to check it against instead, beside any
	 * finding that her orders carry it more than once (ADR Decision 316).
	 */
	private String composeNoPairAboutHerOwnMedication(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> findingNumbers, PairChipExtent extent,
			Set<Object> theListsOwn, List<RecordMapping> mappings, List<DrugReference> orderEntries,
			PatientClinicalContext context, boolean contraindicationsChecked,
			List<PatientClinicalContext.ActiveDrugOrder> unidentified, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords) {
		// No pair found; whether any was listed below the floor matters only where she has another order to list it against,
		// asked below — a product's below-floor rows are not read at all (ADR Decision 372). Beside an order the drug data
		// cannot identify too, counting only what it identifies, Decision 161's line naming the rest (ADR Decision 702).
		if (extent == null || extent.getFound() != 0 || !contraindicationsChecked) {
			return null;
		}
		Set<Object> asked = new LinkedHashSet<Object>();
		for (DrugReference entry : questionDrugs) {
			asked.add(entry.substanceGroupKey());
		}
		// One substance, or her combination named whole (ADR Decision 372).
		AskedDrug asProduct = asked.size() > 1 && namesOneProduct(question, questionDrugs)
				? askedDrugs(question, questionDrugs, context, true).get(0) : null;
		// Or proposed beside a group of her medications the question names — "with her cold medicine" (ADR Decision 381).
		if (asked.size() != 1 && asProduct == null || !herSubstances.containsAll(asked)
				|| !questionProposes(question, questionDrugs) && !asksWhetherItInteracts(question, questionDrugs)
						&& !asksWhetherSheIsOnIt(question, questionDrugs)
						&& !asksAboutItBesideHerMedications(question, questionDrugs)
						&& !asksAboutItBesideAGroupOfHerMedications(question, questionDrugs)) {
			return null;
		}
		Set<String> itsOwnOrders = itsOwnOrderDisplays(questionDrugs, orderEntries, context);
		List<Integer> lines = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.alreadyOrdered(finding) != null || isTheListsOwn(finding, asked, theListsOwn)) {
				continue;
			}
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding) && !namesOnlyItsOwnOrders(finding, itsOwnOrders)) {
				return null;
			}
			lines.add(i);
		}
		String herOrders = asProduct != null ? herStartedOrdersOf(asProduct, orderEntries, context, herOrderRecords)
				: herStartedOrdersOf(questionDrugs.get(0), orderEntries, context, herOrderRecords);
		List<PatientClinicalContext.ActiveDrugOrder> ofIt = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (DrugReference entry : asProduct != null ? questionDrugs : questionDrugs.subList(0, 1)) {
			ofIt.addAll(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context));
		}
		List<PatientClinicalContext.ActiveDrugOrder> otherOrders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			if (ofIt.contains(order) || unidentified.contains(order)) {
				continue;
			}
			if (!order.hasStarted()) {
				return null;
			}
			otherOrders.add(order);
		}
		String identified = unidentified.isEmpty() ? "" : " the drug data identifies";
		// Her other MEDICATIONS: repeat orders of one prescription are one (ADR Decision 663).
		int others = DrugSafetyValidator.prescriptionCount(otherOrders);
		List<DrugReference> otherEntries = new ArrayList<DrugReference>();
		for (DrugReference entry : orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries) {
			if (!asked.contains(entry.substanceGroupKey())) {
				otherEntries.add(entry);
			}
		}
		boolean carriesInteractions = false;
		for (DrugReference row : questionDrugs) {
			carriesInteractions |= !row.getInteractions().isEmpty();
		}
		if (herOrders.isEmpty()) {
			return null;
		}
		// Nothing else of hers to relate it to: said as Decision 178 says it of a screen over one order, with any finding
		// that her orders carry it twice beside it — and with none, said alone, never a clearance (ADR Decision 316): the
		// model, asked instead, answered "The drug can be given, with one caution".
		if (others == 0) {
			StringBuilder alone = new StringBuilder((asProduct != null ? asProduct.label
					: DrugSafetyValidator.interactionSubject(questionDrugs, context).displayLabel()) + OWN_MEDICATION_LEAD + herOrders
					+ ", and this patient has no other active medication" + identified + " to check it against.");
			for (Integer i : lines) {
				alone.append("\n").append(findingLine(findings.get(i), findingNumbers.get(i), orderRecordNumbers,
					herOrderRecords, true));
			}
			return alone.toString();
		}
		if (extent.getBelowFloor() == null || !extent.getBelowFloor().isEmpty() || !carriesInteractions
				|| DrugSafetyValidator.anyRuleIdentifiesAny(otherEntries, questionDrugs)) {
			return null;
		}
		List<String> rowIds = rowIds(questionDrugs);
		RecordMapping record = null;
		for (RecordMapping mapping : mappings) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(mapping.getResourceType())
					&& rowIds.contains(mapping.getResourceUuid())) {
				record = mapping;
				break;
			}
		}
		if (record == null) {
			return null;
		}
		StringBuilder answer = new StringBuilder(DrugSafetyValidator.interactionSubject(questionDrugs, context).displayLabel() + OWN_MEDICATION_LEAD + herOrders
				+ ". The interaction check relates it to none of this patient's " + others + " other active medication"
				+ (others == 1 ? "" : "s") + identified + ". [" + record.getIndex() + "]");
		for (Integer i : lines) {
			answer.append("\n").append(findingLine(findings.get(i), findingNumbers.get(i), orderRecordNumbers,
				herOrderRecords, true));
		}
		return answer.toString();
	}

	/** What follows the two drugs in the lead of {@link #composeTwoOfHerOwn} (ADR Decision 203). */
	static final String TWO_OF_HER_OWN_LEAD = " are both among this patient's active medications. What the interaction check"
			+ " relates between them:";

	/**
	 * The positions in {@code findings} of what a question about two drugs her orders BOTH carry, asked about together
	 * ({@code QueryScopeRouter.asksAboutTwoDrugsTogether}), is answered with (ADR Decision 203), or none where the model
	 * answers: every INTERACTION between the two — each as the substances of her orders that carry it, so "her lopinavir"
	 * is her lopinavir/ritonavir order, unless the two share an order (ADR Decision 285) — each pair of substances stated
	 * from ONE side, the drug the question names first where a finding states the pair from there, else the other, so no
	 * pair is stated twice and none only the other side states is left out. None where the question names other than two
	 * drugs, either is not hers, or nothing relates them; the module states what relates them, never that they may be
	 * combined.
	 */
	private List<Integer> twoOfHerOwnAskedTogether(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		List<Integer> relating = new ArrayList<Integer>();
		// Each drug as the question names it — a combination's name one of the two (ADR Decision 272).
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, null, false);
		// Or whether to keep taking both (ADR Decision 380), or whether one changes the other however it is asked: "Does
		// rifampicin make efavirenz less effective?" of a patient taking both went to the model, which answered "Efavirenz can be
		// given" (ADR Decision 444); and the two names alone, "Ibuprofen and aspirin".
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		if (asked.size() != 2 || !asked.get(0).isHers(herSubstances) || !asked.get(1).isHers(herSubstances)
				|| !QueryScopeRouter.asksAboutTwoDrugsTogether(words) && !QueryScopeRouter.asksWhetherToContinueBothDrugs(words)
						&& !QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words)
						&& !QueryScopeRouter.asksWhetherTwoDrugsInteract(words)) {
			return relating;
		}
		List<Set<Object>> sides = Arrays.asList(ofHerOrders(asked.get(0), orderEntries, context),
			ofHerOrders(asked.get(1), orderEntries, context));
		if (!Collections.disjoint(sides.get(0), sides.get(1))) {
			sides = Arrays.<Set<Object>> asList(asked.get(0).substances, asked.get(1).substances);
		}
		Set<Set<Object>> statedFromTheFirst = new HashSet<Set<Object>>();
		for (int s = 0; s < 2; s++) {
			for (int i = 0; i < findings.size(); i++) {
				SafetyWarning finding = findings.get(i);
				if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) || SafetyWarningReadings.statesOrdersSharingASubstance(finding)
						|| !isAbout(finding, sides.get(s))) {
					continue;
				}
				Set<Set<Object>> pairs = pairsAcross(finding, sides.get(1 - s));
				if (pairs.isEmpty() || s == 1 && statedFromTheFirst.containsAll(pairs)) {
					continue;
				}
				if (s == 0) {
					statedFromTheFirst.addAll(pairs);
				}
				relating.add(i);
			}
		}
		return relating;
	}

	/** Each pair of substances {@code finding} relates, its subject's with a partner of {@code other}'s. */
	private static Set<Set<Object>> pairsAcross(SafetyWarning finding, Set<Object> other) {
		Set<Set<Object>> pairs = new HashSet<Set<Object>>();
		for (Object subject : subjectSubstances(finding)) {
			for (Object partner : partnerSubstances(finding)) {
				if (other.contains(partner)) {
					pairs.add(new HashSet<Object>(Arrays.asList(subject, partner)));
				}
			}
		}
		return pairs;
	}

	/**
	 * Of {@code relating}, each pair of substances stated from ONE side — the drug the question names first, {@code
	 * sides.get(0)}, where a finding states the pair from there — as {@link #twoOfHerOwnAskedTogether} states it (ADR
	 * Decision 581). A finding relating no pair across the two, the question-pair arm's, is kept as it is.
	 */
	private static List<Integer> statedFromOneSide(List<SafetyWarning> findings, List<Integer> relating,
			List<Set<Object>> sides) {
		Set<Set<Object>> statedFromTheFirst = new HashSet<Set<Object>>();
		for (int i : relating) {
			if (isAbout(findings.get(i), sides.get(0))) {
				statedFromTheFirst.addAll(pairsAcross(findings.get(i), sides.get(1)));
			}
		}
		List<Integer> kept = new ArrayList<Integer>();
		for (int i : relating) {
			SafetyWarning finding = findings.get(i);
			if (!isAbout(finding, sides.get(0)) && isAbout(finding, sides.get(1))) {
				Set<Set<Object>> pairs = pairsAcross(finding, sides.get(0));
				if (!pairs.isEmpty() && statedFromTheFirst.containsAll(pairs)) {
					continue;
				}
			}
			kept.add(i);
		}
		return kept;
	}

	/** The substances of her started orders that carry {@code drug}, its own among them — the drug as the orders she takes
	 *  hold it (ADR Decision 285). */
	private Set<Object> ofHerOrders(AskedDrug drug, List<DrugReference> orderEntries, PatientClinicalContext context) {
		Set<Object> substances = new LinkedHashSet<Object>(drug.substances);
		if (orderEntries == null || context == null) {
			return substances;
		}
		Set<PatientClinicalContext.ActiveDrugOrder> orders = new HashSet<PatientClinicalContext.ActiveDrugOrder>();
		for (DrugReference row : drug.rows) {
			for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(drugReferenceService, row,
					orderEntries, context)) {
				if (order.hasStarted()) {
					orders.add(order);
				}
			}
		}
		for (DrugReference entry : orderEntries) {
			if (!Collections.disjoint(orders,
				DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context))) {
				substances.add(entry.substanceGroupKey());
			}
		}
		return substances;
	}

	/** The substances {@code finding}'s partners were resolved to — {@code SafetyWarning.partnerRows()}. */
	private static Set<Object> partnerSubstances(SafetyWarning finding) {
		Set<Object> partners = new LinkedHashSet<Object>();
		for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
			for (DrugReference row : rows) {
				partners.add(row.substanceGroupKey());
			}
		}
		return partners;
	}

	/** Whether one of {@code finding}'s partners was resolved to a row of one of {@code substances} — {@code
	 *  SafetyWarning.partnerRows()}, as the chip was decided. */
	/**
	 * Of {@code lines}, findings each about one drug asked about against her medications, those whose partner is the OTHER
	 * drug asked about — the pair, through an order of hers carrying it — in their order (ADR Decision 616). Every other is
	 * that drug against her other medications, which the question about the two did not ask: "Against this patient's
	 * active medications:" stated them under ADR Decisions 220 and 425 until the owner's direction that an answer carries
	 * nothing the question did not ask.
	 */
	private static List<Integer> relatingTheOther(List<SafetyWarning> findings, List<Integer> lines, List<AskedDrug> pair) {
		List<Integer> relating = new ArrayList<Integer>();
		for (Integer i : lines) {
			SafetyWarning finding = findings.get(i);
			Set<Object> about = subjectSubstances(finding);
			if (pair.size() == 2 && !about.isEmpty()
					&& (pair.get(0).substances.containsAll(about) && hasPartnerOf(finding, pair.get(1).substances)
							|| pair.get(1).substances.containsAll(about) && hasPartnerOf(finding, pair.get(0).substances))) {
				relating.add(i);
			}
		}
		return relating;
	}

	private static boolean hasPartnerOf(SafetyWarning finding, Set<Object> substances) {
		for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
			for (DrugReference row : rows) {
				if (substances.contains(row.substanceGroupKey())) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * The module's answer to two drugs her orders both carry, asked about together (ADR Decision 203): <em>"Ibuprofen
	 * (Advil 400mg [10]) and Celecoxib (Celebrex 200mg [11]) are both among this patient's active medications. What the
	 * interaction check relates between them:"</em>, the findings {@link #twoOfHerOwnAskedTogether} chose as brief lines,
	 * a drug group both are in ({@link #duplicateTherapyLines}), then the scope. Never a verdict: the model answered such
	 * a question "Ibuprofen can be combined with Celecoxib". {@code null} where either has no started order of hers,
	 * which "active medications" would misdescribe.
	 */
	private String composeTwoOfHerOwn(String question, List<DrugReference> questionDrugs, List<SafetyWarning> findings,
			List<Integer> numbers, List<Integer> relating, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries, PatientClinicalContext context) {
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		List<String> named = new ArrayList<String>();
		Set<Object> substances = new LinkedHashSet<Object>();
		for (AskedDrug drug : asked) {
			String orders = herStartedOrdersOf(drug, orderEntries, context, herOrderRecords);
			if (orders.isEmpty()) {
				return null;
			}
			named.add(drug.label + orders);
			substances.addAll(drug.substances);
		}
		List<String> lines = new ArrayList<String>();
		lines.add(named.get(0) + " and " + named.get(1) + TWO_OF_HER_OWN_LEAD);
		lines.addAll(findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true));
		lines.addAll(duplicateTherapyLines(orderEntries, context, herOrderRecords, substances));
		lines.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/**
	 * Of a question asking whether two drugs may be given together ({@code QueryScopeRouter.asksWhetherToGiveDrugsTogether},
	 * ADR Decision 169) naming two substances, exactly one of which her orders carry, the substance that is NOT hers —
	 * where its own findings would answer a proposal of it alone (a rated interaction licensing the module's "No", or
	 * cautions about it only, as {@link #answersFromFindings} asks); otherwise {@code null}, and the model answers (ADR
	 * Decision 196).
	 */
	private static AskedDrug theOneOfTwoDrugsNotHers(String question, List<DrugReference> questionDrugs,
			List<AskedDrug> ownNamed, Set<Object> herSubstances, List<SafetyWarning> findings) {
		// Each drug as the question names it — a combination's name one drug (ADR Decision 272) — and one of her orders
		// named by its own name (ADR Decision 583).
		List<AskedDrug> asked = withOwnNamed(askedDrugs(question, questionDrugs, null, false), ownNamed);
		List<String> words = wordsBesideItsNames(question, questionDrugs, ownNamed);
		boolean interact = QueryScopeRouter.asksWhetherTwoDrugsInteract(words);
		boolean changes = QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words);
		// Two, or one beside several of hers — "with her nevirapine and lopinavir" (ADR Decision 263).
		if (asked.size() < 2 || asked.size() > 2 && !QueryScopeRouter.asksWhetherToGiveDrugsTogether(words)
				|| !QueryScopeRouter.asksWhetherToGiveDrugsTogether(words) && !interact && !changes) {
			return null;
		}
		AskedDrug proposed = null;
		List<AskedDrug> herDrugs = new ArrayList<AskedDrug>();
		int notHers = 0;
		for (AskedDrug drug : asked) {
			if (drug.isHers(herSubstances)) {
				herDrugs.add(drug);
			} else {
				proposed = drug;
				notHers++;
			}
		}
		if (notHers != 1 || herDrugs.isEmpty()) {
			return null;
		}
		List<SafetyWarning> ofIt = new ArrayList<SafetyWarning>();
		boolean relatesThePair = false;
		for (SafetyWarning finding : findings) {
			if (isAbout(finding, proposed.substances)) {
				ofIt.add(finding);
				for (AskedDrug herDrug : herDrugs) {
					relatesThePair |= namesAPartnerOf(finding, herDrug.substances);
				}
			}
		}
		// A question whether the two interact is answered "Yes" only where a finding relates them; otherwise the model
		// answers it, as before (ADR Decision 218). So is one whether either changes an effect of the other (ADR Decision
		// 249), answered with what relates them and neither "Yes" nor "No".
		if ((interact || changes) && !relatesThePair) {
			return null;
		}
		// Whether they interact, where a finding relates them, is answered "Yes" over every finding about it, whatever verdict
		// they make or none: that lead never says "No", and a finding it cannot state leaves the model the answer (ADR
		// Decision 404). The model answered "Efavirenz can be given, with one caution".
		if (interact) {
			return proposed;
		}
		for (SafetyWarning finding : ofIt) {
			if (licensesTheModulesNo(finding)) {
				return proposed;
			}
		}
		// A question whose "No" would read backwards is answered with what the check found where no rating makes the reason
		// to withhold one (ADR Decision 257).
		if (changes && withholdsWithoutARating(proposed.substances, notHerOwnOrdersSharingASubstance(ofIt))) {
			return proposed;
		}
		// And a proposal whose findings make no verdict, answered with what the check found, as alone it is (ADR Decisions
		// 311, 354) — and a question whose "No" would read backwards, which no verdict suits best (ADR Decision 359).
		if (!interact && noVerdictAbout(proposed.substances, notHerOwnOrdersSharingASubstance(ofIt))) {
			return proposed;
		}
		return cautionsOnlyAbout(proposed.substances, notHerOwnOrdersSharingASubstance(ofIt)) ? proposed : null;
	}

	/**
	 * The module's answer to a question whether to switch one of her drugs to another (ADR Decision 219), or {@code null}
	 * where the model answers: <em>"Nevirapine is one of this patient's active medications, and this switch replaces
	 * it."</em>, then the answer a proposal of the new drug alone gets from its findings against her OTHER medications — its
	 * "No", its cautions, or that it raised none — and then, under <em>"About the order the switch replaces:"</em>, what
	 * relates it to the drug it replaces, which is no reason to withhold it: that order is what the switch stops. Only the
	 * drug named: the other substances of a combination she takes it in may stay, as a ritonavir boosting the drug switched
	 * to does, so what relates them to the new drug is among its own findings, each line naming the substance it is about
	 * (ADR Decision 288). The model answered "No — Efavirenz should not be used because it interacts with the active order
	 * Nevirapine".
	 *
	 * <p>Fail-closed: a switch shape ({@code QueryScopeRouter.asksWhetherToSwitchADrug}) naming two substances, the first
	 * hers and the second not; and the new drug's findings against her other medications answerable as a proposal's are
	 * ({@link #licensesTheModulesNo}, or cautions about it alone), or none. A new drug she is only scheduled to start, from
	 * one she is not on, is answered as that drug alone is ({@link #composeAboutHerOwnMedication}, ADR Decision 337).
	 */
	private String composeSwitch(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, PairChipExtent pairs, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		if (questionDrugs.isEmpty()) {
			return null;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		// Which drug the question names first is the one switched from — or, "instead of" the other, the one switched to
		// (ADR Decision 230).
		boolean fromFirst = QueryScopeRouter.asksWhetherToSwitchADrug(words);
		if (!fromFirst && !QueryScopeRouter.asksWhetherToGiveADrugInsteadOfAnother(words)) {
			return null;
		}
		// Each drug as the question names it — a combination's name one drug (ADR Decision 272).
		List<AskedDrug> byPosition = askedDrugs(question, questionDrugs, context, true);
		if (byPosition.size() != 2) {
			return null;
		}
		AskedDrug from = byPosition.get(fromFirst ? 0 : 1);
		AskedDrug to = byPosition.get(fromFirst ? 1 : 0);
		// The drug asked about is hers already and the one it would replace is not: there is nothing to switch, and both are
		// said (ADR Decision 323).
		if (to.isHers(herSubstances) && Collections.disjoint(from.substances, herSubstances)) {
			String herOrders = herStartedOrdersOf(to, orderEntries, context, herOrderRecords);
			// Where none of her orders of it has started, the answer is the one asked of it alone: that it is scheduled, with
			// when each starts, and its findings (ADR Decision 337).
			if (!herOrders.isEmpty()) {
				return from.label + " is not one of this patient's active medications, so this switch replaces no order of "
						+ "it.\n" + to.label + " is already one of this patient's active medications" + herOrders + ".";
			}
			String scheduled = to.substances.size() == 1
					? herScheduledOrdersOf(to.row, orderEntries, context, herOrderRecords) : "";
			if (scheduled.isEmpty()) {
				return null;
			}
			Set<String> itsOwnOrders = itsOwnOrderDisplays(Collections.singletonList(to.row), orderEntries, context);
			List<Integer> about = aboutHerOwnSubstance(findings,
				new HashSet<Object>(Collections.singleton(to.row.substanceGroupKey())), itsOwnOrders);
			if (about.isEmpty()) {
				return null;
			}
			return from.label + " is not one of this patient's active medications, so this switch replaces no order of it.\n"
					+ composeAboutHerOwnMedication(findings, numbers, about, orderRecordNumbers, herOrderRecords, itsOwnOrders,
						"", scheduled, null, Collections.<String> emptyList());
		}
		// Both drugs are hers already: there is nothing new to check, and both are said, as Decision 323 says both where only
		// the new drug is hers (ADR Decision 568). The model, asked instead, answered "No — switching … is a reason to change a
		// medication this patient is already taking".
		if (to.isHers(herSubstances) && from.isHers(herSubstances)) {
			String herOrders = herStartedOrdersOf(to, orderEntries, context, herOrderRecords);
			if (!herOrders.isEmpty()) {
				return from.label + OWN_MEDICATION_LEAD + ", and this switch replaces it.\n" + to.label
						+ " is already one of this patient's active medications" + herOrders + ".";
			}
		}
		if (!Collections.disjoint(to.substances, herSubstances)) {
			return null;
		}
		// The drug switched from is not hers: said so, and the new drug answered as its proposal is against her medications,
		// what relates it to the drug she is not on left out (ADR Decision 323).
		boolean replacesNone = !from.isHers(herSubstances);
		if (replacesNone && !Collections.disjoint(from.substances, herSubstances)) {
			return null;
		}
		List<SafetyWarning> kept = new ArrayList<SafetyWarning>();
		List<Integer> keptNumbers = new ArrayList<Integer>();
		List<Integer> aboutTheReplaced = new ArrayList<Integer>();
		List<SafetyWarning> sharing = new ArrayList<SafetyWarning>();
		List<Integer> sharingNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				sharing.add(finding);
				sharingNumbers.add(numbers.get(i));
			} else if (isAbout(finding, to.substances)) {
				if (namesOnlyPartnersOf(finding, from.substances)) {
					aboutTheReplaced.add(i);
				} else {
					kept.add(finding);
					keptNumbers.add(numbers.get(i));
				}
			}
		}
		List<String> replacedLines = withEachFormStatedOnce(findings, numbers, aboutTheReplaced,
				findingLines(findings, numbers, aboutTheReplaced, orderRecordNumbers, herOrderRecords, true),
				formsOf(Collections.singletonList(to)));
		String newDrug = to.label;
		String forTheNewDrug;
		if (replacesNone && context.getActiveDrugOrders().isEmpty()) {
			forTheNewDrug = "This patient has no active medication orders, so the interaction check had none to relate "
					+ newDrug + " to.";
		} else if (replacesNone && kept.isEmpty()) {
			forTheNewDrug = "The interaction check raised no finding about " + newDrug
					+ " against this patient's active medications.";
		} else if (kept.isEmpty()) {
			forTheNewDrug = "Apart from " + from.label + ", the interaction check raised no finding about "
					+ newDrug + " against this patient's active medications.";
		} else {
			boolean withholds = false;
			for (SafetyWarning finding : kept) {
				withholds |= licensesTheModulesNo(finding);
			}
			// A contraindication no rating makes a reason to withhold is stated with what the check found and no verdict, as
			// the proposal's is (ADR Decisions 311, 328).
			if (!withholds && !cautionsOnlyAbout(to.substances, kept)
					&& !noVerdictAbout(to.substances, notHerOwnOrdersSharingASubstance(kept))) {
				return null;
			}
			forTheNewDrug = composeFromFindings(kept, keptNumbers, orderRecordNumbers, herOrderRecords, true, pairs, Lead.GIVE,
					SCREEN_SCOPE, to.substances.size() > 1 ? to.label : null);
			if (forTheNewDrug == null) {
				return null;
			}
		}
		StringBuilder answer = new StringBuilder(from.label).append(replacesNone
				? " is not one of this patient's active medications, so this switch replaces no order of it.\n"
				: OWN_MEDICATION_LEAD + ", and this switch replaces it.\n").append(forTheNewDrug);
		if (!replacesNone && !replacedLines.isEmpty()) {
			answer.append("\n").append(SWITCH_REPLACES_LEAD);
			for (String line : replacedLines) {
				answer.append('\n').append(line);
			}
		}
		answer.append('\n').append(BELOW_FLOOR_SCOPE);
		return withHerOwnOrdersSharingASubstance(answer.toString(), sharing, sharingNumbers, orderRecordNumbers,
			herOrderRecords);
	}

	/**
	 * The sentence stating what the interaction data lists between two drugs asked about where no finding was raised from it
	 * — every row rated below the severity floor (ADR Decision 329): <em>"The interaction data lists Fluconazole against
	 * Acetylsalicylic acid (aspirin), with no severity or mechanism on file. [114] [113]"</em>, citing both drugs' reference
	 * records. One spelling for every answer that states such a pair (ADR Decision 576).
	 */
	private static String listingLine(AskedDrug first, AskedDrug second, List<DrugReference.Interaction> listed,
			Integer firstRecord, Integer secondRecord) {
		Set<String> ratings = new LinkedHashSet<String>();
		boolean allUnknown = true;
		boolean noMechanism = true;
		for (DrugReference.Interaction rule : listed) {
			String severity = DrugSafetyText.isBlank(rule.getSeverity()) ? "Unknown" : rule.getSeverity().trim();
			ratings.add(severity);
			allUnknown &= "unknown".equalsIgnoreCase(severity);
			noMechanism &= Boolean.FALSE.equals(rule.mechanismOnFile());
		}
		return "The interaction data lists " + first.label + " against " + second.label + ", "
				+ (allUnknown ? "with no severity" + (noMechanism ? " or mechanism" : "") + " on file"
						: "rated " + joinedAsAList(new ArrayList<String>(ratings))
								+ ", below the level this module reports as a finding")
				+ ". [" + firstRecord + "] [" + secondRecord + "]";
	}

	/** The index of {@code drug}'s injected reference record in {@code mappings}, or {@code null} where the chart holds none. */
	private static Integer referenceRecordOf(AskedDrug drug, List<RecordMapping> mappings) {
		List<String> ids = rowIds(drug.rows);
		for (RecordMapping mapping : mappings) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(mapping.getResourceType())
					&& ids.contains(mapping.getResourceUuid())) {
				return mapping.getIndex();
			}
		}
		return null;
	}

	/** What closes an answer saying the data relates two drugs in no way (ADR Decision 302): what that does not compare. */
	static final String SHARED_CLASS_NOT_COMPARED = "This check compares individual substances: a relationship resting only"
			+ " on the two sharing a drug class is not part of it.";

	/**
	 * The module's answer to two drugs asked about together — whether they interact, whether one is safe with the other —
	 * that the interaction data relates in no way, at any rating, in either direction ({@link
	 * DrugSafetyValidator#anyRuleIdentifiesAny}), or {@code null} where the model answers (ADR Decision 302). Each is named
	 * as hers, with her orders, or said not to be; then <em>"The interaction data lists no interaction between X and Y at
	 * any rating."</em> citing both reference records; then each one not hers against her medications, as Decision 220
	 * states it; then what the check does not compare. Fail-closed: two drugs exactly, both carrying interaction rows (a row
	 * listing none says nothing of a pair), each with its reference record in the chart, and no finding relating the two
	 * nor any contraindication about either; every order of hers identified. Where the data does list the two against each
	 * other and no finding was raised from it — the rows rated below the severity floor — the answer states that listing
	 * and how it is rated instead, and closes with {@link #BELOW_FLOOR_SCOPE} (ADR Decision 329).
	 */
	private String composeTwoDrugsTheDataDoesNotRelate(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<RecordMapping> mappings,
			List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (questionDrugs.isEmpty()) {
			return null;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		// and what the interaction between them is, which Decision 264's answer leaves to the model where no finding relates
		// them: "What are the interactions between her lamivudine and stavudine?" was answered with each drug's interactions
		// with other drugs (ADR Decision 789)
		if (!QueryScopeRouter.asksWhetherTwoDrugsInteract(words) && !QueryScopeRouter.asksAboutTwoDrugsTogether(words)
				&& !QueryScopeRouter.asksWhetherToGiveDrugsTogether(words) && !QueryScopeRouter.asksAboutThePairsInteraction(words)) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, true);
		// An order of hers the drug data does not identify no longer gives this up: Decision 161's line names it after the
		// answer, and that whether it is a drug asked about is not established (ADR Decision 596).
		if (asked.size() != 2 || !Collections.disjoint(asked.get(0).substances, asked.get(1).substances)) {
			return null;
		}
		List<Integer> cited = new ArrayList<Integer>();
		for (AskedDrug drug : asked) {
			boolean carries = false;
			for (DrugReference row : drug.rows) {
				carries |= !row.getInteractions().isEmpty();
			}
			Integer record = referenceRecordOf(drug, mappings);
			if (!carries || record == null) {
				return null;
			}
			cited.add(record);
		}
		// The rows the data lists between them: where there are some, it is the listing that is stated, and only where no
		// finding was raised from it — rated below the severity floor (ADR Decision 329).
		List<DrugReference.Interaction> listed = DrugSafetyValidator.rulesBetween(asked.get(0).rows, asked.get(1).rows);
		for (SafetyWarning finding : findings) {
			if (!listed.isEmpty() && (isAbout(finding, asked.get(0).substances) && namesAPartnerOf(finding, asked.get(1).substances)
					|| isAbout(finding, asked.get(1).substances) && namesAPartnerOf(finding, asked.get(0).substances))) {
				return null;
			}
		}
		Set<Object> both = new HashSet<Object>(asked.get(0).substances);
		both.addAll(asked.get(1).substances);
		List<Integer> notHersLines = new ArrayList<Integer>();
		List<Integer> askedAboutLines = new ArrayList<Integer>();
		// A shared class relating the two is about them, stated once after what the data lists between them: from the drug
		// the question names first where a finding states it from there (ADR Decision 584).
		List<Integer> pairLines = new ArrayList<Integer>();
		boolean classStatedFromTheFirst = false;
		for (SafetyWarning finding : findings) {
			classStatedFromTheFirst |= sharesAClassAcross(finding, asked.get(0).substances, asked.get(1).substances);
		}
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			Set<Object> about = subjectSubstances(finding);
			if (sharesAClassAcross(finding, asked.get(0).substances, asked.get(1).substances)) {
				pairLines.add(i);
				continue;
			}
			if (sharesAClassAcross(finding, asked.get(1).substances, asked.get(0).substances)) {
				if (!classStatedFromTheFirst) {
					pairLines.add(i);
				}
				continue;
			}
			if (Collections.disjoint(about, both) && !hasPartnerOf(finding, both)) {
				continue;
			}
			boolean ofOneNotHers = false;
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& about.size() == 1) {
				for (AskedDrug drug : asked) {
					ofOneNotHers |= !drug.isHers(herSubstances) && drug.substances.containsAll(about);
				}
			}
			if (ofOneNotHers) {
				notHersLines.add(i);
				continue;
			}
			// A contraindication to a drug the question names that she is not on — her allergy covering it — is stated apart,
			// after what relates the two (ADR Decision 371).
			boolean contraindicationOfOneNotHers = false;
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType()) && !about.isEmpty()) {
				for (AskedDrug drug : asked) {
					contraindicationOfOneNotHers |= !drug.isHers(herSubstances) && drug.substances.containsAll(about);
				}
			}
			if (contraindicationOfOneNotHers) {
				askedAboutLines.add(i);
				continue;
			}
			// A finding about a drug of hers the question names, relating it to none of the two — a third order of hers,
			// or her allergy — is about her medications and not the question, so it is not stated (ADR Decisions 370, 618).
			boolean ofOneOfHers = false;
			for (AskedDrug drug : asked) {
				ofOneOfHers |= drug.isHers(herSubstances)
						&& (!Collections.disjoint(drug.substances, about) || hasPartnerOf(finding, drug.substances));
			}
			if (!ofOneOfHers) {
				return null;
			}
		}
		List<String> lines = new ArrayList<String>();
		boolean first = asked.get(0).isHers(herSubstances);
		boolean second = asked.get(1).isHers(herSubstances);
		if (first && second) {
			String a = herStartedOrdersOf(asked.get(0), orderEntries, context, herOrderRecords);
			String b = herStartedOrdersOf(asked.get(1), orderEntries, context, herOrderRecords);
			if (a.isEmpty() || b.isEmpty()) {
				return null;
			}
			lines.add(asked.get(0).label + a + " and " + asked.get(1).label + b
					+ " are both among this patient's active medications.");
		} else if (!first && !second) {
			lines.add("Neither " + asked.get(0).label + " nor " + asked.get(1).label
					+ " is one of this patient's active medications.");
		} else {
			AskedDrug hers = first ? asked.get(0) : asked.get(1);
			AskedDrug other = first ? asked.get(1) : asked.get(0);
			String orders = herStartedOrdersOf(hers, orderEntries, context, herOrderRecords);
			if (orders.isEmpty()) {
				return null;
			}
			lines.add(hers.label + OWN_MEDICATION_LEAD + orders + "; " + other.label + " is not.");
		}
		if (listed.isEmpty()) {
			lines.add("The interaction data lists no interaction between " + asked.get(0).label + " and " + asked.get(1).label
					+ " at any rating. [" + cited.get(0) + "] [" + cited.get(1) + "]");
		} else {
			lines.add(listingLine(asked.get(0), asked.get(1), listed, cited.get(0), cited.get(1)));
		}
		lines.addAll(findingLines(findings, numbers, pairLines, orderRecordNumbers, herOrderRecords, true));
		// Of a drug asked about against her medications, only what relates it to the other asked about (ADR Decision 616).
		lines.addAll(findingLines(findings, numbers, relatingTheOther(findings, notHersLines, asked), orderRecordNumbers,
			herOrderRecords, true));
		// Her allergy covering a drug asked about bears on giving it, so it is stated where giving them together, or anything
		// else a contraindication answers, is asked, and never where only what relates the two is; a finding relating
		// one of hers to a third order of hers, or her allergy to one she already takes, is about neither, and is never
		// stated (ADR Decision 618, the owner's direction that an answer carries nothing the question did not ask). Each is
		// still classified above, so a finding none of these covers still leaves the pair to the model.
		if (!askedAboutLines.isEmpty() && (!asksAboutThePair(words) || QueryScopeRouter.asksWhatAContraindicationAnswersOfThePair(
			question))) {
			lines.add(ABOUT_THE_DRUGS_ASKED_ABOUT_LEAD);
			lines.addAll(findingLines(findings, numbers, askedAboutLines, orderRecordNumbers, herOrderRecords, true));
		}
		// That the check does not compare a shared class is not said beside a line saying the two share one.
		if (!listed.isEmpty() || pairLines.isEmpty()) {
			lines.add(listed.isEmpty() ? SHARED_CLASS_NOT_COMPARED : BELOW_FLOOR_SCOPE);
		}
		return String.join("\n", lines);
	}

	/** Whether a question asks what relates two drugs — whether they interact, or whether one changes the other — and not
	 *  whether to give them (ADR Decisions 617, 618). */
	private static boolean asksAboutThePair(List<String> words) {
		return QueryScopeRouter.asksWhetherTwoDrugsInteract(words) || QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words);
	}

	/** Whether {@code finding} is a class-only finding about {@code subject} whose order is of {@code partner} — {@code
	 *  SafetyWarning.classPartnerRows()}, as the chip was decided (ADR Decision 584). */
	private static boolean sharesAClassAcross(SafetyWarning finding, Set<Object> subject, Set<Object> partner) {
		if (!finding.restsOnSharedClassificationAlone() || !isAbout(finding, subject)) {
			return false;
		}
		for (DrugReference row : SafetyWarningReadings.classPartnerRows(finding)) {
			if (partner.contains(row.substanceGroupKey())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The module's answer to a question whether two drugs interact, neither of them hers (ADR Decision 220), or {@code null}
	 * where the model answers: <em>"Yes — Nevirapine and Rifampicin (rifampin) interact; neither is one of this patient's
	 * active medications."</em>, then the question-pair finding relating them, then each drug's findings against her
	 * medications under their own heading, then the scope. Only where a finding relates the PAIR — the question-pair arm's,
	 * whose subject rows are of both substances — since "Yes" is a claim about it; the model answered such a question "No —
	 * Nevirapine interacts with Rifampicin, which is a Major interaction". Whether one of them changes an effect of the other
	 * is answered the same way under a lead saying neither "Yes" nor "No" (ADR Decision 286), as ADR Decision 249 answers
	 * it where one is hers. A combination she holds only in part is not hers either, and the line after the lead names the
	 * substances of it she takes and the orders she takes them in (ADR Decision 376).
	 */
	private String composeWhetherTwoDrugsNotHersInteract(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		if (questionDrugs.isEmpty()) {
			return null;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		boolean interact = QueryScopeRouter.asksWhetherTwoDrugsInteract(words);
		if (!interact && !QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words)) {
			return null;
		}
		// Each drug as the question names it — a combination's name one drug (ADR Decision 272).
		List<AskedDrug> rows = askedDrugs(question, questionDrugs, context, true);
		if (rows.size() != 2 || !heldNoneOrInPart(rows.get(0), herSubstances)
				|| !heldNoneOrInPart(rows.get(1), herSubstances)) {
			return null;
		}
		List<Integer> pair = new ArrayList<Integer>();
		List<Integer> hers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) || SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				continue;
			}
			Set<Object> about = subjectSubstances(finding);
			if (!Collections.disjoint(about, rows.get(0).substances) && !Collections.disjoint(about, rows.get(1).substances)) {
				pair.add(i);
			} else if (about.size() == 1
					&& (rows.get(0).substances.containsAll(about) || rows.get(1).substances.containsAll(about))) {
				hers.add(i);
			}
		}
		if (pair.isEmpty()) {
			return null;
		}
		List<String> pairLines = withEachFormStatedOnce(findings, numbers, pair,
				findingLines(findings, numbers, pair, orderRecordNumbers, herOrderRecords, true), formsOf(rows));
		// Of each drug against her medications, only what relates it to the other asked about — her order carrying it (ADR
		// Decision 616, the owner's direction that an answer carries nothing the question did not ask).
		List<Integer> relating = relatingTheOther(findings, hers, rows);
		List<String> herLines = withEachFormStatedOnce(findings, numbers, relating,
				findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true), formsOf(rows));
		List<String> lines = new ArrayList<String>();
		lines.add(interact ? "Yes — " + rows.get(0).label + " and " + rows.get(1).label
				+ " interact; neither is one of this patient's active medications."
				: "Neither " + rows.get(0).label + " nor " + rows.get(1).label + " is one of this patient's active "
						+ "medications. What the interaction check relates between them:");
		for (AskedDrug row : rows) {
			String carried = substancesSheTakesOf(row, herSubstances, orderEntries, herOrderRecords, context);
			if (carried != null) {
				lines.add(carried);
			}
		}
		lines.addAll(pairLines);
		lines.addAll(herLines);
		lines.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/** Whether {@code drug} is one she takes none of, or a combination she holds only some of the substances of (ADR
	 *  Decision 376) — not one whose every substance is hers. */
	private static boolean heldNoneOrInPart(AskedDrug drug, Set<Object> herSubstances) {
		return Collections.disjoint(drug.substances, herSubstances)
				|| (drug.substances.size() > 1 && !drug.isHers(herSubstances));
	}

	/**
	 * Of a combination asked about that she holds only in part, the line naming the substances of it she takes and the
	 * orders she takes them in (ADR Decision 376) — <em>"Isoniazid / pyrazinamide / rifampin carries Isoniazid, which this
	 * patient takes in active order Isoniazid / Rifapentine [5]."</em> — or {@code null} for any other drug.
	 */
	private String substancesSheTakesOf(AskedDrug drug, Set<Object> herSubstances, List<DrugReference> orderEntries,
			Map<String, Integer> herOrderRecords, PatientClinicalContext context) {
		if (drug.substances.size() < 2 || drug.isHers(herSubstances)
				|| Collections.disjoint(drug.substances, herSubstances)) {
			return null;
		}
		List<String> taken = new ArrayList<String>();
		Set<String> orders = new LinkedHashSet<String>();
		for (Object substance : drug.substances) {
			if (!herSubstances.contains(substance)) {
				continue;
			}
			List<DrugReference> ofIt = new ArrayList<DrugReference>();
			for (DrugReference row : drug.rows) {
				if (substance.equals(row.substanceGroupKey())) {
					ofIt.add(row);
				}
			}
			taken.add(DrugSafetyValidator.interactionSubject(ofIt, context).displayLabel());
			orders.addAll(itsOwnOrderDisplays(ofIt, orderEntries, context));
		}
		List<String> cited = new ArrayList<String>();
		for (String order : orders) {
			Integer number = herOrderRecords.get(order);
			cited.add(order + (number == null ? "" : " [" + number + "]"));
		}
		return drug.label + " carries " + joinedAsAList(taken) + ", which this patient takes"
				+ (cited.isEmpty() ? "" : " in active order" + (cited.size() > 1 ? "s " : " ") + joinedAsAList(cited)) + ".";
	}

	/**
	 * The module's answer to two drugs proposed together, neither of them hers (ADR Decision 222), or {@code null} where the
	 * model answers: <em>"Fluconazole and Clarithromycin, asked about together; neither is one of this patient's active
	 * medications."</em>, what relates the two (the question-pair arm's finding, by its subject rows), then each drug
	 * under <em>"For X:"</em> with the answer a proposal of it alone gets from its own findings — its "No", its cautions — or
	 * that the check raised none about it. The model answered "The drug can be given, with a caution: …", a clearance naming
	 * neither drug.
	 *
	 * <p>Fail-closed on a proposal's own rule: a drug whose findings a proposal of it would leave to the model — a
	 * contraindication, an unrated relationship — leaves this to the model too.
	 *
	 * <p>A combination she takes only some of the substances of is not hers either: the line after the lead names what of it
	 * she takes, and it is given no verdict — proposing it would duplicate that, which no finding states — but what the
	 * check found about it, listed (ADR Decision 376).
	 */
	private String composeTwoProposalsTogether(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, PairChipExtent pairs,
			List<RecordMapping> mappings, List<DrugReference> orderEntries, PatientClinicalContext context) {
		// Or either of the two, each proposed alone, nothing said of the pair; or which of them to choose, which no finding makes
		// (ADR Decision 393).
		boolean either = !questionDrugs.isEmpty()
				&& QueryScopeRouter.asksAboutEitherOfTwoDrugs(wordsBesideItsNames(question, questionDrugs));
		if (questionDrugs.isEmpty()
				|| !either && !QueryScopeRouter.asksWhetherToGiveDrugsTogether(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		// Each drug as the question names it — a combination's name one drug (ADR Decision 272).
		List<AskedDrug> rowOf = askedDrugs(question, questionDrugs, context, true);
		// Which of two to choose beside a third named last, hers: the two each answered as its proposal, whose findings against
		// her orders are those against the third (ADR Decision 442). The model answered "Is diclofenac safer than ibuprofen
		// with her aspirin?" "Diclofenac is safer than Ibuprofen". A third she does not take leaves this to the model; what
		// the check found of hers alone, against her other orders, is no part of the choice asked.
		AskedDrug besideHers = null;
		if (either && rowOf.size() == 3
				&& QueryScopeRouter.asksWhichOfTwoDrugsBesideOneOfHers(wordsBesideItsNames(question, questionDrugs))) {
			if (!rowOf.get(2).isHers(herSubstances)) {
				return null;
			}
			besideHers = rowOf.get(2);
			rowOf = rowOf.subList(0, 2);
		}
		if (rowOf.size() != 2) {
			return null;
		}
		// Either of two, one of them hers: hers is said to be, and what was found against her other orders stated; the other
		// is answered as its proposal (ADR Decision 395). Two drugs given together, one hers, are Decision 306's.
		Set<AskedDrug> hersOfThem = new HashSet<AskedDrug>();
		for (AskedDrug drug : rowOf) {
			if (heldNoneOrInPart(drug, herSubstances)) {
				continue;
			}
			if (!either || !drug.isHers(herSubstances)) {
				return null;
			}
			hersOfThem.add(drug);
		}
		// Both hers, asked which is safer: each stated as hers, with what was found and no verdict (ADR Decision 443). Either of
		// two she both takes, asked otherwise, is still the model's.
		if (hersOfThem.size() == 2 && !QueryScopeRouter.asksWhichOfTwoDrugs(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		List<String> pairLines = new ArrayList<String>();
		Map<AskedDrug, List<SafetyWarning>> ofEach = new LinkedHashMap<AskedDrug, List<SafetyWarning>>();
		Map<AskedDrug, List<Integer>> numbersOfEach = new LinkedHashMap<AskedDrug, List<Integer>>();
		for (AskedDrug drug : rowOf) {
			ofEach.put(drug, new ArrayList<SafetyWarning>());
			numbersOfEach.put(drug, new ArrayList<Integer>());
		}
		List<SafetyWarning> sharing = new ArrayList<SafetyWarning>();
		List<Integer> sharingNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				sharing.add(finding);
				sharingNumbers.add(numbers.get(i));
				continue;
			}
			Set<Object> about = subjectSubstances(finding);
			if (besideHers != null && besideHers.substances.containsAll(about)) {
				continue;
			}
			boolean ofTheFirst = !Collections.disjoint(about, rowOf.get(0).substances);
			boolean ofTheSecond = !Collections.disjoint(about, rowOf.get(1).substances);
			if (SafetyWarningReadings.alreadyOrdered(finding) != null && about.size() == 1 && (ofTheFirst || ofTheSecond)
					&& hersOfThem.contains(rowOf.get(ofTheFirst ? 0 : 1))) {
				// That her orders carry the drug is what her line says.
				continue;
			}
			if (ofTheFirst && ofTheSecond && SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				if (!either) {
					pairLines.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true));
				}
			} else if (about.size() > 1 && (rowOf.get(0).substances.containsAll(about)
					|| rowOf.get(1).substances.containsAll(about))) {
				// Two ingredients of the one combination asked about: within that product, not between the two drugs.
				continue;
			} else if (about.size() == 1 && (ofTheFirst || ofTheSecond)) {
				AskedDrug drug = rowOf.get(ofTheFirst ? 0 : 1);
				ofEach.get(drug).add(finding);
				numbersOfEach.get(drug).add(numbers.get(i));
			} else {
				// A finding about neither drug alone nor their pair: not one this answer knows how to state.
				return null;
			}
		}
		List<String> lines = new ArrayList<String>();
		if (either && QueryScopeRouter.asksWhichOfTwoDrugs(wordsBesideItsNames(question, questionDrugs))) {
			lines.add(COMPARES_NO_DRUGS_LEAD);
		}
		lines.add(either && !hersOfThem.isEmpty() ? rowOf.get(0).label + " or " + rowOf.get(1).label
				+ ", each checked on its own."
				: either ? rowOf.get(0).label + " or " + rowOf.get(1).label
				+ ", each as if given alone; neither is one of this patient's active medications."
				: rowOf.get(0).label + " and " + rowOf.get(1).label
						+ ", asked about together; neither is one of this patient's active medications.");
		for (AskedDrug drug : rowOf) {
			if (hersOfThem.contains(drug)) {
				String herOrders = herStartedOrdersOf(drug, orderEntries, context, herOrderRecords);
				if (herOrders.isEmpty()) {
					return null;
				}
				lines.add(drug.label + OWN_MEDICATION_LEAD + herOrders + ".");
			}
		}
		Set<AskedDrug> takenInPart = new HashSet<AskedDrug>();
		for (AskedDrug drug : rowOf) {
			String carried = substancesSheTakesOf(drug, herSubstances, orderEntries, herOrderRecords, context);
			if (carried != null) {
				lines.add(carried);
				takenInPart.add(drug);
			}
		}
		// Where no finding relates the pair, what the data lists between them below the floor, as the question whether they
		// interact states it (ADR Decisions 329, 576): the pair is what the question asked about.
		if (!either && pairLines.isEmpty()) {
			List<DrugReference.Interaction> listed = DrugSafetyValidator.rulesBetween(rowOf.get(0).rows, rowOf.get(1).rows);
			Integer firstRecord = referenceRecordOf(rowOf.get(0), mappings);
			Integer secondRecord = referenceRecordOf(rowOf.get(1), mappings);
			if (!listed.isEmpty() && firstRecord != null && secondRecord != null) {
				pairLines.add(listingLine(rowOf.get(0), rowOf.get(1), listed, firstRecord, secondRecord));
			}
		}
		if (!pairLines.isEmpty()) {
			lines.add("Between them:");
			lines.addAll(pairLines);
		}
		for (AskedDrug drug : rowOf) {
			// Named as hers, and she is not on it: what the clinician believes she takes, never proposed, so given no answer
			// of its own against her medications; what relates it to the other is stated above (ADR Decision 655).
			if (believedHers(question, drug, herSubstances)) {
				continue;
			}
			List<SafetyWarning> its = ofEach.get(drug);
			lines.add("For " + drug.label + ":");
			if (its.isEmpty()) {
				lines.add("The interaction check raised no finding about " + drug.label
						+ (hersOfThem.contains(drug) ? " against this patient's other active medications."
								: " against this patient's active medications."));
				continue;
			}
			boolean withholds = false;
			for (SafetyWarning finding : its) {
				withholds |= licensesTheModulesNo(finding);
			}
			if (takenInPart.contains(drug) || hersOfThem.contains(drug)
					|| !withholds && !cautionsOnlyAbout(drug.substances, its)) {
				// Findings that make no verdict — a contraindication, a reason to withhold no rating makes: what the check
				// found, every one, and no verdict, as Decision 257 answers one drug (ADR Decision 305). The model answered
				// "can be given" and left a cross-reactivity out. Under "For X:", which already names the drug, with no heading of
				// their own (ADR Decision 580).
				for (int f = 0; f < its.size(); f++) {
					lines.add(findingLine(its.get(f), numbersOfEach.get(drug).get(f), orderRecordNumbers, herOrderRecords,
							true));
				}
				continue;
			}
			String composed = composeFromFindings(its, numbersOfEach.get(drug), orderRecordNumbers, herOrderRecords,
					true, pairs, Lead.GIVE, SCREEN_SCOPE, drug.substances.size() > 1 ? drug.label : null);
			if (composed == null) {
				return null;
			}
			lines.add(composed);
		}
		lines.add(BELOW_FLOOR_SCOPE);
		return withHerOwnOrdersSharingASubstance(String.join("\n", lines), sharing, sharingNumbers, orderRecordNumbers,
			herOrderRecords);
	}

	/**
	 * The answer the drug the question proposes beside a word the data does not know gets on its own (ADR Decision 602), under
	 * "For X:", as {@link #composeSeveralDrugsTogether} answers each drug she does not take: that the check raised no finding
	 * about it, what it found where its findings make no verdict, or its proposal's answer; or {@code null} where the model
	 * answers. Fail-closed: the drug is one of hers, or a finding is about something else.
	 */
	private static String composeProposedBesideAWord(AskedDrug drug, Set<Object> herSubstances, List<SafetyWarning> findings,
			List<Integer> numbers, Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords,
			PairChipExtent pairs) {
		if (drug.isHers(herSubstances)) {
			return null;
		}
		for (SafetyWarning finding : findings) {
			if (!isAbout(finding, drug.substances)) {
				return null;
			}
		}
		String heading = "For " + drug.label + ":";
		if (findings.isEmpty()) {
			return heading + "\nThe interaction check raised no finding about " + drug.label
					+ " against this patient's active medications.";
		}
		boolean withholds = false;
		for (SafetyWarning finding : findings) {
			withholds |= licensesTheModulesNo(finding);
		}
		if (!withholds && !cautionsOnlyAbout(drug.substances, findings)) {
			List<String> lines = new ArrayList<String>();
			lines.add(heading);
			for (int f = 0; f < findings.size(); f++) {
				lines.add(findingLine(findings.get(f), numbers.get(f), orderRecordNumbers, herOrderRecords, true));
			}
			return String.join("\n", lines);
		}
		String composed = composeFromFindings(findings, numbers, orderRecordNumbers, herOrderRecords, true, pairs, Lead.GIVE,
			SCREEN_SCOPE, drug.substances.size() > 1 ? drug.label : null);
		return composed == null ? null : heading + "\n" + composed;
	}

	/**
	 * The module's answer to THREE or more drugs asked about together — whether to give them together, whether they
	 * interact — any of them hers or not, or {@code null} where the model answers (ADR Decision 309): which she takes and which
	 * she does not; under "Between them:" each finding relating two of the drugs asked about; then, for each she does not take,
	 * the answer its proposal alone gets from its own findings — its "No" or its cautions, what the check found where they
	 * make no verdict (Decision 305), or that the check raised none; then the scope. Two drugs are Decisions 196, 222 and 263's.
	 * Fail-closed: a finding about a drug asked about that is neither of those is left to the model.
	 */
	private static String composeSeveralDrugsTogether(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, PairChipExtent pairs,
			PatientClinicalContext context) {
		if (questionDrugs.isEmpty()) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, true);
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		// Or which of two is safer beside a third that is not hers: the choice no finding makes, then what relates the three
		// (ADR Decision 442). The model answered "Diclofenac is safer than Ibuprofen with her aspirin".
		boolean choosing = asked.size() == 3 && QueryScopeRouter.asksWhichOfTwoDrugsBesideOneOfHers(words);
		if (asked.size() < 3 || !choosing && !QueryScopeRouter.asksWhetherToGiveDrugsTogether(words)
				&& !QueryScopeRouter.asksWhetherTwoDrugsInteract(words)) {
			return null;
		}
		List<AskedDrug> hers = new ArrayList<AskedDrug>();
		List<AskedDrug> others = new ArrayList<AskedDrug>();
		for (AskedDrug drug : asked) {
			(drug.isHers(herSubstances) ? hers : others).add(drug);
		}
		if (others.isEmpty()) {
			return null;
		}
		List<String> pairLines = new ArrayList<String>();
		// A choice states each of the three under its own heading, one of hers too (ADR Decision 442).
		List<AskedDrug> sectioned = choosing ? asked : others;
		Map<AskedDrug, List<Integer>> ofEach = new LinkedHashMap<AskedDrug, List<Integer>>();
		for (AskedDrug drug : sectioned) {
			ofEach.put(drug, new ArrayList<Integer>());
		}
		Set<String> herOrderDisplays = new HashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			if (order.getDisplay() != null) {
				herOrderDisplays.add(order.getDisplay().trim());
			}
		}
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding) || finding.isAboutAnotherOfHerMedications()) {
				continue;
			}
			Set<Object> about = subjectSubstances(finding);
			Set<Object> touched = new HashSet<Object>(about);
			touched.addAll(partnerSubstances(finding));
			List<AskedDrug> touches = new ArrayList<AskedDrug>();
			for (AskedDrug drug : asked) {
				if (!Collections.disjoint(drug.substances, touched)) {
					touches.add(drug);
				}
			}
			AskedDrug subject = null;
			for (AskedDrug drug : sectioned) {
				if (drug.substances.containsAll(about)) {
					subject = drug;
				}
			}
			// A drug she does not take against one of her own orders is that drug's own finding, stated under it; "Between
			// them" is what relates drugs the question names that she does not both take.
			boolean againstHerOwn = subject != null && !hers.isEmpty();
			for (AskedDrug drug : touches) {
				againstHerOwn &= drug == subject || hers.contains(drug);
			}
			if (touches.size() >= 2 && SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !againstHerOwn) {
				pairLines.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true));
				continue;
			}
			if (subject != null) {
				ofEach.get(subject).add(i);
			} else if ((SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())
					|| namesOnlyItsOwnOrders(finding, herOrderDisplays)) && !about.isEmpty()
					&& unionOf(hers).containsAll(about)) {
				// A contraindication to a drug of hers the question names — her allergy covering the aspirin she takes — is
				// about her own medication, and so is that drug in several of her own orders, her rifampicin in two TB
				// combinations (ADR Decisions 358, 495): neither is what giving the others asks, so neither is stated (ADR
				// Decision 619, the owner's direction that an answer carries nothing the question did not ask).
				continue;
			} else if (!Collections.disjoint(touched, unionOf(asked))) {
				// About a drug asked about, in no way this answer knows how to state.
				return null;
			}
		}
		List<String> lines = new ArrayList<String>();
		if (choosing) {
			lines.add(COMPARES_NO_DRUGS_LEAD);
		}
		if (choosing && hers.isEmpty()) {
			lines.add(asked.get(0).label + " or " + asked.get(1).label + ", each checked beside " + asked.get(2).label
					+ "; none of the three is one of this patient's active medications.");
		} else if (hers.isEmpty()) {
			lines.add(joinedAsAList(labelsOf(others)) + ", asked about together; none is one of this patient's active "
					+ "medications.");
		} else {
			lines.add(joinedAsAList(labelsOf(hers)) + (hers.size() == 1 ? " is one of this patient's active medications; "
					: " are among this patient's active medications; ") + joinedAsAList(labelsOf(others))
					+ (others.size() == 1 ? " is not." : " are not."));
		}
		if (!pairLines.isEmpty()) {
			lines.add("Between them:");
			lines.addAll(pairLines);
		}
		for (AskedDrug drug : sectioned) {
			List<SafetyWarning> its = new ArrayList<SafetyWarning>();
			List<Integer> itsNumbers = new ArrayList<Integer>();
			for (Integer i : ofEach.get(drug)) {
				its.add(findings.get(i));
				itsNumbers.add(numbers.get(i));
			}
			lines.add("For " + drug.label + ":");
			if (its.isEmpty()) {
				lines.add("The interaction check raised no finding about " + drug.label
						+ (hers.contains(drug) ? " against this patient's other active medications."
								: " against this patient's active medications."));
				continue;
			}
			boolean withholds = false;
			for (SafetyWarning finding : its) {
				withholds |= licensesTheModulesNo(finding);
			}
			// The third of a choice, asked about as hers, is proposed by no one, nor is one of the two she already takes: what
			// was found, with no verdict.
			if (choosing && (drug == asked.get(2) || hers.contains(drug))
					|| !withholds && !cautionsOnlyAbout(drug.substances, its)) {
				// Under "For X:", with no heading of their own (ADR Decision 580).
				for (int f = 0; f < its.size(); f++) {
					lines.add(findingLine(its.get(f), itsNumbers.get(f), orderRecordNumbers, herOrderRecords, true));
				}
				continue;
			}
			String composed = composeFromFindings(its, itsNumbers, orderRecordNumbers, herOrderRecords, true, pairs, Lead.GIVE,
					SCREEN_SCOPE, drug.substances.size() > 1 ? drug.label : null);
			if (composed == null) {
				return null;
			}
			lines.add(composed);
		}
		lines.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/** Each of {@code drugs}' labels, in order. */
	private static List<String> labelsOf(List<AskedDrug> drugs) {
		List<String> labels = new ArrayList<String>();
		for (AskedDrug drug : drugs) {
			labels.add(drug.label);
		}
		return labels;
	}

	/** Every substance of {@code drugs}. */
	private static Set<Object> unionOf(List<AskedDrug> drugs) {
		Set<Object> all = new HashSet<Object>();
		for (AskedDrug drug : drugs) {
			all.addAll(drug.substances);
		}
		return all;
	}

	/** Whether every partner {@code finding} names resolved to {@code substances} alone, by the rows its chip site took. */
	private static boolean namesOnlyPartnersOf(SafetyWarning finding, Set<Object> substances) {
		if (finding.namedPartners().isEmpty()) {
			return false;
		}
		for (String partner : finding.namedPartners()) {
			List<DrugReference> rows = finding.rowsOfPartner(partner);
			if (rows.isEmpty()) {
				return false;
			}
			for (DrugReference row : rows) {
				if (!substances.contains(row.substanceGroupKey())) {
					return false;
				}
			}
		}
		return true;
	}

	/** Whether one of the partners {@code finding} names resolved to one of {@code substances}, by the rows its chip site
	 *  took. */
	private static boolean namesAPartnerOf(SafetyWarning finding, Set<Object> substances) {
		for (String partner : finding.namedPartners()) {
			for (DrugReference row : finding.rowsOfPartner(partner)) {
				if (substances.contains(row.substanceGroupKey())) {
					return true;
				}
			}
		}
		return false;
	}

	/** Whether every subject row of {@code finding} is of one of {@code substances} — the finding is about that drug, which
	 *  a combination asked about by one name is several substances of (ADR Decision 272). */
	private static boolean isAbout(SafetyWarning finding, Set<Object> substances) {
		if (SafetyWarningReadings.subjectRows(finding).isEmpty()) {
			return false;
		}
		for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
			if (!substances.contains(row.substanceGroupKey())) {
				return false;
			}
		}
		return true;
	}

	/** The substances {@code finding}'s subject rows are of. */
	/**
	 * Whether {@code question} asks of one thing standing where a drug's name would — "amox ok?" — and so never of her
	 * medications as a whole (ADR Decision 514). {@code UnrecognisedDrugName.asksOfOneThingInADrugsPlace}, for the reading
	 * {@code LlmInferenceService} does not ask the model for.
	 */
	public static boolean asksOfOneThingInADrugsPlace(String question) {
		return UnrecognisedDrugName.asksOfOneThingInADrugsPlace(question);
	}

	/**
	 * Whether {@code finding} is about none of {@code substances} — neither its subject nor any partner it was decided against
	 * is one of them — where it states either (ADR Decision 387). A finding stating neither is not known to be unrelated, so
	 * it is never said to be. The one test of whether a finding answers a question naming those substances, for the answer
	 * the module composes and for the chips a response publishes.
	 */
	public static boolean isAboutNoneOf(SafetyWarning finding, Set<Object> substances) {
		if (substances == null || substances.isEmpty()) {
			return false;
		}
		Set<Object> about = subjectSubstances(finding);
		for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
			for (DrugReference row : rows) {
				about.add(row.substanceGroupKey());
			}
		}
		return !about.isEmpty() && Collections.disjoint(about, substances);
	}

	private static Set<Object> subjectSubstances(SafetyWarning finding) {
		Set<Object> about = new HashSet<Object>();
		for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
			about.add(row.substanceGroupKey());
		}
		return about;
	}

	/**
	 * The module's answer to a drug proposed together with one of hers — {@code QueryScopeRouter.asksWhetherToGiveDrugsTogether}
	 * naming two drugs, exactly one of them not hers — where no finding is about the drug proposed: her drug named, then
	 * {@link #composeFromBelowFloor} or {@link #composeFromNoPair} of the proposed drug alone, over what the drug-in-play
	 * arm stated of it ({@code PairChipExtent.Sink.statedFor}, as {@link #composeAfterAList} reads it: two drugs open the
	 * question-pair arm, which states no rows below the floor), as its proposal alone is answered (ADR Decision 306).
	 * {@code null} otherwise; a finding about it is {@link #composeTogetherWithHerOwn}'s.
	 */
	private String composeProposedBesideHerOwnUnrated(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, PairChipExtent.Sink pairExtent, List<RecordMapping> mappings,
			List<DrugReference> orderEntries, Map<DrugReference, SubstanceRendering> matched, PatientClinicalContext context,
			boolean states, List<PatientClinicalContext.ActiveDrugOrder> unidentified) {
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		if (asked.size() != 2 || !QueryScopeRouter.asksWhetherToGiveDrugsTogether(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		AskedDrug proposed = null;
		AskedDrug hers = null;
		for (AskedDrug drug : asked) {
			if (drug.isHers(herSubstances)) {
				hers = drug;
			} else {
				proposed = proposed == null ? drug : null;
			}
		}
		if (proposed == null || hers == null || proposed.substances.size() != 1) {
			return null;
		}
		for (SafetyWarning finding : notHerOwnOrdersSharingASubstance(findings)) {
			if (isAbout(finding, proposed.substances)) {
				return null;
			}
		}
		PairChipExtent own = pairExtent.statedFor(proposed.substances.iterator().next());
		String alone = composeFromBelowFloor(true, proposed.rows, herSubstances, own, mappings, context);
		if (alone == null) {
			alone = composeFromNoPair(true, proposed.rows, herSubstances, orderEntries, own, mappings, matched, context,
					states, unidentified);
		}
		return alone == null ? null : hers.label + OWN_MEDICATION_LEAD + ".\n" + alone;
	}

	/**
	 * The module's answer to two drugs asked about together where one is hers (ADR Decision 196): <em>"Ibuprofen is one of
	 * this patient's active medications."</em>, then the answer a proposal of the other drug alone gets from its own
	 * findings ({@link #composeFromFindings}) — its "No", licensed by a rated interaction as always, or its cautions —
	 * which carries the pair asked about among them. Her own drug's findings against her other medications are not its
	 * lines; the validator draws their chips apart.
	 */
	private String composeTogetherWithHerOwn(String question, List<DrugReference> questionDrugs,
			List<AskedDrug> ownNamed, Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, PairChipExtent pairs,
			PatientClinicalContext context, List<DrugReference> orderEntries) {
		AskedDrug proposed = theOneOfTwoDrugsNotHers(question, questionDrugs, ownNamed, herSubstances, findings);
		List<DrugReference> proposedRows = proposed.rows;
		// Each of hers once, in the question's order (ADR Decision 263): "Nevirapine and Lopinavir are among …".
		List<String> herLabels = new ArrayList<String>();
		Set<Object> herAsked = new HashSet<Object>();
		AskedDrug named = null;
		for (AskedDrug drug : withOwnNamed(askedDrugs(question, questionDrugs, context, false), ownNamed)) {
			if (drug.substances.equals(proposed.substances)) {
				named = drug;
			} else {
				herLabels.add(drug.label);
				// Her drug is the order she takes it in, every substance of it (ADR Decisions 285, 288): "Does lopinavir affect
				// methadone?" of a patient on lopinavir / ritonavir asks of the ritonavir in that order too.
				herAsked.addAll(ofHerOrders(drug, orderEntries, context));
			}
		}
		String hers = herLabels.size() == 1 ? herLabels.get(0) + OWN_MEDICATION_LEAD
				: String.join(", ", herLabels.subList(0, herLabels.size() - 1)) + " and " + herLabels.get(herLabels.size() - 1)
						+ " are among this patient's active medications";
		// A drug the question names as hers that she does not take is said not to be, before anything is said of it (as ADR
		// Decision 260 says it of one drug): "Does her cotrimoxazole interact with her lopinavir?" of a patient on no
		// lopinavir (ADR Decision 272).
		String notHers = named != null && namedAsHers(question, named) ? named.label + NOT_HER_MEDICATION + "\n" : "";
		List<SafetyWarning> ofIt = new ArrayList<SafetyWarning>();
		List<Integer> ofItNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			if (isAbout(findings.get(i), proposed.substances)) {
				ofIt.add(findings.get(i));
				ofItNumbers.add(numbers.get(i));
			}
		}
		// Whether the two interact is a question about the pair, answered "Yes" (ADR Decision 218); the gate admitted it only
		// where a finding relates them. Whether one changes an effect of the other is answered with neither (ADR Decision
		// 249): the data relates the pair, never the effect asked about.
		List<String> words = wordsBesideItsNames(question, questionDrugs, ownNamed);
		// The other named as hers, and she is not on it, is what the clinician believes she takes and never proposed: the
		// pair is asked as whether the two interact, as Decision 260 asks it of one drug (ADR Decision 655).
		boolean believedHers = !notHers.isEmpty();
		Lead lead = QueryScopeRouter.asksWhetherTwoDrugsInteract(words) ? Lead.INTERACTS
				: QueryScopeRouter.asksWhetherOneDrugChangesTheOther(words) ? Lead.NOT_GIVE
						: believedHers ? Lead.INTERACTS : Lead.of(question, proposedRows);
		// A question about the pair — whether they interact, whether one changes the other — states the other drug against
		// her drug asked about alone, never against her other medications (ADR Decision 617, the owner's direction that an
		// answer carries nothing the question did not ask). A proposal of the two keeps them all: giving the other drug is what
		// it asks, and its findings against all she takes answer that (ADR Decision 196).
		// Nor, where the question asks nothing a contraindication answers, is any other finding of the other drug stated —
		// her allergy covering it, a condition of hers: neither says what relates the two (ADR Decision 618). "Is naproxen
		// contraindicated with her aspirin?" asks what her allergy answers, and keeps it (ADR Decision 359).
		boolean aboutThePair = asksAboutThePair(words) || believedHers;
		// Of the pair, how the one acts on the other asks nothing her allergy answers (ADR Decision 627).
		boolean keepsTheRest = aboutThePair ? QueryScopeRouter.asksWhatAContraindicationAnswersOfThePair(question)
				: QueryScopeRouter.asksWhatAContraindicationAnswers(question);
		if (aboutThePair && !herAsked.isEmpty()) {
			List<SafetyWarning> pairOnly = new ArrayList<SafetyWarning>();
			List<Integer> pairOnlyNumbers = new ArrayList<Integer>();
			for (int i = 0; i < ofIt.size(); i++) {
				if (SafetyWarning.TYPE_INTERACTION.equals(ofIt.get(i).getType()) ? hasPartnerOf(ofIt.get(i), herAsked)
						: keepsTheRest) {
					pairOnly.add(ofIt.get(i));
					pairOnlyNumbers.add(ofItNumbers.get(i));
				}
			}
			if (pairOnly.isEmpty()) {
				return null;
			}
			ofIt = pairOnly;
			ofItNumbers = pairOnlyNumbers;
		}
		String composed = composeFromFindings(ofIt, ofItNumbers, orderRecordNumbers, herOrderRecords, true, pairs,
				lead, SCREEN_SCOPE, proposed.substances.size() > 1 ? proposed.label : null);
		return composed == null ? null : notHers + hers + ".\n" + composed;
	}

	/**
	 * Her active orders a question names by their OWN names — a display or concept name the reference data does not carry,
	 * such as a local brand — in the question's order, each with the name it was named by (ADR Decision 265). A name the
	 * data carries is the existing resolution's, so it is never one of these. A name is matched as written up to its first
	 * word with a digit, so "Cotrimoxazole 960mg" is named by "cotrimoxazole".
	 */
	static Map<PatientClinicalContext.ActiveDrugOrder, String> herOrdersNamedIn(String question,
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

	/**
	 * Each of her orders {@code question} names by its own name ({@link #herOrdersNamedIn}) as one drug asked about — its
	 * substances those of the order entries that carry it, its label the question's name for it — where the question also
	 * names a drug the data carries; none otherwise (ADR Decision 583). So a drug proposed beside "his klarizom" is answered
	 * as it is beside "his clarithromycin", and not by the model.
	 */
	private List<AskedDrug> herOrdersAskedByTheirOwnNames(String question, List<DrugReference> questionDrugs,
			List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (questionDrugs.isEmpty() || orderEntries == null || context == null) {
			return Collections.emptyList();
		}
		String folded = DrugReference.foldedLower(question);
		// A word the data's own names already mark is theirs: "her tenofovir" of a patient on tenofovir disoproxil.
		boolean[] theirs = namedCharacters(folded, questionDrugs);
		List<AskedDrug> asked = new ArrayList<AskedDrug>();
		for (Map.Entry<PatientClinicalContext.ActiveDrugOrder, String> named : herOrdersNamedIn(question, context,
			drugReferenceService).entrySet()) {
			int start = DrugReference.wordIndex(folded, DrugReference.foldedLower(named.getValue()), 0);
			boolean marked = start < 0;
			for (int k = Math.max(start, 0); !marked && k < start + DrugReference.foldedLower(named.getValue()).length()
					&& k < theirs.length; k++) {
				marked = theirs[k];
			}
			if (marked) {
				continue;
			}
			Set<Object> substances = new LinkedHashSet<Object>();
			List<DrugReference> rows = new ArrayList<DrugReference>();
			for (DrugReference entry : orderEntries) {
				if (DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context)
						.contains(named.getKey()) && substances.add(entry.substanceGroupKey())) {
					rows.add(entry);
				}
			}
			if (rows.isEmpty()) {
				continue;
			}
			String stem = named.getValue();
			asked.add(new AskedDrug(substances, rows, rows.get(0), Character.toUpperCase(stem.charAt(0)) + stem.substring(1),
					start, stem));
		}
		return asked;
	}

	/** {@code asked} with {@code ownNamed} among them, in the order the question names them; one it names nowhere last. */
	private static List<AskedDrug> withOwnNamed(List<AskedDrug> asked, List<AskedDrug> ownNamed) {
		if (ownNamed.isEmpty()) {
			return asked;
		}
		List<AskedDrug> all = new ArrayList<AskedDrug>(asked);
		all.addAll(ownNamed);
		Collections.sort(all, Comparator.comparingInt(drug -> drug.start < 0 ? Integer.MAX_VALUE : drug.start));
		return all;
	}

	/** {@link #wordsBesideItsNames(String, List)}, with the name of each of {@code ownNamed} marked a drug's name too. */
	static List<String> wordsBesideItsNames(String question, List<DrugReference> entries, List<AskedDrug> ownNamed) {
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

	/** The substances {@code finding} is ABOUT: its subject rows', or — the screen states none — those of the order entries
	 *  its label is (ADR Decision 265). */
	private static Set<Object> subjectSubstances(SafetyWarning finding, List<DrugReference> orderEntries) {
		Set<Object> subject = new LinkedHashSet<Object>();
		for (DrugReference row : SafetyWarningReadings.subjectRows(finding)) {
			subject.add(row.substanceGroupKey());
		}
		if (subject.isEmpty() && finding.getDrug() != null) {
			for (DrugReference entry : orderEntries) {
				if (finding.getDrug().equals(entry.displayLabel())) {
					subject.add(entry.substanceGroupKey());
				}
			}
		}
		return subject;
	}

	/**
	 * Whether {@code question} names two of her orders by their own names ({@link #herOrdersNamedIn}) in a two-drug shape —
	 * whether they may be given together, interact, or what one does beside the other — and nothing else (ADR Decision 265).
	 */
	static boolean asksAboutTwoOfHerOrdersByName(String question, PatientClinicalContext context,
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
	enum OneOfHerOrdersAsked {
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
	static OneOfHerOrdersAsked asksAboutOneOfHerOrdersByName(String question, PatientClinicalContext context,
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
	static boolean asksOfTheSafetyOfAGroupOfHers(String question, List<CrossReactivityGroup> carried) {
		// What to avoid giving her with or because of a group of hers, by the router's closed grammar, is what to avoid giving
		// with it: "her" given the drug is no thing of hers, nor "because" a word asking of something besides them (ADR
		// Decision 796).
		if (question != null && QueryScopeRouter.asksWhatNotToTakeWithAGroupOfHers(question)) {
			question = TO_AVOID_GIVING_HER_WITH.matcher(question).replaceAll("$1 with");
		}
		// How one group of hers affects another, by the router's closed grammar, is whether it does: "how" is no word of
		// something asked besides them (ADR Decision 803).
		if (question != null && QueryScopeRouter.asksHowOneGroupOfHersAffectsAnother(question)) {
			question = question.replaceFirst("(?i)^\\s*how\\s+", "");
		}
		// What interactions to watch for with a group of hers, by the router's closed grammar, is what its interactions are:
		// "watch" and "look out" are no words of something asked besides them (ADR Decision 800).
		if (question != null && QueryScopeRouter.asksWhatInteractionsToWatchForWithAGroupOfHers(question)) {
			question = INTERACTIONS_TO_WATCH_FOR_WITH.matcher(question).replaceAll("what are the interactions of");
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

	/** The interactions to watch for with, in {@link QueryScopeRouter#asksWhatInteractionsToWatchForWithAGroupOfHers}'s
	 *  grammar (ADR Decision 800). */
	private static final Pattern INTERACTIONS_TO_WATCH_FOR_WITH = Pattern.compile("(?i)\\bwhat (?:drug )?interactions (?:should|do|"
		+ "must) (?:i|we) (?:need to )?(?:watch(?: out)? for|look out for|monitor for|be aware of|know about) with\\b");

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
	static boolean namesAGroupOfHersNotAskedOf(String question, List<CrossReactivityGroup> carried) {
		return question != null && (!DrugClassTerms.herMedicationGroupsNamed(question, carried).isEmpty()
				|| DrugClassTerms.unresolvedGroupOfHers(question, carried) != null)
				&& !asksOfTheSafetyOfAGroupOfHers(question, carried);
	}

	/** Whether the data resolves {@code words} to drugs, every one of them among {@code drugs}: "alcohol" to ethanol, which
	 *  names neither (ADR Decision 647). */
	private boolean resolvesToOnly(String words, List<DrugReference> drugs, List<DrugReference> orderEntries) {
		if (words == null || words.trim().isEmpty()) {
			return false;
		}
		List<DrugReference> resolved = QuestionSubstanceTerms.findImpliedByQuestion(drugReferenceService, words, orderEntries);
		return !resolved.isEmpty() && drugs.containsAll(resolved);
	}

	/** Whether {@code words} name one of {@code drugs}, by its name or an alias (ADR Decision 632). */
	private static boolean namesADrugOf(String words, List<DrugReference> drugs) {
		if (words == null || words.isEmpty()) {
			return false;
		}
		for (DrugReference drug : drugs) {
			List<String> names = new ArrayList<String>(drug.getAliases());
			names.add(drug.getName());
			for (String name : names) {
				if (name != null && DrugReference.containsWord(words, name)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Whether {@code question} names only groups of hers beside its drug, by one of its names or by a word the data resolves
	 *  it from ("alcohol", ethanol; ADR Decision 647), and, with those groups read as her medications, asks of the drug
	 *  beside them (ADR Decisions 632, 809). */
	private boolean asksOfADrugBesideAGroupOfHers(String question, List<DrugReference> questionDrugs,
			List<DrugReference> orderEntries) {
		List<CrossReactivityGroup> carried = drugReferenceService.getCrossReactivityGroups();
		return DrugClassTerms.namesOnlyGroupsOfHers(question, carried,
			words -> namesADrugOf(words, questionDrugs) || resolvesToOnly(words, questionDrugs, orderEntries))
				&& asksOfADrugBesideHerMedications(DrugClassTerms.withHerGroupsAsHerMedications(question, carried), questionDrugs);
	}

	/** Whether {@code asHers}, a question with her groups read as her medications, asks whether its one drug interacts with
	 *  them or is safe with them — "Does fluconazole interact with his medications?" of "… with his TB drugs?" (ADR Decisions
	 *  313, 632). */
	private boolean asksOfADrugBesideHerMedications(String asHers, List<DrugReference> questionDrugs) {
		return asksWhetherItInteracts(asHers, questionDrugs)
				|| QueryScopeRouter.asksWhetherADrugIsSafeWithHerMedications(wordsBesideItsNames(asHers, questionDrugs))
				// and the drug proposed beside them, "Is it safe to give dolutegravir with his TB treatment?", "Is it ok to add
				// dolutegravir to his TB drugs?" (ADR Decision 635)
				|| BESIDE_HER_MEDICATIONS.matcher(asHers).find()
						&& QueryScopeRouter.asksWhetherToGiveADrug(wordsBesideItsNames(asHers, questionDrugs));
	}

	/** The drug placed in a group of hers: "rifampicin in his TB drugs", "one of her ARVs" (ADR Decision 648). */
	private static final Pattern THE_DRUG_IN_A_GROUP_OF_HERS = Pattern.compile("(?i)\\b(?:in|among|from|part of|one of) (?:his|"
			+ "her|their|the patient's) ");

	/** Her medications joined to a drug a question proposes: "with his medications", "to his medications", "between
	 *  warfarin and her medications" (ADR Decision 635). */
	private static final Pattern BESIDE_HER_MEDICATIONS = Pattern.compile("(?i)\\b(?:with|alongside|beside|to|plus|and|"
			+ "together with|on top of|while (?:he is |she is |they are )?(?:on|taking)) (?:(?:any|all) of )?(?:his|her|their) "
			+ "medications\\b");

	/**
	 * Whether {@code question} asks of the interactions of a group of hers named by a class or by words nothing resolves —
	 * not Decision 630's groups alone, whose questions naming a class beside them ("Is it safe to give him a statin with his
	 * ARVs?") keep their class's own answer — and of nothing else (ADR Decision 631).
	 */
	static boolean asksOfAClassOfHers(String question, List<CrossReactivityGroup> carried) {
		return asksOfTheSafetyOfAGroupOfHers(question, carried)
				&& !(DrugClassTerms.unresolvedGroupOfHers(question, carried) == null
						&& DrugClassTerms.onlyGroupsOfDecision630(DrugClassTerms.herMedicationGroupsNamed(question, carried)));
	}

	/**
	 * Whether the screen of her medications runs for {@code question} as a question of a group of hers alone: admitted by
	 * {@link #asksOfTheSafetyOfAGroupOfHers}, and, with her groups read as her medications, naming no other drug class and
	 * no word in a drug's place the data does not recognise — "Do klarizom and his ARVs interact?" runs none (ADR Decisions
	 * 183, 631).
	 */
	static boolean screensAGroupOfHers(String question, DrugReferenceService service) {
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
	static boolean namesAWordBesideHerGroups(String question, DrugReferenceService service) {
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

	/** Asked to be all right, as safe, ok or fine — and to be taken, given or continued so: "safe to give", "fine to take his
	 *  TB drugs", "given safely" (ADR Decision 637). */
	private static final String ALL_RIGHT = "(?:(?:safe|ok|okay|fine|alright|all right|compatible)(?: to (?:take|give|use|"
			+ "continue|combine|restart|start)(?: [^?]*?)?)?|safely)";

	/** The openers of a question of her medications' record: when, why, who, how long — none asking of their safety, "When
	 *  is it safe to restart his ARVs with his TB drugs?" (ADR Decision 637). */
	private static final Pattern OF_THEIR_RECORD = Pattern.compile("(?i)\\s*(?:when|why|who|since when|how long)\\b");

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

	/** Each of {@code groups}' names as the answer speaks them, as several of her orders. */
	private static List<String> spokenNames(List<String> groups) {
		List<String> spoken = new ArrayList<String>();
		for (String group : groups) {
			spoken.add(DrugClassTerms.spokenName(group, true));
		}
		return spoken;
	}

	/**
	 * The module's answer to a question about one or two groups of her own medications named by their words — "Any
	 * interactions between his ARVs and TB drugs?", "Any interactions between his TB drugs?", "Do any of his ARVs interact with
	 * each other?", "Any interactions with her TB treatment?" — over the orders the data files in each group
	 * ({@link #activeOrdersFiledUnder}, Decision 275's reading), adding to {@code stated} each finding it states; or
	 * {@code null} where the question names no such group, or two that are one, or more than two, or her orders were not
	 * read (ADR Decision 630). Two groups: what the check relates between them. One group among itself: what it relates
	 * among them. One group otherwise: what it relates them to. A group none of her orders is in is said to be absent, and
	 * nothing else stands in for it. On the demo replica each of these was answered with his whole screen — a patient on no
	 * TB drug asked "Any interactions between his TB drugs?" was given his antiretrovirals against each other.
	 */
	private String composeHerMedicationGroups(String question, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries,
			PatientClinicalContext context, Set<String> stated, Map<String, SafetyWarning> asStated) {
		return composeHerMedicationGroups(question, findings, numbers, orderRecordNumbers, herOrderRecords, orderEntries, context,
			stated, asStated, null);
	}

	/**
	 * {@code chip} as the module's answer stated it — over only the orders the question asked about, where it merged one
	 * mechanism over more of them (ADR Decision 633) — or {@code chip} itself, with what the answer set on it either way
	 * (ADR Decision 840). The one reader of what {@code markFindingsAsStated} recorded.
	 */
	public static AnswerChip asStated(PatientChart chart, AnswerChip chip) {
		Object stated = chart == null || chip == null ? null
				: chart.getFindingsAsStated().get(chip.getWarning().getDetail());
		if (!(stated instanceof SafetyWarning)) {
			return chip;
		}
		// Stated in the answer as the chip it replaces was, so a client does not repeat it beneath the answer, and naming
		// the record that chip's finding has, which the module's line restating it cites where the module answers: the
		// finding as stated was kept before any record number was joined, so it takes the chip's.
		return chip.withWarning((SafetyWarning) stated);
	}

	/** Whether any interaction finding names one of {@code substances}, as its subject or a partner (ADR Decision 648). */
	private static boolean anyFindingOf(List<SafetyWarning> findings, Set<Object> substances, List<DrugReference> orderEntries) {
		for (SafetyWarning finding : findings) {
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				continue;
			}
			if (!Collections.disjoint(subjectSubstances(finding, orderEntries), substances)) {
				return true;
			}
			for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
				for (DrugReference row : rows) {
					if (substances.contains(row.substanceGroupKey())) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Whether {@code finding}, a chip of one partner or one merging several, relates the groups' {@code substances} as
	 *  the question asks of them: between two, among one, or one to anything (ADR Decisions 630, 633). */
	private static boolean relatesToTheGroups(SafetyWarning finding, List<DrugReference> orderEntries,
			List<Set<Object>> substances, boolean between, boolean among) {
		Set<Object> subject = subjectSubstances(finding, orderEntries);
		Set<Object> partners = new LinkedHashSet<Object>();
		for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
			for (DrugReference row : rows) {
				partners.add(row.substanceGroupKey());
			}
		}
		// and the order a class-only finding names — "… in the same ATC class (J05AF) as active order Stavudine" — whose rows
		// it carries for this question (ADR Decisions 584, 648): without them "Does lamivudine interact with his ARVs?" was
		// told the check relates lamivudine to none of them
		for (DrugReference row : SafetyWarningReadings.classPartnerRows(finding)) {
			partners.add(row.substanceGroupKey());
		}
		boolean sharing = SafetyWarningReadings.statesOrdersSharingASubstance(finding);
		Set<Object> first = substances.get(0);
		if (between) {
			Set<Object> second = substances.get(1);
			return !sharing && (!Collections.disjoint(subject, first) && !Collections.disjoint(partners, second)
					|| !Collections.disjoint(subject, second) && !Collections.disjoint(partners, first));
		}
		if (among) {
			return sharing ? !Collections.disjoint(subject, first)
					: !Collections.disjoint(subject, first) && !Collections.disjoint(partners, first);
		}
		return !Collections.disjoint(subject, first) || !sharing && !Collections.disjoint(partners, first);
	}

	/**
	 * As above, or — with {@code asked} one drug the question asks about beside one group of her medications the module
	 * resolves, "Does fluconazole interact with his TB drugs?" — what the check relates between that drug and that group,
	 * each finding stated and nothing of her other medications; {@code null} where the group is not resolved, or the drug is
	 * itself in it (ADR Decision 632). The caller decides that the question asks of the two.
	 */
	private String composeHerMedicationGroups(String question, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries,
			PatientClinicalContext context, Set<String> stated, Map<String, SafetyWarning> asStated, AskedDrug asked) {
		List<CrossReactivityGroup> carried = drugReferenceService.getCrossReactivityGroups();
		List<String> groups = DrugClassTerms.herMedicationGroupsNamed(question, carried);
		String unresolved = DrugClassTerms.unresolvedGroupOfHers(question, carried);
		// Beside one drug, any number of her groups the module resolves, the drug asked against them all (ADR Decision 646).
		if (orderEntries == null || (asked == null ? !asksOfTheSafetyOfAGroupOfHers(question, carried)
				: unresolved != null || groups.isEmpty())) {
			return null;
		}
		// A group the module cannot resolve to her orders — "his BP meds", "his antihypertensives" — is said to be that, and
		// nothing stands in for it: his whole screen did (ADR Decision 631).
		if (unresolved != null) {
			return GROUP_NOT_IDENTIFIED_OPENING + unresolved + "\" the question names. Ask about a drug by name to have it "
					+ "checked.";
		}
		// Three or more groups are answered over what the check relates among them all (ADR Decision 636).
		// Only where the data files each of her identified orders under some ATC code: an order it files under none may be
		// in the group, and nothing could be said of the group's members or its absence. Said, and never the screen in its
		// place (ADR Decision 631).
		List<String> uncoded = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			boolean coded = !order.getAtcCodes().isEmpty();
			boolean identified = false;
			for (DrugReference entry : orderEntries) {
				if (DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context).contains(order)) {
					identified = true;
					coded |= !entry.normalizedAtcCodes().isEmpty();
				}
			}
			if (identified && !coded && !uncoded.contains(order.getDisplay())) {
				uncoded.add(order.getDisplay());
			}
		}
		if (!uncoded.isEmpty()) {
			return GROUP_MEMBERSHIP_NOT_IDENTIFIED_OPENING + DrugSafetyValidator.joinPartners(uncoded) + (uncoded.size() == 1 ? " is"
					: " are") + " among the " + String.join(" or ", spokenNames(groups)) + " the question names: the drug data "
					+ "files " + (uncoded.size() == 1 ? "it" : "them") + " under no drug class.";
		}
		// A group the question places the drug in, which she has none of, names the drug and is no group it is asked against:
		// "Does rifampicin in his TB drugs interact with his ARVs?" of a patient on no TB drug; never "amoxicillin with his
		// antibiotics", which asks of them (ADR Decision 648).
		if (asked != null && THE_DRUG_IN_A_GROUP_OF_HERS.matcher(question).find()) {
			Set<String> itsCodes = new LinkedHashSet<String>();
			for (DrugReference row : asked.rows) {
				itsCodes.addAll(row.normalizedAtcCodes());
			}
			List<String> askedAgainst = new ArrayList<String>();
			for (String group : groups) {
				Predicate<Set<String>> inGroup = DrugClassTerms.membersOf(group, carried);
				List<PatientClinicalContext.ActiveDrugOrder> orders = inGroup == null ? null
						: activeOrdersFiledUnder(inGroup, orderEntries, context);
				if (!(inGroup != null && !itsCodes.isEmpty() && inGroup.test(itsCodes) && orders != null && orders.isEmpty())) {
					askedAgainst.add(group);
				}
			}
			if (askedAgainst.isEmpty()) {
				return null;
			}
			groups = askedAgainst;
		}
		List<Set<Object>> substances = new ArrayList<Set<Object>>();
		List<String> members = new ArrayList<String>();
		List<String> absent = new ArrayList<String>();
		// Every group's orders, each beside its name as the answer names it, for a drug that is one of them (ADR Decision 648).
		List<PatientClinicalContext.ActiveDrugOrder> groupOrders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		List<String> groupOrderNames = new ArrayList<String>();
		for (String group : groups) {
			Predicate<Set<String>> inGroup = DrugClassTerms.membersOf(group, carried);
			List<PatientClinicalContext.ActiveDrugOrder> orders = activeOrdersFiledUnder(inGroup, orderEntries, context);
			List<String> each = eachOrderFiledUnder(inGroup, orderEntries, context);
			if (orders == null) {
				return null;
			}
			Set<Object> ofIt = new LinkedHashSet<Object>();
			for (DrugReference entry : orderEntries) {
				// A substance the data files under no code at all is the group's where its order is: lopinavir, coded under
				// nothing, of "Lopinavir / ritonavir", whose ritonavir is an antiretroviral.
				if (!Collections.disjoint(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries,
					context), orders) && (entry.normalizedAtcCodes().isEmpty()
						|| inGroup.test(entry.normalizedAtcCodes()))) {
					ofIt.add(entry.substanceGroupKey());
				}
			}
			substances.add(ofIt);
			members.add(each == null || each.isEmpty() ? "" : DrugSafetyValidator.joinPartners(collapsedByName(each)));
			if (each != null && each.size() == orders.size()) {
				groupOrders.addAll(orders);
				groupOrderNames.addAll(each);
			}
			if (orders.isEmpty()) {
				absent.add("No " + DrugClassTerms.spokenName(group, false) + DrugClassTerms.readAs(group, carried)
						+ " is among this patient's active medications the drug data identifies.");
			}
		}
		// Beside one drug too, a group she has none of is said to be that, as a class she has none of is (ADR Decision 649).
		// Decision 632 kept the drug's answer over all her medications because "No antibiotic is among …" was said of a patient
		// on rifampicin, which Decision 634 counts among her antibiotics. Never in place of a proposal's own answer, whose
		// groups are where she is asked to take it — "Can she take fluconazole while on her TB drugs?" asks whether she may
		// (ADR Decision 402); nor of the groups she has, which the drug is answered over, after the line (ADR Decision 649).
		String absentLead = null;
		// Her groups asked of anything else too: the groups she has are still asked of it, after the line (ADR Decision 658).
		if (!absent.isEmpty() && (asked != null || DrugClassTerms.asksOfAnythingElse(question))) {
			if (absent.size() == groups.size()) {
				if (asked != null && QueryScopeRouter.asksWhetherToGiveADrug(wordsBesideItsNames(question, asked.rows))) {
					return null;
				}
				return String.join("\n", absent);
			}
			List<String> present = new ArrayList<String>();
			List<Set<Object>> presentSubstances = new ArrayList<Set<Object>>();
			List<String> presentMembers = new ArrayList<String>();
			for (int g = 0; g < groups.size(); g++) {
				if (!members.get(g).isEmpty()) {
					present.add(groups.get(g));
					presentSubstances.add(substances.get(g));
					presentMembers.add(members.get(g));
				}
			}
			if (present.size() + absent.size() != groups.size()) {
				return null;
			}
			absentLead = String.join("\n", absent);
			groups = present;
			substances = presentSubstances;
			members = presentMembers;
			absent.clear();
		}
		if (!absent.isEmpty()) {
			return String.join("\n", absent);
		}
		String askedAs = asked == null ? null : asked.label;
		String itsOrderAlone = null;
		boolean itsOrderSingle = false;
		String othersOfTheGroups = null;
		List<String> askedBesideOnly = null;
		// A drug she takes, asked beside a group it is not one of, is hers there too: "Can she take co-trimoxazole with her ARVs?"
		// of a patient on co-trimoxazole was told its Minor finding with her lamivudine alone, never that she takes it (ADR
		// Decision 698).
		boolean besideGroupsItIsNotOf = false;
		if (asked != null) {
			// The drug asked about against its groups' members, together: "Is fluconazole safe with his ARVs and TB drugs?"
			// asks of fluconazole against either, and never of the groups against each other (ADR Decision 646).
			Set<Object> ofTheGroups = new LinkedHashSet<Object>();
			for (Set<Object> ofOne : substances) {
				ofTheGroups.addAll(ofOne);
			}
			Set<Object> ofTheAsked = asked.substances;
			// A drug that is one of them is asked with the whole order it is taken in against their other members: narrowed to
			// the drug alone, "Does ritonavir interact with his ARVs?" of a patient on lopinavir/ritonavir left out lopinavir's
			// Major interaction with his nevirapine, which the drug's own answer states of its order (ADR Decisions 292, 646,
			// 648).
			besideGroupsItIsNotOf = Collections.disjoint(asked.substances, ofTheGroups);
			if (!besideGroupsItIsNotOf) {
				Set<PatientClinicalContext.ActiveDrugOrder> itsOrders = new LinkedHashSet<PatientClinicalContext.ActiveDrugOrder>();
				for (DrugReference entry : orderEntries) {
					if (asked.substances.contains(entry.substanceGroupKey())) {
						itsOrders.addAll(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context));
					}
				}
				ofTheAsked = new LinkedHashSet<Object>(asked.substances);
				for (DrugReference entry : orderEntries) {
					if (!Collections.disjoint(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries,
						context), itsOrders)) {
						ofTheAsked.add(entry.substanceGroupKey());
					}
				}
				// Only where the findings of the order's other substances were drawn: "Is ritonavir safe with his ARVs?" drew
				// none of lopinavir's, and was told the check relates the order to none of his ARVs beside lopinavir's Major
				// finding with his nevirapine (ADR Decision 648).
				Set<Object> companions = new LinkedHashSet<Object>(ofTheAsked);
				companions.removeAll(asked.substances);
				if (!companions.isEmpty() && !anyFindingOf(findings, companions, orderEntries)) {
					return null;
				}
				// Named beside groups it is not one of — "Does rifampicin in his TB drugs interact with his ARVs?" — it is asked
				// against those alone; one of every group named, against their other members.
				List<String> notItsGroups = new ArrayList<String>();
				Set<Object> ofTheOtherGroups = new LinkedHashSet<Object>();
				for (int g = 0; g < groups.size(); g++) {
					if (Collections.disjoint(substances.get(g), ofTheAsked)) {
						notItsGroups.add(groups.get(g));
						ofTheOtherGroups.addAll(substances.get(g));
					}
				}
				if (!notItsGroups.isEmpty()) {
					ofTheGroups = ofTheOtherGroups;
					askedBesideOnly = notItsGroups;
				}
				ofTheGroups.removeAll(ofTheAsked);
				List<String> itsNames = new ArrayList<String>();
				List<String> others = new ArrayList<String>();
				for (int o = 0; o < groupOrders.size(); o++) {
					(itsOrders.contains(groupOrders.get(o)) ? itsNames : others).add(groupOrderNames.get(o));
				}
				// Its own order every member of the group: what the check relates among that order's substances, "Is rifampicin
				// safe with her TB drugs?" of a patient whose one TB-drug order is rifampicin's RHZE order (ADR Decision 652),
				// or the drug alone in it (ADR Decision 654).
				boolean onlyItsOrder = askedBesideOnly == null && ofTheGroups.isEmpty() && others.isEmpty()
						&& !itsNames.isEmpty() && groupOrders.size() == itsNames.size();
				// Else nothing of the group but its own order, or a group answer whose orders cannot be named apart: its own
				// answer
				if (!onlyItsOrder && (ofTheGroups.isEmpty() || others.isEmpty() || itsNames.isEmpty()
						|| groupOrders.size() != itsNames.size() + others.size())) {
					return null;
				}
				// Its order named where it carries more than the drug: "Ritonavir (taken in Lopinavir / ritonavir)".
				String taken = DrugSafetyValidator.joinPartners(collapsedByName(itsNames));
				if (onlyItsOrder) {
					// Alone in its order — "Does aspirin interact with his blood thinners?" of a patient whose one blood
					// thinner is his aspirin — it is said to be his only one, its own repeated orders stated (ADR Decision
					// 654).
					itsOrderSingle = companions.isEmpty();
					itsOrderAlone = companions.isEmpty()
							? asked.label + " is this patient's only " + DrugClassTerms.spokenName(groups.get(0), false)
									+ DrugClassTerms.readAs(groups.get(0), carried)
							: asked.label + " (taken in " + taken + ") is this patient's only "
									+ DrugClassTerms.spokenName(groups.get(0), false) + " order";
				}
				askedAs = asked.label + (ofTheAsked.equals(asked.substances) ? "" : " (taken in " + taken + ")");
				othersOfTheGroups = askedBesideOnly != null ? null : DrugSafetyValidator.joinPartners(collapsedByName(others));
			}
			substances = itsOrderAlone != null ? new ArrayList<Set<Object>>(Collections.singletonList(ofTheAsked))
					: new ArrayList<Set<Object>>(Arrays.asList(ofTheAsked, ofTheGroups));
		}
		boolean several = asked == null && groups.size() > 2;
		// Her groups asked of one another and of anything else — "Any interactions between his ARVs and TB drugs, or with
		// anything else?" — are asked what the check relates them to, as one group asked of anything is (ADR Decision 658).
		boolean ofAnythingElse = asked == null && !several && DrugClassTerms.asksOfAnythingElse(question);
		Set<Object> ofThemAll = new LinkedHashSet<Object>();
		for (Set<Object> ofOne : substances) {
			ofThemAll.addAll(ofOne);
		}
		List<Set<Object>> scope = several || ofAnythingElse ? Collections.singletonList(ofThemAll) : substances;
		boolean between = !several && !ofAnythingElse && itsOrderAlone == null && (groups.size() == 2 || asked != null);
		boolean among = several || itsOrderAlone != null
				|| !between && !ofAnythingElse && DrugClassTerms.asksAmongThemselves(question);
		List<Integer> relating = new ArrayList<Integer>();
		// Each finding over only the orders the groups asked about: a chip stating one mechanism over several of her orders
		// (Decision 99) is stated over those of them it relates to the groups (ADR Decision 633) — "Efavirenz interacts with
		// active order Rifampicin … and Sulfamethoxazole" named his co-trimoxazole in an answer about his TB drugs.
		List<SafetyWarning> shown = new ArrayList<SafetyWarning>(findings);
		// and, of a drug that is one of the group, the duplicates of its own orders (ADR Decision 648), as of one she takes
		// beside a group it is not one of (ADR Decision 698)
		Set<Object> itsOwnDuplicates = othersOfTheGroups != null || besideGroupsItIsNotOf ? scope.get(0) : null;
		Predicate<SafetyWarning> relates = finding -> relatesToTheGroups(finding, orderEntries, scope, between, among)
				|| itsOwnDuplicates != null && (SafetyWarningReadings.statesOrdersSharingASubstance(finding) || finding.isAboutItsOwnOrders())
						&& !Collections.disjoint(subjectSubstances(finding, orderEntries), itsOwnDuplicates);
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				continue;
			}
			SafetyWarning scoped = finding.restrictedTo(relates);
			if (scoped != null) {
				relating.add(i);
				shown.set(i, scoped);
				stated.add(scoped.getDetail());
				if (scoped != finding && asStated != null) {
					asStated.put(finding.getDetail(), scoped);
				}
			}
		}
		findings = shown;
		if (asked != null) {
			List<String> eachGroup = new ArrayList<String>();
			for (int g = 0; g < groups.size(); g++) {
				eachGroup.add(DrugClassTerms.spokenName(groups.get(g), true) + DrugClassTerms.readAs(groups.get(g), carried) + " ("
						+ members.get(g) + ")");
			}
			// Only the groups it is not one of, where it is one of some (ADR Decision 648).
			if (askedBesideOnly != null) {
				eachGroup = new ArrayList<String>();
				for (int g = 0; g < groups.size(); g++) {
					if (askedBesideOnly.contains(groups.get(g))) {
						eachGroup.add(DrugClassTerms.spokenName(groups.get(g), true) + DrugClassTerms.readAs(groups.get(g), carried)
								+ " (" + members.get(g) + ")");
					}
				}
			}
			String group = "this patient's " + DrugSafetyValidator.joinPartners(eachGroup);
			// A drug of the group against its other members, named as those (ADR Decision 648).
			if (othersOfTheGroups != null) {
				List<String> spoken = new ArrayList<String>();
				for (String g : groups) {
					spoken.add(DrugClassTerms.spokenName(g, true) + DrugClassTerms.readAs(g, carried));
				}
				group = "this patient's other " + DrugSafetyValidator.joinPartners(spoken) + " (" + othersOfTheGroups + ")";
			}
			String lead = absentLead == null ? "" : absentLead + "\n";
			if (itsOrderAlone != null) {
				if (relating.isEmpty()) {
					return lead + itsOrderAlone + (itsOrderSingle ? "." : ", and the interaction check relates none of its "
							+ "substances to each other.\n" + BELOW_FLOOR_SCOPE);
				}
				List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
				lines.add(0, itsOrderAlone + ": what the interaction check relates among its substances:");
				lines.add(BELOW_FLOOR_SCOPE);
				return lead + String.join("\n", lines);
			}
			if (relating.isEmpty()) {
				return lead + "The interaction check relates " + askedAs + " to none of " + group + ".\n" + BELOW_FLOOR_SCOPE;
			}
			List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
			lines.add(0, askedAs + " and " + group + ": what the interaction check relates between them:");
			lines.add(BELOW_FLOOR_SCOPE);
			return lead + String.join("\n", lines);
		}
		if (several) {
			List<String> named = new ArrayList<String>();
			for (int g = 0; g < groups.size(); g++) {
				named.add(DrugClassTerms.spokenName(groups.get(g), true) + DrugClassTerms.readAs(groups.get(g), carried) + " ("
						+ members.get(g) + ")");
			}
			String all = "this patient's " + DrugSafetyValidator.joinPartners(named);
			if (relating.isEmpty()) {
				return (absentLead == null ? "" : absentLead + "\n") + "The interaction check relates none of " + all
						+ " to each other.\n" + BELOW_FLOOR_SCOPE;
			}
			List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
			lines.add(0, Character.toUpperCase(all.charAt(0)) + all.substring(1) + ": what the interaction check relates among "
					+ "them:");
			lines.add(BELOW_FLOOR_SCOPE);
			return (absentLead == null ? "" : absentLead + "\n") + String.join("\n", lines);
		}
		List<String> eachOfThem = new ArrayList<String>();
		for (int g = 0; g < groups.size(); g++) {
			eachOfThem.add(DrugClassTerms.spokenName(groups.get(g), true) + DrugClassTerms.readAs(groups.get(g), carried) + " ("
					+ members.get(g) + ")");
		}
		String one = "this patient's " + (between ? eachOfThem.get(0) : DrugSafetyValidator.joinPartners(eachOfThem));
		String absentFirst = absentLead == null ? "" : absentLead + "\n";
		String other = between ? "this patient's " + DrugClassTerms.spokenName(groups.get(1), true)
				+ DrugClassTerms.readAs(groups.get(1), carried) + " (" + members.get(1) + ")" : null;
		if (relating.isEmpty()) {
			return absentFirst + "The interaction check relates none of " + one + (between ? " to " + other
					: among ? " to each other" : " to this patient's other active medications") + ".\n" + BELOW_FLOOR_SCOPE;
		}
		List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
		String lead = Character.toUpperCase(one.charAt(0)) + one.substring(1) + (between ? " and " + other.substring(
			"this patient's ".length()) + ": what the interaction check relates between them:"
				: among ? ": what the interaction check relates among them:" : ": what the interaction check relates them to:");
		lines.add(0, lead);
		lines.add(BELOW_FLOOR_SCOPE);
		return absentFirst + String.join("\n", lines);
	}

	/** Whether {@code orders} are one order, or several of one drug: one display among them (ADR Decision 623). */
	private static boolean oneDrugIn(Collection<PatientClinicalContext.ActiveDrugOrder> orders) {
		return !orders.isEmpty() && byDisplay(orders).size() == 1;
	}

	/** {@code orders} grouped by display, in their order: one drug per group, however many times it was ordered (ADR
	 *  Decisions 623, 625). */
	private static Map<String, List<PatientClinicalContext.ActiveDrugOrder>> byDisplay(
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
	 * Her active orders the data files under the ATC group {@code group} — by the order's own codes, or by a reference row
	 * her orders resolve it to — each as the statement names it: its display, an order known only by its codes as recorded
	 * only by them, and one that has not started with the date it is scheduled to; or {@code null} where none is and that
	 * cannot be said: her orders were not read, or one of them the drug data does not identify (ADR Decision 275).
	 */
	private List<String> ordersFiledUnder(String group, List<DrugReference> orderEntries, PatientClinicalContext context) {
		return ordersFiledUnder(codes -> DrugClassMembersStatement.filedUnder(codes, group), orderEntries, context);
	}

	/** As above, for the class {@code inClass} answers of a set of normalized codes — an ATC group's prefix, or a drug group
	 *  this module carries (ADR Decision 298). */
	private List<String> ordersFiledUnder(Predicate<Set<String>> inClass, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		List<String> each = eachOrderFiledUnder(inClass, orderEntries, context);
		return each == null ? null : collapsedByName(each);
	}

	/** Each name of {@code each} once, with how many orders it names where that is more than one — <em>"Dexamethasone (2
	 *  orders)"</em> (ADR Decision 379). */
	private static List<String> collapsedByName(List<String> each) {
		Map<String, Integer> counted = new LinkedHashMap<String, Integer>();
		for (String name : each) {
			counted.merge(name, 1, Integer::sum);
		}
		List<String> named = new ArrayList<String>();
		for (Map.Entry<String, Integer> name : counted.entrySet()) {
			named.add(name.getKey() + (name.getValue() > 1 ? " (" + name.getValue() + " orders)" : ""));
		}
		return named;
	}

	/** As {@link #ordersFiledUnder(Predicate, List, PatientClinicalContext)}, one name per ORDER, so two orders of one drug
	 *  are counted as two (ADR Decision 379). */
	private List<String> eachOrderFiledUnder(Predicate<Set<String>> inClass, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		List<PatientClinicalContext.ActiveDrugOrder> orders = activeOrdersFiledUnder(inClass, orderEntries, context);
		if (orders == null || orders.isEmpty() && !DrugSafetyValidator.unresolvedActiveOrders(drugReferenceService, context,
			orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries).isEmpty()) {
			return null;
		}
		List<String> filed = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : orders) {
			String display = order.getDisplay() == null ? "" : order.getDisplay().trim();
			String name = DrugSafetyValidator.displayNamesADrug(order) ? display
					: ("an order recorded only by its codes " + display).trim();
			if (!order.hasStarted()) {
				name += " (" + OrderStart.scheduledToStart(order.getScheduledStart()) + ")";
			}
			filed.add(name);
		}
		return filed;
	}

	/** Her active orders in the class {@code inClass} answers, by their own codes or their substance's, or {@code null}
	 *  where her orders were not all read. An order the data does not identify is in none. */
	private List<PatientClinicalContext.ActiveDrugOrder> activeOrdersFiledUnder(Predicate<Set<String>> inClass,
			List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (context == null || !context.chartReadForSafety()) {
			return null;
		}
		List<DrugReference> entries = orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries;
		List<PatientClinicalContext.ActiveDrugOrder> filed = new ArrayList<PatientClinicalContext.ActiveDrugOrder>();
		for (PatientClinicalContext.ActiveDrugOrder order : context.getActiveDrugOrders()) {
			Set<String> ownCodes = new LinkedHashSet<String>();
			for (String code : order.getAtcCodes()) {
				String normalized = DrugReference.normalizeAtcToken(code);
				if (normalized != null) {
					ownCodes.add(normalized);
				}
			}
			boolean inIt = inClass.test(ownCodes);
			for (DrugReference entry : entries) {
				if (inIt) {
					break;
				}
				boolean coded = inClass.test(entry.normalizedAtcCodes());
				inIt = coded && DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, entries, context)
						.contains(order);
			}
			if (inIt) {
				filed.add(order);
			}
		}
		return filed;
	}

	/**
	 * Each single drug {@code question} names by words the label printed for it is not built from
	 * ({@link DrugReference#labelNameOccursIn}): an international name, a brand, an abbreviation, a question-only term —
	 * the row the findings name it by ({@link DrugSafetyValidator#interactionSubject}) and those words (ADR Decision 277).
	 * A combination's name is the AskedDrug's own label already, so it is not one.
	 */
	private static List<PatientChartSerializer.NamedAsAsked> namedAsAsked(String question, List<DrugReference> questionDrugs,
			PatientClinicalContext context) {
		if (questionDrugs == null || questionDrugs.isEmpty()) {
			return Collections.emptyList();
		}
		List<PatientChartSerializer.NamedAsAsked> named = new ArrayList<PatientChartSerializer.NamedAsAsked>();
		Set<String> seen = new HashSet<String>();
		for (AskedDrug drug : askedDrugs(question, questionDrugs, context, true)) {
			// The data's own name punctuated otherwise — "St John's wort" for "St. John's Wort" — is no other name.
			if (drug.substances.size() != 1 || drug.written == null || drug.row.labelNameOccursIn(drug.written)
					|| lettersAndDigitsOf(drug.written).equals(lettersAndDigitsOf(drug.row.getName()))
					|| !seen.add(DrugReference.foldedLower(drug.written))) {
				continue;
			}
			named.add(new PatientChartSerializer.NamedAsAsked(drug.written, drug.row.displayLabel(), drug.row.getName()));
		}
		return named;
	}

	/**
	 * The label of the one drug {@code question} asks about where it is a combination named by one name — "co-trimoxazole",
	 * "Bactrim" — so the lead names what was asked about while each line names the ingredient its finding is about (ADR
	 * Decision 282); else {@code null}.
	 */
	private static String combinationAskedAbout(String question, List<DrugReference> questionDrugs,
			PatientClinicalContext context) {
		if (questionDrugs == null || questionDrugs.isEmpty()) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		return asked.size() == 1 && asked.get(0).substances.size() > 1 && asked.get(0).written != null ? asked.get(0).label
				: null;
	}

	/** {@code name} folded, with every character but its letters and digits taken out. */
	private static String lettersAndDigitsOf(String name) {
		String folded = name == null ? "" : DrugReference.foldedLower(name);
		StringBuilder out = new StringBuilder(folded.length());
		for (int i = 0; i < folded.length(); i++) {
			if (Character.isLetterOrDigit(folded.charAt(i))) {
				out.append(folded.charAt(i));
			}
		}
		return out.toString();
	}

	/** The words of {@code question} with each of {@code stems} marked a drug's name, where it stands. */
	private static List<String> wordsMarking(String question, Collection<String> stems) {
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

	/**
	 * The module's answer to a question naming ONE of her orders by its own name (ADR Decision 273), or {@code null} where
	 * the model answers: <em>"Zolvimix is one of this patient's active medications (Zolvimix [7]), so adding it would
	 * duplicate that order."</em> for a proposal, or <em>"Yes — Zolvimix interacts with this patient's other active
	 * medications."</em>, then each finding of the screen relating a substance of that order to another of her orders —
	 * and a substance it shares with one — then {@link #BELOW_FLOOR_SCOPE}. Fail-closed: such a finding.
	 */
	private String composeOneOfHerOrdersByName(String question, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		OneOfHerOrdersAsked asked = asksAboutOneOfHerOrdersByName(question, context, drugReferenceService);
		if (asked == null || orderEntries == null) {
			return null;
		}
		// Each of her orders the question named, one drug however many times it was ordered (ADR Decision 623).
		List<PatientClinicalContext.ActiveDrugOrder> theOrders = new ArrayList<PatientClinicalContext.ActiveDrugOrder>(
				herOrdersNamedIn(question, context, drugReferenceService).keySet());
		PatientClinicalContext.ActiveDrugOrder order = theOrders.get(0);
		Set<Object> ofIt = new LinkedHashSet<Object>();
		for (DrugReference entry : orderEntries) {
			if (!Collections.disjoint(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries, context),
				theOrders)) {
				ofIt.add(entry.substanceGroupKey());
			}
		}
		List<Integer> relating = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				continue;
			}
			// The screen states no subject rows: its subject is the order entry its label is (ADR Decision 265).
			Set<Object> subject = subjectSubstances(finding, orderEntries);
			Set<Object> partners = new LinkedHashSet<Object>();
			for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
				for (DrugReference row : rows) {
					partners.add(row.substanceGroupKey());
				}
			}
			boolean relates = SafetyWarningReadings.statesOrdersSharingASubstance(finding) ? !Collections.disjoint(subject, ofIt)
					: !Collections.disjoint(subject, ofIt) || !Collections.disjoint(partners, ofIt);
			if (relates) {
				relating.add(i);
			}
		}
		String display = order.getDisplay().trim();
		Integer number = herOrderRecords.get(display);
		String name = herOrdersNamedIn(question, context, drugReferenceService).get(order);
		String label = Character.toUpperCase(name.charAt(0)) + name.substring(1);
		// Her orders of it, cited once, and how many where more than one (ADR Decisions 206, 623).
		String start = whenTheyStarted(theOrders);
		String citedWithStart = display + (number == null ? "" : " [" + number + "]")
				+ (theOrders.size() > 1 ? ", " + theOrders.size() + " orders" : "") + (start == null ? "" : ", " + start);
		String duplicated = theOrders.size() > 1 ? "those orders" : "that order";
		if (asked == OneOfHerOrdersAsked.STOPPED) {
			// Whether to stop it: what relates it to her other medications, which stopping it would end, under the lead for
			// a stop where it asks whether stopping is safe; with no other order, that there is none (ADR Decision 335).
			boolean others = false;
			for (PatientClinicalContext.ActiveDrugOrder each : context.getActiveDrugOrders()) {
				others |= !theOrders.contains(each);
			}
			String own = label + OWN_MEDICATION_LEAD + " (" + citedWithStart + ")";
			String body;
			if (!others) {
				body = own + ", and this patient has no other active medication to check it against.";
			} else if (relating.isEmpty()) {
				return null;
			} else {
				List<String> stopLines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
				stopLines.add(0, own + ". What the interaction check relates it to:");
				stopLines.add(BELOW_FLOOR_SCOPE);
				body = String.join("\n", stopLines);
			}
			return QueryScopeRouter.asksWhetherItIsSafeToStopHerDrug(wordsMarking(question,
					herOrdersNamedIn(question, context, drugReferenceService).values())) ? WEIGHS_NO_STOPPING_LEAD + "\n" + body
							: body;
		}
		if (relating.isEmpty()) {
			// No finding relates it to another of her orders: where she has no other, her medication, that there is nothing
			// to check it against, and any contraindication about it — never the model's "No" of a drug she takes (ADR
			// Decision 336).
			boolean others = false;
			for (PatientClinicalContext.ActiveDrugOrder each : context.getActiveDrugOrders()) {
				others |= !theOrders.contains(each);
			}
			if (others) {
				return null;
			}
			List<String> alone = new ArrayList<String>();
			alone.add(label + OWN_MEDICATION_LEAD + " (" + citedWithStart + ")"
					+ (asked == OneOfHerOrdersAsked.PROPOSED ? ", so adding it would duplicate " + duplicated + ", and" : ", and")
					+ " this patient has no other active medication to check it against.");
			for (int i = 0; i < findings.size(); i++) {
				SafetyWarning finding = findings.get(i);
				if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())
						&& !Collections.disjoint(subjectSubstances(finding, orderEntries), ofIt)) {
					alone.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true));
				}
			}
			return String.join("\n", alone);
		}
		List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
		// Whether it is safe, or what interacts with it: her medication and what the check relates it to — never "Yes —",
		// which beside "Is his Klarizom safe?" reads as a clearance (ADR Decision 378).
		lines.add(0, asked == OneOfHerOrdersAsked.PROPOSED
				? label + OWN_MEDICATION_LEAD + " (" + citedWithStart + "), so adding it would duplicate " + duplicated
						+ ". What the interaction check relates it to:"
				: asked == OneOfHerOrdersAsked.ABOUT_IT
						? label + OWN_MEDICATION_LEAD + " (" + citedWithStart + "). What the interaction check relates it to:"
						: "Yes — " + label + " interacts with this patient's other active medications.");
		lines.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/**
	 * The module's answer to a question naming two of her orders by their own names (ADR Decision 265), or {@code null}
	 * where the model answers: <em>"Zolvimix and Klarizom are both among this patient's active medications. What the
	 * interaction check relates between them:"</em>, each finding of the screen relating a substance of the one to a
	 * substance of the other — and that a substance is in both — then {@link #BELOW_FLOOR_SCOPE}. Never a verdict.
	 * Fail-closed: the two named orders, and a finding relating them.
	 */
	private String composeTwoOfHerOrdersByName(String question, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		if (!asksAboutTwoOfHerOrdersByName(question, context, drugReferenceService) || orderEntries == null) {
			return null;
		}
		// The two drugs, each its orders however many (ADR Decision 625).
		Map<String, List<PatientClinicalContext.ActiveDrugOrder>> drugs = byDisplay(
			herOrdersNamedIn(question, context, drugReferenceService).keySet());
		List<String> displays = new ArrayList<String>(drugs.keySet());
		List<Set<Object>> substances = new ArrayList<Set<Object>>();
		for (List<PatientClinicalContext.ActiveDrugOrder> itsOrders : drugs.values()) {
			Set<Object> ofIt = new LinkedHashSet<Object>();
			for (DrugReference entry : orderEntries) {
				if (!Collections.disjoint(DrugSafetyValidator.ordersOfSubstance(drugReferenceService, entry, orderEntries,
					context), itsOrders)) {
					ofIt.add(entry.substanceGroupKey());
				}
			}
			substances.add(ofIt);
		}
		List<Integer> relating = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())) {
				continue;
			}
			// The screen states no subject rows (CautionLeadOverWithholdingCheck says which findings do): its subject is the
			// order entry its label is, and its partners are its partner rows.
			Set<Object> subject = subjectSubstances(finding, orderEntries);
			Set<Object> partners = new LinkedHashSet<Object>();
			for (List<DrugReference> rows : SafetyWarningReadings.partnerRows(finding).values()) {
				for (DrugReference row : rows) {
					partners.add(row.substanceGroupKey());
				}
			}
			boolean relates = false;
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				for (Object substance : subject) {
					relates |= substances.get(0).contains(substance) && substances.get(1).contains(substance);
				}
			} else {
				for (Object a : substances.get(0)) {
					for (Object b : substances.get(1)) {
						relates |= !a.equals(b) && (subject.contains(a) && partners.contains(b)
								|| subject.contains(b) && partners.contains(a));
					}
				}
			}
			if (relates) {
				relating.add(i);
			}
		}
		if (relating.isEmpty()) {
			return null;
		}
		List<String> lines = findingLines(findings, numbers, relating, orderRecordNumbers, herOrderRecords, true);
		lines.add(0, displays.get(0) + " and " + displays.get(1) + TWO_OF_HER_OWN_LEAD);
		lines.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lines);
	}

	/**
	 * The module's answer to what the interaction between two drugs IS — its mechanism, its cause (ADR Decision 264) — or
	 * {@code null} where the model answers: which of the two are hers, then <em>"What the interaction check relates between
	 * Nevirapine and Rifampicin (rifampin):"</em> and each interaction finding relating the two, WHOLE — the mechanism is
	 * what was asked, so the brief line a composed "No" states would leave it out — then {@link #BELOW_FLOOR_SCOPE}. Never a
	 * verdict. Fail-closed: two substances, a finding relating them. A drug she takes is the order she takes it in, every
	 * substance of it, as ADR Decision 285 reads two of hers (ADR Decision 288).
	 */
	private String composeAboutThePair(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (questionDrugs.isEmpty()
				|| !QueryScopeRouter.asksAboutThePairsInteraction(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		// Each drug as the question names it — a combination's name one drug (ADR Decision 272).
		List<AskedDrug> pair = askedDrugs(question, questionDrugs, context, false);
		if (pair.size() != 2) {
			return null;
		}
		List<Set<Object>> sides = Arrays.asList(ofHerOrders(pair.get(0), orderEntries, context),
			ofHerOrders(pair.get(1), orderEntries, context));
		if (!Collections.disjoint(sides.get(0), sides.get(1))) {
			sides = Arrays.<Set<Object>> asList(pair.get(0).substances, pair.get(1).substances);
		}
		List<Integer> relating = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			// Or the question-pair arm's finding, whose subject rows are of both drugs, where neither is hers (ADR Decision 331).
			Set<Object> about = subjectSubstances(finding);
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& (isAbout(finding, sides.get(0)) && hasPartnerOf(finding, sides.get(1))
							|| isAbout(finding, sides.get(1)) && hasPartnerOf(finding, sides.get(0))
							|| !Collections.disjoint(about, sides.get(0)) && !Collections.disjoint(about, sides.get(1)))) {
				relating.add(i);
			}
		}
		if (relating.isEmpty()) {
			return null;
		}
		// Rated from both sides, the pair was stated twice and counted "2 Major interactions" (ADR Decision 581).
		List<Integer> stated = statedFromOneSide(findings, relating, sides);
		List<String> lines = withEachFormStatedOnce(findings, numbers, stated,
				findingLines(findings, numbers, stated, orderRecordNumbers, herOrderRecords, false), formsOf(pair));
		// A drug of the two that is not hers is one being weighed for her: its findings against her active medications are
		// what the check found of it, stated as ADR Decision 220's answer states them (ADR Decision 425).
		List<Integer> notHers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (relating.contains(i) || !SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					|| SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				continue;
			}
			Set<Object> about = subjectSubstances(finding);
			for (AskedDrug drug : pair) {
				if (!drug.isHers(herSubstances) && !about.isEmpty() && drug.substances.containsAll(about)
						&& Collections.disjoint(about, herSubstances)) {
					notHers.add(i);
					break;
				}
			}
		}
		// Of a drug not hers against her medications, only what relates it to the other asked about (ADR Decision 616).
		List<Integer> relatingNotHers = relatingTheOther(findings, notHers, pair);
		if (!relatingNotHers.isEmpty()) {
			lines.addAll(withEachFormStatedOnce(findings, numbers, relatingNotHers,
				findingLines(findings, numbers, relatingNotHers, orderRecordNumbers, herOrderRecords, true), formsOf(pair)));
		}
		String first = pair.get(0).label;
		String second = pair.get(1).label;
		List<String> hers = new ArrayList<String>();
		for (AskedDrug drug : pair) {
			if (drug.isHers(herSubstances)) {
				hers.add(drug.label);
			}
		}
		List<String> lead = new ArrayList<String>();
		// Either drug the question names as hers that she is not on, said first as ADR Decision 315 says it of one drug:
		// "Any problems combining her isoniazid with rifampicin?" of a patient on no isoniazid (ADR Decision 678).
		for (AskedDrug drug : pair) {
			if (believedHers(question, drug, herSubstances)) {
				lead.add(drug.label + NOT_HER_MEDICATION);
			}
		}
		if (hers.size() == 1) {
			lead.add(hers.get(0) + OWN_MEDICATION_LEAD + ".");
		} else if (hers.size() == 2) {
			lead.add(hers.get(0) + " and " + hers.get(1) + " are both among this patient's active medications.");
		}
		lead.add("What the interaction check relates between " + first + " and " + second + ":");
		lead.addAll(lines);
		lead.add(BELOW_FLOOR_SCOPE);
		return String.join("\n", lead);
	}

	/**
	 * The module's answer to a question whether her medications duplicate one another (ADR Decision 232): <em>"Yes —
	 * possible duplicate therapy among this patient's active medications:"</em>, each drug group two or more of her
	 * substances share ({@code groupLines}, Decision 197's lines), then each substance carried by several of her orders
	 * (issue #477's findings, as a screen states them), then what the check does not compare. Finding none, what it
	 * compared and that other classes were not ({@link #noDuplicateFound}, ADR Decision 294) — never a "No".
	 */
	private String composeDuplicateTherapy(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, List<String> groupLines,
			PatientClinicalContext context, int screened, int unidentified) {
		List<String> lines = new ArrayList<String>(groupLines);
		for (int i = 0; i < findings.size(); i++) {
			if (SafetyWarningReadings.statesOrdersSharingASubstance(findings.get(i))) {
				lines.add(findingLine(findings.get(i), numbers.get(i), orderRecordNumbers, herOrderRecords, false));
			}
		}
		List<String> groupNames = new ArrayList<String>();
		for (CrossReactivityGroup group : drugReferenceService.getCrossReactivityGroups()) {
			groupNames.add(group.getName());
		}
		if (lines.isEmpty()) {
			return noDuplicateFound(context, screened, unidentified, groupNames);
		}
		return duplicatesFound(findings, groupLines) + "\n" + String.join("\n", lines)
				+ "\nThis check compares the substances in this patient's orders and the drug groups this module carries ("
				+ joinedAsAList(groupNames) + "); other drug classes are not covered.";
	}

	/**
	 * The answer to a duplicate-therapy question naming a drug class (ADR Decision 530), or {@code null} where the answer
	 * naming none answers it: her orders were not all read, or no duplicate was found in the class or outside it.
	 * Duplicates in the class are that answer over them alone. With none in it and some outside it, her orders in the
	 * class — none, one, or each, never under a "Yes" — and then the others, apart, under that sentence. "None" is said of
	 * the orders the data identifies, counting the others, which might be in it, and naming them under it.
	 *
	 * @param carried how a sentence names the class, after "is": <em>" in the drug group this module carries as NSAID"</em>
	 * @param kind what the class is, after "Outside that": <em>"drug group"</em> or <em>"class"</em>
	 */
	private String composeDuplicateTherapyInClass(Predicate<Set<String>> inClass, String carried, String kind,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries, PatientClinicalContext context) {
		List<PatientClinicalContext.ActiveDrugOrder> inIt = activeOrdersFiledUnder(inClass, orderEntries, context);
		if (inIt == null) {
			return null;
		}
		Set<String> displays = new HashSet<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : inIt) {
			if (order.getDisplay() != null) {
				displays.add(order.getDisplay().trim());
			}
		}
		List<SafetyWarning> inFindings = new ArrayList<SafetyWarning>();
		List<Integer> inNumbers = new ArrayList<Integer>();
		boolean anyShared = false;
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				continue;
			}
			anyShared = true;
			for (String order : finding.namedPartners()) {
				if (order != null && displays.contains(order.trim())) {
					inFindings.add(finding);
					inNumbers.add(numbers.get(i));
					break;
				}
			}
		}
		List<DrugReference> classEntries = new ArrayList<DrugReference>();
		for (DrugReference entry : orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries) {
			if (inClass.test(entry.normalizedAtcCodes())) {
				classEntries.add(entry);
			}
		}
		List<String> inLines = duplicateTherapyLines(classEntries, context, herOrderRecords);
		if (!inLines.isEmpty() || !inFindings.isEmpty()) {
			return composeDuplicateTherapy(inFindings, inNumbers, orderRecordNumbers, herOrderRecords, inLines, context, 0,
				0);
		}
		List<String> outLines = duplicateTherapyLines(orderEntries, context, herOrderRecords);
		if (outLines.isEmpty() && !anyShared) {
			return null;
		}
		String named = inIt.isEmpty() ? null
				: DrugSafetyValidator.joinPartners(collapsedByName(eachOrderFiledUnder(inClass, orderEntries, context)));
		List<String> unidentified = new ArrayList<String>();
		for (PatientClinicalContext.ActiveDrugOrder order : inIt.isEmpty() ? DrugSafetyValidator.unresolvedActiveOrders(
			drugReferenceService, context, orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries)
				: Collections.<PatientClinicalContext.ActiveDrugOrder> emptyList()) {
			String display = order.getDisplay() == null ? "" : order.getDisplay().trim();
			unidentified.add(DrugSafetyValidator.displayNamesADrug(order) ? display
					: ("an order recorded only by its codes " + display).trim());
		}
		// An order the data does not identify might be in the class, so "none" is said of the ones it identifies — they are
		// counted, and named under it.
		String classLine = inIt.isEmpty() && !unidentified.isEmpty()
				? "None of this patient's active medication orders that the drug data identifies is" + carried + "; "
						+ (unidentified.size() == 1 ? "1 other is" : unidentified.size() + " others are") + " not identified.\n"
						+ "Not identified by the drug data: " + DrugSafetyValidator.joinPartners(collapsedByName(unidentified))
						+ "."
				: inIt.isEmpty() ? "None of this patient's active medication orders is" + carried + "."
				: inIt.size() == 1 ? "One of this patient's active medication orders is" + carried + ": " + named + "."
				: inIt.size() + " of this patient's active medication orders are" + carried + ": " + named
						+ "; this check found no duplicate therapy among them.";
		String outside = composeDuplicateTherapy(findings, numbers, orderRecordNumbers, herOrderRecords, outLines, context, 0,
			0);
		return classLine + "\nOutside that " + kind + ", " + outside.substring(DUPLICATES_FOUND_OPENING.length());
	}

	/**
	 * The one sentence an answer to whether her medications duplicate one another opens with, where it found some (ADR
	 * Decision 517): <em>"Yes — 3 possible duplicate therapies: Lamivudine; Nevirapine; Stavudine."</em> — each drug group
	 * by its members and its name, as its line states them, then each substance carried by several of her orders.
	 * Semicolons, because a combination's name carries "and" of its own.
	 */
	private static String duplicatesFound(List<SafetyWarning> findings, List<String> groupLines) {
		List<String> names = new ArrayList<String>();
		for (String line : groupLines) {
			Matcher group = DRUG_GROUP_LINE.matcher(line);
			names.add(group.find() ? group.group(1) + " (" + group.group(2) + ")" : null);
		}
		for (SafetyWarning finding : findings) {
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				names.add(finding.getDrug());
			}
		}
		int k = names.size();
		boolean named = !names.contains(null);
		return DUPLICATES_FOUND_OPENING + k + (k == 1 ? " possible duplicate therapy" : " possible duplicate therapies")
				+ (named ? ": " + String.join("; ", names) : "") + ".";
	}

	/** How {@link #duplicatesFound} opens. */
	private static final String DUPLICATES_FOUND_OPENING = "Yes — ";

	/** A drug-group line of {@link #duplicateTherapyLines}: its members, then its group's name. */
	private static final Pattern DRUG_GROUP_LINE = Pattern.compile("^(.+) are in one drug group \\((.+)\\) — possible "
			+ "duplicate therapy\\.");

	/**
	 * The module's answer to whether she is allergic to any of her medications (ADR Decision 295), from the allergy arm's
	 * findings about the orders she takes: <em>"Yes — …"</em> where a recorded allergy names one of them, each such finding
	 * a line, then the drugs only in the group or class of a recorded allergy, apart, since an allergy to another drug of
	 * a class is not an allergy to this one; where none names one, that none does, and the cross-reactivity after it. A
	 * recorded allergy the data does not identify is named after the answer as not checked (ADR Decision 223), so
	 * "None" is said only of the ones it identifies. {@code null} — the model answers — where she has an order the data
	 * does not identify, or a contraindication about her medications of another kind than these two, either of which the
	 * "None" would be false of.
	 */
	private String composeAllergyToHerMedications(List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, PatientClinicalContext context,
			int unidentified) {
		if (!context.contraindicationRecordsRead() || !context.activeDrugOrdersRead()) {
			return null;
		}
		// No drug allergy recorded answers it whatever her orders are, the ones the data does not identify included (ADR
		// Decision 594).
		if (!context.getActiveDrugOrders().isEmpty() && !recordsADrugAllergy(context)) {
			return "No drug allergies are recorded for this patient.";
		}
		if (unidentified > 0) {
			return null;
		}
		List<String> named = new ArrayList<String>();
		List<String> crossReactive = new ArrayList<String>();
		Set<String> namedDrugs = new LinkedHashSet<String>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (!SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType()) || !finding.isAboutACurrentMedication()) {
				continue;
			}
			String line = findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, false, null, true);
			if (SafetyWarningReadings.isARecordedAllergyToItsSubstance(finding)) {
				named.add(line);
				namedDrugs.add(finding.getDrug());
			} else if (SafetyWarningReadings.isACrossReactivityFinding(finding)) {
				crossReactive.add(line);
			} else {
				return null;
			}
		}
		if (context.getActiveDrugOrders().isEmpty()) {
			return "This patient has no active medication orders.";
		}
		boolean anyDrugAllergy = false;
		for (String token : context.getAllergyTokens()) {
			anyDrugAllergy |= !context.getNonDrugAllergyTokens().contains(token);
		}
		if (!anyDrugAllergy) {
			return "No drug allergies are recorded for this patient.";
		}
		List<String> lines = new ArrayList<String>();
		if (!named.isEmpty()) {
			lines.add("Yes — this patient has a recorded allergy to " + (namedDrugs.size() == 1 ? "one" : namedDrugs.size())
					+ " of the medications this patient is taking:");
			lines.addAll(named);
			if (!crossReactive.isEmpty()) {
				lines.add(POSSIBLE_CROSS_REACTIVITY_LEAD);
			}
		} else {
			lines.add(NO_ALLERGY_TO_HER_MEDICATIONS + (crossReactive.isEmpty()
					? ", or to a drug in the same group or class as one of them." : ". " + POSSIBLE_CROSS_REACTIVITY_LEAD));
		}
		lines.addAll(crossReactive);
		return String.join("\n", lines);
	}

	private static final String NO_ALLERGY_TO_HER_MEDICATIONS = "None of this patient's recorded drug allergies that the"
			+ " drug data identifies is to one of the medications this patient is taking";

	private static final String POSSIBLE_CROSS_REACTIVITY_LEAD = "Possible cross-reactivity with a recorded allergy:";

	/**
	 * A duplicate-therapy question's answer where the screen found no duplicate (ADR Decision 294), or {@code null} where
	 * the model answers: with no active medication, or one, that there is nothing to compare; with two or more, at least
	 * one the data identifies, that none shares a substance or one of the drug groups this module carries, and that other
	 * classes were not compared. Never "No": two drugs of one class the groups do not carry — two local anaesthetics —
	 * are not compared, which the answer says. Her orders the data does not identify are named after it, as a screen's are.
	 */
	private static String noDuplicateFound(PatientClinicalContext context, int screened, int unidentified,
			List<String> groupNames) {
		if (context == null || !context.activeDrugOrdersRead()) {
			return null;
		}
		List<PatientClinicalContext.ActiveDrugOrder> orders = context.getActiveDrugOrders();
		if (hasNoActiveDrug(context)) {
			return "This patient has no active medication orders, so there are none to compare.";
		}
		// Repeat orders of one prescription are one medication, with nothing to compare either (ADR Decision 663) — a
		// repeat scheduled to start later included, which continues the one she takes.
		if (orders.size() > 1 && DrugSafetyValidator.prescriptionCount(orders) == 1) {
			return oneMedicationOpening(orders, "compare it with.");
		}
		if (orders.size() == 1) {
			PatientClinicalContext.ActiveDrugOrder order = orders.get(0);
			String display = order.getDisplay();
			String name = order.hasKnownName() && !DrugSafetyText.isBlank(display) ? display.trim()
					: "recorded only by its codes";
			String start = whenTheyStarted(orders);
			return "This patient has one active medication order, " + name + (start == null ? "" : " (" + start + ")")
					+ ", so there is no other active medication to compare it with.";
		}
		if (screened == 0 || orders.size() - unidentified < 1) {
			return null;
		}
		return "None of this patient's active medications carries a substance another of them carries, and no two of them"
				+ " are in one of the drug groups this module carries (" + joinedAsAList(groupNames) + "). Other drug"
				+ " classes are not compared, so this is not a statement that no duplicate therapy exists.";
	}

	/**
	 * For a screen, one line per curated drug group that two or more of her ordered substances share for duplicate
	 * therapy — <em>"Ibuprofen, Diclofenac and Celecoxib are in one drug group (NSAID) — possible duplicate therapy."</em>
	 * (ADR Decision 197). The pairs among them are each a line of the screen already; three NSAIDs read only as pairs.
	 * Membership is the group's duplicate-therapy prefixes ({@link CrossReactivityGroup#containsAnyCodeForDuplicateTherapy}),
	 * each substance once, in her orders' order, by the name the data gives it. A group whose members are all members of
	 * a larger one's is not stated again.
	 */
	private List<String> duplicateTherapyLines(List<DrugReference> orderEntries, PatientClinicalContext context,
			Map<String, Integer> herOrderRecords) {
		return duplicateTherapyLines(orderEntries, context, herOrderRecords, Collections.emptySet());
	}

	/** As above, for the groups whose members include every one of {@code mustInclude} — the two drugs a question asks
	 *  about together (ADR Decision 203). */
	private List<String> duplicateTherapyLines(List<DrugReference> orderEntries, PatientClinicalContext context,
			Map<String, Integer> herOrderRecords, Set<?> mustInclude) {
		List<String> lines = new ArrayList<String>();
		if (orderEntries == null || orderEntries.isEmpty()) {
			return lines;
		}
		List<Map<Object, String>> memberships = new ArrayList<Map<Object, String>>();
		List<CrossReactivityGroup> groups = new ArrayList<CrossReactivityGroup>();
		Map<Object, DrugReference> rowOf = new HashMap<Object, DrugReference>();
		for (CrossReactivityGroup group : drugReferenceService.getCrossReactivityGroups()) {
			Map<Object, String> members = new LinkedHashMap<Object, String>();
			for (DrugReference entry : orderEntries) {
				if (group.containsAnyCodeForDuplicateTherapy(entry.normalizedAtcCodes())) {
					members.putIfAbsent(entry.substanceGroupKey(), entry.displayLabel());
					rowOf.putIfAbsent(entry.substanceGroupKey(), entry);
				}
			}
			if (members.size() >= 2 && members.keySet().containsAll(mustInclude)) {
				memberships.add(members);
				groups.add(group);
			}
		}
		for (int g = 0; g < groups.size(); g++) {
			boolean inALarger = false;
			for (int h = 0; h < groups.size(); h++) {
				if (h != g && memberships.get(h).keySet().containsAll(memberships.get(g).keySet())
						&& (memberships.get(h).size() > memberships.get(g).size() || h < g)) {
					inALarger = true;
				}
			}
			if (!inALarger) {
				// Each of her orders carrying a member, cited by its record, ascending (ADR Decision 198).
				Set<Integer> records = new TreeSet<Integer>();
				for (Object substance : memberships.get(g).keySet()) {
					for (PatientClinicalContext.ActiveDrugOrder order : DrugSafetyValidator.ordersOfSubstance(
							drugReferenceService, rowOf.get(substance), orderEntries, context)) {
						Integer number = order.getDisplay() == null ? null : herOrderRecords.get(order.getDisplay().trim());
						if (number != null) {
							records.add(number);
						}
					}
				}
				StringBuilder markers = new StringBuilder();
				for (Integer number : records) {
					markers.append(" [").append(number).append("]");
				}
				lines.add(DrugSafetyValidator.joinPartners(new ArrayList<String>(memberships.get(g).values()))
						+ " are in one drug group (" + groups.get(g).getName() + ") — possible duplicate therapy." + markers);
			}
		}
		return lines;
	}

	/** What follows the drug's name in the lead of {@link #composeAboutHerOwnMedication} — read by
	 *  {@link ModuleAnswerStatement} too, which marks the finding it states (ADR Decision 194). */
	static final String OWN_MEDICATION_LEAD = " is one of this patient's active medications";

	/** What opens her own conflicts after a screen that asked only about interactions and related no pair (ADR Decision
	 *  303). */
	static final String BEYOND_INTERACTIONS_LEAD = "Found as well, beyond interactions:";

	/** What opens the findings a drug question's answer states after it, which the validator drew apart as about her other
	 *  medications (ADR Decision 296). */
	static final String ABOUT_HER_OTHER_MEDICATIONS_LEAD = "Found as well, about this patient's other medications:";

	/** What leads a contraindication about a drug a two-drug question names, set apart from the pair (ADR Decision 371). */
	static final String ABOUT_THE_DRUGS_ASKED_ABOUT_LEAD = "Found as well, about the drugs the question names:";

	/** How the answer to a question asking the module to choose a drug for her opens (ADR Decision 293): no finding
	 *  chooses a drug or clears one, and the screen that follows is of the medications she already takes. */
	/** What opens the answer to how to manage an interaction (ADR Decision 418): no finding advises it. */
	public static final String MANAGES_NO_INTERACTION_LEAD = "This check does not advise how to manage an interaction: it states"
			+ " what the data relates.";

	/** What opens the answer to an alternative to a drug, asked for (ADR Decision 418): no finding chooses one. */
	public static final String CHOOSES_NO_ALTERNATIVE_LEAD = "This check does not choose an alternative to a drug: it states"
			+ " what it found about the drug asked about.";

	static final String CHOOSES_NO_DRUG_LEAD = "This check does not choose a medication to give this patient, and states"
			+ " none as safe: it screens only the medications this patient is already taking.";

	/** How the answer to which of two drugs is safer, or which to choose, opens (ADR Decision 393): no finding compares two
	 *  drugs, and the module chooses none. */
	public static final String COMPARES_NO_DRUGS_LEAD = "This check does not compare drugs or choose between them: it states"
			+ " what it found about each.";

	/** How the answer to which of her medications are high risk opens (ADR Decision 300): no finding rates a medication's
	 *  risk. */
	static final String RATES_NO_RISK_LEAD = "This check does not rate a medication's risk: it states what it found among"
			+ " the medications this patient is already taking.";

	/** How the answer about one drug beside a named group of her medications opens, the group's words between these two
	 *  and the drug and " against all of them." after them (ADR Decision 313): the words name no drug. */
	static final String GROUP_NOT_IDENTIFIED_OPENING = "This check cannot tell which of this patient's active medications are"
			+ " the \"";

	/** How the answer about a group of her medications opens where an order of hers the data identifies is filed under no
	 *  drug class, so whether it is in the group cannot be told (ADR Decision 631). */
	static final String GROUP_MEMBERSHIP_NOT_IDENTIFIED_OPENING = "This check cannot tell whether ";

	static final String GROUP_NOT_IDENTIFIED_CLOSING = "\" the question names, so it checked ";

	/** How the answer about one drug beside groups of her medications the module resolves opens where it is kept over all of
	 *  them — something else asked of beside the groups, or the drug one of them (ADR Decision 646): "This check checked
	 *  Fluconazole against all of this patient's active medications." */
	static final String ALL_HER_MEDICATIONS_OPENING = "This check checked ";

	static final String ALL_HER_MEDICATIONS_CLOSING = " against all of this patient's active medications.";

	/** How the answer about one drug and her allergies opens, the drug and " and this patient's recorded allergies:" after
	 *  it (ADR Decision 327). */
	static final String ABOUT_HER_ALLERGIES_OPENING = "What this module's drug-safety check found about ";

	/**
	 * The module's answer to a question about ONE drug and her allergies (ADR Decision 327), or {@code null} where the model
	 * answers: each finding relating the drug to her recorded allergies — an allergy to it, or a cross-reactive one — under
	 * {@link #ABOUT_HER_ALLERGIES_OPENING}; else that none of her identified drug allergies relates to it, or that none is
	 * recorded. Never a clearance. Fail-closed: her allergy records read, one drug asked about.
	 */
	private static String composeAgainstHerAllergies(String question, List<DrugReference> questionDrugs,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, PatientClinicalContext context) {
		if (questionDrugs.isEmpty() || context == null || !context.contraindicationRecordsRead()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				|| !QueryScopeRouter.asksAboutADrugAndHerAllergies(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		if (asked.size() != 1) {
			return null;
		}
		AskedDrug drug = asked.get(0);
		List<String> lines = new ArrayList<String>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType()) && isAbout(finding, drug.substances)
					&& (SafetyWarningReadings.isARecordedAllergyToItsSubstance(finding) || SafetyWarningReadings.isACrossReactivityFinding(finding))) {
				lines.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true));
			}
		}
		if (!lines.isEmpty()) {
			return ABOUT_HER_ALLERGIES_OPENING + drug.label + " and this patient's recorded allergies:\n"
					+ String.join("\n", lines);
		}
		boolean anyDrugAllergy = false;
		for (String token : context.getAllergyTokens()) {
			anyDrugAllergy |= !context.getNonDrugAllergyTokens().contains(token);
		}
		return anyDrugAllergy ? "None of this patient's recorded drug allergies that the drug data identifies relates to "
				+ drug.label + "." : "No drug allergies are recorded for this patient.";
	}

	/**
	 * The module's answer to a proposal of a combination product, named as one, that carries a substance her orders already
	 * carry (ADR Decision 330), or {@code null} where the model answers: under {@link #FOUND_LEAD_OPENING} and the product's
	 * name, each finding about its substances — that one is already in her order, and what relates them to her other
	 * medications — and no verdict: what the product adds beside her own order is the clinician's to weigh. Fail-closed: a
	 * proposal grammar admits the question, her chart read, and every finding about the product an interaction or a
	 * contraindication.
	 */
	private static String composeProductCarryingHerDrug(String question, List<DrugReference> questionDrugs,
			Set<Object> herSubstances, List<SafetyWarning> findings, List<Integer> numbers,
			Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords, PatientClinicalContext context) {
		String product = combinationAskedAbout(question, questionDrugs, context);
		if (product == null || context == null || !context.chartReadForSafety()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				|| !QueryScopeRouter.asksWhetherToGiveADrug(wordsBesideItsNames(question, questionDrugs))
						&& !proposesAProductPartlyHers(question, questionDrugs, herSubstances, context)) {
			return null;
		}
		Set<Object> substances = askedDrugs(question, questionDrugs, context, false).get(0).substances;
		if (Collections.disjoint(substances, herSubstances)) {
			return null;
		}
		List<String> already = new ArrayList<String>();
		List<String> others = new ArrayList<String>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding) || !isAbout(finding, substances)) {
				continue;
			}
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					&& !SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())) {
				return null;
			}
			String line = SafetyWarningReadings.alreadyOrdered(finding) != null ? finding.getDetail() + ". [" + numbers.get(i) + "]"
					: findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true);
			(SafetyWarningReadings.alreadyOrdered(finding) != null ? already : others).add(line);
		}
		if (already.isEmpty()) {
			return null;
		}
		List<String> lines = new ArrayList<String>();
		lines.add(FOUND_LEAD_OPENING + product + ":");
		lines.addAll(already);
		lines.addAll(others);
		return String.join("\n", lines);
	}

	/**
	 * The module's answer to whether to keep taking both of two drugs, one or neither of them hers (ADR Decision 380), or
	 * {@code null}: each in the order the question names them, hers as one of her active medications with its orders, the
	 * other as {@link #NO_ORDER_TO_CONTINUE} says; then, under <em>"What the interaction check relates between them:"</em>,
	 * each finding relating the two, and the scope. Never a verdict: the model told patients on neither "No — she should not
	 * take both aspirin and Advil". Both hers is {@link #composeTwoOfHerOwn}'s. Fail-closed: her orders read, two drugs, and
	 * every one of hers started.
	 */
	private String composeContinuingTwo(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (questionDrugs.isEmpty() || context == null || !context.activeDrugOrdersRead()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				|| !QueryScopeRouter.asksWhetherToContinueBothDrugs(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, true);
		if (asked.size() != 2 || asked.get(0).isHers(herSubstances) && asked.get(1).isHers(herSubstances)) {
			return null;
		}
		List<String> lines = new ArrayList<String>();
		for (AskedDrug drug : asked) {
			if (drug.isHers(herSubstances)) {
				String orders = herStartedOrdersOf(drug, orderEntries, context, herOrderRecords);
				if (orders.isEmpty()) {
					return null;
				}
				lines.add(drug.label + OWN_MEDICATION_LEAD + orders + ".");
			} else if (Collections.disjoint(drug.substances, herSubstances)) {
				lines.add(drug.label + NO_ORDER_TO_CONTINUE);
			} else {
				// A combination she takes only some of is Decision 377's, which names what of it she takes.
				return null;
			}
		}
		List<Integer> between = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			// The question-pair arm's subject rows are of both drugs; the drug-in-play arm's of one, its partner the other.
			Set<Object> about = subjectSubstances(finding);
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& (!Collections.disjoint(about, asked.get(0).substances)
							&& !Collections.disjoint(about, asked.get(1).substances)
							|| isAbout(finding, asked.get(0).substances) && namesAPartnerOf(finding, asked.get(1).substances)
							|| isAbout(finding, asked.get(1).substances) && namesAPartnerOf(finding, asked.get(0).substances))) {
				between.add(i);
			}
		}
		if (!between.isEmpty()) {
			lines.add("What the interaction check relates between them:");
			lines.addAll(findingLines(findings, numbers, between, orderRecordNumbers, herOrderRecords, true));
			lines.add(BELOW_FLOOR_SCOPE);
		}
		return String.join("\n", lines);
	}

	/**
	 * The module's answer to a combination the question names as hers — whether it is safe, what interacts with it, whether
	 * to stop it — that she takes only some of the substances of (ADR Decision 377), or {@code null} where the model answers:
	 * that it is not one of her active medications, then {@link #substancesSheTakesOf}'s line; then, asked whether to stop
	 * it, nothing more, and otherwise each finding about its substances under {@link #FOUND_LEAD_OPENING} — no verdict, since
	 * it would duplicate what she takes — or that the check raised none, then the scope. The model answered Rose Rifadupla
	 * "The records do not address the safety of isoniazid / rifapentine". Fail-closed: her chart read and every order of hers
	 * identified, and a finding about neither the combination's substances nor her orders sharing one leaves it to the
	 * model.
	 */
	private String composeProductHeldInPart(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances,
			List<SafetyWarning> findings, List<Integer> numbers, Map<String, Integer> orderRecordNumbers,
			Map<String, Integer> herOrderRecords, List<DrugReference> orderEntries, PatientClinicalContext context) {
		if (questionDrugs.isEmpty() || context == null || !context.chartReadForSafety()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)) {
			return null;
		}
		List<String> words = wordsBesideItsNames(question, questionDrugs);
		boolean stop = QueryScopeRouter.asksWhetherToStopHerDrug(words);
		if (!stop && !QueryScopeRouter.asksAboutHerNamedDrug(words) && !QueryScopeRouter.asksAboutADrugNamedAsHers(words)
				&& !QueryScopeRouter.asksWhetherADrugInteractsWithHerMedications(words)) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		if (asked.size() != 1) {
			return null;
		}
		AskedDrug drug = asked.get(0);
		String carried = substancesSheTakesOf(drug, herSubstances, orderEntries, herOrderRecords, context);
		if (carried == null) {
			return null;
		}
		if (stop) {
			return drug.label + " is not one of this patient's active medications, so there is no order of it to stop.\n"
					+ carried;
		}
		// An order of hers the drug data does not identify no longer gives this up: Decision 161's line names it after the
		// answer (ADR Decision 598), as it does where the question asks whether to stop the combination.
		List<String> found = new ArrayList<String>();
		List<SafetyWarning> sharing = new ArrayList<SafetyWarning>();
		List<Integer> sharingNumbers = new ArrayList<Integer>();
		for (int i = 0; i < findings.size(); i++) {
			SafetyWarning finding = findings.get(i);
			if (SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				sharing.add(finding);
				sharingNumbers.add(numbers.get(i));
			} else if (isAbout(finding, drug.substances) || hasPartnerOf(finding, drug.substances)) {
				found.add(findingLine(finding, numbers.get(i), orderRecordNumbers, herOrderRecords, true));
			} else {
				return null;
			}
		}
		List<String> lines = new ArrayList<String>();
		lines.add(drug.label + NOT_HER_MEDICATION);
		lines.add(carried);
		if (found.isEmpty()) {
			lines.add("The interaction check raised no finding about " + drug.label
					+ " against this patient's active medications.");
		} else {
			lines.add(FOUND_LEAD_OPENING + drug.label + ":");
			lines.addAll(found);
		}
		lines.add(BELOW_FLOOR_SCOPE);
		return withHerOwnOrdersSharingASubstance(String.join("\n", lines), sharing, sharingNumbers, orderRecordNumbers,
			herOrderRecords);
	}

	/** What follows a drug's name where the question asks whether to continue her drug and she is not on it (ADR Decision
	 *  341). */
	static final String NO_ORDER_TO_CONTINUE = " is not one of this patient's active medications, so there is no order of it"
			+ " to continue.";

	/** What follows a drug's name where the question asks whether to change the dose of her drug and she is not on it
	 *  (ADR Decision 346). */
	static final String NO_DOSE_TO_CHANGE = " is not one of this patient's active medications, so there is no dose of it to"
			+ " change.";

	/** The answer to which interactions stopping a drug she is not on would end (ADR Decision 333), whether to stop it
	 *  (ADR Decision 335), whether to continue it (ADR Decision 341), or whether to change its dose (ADR Decision 346), or
	 *  {@code null}. */
	private static String nothingToStop(String question, List<DrugReference> questionDrugs, Set<Object> herSubstances,
			PatientClinicalContext context) {
		if (questionDrugs.isEmpty() || context == null || !context.activeDrugOrdersRead()
				|| !ChartSearchAiUtils.getBooleanGlobalProperty(ChartSearchAiConstants.GP_DRUG_SAFETY_ANSWER_FROM_FINDINGS,
						ChartSearchAiConstants.DEFAULT_DRUG_SAFETY_ANSWER_FROM_FINDINGS)
				|| !QueryScopeRouter.asksWhichInteractionsStoppingItEnds(wordsBesideItsNames(question, questionDrugs))
						&& !QueryScopeRouter.asksWhetherToStopHerDrug(wordsBesideItsNames(question, questionDrugs))
						&& !QueryScopeRouter.asksWhetherToContinueHerDrug(wordsBesideItsNames(question, questionDrugs))
						&& !QueryScopeRouter.asksWhetherToChangeHerDrugsDose(wordsBesideItsNames(question, questionDrugs))) {
			return null;
		}
		List<AskedDrug> asked = askedDrugs(question, questionDrugs, context, false);
		if (asked.size() != 1 || !Collections.disjoint(asked.get(0).substances, herSubstances)) {
			return null;
		}
		// Whether to continue it, asked of a drug she is not on (ADR Decision 341).
		if (QueryScopeRouter.asksWhetherToContinueHerDrug(wordsBesideItsNames(question, questionDrugs))) {
			return asked.get(0).label + NO_ORDER_TO_CONTINUE;
		}
		// Whether to change its dose, likewise (ADR Decision 346).
		if (QueryScopeRouter.asksWhetherToChangeHerDrugsDose(wordsBesideItsNames(question, questionDrugs))) {
			return asked.get(0).label + NO_DOSE_TO_CHANGE;
		}
		// Whether to stop it, asked of a drug she is not on (ADR Decision 335).
		if (QueryScopeRouter.asksWhetherToStopHerDrug(wordsBesideItsNames(question, questionDrugs))) {
			return asked.get(0).label + " is not one of this patient's active medications, so there is no order of it to stop.";
		}
		return asked.get(0).label + " is not one of this patient's active medications, so there is no order of it to stop, "
				+ "and no interaction among this patient's medications that stopping it would end.";
	}

	/**
	 * The module's answer to a drug class proposed (ADR Decision 347): {@link #drugClassStatement}, then her orders in the
	 * class — the ATC group it IS ({@link DrugClassTerms#atcGroupOf}), in {@code DrugClassMembersStatement}'s words, or the
	 * drug group this module carries by its name, in ADR Decision 298's — and then her recorded drug allergies in it,
	 * each as the chart spells it, or that none is, or that none is recorded. For a class neither an ATC group nor a group
	 * this module carries, the first sentence alone. Never a drug chosen from the class, nor a word on giving one: the
	 * model told a patient on metronidazole "No — Omeprazole / sodium bicarbonate should not be given". {@code null} where
	 * her orders were not all read.
	 */
	/**
	 * The one sentence a client shows of {@link #composeClassProposal}'s answer, or {@code null} where it is the note alone
	 * (ADR Decision 585): her orders in the class, then her drug allergies in it with their names — what this patient's
	 * chart holds in it. The note that the class was not resolved stays under it: joined in, its explanation and its request
	 * to ask about a drug by name read as the answer, and the allergy line, cut at its colon, lost the allergies it names.
	 */
	static String classProposalBottomLine(String answer) {
		String[] lines = answer.split("\n", -1);
		if (lines.length != 3 || !lines[1].endsWith(".") || lines[2].isEmpty()) {
			return null;
		}
		return lines[1].substring(0, lines[1].length() - 1) + "; " + Character.toLowerCase(lines[2].charAt(0))
				+ lines[2].substring(1);
	}

	private String composeClassProposal(String namedClass, CrossReactivityGroup group, List<DrugReference> orderEntries,
			PatientClinicalContext context, boolean allergiesAlone) {
		String atc = DrugClassTerms.atcGroupOf(namedClass);
		String ordersLine;
		String where;
		Predicate<Set<String>> allergenInIt;
		// Her orders the drug data does not identify: where none it identifies is in the class, that is what is said (ADR
		// Decision 595), and Decision 161's line names them after the answer.
		List<PatientClinicalContext.ActiveDrugOrder> unidentified = DrugSafetyValidator.unresolvedActiveOrders(
			drugReferenceService, context, orderEntries == null ? Collections.<DrugReference> emptyList() : orderEntries);
		boolean scoped = false;
		if (atc != null) {
			Predicate<Set<String>> inAtc = codes -> DrugClassMembersStatement.filedUnder(codes, atc);
			List<String> orders = ordersFiledUnder(atc, orderEntries, context);
			where = "in that class (" + DrugClassMembersStatement.groupPhrase(atc) + ")";
			if (orders == null) {
				scoped = noneItIdentifiesIsIn(inAtc, unidentified, orderEntries, context);
				if (!scoped) {
					return null;
				}
			}
			ordersLine = scoped ? NONE_IT_IDENTIFIES_OPENING + where + "." : DrugClassMembersStatement.statement(atc, orders);
			allergenInIt = inAtc;
		} else if (group != null) {
			List<String> orders = ordersFiledUnder(group::containsAnyCodeForDuplicateTherapy, orderEntries, context);
			where = "in the drug group this module carries as " + group.getName();
			if (orders == null) {
				scoped = noneItIdentifiesIsIn(group::containsAnyCodeForDuplicateTherapy, unidentified, orderEntries, context);
				if (!scoped) {
					return null;
				}
			}
			ordersLine = scoped ? NONE_IT_IDENTIFIES_OPENING + where + "."
					: orders.isEmpty() ? "None of this patient's active medication orders is " + where + "."
					: "Already among this patient's active medication orders " + where + ": "
							+ DrugSafetyValidator.joinPartners(orders) + ".";
			allergenInIt = group::containsAnyCode;
		} else {
			return allergiesAlone ? null : drugClassStatement(namedClass);
		}
		boolean anyDrugAllergy = false;
		List<String> inIt = new ArrayList<String>();
		for (String token : context.getAllergyTokens()) {
			if (context.getNonDrugAllergyTokens().contains(token)) {
				continue;
			}
			anyDrugAllergy = true;
			List<DrugReference> implied = drugReferenceService.findImpliedSubstances(token);
			// An allergy recorded by the group's own name is to its members (ADR Decision 231).
			boolean in = implied.isEmpty() && group != null
					&& DrugClassNames.groupNamedBy(token, drugReferenceService.getCrossReactivityGroups()) == group;
			for (DrugReference row : implied) {
				in |= allergenInIt.test(row.normalizedAtcCodes());
			}
			String spelled = context.allergySpelling(token);
			if (in && !inIt.contains(spelled)) {
				inIt.add(spelled);
			}
		}
		String allergyLine = !anyDrugAllergy ? "No drug allergies are recorded for this patient."
				: inIt.isEmpty() ? "None of this patient's recorded drug allergies is " + where + "."
						: "Recorded drug allergies " + where + ": " + String.join("; ", inIt) + ".";
		// Asked whether she is allergic to it, the allergy line answers alone (ADR Decision 367).
		// Her orders the data does not identify are named after it by Decision 161's line, as on every answer.
		return allergiesAlone ? allergyLine : drugClassStatement(namedClass) + "\n" + ordersLine + "\n" + allergyLine;
	}

	/** How a class answer says no order the data identifies is in the class, beside orders it does not (ADR Decision 595). */
	private static final String NONE_IT_IDENTIFIES_OPENING = "None of this patient's active medication orders the drug data "
			+ "identifies is ";

	/** Whether her orders were read, none the data identifies is in the class {@code inClass} answers, and some order is
	 *  one it does not identify — so only the orders it identifies can be said to be outside it (ADR Decision 595). */
	private boolean noneItIdentifiesIsIn(Predicate<Set<String>> inClass,
			List<PatientClinicalContext.ActiveDrugOrder> unidentified, List<DrugReference> orderEntries,
			PatientClinicalContext context) {
		List<PatientClinicalContext.ActiveDrugOrder> filed = activeOrdersFiledUnder(inClass, orderEntries, context);
		return filed != null && filed.isEmpty() && !unidentified.isEmpty();
	}

	/** Whether {@code context} records an allergy that is not a non-drug allergy. */
	private static boolean recordsADrugAllergy(PatientClinicalContext context) {
		for (String token : context.getAllergyTokens()) {
			if (!context.getNonDrugAllergyTokens().contains(token)) {
				return true;
			}
		}
		return false;
	}

	/** How the answer to which drugs to avoid in her says that no finding lists drugs to avoid (ADR Decisions 324, 509). */
	static final String DOES_NOT_LIST_OTHER_DRUGS_TO_AVOID = "This check does not list other drugs to avoid.";

	/**
	 * The answer to which drugs to avoid in her, opening (ADR Decision 324): her recorded drug allergies, in the words the
	 * answer to which allergies she has states them ({@link #recordedDrugAllergiesLine}), then that the check lists no
	 * other drug to avoid — <em>"No drug allergies are recorded for this patient. This check does not list other drugs to
	 * avoid."</em> One line since ADR Decision 496, and these words since ADR Decision 509, which measured Decision 496's
	 * 30-word sentence the longest line but one of the demo's answer.
	 */
	private static String listsNoDrugToAvoidLine(PatientClinicalContext context) {
		return recordedDrugAllergiesLine(context) + " " + DOES_NOT_LIST_OTHER_DRUGS_TO_AVOID;
	}

	/** Her recorded drug allergies, each as the chart spells it, or that none is recorded (ADR Decision 324). */
	private static String recordedDrugAllergiesLine(PatientClinicalContext context) {
		Set<String> spelled = recordedDrugAllergies(context);
		return spelled.isEmpty() ? NO_DRUG_ALLERGIES_RECORDED
				: RECORDED_DRUG_ALLERGIES + String.join("; ", spelled) + ".";
	}

	/** Her recorded drug allergies, each as the chart spells it, her other allergies aside. */
	private static Set<String> recordedDrugAllergies(PatientClinicalContext context) {
		Set<String> spelled = new LinkedHashSet<String>();
		for (String token : context.getAllergyTokens()) {
			if (!context.getNonDrugAllergyTokens().contains(token)) {
				spelled.add(context.allergySpelling(token));
			}
		}
		return spelled;
	}

	/** How the answer to whether to stop her drug opens (ADR Decision 335): no finding weighs stopping a medication. */
	static final String WEIGHS_NO_STOPPING_LEAD = "This check does not weigh whether to stop a medication: it states what"
			+ " relates it to this patient's other medications, which stopping it would end.";

	/** How the answer to what to monitor with her medications opens (ADR Decision 297): no finding sets monitoring. */
	static final String SETS_NO_MONITORING_LEAD = "This check does not say what to monitor: it states what it found among"
			+ " the medications this patient is already taking.";

	/** How an answer to a question naming the drug's form closes, the form and ")." after it (ADR Decision 334). */
	public static final String FORM_NOT_WEIGHED_OPENING = "This check did not weigh the form asked about (";

	/** How an answer to a proposal that said what the drug is for closes, the purpose and ")." after it (ADR Decision 213). */
	public static final String PURPOSE_NOT_WEIGHED_OPENING = "This check did not weigh what the drug is for (";

	/** What closes an answer to a proposal saying how long the drug would be given (ADR Decision 419). */
	public static final String DURATION_NOT_WEIGHED = "This check did not weigh how long the drug would be given.";

	/** What opens the line closing an answer to a question opened by a statement about her, the statement and ")." after it
	 *  (ADR Decision 419): the check weighs her chart, not what the question states. Its words name no sex, whoever the patient
	 *  is (ADR Decision 566). */
	public static final String STATEMENT_NOT_WEIGHED_OPENING = "This check weighs only this patient's chart, not what the question"
			+ " states (";

	/** What closes an answer to a proposal saying when the drug would be given (ADR Decision 394): no finding weighs it. */
	static final String TIMING_NOT_WEIGHED = "This check did not weigh when the drug would be given.";

	/** What closes a screen asked of the QT interval (ADR Decision 587): no finding weighs a drug's effect on it. */
	static final String QT_NOT_WEIGHED = "This check did not weigh QT prolongation.";

	/** What opens the line closing an answer to a proposal naming a condition, the condition and ")." after it (ADR Decision
	 *  394): the check weighs her recorded conditions, not one the question names. */
	static final String CONDITION_NOT_WEIGHED_OPENING = "This check weighs only the conditions this patient's chart records, not"
			+ " the one the question names (";

	/** What opens the line closing an answer to a proposal beside an allergy the question supposes, the allergy and ")." after
	 *  it (ADR Decision 410): the check weighs her recorded allergies, not one the question supposes. */
	public static final String SUPPOSED_ALLERGY_NOT_WEIGHED_OPENING = "This check weighs only the allergies this patient's chart"
			+ " records, not the one the question supposes (";

	/** What follows the drug's name in that lead where none of her orders of it has started (ADR Decision 202). */
	static final String NOT_YET_STARTED_LEAD = " is not yet one of this patient's active medications: ";

	/** A recorded allergy whose name names the drug the question proposes — not one of her own orders (ADR Decision
	 *  192). */
	private static boolean isAnAllergyToTheDrugProposed(SafetyWarning finding) {
		return SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType()) && SafetyWarningReadings.isARecordedAllergyToItsOwnDrug(finding)
				&& !finding.isAboutACurrentMedication();
	}

	/** A contraindication about an order of hers that has started — the finding a composed line names with
	 *  {@link #COMPOSED_CURRENT_MEDICATION_REFERENT}. */
	private static boolean isCurrentMedicationContraindication(SafetyWarning finding) {
		return finding.isAboutACurrentMedication() && SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())
				&& SafetyWarningReadings.orderScheduledStart(finding) == null;
	}

	/**
	 * Whether {@code findings} carry a contraindication and every one of them is about a medication she already takes
	 * and states no severity — so a screen's count can say both once, in place of two sentences on every line (ADR
	 * Decision 191). One that does not — an order not yet started, a rated rule — keeps both on every line.
	 */
	private static boolean contraindicationsAllCurrentAndUnrated(List<SafetyWarning> findings) {
		boolean any = false;
		for (SafetyWarning finding : findings) {
			if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())) {
				if (!isCurrentMedicationContraindication(finding) || !statesNoSeverity(finding)) {
					return false;
				}
				any = true;
			}
		}
		return any;
	}

	/**
	 * A screen's interaction findings that state one mechanism at one rating across a GRID of drugs — every drug of one
	 * side against every order of the other — keyed by the first of them in {@code order}, the rest after it (ADR
	 * Decision 191). The screening arm already states a mechanism once per drug
	 * ({@code DrugSafetyValidator.collapseSharedMechanisms}, ADR Decision 190); which drug of a pair is a chip's subject
	 * is the order it met them in, so three NSAIDs against five corticosteroids still took three or four lines. A group
	 * whose pairs are not exactly such a grid — a drug missing one order, a pair stated twice — is left as its lines.
	 * The mechanism is {@link RestatedReversePairs#note}'s reading; a finding without one, a finding about an order not
	 * yet started, a substance carried by several orders, and one naming its interacting substance are never grouped.
	 */
	private static Map<Integer, List<Integer>> interactionGrids(List<SafetyWarning> findings, List<Integer> order,
			Map<SafetyWarning, String> substances) {
		Map<String, List<Integer>> byMechanism = new LinkedHashMap<String, List<Integer>>();
		for (Integer i : order) {
			SafetyWarning finding = findings.get(i);
			String note = RestatedReversePairs.note(finding);
			if (!SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) || SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					|| finding.getSeverity() == null || note.isEmpty() || finding.namedPartners().isEmpty()
					|| substances.containsKey(finding) || SafetyWarningReadings.orderScheduledStart(finding) != null
					|| !SafetyWarningReadings.partnerScheduledStarts(finding).isEmpty()) {
				continue;
			}
			String key = finding.getSeverity() + "\u0000" + note;
			List<Integer> group = byMechanism.get(key);
			if (group == null) {
				group = new ArrayList<Integer>();
				byMechanism.put(key, group);
			}
			group.add(i);
		}
		Map<Integer, List<Integer>> grids = new LinkedHashMap<Integer, List<Integer>>();
		for (List<Integer> group : byMechanism.values()) {
			if (group.size() > 1 && sidesOfAGrid(findings, group) != null) {
				grids.put(group.get(0), group);
			}
		}
		return grids;
	}

	/**
	 * The two sides of the grid {@code group}'s pairs form — the smaller first, each in the order its names first
	 * appear — or {@code null} where they form none: every drug of one side paired with every drug of the other, once.
	 */
	private static List<List<String>> sidesOfAGrid(List<SafetyWarning> findings, List<Integer> group) {
		Map<String, Set<String>> neighbours = new LinkedHashMap<String, Set<String>>();
		int edges = 0;
		for (Integer i : group) {
			String drug = findings.get(i).getDrug();
			for (String partner : findings.get(i).namedPartners()) {
				if (drug.equals(partner)) {
					return null;
				}
				Set<String> ofDrug = neighbours.computeIfAbsent(drug, k -> new LinkedHashSet<String>());
				Set<String> ofPartner = neighbours.computeIfAbsent(partner, k -> new LinkedHashSet<String>());
				if (!ofDrug.add(partner) || !ofPartner.add(drug)) {
					return null;
				}
				edges++;
			}
		}
		// Two-colour from the first drug; a grid is one connected piece whose edges are every cross pair.
		Map<String, Boolean> side = new LinkedHashMap<String, Boolean>();
		Deque<String> queue = new ArrayDeque<String>();
		String start = neighbours.keySet().iterator().next();
		side.put(start, Boolean.TRUE);
		queue.add(start);
		while (!queue.isEmpty()) {
			String node = queue.poll();
			for (String next : neighbours.get(node)) {
				Boolean known = side.get(next);
				if (known == null) {
					side.put(next, !side.get(node));
					queue.add(next);
				} else if (known.equals(side.get(node))) {
					return null;
				}
			}
		}
		if (side.size() != neighbours.size()) {
			return null;
		}
		List<String> one = new ArrayList<String>();
		List<String> other = new ArrayList<String>();
		for (Map.Entry<String, Boolean> node : side.entrySet()) {
			(node.getValue() ? one : other).add(node.getKey());
		}
		if (edges != one.size() * other.size()) {
			return null;
		}
		return other.size() < one.size() ? Arrays.asList(other, one) : Arrays.asList(one, other);
	}

	/**
	 * One line for a grid ({@link #interactionGrids}): <em>"Each of Ibuprofen and Celecoxib interacts with active order
	 * Prednisone and Dexamethasone — Moderate."</em>, then every finding it states and every order record they name —
	 * the markers each of its lines would have carried. Where one side is one drug the line is that drug's, as a chip
	 * names it. Brief, as a screen's lines are: the mechanism stays on the chips.
	 */
	private static String gridLine(List<SafetyWarning> findings, List<Integer> numbers, List<Integer> grid,
			Map<String, Integer> herOrderRecords) {
		List<List<String>> sides = sidesOfAGrid(findings, grid);
		List<String> drugs = sides.get(0);
		// A count only where every finding of the grid names that partner with that one count: the line states one name
		// for them all, and the side printed after the phrase is not always theirs (ADR Decision 555).
		Map<String, Integer> counts = new HashMap<String, Integer>();
		for (String name : sides.get(1)) {
			Integer agreed = null;
			for (Integer i : grid) {
				Integer count = findings.get(i).namedPartners().contains(name)
						? SafetyWarningReadings.partnerOrderCounts(findings.get(i)).get(name) : null;
				if (count == null || agreed != null && !agreed.equals(count)) {
					agreed = null;
					break;
				}
				agreed = count;
			}
			if (agreed != null) {
				counts.put(name, agreed);
			}
		}
		String line = (drugs.size() == 1 ? drugs.get(0) : "Each of " + DrugSafetyValidator.joinPartners(drugs))
				+ DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE
				+ DrugSafetyValidator.joinPartners(countedPartners(sides.get(1), counts))
				+ " — " + findings.get(grid.get(0)).getSeverity() + ".";
		for (Integer i : grid) {
			line += " [" + numbers.get(i) + "]";
		}
		// Every order record the grid's findings name, once, ascending (ADR Decision 198).
		Set<Integer> records = new TreeSet<Integer>();
		for (Integer i : grid) {
			records.addAll(ChartSearchAiUtils.citedIndexes(orderRecordMarkers(findings.get(i), herOrderRecords,
					ChartSearchAiUtils.citedIndexes(line))));
		}
		for (Integer number : records) {
			line += " [" + number + "]";
		}
		return line;
	}

	/**
	 * For each interaction finding that shares its drug and its one named order with another finding of {@code
	 * findings}, the name of the substance of that order it relates the drug to. The knowledge base relates a drug to
	 * each substance of a combination in a row of its own, so <em>"Can I give her dolutegravir?"</em> beside an
	 * {@code Isoniazid / Rifapentine} order raised two findings whose brief lines both read <em>"Dolutegravir
	 * interacts with active order Isoniazid / Rifapentine — Minor."</em>: one line printed twice under a count of
	 * two, and on a screen two ratings for what read as one pair (Didanosine against {@code Lopinavir / ritonavir},
	 * Moderate and Minor). The mechanism that tells them apart stays on the chip, so the line names the substance.
	 *
	 * <p>Read off {@link SafetyWarning#rowsOfPartner} — the rows the chip site resolved that partner to — and stated
	 * only where those rows are ONE substance and the findings of the group name different substances, so a merged
	 * chip, or a partner no chip site resolved, states nothing rather than a guess. A finding standing alone for its
	 * drug and order is left as it was where its line names the substance it is about, and names it where the line names
	 * the order by anything else — a combination's display (ADR Decision 288).
	 */
	private static Map<SafetyWarning, String> interactingSubstancesOfSharedOrders(List<SafetyWarning> findings) {
		Map<List<String>, List<SafetyWarning>> byDrugAndOrder = new LinkedHashMap<List<String>, List<SafetyWarning>>();
		for (SafetyWarning finding : findings) {
			if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType()) && !SafetyWarningReadings.statesOrdersSharingASubstance(finding)
					&& finding.namedPartners().size() == 1) {
				List<String> key = Arrays.asList(finding.getDrug(), finding.namedPartners().get(0));
				List<SafetyWarning> group = byDrugAndOrder.get(key);
				if (group == null) {
					group = new ArrayList<SafetyWarning>();
					byDrugAndOrder.put(key, group);
				}
				group.add(finding);
			}
		}
		Map<SafetyWarning, String> substances = new IdentityHashMap<SafetyWarning, String>();
		for (List<SafetyWarning> group : byDrugAndOrder.values()) {
			if (group.size() < 2) {
				continue;
			}
			Map<SafetyWarning, String> named = new IdentityHashMap<SafetyWarning, String>();
			Set<Object> keys = new HashSet<Object>();
			for (SafetyWarning finding : group) {
				List<DrugReference> rows = finding.rowsOfPartner(finding.namedPartners().get(0));
				Set<Object> ofRows = new HashSet<Object>();
				for (DrugReference row : rows) {
					ofRows.add(row.substanceGroupKey());
				}
				if (ofRows.size() != 1) {
					break;
				}
				keys.addAll(ofRows);
				named.put(finding, DrugReference.canonicalRow(rows).getName());
			}
			if (named.size() == group.size() && keys.size() > 1) {
				substances.putAll(named);
			}
		}
		// And a finding standing alone whose line names the order by other than the substance it is about — a combination's
		// display, "Lopinavir / ritonavir 200mg/50mg" for its ritonavir — names that substance all the same (ADR Decision
		// 288): beside the lopinavir's own line, a ritonavir's read as a second rating of the same pair.
		for (SafetyWarning finding : findings) {
			if (substances.containsKey(finding) || !SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
					|| SafetyWarningReadings.statesOrdersSharingASubstance(finding) || finding.namedPartners().size() != 1) {
				continue;
			}
			String partner = finding.namedPartners().get(0);
			if (partner == null) {
				continue;
			}
			List<DrugReference> rows = finding.rowsOfPartner(partner);
			Set<Object> ofRows = new HashSet<Object>();
			for (DrugReference row : rows) {
				ofRows.add(row.substanceGroupKey());
			}
			if (ofRows.size() != 1) {
				continue;
			}
			// A name of the substance itself — its row's, or an alias such as DDInter's "Rifampin" — says which it is already,
			// which the test below answers: such a name names no other substance of the order. Not whether the display is one
			// of the row's aliases, which DDInter's rxnorm names make a combination's too — rifampicin's carry "Isoniazid /
			// pyrazinamide / rifampin", so "Isoniazid interacts with active order Isoniazid / pyrazinamide / rifampin" left
			// its rifampicin unnamed, isoniazid against its own tablet (ADR Decision 700).
			DrugReference row = DrugReference.canonicalRow(rows);
			Set<String> itsNames = new HashSet<String>();
			List<String> ofTheSubstance = new ArrayList<String>(row.getAliases());
			ofTheSubstance.add(row.getName());
			ofTheSubstance.add(row.displayLabel());
			for (String name : ofTheSubstance) {
				if (name != null) {
					itsNames.add(DrugReference.foldedLower(name.trim()));
				}
			}
			if (row.getName() == null) {
				continue;
			}
			// And only where the display names another substance the module resolved the chip's orders to — one of its
			// matched names (SafetyWarning.matchedOrderNames) — so an order of one substance, named by its salt and its
			// strength, is not: "Levothyroxine sodium 75 mcg" is levothyroxine's alone.
			for (String matched : SafetyWarningReadings.matchedOrderNames(finding)) {
				String another = matched == null ? "" : matched.split(" \\(", 2)[0].trim();
				if (!another.isEmpty() && !itsNames.contains(DrugReference.foldedLower(another))
						&& !DrugReference.foldedLower(matched.trim()).equals(DrugReference.foldedLower(partner.trim()))
						&& DrugReference.matchesOrderName(partner, another)) {
					substances.put(finding, row.getName());
					break;
				}
			}
		}
		return substances;
	}

	/**
	 * {@code findings} without {@code SafetyWarning.statesOrdersSharingASubstance()}' — that two or more of her own
	 * orders carry one substance (issue #477), which is about neither the drug a proposal names nor a pair (ADR
	 * Decisions 159, 160). In order.
	 */
	private static List<SafetyWarning> notHerOwnOrdersSharingASubstance(List<SafetyWarning> findings) {
		List<SafetyWarning> bearing = new ArrayList<SafetyWarning>(findings.size());
		for (SafetyWarning finding : findings) {
			if (!SafetyWarningReadings.statesOrdersSharingASubstance(finding)) {
				bearing.add(finding);
			}
		}
		return bearing;
	}

	/**
	 * Whether every one of {@code findings} is her own orders sharing a substance, so none is about the drug a
	 * proposal names (ADR Decision 159) — true of no findings at all.
	 */
	private static boolean onlyHerOwnOrdersSharingASubstance(List<SafetyWarning> findings) {
		return notHerOwnOrdersSharingASubstance(findings).isEmpty();
	}

	/**
	 * {@code answer}, the module's statement about the drug proposed, followed by a line for each of {@code findings}
	 * — every one of them her own orders sharing a substance — as a "No" states them after the drug's own findings
	 * (ADR Decisions 116, 159), so the answer and the chips beside it say the same thing. {@code answer} itself where
	 * there are none, or where it is null.
	 */
	private static String withHerOwnOrdersSharingASubstance(String answer, List<SafetyWarning> findings,
			List<Integer> numbers, Map<String, Integer> orderRecordNumbers, Map<String, Integer> herOrderRecords) {
		if (answer == null || findings.isEmpty()) {
			return answer;
		}
		StringBuilder composed = new StringBuilder(answer);
		for (int i = 0; i < findings.size(); i++) {
			composed.append('\n').append(findingLine(findings.get(i), numbers.get(i), orderRecordNumbers,
					herOrderRecords, true));
		}
		return composed.toString();
	}

	/**
	 * Whether {@code clause}, a finding's strength clause, states a reason to withhold the drug or to change
	 * her own medication, rather than a caution — {@code null} for the empty clause a finding stating none
	 * falls to. Issue #515: the {@code RecordMapping.getFindingWithholds()} stamp, read off the clause the
	 * record ends in so it answers what the model read. For an interaction the clause is decided by
	 * {@code DrugSafetyValidator.licensesWithholding}; a contraindication states a withholding-class clause
	 * without asking it ({@link #strengthClause}).
	 */
	private static Boolean withholds(String clause) {
		if (clause.isEmpty()) {
			return null;
		}
		return Boolean.valueOf(STRENGTH_WITHHOLD.equals(clause) || STRENGTH_CHANGE_CURRENT_MEDICATION.equals(clause)
				|| STRENGTH_WITHHOLD_ENDED_ORDER.equals(clause));
	}

	/**
	 * Whether {@code chip} is about GIVING the drug a question asking whether she has ever taken it names (ADR
	 * Decision 151): an INTERACTION chip whose every subject row is one of {@code historyQuestionDrugRows}
	 * ({@code PatientChart.getHistoryQuestionDrugRows()}), and not about a medication she is taking. Such a chip
	 * answers whether the drug may be given, which that question does not ask. Her own medication's chip stays: it is
	 * a conflict in her chart. A contraindication stays as well: her recorded allergy to the drug is about the drug's
	 * history with her. Asked of the chips {@code LlmInferenceService} publishes and, before the prompt is rendered, of
	 * the findings this injector receives — one test, so the answer and the chips cannot disagree about what was found.
	 */
	public static boolean isAboutGivingTheDrugAHistoryQuestionNames(SafetyWarning chip, List<String> historyQuestionDrugRows) {
		if (historyQuestionDrugRows.isEmpty() || !SafetyWarning.TYPE_INTERACTION.equals(chip.getType())
				|| chip.isAboutACurrentMedication() || SafetyWarningReadings.subjectRows(chip).isEmpty()) {
			return false;
		}
		for (DrugReference row : SafetyWarningReadings.subjectRows(chip)) {
			if (!historyQuestionDrugRows.contains(row.getId())) {
				return false;
			}
		}
		return true;
	}

	/** The ids of {@code rows}, in order — how a finding's subject rows travel on its record (issue #515). */
	private static List<String> rowIds(List<DrugReference> rows) {
		List<String> ids = new ArrayList<String>(rows.size());
		for (DrugReference row : rows) {
			ids.add(row.getId());
		}
		return ids;
	}

	/** The ids of the rows each of {@code finding}'s {@link SafetyWarning#namedPartners()} was resolved to,
	 *  index-aligned with them — {@code RecordMapping.getFindingPartnerRows()} (issue #555). */
	private static List<List<String>> partnerRowIds(SafetyWarning finding) {
		List<List<String>> ids = new ArrayList<List<String>>(finding.namedPartners().size());
		for (String partner : finding.namedPartners()) {
			ids.add(rowIds(finding.rowsOfPartner(partner)));
		}
		return ids;
	}

	/** The prompt's ranking of the four clauses it ranks, strongest first, or {@code -1} for any other
	 *  finding — one stating no clause, or the ended-order pair. That pair (issue #472) answers {@code -1} on purpose, so
	 *  an answer carrying one keeps the model call. Neither shape {@link #answersFromFindings} admits
	 *  should carry one: a proposal keeps its drug a proposal, and a screen names no drug to put in
	 *  play. */
	private static int strengthRank(String clause) {
		if (STRENGTH_WITHHOLD.equals(clause)) {
			return 0;
		}
		if (STRENGTH_CHANGE_CURRENT_MEDICATION.equals(clause)) {
			return 1;
		}
		if (STRENGTH_CAUTION.equals(clause)) {
			return 2;
		}
		if (STRENGTH_CAUTION_CURRENT_MEDICATION.equals(clause)) {
			return 3;
		}
		return -1;
	}

	/**
	 * A finding's record text between its head and its strength clause — the detail, then what the
	 * names inside it stand for in this chart, then how a rule reached the chart, then, for an unrated
	 * finding, that no severity is rated for it (issue #402). Its own method since
	 * issue #469 because it is ALSO the words a module-composed answer states for the finding
	 * ({@link #composeFromFindings}), and one method is what keeps that answer and the record the
	 * chip beside it came from saying the same thing. The strength clause is not part of it: that
	 * clause is prompt-facing only, and where it was the only words saying a contraindication is about
	 * her own medication the composer adds its referent after this text (ADR Decision 113).
	 *
	 * @param clauseFollows whether the detail must end its sentence on a strength clause's account —
	 *        {@link #renderFinding} passes whether it will append one; the composed answer passes
	 *        {@code true}, so its line ends the sentence exactly where the record does
	 */
	private static String findingBody(SafetyWarning finding, Map<String, Integer> orderRecordNumbers,
			boolean clauseFollows) {
		return findingBody(finding, finding.getDetail(), orderRecordNumbers, clauseFollows);
	}

	/** {@link #findingBody(SafetyWarning, Map, boolean)} over {@code detailText} in place of the finding's whole
	 *  detail — the composed caution answer's brief line ({@link #briefDetail}); every clause after it as there. */
	private static String findingBody(SafetyWarning finding, String detailText, Map<String, Integer> orderRecordNumbers,
			boolean clauseFollows) {
		return findingBody(finding, detailText, orderRecordNumbers, clauseFollows, false);
	}

	/** As above; {@code severitySaidOnce} leaves out {@link #FINDING_NO_SEVERITY}, which a screen's count says of every
	 *  contraindication line instead (ADR Decision 191). Never for a record the model reads. */
	private static String findingBody(SafetyWarning finding, String detailText, Map<String, Integer> orderRecordNumbers,
			boolean clauseFollows, boolean severitySaidOnce) {
		// Between the detail and the strength clause, so the clause stays SENTENCE-FINAL — which is
		// where the prompt's own two format demonstrations put it, and what its graded-safety rule
		// reads to decide how the answer opens. Provenance is about the evidence and belongs beside
		// the sentence it qualifies; the call the finding states is the last word either way.
		String provenance = finding.restsOnAnUncorroboratedChartMatch()
				? FINDING_UNCORROBORATED_MATCH
				: "";
		// Ahead of provenance, and for a reason rather than by chance: this clause says what the names
		// INSIDE the detail stand for in this chart, so it reads as a gloss on the sentence it follows,
		// while provenance qualifies how a rule reached the chart at all. The two cannot co-occur today
		// (only a contraindication carries provenance, and only an interaction or a condition-mediated
		// finding carries a bridge), so
		// nothing behavioural pins the order — measured: swapping these two leaves the whole build
		// green, while moving either AFTER the strength clause reddens
		// InteractionFindingChartOrderBridgeTest.theStrengthClauseStaysSentenceFinal and cases in
		// UncorroboratedFindingProvenanceChartTest. It survives on this comment.
		String chartOrders = chartOrderClause(finding, orderRecordNumbers);
		// Last before the call: it is about the finding as a whole, not about any name inside it (issue
		// #402's residue (a)).
		String noSeverity = statesNoSeverity(finding) && !severitySaidOnce ? FINDING_NO_SEVERITY : "";
		String detail = !clauseFollows && provenance.isEmpty() && chartOrders.isEmpty() && noSeverity.isEmpty()
				? detailText
				: DrugSafetyText.endSentence(detailText);
		return detail + chartOrders + provenance + noSeverity;
	}

	/**
	 * A finding's detail, brief — the line a composed answer states for it (ADR Decisions 140, 153): its first
	 * sentence, which names the drug, her order and, on the shipped knowledge base, the rating its note opens
	 * with; then every later sentence saying the interaction's clinical significance is unknown
	 * ({@link ChartSearchAiUtils#UNKNOWN_SIGNIFICANCE}, ADR Decision 136's own reading), so the qualifier is
	 * never dropped; then, for an interaction that FOLDED a class relationship onto its rule
	 * ({@code SafetyWarning.carriesUnratedRelationship()}), that class sentence, which
	 * {@code DrugSafetyValidator.interactionWarning} appends as the detail's last sentence — the relationship that
	 * can make the finding withhold (ADR Decision 283), and not the mechanism prose; and, for a finding about an order that has not
	 * started ({@code SafetyWarning.orderScheduledStart()}), the sentence saying so, which
	 * {@code SafetyWarning.statingItsOrderHasNotStarted} appends as the detail's last — without it the line reads as a
	 * drug she is taking (issue #553; ADR Decision 171, where a screen's brief lines first dropped it). The mechanism
	 * prose is left to the chip, which carries the whole detail. Sentences are {@link #sentencesOf}'s.
	 */
	static String briefDetail(SafetyWarning finding) {
		List<String> sentences = sentencesOf(finding);
		StringBuilder brief = new StringBuilder(sentences.get(0));
		int last = sentences.size() - 1;
		boolean folded = SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
				&& SafetyWarningReadings.carriesUnratedRelationship(finding);
		boolean scheduled = SafetyWarningReadings.orderScheduledStart(finding) != null;
		// A chain's last sentence says it is no rating of the pair: without it the drug-disease rating its first sentence
		// states reads as one (ADR Decisions 111, 559).
		boolean chain = isAChain(finding);
		for (int i = 1; i < sentences.size(); i++) {
			if (ChartSearchAiUtils.UNKNOWN_SIGNIFICANCE.matcher(sentences.get(i)).find()
					|| (folded || scheduled || chain) && i == last) {
				brief.append(' ').append(sentences.get(i));
			}
		}
		return brief.toString();
	}

	/**
	 * {@code finding}'s detail cut at {@link DrugSafetyText#SENTENCE_BOUNDARY}, except at a boundary falling INSIDE a
	 * name the finding states — its drug and the partners it names (ADR Decision 239). The shipped knowledge base names a
	 * drug "St. John's Wort", whose abbreviation's period and space are a boundary to that pattern, so the brief line of a
	 * finding about it read "St.". The module wrote those names into the detail itself, so where one sits is known
	 * rather than guessed, and no list of abbreviations is needed.
	 */
	private static List<String> sentencesOf(SafetyWarning finding) {
		String detail = finding.getDetail().trim();
		Set<String> names = new LinkedHashSet<String>();
		if (finding.getDrug() != null) {
			names.add(finding.getDrug());
		}
		names.addAll(finding.namedPartners());
		List<String> sentences = new ArrayList<String>();
		int start = 0;
		Matcher boundary = DrugSafetyText.SENTENCE_BOUNDARY.matcher(detail);
		while (boundary.find()) {
			if (!insideAName(detail, boundary.start(), names)) {
				sentences.add(detail.substring(start, boundary.start()));
				start = boundary.end();
			}
		}
		sentences.add(detail.substring(start));
		return sentences;
	}

	/** @return true when {@code at} falls strictly inside an occurrence in {@code text} of one of {@code names}. */
	private static boolean insideAName(String text, int at, Set<String> names) {
		for (String name : names) {
			if (name == null || name.isEmpty()) {
				continue;
			}
			for (int from = text.indexOf(name); from >= 0 && from < at; from = text.indexOf(name, from + 1)) {
				if (at < from + name.length()) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * @return the rating {@code rendered} — this finding's own record, as the model will read it —
	 *         states and an answer citing it therefore owes back, or {@code null} where there is
	 *         none. Issue <a href="https://github.com/openmrs/openmrs-module-chartsearchai/issues/337">
	 *         #337</a>'s third round; the sole writer of {@code RecordMapping.getFindingSeverity()}.
	 *
	 *         <p><b>Two conditions, and the second is a fact about the DATA rather than about this
	 *         module.</b> {@link DrugSafetyValidator#statableRating} decides which ratings are worth
	 *         requiring at all. Then the record must actually STATE it — because
	 *         {@link #renderFinding} writes none of the rating itself, and neither does
	 *         {@code DrugSafetyValidator.interactionWarning}: on the bundled knowledge base the
	 *         rating reaches the model only because {@code DdiDrugReferenceSource.noteFor} prepends
	 *         {@code "<Severity>. "} to the mechanism it interns. An operator dataset binds
	 *         {@code severity} and {@code note} from independent fields, so a note that does not
	 *         restate the rating produces a record carrying none — and an answer cannot have dropped
	 *         a word it was never given. Without this condition the most faithful answer possible,
	 *         that record reproduced verbatim, is reported and published on a clinician-facing key,
	 *         for every finding such an install raises.
	 *
	 *         <p>Asking whether the rendered record states a rating already KNOWN is not the
	 *         derivation this field exists to avoid: reading a rating OUT of the prose would pick a
	 *         mechanism's own "major" up as the module's rating, where this only ever narrows.
	 *
	 *         <p><b>But it narrows the crying-wolf case rather than closing it, and the residue is
	 *         the same mechanism word.</b> A dataset whose note states no rating but whose MECHANISM
	 *         happens to contain the rating word — "…the risk of major haemorrhage", on a rule rated
	 *         Major — satisfies this condition, so the rating is carried although nothing in the
	 *         record states it AS a rating, and an answer that enumerates without reproducing is
	 *         still reported. That is precisely the answer shape issue #337 measured, so the case is
	 *         not hypothetical; what makes it small is that it needs an operator dataset, the bundled
	 *         one always writing the rating as a prefix. Closing it means telling this method where a
	 *         finding's lead ends, which is knowledge {@link #renderFinding} owns. Recorded rather
	 *         than closed, and NOT to be described as costing nothing — an earlier draft said so, on
	 *         the reasoning that an answer reproducing the mechanism states the word too, which is
	 *         false of every answer this check exists for.
	 *
	 *         <p>{@link ChartSearchAiUtils#statesWord} is shared with the check that reads the
	 *         answer, deliberately: the two must be one rule or a rating stated one way and read the
	 *         other is reported as dropped.
	 */
	private static String ratingThisRecordStates(SafetyWarning finding, String rendered) {
		String rating = DrugSafetyValidator.statableRating(finding.getSeverity());
		return rating != null && ChartSearchAiUtils.statesWord(rendered, rating) ? rating : null;
	}

	/**
	 * The record a question that named a drug CLASS gets instead of silence (issue #354).
	 *
	 * <p><b>It names the class and no member of it.</b> That is the constraint the whole issue turns
	 * on, and it is not caution: this text is reference material an answer may cite and reproduce, so
	 * a member named here would be a class-membership claim about a drug — and no membership list
	 * this module can author is sound, for the reason {@link DrugClassTerms#namedDrugClass}
	 * records. {@code DrugClassQuestionNoteChartTest.theNoteNamesNoSubstanceTheReferenceDataCarries} puts
	 * the rendered text back through {@link DrugReferenceService#findImpliedByQuery} over the SHIPPED
	 * knowledge base and fails if it names one.
	 *
	 * <p><b>It says the class was not RESOLVED, and nothing about what this response does or does not
	 * carry.</b> Those are different claims and every wider one is sometimes false: the pairwise
	 * screening arm is gated on the same {@code questionDrugs.isEmpty()} this note is, so a screening
	 * question that also carries a class term fires both — and the module can raise a Major finding
	 * about the patient's own orders in the same injection, whose prose names the class and which is
	 * itself reference material by {@code referenceGroup}. So neither "no screen was run" nor "no
	 * reference material for it is included" is true in every arrangement; both were written here and
	 * both were measured false against that one. A denial sitting one record after the finding that
	 * answers the question is the chip-versus-prose divergence issues #151 and #349 exist to prevent,
	 * reappearing inside citable reference prose. What holds in every arrangement is that the CLASS
	 * resolved to nothing, and that is the whole of what it says.
	 *
	 * <p><b>FOUR wider sentences were written here and all four were measured false — do not write a
	 * fifth.</b> "no interaction screen was run for this class" and "this response carries no
	 * reference material for it" each fall to a screening question that fires the pairwise arm
	 * alongside this note. "An interaction screen runs against a named substance, not a class" falls
	 * to {@code DrugSafetyValidator.classRelationships}, whose {@code interaction} chip screens on a
	 * shared ATC subgroup or a shared cross-reactivity GROUP and names that group — which is this
	 * note's own class term. And "the interaction reference DATA is indexed by individual substance"
	 * falls to {@code cross-reactivity-groups.json}, which is reference data this module loads, is
	 * keyed by ATC prefix under a CLASS NAME, and in the shipped configuration is where the class
	 * name this note prints was read from. Each was written to correct the one before it, and the
	 * last widened from the screen to the data rather than narrowing. What survives says only that
	 * ENTRIES are indexed by substance name — which is what {@code DrugReference} is — and that this
	 * class resolved to none of them.
	 *
	 * <p><b>It closes by asking for a specific drug, which is the other half of the outcome issue
	 * #354 blesses</b> — "an answer that explicitly says the question named a class and asks for a
	 * specific drug". Read the two sentences together: the first says what the class did, the second
	 * says what a question would have to name for an entry to be reached at all.
	 *
	 * <p><b>Why that clause survives the scrutiny the four above failed.</b> It is an IMPERATIVE
	 * about the QUESTION, so no arrangement of this response can falsify it: it states nothing about
	 * what was screened, what the response carries, or how the module or its data is indexed, which
	 * is what each of the four refuted sentences did. And it stays inside the two rules the rest of
	 * the record is written under — it names no substance (the guard below reaches it, since it is
	 * part of the rendered text that goes back through {@code findImpliedByQuery}) and it mentions no
	 * patient, so a record declared not to be about this patient still carries no clause reading as
	 * one. What it must NOT become is the promise a member-resolving version would make — "name a
	 * specific drug and it resolves" is false for any drug the loaded dataset does not carry, and the
	 * dataset is configurable.
	 *
	 * <p><b>It says what was not done and what to ask instead, never what to do about this
	 * patient.</b> It leads with {@link #REFERENCE_PREFIX}, so the system prompt's record-type
	 * sentence frames it as reference data rather than this patient's own.
	 *
	 * <p>What it CANNOT do is make the answer say any of this: whether the model relays a record it
	 * was given is the model's, and this module asserts nothing about it. Measured on the issue's own
	 * reproduction, it did not relay it — which is why the class does not travel by this record
	 * alone. The class this note names is also published deterministically on the response, as the
	 * {@code unresolvedDrugClass} key; that statement is read off the injected chart by
	 * {@link org.openmrs.module.chartsearchai.ChartSearchAiUtils#unresolvedDrugClass}, so it is
	 * non-null exactly when this record is in the prompt. Do not restate the class in a second
	 * mapping field or a second key to serve it.
	 *
	 * @param drugClass the class name {@link DrugClassTerms#namedDrugClass} answered with
	 */
	private static String renderDrugClassNote(String drugClass) {
		return REFERENCE_PREFIX + "drug class \"" + drugClass + "\". " + DRUG_CLASS_NOTE_BODY;
	}

	/** What the drug-class note says after naming the class — one string for the note and the answer's statement. */
	private static final String DRUG_CLASS_NOTE_BODY = "Reference entries are indexed by individual substance name, so "
			+ "the class was not resolved to any substance. Ask about a specific drug by name.";

	/**
	 * The drug-class note's words as a sentence of the answer (ADR Decision 166), stated after a model's answer that
	 * does not cite the note: {@link #renderDrugClassNote} less its record-type prefix, the class named as the
	 * question's.
	 *
	 * @param drugClass the class {@code ChartSearchAiUtils.unresolvedDrugClass} read off the injected chart
	 */
	public static String drugClassStatement(String drugClass) {
		return "The question names the drug class \"" + drugClass + "\". " + DRUG_CLASS_NOTE_BODY;
	}

	/**
	 * The interaction-screen note's own first proposition, and the POLARITY the answer copies —
	 * issue #401.
	 *
	 * <p><b>Measured, and the reason it is a constant.</b> The note's first build stated the count
	 * first: <i>"2 of this patient's active medications were checked against each other, and the
	 * reference data relates none of them…"</i>. On the standalone, asked <i>"Are any of this
	 * patient's current medications interacting with each other?"</i>, the model cited the note and
	 * answered <b>"Yes — the reference data relates none of the patient's active medications at or
	 * above the configured severity level [7]"</b>: a yes/no question, a verdict lead the prompt asks
	 * for, and the first thing the record offered was a NUMBER rather than a polarity. The lead was
	 * inverted against the clause it introduced, which is worse for a clinician than the empty-slice
	 * denial this note replaced — "Yes" is the dangerous word on that question.
	 *
	 * <p>So the finding comes first and the count second. It remains a claim about the SCREEN — what
	 * it found — and not about the patient, which is the bound every clause of this note is held to;
	 * "no interaction was found" and "this patient has no interactions" are the two sides of that
	 * bound, and the closing caveat is what keeps the note from being read as the second.
	 *
	 * <p>Pinned as a literal by {@code InteractionScreenSilenceNoteTest}, because completeness of the
	 * wording is not the property that matters here — the ORDER of its two propositions is, and a
	 * reword that put the count back in front would leave every other assertion green.
	 */
	private static final String SCREEN_NOTE_FINDING_LEAD =
			"No interactions were found among this patient's active medications. ";

	/**
	 * The interaction-screen note's words — issue #401. Every clause is a claim about what this
	 * module's SCREEN did, and none is a claim about what the patient has: that is the same bound
	 * {@link #renderDrugClassNote}'s wording is held to, and for the same reason — the note is
	 * injected as citable evidence, so a sentence wider than the module can support becomes a
	 * confident falsehood the model may quote.
	 *
	 * <p><b>The classification clause is load-bearing and not a hedge.</b> Neither pairwise arm has a
	 * class leg, so a screen relating "nothing" has not looked at shared-classification relationships
	 * at all — and on issue #401's own reproduction a question naming two of that patient's three
	 * antiretrovirals went on to relate them by exactly that route. Without the clause the note licenses
	 * "no interactions", which the module's own other arm contradicts on the same chart.
	 *
	 * <p><b>It names no drug</b>, for the reason the class note names no substance: there is nothing
	 * here to navigate to, and a named drug in a record stating a negative is how a reader comes to
	 * read the negative as being ABOUT that drug.
	 *
	 * <p>The floor is named as configured rather than quoted, because
	 * {@code drugsafety.minInteractionSeverity} is an operator's to set and a quoted
	 * value would be a second spelling of it in prose the model reads.
	 *
	 * <p><b>It carries {@link #FINDING_PREFIX} and not {@link #REFERENCE_PREFIX}, which is measured
	 * rather than chosen.</b> This note's subject is the patient's own medications, and the prompt's
	 * record-type rule says a record beginning {@code "Drug reference"} is reference data rather than
	 * this patient's — so under that lead the model read a statement about her medications as one about
	 * the knowledge base and prefixed a verdict inverted against it. ADR Decision 87 carries the two
	 * arms; {@code InteractionScreenSilenceNoteTest} pins the lead. It is a PROMPT-facing choice only:
	 * the record's TYPE is what every consumer keys on, so it joins no finding population.
	 *
	 * @param screened how many DISTINCT SUBSTANCES among the patient's active orders the reference
	 *        data resolved, which is the population the screen compared against each other — counted
	 *        through {@link DrugReference#substanceGroupKey()} by the caller, never as rows
	 * @return the rendered note
	 */
	private static String renderInteractionScreenNote(int screened, PairChipExtent screen) {
		return FINDING_PREFIX + "interaction screen. " + interactionScreenNoteWords(screened, screen);
	}

	/**
	 * The note's words after its prefix — what the record says and, since ADR Decision 162, what the module answers a
	 * screen that related nothing with, word for word. One method for both, so the answer cannot drop the two limits
	 * the record states (the configured floor, and that a shared drug class is not part of the screen): the model,
	 * quoting the record, dropped both on the demo.
	 */
	private static String interactionScreenNoteWords(int screened, PairChipExtent screen) {
		List<PairChipExtent.BelowFloorPair> below = screen == null || screen.getBelowFloor() == null
				? Collections.<PairChipExtent.BelowFloorPair> emptyList() : screen.getBelowFloor();
		// SUBSTANCES, said so: the count is of distinct substances, and "N of them" read back against "active
		// medications" told a clinician one co-trimoxazole prescription was two (ADR Decision 163).
		String checked = below.isEmpty()
				? SCREEN_NOTE_FINDING_LEAD + screened + " substances in them were checked against each other, and the "
						+ "reference data relates none of them at or above the configured severity level. "
				// Pairs of hers the data relates below the floor are no finding, but "No interactions were found" is false
				// of them (ADR Decision 467): the lead keeps its negative polarity, scoped to the floor, and the pairs are
				// counted, never named — the note names no drug.
				: SCREEN_NOTE_BELOW_FLOOR_LEAD + screened + " substances in them were checked against each other. The "
						+ "reference data lists " + belowFloorPairs(below) + ". ";
		return checked + "This "
				+ "check compares individual substances: relationships resting only on two drugs "
				+ "sharing a drug class are not part of it, so it is not a statement that no "
				+ "relationship exists.";
	}

	/**
	 * The screen note's facts as the module's ANSWER states them, citing the note (ADR Decision 509): <em>"No interaction at
	 * or above the configured severity level was found among the 3 substances in this patient's active medications; the
	 * data lists 3 pairs of them with no severity or mechanism on file. Drug-class
	 * relationships were not checked."</em> Decision 162 stated the note word for word because the model dropped its floor
	 * and its class limit; both are kept here, in a third of its words. The finding comes first and the count with it,
	 * as in the note, and the class limit is what keeps the answer from being read as a patient with no interactions. The
	 * cited record keeps the note's own words.
	 */
	private static String screenNoteAnswerWords(int screened, PairChipExtent screen, Map<String, Integer> herOrderRecords) {
		List<PairChipExtent.BelowFloorPair> below = screen == null || screen.getBelowFloor() == null
				? Collections.<PairChipExtent.BelowFloorPair> emptyList() : screen.getBelowFloor();
		return "No interaction at or above the configured severity level was found among the " + screened
				+ " substances in this patient's active medications"
				+ (below.isEmpty() ? ""
						: "; the data lists " + belowFloorPairs(below) + " — " + belowFloorPairsNamed(below)
								+ "." + belowFloorPairOrderMarkers(below, herOrderRecords))
				+ (below.isEmpty() ? "." : "") + " Drug-class relationships were not checked.";
	}

	/**
	 * The screen's below-floor pairs, named (ADR Decision 589): <em>"Lamivudine with Nevirapine, Lamivudine with Stavudine and
	 * Nevirapine with Stavudine"</em> — each pair's drug, and its partner by the displays of her orders it was matched
	 * against ({@code BelowFloorPair.herOrders()}), else by its label. Decision 467 counted them and never named them, and
	 * nothing a client renders named them either.
	 */
	private static String belowFloorPairsNamed(List<PairChipExtent.BelowFloorPair> below) {
		List<String> named = new ArrayList<String>(below.size());
		for (PairChipExtent.BelowFloorPair pair : below) {
			String partner = pair.herOrders().isEmpty() ? capitalised(pair.getPartner())
					: joinedAsAList(new ArrayList<String>(new LinkedHashSet<String>(pair.herOrders())));
			named.add(pair.getDrug() + " with " + partner);
		}
		return joinedAsAList(named);
	}

	/** {@code label} with its first letter upper case, as a pair's partner label opens a name in a sentence. */
	private static String capitalised(String label) {
		return label == null || label.isEmpty() ? label : Character.toUpperCase(label.charAt(0)) + label.substring(1);
	}

	/** The records of the orders on both sides of the screen's below-floor pairs, each once, ascending (ADR Decision 589). */
	private static String belowFloorPairOrderMarkers(List<PairChipExtent.BelowFloorPair> below,
			Map<String, Integer> herOrderRecords) {
		Set<Integer> numbers = new TreeSet<Integer>();
		for (PairChipExtent.BelowFloorPair pair : below) {
			for (List<String> side : Arrays.asList(pair.drugOrders(), pair.partnerOrders(), pair.herOrders())) {
				for (String display : side) {
					numbers.addAll(everyRecordOf(herOrderRecords, display == null ? null : display.trim()));
				}
			}
		}
		StringBuilder markers = new StringBuilder();
		for (Integer number : numbers) {
			markers.append(" [").append(number).append(']');
		}
		return markers.toString();
	}

	/** {@link #SCREEN_NOTE_FINDING_LEAD} where the screen related pairs of her orders below the floor (ADR Decision 467). */
	private static final String SCREEN_NOTE_BELOW_FLOOR_LEAD =
			"No interactions at or above the configured severity level were found among this patient's active medications. ";

	/**
	 * The screen's below-floor pairs, counted, in the words a below-floor answer uses for a drug's (ADR Decision 144): only
	 * a pair the data RATES is "below that level" — one rated Unknown has no rating to be below it, and "3 pairs of them
	 * only below that level, none with a severity" told the demo's clinician the data rated them lower (ADR Decision 532).
	 * So "3 pairs of them with no severity or mechanism on file" where none is rated, "2 pairs of them only below that
	 * level, rated Minor" where all are, and both counted where the data does each; the mechanism is said only where the
	 * data says of every unrated pair that none is on file.
	 */
	private static String belowFloorPairs(List<PairChipExtent.BelowFloorPair> below) {
		Set<String> ratings = new LinkedHashSet<String>();
		int unrated = 0;
		boolean noMechanism = true;
		for (PairChipExtent.BelowFloorPair pair : below) {
			String severity = DrugSafetyText.isBlank(pair.getSeverity()) ? "" : pair.getSeverity().trim();
			if (severity.isEmpty() || "unknown".equalsIgnoreCase(severity)) {
				unrated++;
				noMechanism &= Boolean.FALSE.equals(pair.mechanismOnFile());
			} else {
				ratings.add(severity);
			}
		}
		int rated = below.size() - unrated;
		String ratedWords = "only below that level, rated " + joinedAsAList(new ArrayList<String>(ratings));
		String unratedWords = "with no severity" + (noMechanism ? " or mechanism" : "") + " on file";
		String counted = below.size() == 1 ? "one pair of them" : below.size() + " pairs of them";
		if (unrated == 0) {
			return counted + " " + ratedWords;
		}
		if (rated == 0) {
			return counted + " " + unratedWords;
		}
		return counted + ": " + (rated == 1 ? "one" : String.valueOf(rated)) + " " + ratedWords + ", and "
				+ (unrated == 1 ? "one" : String.valueOf(unrated)) + " " + unratedWords;
	}

	/**
	 * The bridge clause of one finding, or the empty string — {@link #FINDING_CHART_ORDER_LEAD}
	 * followed by one {@code "<Substance> from <order display>"} item per attribution, each carrying
	 * the number of the record its order is where the caller resolved one,
	 * {@code "; "}-joined and closed with a full stop (issues #349, #379).
	 *
	 * <p>Rendered here and decided in {@code DrugSafetyValidator.chartOrderBridges}, which is where
	 * both the scoping argument and the silence test live. This method adds no rule about WHICH
	 * attributions may be printed: an empty list renders nothing, and every list it is handed is one
	 * the validator already decided may be printed. That division is the same one
	 * {@link #FINDING_UNCORROBORATED_MATCH} has — the words are the injector's, the answer is the
	 * validator's — and it is what stops a second copy of the conditions appearing on the render side.
	 *
	 * <p><b>The number is ADDITIVE and suppresses nothing</b> (issue #379). It is the injector's own
	 * answer rather than the validator's, and necessarily so: the validator runs before any record is
	 * numbered. Every bridge the validator admitted still renders; an attribution
	 * {@link #orderRecordNumbers} could not resolve renders as it did before that issue, so the
	 * absence of a number is silence and never a refusal to state the attribution.
	 *
	 * <p><b>That is also what the {@code chartsearchai.drugSafety.citeOrderRecords} gate rests on.</b>
	 * An install with the flag off is handed an empty map, so every item takes the very path an
	 * unresolvable attribution already took and no second rendering branch exists for the two states to
	 * drift between. ADR Decision 77 says why the flag ships off;
	 * {@code InteractionFindingChartOrderBridgeTest.aStockInstallStatesNoRecordNumberAtAll} is the
	 * case that separates the two states over one arrangement.
	 *
	 * <p>The items carry {@link SafetyWarning.ChartOrderBridge#toString()}'s own spelling rather than a
	 * second format string, so the pair a debug dump prints and the pair a model reads cannot differ;
	 * the number is appended to it rather than interpolated into it, which is why that method — whose
	 * two fields are issue #347's wire contract — did not have to change.
	 */
	private static String chartOrderClause(SafetyWarning finding,
			Map<String, Integer> orderRecordNumbers) {
		List<SafetyWarning.ChartOrderBridge> bridges = finding.chartOrderBridges();
		if (bridges.isEmpty()) {
			return "";
		}
		List<String> items = new ArrayList<String>(bridges.size());
		for (SafetyWarning.ChartOrderBridge bridge : bridges) {
			Integer number = orderRecordNumbers.get(bridge.getOrderDisplay());
			items.add(number == null ? bridge.toString() : bridge.toString() + " [" + number + "]");
		}
		// The lead ENDS a sentence, so the first item opens one, and its substance is the chip's partner name — which
		// can be the knowledge base's lower-case token ("trimethoprim from Cotrimoxazole 960mg"). Its first letter is
		// raised there and nowhere else: the item's name is the chip's, mid-sentence, and stays as the chip prints it.
		String first = items.get(0);
		items.set(0, Character.toUpperCase(first.charAt(0)) + first.substring(1));
		StringBuilder clause = new StringBuilder();
		appendSection(clause, FINDING_CHART_ORDER_LEAD, items);
		return clause.toString();
	}

	/**
	 * The strength clause for one finding. Every finding that reaches the model states one, and that
	 * is the invariant rather than a convenience (#283).
	 *
	 * <p><b>Silence is not a third answer, and it was measured to be the wrong one.</b> The first cut
	 * of #283 scoped the clause to INTERACTION findings, on the reasoning that a recorded allergy to
	 * the drug asked about licenses withholding without needing to say so. It does not, because the
	 * same change made the prompt's evidence-against claim CONDITIONAL on the finding saying it: the
	 * addressed-safety branch now offers a withholding branch and a caution branch, and a finding
	 * matching neither antecedent falls through to whichever the model reaches for. Measured on the
	 * standalone against {@code main} @ b0cfe545, one Severe recorded Aspirin allergy, one NSAID
	 * cross-reactivity chip and no interaction finding: <em>"No — ibuprofen should not be taken"</em>
	 * became <em>"Ibuprofen can be given, with one caution"</em>, 3 of 3, on the caution
	 * demonstration's own wording. The chip was identical on both sides; only the answer's call moved.
	 * So a contraindication states a WITHHOLDING-class clause and never a caution: {@link
	 * #STRENGTH_WITHHOLD}, or since issue #348 {@link #STRENGTH_CHANGE_CURRENT_MEDICATION} where the
	 * referent is a current medication. The record says so, per {@link DrugSafetyValidator#licensesWithholding(SafetyWarning)}.
	 *
	 * <p><b>A new type may not reach this renderer silently.</b> An OVERDOSE finding cannot arrive
	 * today — {@link #preAnswerFindings} validates with an EMPTY answer and the dose arm parses a
	 * stated dose out of the answer, so the arm cannot fire before there is one — and it wants neither
	 * clause as written, being a reason to change the DOSE, which withholding overstates and a caution
	 * understates. It therefore falls to the empty default here, and that default is now a defect
	 * waiting on a caller rather than a safe fallback: whoever renders findings after an answer exists
	 * must give the type its own clause in the same change.
	 *
	 * <p><b>What guards that, and what does not.</b> The PREMISE is pinned:
	 * {@code SafetyFindingSeverityStrengthChartTest
	 * .theTypeThatStatesNeitherClauseCannotReachTheRendererBeforeThereIsAnAnswer} drives an arrangement
	 * that DOES raise an overdose warning through the real {@code validate} given an answer, and asserts
	 * the pre-answer path raises none — so it reddens the moment the dose arm becomes reachable from
	 * here. The CONCLUSION is not, and this javadoc claimed it was until review read the case:
	 * {@code everyInjectedFindingStatesExactlyOneStrengthClause} iterates the findings ONE fixed arrangement
	 * produced, no arrangement of {@link #injectRecords} produces an overdose finding, so it can never
	 * observe the type it was named as the guard for. Measured by mutation rather than argued: with
	 * {@link #preAnswerFindings} validating against a stated dose instead of the empty string, the
	 * premise case reddens and names the record that would reach the model ("The stated Amoxicillin
	 * dose ~4000 mg/day exceeds …", no clause on it) while
	 * {@code everyInjectedFindingStatesExactlyOneStrengthClause} stays green. A caller that renders findings
	 * after an answer exists is a new path neither case runs; it writes its own clause with no test to lean on.
	 *
	 * <p>The interaction split is {@link DrugSafetyValidator#licensesWithholding(SafetyWarning)},
	 * never a local reading of the rating, and never {@code ratingLicensesWithholding} underneath it:
	 * unrated is not low-rated, and a FOLDED finding asserts an unrated class relationship its rating
	 * does not cover — two halves a second copy would get wrong in opposite directions.
	 *
	 * <p><b>The clause is a statement about the FINDING's strength, not an instruction about a
	 * prescribing action</b> — and it names an ACT, which is where issue #348 found the strength axis
	 * insufficient. The two ORDER-DRIVEN arms have no proposal: the screening arm (#113) relates a
	 * pair both of whose drugs are the patient's own active orders, and the allergy-and-condition join
	 * (#143) checks a drug she is already taking. "Withhold it" was read there as a reason to stop
	 * rather than a reason not to start, and that reading was recorded here as sufficient. It is not:
	 * on a chart of TWO active orders the answer came back <em>"No — Salicylic acid should not be
	 * given: it interacts with active order Methotrexate, a Major problem"</em> — a prescribing refusal
	 * about a drug she is on, on a question that proposed nothing.
	 *
	 * <p><b>What ADR Decision 37 measured, and the scope its sentence was missing.</b> It reported the
	 * screening answer unchanged by the clause: <em>"Yes, there are several drug interactions
	 * recorded: …"</em>, 3/3. That arrangement is a SEVERAL-finding screen, and the reading holds
	 * there — with a set of findings the model falls back on the yes/no rule. #348's is a
	 * ONE-finding screen, which that measurement never covered, and there the clause is the only
	 * instruction the record carries. So the sentence was not wrong; its scope was unstated.
	 *
	 * <p>Hence the REFERENT axis, orthogonal to the strength axis: the two order-driven arms state
	 * {@link #STRENGTH_CHANGE_CURRENT_MEDICATION} or {@link #STRENGTH_CAUTION_CURRENT_MEDICATION},
	 * which license exactly what their proposal counterparts do. Every clause here still states a
	 * strength and none is a caution where the other pair withholds, so the strength half of this
	 * javadoc is untouched. Whether a finding is about a current medication is
	 * {@link SafetyWarning#isAboutACurrentMedication()}, established by the arm; it is never a reading
	 * of the detail. Neither is this module telling a clinician what to do, which is the line
	 * {@code DrugSafetyValidator}'s class javadoc draws.
	 *
	 * <p>Since issue #472 a third pair, {@link #STRENGTH_WITHHOLD_ENDED_ORDER} and
	 * {@link #STRENGTH_CAUTION_ENDED_ORDER}, for a finding about a drug the chart records only as an
	 * order no longer in force — {@link SafetyWarning#isAboutAnEndedOrder()}, set by the drug-in-play
	 * and question-pair arms and exclusive with the current-medication referent. Same strengths again;
	 * ADR Decision 110.
	 */
	/**
	 * {@link #strengthClause} as the module's own answer reads it: the ended-order pair read as the strength it carries
	 * (ADR Decision 321). That pair names the referent a question proposing nothing lacks — "should it be proposed
	 * again" — for the MODEL's prose; the module's lines state no clause, its lead decides the call, and the statement
	 * that the chart records the drug only as an ended order is appended to its answer as to the model's
	 * ({@code EndedOrderStatement}). A proposal never carries the pair, the validator keeping its drug a proposal.
	 */
	private static String moduleClause(SafetyWarning finding) {
		String clause = strengthClause(finding);
		return STRENGTH_WITHHOLD_ENDED_ORDER.equals(clause) ? STRENGTH_WITHHOLD
				: STRENGTH_CAUTION_ENDED_ORDER.equals(clause) ? STRENGTH_CAUTION : clause;
	}

	private static String strengthClause(SafetyWarning finding) {
		// The REFERENT axis, asked first because it is orthogonal to the strength axis below and
		// because reading them the other way round is how a branch gets missed: every clause the
		// method can return states one of the two strengths, and which PAIR it draws from is decided
		// here (issue #348).
		// Since issue #472 there are THREE referents, and SafetyWarning keeps the two non-proposal ones
		// exclusive, so the order these are asked in decides nothing.
		boolean current = finding.isAboutACurrentMedication();
		boolean ended = finding.isAboutAnEndedOrder();
		// A condition-mediated finding takes the interaction split: licensesWithholding decides it, and
		// answers a caution for that type (ADR Decision 111), so the clause is never assumed here.
		if (SafetyWarning.TYPE_INTERACTION.equals(finding.getType())
				|| SafetyWarning.TYPE_CONDITION_MEDIATED.equals(finding.getType())) {
			if (DrugSafetyValidator.licensesWithholding(finding)) {
				return current ? STRENGTH_CHANGE_CURRENT_MEDICATION
						: ended ? STRENGTH_WITHHOLD_ENDED_ORDER : STRENGTH_WITHHOLD;
			}
			return current ? STRENGTH_CAUTION_CURRENT_MEDICATION
					: ended ? STRENGTH_CAUTION_ENDED_ORDER : STRENGTH_CAUTION;
		}
		if (SafetyWarning.TYPE_CONTRAINDICATION.equals(finding.getType())) {
			// A contraindication is never a caution — ADR Decision 37 measured the alternative — so the
			// referent is the only thing left to decide.
			return current ? STRENGTH_CHANGE_CURRENT_MEDICATION
					: ended ? STRENGTH_WITHHOLD_ENDED_ORDER : STRENGTH_WITHHOLD;
		}
		return "";
	}

	/**
	 * The entry's interaction notes, in three segments (see {@link #renderTier}): the partners this
	 * patient is actually on whose rules the severity floor admits, most severe of those first (see
	 * {@link #SEVERITY_DESCENDING}); then the partners she is on whose rules it filtered; then the rest
	 * in dataset order — EXCEPT that where the first two segments are both empty the third is ordered
	 * most severe first as well (issue #355; see the sort below for why the exception is conditional).
	 * Only the first segment is PROMOTED — {@code promotedCount} counts it and
	 * nothing else — and the two behind it are the dataset tail {@code render} walks in order.
	 *
	 * <p>This ordering is what makes the {@link #MAX_INTERACTION_RENDER_CHARS} cut meaningful.
	 * Rendering in dataset order let the dataset's own sequence decide which partners a clinician's
	 * model could cite: in the full DDInter KB, Clarithromycin carries 898 partners with Simvastatin
	 * (Major) at index 324, so a patient on simvastatin asking about clarithromycin got a record
	 * naming ivosidenib, kanamycin and ketoprofen — none of which they take — and the one
	 * interaction that concerned them was truncated 300 entries earlier. The model then recited
	 * what it could see. {@link DrugSafetyValidator} was unaffected throughout, because it reads
	 * every interaction off the entry and never consults this text, so the chip named simvastatin
	 * while the prose named ivosidenib: the two disagreed by construction.
	 *
	 * <p>Relevance uses {@link PatientClinicalContext#hasActiveDrug} — deliberately the same
	 * predicate {@link DrugSafetyValidator} uses to decide an interaction concerns this patient (see
	 * {@link #renderTier}, which is that predicate and the severity floor together, applied both here
	 * and inside the collapse below) — so a partner that raises a DRUG-IN-PLAY chip is exactly a
	 * partner PROMOTED here, and which partners the promoted segment names cannot drift from the chips.
	 *
	 * <p><b>Read that as a claim about the promoted segment and not about the record's lead, which
	 * since issue #357 they are no longer the same sentence.</b> A rule the floor filtered about a drug
	 * the chart DOES name now heads the tail, so where nothing is promoted the record's first note is a
	 * partner no chip stands behind. That is not the divergence this ordering exists to remove: the
	 * chips and this text still agree about which rules COUNT, because promotion still resolves the
	 * floor through {@link DrugSafetyValidator#configuredSeverityFloor} and nothing below re-decides it.
	 * What changed is only where a rule they already agree to be sub-floor sits among the rules about
	 * drugs the chart says nothing about at all.
	 *
	 * <p>Which is a claim about the SET, and since issue #297 about the NAME again. Issue #292 let a
	 * folded chip name the partner by the class arm's ladder while the note below kept
	 * {@code DrugSafetyValidator.partnerLabel}, so for such a partner the chip and this record called one
	 * active order two things — the trade ADR Decision 39 recorded and deferred because this text is
	 * PROMPT text. It is closed by {@link #reconciledPartnerNoteName}, which takes the name off the chip that
	 * decided it rather than re-deriving it: the two surfaces name one SUBSTANCE, each in its own
	 * vocabulary, since this record's prose may not carry {@code DrugReference.displayLabel()}. Where the
	 * reconciliation refuses or reaches no co-medication, this note is {@code partnerLabel} again
	 * exactly as before.
	 *
	 * <p><b>Since issue #339 that reconciliation is asked of every rule chip and not only of a folded
	 * one, and one thing this text used to say about it no longer holds.</b> It said the prompt's name
	 * union for a partner cannot GROW, on the ground that the folded chip's CLASS sentence already
	 * carried the ladder's name. An unfolded chip has no class sentence, so for a rule-only partner the
	 * ladder's name was not previously in the prompt at all and the rule's own token can be replaced
	 * outright — ADR Decision 39 measured 2,406 of 513,026 gate-satisfying rules whose handed-out label
	 * does not contain the token. What DOES still hold is the weaker and load-bearing half: this note's
	 * name is always a name the same prompt carries, because the chip that decided it reaches the
	 * prompt verbatim through {@link #renderFinding} and the note's {@code getName()} is a word of that
	 * chip's label. So the two surfaces cannot disagree, which is what issue #297 is about.
	 *
	 * <p>Scoped to that arm deliberately, and the scope is the correction
	 * {@code DrugSafetyValidator.addQuestionPairInteractions} asks for: across the whole chip set the
	 * correspondence does not hold, because a question-PAIR chip names two drugs the question named
	 * and neither need be an active order, so its partner is promoted nowhere. That does not reopen
	 * the chip-versus-prose split this ordering exists to close — since issue #110 every chip is also
	 * injected as its own numbered, citable record, carrying the chip's detail verbatim and the
	 * strength clause after it ({@code preAnswerFindings} → {@link #renderFinding}, #283), so a pair
	 * finding is grounded by that record rather than by these notes, and the promoted-note budget is
	 * untouched by it. Verbatim across passes too, not only within one: {@link #renderFinding} renders
	 * the chip the PRE-ANSWER pass raised, and between issue #236 and issue #238 the question-pair
	 * arm's subject was folded over a group the answer widens, so that record and the chip beside the
	 * answer could name one substance two ways — {@code DrugSafetyValidator.SubstanceSubjects} and ADR
	 * Decision 49 are where that residue and its measurement live. Issue #238 (ADR Decision 53) closed
	 * it: the arm's subject now comes from the naming group every question drug is already in, so the
	 * answer cannot move it. Said here as well as in the paragraph this one is paired with
	 * ({@code DrugSafetyValidator.addQuestionPairInteractions}), because the two came apart once already
	 * when only one of them was reworded.
	 *
	 * <p>That correspondence is per PARTNER, and since issue #174 site 2 this method renders one note
	 * per partner rather than one per ROW — the same collapse
	 * {@code DrugSafetyValidator.bestRulePerPartner} has made for the chips since issue #115, keyed
	 * on {@link DrugSafetyValidator#partnerLabel} case-folded — that method's own fallback key, for
	 * the reasons {@link #onePerPartner} sets out — and reaching the same survivor: the row the
	 * patient is on, then {@link DrugSafetyValidator#outranksOnRule} (most severe, then the longer
	 * note). Before it, a patient on one dexamethasone order got one Major chip beside a record reading
	 * "dexamethasone (Major …); dexamethasone (Moderate …); dexamethasone (Moderate …)" — a model
	 * answering from the record could name a severity the chip deliberately discarded, and from the
	 * more quotable half, since in that measured case the discarded Moderate note is 659 characters
	 * against the surviving Major row's 326 (re-measured 2026-08-07 through the real parser over both
	 * the fixture slice and the shipped KB, which agree).
	 *
	 * <p>Measured over the shipped 19 MB KB (2026-08-07; re-measure before relying on the figures):
	 * 1876 of its 2283 entries carried at least one repeated partner and 19,316 of the 590,312
	 * expanded rows were surplus, {@code Ozanimod} carrying the largest single surplus at 49. The cost
	 * of carrying them was not only tidiness: {@code render}'s two patient-specific segments deliberately
	 * override {@link #MAX_INTERACTION_RENDER_CHARS} so that a partner the patient is on is never
	 * invisible, so a partner filed under three rows spent three notes of budget the budget could not
	 * claw back.
	 *
	 * <p>The route vocabulary that is the data-side half of #115 is still missing, and this collapse
	 * does not need it: it decides which of several rows about ONE partner to SHOW, exactly as the
	 * chip decides which to raise, and neither has to know which variant the order is. What still
	 * waits on that vocabulary is stating a variant-specific severity at all.
	 *
	 * <p>Since issue #163 there is one more way they can differ, in the opposite direction, and it is
	 * stated here rather than left to be discovered: {@link #matchingEntries} now injects ONE record per
	 * substance, so this method sees only that substance's canonical row, while
	 * {@code DrugSafetyValidator.bestRulePerPartner} reads every row of it (issue #162). A partner whose
	 * rule sits only on a sibling row therefore raises a chip that this text does not name. What covers
	 * it is issue #110 rather than this method: that chip is itself injected as a citable
	 * safety-finding record carrying the rule's mechanism note verbatim ({@link #renderFinding}), which
	 * is the same mechanism a pair chip's grounding already relies on. See {@code collect} for the
	 * measured size of the residue.
	 *
	 * <p>Ordering alone is not sufficient, which is why {@code render} also overrides the budget for
	 * this segment: two above-floor partners can exceed {@link #MAX_INTERACTION_RENDER_CHARS}
	 * between them (measured on the 16-drug DDInter excerpt: methotrexate 783 + aspirin 809 against a 1500
	 * budget), and dropping the second reinstates exactly the chip-versus-prose split described
	 * above for the polypharmacy case. So the cap becomes a soft budget with a bounded overshoot
	 * rather than a hard ceiling — bounded by the patient's own active-drug count, not the dataset's
	 * breadth, and paid in the compact {@code name (Severity)} form rather than in full notes.
	 *
	 * @param context may be null (nothing to prioritise by) — nothing is then promoted, so the whole
	 *        section is the tail and is ordered most severe first (issue #355)
	 * @param orderEntries the reference entries the patient's active orders resolve to, which
	 *        {@link #onePerPartner} keys a promoted partner on (issue #190 item 2); an empty list falls
	 *        the grouping back to the label alone, as it was before that issue
	 * @param findings this injection's pre-answer chips, from which {@link #reconciledPartnerNoteName} takes
	 *        the name a rule chip gave a partner (issue #297; since #339 a chip that folded or not);
	 *        null or empty leaves every note on
	 *        {@code DrugSafetyValidator.partnerLabel}, which is what the {@code drugSafety} toggles being
	 *        off produces and what every note-text case in the suite runs on
	 */
	static OrderedInteractions orderedInteractionNotes(DrugReference ref, PatientClinicalContext context,
			List<DrugReference> orderEntries, List<SafetyWarning> findings) {
		List<InteractionNote> promoted = new ArrayList<InteractionNote>();
		List<InteractionNote> namedByTheChart = new ArrayList<InteractionNote>();
		List<InteractionNote> rest = new ArrayList<InteractionNote>();
		// Promotion honours the SAME severity floor the chips do (issue #84). Measured on the 3.7.1
		// standalone (2026-07-30): promoting on relevance alone surfaced DDInter's Unknown-severity
		// rows — which carry no mechanism text and which the floor deliberately suppresses from
		// chips — into the front of the prompt, and the model then answered from them. Two probe
		// cells that correctly abstained on the baseline started reporting "an Unknown severity
		// interaction between Erythromycin and Lisinopril", i.e. the render path was bypassing a
		// safety decision the chip path enforces.
		//
		// That measurement stands and PROMOTION is still exactly what it was: a sub-floor rule takes
		// no place in segment 1, no share of the budget override, and no chip.
		//
		// Say plainly what that does NOT cover, because the probe varied exactly the thing the three
		// clauses above leave out. Its finding was about POSITION — such a row reaching "the front of
		// the prompt", and the model then answering from it — and the front of the record is precisely
		// where this change puts one whenever nothing clears the floor. So the containment is over what
		// promotion buys and not over where the sentence lands, and the position half is UNMEASURED
		// here: no test in this repo can settle it, because it is a fact about the model. Issue #357
		// asks for it on a live reproduction and its acceptance criterion is that the answer name one
		// of these partners, so it is the requested outcome rather than the regression — but a
		// maintainer reordering this tail should re-run the two probe cells rather than read the #84
		// measurement as still bounding this path. What issue #357
		// re-decided, on its own live reproduction, is the SECOND thing the two-bucket partition was
		// deciding by accident — where such a rule then sits among the drugs the chart does not name
		// at all. It sat among them in dataset order, so on a real regimen the module rendered
		// "ketotifen (Unknown severity interaction (DDinter 2.0; no mechanism description on file).)"
		// about a drug the patient was not on while withholding the identical sentence about the
		// three she was. Relevance and rating are two questions; asking only the second is what made
		// the answer to the first arbitrary.
		//
		// Issue #355 orders the LAST of the three segments most severe first where the two ahead of it
		// are empty, which is a third thing the two-bucket partition was deciding by accident. That
		// ordering is not promotion either: an Unknown rating ranks LAST under severityPriority, so a
		// sub-floor row of a drug the chart does not name is further from the front of the record than
		// dataset position put it, not nearer. It does not reach the arrangement the paragraph above
		// describes, because a rule in `namedByTheChart` makes that segment non-empty and the sort
		// below is then not applied at all.
		int floor = DrugSafetyValidator.configuredSeverityFloor();
		for (DrugReference.Interaction i : onePerPartner(ref, context, floor, orderEntries)) {
			String label = reconciledPartnerNoteName(findings, context, i);
			String note = DrugSafetyText.firstNonBlank(i.getNote());
			// Kept identical to the previous rendering: a labelless rule still contributes its bare
			// note, and a null/blank pair contributes nothing (addIfPresent drops it) — the dataset
			// is operator-editable and must degrade, never throw or emit a literal "null".
			String rendered = label != null ? (note != null ? label + " (" + note + ")" : label) : note;
			if (DrugSafetyText.isBlank(rendered)) {
				continue;
			}
			// Trim before the length comparison below, not after: comparing untrimmed and storing
			// trimmed lets a row whose note carries trailing whitespace still end up with a "compact"
			// form longer than the full one, which is the single thing that comparison exists to rule
			// out.
			rendered = rendered.trim();
			// The compact form exists so a relevant partner is never invisible when its full note
			// does not fit the budget (see render()). Severity is kept because it is the one thing a
			// clinician needs when the mechanism prose has to go; a labelless rule has nothing
			// shorter to fall back to, so it keeps its full text.
			//
			// It has TWO further consumers, and in the common case they are the primary ones. The last
			// segment renders the dataset tail compact unconditionally — one partner where anything
			// patient-specific was shown, with budget still to spare (issue #117 — mechanism prose about
			// a drug the patient is not on is what the model recited), and up to
			// MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC where nothing was (issue #355); and since
			// issue #357 the segment before it renders every member but its first compact, however much
			// budget is left. So do not assume reaching this form means the budget ran out: it also
			// means "breadth is all this partner is here for", and "the source's sentence about this
			// partner has already been stated once".
			String severity = DrugSafetyText.firstNonBlank(i.getSeverity());
			String compact = (label == null ? rendered
					: (severity != null ? label + " (" + severity + ")" : label)).trim();
			// A row carrying a severity but no mechanism text renders full as just the label, which
			// the severity-bearing short form would then be LONGER than — a "compact" that costs
			// more than what it replaces. Fall back to the full text in that case so the name stays
			// true and the substitution can never grow the piece.
			if (compact.length() >= rendered.length()) {
				compact = rendered;
			}
			InteractionNote entry = new InteractionNote(rendered, compact, i);
			int tier = renderTier(i, context, floor);
			(tier == TIER_PROMOTED ? promoted : tier == TIER_NAMED_BY_THE_CHART ? namedByTheChart : rest)
					.add(entry);
		}
		// Within the promoted segment, severity — not dataset position — decides who keeps their
		// mechanism prose when the budget can only afford one full note (see render). Measured on the
		// 16-drug DDInter excerpt: a patient on lisinopril (Moderate x ibuprofen, 910 chars) and aspirin
		// (MAJOR, 809) exceeded the budget, and because lisinopril sits earlier in the dataset it
		// took the full note while the Major interaction was abbreviated to "aspirin (Major)". Both
		// severities stayed visible, so nothing was silently dropped — but the actionable half went
		// to the less dangerous interaction, decided by dataset accident. Stable, so equal severities
		// keep dataset order.
		Collections.sort(promoted, SEVERITY_DESCENDING);
		int promotedCount = promoted.size();
		// `promoted` becomes the whole ordered list from here — the count above is what keeps the
		// PROMOTED segment distinguishable to render(), and it deliberately does not move, so nothing
		// below changes which rules render() treats as segment 1.
		//
		// The dataset tail is what the two lists below are, in the order render() walks it: the rules
		// naming a drug the chart records, then the rules naming drugs it does not.
		//
		// `namedByTheChart` is not sorted on severity, and at the shipped floor that is not a choice —
		// an UNRATED rule is exempt from the floor rather than below it
		// (DrugSafetyValidator.clearsSeverityFloor), so the only rating a rule in it can carry there is
		// Unknown and a sort over it has nothing to order. Under a raised floor the list can hold
		// several ratings and keeps dataset order among them, which is what the tail has always done —
		// and that is the only arrangement in which the absence of a sort here is observable at all,
		// which is why
		// InjectedInteractionRelevanceOrderContextTest.theFilteredSegmentKeepsDatasetOrderRatherThanReSortingOnSeverity
		// raises the floor to pin it. Adding the sort was green against the whole suite before it.
		int chartNamedCount = namedByTheChart.size();
		// Built before the tail is appended so that this method and render() ask ONE accessor whether
		// anything patient-specific was shown, rather than each doing the same arithmetic over the same
		// two fields (review round 7 of issue #355). `ordered` is this very list, which the two addAll
		// calls below fill in place; the two counts it is given are already final.
		OrderedInteractions result = new OrderedInteractions(promoted, promotedCount, chartNamedCount);
		if (result.nothingPatientSpecific()) {
			// Issue #355 — the same accessor render()'s capped branch gates on, so the segment this
			// sorts is the whole of what that branch renders. The same decision the sort above makes for
			// the promoted segment, made in the tail for the same measured reason, and reachable only
			// once render() caps how many tail partners it names. Re-measured 2026-09-02 by driving the
			// real injectRecords over the bundled excerpt on origin/main at 85da86fb, for a patient on no
			// active order asking about Lisinopril: the record named the first SEVEN of the entry's 15
			// collapsed partners in dataset order (withheldInteractions 8), and reading that same
			// iteration order off orderedInteractionNotes there, the first five are metformin (Moderate),
			// methotrexate (Moderate), esomeprazole (Unknown), sertraline (Unknown) and simvastatin
			// (Unknown) while the entry's only MAJOR partner, spironolactone, sits at index 5. Capping in
			// dataset order would evict it — dataset accident deciding which partner keeps the room,
			// which is exactly what SEVERITY_DESCENDING exists to stop. With the sort, and re-measured
			// 2026-09-02 on this head over the same excerpt, patient and question, the same record is
			// 167 characters with withheldInteractions 10 and leads with spironolactone (Major) — a
			// RECORD length, like the seven-partner figure above it, and not the 124 characters of its
			// Interactions: section alone, which is what an earlier wording of this line quoted under
			// the word "record".
			//
			// CONDITIONAL, and not because one rule would be untidy: with anything patient-specific
			// shown, render() names ONE tail representative — in its own section under DATASET_TAIL_LEAD
			// since issue #564, which moved WHERE it renders and not which partner it is — and which
			// partner that is is pinned in three places
			// (DrugReferenceInjectorTest.promotingThePatientsPartnerStillRendersSomeOfTheDatasetTail,
			// InjectedInteractionNoteCollapseTest.aSinglePartnerRecordIsUnchanged byte for byte, and
			// DrugSafetyValidatorEchoScopingChartTest's premise that a non-patient partner is recitable out
			// of the cited record). Reordering that representative is a change issue #355 does not
			// ask for. The residue is stated rather than closed: where anything patient-specific IS
			// shown, the one tail representative is still whichever partner the dataset listed first.
			//
			// Drop the condition and read the failures rather than trusting a list of them.
			Collections.sort(rest, SEVERITY_DESCENDING);
		}
		promoted.addAll(namedByTheChart);
		promoted.addAll(rest);
		return result;
	}

	/**
	 * @return the name this record's interaction note must call {@code rule}'s partner by: the name the
	 *         chip about that same rule gave it where the reconciliation answered — a FOLDED chip until
	 *         issue #339 and any rule chip since
	 *         ({@link DrugSafetyValidator#partnerLabel}'s counterpart in this record's own vocabulary),
	 *         else {@code partnerLabel} itself — which is what this list has always printed.
	 *
	 *         <p><b>Issue #297.</b> Since issue #292 a folded chip can name an active order by the class
	 *         arm's ladder, and that chip reaches the prompt verbatim as a citable
	 *         {@code safety_finding} ({@link #renderFinding}) — while this note kept the rule's own
	 *         token. So one prompt carried one prescription under two names, the property
	 *         drugsafety's {@code CLAUDE.md} states {@code partnerLabel} exists to hold.
	 *
	 *         <p><b>Read off the findings this injection already holds, never re-derived.</b>
	 *         {@link #injectRecords} runs the whole fold once through {@link #preAnswerFindings}; asking
	 *         {@link DrugSafetyValidator} to walk {@code classRelationships} a second time so the two
	 *         answers could be compared is the two-resolutions-that-agree shape issue #151 forbids, and
	 *         that failure was silent and one-directional. It also makes the scope right for free: a
	 *         name can only come from a chip that was actually raised AND injected in this same
	 *         response — so every name this NOTE can newly carry is one the {@code safety_finding}
	 *         beside it already contains. That is the half of the union bound that survives issue #339;
	 *         the wider reading, that the prompt's name union for the partner cannot GROW at all, does
	 *         not, because the chip's own name moved for rule-only partners (see the paragraph on that
	 *         issue above, and ADR Decision 63). An
	 *         ORDER-DRIVEN record, which no interaction chip stands behind (see {@code collect}), is
	 *         therefore untouched rather than renamed after a chip that does not exist.
	 *
	 *         <p>The rule-identity condition is {@link SafetyWarning#reconciledPartnerNoteName}'s own,
	 *         asked there rather than here: this record collapses to one note per partner over ONE row
	 *         ({@link #onePerPartner}) while the chip chose across every row of the substance
	 *         ({@code DrugSafetyValidator.bestRulePerPartner}), so the two can elect different rules for
	 *         one partner and the answer there is then null. Falling back leaves the note exactly where
	 *         it was, which is what makes this change able only to remove a divergence and never to
	 *         create one.
	 *
	 *         <p><b>Issue #339 widened what that costs on the flattened shape, and the guard below is
	 *         kept anyway.</b> The reconciliation now answers for every rule chip, so on a context
	 *         carrying only the flattened code set an UNFOLDED chip can be reconciled while this note
	 *         is not — measured through the real {@code validate} over the pinned excerpt, a chart
	 *         carrying {@code Warfarin} and {@code B01AA03} and no per-order list chips
	 *         {@code interacts with active order Warfarin} beside a note reading {@code warfarin}.
	 *         Before #339 that pair agreed, both being {@code partnerLabel}. It is the residue issue
	 *         #297 already accepted for a FOLDED chip on that same shape, reaching further; the two
	 *         surfaces still name one SUBSTANCE, which is what this record's own vocabulary paragraph
	 *         above says they share. Closing it means dropping the condition below, which is what makes
	 *         the RECORD key-dependent — the thing
	 *         {@code OrderDrivenInjectionResolutionTest.oneOrderInjectsOneRecordSetWhicheverWayItResolves}
	 *         forbids — so the trade is unchanged by #339 and is recorded rather than taken.
	 *
	 *         <p><b>And only where the context carries per-order structure</b>, which is every context
	 *         {@link PatientClinicalContextBuilder} builds for a real patient. On the flattened shape of
	 *         issue #118 the class arm's own reach is key-dependent — {@code orderPartners} reads the
	 *         FLATTENED set for its code rung and the per-order list for its name rung, so the same
	 *         prescription folds when a dictionary published its ATC code and does not when it published
	 *         only its name. That asymmetry is pinned as current behaviour by
	 *         {@code DuplicateInteractionChipTest.aRuleOnlyPairIsWordedExactlyAsBefore} ("no ATC mapping,
	 *         so the class arm has nothing to say") and forbidden from reaching the PROMPT by
	 *         {@code OrderDrivenInjectionResolutionTest.oneOrderInjectsOneRecordSetWhicheverWayItResolves}
	 *         ("the prompt behind those chips cannot depend on which key the dictionary carried"). The
	 *         two together say the chip may be key-dependent on that shape and the injected records may
	 *         not, so this gate is what keeps the record out of it. Closing the asymmetry itself was
	 *         attempted and abandoned in the same change: a name rung over the flattened set reddens the
	 *         first of those two tests, because it makes the class arm speak where that test says it must
	 *         not. Issue #228 already made the ORDER-carrying shape key-symmetric, which is why the gate
	 *         costs production nothing.
	 *
	 *         <p><b>The fallback below and the fold's own answer for its non-entry rungs are one method,
	 *         not two spellings.</b> {@code DrugSafetyValidator.reconciledPartnerName} hands the note
	 *         {@code partnerLabel(rule)} on its NON-entry rungs — the rungs where no dataset name has
	 *         been PROVED to be this rule's, which is not the same as the dataset having none for the
	 *         partner — and that is verbatim what this method returns when it finds nothing, so a rule
	 *         reconciled on those rungs and a rule not reconciled at all print the same string BECAUSE
	 *         both call {@code partnerLabel}, which is what that method exists to be. Keep it that way:
	 *         if this fallback ever became something else, those rungs would keep the old string while
	 *         every unreconciled partner took the new one, and one prescription would be named two ways
	 *         inside one interaction list — issue #297 reopened a rung along.
	 *
	 *         <p><b>An ORDER-DRIVEN record's notes are outside all of this, and issue #339 widened what
	 *         that costs.</b> Such a record is injected because a drug is an active order, with no
	 *         interaction chip behind it (see {@code collect}), and it renders its OWN entry's rules —
	 *         {@code Interaction} objects no chip carries — so the identity test above never matches and
	 *         every one of its notes falls back to {@code partnerLabel}. That was harmless while an
	 *         unfolded chip printed {@code partnerLabel} too; since #339 it does not, so one prompt can
	 *         carry one prescription under two names across two records. Measured through the real
	 *         {@code injectRecords} over the pinned excerpt, a patient on Warfarin, Acetylsalicylic acid
	 *         and Digoxin asked {@code "Can I give her ibuprofen?"}: the in-play {@code Ibuprofen} record
	 *         lists {@code Warfarin}, the order-driven {@code Acetylsalicylic acid} record lists
	 *         {@code warfarin}, and before #339 both read {@code warfarin}. <b>It is not a corner, which
	 *         one example reads as</b> — measured at review round 9 over 200 synthetic arrangements
	 *         of the shipped knowledge base driven through the real {@code injectRecords} (the first 200
	 *         entries publishing two interaction tokens that resolve to another substance, each charted
	 *         as up to three of those partners as active orders): one prompt names one substance two ways
	 *         in 20 of them, against 2 of 200 at the merge base. None of them is a false claim. ADR
	 *         Decision 63's trade-off bullet carries the arrangement, the split by shape and the caveat,
	 *         and this paragraph does not restate them. Closing it means keying this
	 *         lookup on the PARTNER rather than on rule identity, which needs the partner entry to travel
	 *         beside the name — a change to what a {@link SafetyWarning} carries, not to this scan — and
	 *         it re-opens the key-dependence question the condition below exists for. Recorded in ADR
	 *         Decision 63's trade-offs rather than taken here.
	 *
	 *         <p>A linear scan of a list bounded by the chips this response raised, and deliberately not
	 *         a map: the accessor above will not hand out a name without being shown the rule it was
	 *         decided on, and a map keyed here would have to read the rule back out to build itself.
	 *
	 * @param findings the pre-answer chips, or an empty list when the {@code drugSafety} toggles are off
	 *        — in which case there is no chip for this note to agree with and it keeps its own label,
	 *        which is the same gating {@code preAnswerFindings} already applies to the record's
	 *        contraindication reading (issue #208 item 2)
	 */
	private static String reconciledPartnerNoteName(List<SafetyWarning> findings,
			PatientClinicalContext context, DrugReference.Interaction rule) {
		if (findings != null && context != null && !context.getActiveDrugOrders().isEmpty()) {
			for (SafetyWarning finding : findings) {
				String reconciled = finding.reconciledPartnerNoteName(rule);
				if (reconciled != null) {
					return reconciled;
				}
			}
		}
		return DrugSafetyValidator.partnerLabel(rule);
	}

	/**
	 * @return {@code ref}'s interaction rules, at most ONE per partner, in the dataset order of each
	 *         partner's first row — the rendering counterpart of
	 *         {@code DrugSafetyValidator.bestRulePerPartner} (issue #174 site 2).
	 *
	 *         <p><b>The key is the chip's own two-tier key</b> — the ACTIVE-ORDER ENTRY the rule names
	 *         where {@link DrugSafetyValidator#activeOrderEntryFor} resolves one, else
	 *         {@link DrugSafetyValidator#partnerLabel} case-folded, which is both the key
	 *         {@code bestRulePerPartner} falls back to and the very string this record prints, so the
	 *         grouping and the rendering cannot come to disagree about what one partner is. A rule
	 *         carrying NEITHER a token nor an ATC code keys on itself: it renders as a bare note with no
	 *         name to group on, and merging two such rows would silently drop one operator-authored
	 *         paragraph in favour of another. The three key spaces cannot collide — a
	 *         {@link DrugReference} and an {@link DrugReference.Interaction} define no {@code equals}, and
	 *         neither can ever equal a {@link String}.
	 *
	 *         <p><b>Why the tail stays on the LABEL, and why that is not the text-keying issue #173 ruled
	 *         out.</b> Every chip-side ledger keys on identity because a key made of rendered text rots
	 *         when the rendering changes, so this looks like the exception and is worth settling once
	 *         rather than re-litigating. Three things settle it.
	 *         <ul>
	 *           <li>There is usually no identity to be had. Every partner in the dataset tail, which is
	 *               where nearly all the surplus above lives, resolves to no active order, so for them
	 *               the chip's own key IS the label. Keying the tail on an entry would mean resolving
	 *               each partner token across the whole dataset, which is a THIRD resolution rather than
	 *               a port of the chip's.</li>
	 *           <li>It would not be safer, it would be less safe. {@code identifies} resolves through
	 *               an entry's alias list and its ATC codes, and the shipped KB shares both across
	 *               entities the dataset itself files as separate drugs. Measured 2026-08-07 over the
	 *               19 MB KB by calling that predicate: on 397 of 2283 entries, 487 notes, two rules
	 *               with DIFFERENT labels resolve to ONE entry — {@code trastuzumab} with
	 *               {@code trastuzumab deruxtecan}, {@code isosorbide} with
	 *               {@code isosorbide mononitrate}, {@code moderna covid-19 vaccine} with
	 *               {@code sars-cov-2 (covid-19) vaccine, mrna spike protein}. In a CHIP that
	 *               over-merge costs one duplicate and the survivor is still the most severe rule; in
	 *               a RECORD it costs a partner its name, and this record is the only place the tail
	 *               is named at all. Dropping a partner is the direction this module does not take.</li>
	 *           <li>What #173 ruled out was keying on an ASSEMBLED SENTENCE — the screening arm's
	 *               {@code (type, drug, detail)} triple, which stopped recognising a repeat the moment
	 *               either arm reworded its chip (see {@code DrugSafetyValidator.InteractionPairs}). A
	 *               partner's own coalesced, trimmed name is not that: it is the atomic unit of the
	 *               grouping, and issue #121's invariant — the key IS what the RECORD says — is
	 *               deliberate rather than incidental. <b>Since issue #297 that second half is scoped for
	 *               this record exactly as issue #292 scoped it for the chip</b>: on the no-entry branch
	 *               the key is still {@code partnerLabel} case-folded, while a partner the
	 *               reconciliation answered for can RENDER that answer here. Issue #339 widened which
	 *               partners those are — every rule chip's, not only a folded one's — so a note
	 *               rendering this key is now the case where the reconciliation declined rather than the
	 *               case where no class sentence folded. The grouping is unaffected, running before the
	 *               note is worded and on that key. (On the other branch {@link #onePerPartner} keys on
	 *               the ENTRY, and that is the branch the entry rung reconciles on — so it rendered
	 *               {@code partnerLabel} beside an entry key until issue #297, and now renders the
	 *               reconciled name there. Which is issue #190 item 2's residue seen from the other side,
	 *               the paragraph below it.) The chip half of that invariant is scoped since issue #292
	 *               and finished by issue #339 (see
	 *               {@code DrugSafetyValidator.reconciledPartnerName}); this key is not, and does not
	 *               follow the chip's rendered name — the KEY does not, though since issue #297 the
	 *               rendered NAME does.</li>
	 *         </ul>
	 *
	 *         <p><b>Issue #190 item 2</b> is the residue the label key left where an identity WAS to be
	 *         had: two rules naming ONE of the patient's own orders under two of its names — issue #136's
	 *         {@code warfarin}/{@code coumadin}, one entry reached by two aliases — were two notes beside
	 *         a single chip, because the chip had already keyed them on that entry. Taking the chip's own
	 *         answer closes it without buying any of the 397-entry over-merge above: that measurement is
	 *         a property of resolving a partner across the WHOLE dataset, and this resolution is bounded
	 *         by the patient's active orders. Where it does merge two labels, the chip merged them first
	 *         and the record now agrees with it — which is the invariant, not a cost.
	 *
	 *         <p>Applied over EVERY rule rather than only over the promoted ones, deliberately: the
	 *         floor decides which rules are worth PROMOTING, while a sub-floor row stays in the tail
	 *         (see the caller — at its head where the chart names the partner, in dataset position
	 *         where it does not, since issue #357; and in SEVERITY order rather than dataset order
	 *         where the chart names no partner of this entry at all, since issue #355), so collapsing
	 *         only the promoted half would leave a sub-floor row of a partner in the tail beside that
	 *         partner's promoted row — the same partner twice, which is what this removes. Staying is
	 *         the whole of the premise, and it is all the premise needs. (The survivor rule below does
	 *         READ the floor, through {@link #renderTier}; what it does not do is filter the input by
	 *         it.)
	 *
	 *         <p><b>Which row wins, and why the render tier is asked FIRST.</b> Running before the
	 *         segments are built means the survivor rule decides which row's {@code (token, ATC)} pair
	 *         {@link #renderTier} is then asked about — so the survivor must be a row of the earliest
	 *         tier the group can reach, or the collapse can push a partner OUT of the
	 *         segment that overrides {@link #MAX_INTERACTION_RENDER_CHARS} and, with another partner
	 *         promoted and only one tail representative rendered, out of the record altogether. That
	 *         is {@code DrugSafetyValidator.bestRulePerPartner}'s behaviour reproduced rather than a
	 *         rule of its own: it never sees a non-matching row at all, having filtered on
	 *         {@code hasActiveDrug} before it groups. Within a TIER the order is
	 *         {@link DrugSafetyValidator#outranksOnRule}, so the promoted note is the row the chip
	 *         quotes. <b>Across tiers it is not, and since issue #357 that is visible rather than
	 *         vacuous</b>: where a partner's rows split so that the chart names one and not another,
	 *         this elects the row the chart names even when a sibling the chart does not name is rated
	 *         MORE severely — the less severe row wins, because the question this collapse answers is
	 *         which row decides where the partner sits, and a row about a drug nobody is taking cannot
	 *         answer it. {@code InjectedInteractionRelevanceOrderChartTest.theCollapseKeepsTheRowTheChartNamesEvenWhereTheFloorFilteredBoth}
	 *         is that case.
	 *         The floor cannot change a winner on its own — a group's most severe row clears the floor
	 *         whenever any of its rows does, since {@code severityPriority} ranks unrated highest and
	 *         is otherwise monotone in the rank the floor compares — so it is the
	 *         {@code hasActiveDrug} half of {@link #renderTier} that does the work, at BOTH of the
	 *         boundaries that half now draws: promoted against everything, since issue #174 site 2,
	 *         and, since issue #357, the head of the tail against the rest of it, where two sub-floor
	 *         rows of one partner answer it differently and the loser would take the partner out of
	 *         the record. No shipped dataset can make either: {@code ddinter} writes every rule's ATC
	 *         from its partner row, and measured 2026-08-07 through the real parser, 0 of the 19 MB
	 *         KB's label groups hold rows differing on either field. A hand-authored file reaches it
	 *         immediately, which is the same latency issue #174 site 4 is guarded at.
	 *
	 *         <p>A {@link LinkedHashMap}, so replacing a group's winner does not move the partner's
	 *         position — dataset order within each of the caller's two tail segments is what its
	 *         javadoc guarantees, and the segments themselves are a partition of this iteration order
	 *         rather than a re-sort of it. The one exception is issue #355's sort of the LAST segment
	 *         where the two ahead of it are empty; that sort is STABLE, so this order is still what
	 *         decides partners tied on severity there.
	 */
	private static Collection<DrugReference.Interaction> onePerPartner(DrugReference ref,
			PatientClinicalContext context, int floor, List<DrugReference> orderEntries) {
		Map<Object, DrugReference.Interaction> best =
				new LinkedHashMap<Object, DrugReference.Interaction>();
		for (DrugReference.Interaction i : ref.getInteractions()) {
			DrugReference partner = DrugSafetyValidator.activeOrderEntryFor(orderEntries, ref, i);
			String label = DrugSafetyValidator.partnerLabel(i);
			Object key = partner != null ? (Object) partner
					: (label != null ? (Object) label.toLowerCase(Locale.ROOT) : i);
			DrugReference.Interaction incumbent = best.get(key);
			if (incumbent == null || outranksForRendering(i, incumbent, context, floor, partner)) {
				best.put(key, i);
			}
		}
		return best.values();
	}

	/** @return true when {@code candidate} is the row this record should show for a partner
	 *          {@code incumbent} already covers: the row that sits in the earlier of
	 *          {@link #renderTier}'s segments, then, at one severity, the rule about {@code partner}'s own row
	 *          ({@link DrugSafetyValidator#aboutItsOwnPartnerRow}, ADR Decision 238), then
	 *          {@link DrugSafetyValidator#outranksOnRule}. See {@link #onePerPartner}.
	 *
	 *          <p>The whole tier and not promotability alone since issue #357, because promotability
	 *          stopped being the whole of where a row puts its partner. Two sub-floor rows of one
	 *          partner answer the promotion predicate identically while answering
	 *          {@link #namesActiveDrug} differently, so the survivor fell through to
	 *          {@code outranksOnRule} — note length, at equal severity — and could be the row the
	 *          chart does not name, which sends the partner to the dataset tail and, behind notes that
	 *          exhaust the budget, out of the record: this issue's own defect surviving inside the
	 *          ordering added to close it. */
	private static boolean outranksForRendering(DrugReference.Interaction candidate,
			DrugReference.Interaction incumbent, PatientClinicalContext context, int floor, DrugReference partner) {
		int candidateTier = renderTier(candidate, context, floor);
		int incumbentTier = renderTier(incumbent, context, floor);
		if (candidateTier != incumbentTier) {
			return candidateTier < incumbentTier;
		}
		// The chip's step, in the same place: at one severity, the rule about her order's own row (ADR Decision 238).
		if (DrugSafetyValidator.severityPriority(candidate.getSeverity()) == DrugSafetyValidator.severityPriority(
				incumbent.getSeverity())) {
			int about = DrugSafetyValidator.aboutItsOwnPartnerRow(candidate, incumbent, partner);
			if (about != 0) {
				return about > 0;
			}
		}
		return DrugSafetyValidator.outranksOnRule(candidate, incumbent);
	}

	/** Segment 1 of {@code render}: the chart names this partner and the floor admits the rule — the
	 *  PROMOTION predicate, whose two arms are the ones
	 *  {@code DrugSafetyValidator.bestRulePerPartner} applies before it groups. It was a named
	 *  predicate of its own until issue #357 gave the partition a third tier; keeping it beside
	 *  {@link #renderTier} would have been a second way to ask one question, which is what that
	 *  method exists to stop. */
	private static final int TIER_PROMOTED = 0;

	/** The head of the dataset tail (issue #357): the chart names this partner, and the floor filtered
	 *  the rule. Behind {@link #TIER_PROMOTED} because promotion is what buys a full note and the
	 *  budget override; ahead of {@link #TIER_DATASET_TAIL} because a drug this patient is taking is
	 *  not breadth material, and ordering it as breadth is what let the module render an entry's
	 *  "listed but unrated" sentence about strangers while withholding it about her own regimen. */
	private static final int TIER_NAMED_BY_THE_CHART = 1;

	/** The rest of the dataset tail, in dataset order — the drugs this chart says nothing about. */
	private static final int TIER_DATASET_TAIL = 2;

	/** @return which of {@code render}'s three segments {@code i} belongs in, lowest first. The ONE
	 *          definition of that partition, asked by {@link #orderedInteractionNotes} to build the
	 *          segments and by {@link #outranksForRendering} so the collapse cannot discard the very
	 *          row that decides which segment a partner lands in — the invariant that half of this
	 *          predicate has held since issue #174 site 2, over the tier it now ranks whole. */
	private static int renderTier(DrugReference.Interaction i, PatientClinicalContext context,
			int floor) {
		if (!namesActiveDrug(i, context)) {
			return TIER_DATASET_TAIL;
		}
		return DrugSafetyValidator.clearsSeverityFloor(i, floor) ? TIER_PROMOTED
				: TIER_NAMED_BY_THE_CHART;
	}

	/** @return whether {@code i} names a drug this patient is on, whatever the source rates the rule
	 *          — the relevance half of {@link #renderTier}, named because issue #357 made the two
	 *          halves answer two different questions: together they decide PROMOTION, and this
	 *          arm alone decides where a rule the floor filtered sits in the dataset tail. One
	 *          spelling of the relevance question rather than two, for the reason
	 *          {@code PatientClinicalContext.hasActiveDrug} is one predicate shared with
	 *          {@link DrugSafetyValidator}: a second copy could drift into disagreeing about which
	 *          partners concern this patient, which is the divergence the ordering exists to remove. */
	private static boolean namesActiveDrug(DrugReference.Interaction i, PatientClinicalContext context) {
		return context != null && context.hasActiveDrug(i.getToken(), i.getAtc());
	}

	/**
	 * Orders interaction notes by whether they NAME a partner, then most-severe first — the promoted
	 * segment always, and since issue #355 the dataset tail as well where nothing was promoted. An
	 * unrated rule sorts ahead of Major: a hand-authored rule normally carries no rating, as every rule of the
	 * shipped curated file does, and {@link DrugSafetyValidator#clearsSeverityFloor} already treats unrated as exempt
	 * rather than low — unrated is not low-rated, so it must not be the one abbreviated. In the tail the stake is
	 * higher than abbreviation: the loser there is not shortened but DROPPED, since {@code render}
	 * caps how many tail partners it names.
	 *
	 * <p><b>Why naming is asked FIRST, and why the key is not visible in the promoted segment.</b> A
	 * rule carrying no token and no ATC has no name to shorten to, so {@link InteractionNote#compact}
	 * falls back to its whole mechanism paragraph — and being operator-authored it is normally
	 * unrated, which this comparator ranks above Major. Ordering the tail on severity alone therefore
	 * hoisted such a paragraph into the first slot, the one {@code render} lets past the character
	 * budget so that at least one interaction is always shown, and it crowded out the row that named a
	 * partner. Measured by removing this first key and running
	 * {@code DrugReferenceInjectorTest.aTailRuleWithNoPartnerToNameDoesNotDisplaceOneThatDoes} over
	 * {@code drug-reference-unpromoted-tail-nameless.json}, re-measured 2026-09-02 on the tree that
	 * merges issue #357's three-segment partition: the rendered interactions section is <b>35</b>
	 * characters naming metformin with the key ({@code withheldInteractions} 1) and <b>1548</b> without
	 * it, all of them a paragraph about a partner nobody can identify — the cost issue #355 exists to
	 * remove, reintroduced by its own fix. Both figures are that one fixture's; the shape was first found
	 * on a differently sized one, so re-measure rather than carrying either number across. The tail's job is breadth; a rule that names
	 * nobody states none, so it may not outrank one that does. In the PROMOTED segment the key cannot
	 * fire, and the two ends of that argument read the SAME pair of fields: the flag is
	 * {@link DrugSafetyValidator#partnerLabel}'s answer about the rule — a
	 * {@code firstNonBlank(token, atc)}, so null exactly when neither field yields a non-blank string,
	 * which is a BLANK one as much as an absent one — while {@link #renderTier}'s promoted tier requires
	 * {@link PatientClinicalContext#hasActiveDrug}, whose name arm skips a blank token and whose last
	 * line is an ATC lookup that fails on an absent code. A rule this key demotes is therefore one
	 * {@code hasActiveDrug} answers false for, so it was never promoted, and it can carry no chip
	 * either — {@code DrugSafetyValidator.bestRulePerPartner} gates on that same conjunction. Nothing
	 * this key drops is a partner a chip could name.
	 *
	 * <p>Two keys, and the composition is still a total order — lexicographic over a boolean and an
	 * {@code int} — so no input can make {@code Collections.sort} raise
	 * {@code "Comparison method violates its general contract!"} on the large partner lists the shipped
	 * knowledge base carries.
	 *
	 * <p>Which source a rule came from decides whether that branch is reachable at all: DDInter rates
	 * every row (all 295,184 in the full KB are Major/Moderate/Minor/Unknown — none unrecognised), so
	 * unrated arises only from an operator's curated JSON. A mixed deployment is therefore the only
	 * configuration in which the unrated-versus-rated tie-break is observable, which is why no
	 * bundled dataset can cover it.
	 */
	private static final Comparator<InteractionNote> SEVERITY_DESCENDING = new Comparator<InteractionNote>() {

		@Override
		public int compare(InteractionNote a, InteractionNote b) {
			if (a.namesItsPartner != b.namesItsPartner) {
				return a.namesItsPartner ? -1 : 1;
			}
			return Integer.compare(b.severityPriority, a.severityPriority);
		}
	};

	/** One interaction's rendered text, with a short form for when the budget cannot take the note. */
	static final class InteractionNote {

		final String full;

		final String compact;

		/** {@link DrugSafetyValidator#severityPriority} — the shared ordering in which unrated sits
		 *  above Major; see {@link #SEVERITY_DESCENDING}. */
		final int severityPriority;

		/** Whether {@link DrugSafetyValidator#partnerLabel} gave this rule a name — a token, else an
		 *  ATC code. False for a rule that method yields no name for, which is also the rule whose
		 *  {@link #compact} form is its whole mechanism paragraph. That is a
		 *  {@code firstNonBlank}, so it covers a token or code present but BLANK as much as an absent
		 *  one — {@code DrugReference.Interaction.setToken} normalises nothing, so a JSON
		 *  {@code "token": " "} arrives blank.
		 *
		 *  <p><b>Asked of the RULE in the constructor, not handed in.</b> The property stated
		 *  positively: this flag is {@code partnerLabel}'s own answer about the rule this note renders,
		 *  arrived at the same way {@link #severityPriority} is, so the construction site passes no
		 *  boolean and no name for it and has nothing to derive. It WAS a {@code boolean} parameter,
		 *  and each review round of issue #355 found one more re-derivation written in its place that
		 *  the whole build accepted — the five listed below, each a different question. Do not
		 *  reintroduce a caller-supplied flag, and do not hand the label over as a {@code String}
		 *  instead: the severity local sits beside it at the call site and is type-compatible with
		 *  such a parameter, so the last of the five would still be expressible there.
		 *
		 *  <p><b>Moving the read here removed the CALL-site re-derivations and not the family</b>, and
		 *  the paragraph above claimed otherwise until review round 6 falsified it: none of the five
		 *  can be written where the note is constructed any more, but each can still be written on
		 *  the line below, and round 6 found a sixth that was —
		 *  {@code rule.getAtc() != null || firstNonBlank(rule.getToken()) != null}, the raw-presence
		 *  reading applied to the ATC arm alone. Written into the constructor it left the whole build
		 *  green, measured in that round and again here; the JSON fixture corpus carried no
		 *  blank-but-present {@code atc} for it to differ on. So what bounds the family is not
		 *  a case per substitution but a case over the rule SHAPES this predicate can distinguish:
		 *  {@code DrugReferenceInjectorTest.everyRuleShapeThatNamesAPartnerLeadsANamelessParagraphAndEveryOtherShapeTrailsIt},
		 *  over {@code drug-reference-unpromoted-tail-name-shapes.json}. {@code partnerLabel} is a
		 *  {@code firstNonBlank} over two fields, so what it can distinguish is the 3×3 product of
		 *  {absent, blank, non-blank} over them; the fixture files one entry per cell — the nine are
		 *  enumerated in that case's own comment — plus the three naming cells with no blank field
		 *  again with no note, and the case asserts of each whether its row or a nameless unrated
		 *  paragraph is the one the record shows.
		 *
		 *  <p><b>Review round 7 found that matrix filing seven of the nine cells</b>, both MIXED cells
		 *  missing, and each of the two admitted an inlining of {@code partnerLabel} the whole build
		 *  accepted: the "take the first PRESENT field, then blank-check it" reading differs from
		 *  {@code partnerLabel} exactly on (blank token, non-blank ATC), and the same reading with its
		 *  arms swapped exactly on (non-blank token, blank ATC). Both were measured on this branch
		 *  with the nine cells filed: red, and the only failing case in the whole build is that one, at
		 *  the newly-filed cell — so nothing else in the build sees either reading. That case now also
		 *  asserts every cell of the product is FILED, not merely that every filed cell is asserted —
		 *  the latter is structurally silent on a cell nobody wrote, which is how round 6 came to claim
		 *  a closed family over an open one. The five cases below are NOT subsumed by it
		 *  and stay: every probe row in the matrix is UNRATED, so that only the naming key can order
		 *  it against the paragraph, and a re-derivation admitting a NAMELESS but RATED row — {@code
		 *  partnerLabel(rule) != null || firstNonBlank(rule.getSeverity()) != null}, measured to leave
		 *  the matrix green — differs on a shape no probe here carries. What holds that shape is
		 *  {@code .aNamelessRuleCarryingASeverityStillDoesNotDisplaceARowThatNamesItsPartner}.
		 *
		 *  <p><b>Why the rule answers exactly what the call site used to.</b>
		 *  {@link #orderedInteractionNotes} renders under {@code reconciledPartnerNoteName}, which is a
		 *  chip's own name for the partner where one reconciled and {@code partnerLabel} otherwise — so
		 *  it is non-null wherever {@code partnerLabel} is. It is also null wherever
		 *  {@code partnerLabel} is: a rule that method names nothing for is one
		 *  {@link PatientClinicalContext#hasActiveDrug} answers false for — its name arm skips a blank
		 *  token and its last line is an ATC lookup that fails on an absent code — so no chip about it
		 *  can exist to carry a reconciled name, which is the same conjunction
		 *  {@link #SEVERITY_DESCENDING} reads for the other half of its own argument. The two are
		 *  therefore null together, which is what keeps this flag false exactly where {@link #compact}
		 *  falls back to the whole mechanism paragraph for want of a name to shorten to.
		 *
		 *  <p><b>The five re-derivations, and what each costs.</b> Comparing {@code compact} to
		 *  {@code full} fails because the two coincide for a SECOND reason: a row carrying a severity
		 *  but no mechanism text renders full as just its name, and {@code name (Severity)} is longer
		 *  than that, so the never-grow guard in {@link #orderedInteractionNotes} resets
		 *  {@code compact} to it — while the row DOES name its partner. Reading one field of the pair
		 *  ({@code firstNonBlank(i.getToken()) != null}) drops the ATC arm, and reading their raw
		 *  presence ({@code i.getToken() != null || i.getAtc() != null} — the inlining of
		 *  {@code partnerLabel} minus its blank handling) reports a name for a row that method gives
		 *  none for. So does the severity beside it ({@code severity != null}), which asks a different
		 *  question entirely; and that same severity test conjoined with the name reports FALSE for a
		 *  row that names a partner and carries no rating — the shape of all five interaction rows of
		 *  the curated dataset the drugsafety module ships
		 *  ({@code drugsafety/drug-reference.json} in its jar, each carrying a token, an
		 *  ATC code and no {@code severity}) and the normal shape of a hand-authored rule. Each of
		 *  those either loses a named partner out of the record or lands a paragraph naming nobody in
		 *  the slot the character budget cannot refuse — as does the sixth reading named above, which
		 *  is the raw-presence one applied to the ATC arm and only to it. Write each one into the
		 *  constructor and read the failures, among them
		 *  {@code DrugReferenceInjectorTest.aRatedRowWithNoMechanismTextStillCountsAsNamingItsPartner},
		 *  {@code .anAtcNamedRowWithNoMechanismTextStillCountsAsNamingItsPartner},
		 *  {@code .aNamelessRuleCarryingASeverityStillDoesNotDisplaceARowThatNamesItsPartner},
		 *  {@code .aBlankButPresentTokenStillDoesNotDisplaceARowThatNamesItsPartner} and
		 *  {@code .anUnratedRowNamingItsPartnerStillLeadsANamelessRowAheadOfItInTheDataset}.
		 *  See {@link #SEVERITY_DESCENDING}. */
		final boolean namesItsPartner;

		/**
		 * Both facts this note keeps ABOUT its rule are asked OF the rule here — its severity rank and
		 * whether it names a partner — so that a caller has no answer to either to supply, and cannot
		 * supply the two inconsistently. The rule is read, never retained: this class holds rendered
		 * text and two derived facts, and a consumer that wanted the rule would be asking the dataset a
		 * question the rendering has already answered. See {@link #namesItsPartner}.
		 */
		InteractionNote(String full, String compact, DrugReference.Interaction rule) {
			this.full = full;
			this.compact = compact;
			this.severityPriority = DrugSafetyValidator.severityPriority(rule.getSeverity());
			this.namesItsPartner = DrugSafetyValidator.partnerLabel(rule) != null;
		}
	}

	/** The ordered interaction notes plus the length of their patient-relevant prefix. */
	static final class OrderedInteractions {

		final List<InteractionNote> ordered;

		/** How many of {@code ordered} lead it as {@link #TIER_PROMOTED} — segment 1 of {@code render},
		 *  and DELIBERATELY not "how many of these concern the patient", which since issue #357 is this
		 *  plus {@link #chartNamedCount}. A consumer reading it as the patient-relevant prefix
		 *  under-counts by the whole middle segment. */
		final int promotedCount;

		/** How many notes after the promoted ones are {@link #TIER_NAMED_BY_THE_CHART} — the second
		 *  segment {@code render} renders (issue #357). Its own count and not a derived one, because
		 *  {@code render} has to tell that segment from the dataset tail behind it: they are rendered
		 *  by different rules, and the tail's "one representative states breadth" slot belongs to the
		 *  tail rather than to whichever note happens to sit at its start. */
		final int chartNamedCount;

		OrderedInteractions(List<InteractionNote> ordered, int promotedCount, int chartNamedCount) {
			this.ordered = ordered;
			this.promotedCount = promotedCount;
			this.chartNamedCount = chartNamedCount;
		}

		/**
		 * @return how many notes lead {@link #ordered} as the two PATIENT-SPECIFIC segments — the
		 *         promoted ones plus the chart-named ones behind them — which is the index at which
		 *         {@code render}'s dataset tail begins
		 *         <p>The arithmetic lives here and nowhere else. {@code render} reads it to bound its
		 *         middle segment and, through {@link #nothingPatientSpecific}, to decide whether the
		 *         tail is CAPPED and compact, while {@link DrugReferenceInjector#orderedInteractionNotes}
		 *         reads the same accessor to decide whether that tail is SORTED most severe first —
		 *         two decisions that must not be able to disagree. They were the same expression
		 *         written in two methods until review round 7 of issue #355, and issue #357 has
		 *         already changed once what this counts, by adding the chart-named segment, so a
		 *         maintainer changing it again had to remember a condition in another method.
		 *         <p><b>The suite is not blind to that drift, and the round-7 finding said it was.</b>
		 *         Measured on this branch by making the sort read {@code promotedCount == 0} — #357's
		 *         predecessor — while the cap read the accessor: red at
		 *         {@code InjectedInteractionRelevanceOrderContextTest.theFilteredSegmentKeepsDatasetOrderRatherThanReSortingOnSeverity}
		 *         and {@code .aRaisedFloorMovesAPartnerFromThePromotedSegmentToTheHeadOfTheTail},
		 *         which both RAISE the severity floor, that being the arrangement in which the middle
		 *         segment can hold a rated rule at all. So the argument for one accessor is that one
		 *         question has one name, not that the alternative was unguarded.
		 *         {@code renderTier}'s own javadoc forbids this shape.
		 */
		int tailStart() {
			return promotedCount + chartNamedCount;
		}

		/**
		 * @return whether NOTHING patient-specific reached this record — no promoted note and none
		 *         named by the chart
		 *         <p>The arrangement in which the dataset tail IS the record, so it is both sorted
		 *         most severe first and capped at
		 *         {@link DrugReferenceInjector#MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC}
		 *         partners (issue #355). One name for one question; see {@link #tailStart}.
		 */
		boolean nothingPatientSpecific() {
			return tailStart() == 0;
		}
	}

	/**
	 * One reference entry rendered for the prompt, separated from the bookkeeping that describes
	 * the rendering.
	 *
	 * <p>{@code text} is the citable record: everything in it is quotable, because the model is
	 * instructed to cite records and it quotes what it cites. {@code source} and
	 * {@code withheldInteractions} are facts <em>about</em> that text — a dataset attribution and
	 * how many partners the text does not name — which used to be appended to it and were duly recited
	 * into clinician-facing answers ("…and 824 more interactions on file. Source: DDInter 2.0…",
	 * issue #117). They travel here instead, onto the {@link RecordMapping} and out to the client,
	 * where a citation chip can show provenance and honest truncation without the model ever
	 * seeing either.
	 */
	static final class RenderedReference {

		final String text;

		/** Dataset attribution, or null when the entry declares none. */
		final String source;

		/** Interaction partners the text does not name — dropped by the budget or, more often, by the
		 *  last segment representing the dataset tail with one partner where anything patient-specific
		 *  was shown and with at most
		 *  {@link DrugReferenceInjector#MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC} where nothing
		 *  was (issue #355); 0 when it names them all.
		 *  Never a partner the CHART names, since issue #357: both patient-specific segments render
		 *  every member, so this counts drugs this patient has nothing to do with.
		 *
		 *  <p>Partners, not rows, since issue #174 site 2: the entry's rules are collapsed to one per
		 *  partner before anything is rendered, so this counts what the field has always claimed to
		 *  count. It used to over-report by exactly the surplus — a record naming both of an entry's
		 *  partners through 4 of its 7 rows declared 3 withheld, a citation claiming to be a strict
		 *  subset of itself.
		 *
		 *  <p>Counted over the rendered ENTRY's own partners, which since issue #163 is one row of a
		 *  substance rather than every row of it: a partner carried only by a sibling row is ABSENT from
		 *  this record, not withheld from it, and so is not in this count. So {@code 0} means "names
		 *  every partner of the row this record was rendered from", not "of the substance it is named
		 *  after" — see {@code collect} for the size of that difference. Left as the row's own count
		 *  rather than widened, because what the field exists to describe is honest truncation OF THIS
		 *  TEXT, and a number counting rows the text never had a chance to name would describe something
		 *  else. */
		final int withheldInteractions;

		/** The daily ceilings {@link #text} states for this patient's age, strictest first and
		 *  distinct — {@code PatientChartSerializer.RecordMapping.getDosingCeilings()}'s carrier, and
		 *  EMPTY wherever the text states no ceiling, which is every record of a dataset publishing no
		 *  age bands at all — the shipped {@code ddinter} source, for one (issue #276). Rides on
		 *  the rendering for the reason {@link #source} and {@link #withheldInteractions} do:
		 *  everything in {@link #text}
		 *  is quotable, and a model told to cite records has recited this class's own bookkeeping
		 *  into a clinician-facing answer (issue #117). Unlike those two it is also IN the text —
		 *  it is a copy of what the text says rather than something about it, which is what lets a
		 *  post-answer check compare the two. */
		final List<String> dosingCeilings;

		RenderedReference(String text, String source, int withheldInteractions,
				List<String> dosingCeilings) {
			this.text = text;
			this.source = source;
			this.withheldInteractions = withheldInteractions;
			this.dosingCeilings = dosingCeilings;
		}
	}

	/**
	 * @return whether an injected record may state what THIS patient's chart records of a drug's
	 *         contraindications — three things, all of which have to hold, and none of which is a
	 *         property of the drug:
	 *         <ul>
	 *           <li>there is a context at all;</li>
	 *           <li>the allergy and condition lists were actually READ
	 *               ({@link PatientClinicalContext#contraindicationRecordsRead}) rather than degraded to
	 *               empty by a swallowed failure — otherwise the record reports "this patient records
	 *               none of these" because the module could not look, which is issue #208's own defect
	 *               with the sign flipped, and the chips beside it fall silent on the same failure;</li>
	 *           <li>and the deployment has the contraindication chips switched on
	 *               ({@link DrugSafetyValidator#reportsContraindications}), because this reading is the
	 *               record's half of one.</li>
	 *         </ul>
	 *         The drug's own contraindication LIST is governed by none of this: it is reference
	 *         material, and it is rendered either way.
	 */
	private static boolean statesTheChartsContraindicationReading(PatientClinicalContext context) {
		return context != null && context.contraindicationRecordsRead()
				&& DrugSafetyValidator.reportsContraindications();
	}

	/**
	 * What one injection may say about this patient's own contraindication records: whether it may say
	 * anything at all ({@link #statesTheChartsContraindicationReading}) and, where it may, which
	 * substances their recorded allergies imply ({@link DrugSafetyValidator#allergicSubstanceKeys}).
	 *
	 * <p><b>NOTHING is supplied but the chart.</b> Whether the reading may be stated, the allergic
	 * substance keys and the service they are resolved from are all DERIVED here, so there is no pair a
	 * call site can hand over disagreeing — which is issue #298's discipline, whose own words are that
	 * "no constructor takes the label and the flag as separate arguments". Two earlier versions of this
	 * class fell short of it. Taking the SERVICE left a set resolvable from another dataset, read off the
	 * signature. Taking the FLAG left the worse half, and that one a reviewer CONSTRUCTED — measured,
	 * {@code new ContraindicationReading(true, null)} rendered
	 * "Not recorded for this patient: documented opium allergy", a denial about a chart nobody read,
	 * which is issue #208 item 2 with the sign flipped. Deriving needs no structural guard to hold it,
	 * which passing would.
	 *
	 * <p><b>An INNER class, not a static one, so the service is derivable at all.</b>
	 * {@link DrugSafetyValidator#allergicSubstanceKeys} compares
	 * {@link DrugReference#substanceGroupKey()}, which is the ROW ITSELF for an entry publishing no
	 * substance name — so a set resolved from a different {@link DrugReferenceService} than the rendered
	 * entries came from would contain nothing the caller can find, and every self-named allergy rule
	 * would read as uncorroborated. Taking the service in a constructor left exactly the pair this class
	 * exists to remove, one field along; reading the injector's own field removes it the way deriving
	 * the set does.
	 *
	 * <p><b>Decided once per injection</b>, for the reason the boolean already was: it reads global
	 * properties and resolves the patient's allergy list, and two records of one chart must not disagree
	 * about either. Held on this per-call object and never on the bean — {@link DrugReferenceInjector}
	 * is a Spring singleton and this memo is keyed on nothing at all (issue #172).
	 *
	 * <p><b>Resolved lazily</b>, because {@link DrugSafetyValidator#allergicSubstanceKeys} sweeps the
	 * dataset once per recorded allergen and the question is asked only of a matched self-named allergy
	 * rule. Neither bundled parser publishes a contraindication rule at all, so on every {@code ddinter}
	 * and {@code atc} load nothing here resolves anything.
	 */
	private final class ContraindicationReading {

		private final boolean states;

		private final PatientClinicalContext context;

		private Set<Object> allergicSubstanceKeys;

		ContraindicationReading(PatientClinicalContext context) {
			this.states = statesTheChartsContraindicationReading(context);
			this.context = context;
		}

		/** Whether a record of this injection may describe this patient's own records at all. */
		boolean states() {
			return states;
		}

		/** The chart the two answers above are about. Read from here rather than taken as a second
		 *  parameter beside this object: {@link #corroborated} asks questions of the context and one of
		 *  the resolved set, and a caller able to hand it a context other than the one the set was
		 *  resolved from is the same two-facts-that-can-disagree shape this class exists to remove. */
		PatientClinicalContext context() {
			return context;
		}

		/** The substances this patient's recorded allergies imply, keyed as the safety arms key them,
		 *  resolved on first ask off the injector's own service. */
		Set<Object> allergicSubstanceKeys() {
			if (allergicSubstanceKeys == null) {
				allergicSubstanceKeys =
						DrugSafetyValidator.allergicSubstanceKeys(drugReferenceService, context);
			}
			return allergicSubstanceKeys;
		}
	}

	/**
	 * @return whether anything CORROBORATES {@code c}'s match against this patient's chart, so that the
	 *         record may state the clause as the chart's own reading (issue #269). Asked only of a rule
	 *         that has already matched.
	 *
	 *         <p><b>The body now lives on {@link DrugSafetyValidator#corroboratedByTheChart}</b>, which
	 *         this delegates to, and the reasoning below is what that method points back at. It moved
	 *         for one reason: since issue #308 the injected {@code safety_finding} asks this same
	 *         question, and it is decided in the arm that BUILDS that finding — so a second copy here
	 *         would let the two records of one chart come apart again, which is precisely what #308
	 *         measured the cost of. The lazy memo is preserved across the move by handing the reading's
	 *         own accessor rather than its value, so leg 2's dataset sweep still happens only where
	 *         leg 1 fails.
	 *
	 *         <p><b>The UNION of two questions, and neither half will do.</b> A rule whose token is one
	 *         of its own entry's drug NAMES reaches the allergy list through
	 *         {@code PatientClinicalContext.hasAllergyToken}'s bare containment — deliberately bare,
	 *         because a curated token may name a CLASS or a fragment of free text — so {@code opium}
	 *         matches an allergen recorded as {@code Tiotropium} and the record used to say the chart
	 *         records a documented opium allergy. Either of two things redeems that match:
	 *         {@code DrugSafetyValidator.aMatchedRecordNamesTheEntry}, the chip rank's own predicate,
	 *         and {@link DrugSafetyValidator#allergicSubstanceKeys}, the allergen arm's identity
	 *         question over the whole allergy list.
	 *
	 *         <p>Each alone is wrong, in opposite directions, which is why this takes both:
	 *         <ul>
	 *           <li>the rank's predicate alone UNDERSTATES. It is per WITNESS of the rule that fired, and
	 *               {@code papaveretum} does not contain {@code opium} — so a patient allergic to
	 *               papaveretum and, separately, to tiotropium has a genuine opium allergy the allergen
	 *               arm chips, and the record would have hedged it.</li>
	 *           <li>the allergen arm's set alone OVERSTATES.
	 *               {@link DrugReferenceService#findImpliedSubstances} admits equal claimants only at the
	 *               strongest claimant's rank, so an allergy recorded as {@code Ketoconazole} reaches the
	 *               entry CALLED that and not one merely aliasing it — and a self-named rule on the
	 *               aliasing entry keeps the full {@code SELF_NAMED_RULE} chip rank while the record
	 *               would have hedged it. It is also why the third section's lead states what the module
	 *               established rather than a categorical about the chart — see
	 *               {@link #UNCORROBORATED_READING_LEAD}. That is the cost
	 *               {@code DrugSafetyValidator.contraindicationRank} records against swapping its own
	 *               predicate for this one, reached from the other side.</li>
	 *         </ul>
	 *         The union is MONOTONE, which is the whole argument for it: it can hedge nothing either
	 *         half admits, so it can neither understate a recorded allergy nor disagree with a chip
	 *         standing at full rank. Asked in cost order — the rank's predicate reads only the context
	 *         and the entry, so the dataset sweep happens only where it fails.
	 *
	 *         <p><b>The two legs above are scoped to a self-named allergy rule</b>, exactly as the
	 *         chip's demotion is, and that is load-bearing rather than incidental: an ALLERGY rule whose
	 *         token is NOT one of its entry's names is asking about a class or about free text, which is
	 *         what the bare match exists for, and neither of those questions can speak to it. The shipped
	 *         seed's {@code nsaid} rule is such a rule and the allergen arm resolves nothing at all from
	 *         an allergy recorded as {@code NSAIDs}, so an unscoped reading would hedge a correct clause.
	 *         Tightening the MATCH instead was measured and declined — see
	 *         {@code PatientClinicalContext.hasAllergyToken}.
	 *
	 *         <p><b>A CONDITION rule is corroborated by a third leg that is neither of them</b> (issue
	 *         #309): {@code DrugSafetyValidator.aMatchedConditionCarriesTheToken}, which asks whether a
	 *         matched record carries the token as a WHOLE WORD. It is a boundary rather than a
	 *         resolution, because no arm resolves a recorded condition to a substance — so the two legs
	 *         above genuinely cannot serve it, and the answer was to ask a different question rather
	 *         than to widen theirs. Its own measurement and residue are on that method and on
	 *         {@code PatientClinicalContext.containsToken}.
	 */
	private static boolean corroborated(DrugReference ref, DrugReference.Contraindication c,
			ContraindicationReading reading) {
		return DrugSafetyValidator.corroboratedByTheChart(ref, c, reading.context(),
				reading::allergicSubstanceKeys);
	}

	/**
	 * Renders one reference entry into the citable line the LLM sees, plus the metadata that
	 * describes the rendering and must stay out of it — see {@link RenderedReference}. Numeric
	 * dosing is included only when an age band matches {@code age}; prose warnings,
	 * contraindications and interactions are always rendered.
	 *
	 * <p>{@code reading} is the {@link ContraindicationReading} the caller decided once for the
	 * whole injection rather than anything re-derived here: it reads global properties and resolves the
	 * patient's allergy list, and two records of one chart must not disagree about whether — or about
	 * what — this patient's chart records.
	 *
	 * <p>The chart comes off {@code reading}, and so does the AGE derived from it — neither is a
	 * parameter, because a second source for either lets one record's dose bands and its patient reading
	 * describe different patients. It orders the capped {@code Interactions:} section — see
	 * {@link #orderedInteractionNotes} — and it splits the contraindication list into what this patient's
	 * chart records, what it does not, and (issue #269) what it matched but nothing corroborates (issue
	 * #208 item 2, {@link #contraindicationSections}). It may be null, which is "nothing known about the
	 * patient": nothing is then promoted, so the interactions section is entirely the tail — most
	 * severe first and bounded by {@link #MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC} since issue #355 — and the
	 * contraindication list is rendered with no reading at all, because a record that cannot see the
	 * chart must not report an absence.
	 *
	 * <p>{@code orderEntries} stays a parameter and is NOT a counter-example to that: the context is
	 * BUILT from it ({@code withReferenceNames} at the call site), so there is nothing to re-derive here
	 * and re-resolving it per record is the second resolution drugsafety's CLAUDE.md's {@code findForActiveOrders}
	 * bullet refuses. It is passed straight through to the interactions method, which groups a partner
	 * the patient is on by the entry it resolves to (issue #190 item 2).
	 *
	 * <p>Private because {@code injectRecords} is the only caller. That is the whole reason: a
	 * package-private signature would let a caller outside this class pass a null reading — measured,
	 * a call passing a null for every parameter compiles the moment the modifier is dropped, since none
	 * of the five names a private type — and it would NPE on {@code reading.context()}. Re-measure by
	 * dropping the modifier rather than by counting the nulls here: the arity was four until issue #297
	 * added {@code findings}, and the count went stale in that change before review caught it.
	 *
	 * <p>{@code substance} is what this row's own fields cannot say: the rows of its substance the pass
	 * resolved, and which of them THIS RESPONSE names the substance by — the caller's
	 * {@link #matchingEntries} answers, not anything re-derived here, because both are facts about the
	 * whole row GROUP and this method holds one row of it (see {@link SubstanceRendering}). They feed
	 * {@link #rowAttribution} and {@link #otherRowDosing} and nothing else: for a one-row substance whose
	 * chart says nothing — every entry of every bundled dataset — this method's output is byte-identical
	 * to what it produced before issues #237/#259.
	 *
	 * <p>{@code findings} is this injection's pre-answer chips, threaded through to
	 * {@link #orderedInteractionNotes} so a promoted interaction note can name its partner the way the
	 * chip about that same rule named it (issue #297). It is the caller's own list rather than a
	 * second validation, which is the point — see {@link #reconciledPartnerNoteName}.
	 */
	private static RenderedReference render(DrugReference ref, List<DrugReference> orderEntries,
			ContraindicationReading reading, SubstanceRendering substance,
			List<SafetyWarning> findings) {
		PatientClinicalContext context = reading.context();
		Integer age = context != null ? context.getAgeYears() : null;
		StringBuilder sb = new StringBuilder(REFERENCE_PREFIX).append(ref.getName());
		StringBuilder paren = new StringBuilder();
		if (ref.getDrugClass() != null && !ref.getDrugClass().isEmpty()) {
			paren.append(ref.getDrugClass());
		}
		// Normalized (not raw) codes: null/blank elements in an operator-authored file must not
		// leak a literal "null" into the record the LLM cites.
		Set<String> atcCodes = ref.normalizedAtcCodes();
		if (!atcCodes.isEmpty()) {
			if (paren.length() > 0) {
				paren.append("; ");
			}
			paren.append("ATC ").append(String.join(", ", atcCodes));
		}
		if (paren.length() > 0) {
			sb.append(" (").append(paren).append(")");
		}
		sb.append(".");

		// BEFORE everything it qualifies, which is the whole record — the same reason issue #208 item 2
		// puts the contraindication reading in front of the list rather than after it: a model reading
		// forward has the qualifier before the content, and the numbers below are the first content it
		// reaches.
		sb.append(rowAttribution(ref, substance.subject));

		// Strictest first and de-duplicated by construction, both decided here where the ceilings are
		// still doubles rather than at the consumer, which sees only the spellings (issue #276). It
		// collects what the two sections below APPEND and nothing else — see collectCeiling.
		SortedMap<Double, String> ceilings = new TreeMap<Double, String>();
		DrugReference.AgeBand band = ref.bandForAge(age);
		if (band != null) {
			sb.append(" Dosing for ages ").append(band.getMinYears()).append("-").append(band.getMaxYears())
					.append(": ").append(dosingNumbers(band));
			if (dailyCeiling(band) == null) {
				sb.append(" (no pediatric daily maximum published for this age — consult a dosing reference)");
			}
			sb.append(".");
			// Inside the branch that appended the sentence, and asked through the same predicate the
			// advice above is asked through, so "was a ceiling stated" has one answer here rather than
			// two spellings that happen to agree (issue #276).
			collectCeiling(ceilings, band);
		}

		// AFTER the sentence it extends, unlike the attribution clause above: this is more content of the
		// same kind rather than a qualifier on it, and issue #208's "qualifier before the content" rule is
		// about the latter. A model reading forward meets the row's own ceiling, then the others.
		appendSection(sb, " Also published for other rows of this substance: ",
				otherRowDosing(ref, substance.rows, band, age, ceilings));

		// The dataset is operator-editable: a null/blank element in any section must degrade to
		// "skip that element" — never a thrown exception (which would fail the whole query) and
		// never a literal "null" in the record the LLM cites.
		List<String> warningLines = new ArrayList<String>();
		for (String warning : ref.getWarnings()) {
			addIfPresent(warningLines, warning);
		}
		appendSection(sb, " Warnings: ", warningLines);

		// No guard beyond appendSection's own: every collection is empty when the entry publishes no
		// contraindication rule, and the reading's sections are subsets of the clause list (see
		// contraindicationSections), so none of them can be non-empty when the list is.
		ContraindicationSections contraindications = contraindicationSections(ref, reading);
		// The patient-specific reading BEFORE the list it qualifies (issue #208 item 2), so a model
		// reading forward has the qualifier before the content — the same reason the interactions section
		// below promotes this patient's own partners to its front rather than appending them. Omitted
		// entirely when the context is null, which is "nothing known" and not "nothing recorded": a record
		// that cannot see the chart must not report an absence — see
		// statesTheChartsContraindicationReading for the three things that decides.
		if (reading.states()) {
			// EVERY section named, each by its own clauses, and none left to be inferred from another.
			// Two weaker forms were tried live on the 3.7.1 standalone 2026-08-13 and BOTH were measured
			// failing on the model this module ships against:
			//   * positive half only ("…this patient's chart records: documented ibuprofen allergy.") —
			//     "List all contraindications to ibuprofen for this patient" was then answered "…for this
			//     patient include: documented ibuprofen allergy, active gastrointestinal bleeding, active
			//     peptic ulcer disease", which is WORSE than no marking at all: the unmarked record had
			//     been answered "the GENERAL contraindications listed in the drug reference include …",
			//     the distinction drawn by the model itself.
			//   * a bare "records: none" for an entry nothing matched — a question about amoxicillin for a
			//     patient with no penicillin allergy was answered "the patient has a documented
			//     amoxicillin allergy", quoting a clause of the list beside that very sentence.
			// Both failures are the same shape: a sentence that names some clauses and expects the reader
			// to infer the rest. So each clause is named on the side it is actually on — which is also why
			// issue #269 gave the uncorroborated clauses a section rather than dropping them out of the
			// reading. The three sections are disjoint and cover every clause the module can evaluate AND
			// get an answer about; a clause NO evaluable rule renders (an unrecognised rule type, a rule
			// with no token) is listed and claimed by none of them. Per CLAUSE and not per rule — where an
			// evaluable rule renders the same string, that string is claimed; see ContraindicationSections,
			// which carries why that is pre-existing rather than issue #310's.
			appendSection(sb, RECORDED_READING_LEAD, contraindications.recorded);
			appendSection(sb, NOT_RECORDED_READING_LEAD, contraindications.notRecorded);
			// Third and last of the reading's sections, after the two that make a claim: it makes none —
			// see UNCORROBORATED_READING_LEAD and corroborated(). Last rather than first because a model
			// reading forward meets what the chart says before what it only appeared to say.
			appendSection(sb, UNCORROBORATED_READING_LEAD, contraindications.uncorroborated);
		}
		appendSection(sb, " Contraindicated with: ", contraindications.clauses);

		OrderedInteractions interactions = orderedInteractionNotes(ref, context, orderEntries, findings);
		List<InteractionNote> ordered = interactions.ordered;
		int withheld = 0;
		if (!ordered.isEmpty()) {
			// Cap what is *rendered* into the prompt, not what is parsed: a broad interaction
			// dataset (e.g. the ddinter source's Warfarin, ~934 partners) would otherwise write
			// tens of thousands of tokens into a single citable line and blow the LLM context
			// window. The safety validator still reads every interaction off the entry, so this
			// only bounds the grounding text. How many were withheld is reported on the
			// RecordMapping, never in this text — see RenderedReference.
			List<String> shown = new ArrayList<String>();
			int used = 0;

			// Segment 1 — the partners this patient is actually on whose rules the floor ADMITS, which
			// since issue #357 is the qualifier that distinguishes this segment from the next rather
			// than from the tail. Never invisible: the full note while the budget allows, else the
			// compact "name (Severity)" form. Dropping one of these is how the chip and the prose come
			// to disagree, which is the whole defect this ordering exists to fix, so the budget yields
			// to them rather than the reverse. Bounded by the patient's own active-drug list, not by
			// the dataset's breadth.
			for (int i = 0; i < interactions.promotedCount; i++) {
				InteractionNote n = ordered.get(i);
				String piece = shown.isEmpty() || used + n.full.length() <= MAX_INTERACTION_RENDER_CHARS
						? n.full : n.compact;
				shown.add(piece);
				used += piece.length() + 2;
			}

			// Segment 2 — the partners the chart names whose rules the severity floor filtered
			// (issue #357). Never invisible, for the reason segment 1 is not: the record's job here is
			// to say which of the patient's own drugs this entry is filed against, and the floor's
			// judgement is about the CHIPS rather than about whether her chart is worth naming.
			//
			// The FIRST carries its full note and the rest are compact, which is not the budget rule
			// segment 1 uses and is not a smaller version of it. At the shipped floor every note in
			// this segment is the same sentence — DDInter rates 42,415 of the knowledge base's rows
			// Unknown and files no mechanism for any of them, so each renders "<name> (Unknown
			// severity interaction (DDInter 2.0; no mechanism description on file).)" — and repeating
			// it is how a real polypharmacy record spends its whole budget saying one thing. Measured
			// through the real injectRecords over the SHIPPED knowledge base, a patient on the first 25
			// of Metformin's 310 Unknown-rated partners asked "is it safe to give metformin?": the
			// section is 1053 characters and states that sentence ONCE, against 2663 characters and 24
			// copies of it if every member renders full. Full once states what the source says; compact
			// after it states which drugs it says it about, which is the part that differs.
			//
			// Every member of this segment has a token or an ATC by construction — that is what made
			// namesActiveDrug true of it — so unlike the tail below it can never hold a rule with no
			// name to shorten to, and "compact" here is always the short form.
			int tailStart = interactions.tailStart();
			for (int i = interactions.promotedCount; i < tailStart; i++) {
				InteractionNote n = ordered.get(i);
				String piece = i == interactions.promotedCount ? n.full : n.compact;
				shown.add(piece);
				// Kept in step even though nothing downstream reads it on this path — the only reader
				// of `used` is the branch below that runs when this loop did not, so this is a running
				// total maintained for the next reader rather than a live one. Stop maintaining it and
				// every test still passes, which is why it says so here.
				used += piece.length() + 2;
			}

			// Segment 3 — the dataset tail. It exists because this entry is also the only reference
			// material the model has about the drug in general, so the record must not read as if
			// the patient's own overlap were the drug's only interaction. What it does NOT need to
			// do is put mechanism prose for drugs this patient has nothing to do with in front of a
			// model that reports what it can see: measured live (issue #117), a patient on
			// simvastatin asked about erythromycin got the correct simvastatin finding in sentence
			// one and then ~1150 further characters reciting the ivosidenib and ixabepilone notes —
			// which rendered only because a short promoted note left budget to spend. The tail's job
			// is breadth, and one partner named with its severity states breadth; the mechanism text
			// is what is actionable for a partner the patient is actually on, and #117 also records
			// this quantised model garbling long verbatim copies, so every irrelevant paragraph
			// offered is a paragraph of mangled clinical prose a clinician may be shown.
			//
			// So: with anything patient-specific already shown, exactly one representative, in the
			// compact "name (Severity)" form, and in its OWN section under DATASET_TAIL_LEAD rather than
			// as the last item of the list her partners are in (issue #564, whose capture shows the
			// model reading that list whole and reporting the stranger as one of her interactions) —
			// with one operator-authored exception, since
			// InteractionNote keeps the full text for a rule carrying no token and no ATC (there is no
			// name to shorten to), so such a row can still land a full paragraph in this slot. That
			// stays inside this segment's own one-note overshoot; it just is not always ~20 chars.
			//
			// With NOTHING patient-specific the same compact form is used, for up to
			// MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC of them (issue #355). Until it this branch
			// spent the whole budget on full notes, on the rationale that the general material IS the
			// record's content when nothing is patient-specific — which the reproduction on that issue
			// falsifies: "Can I give this patient Metformin for diabetes?" is patient-specific, and what
			// 1500 characters bought was mechanism prose about the head of an alphabetical list, which
			// the model recited. The count differs from the other branch's ONE because the tail is then
			// the whole record and one name would read as this drug's only interaction; see that
			// constant. The rules are ordered most severe first for this branch and only this one, in
			// orderedInteractionNotes, so the cap does not evict the entry's worst partner.
			//
			// The budget still bounds the loop, because the operator-authored exception above applies
			// to each of those rows too: a labelless rule contributes a paragraph rather than a name, and
			// the cap counts rules rather than characters.
			// And the first piece still renders however long it is: the pre-existing "at least one
			// interaction is always shown" guarantee.
			//
			// The condition is "anything patient-specific", not "anything promoted", and issue #357 is
			// why it has to be: with the promoted count alone, a record whose only chart-named partner
			// was floor-filtered took the branch meant for a record with nothing patient-specific to
			// say, and the breadth this segment exists to supply was never rendered at all.
			//
			// MAX_INTERACTION_RENDER_CHARS is a soft budget, and say what actually bounds the
			// overshoot rather than counting notes: the two patient-specific segments are bounded by
			// the patient's own active-drug list and NOT by the budget — neither drops a member, which
			// is what "never invisible" means — and this one adds at most one note on top. So a chart
			// with many of an entry's own partners on it overshoots by however many those are, and none
			// of them is withheld — that is the same trade segment 1 has always made, extended to a
			// second segment. ADR Decision 66 carries the measurement and the arrangement it was taken
			// on. What is bounded by the budget is the general material, which is this segment's
			// business alone.
			if (interactions.nothingPatientSpecific()) {
				for (int i = 0; i < ordered.size()
						&& shown.size() < MAX_TAIL_PARTNERS_WHEN_NOTHING_PATIENT_SPECIFIC; i++) {
					String n = ordered.get(i).compact;
					if (!shown.isEmpty() && used + n.length() > MAX_INTERACTION_RENDER_CHARS) {
						break;
					}
					shown.add(n);
					used += n.length() + 2;
				}
			}
			appendSection(sb, " Interactions: ", shown);
			withheld = ordered.size() - shown.size();

			if (!interactions.nothingPatientSpecific() && tailStart < ordered.size()) {
				appendSection(sb, DATASET_TAIL_LEAD,
						Collections.singletonList(ordered.get(tailStart).compact));
				withheld--;
			}
		}

		// The dataset attribution and the withheld count leave with the RenderedReference instead of
		// being appended here: everything in this string is quotable, and the model quoted both into
		// clinician-facing answers (issue #117). Trimmed and blank-coalesced for the same reason the
		// sections above are — the dataset is operator-editable.
		String source = DrugSafetyText.firstNonBlank(ref.getSource());
		return new RenderedReference(sb.toString(), source != null ? source.trim() : null, withheld,
				new ArrayList<String>(ceilings.values()));
	}

	/**
	 * @return the clause saying which row of a substance this record describes, or the empty string when
	 *         this response names that substance by the very row being rendered — which is every record
	 *         of a one-row substance, and so every record any BUNDLED CURATED dataset can produce.
	 *
	 *         <p><b>Issues #237 and #259.</b> The row a record renders is {@link DrugReference#canonicalRow}'s,
	 *         a fold over the dataset that cannot see the chart; the row every CHIP names is
	 *         {@link DrugSafetyValidator#interactionSubject}'s, which ranks the patient's own record
	 *         first (issues #187, #194, #206). So wherever the chart names a non-canonical row, one
	 *         response called one substance two things, in two citable records:
	 *         <pre>
	 *         [4] Drug reference — Dexamethasone (ATC …)
	 *         [5] Safety finding — Dexamethasone (ophthalmic): … interacts with active order phenytoin
	 *         </pre>
	 *         Measured 2026-08-14 over the shipped 19 MB KB through the real {@code injectRecords} and
	 *         the real {@code validate}: 104 of its 129 multi-row substances, being every one that could
	 *         be posed with both a record and a chip. Re-measure before relying on the figure.
	 *
	 *         <p><b>#259 is the same split reaching a NUMBER</b>, and a number is worse: the record
	 *         renders the canonical row's age band, so a clinician reading the cited record sees
	 *         {@code maximum 3000 mg/day} beside a chip that warned at the charted row's 2000, with
	 *         nothing saying whose 3000 that is. This clause says whose it is, and the record's headline
	 *         ceiling stays its own row's, exactly as issue #244 kept the chip's. It is <b>not</b> the
	 *         whole of #259: naming the row does not put the chip's 2000 into the citable evidence, which
	 *         is {@link #otherRowDosing}'s half and the reason that method exists beside this one.
	 *
	 *         <p><b>Rendering the CHARTED row instead was measured and declined.</b> Over the same KB,
	 *         drawing the patient's partner from the canonical row, a record rendered from the charted
	 *         row fails to name that partner in <b>74 of 129</b> families against 0 for the canonical row
	 *         — the route-unspecified row is the one carrying the breadth, which is why
	 *         {@code canonicalRow} was the right choice for issue #163 and still is. Swapping the row
	 *         would trade a naming fix for a coverage loss, and would move every citation's
	 *         {@code resourceId} besides. So this changes no row's turn to be rendered; what it changes
	 *         is that the record SAYS which row it is.
	 *
	 *         <p><b>Worded as a CONTRAST</b>, and the wording is issue #244's rather than a new one —
	 *         {@code DrugSafetyValidator.ceilingAttribution} solved this exact problem for the chip and
	 *         its reasoning transfers whole: a bare second name reads as a second formulation in play,
	 *         while naming both rows and saying which claim attaches to which leaves the sentence a fact
	 *         about the DATASET, which is what it is. The guard is literally shared
	 *         ({@link DrugSafetyValidator#worthNamingApart}) rather than restated, because the case it
	 *         exists for is the same one: an operator-editable file may put two rows under ONE display
	 *         name, for which "for X, not for X" is a contradiction shown to a clinician.
	 *
	 *         <p><b>NOT gated on the {@code drugSafety.*} switches</b>, which is the opposite of the
	 *         patient-specific reading rendered a few lines above it and so has to be said rather than
	 *         left to look like an oversight. Issue #208's reading ADDS a claim about the patient and is
	 *         the record's half of a chip, so with the chips off it would be prose with no chip and it
	 *         stands down with them ({@link #statesTheChartsContraindicationReading}). This clause does
	 *         the reverse: it NARROWS a claim the record makes anyway — the ceiling, the notes and the
	 *         drug's name are rendered whatever those switches say. Gating a correction on a switch ships
	 *         the UNCORRECTED sentence whenever the switch is off, which is issue #259 reachable by
	 *         configuration. {@code ReferenceRecordRowAttributionToggleContextTest} pins both switches,
	 *         with the #208 reading standing down in the same record as the witness that the toggle
	 *         really moved.
	 *
	 *         <p><b>A null {@code subject} is the common case, not a defensive check.</b> It is
	 *         {@link #chartAnchoredSubject}'s "the chart names no row of this substance in particular" —
	 *         which covers every one-row substance, every patient with nothing charted for the drug, and
	 *         a null context, since an empty recorded-name set ties every row and leaves the answer to
	 *         the fold. That is what keeps this sentence's "the row this patient's record names"
	 *         truthful: it is printed only where a recorded name out-claimed the other rows.
	 */
	private static String rowAttribution(DrugReference ref, DrugReference subject) {
		// Only where the DATASET declared these rows one substance. Otherwise the group was keyed on
		// getId() — matchingEntries' documented fallback for a source publishing no substance name — and
		// a curated file may repeat an id (the parse drops an entry only for a blank id or name, and no
		// validity rule reports a duplicate). Two rows sharing an id are one CITABLE entity and not
		// necessarily one substance, so the sentence's "filed separately for the same substance" would
		// claim something the file never said. Silence there costs nothing: the record renders exactly as
		// it did before issues #237/#259.
		if (subject == null || ref.substanceKey() == null) {
			return "";
		}
		// getName(), NEVER displayLabel(): the synonym-augmented label is that method's chip-display
		// vocabulary, and DrugSafetyChipLabelChartTest.displayLabelNeverLeaksIntoTheRenderedRecordText pins it
		// out of THIS record's text — which is the property to cite, not "it never enters prompt text",
		// a claim displayLabel's own javadoc used to make and which the safety_finding record falsifies
		// (renderFinding copies a chip detail verbatim). This clause is prompt text like the rest of it,
		// and it must name the rows the way the header above names them or the sentence would contrast a
		// name the record never uses.
		// (That is why worthNamingApart takes two strings rather than two rows: the chip supplies its
		// display vocabulary and the record its prompt vocabulary, and only the comparison is shared.)
		String rendered = ref.getName();
		String named = subject.getName();
		if (!DrugSafetyValidator.worthNamingApart(rendered, named)) {
			return "";
		}
		// "Published BY THIS DATASET for", not a bare "Published for": the shorter form reads as a
		// clinical claim — "indicated for X, not for Y" — which is a licensing statement this module has
		// no basis for and the opposite of what the sentence means. Naming the dataset is what keeps the
		// attribution a fact about where the row was FILED, which is the same reason
		// DrugSafetyValidator.ceilingAttribution says "a ceiling this dataset publishes for".
		return " Published by this dataset for " + rendered + ", not for " + named + " — the row this "
				+ "patient's record names, filed separately for the same substance.";
	}

	/**
	 * @return one item per OTHER row of {@code ref}'s substance that publishes dosing for this patient's
	 *         age differing from {@code band}'s, naming the row and its numbers — empty for every one-row
	 *         substance, which is every entry of every bundled dataset and of every {@code ddinter} file.
	 *
	 *         <p><b>Issue #259, the numeric half.</b> {@link #rowAttribution} says WHICH row a record
	 *         describes, which settles a name. It does not settle a NUMBER: the record rendered one row's
	 *         band alone while {@code DrugSafetyValidator.addOverdose} reads the band of the subject row
	 *         AND of every sibling — so a response could carry {@code maximum 3000 mg/day} as its citable
	 *         reference beside a chip warning at another row's 2000, and a clinician reading the record
	 *         had no route to the number the warning used. The asymmetry is the defect rather than either
	 *         surface's choice of row, so the record is given the row set the chips already fold. No row's
	 *         turn to be RENDERED changes — that was measured and declined (see {@link #rowAttribution}).
	 *
	 *         <p><b>The guard is deliberately NOT {@link DrugSafetyValidator#worthNamingApart}</b>, which
	 *         {@link #rowAttribution} shares with {@code DrugSafetyValidator.ceilingAttribution}. That
	 *         predicate asks whether CONTRASTING two rows would say anything, and "for X, not for X" is a
	 *         contradiction. This is an ENUMERATION under a lead that already says these are other rows,
	 *         so an item whose name folds to the record's own still says something actionable — a
	 *         different number — and staying silent there would keep the defect in the one dataset shape
	 *         where the chip's own attribution is also silent, i.e. where this record is the reader's only
	 *         route to the ceiling. Asking one question with the other's predicate is the conflation
	 *         drugsafety's CLAUDE.md's ATC bullet forbids, one feature along; the name is checked for BLANKNESS only,
	 *         which is the degradation every section of this record takes on an operator-editable dataset.
	 *
	 *         <p><b>What bounds it, each bound load-bearing.</b> Only where the dataset declared these
	 *         rows one substance ({@link DrugReference#substanceKey()} non-null) — the {@code getId()}
	 *         fallback groups rows a file never called one substance, and "other rows of this substance"
	 *         would then claim that about a number. Only bands matching the patient's age, which is the
	 *         record's existing rule and not a new one ({@code config.xml}: a pediatric maximum is never
	 *         surfaced for an adult query). Only rows whose numbers DIFFER from the rendered row's,
	 *         compared as the strings this record would print — so "differs" means "would say something
	 *         different" rather than "differs in a double", and a substance whose rows agree pays nothing.
	 *         And only the rows THIS PASS resolved, never a walk of the dataset: a record is not a
	 *         formulary, and issue #163 exists because near-duplicate row material crowds the chart out of
	 *         the prompt.
	 *
	 *         <p><b>Why DOSING crosses rows here while interaction PARTNERS do not.</b> The two look like
	 *         an inconsistency and are not: {@code RenderedReference.withheldInteractions} records that a
	 *         partner carried only by a sibling row is absent from this record, and it stays absent. What
	 *         separates them is size, which is issue #163's whole subject — one sibling's dosing is one
	 *         clause, while a sibling's partner list is the thing that reaches
	 *         {@link #MAX_INTERACTION_RENDER_CHARS} on its own (the {@code ddinter} source's Warfarin row
	 *         publishes ~934). Widening this to partners would spend the budget #163 exists to protect;
	 *         that is the reason, and not that a sibling's partners would be less true.
	 *
	 *         <p><b>The phrasing is load-bearing outside this class, and newly so.</b> The model may recite
	 *         a record it is told to cite, so a ceiling here can arrive back in the ANSWER that
	 *         {@code DrugSafetyValidator} parses for a prescribed dose. Its {@code LIMIT_CUE} reads a
	 *         number as a ceiling only when a cue ({@code maximum}, {@code up to}, {@code no more than} …)
	 *         sits BEFORE it, so every number here keeps the {@code "maximum N mg/day"} order the rendered
	 *         row's own sentence uses; written {@code "N mg/day max"} a recited ceiling becomes a stated
	 *         dose.
	 *
	 *         <p>Why that guard did not matter before and does now: dose attribution is CLAUSE-scoped and
	 *         alias-anchored, and the rendered row's dosing sentence carries no drug name, so its ceiling
	 *         is attributed to nobody however it is worded. An item here is the first sentence THIS CLASS
	 *         composes that pairs a row's NAME with a published ceiling inside one clause — dataset free
	 *         text can of course pair anything, and always could. It always pairs a row with its OWN
	 *         ceiling, so
	 *         the figure can exceed something only where the SUBJECT row is a different row publishing a
	 *         stricter one — measured, not argued: mutating {@code maximum} out of {@code LIMIT_CUE} left
	 *         this file green until a fixture pair shaped that way existed, and then produced
	 *         {@code "The stated Nitrofurantoin dose ~200 mg/day exceeds the 100 mg/day maximum"} from a
	 *         record nobody had prescribed anything from.
	 *         {@code ReferenceRecordSubstanceCeilingsTest.aRecitedRecordIsReadAsCeilingsAndNotAsADose}
	 *         feeds this record back through the real {@code validate} and is what pins it.
	 *
	 *         <p><b>The residue, stated rather than discovered.</b> The chips' post-answer pass can also
	 *         resolve rows the ANSWER's own wording names, which no pre-answer record can carry — it is
	 *         written before the answer exists. So this closes every shape reachable from the pass that
	 *         writes the record, and the bound is the rows that pass resolved
	 *         ({@code DrugSafetyValidator.resolvedSubstanceRows}, which the ANSWER still widens
	 *         deliberately per issue #175). This used to cite
	 *         {@code DrugSafetyValidator.SubstanceSubjects} as recording the same bound, and since issue
	 *         #238 it no longer does: what a substance is CALLED is now folded over the question's and the
	 *         orders' rows alone, so the two passes no longer differ over the ANSWER when they name a
	 *         substance, while still differing over which rows are in play — which is the bound this
	 *         residue is about. "No longer differ over the answer" and not "agree": each pass reads the
	 *         chart itself, which {@code DrugSafetyValidator.SubstanceSubjects} records.
	 *
	 * @param band the rendered row's own band for this patient, or null when it publishes none — in which
	 *        case every sibling band differs, which is the starker form of the same defect: the record
	 *        carried no number at all while {@code anyActionableBand} let a chip warn on a sibling's
	 */
	private static List<String> otherRowDosing(DrugReference ref, List<DrugReference> rows,
			DrugReference.AgeBand band, Integer age, SortedMap<Double, String> ceilings) {
		List<String> items = new ArrayList<String>();
		// Asked of the RENDERED row alone, and that is sufficient rather than lax — but only because of
		// something invisible here: `collect` keys a declared substance on substanceKey(), which is a
		// LIST, and the fallback on getId(), which is a String. The two can never collide, so a group
		// whose rendered row declares a substance holds only rows sharing that same declared key. Were
		// substanceKey() ever to return a String, an entry whose id equals another entry's substance name
		// would join that group and this loop would call it a row of the same substance.
		if (ref.substanceKey() == null) {
			return items;
		}
		String rendered = band != null ? dosingNumbers(band) : null;
		for (DrugReference row : rows) {
			// Identity, not equals: DrugReference defines none, and the rendered row is one of these
			// objects rather than a copy of it.
			//
			// NOT independently observable, said rather than left to look tested: removing this skip
			// reddens NOTHING (mutated 2026-08-18), because the rendered row's own numbers are by
			// construction the ones the difference test below excludes, and where it publishes no band for
			// this age the null check above drops it. It is kept as the loop's own statement of what
			// "other rows" means rather than as insurance the suite checks — a future edit to that
			// difference test would otherwise decide, silently, whether a record can name itself.
			if (row == ref || DrugSafetyText.isBlank(row.getName())) {
				continue;
			}
			DrugReference.AgeBand other = row.bandForAge(age);
			if (other == null) {
				continue;
			}
			String numbers = dosingNumbers(other);
			if (numbers.equals(rendered)) {
				continue;
			}
			// No de-duplication of identical items, deliberately. Two rows of one substance carrying the
			// same name AND the same numbers would print twice, and that is a bad-DATA shape — a duplicated
			// row — which drugsafety's CLAUDE.md's validity bullet says belongs to DrugReferenceValidity as one rule
			// with one remedy, not to a guard at the one call site that happens to notice it. No rule
			// reports it today; if one is added, this needs no change.
			items.add(row.getName() + " " + numbers + " (ages " + other.getMinYears() + "-"
					+ other.getMaxYears() + ")");
			// AFTER the add and inside the same branch, so the mapping's list is a claim about the
			// items this section actually states (issue #276). A row any skip above dropped is a row
			// this record does not name, and a ceiling collected past one of them would be a number
			// no reader of this record can find. Move this call above them and it collects those.
			collectCeiling(ceilings, other);
		}
		return items;
	}

	/** @return the numbers a band publishes, in the vocabulary this record states them in — shared by the
	 *          rendered row's own dosing sentence and by every row {@link #otherRowDosing} names, so the
	 *          two cannot come to word one dataset's ceilings two ways, and so "these rows publish the
	 *          same dosing" can be asked as "these would print the same". The rendered row's sentence adds
	 *          the missing-daily-maximum advice around this; a sibling item does not repeat advice. */
	private static String dosingNumbers(DrugReference.AgeBand band) {
		StringBuilder sb = new StringBuilder(DrugReference.formatNumber(band.getMgPerKgMin())).append("-")
				.append(DrugReference.formatNumber(band.getMgPerKgMax())).append(" mg/kg per dose");
		String ceiling = dailyCeiling(band);
		if (ceiling != null) {
			sb.append(", maximum ").append(ceiling);
		}
		return sb.toString();
	}

	/** @return the daily ceiling {@code band} publishes, spelled as this record states it and WITHOUT
	 *          the {@code "maximum "} cue in front of it — or null where the band publishes none. That
	 *          is the same condition under which {@link #dosingNumbers} says nothing about a daily
	 *          maximum, and, for the RENDERED row alone, the one under which {@link #render} appends
	 *          its "no pediatric daily maximum published" advice instead.
	 *
	 *          <p><b>It is one expression serving two consumers, and that is the point</b> (issue
	 *          #276). {@link #dosingNumbers} appends it to the text a model reads; {@link #collectCeiling}
	 *          puts it on the mapping a post-answer check compares against that text. Written twice
	 *          they could come to spell one dataset's ceiling two ways, and the check would then ask
	 *          whether an answer states a string the record never contained — silently, and
	 *          fail-open, since a needle nothing matches reports nothing.
	 *
	 *          <p><b>The spelling is MACHINE-generated, and a consumer relies on that.</b> It is
	 *          {@code formatNumber} of a double, never a string the dataset supplied, so equal
	 *          ceilings give byte-identical needles and {@code DosingCeilingFidelityCheck} can
	 *          memoise on the raw phrase without folding its case — unlike its sibling, whose needle
	 *          is an operator-authored rating and which folds for that reason. Take a spelling from
	 *          the dataset here and that memo silently degrades.
	 *
	 *          <p>The cue is deliberately NOT part of it. The needle has to survive being quoted out
	 *          of the record's own sentence and into the model's, where the words in front of the
	 *          number are the model's own; what must survive is the number and its unit. */
	private static String dailyCeiling(DrugReference.AgeBand band) {
		if (band.getMaxDailyDoseMg() <= 0) {
			return null;
		}
		return DrugReference.formatNumber(band.getMaxDailyDoseMg()) + " mg/day";
	}

	/**
	 * Records the ceiling {@code band} publishes into {@code into}, keyed on the NUMBER so the map
	 * orders strictest-first and collapses two rows publishing one ceiling into one entry — issue
	 * #276.
	 *
	 * <p><b>Called only where the text states that ceiling, never where a band merely publishes
	 * one.</b> The mapping's list is a claim about what this RECORD says, so a row whose item
	 * {@link #otherRowDosing} skipped, or a rendered row whose dosing sentence {@link #render} did
	 * not append, contributes nothing. Deriving the list from the bands instead would carry ceilings
	 * the record does not state, and the check downstream would report an answer for not quoting a
	 * number it was never given.
	 *
	 * <p><b>The key is the double and never the spelling</b>, which is what makes "strictest first"
	 * true rather than approximately true: as strings a ceiling of {@code 300} sorts before one of
	 * {@code 50}, and a reversed list silences the check on exactly the arrangement it exists for.
	 * {@code DosingCeilingFidelityTest.theCeilingsAreOrderedByNUMBERAndNotByTheirSpelling} is what
	 * holds that, over a fixture built for it — no pair in the ceilings fixture orders differently
	 * the two ways, so before it existed a sort of the spellings was green.
	 *
	 * <p><b>Not every part of the call-site discipline is independently observable, said rather than
	 * left to look tested.</b> Moving this call above {@link #otherRowDosing}'s blank-name skip, or
	 * above its "these rows would print the same numbers" skip, reddens nothing on today's fixtures:
	 * the second collapses into this map's own key, and no fixture carries a row with a ceiling and
	 * no name. The placement is the loop's statement of what the list means — the ceilings a reader
	 * of this record can find in it — rather than insurance the suite checks.
	 */
	private static void collectCeiling(SortedMap<Double, String> into, DrugReference.AgeBand band) {
		String ceiling = dailyCeiling(band);
		if (ceiling != null) {
			into.put(Double.valueOf(band.getMaxDailyDoseMg()), ceiling);
		}
	}

	/** Appends one section of a rendered record — {@code lead}, the items joined by the {@code "; "}
	 *  every section of this record separates its items with, and the full stop — or NOTHING when there
	 *  are no items. Every section obeys that rule for the same reason: an empty
	 *  "Recorded for this patient: ." states nothing and spends prompt budget saying it, and the dataset
	 *  is operator-editable so any section can arrive empty. Written out four times before issue #208
	 *  needed a fifth, and #259 a sixth ({@link #otherRowDosing}, whose emptiness is the common case). */
	private static void appendSection(StringBuilder sb, String lead, Collection<String> items) {
		if (!items.isEmpty()) {
			sb.append(lead).append(String.join("; ", items)).append(".");
		}
	}

	/** The contraindication half of a rendered record: every distinct clause the entry's rules render
	 *  (issue #310), and that list
	 *  split by what the patient's own chart records. One value rather than four calls because all four
	 *  are computed in ONE walk of the rules — the reading's sections are selections FROM the clauses,
	 *  keyed on the same collapsed rule, so recomputing any of them beside the others is how a record
	 *  comes to mark a clause it does not carry (or carry one it cannot mark).
	 *
	 *  <p>All three reading sections are empty where the injection may state no reading at all
	 *  ({@link #statesTheChartsContraindicationReading}), so no consumer can read a partition that was
	 *  never computed. Otherwise they are subsets of {@code clauses} in clause order and pairwise
	 *  disjoint — the order held by {@link #inClauseOrder} since issue #310, rather than by a repeat
	 *  standing in the list where the per-key walk would otherwise have reached the two out of turn —
	 *  and together they are every clause but ONE shape: a clause NO evaluable rule renders is in the
	 *  LIST and in no section, because the record may not say a patient does not have something nobody
	 *  checked.
	 *
	 *  <p><b>That exception is about the CLAUSE and not about the RULE, and the difference is a
	 *  residue.</b> Where a rule {@link DrugSafetyValidator#evaluatesAgainstTheChart} rejects renders a
	 *  string an evaluable rule renders too, the string takes the evaluable rule's section — so the
	 *  denial can cover words one of their authoring rules was never put to the chart. That is issue
	 *  #208 item 2's own shape and it is PRE-EXISTING rather than issue #310's: it arrives with issue
	 *  #308, which resolves these sections over clause TEXT. Tapentadol in {@code
	 *  drug-reference-cross-key-clause-order.json} — whose rules 1 and 3 render one string, the first of
	 *  them typed {@code diagnosis} — has that string in its denial at {@code 28dbed9d} as well, so the
	 *  MEMBERSHIP is unchanged and only the second, unclaimed copy that used to stand in the LIST is
	 *  gone. {@code InjectedContraindicationClauseTest.theDenialAndTheHedgeAreListedInTheClausesOwnOrderToo}
	 *  renders it. Closing it means subtracting the unevaluable keys' strings from the
	 *  denial, which is a change to what the record CLAIMS and wants its own issue.
	 *
	 *  <p>Issue #269 did
	 *  not change WHAT is excluded — the clause it moved was in the recorded section, which was the
	 *  defect — and gave it a section of its own: {@code uncorroborated}, a clause the chart matched
	 *  that {@link #corroborated} could not support, which is neither a claim nor a denial. */
	private static final class ContraindicationSections {

		private final Collection<String> clauses;

		private final Collection<String> recorded;

		private final Collection<String> notRecorded;

		private final Collection<String> uncorroborated;

		ContraindicationSections(Collection<String> clauses, Collection<String> recorded,
				Collection<String> notRecorded, Collection<String> uncorroborated) {
			this.clauses = clauses;
			this.recorded = recorded;
			this.notRecorded = notRecorded;
			this.uncorroborated = uncorroborated;
		}
	}

	/**
	 * @return one clause per distinct rendered STRING over the contraindication keys of {@code ref} —
	 *         the keys being {@link DrugSafetyValidator#contraindicationFinding}'s, the very method the
	 *         chip ledger keys on, which is the {@code (type, token)} pair normalized except for an
	 *         ALLERGY rule naming the entry it is filed on, which is keyed on the SUBSTANCE (issue
	 *         #146). Each clause carries the distinct notes its rows authored, in dataset order; two
	 *         KEYS rendering one string are one clause, which is issue #310 below.
	 *
	 *         <p><b>Issue #190 item 1.</b> This rendered one clause per ROW while
	 *         {@code DrugSafetyValidator.ContraindicationChips} raised one chip per rule, so an entry
	 *         filing one rule twice put two clauses in the record beside one chip and the model was told
	 *         the drug has two contraindications where the deterministic layer had found one. Keyed on
	 *         the rule the CHIP compares, so neither side can partition the entry's rules differently —
	 *         which is why the exception issue #146 added on that side had to be added here too, and why
	 *         a future change to that key belongs in both places or in neither. What the LIST then does
	 *         with those keys is the issue #310 paragraph below, and it is where the two COUNTS come
	 *         apart.
	 *
	 *         <p><b>Issue #310 — one clause per rendered STRING, and not per key.</b> The keys are per
	 *         RULE, and two rules of one entry can land on different keys carrying one note: an allergy
	 *         rule and a condition rule may both be authored with it, which is a natural way to say
	 *         "recorded either way" and is the shape the walk's own section comment names. The list then
	 *         read {@code opioid reaction; opioid reaction} — a model told in citable evidence that the
	 *         drug has two contraindications where the operator authored one clinical fact, which is
	 *         issue #190 item 1's harm one collapse unit along. The identity is exact equality of the
	 *         rendered clause, the same one the three sections below have resolved over since issue
	 *         #308, so what this record treats as one statement it treats as one statement in both
	 *         places.
	 *
	 *         <p><b>Not containment, and what that leaves standing.</b> A key whose clause CONTAINS
	 *         another key's still renders both: where a key folds two rules its clause is the em-dash
	 *         JOIN, so {@code opioid reaction} beside {@code opioid reaction — other reaction} is two
	 *         clauses and stays two, with the shared words read twice. Reading the containment rule
	 *         across keys would be wrong twice over. It drops a genuinely distinct clause wherever one
	 *         operator note is a substring of another — {@code bleeding} inside {@code active
	 *         gastrointestinal bleeding} — dropping an instruction this record is the only place the
	 *         prompt carries. And where those two strings are in DIFFERENT sections, the shorter one is
	 *         not merely dropped from the LIST: {@link #inClauseOrder} then filters it out of its
	 *         SECTION as well, so a chart reading the module had established stops being stated at all,
	 *         silently. The witness is Levoketoconazole in {@code
	 *         drug-reference-collapsed-key-joined-clause.json}, whose {@code opioid reaction} clause is
	 *         RECORDED while the joined clause containing it is the hedge: put a containment rule over
	 *         {@code clauses} and its recorded section is gone. {@code
	 *         InjectedContraindicationClauseTest.aClauseAnotherKeyMerelyCONTAINSIsStillItsOwnClause}
	 *         asserts that section FIRST for this reason. The {@code contains} check
	 *         {@link DrugSafetyValidator#contraindicationClauses} makes is safe for the opposite reason:
	 *         it is WITHIN one key, where the two rows report one rule.
	 *
	 *         <p><b>What it does to the count beside the chips.</b> This entry's clause count can now be
	 *         LOWER than the number of contraindication chips it raises — two matched rules of different
	 *         keys carrying one note are two chips and one clause. {@code
	 *         InjectedContraindicationClauseTest}'s class javadoc is canonical for why that is not issue
	 *         #190 item 1 reversed.
	 *
	 *         <p>Both halves of issue #310 are pinned in that class —
	 *         {@code twoRulesOfOneEntrySharingANoteRenderThatClauseOnce} and
	 *         {@code aClauseTwoKeysRenderIsListedOnceWithAnotherClauseBetweenThem} for the list,
	 *         {@code aRecordStatingNoReadingStillRendersASharedNoteOnce} and {@code
	 *         aRecordWithNoPatientContextStillRendersASharedNoteOnce} for the list where no reading is
	 *         stated because the chart was not read or there is no context (issue #407) — the two
	 *         {@code drugSafety} switches are pinned in {@code
	 *         InjectedContraindicationReadingToggleContextTest} because they are global properties —
	 *         {@code aReadingSectionIsListedInTheDeduplicatedClausesOwnOrder} for the RECORDED section's
	 *         order and {@code theDenialAndTheHedgeAreListedInTheClausesOwnOrderToo} for the other two.
	 *         {@code clausesDifferingOnlyInCaseOrSpacingAreEachTheirOwnClause} and {@code
	 *         aClauseAnotherKeyMerelyCONTAINSIsStillItsOwnClause} hold the IDENTITY that de-duplication
	 *         uses. Mutate each and read the failures.
	 *
	 *         <p><b>Curated-source-only</b>, by construction rather than by measurement: neither
	 *         {@code ddinter} nor {@code atc} publishes contraindications at all, so only an
	 *         operator-authored file can file one rule twice — and the bundled seed does not (its four
	 *         ibuprofen rows are four distinct keys: since issue #146 the self-named allergy one is the
	 *         substance and the other three are their own {@code (type, token)}), so no shipped
	 *         rendering moves. {@code InjectedContraindicationClauseTest} pins both halves.
	 *
	 *         <p>Issue #310's condition is WIDER — one note on two KEYS, rather than one rule authored
	 *         twice — so it needed its own measurement rather than the paragraph above. Driving
	 *         {@link DrugSafetyValidator#contraindicationClauses} over
	 *         {@code DrugReferenceTestSupport.curatedService().getAll()} and over
	 *         {@code DrugReferenceTestSupport.shippedEntries()} on 2026-09-11 found no entry in either
	 *         whose keys render a duplicate clause: the bundled curated seed publishes 10
	 *         contraindication rules over its 4 entries, and the bundled DDI knowledge base publishes
	 *         none at all over its 2283 entries. So no shipped rendering moves for this either — but that is a
	 *         fact about the DATA on that date, not a property of the code, and an operator file is
	 *         exactly what it does not cover.
	 *
	 *         <p><b>Joined, not dropped</b>, and that is the deliberate difference from issue #174 site 2:
	 *         that collapse could discard a repeated row because the repeats were near-identical, while
	 *         two rows of one rule here carry two DIFFERENT operator-authored notes. The chip keeps only
	 *         the incumbent's (ties keep the incumbent, which
	 *         {@code ContraindicationRouteVariantTest.oneCuratedRuleAuthoredTwiceRaisesOneChip} pins), so
	 *         a record that dropped the sibling would remove that clinical instruction from the
	 *         deployment altogether — this record being the only place the prompt carries it. They are
	 *         joined with the em dash the module already attaches a note with, rather than with the
	 *         {@code "; "} that separates CLAUSES, so the join cannot read as a second contraindication.
	 *
	 *         <p>A rule whose note and token are both blank contributes nothing, exactly as before — the
	 *         dataset is operator-editable and every section must degrade to "skip that element" rather
	 *         than emit a literal {@code null}.
	 *
	 *         <p><b>Issue #208 item 2 — and which of them the patient's chart records, in the same
	 *         walk.</b> This record is the only reference material the prompt carries about the drug, so
	 *         the list stays the drug's whole list; what it may not do is leave a model unable to tell
	 *         the drug's properties from this patient's, because a model reports what it can see and
	 *         since issue #110 this record is citable evidence. Measured live on the 3.7.1 standalone:
	 *         a patient with no such condition on record got a record reading "Contraindicated with: …
	 *         active gastrointestinal bleeding", with no chip beside it. The predicate is
	 *         {@link DrugSafetyValidator#recordedContraindicationKind}, the chip arm's own, for the same
	 *         reason the KEY here is the chip ledger's own; and a clause is marked when ANY rule folded
	 *         into it matched, which is when the ledger raises a chip for that key. Since issue #269 the
	 *         positive marking additionally needs {@link #corroborated} of that rule, and a matched rule
	 *         it refuses takes a third section rather than either half — so the walk resolves each key as
	 *         a MAX over its rules, one corroborated rule carrying the key. Selecting
	 *         from the clauses in this walk rather than recomputing them afterwards is what keeps the
	 *         marked strings a subset of the rendered ones by construction.
	 *
	 *         <p><b>"When", and no longer "exactly when".</b> Since the active-order contraindication
	 *         arm became subject-matter scoped, a record rendered for an order the response is NOT about
	 *         can mark a clause the ledger raises no chip for: {@link #matchingEntries} admits an order
	 *         that merely shares a class with a question-named drug, and such an entry is not in the
	 *         drugs-in-play set, so its chip goes through that scoping while this marking does not. The
	 *         marking is a statement about the CHART and stays true either way, which is why it is not
	 *         gated here as well — this record must not report an absence it cannot substantiate
	 *         (issue #208 item 2), and scoping it would make it do exactly that. What the residue costs
	 *         is stated at {@link #preAnswerFindings}, where the prompt-versus-chip channels are
	 *         enumerated; it is unreachable on any bundled dataset.
	 */
	private static ContraindicationSections contraindicationSections(DrugReference ref,
			ContraindicationReading reading) {
		PatientClinicalContext context = reading.context();
		// The very key the chip ledger uses and the very clause the chip ledger's own corroboration fold
		// reads, from the very methods it uses, so "ALLERGY"/"Ibuprofen" and "allergy"/"ibuprofen" are
		// one rule here exactly as they are one chip there — including issue #146's exception, where an
		// allergy rule NAMING this entry is keyed on the substance because that is the fact it reports.
		// Shared rather than restated: a copy is how the two came apart when that exception was added,
		// two such rules under two aliases of one drug becoming one chip and two clauses, which is #190
		// item 1 re-opened one rule shape along. The chip's own key additionally carries the SUBJECT and
		// the patient's match, neither of which a record about the drug has any business consulting;
		// what has to agree is the collapse UNIT — and, since issue #308, the clause TEXT the three
		// sections below are resolved over, which DrugSafetyValidator.addContraindications reads to ask
		// this walk's own cross-key precedence question of the same strings.
		Map<Object, String> byRule = DrugSafetyValidator.contraindicationClauses(ref);
		// The rendered LIST, over the same string identity the three sections below resolve over — which
		// is the second of the two stages, and the one the list was left out of until issue #310. The map
		// is per KEY, and two keys of one entry may render one string, so "; ".join(byRule.values()) read
		// "opioid reaction; opioid reaction" for the "recorded either way" shape the walk below names. A
		// LinkedHashMap into a LinkedHashSet, so the survivor keeps the earlier key's slot and the list
		// stays in clause order. Outside `if (reading.states())` below deliberately, and gated on none of
		// that boolean's inputs either — issue #407, pinned per input by
		// InjectedContraindicationClauseTest.aRecordStatingNoReadingStillRendersASharedNoteOnce and
		// .aRecordWithNoPatientContextStillRendersASharedNoteOnce, and by
		// InjectedContraindicationReadingToggleContextTest.aSharedNoteIsListedOnceWhenAnswerValidationIsOff
		// and .aSharedNoteIsListedOnceWhenContraindicationWarningsAreOff.
		Set<String> clauses = new LinkedHashSet<String>(byRule.values());
		Set<Object> recordedRules = new HashSet<Object>();
		Set<Object> uncorroboratedRules = new HashSet<Object>();
		Set<Object> unevaluableRules = new HashSet<Object>();
		for (DrugReference.Contraindication c : ref.getContraindications()) {
			// A rule stating neither a note nor a token contributes no clause, so it is in no section:
			// the same emptiness contraindicationClauses skips, asked from the same method so the walk
			// and the clause list cannot come to disagree about which rules exist.
			if (DrugSafetyValidator.contraindicationClause(c) == null) {
				continue;
			}
			Object key = DrugSafetyValidator.contraindicationFinding(ref, c);
			if (DrugSafetyValidator.recordedContraindicationKind(c, context) != null) {
				// ANY rule of the collapsed key, because that is precisely when the ledger raises a chip
				// for it: two spellings of one rule are one clause and one chip, and the patient matching
				// either is the drug being contraindicated once.
				//
				// Which SECTION that key lands in is decided per rule and resolved as a MAX below, and the
				// max is not a formality: contraindicationFinding keys a self-named allergy rule on the
				// SUBSTANCE (issue #146), so two such rules of one entry under different tokens are one
				// clause, while corroborated() reads each rule's own token — so they can disagree, and one
				// corroborated rule of the key is enough for the key.
				//
				// SINCE ISSUE #308 THIS FOLD HAS A SECOND SPELLING, and a change here belongs in both
				// places: DrugSafetyValidator.addContraindications folds the same question for the
				// injected safety_finding, because that record states the answer too and the two must not
				// disagree about one chart. Deliberately NOT unified — this walk resolves keys no chip was
				// raised for, since a record renders the whole rule list with or without one — and
				// deliberately over the SAME unit, which is the point rather than an accident: this
				// entry's matched rules, keyed by contraindicationFinding, unscoped by subject matter.
				// BOTH STAGES of it, and the second is the one below rather than this one: the sections
				// are resolved over clause TEXT as well as over keys (uncorroborated.removeAll(recorded)),
				// so a fold stopping here leaves that walk stating a string as this chart's reading while
				// the finding beside it hedges the identical string. ADR Decision 44 records the units
				// that were tried first and what each printed.
				// Asked only where the record may state
				// the reading at all: otherwise no section is rendered, and asking would resolve the
				// patient's allergy list for a sentence nothing prints (see ContraindicationReading).
				if (reading.states() && !corroborated(ref, c, reading)) {
					uncorroboratedRules.add(key);
				} else {
					recordedRules.add(key);
				}
			} else if (!DrugSafetyValidator.evaluatesAgainstTheChart(c)) {
				// A rule this module cannot put to the chart at all — an unrecognised type, or no token to
				// look for. Not the same as "the chart says no", and the record may not say it is.
				unevaluableRules.add(key);
			}
		}
		// Walked in CLAUSE order, not in the order the matches were found: a rule authored twice can be
		// matched by its second spelling while its clause sits at the first's position, and a reading
		// that listed those out of order would be a section a reader cannot line up against the list. One
		// loop for all three, so they follow the clauses rather than agreeing with them. Since issue #310
		// that is finished by inClauseOrder below rather than by this loop alone: one loop still decides
		// MEMBERSHIP per key, but a key's position in a SECTION is not its position in the list once the
		// list de-duplicates across keys.
		//
		// SETS of clause TEXT, and the weaker claim yields: two rules of different keys may render the
		// same string — an allergy rule and a condition rule may carry one note, which is a natural way to
		// author "recorded either way" — and "Recorded for this patient: X. Not recorded for this patient:
		// X." is a record contradicting itself. Whichever section is true of the string is the one that
		// keeps it, and the recorded one is the one that can be true.
		//
		// Extended to three, in that order: of the two that remain, only the DENIAL can be false of the
		// string, so it is the one that yields. The uncorroborated section asserts nothing about the
		// patient, so it cannot contradict a section that does — but printing it beside a denial of the
		// same words would still say the module both could and could not answer for them.
		Set<String> recorded = new LinkedHashSet<String>();
		Set<String> notRecorded = new LinkedHashSet<String>();
		Set<String> uncorroborated = new LinkedHashSet<String>();
		// All three left EMPTY where the record may state no reading, rather than filled with a partition
		// nothing prints. The walk above still runs — the clause LIST is rendered either way — but with no
		// reading there is nothing true to put in these, and the corroboration question was not asked, so
		// a caller reading them would get "recorded" for a clause nothing corroborates. render() happens
		// to gate them itself; that is not a property to leave a future consumer resting on.
		if (reading.states()) {
			for (Map.Entry<Object, String> clause : byRule.entrySet()) {
				if (recordedRules.contains(clause.getKey())) {
					recorded.add(clause.getValue());
				} else if (uncorroboratedRules.contains(clause.getKey())) {
					uncorroborated.add(clause.getValue());
				} else if (!unevaluableRules.contains(clause.getKey())) {
					notRecorded.add(clause.getValue());
				}
			}
			uncorroborated.removeAll(recorded);
			notRecorded.removeAll(recorded);
			notRecorded.removeAll(uncorroborated);
			// Re-emitted in the LIST's order rather than kept in the one the per-key walk produced, and
			// that is issue #310's other half rather than a tidy-up. A section is walked per key, so a
			// string enters it at the position of the first key IN THAT SECTION, while the list is walked
			// over every key, so a string sits at the position of its first key ANYWHERE. Those differ
			// exactly when a string two keys render is claimed by the LATER of them — the precedence
			// above — with another string between. While the list still carried the repeat that was
			// invisible: the section was a subsequence of the repeated list either way. De-duplicating
			// the list alone would have left a section a reader cannot line up against it, which is the
			// very thing the clause-order comment above exists to prevent.
			recorded = inClauseOrder(clauses, recorded);
			notRecorded = inClauseOrder(clauses, notRecorded);
			uncorroborated = inClauseOrder(clauses, uncorroborated);
		}
		return new ContraindicationSections(clauses, recorded, notRecorded, uncorroborated);
	}

	/**
	 * @return the members of {@code section} in {@code clauses}' own order — the projection that makes
	 *         {@code ContraindicationSections}' "subsets of {@code clauses} in clause order" hold by
	 *         construction rather than by the accident of a duplicate standing in the list (issue
	 *         #310).
	 *
	 *         <p><b>Its safety is a PRECONDITION and not a property of the loop: {@code clauses} must
	 *         be the whole set of rendered strings.</b> An order-preserving intersection keeps only
	 *         what both sides carry, so narrowing that set does not merely re-order a section — it
	 *         empties it, silently, of every string the narrowing removed. Today nothing can: the
	 *         sections are built from {@code byRule.values()} and {@code clauses} is exactly the
	 *         distinct members of it. A de-duplication that dropped a string from the LIST would break
	 *         that, which is the mechanism the "Not containment" paragraph of
	 *         {@link #contraindicationSections} measures.
	 */
	private static Set<String> inClauseOrder(Collection<String> clauses, Set<String> section) {
		Set<String> ordered = new LinkedHashSet<String>(clauses);
		ordered.retainAll(section);
		return ordered;
	}

	/**
	 * The budget the drug-reference ENTRIES spend, for the DEBUG line in {@code injectRecords}.
	 *
	 * <p>Deliberately narrower than {@code ChartSearchAiUtils.referenceSlice}, which counts every
	 * reference-group record and is what the audit row carries (issue #229). This one is issue #163's
	 * question — one near-duplicate entry per route variant — and
	 * {@code ReferenceRecordSubstanceCollapseTest.theDebugLineReportsTheDrugReferenceEntryCharacterTotalAndOnlyThat}
	 * pins it to exclude the safety findings rendered beside those entries. Keep both; a reader
	 * replacing either with the other reports one population under the other's name.
	 *
	 * @return how many characters of {@code drug_reference} record text {@code mappings} carries
	 */
	private static int referenceCharacters(List<RecordMapping> mappings) {
		int chars = 0;
		for (RecordMapping mapping : mappings) {
			if (ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE.equals(mapping.getResourceType())
					&& mapping.getText() != null) {
				chars += mapping.getText().length();
			}
		}
		return chars;
	}

	/** Adds {@code value} to {@code out} only when it is non-null and non-blank. */
	private static void addIfPresent(List<String> out, String value) {
		if (!DrugSafetyText.isBlank(value)) {
			out.add(value.trim());
		}
	}
}
