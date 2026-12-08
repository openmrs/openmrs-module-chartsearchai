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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.ChartSearchAiUtils;
import org.openmrs.module.chartsearchai.api.ChartSearchService.RecordReference;
import org.openmrs.module.chartsearchai.reference.DrugSafetyText;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Checks that each cited record actually supports the answer sentence(s) that
 * cite it, rather than trusting the LLM's citations blindly.
 *
 * <p>{@link LlmInferenceService} already validates that a {@code [N]} marker
 * maps to a real retrieved record. That catches a model citing a record number
 * that does not exist, but not the more dangerous case of a real record cited
 * for a claim it does not support (e.g. "patient has diabetes [5]" where record
 * 5 is a blood-pressure reading). This verifier closes that gap with a Tier-1
 * semantic-overlap check: embed each cited record and the answer sentence(s)
 * that reference it, and require their cosine similarity to clear a tunable
 * floor ({@code chartsearchai.grounding.minCosine}). Below the floor, the
 * citation is annotated {@code grounded=false} so the UI can flag it. (When
 * Tier-2 entailment is enabled, this cosine pass runs lazily — see "Lazy
 * Tier-1 under entailment" below.)
 *
 * <p><strong>Scope and limits.</strong> This is intentionally an annotate-only,
 * non-destructive pass: it never rewrites the answer prose or drops citations,
 * it only attaches a verdict. Cosine overlap reliably separates off-topic
 * citations from on-topic ones, but it does <em>not</em> separate subtle
 * subject/polarity flips ("patient has X" vs "mother had X", "denies X" vs
 * "has X") — those embed nearly identically.
 *
 * <p><strong>Tier-2 (optional).</strong> When
 * {@code chartsearchai.grounding.entailment.enabled} is set, the cited references are
 * confirmed by a yes/no LLM entailment verdict that is authoritative, except where its answer is
 * decided by the pairing rather than earned by the record. This is what
 * catches the subject/polarity flips cosine cannot — for chart records; the citations excepted from
 * it are module-supplied reference material, a COMPOUND claim unit, a citation the MODULE attached
 * (issue #305), a record that NAMES NO DRUG though it is about one (issue #294) — the three of those
 * being {@link Disposition#UNVERIFIABLE} — and, for its NEGATIVE only, a COMPOSITE claim, each below
 * or on the constant named for it. It runs on Tier-1 passes
 * <em>and</em> failures — the dangerous case (a high-overlap but unsupported
 * citation) is a Tier-1 pass, so confirming only failures would miss it. References are verified
 * in a SINGLE batched call ({@link LlmProvider#entailsBatch}) — except for the citations of ONE
 * sentence whose statements overlap, which are each verified in their OWN call: batched entailment
 * is NOT per-pair independent, so co-batching them lets the LLM couple their verdicts and silently
 * flip a correct citation to not-grounded. Two shapes qualify — a compound sentence under
 * clause-scoped grounding (whose cumulative-prefix statements differ only by length), and an
 * ENUMERATING sentence in either mode (whose per-item statements share a preamble, see
 * {@code splitEnumeration} and issue #278). The total is capped at
 * {@link ChartSearchAiConstants#GROUNDING_ENTAILMENT_MAX_CHECKS} pairs per answer;
 * references beyond the cap keep their Tier-1 verdict.
 *
 * <p><strong>Lazy Tier-1 under entailment.</strong> Because the Tier-2 verdict overrides Tier-1
 * wherever it lands, running the cosine pass eagerly for every reference would spend a full
 * embedding-model forward pass per record and per sentence — the dominant grounding cost on
 * CPU-only servers — on verdicts that are then discarded. So when entailment is enabled, Tier-1
 * embeds run only where they still decide something: choosing the claim sentence when more than
 * one candidate cites the record (the statement must be the cosine-best match, identical to the
 * eager path), and supplying the fallback verdict for references whose Tier-2 check produced none —
 * because it failed or could not answer (cap overflow, engine failure), or because it was never asked
 * AND a Tier-1 verdict could still be published, which since #302 means reference material but not a
 * compound claim unit — computed lazily, after Tier-2. A list-style
 * answer where each line cites its own record runs no Tier-1 embeds at all. A consequence pinned in
 * tests: a broken or absent Tier-1 embedding model no longer blocks Tier-2 verdicts for unambiguous
 * claim sentences the judge is ASKED about — previously it silently downgraded every citation to
 * "unverified". Since issue #302 it is not asked about a compound claim unit, since #305 not
 * about a citation the module attached, and since #294 not about a record that names no drug (all
 * three on {@link Disposition#UNVERIFIABLE}); the first on such a
 * deployment has no tier left and renders unverified; see the compound-claim paragraph below.
 *
 * <p><strong>Module-supplied reference citations are demote-only.</strong> A record whose
 * resource type groups as reference material
 * ({@link ChartSearchAiUtils#isGroundingDemoteOnly}) is module-rendered
 * reference prose, and an answer sentence citing it is typically a recitation of that
 * prose. A recitation embeds near-identically to its source whether or not it swaps
 * subject roles ("erythromycin decreases X" vs the record's "ivosidenib decreases X …
 * including erythromycin"), and the same lexical containment defeats the Tier-2 judge:
 * measured on the live pipeline, 4/4 role-swapped recitations were judged entailed while
 * the one faithful recitation was judged not (issue #106). So these citations never enter
 * Tier-2 (nor consume its per-answer cap), and Tier-1 can only <em>demote</em>: a cosine
 * fail still flags an off-topic citation ({@code grounded=false}), but a pass renders
 * {@code null} (unverified), never {@code true}. (Where such a citation also sits inside a compound
 * claim unit under entailment, the stronger rule below wins and even the fail is withheld — no
 * consumer can see the difference, since #201 withholds every reference-group verdict at the wire.)
 * Faithfulness of reference content is
 * checked deterministically instead, by the exact comparisons over what the answer states about
 * the record: {@link ClassCodeFidelityCheck} for an ATC class code the model edited while
 * citing the record that carries it (issue #142), report-only; {@link ReferenceProseFidelityCheck}
 * for a recitation the model diverged from inside the sentence it was copying (issue #337), whose
 * answer is published as {@code unfaithfullyRenderedCitations}; and
 * {@link SafetyFindingSeverityFidelityCheck} for a cited safety finding whose RATING the answer
 * states nowhere (the same issue, round three), published as {@code unstatedFindingSeverities}; and
 * {@link UnfoundedFindingSeverityCheck} for its inverse, a rating the answer attaches, in the sentence
 * citing it, to a safety finding that carries none (issue #560), published as
 * {@code unfoundedFindingSeverities}; and
 * {@link DosingCeilingFidelityCheck} for an answer that quoted one of a cited record's dosing
 * ceilings while leaving a STRICTER one from that same record unstated (issue #276), published as
 * {@code unstatedDosingCeilings}; and {@link InteractionClaimPairFidelityCheck} for a cited safety
 * finding that does not relate the pair an active-order claim names (issue #514), published as
 * {@code interactionClaimPairs}.
 * None of those is published as a verdict on these citations, which stay withheld.
 * {@link ActiveOrderCitationFidelityCheck} runs after every answer too and is NOT one of them: it
 * reads no reference content, asking instead which CHART record a sentence cited, published as
 * {@code misattributedOrderCitations}, and on the same walk whether any was offered at all,
 * published as {@code activeOrderClaims} (ADR Decisions 76, 81). NOT by the
 * {@code DrugSafetyValidator} chips, which this javadoc named until #337: they carry the
 * deterministic text but are an independent list nothing reconciles against the answer. Accepted
 * cost: under entailment mode these citations now take the lazy Tier-1 path (up to two
 * embedding passes each) that the amortized Tier-2 batch previously spared them — the
 * off-topic flag is kept mode-uniform at the price of ~one embed pair per reference
 * citation on CPU deployments. That surviving {@code false} is a module-internal signal: since
 * issue #201 the REST layer publishes no verdict at all for a reference-group citation, because
 * its meaning is "off-topic citation" and a client reading it as "unsupported claim" renders the
 * module's own deterministic finding in red.
 *
 * <p>Which record types are reference material is
 * {@link org.openmrs.module.chartsearchai.ChartSearchAiUtils#referenceGroup}'s answer and not a list
 * kept here — the two this rule was written against being
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_REFERENCE}, the case #106 measured, and
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_SAFETY_FINDING}, the deterministic drug-safety join
 * #110 injects as a citable record, with
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_CLASS_NOTE} joining them in issue #354. The
 * finding was graded as chart evidence until issue #122,
 * because this carve-out named the drug-reference type instead of deriving from the group; its
 * verdicts tracked embedding noise, and it also spent Tier-2 cap slots meant for chart claims. An
 * injected {@link ChartSearchAiConstants#RESOURCE_TYPE_ACTIVE_DRUG_ORDER} record is NOT reference
 * material and is graded normally — see the carve-out site in {@link #verify} for why that is
 * right, and why "the module injected it" is the wrong test. One RECORD of that type is held back
 * even so, and by a different rule keyed on the mapping rather than on the type:
 * {@link Disposition#UNVERIFIABLE}, which is canonical for it (issue #294).
 *
 * <p><strong>A COMPOUND claim unit is UNVERIFIABLE, which is stronger than demote-only.</strong> A claim unit
 * that attaches its citations to different pieces of its own text — more than one citation, with
 * claim text standing between two of its markers ({@link Sentence#compoundClaim()}) — states a
 * conjunction that no one cited record answers for all of. Asked to entail it, a correct judge
 * replies "no" whether the citation is right or wrong, so the verdict says nothing about the
 * citation; published, that is what marked correct, active, unvoided medication citations as
 * unsupported on the module's most common question — 8 of the 30 chart citations in #302's own
 * 12-patient sweep, all 8 in the colon-less multi-citation row. This rule reaches those of them whose
 * markers are separated by claim text; #302's closing sub-shape ({@code Salicylic acid [1], [2].}) is
 * co-citation by the definition below and stays graded, so the fix is not all 8.
 *
 * <p>Such citations never enter Tier-2, never consume its cap, and publish NO verdict at all —
 * {@code null} in either direction. Both tiers ask the wrong-sized question of them: the judge is
 * handed a conjunction the record answers for only part of, and the cosine that would stand in for it
 * is measured against that same conjunction, so a correct citation's score is diluted by the items it
 * is not cited for. Withholding only the pass and keeping the fail was measured to reintroduce this
 * issue's own harm — on the cell where a lenient judge's YES had rescued a diluted score, main
 * published {@code true} and that draft published {@code false}, Unsupported on a correct and active
 * citation. So nothing is published, and no embedding is spent computing a verdict that would be
 * discarded. {@code chartsearchai.grounding.clauseScoped} narrows the FIRST citation's claim to its own clause
 * and is the existing remedy for that one; it does not extend to the rest, whose cumulative prefix
 * still names the earlier items, and turning it on removes this rule rather than adding to it
 * (a single-cited fragment is not a compound claim unit).
 *
 * <p>The rule applies under ENTAILMENT ONLY. With Tier-2 off, cosine is not standing in for a judge
 * that could not be asked — it is the whole of what the mode promises, every verdict in it is that
 * same comparison, and withholding a compound unit's alone would cost a correct citation its verdict
 * for no defect removed. That is where this rule and the reference-group one part company, and the two are
 * otherwise independent with neither subsuming the other — this one is about the SHAPE of the claim,
 * that one about the PROVENANCE of the record, and it demotes in both modes because recited prose is
 * unverifiable by either tier.
 *
 * <p>A citation the model put only in the structured citations array is withheld with the rest when
 * {@link #selectClaim}'s no-inline-cite fallback attributes it to a compound claim unit. That is
 * deliberate and is pinned: the statement asserts more than THAT record is responsible for too, so
 * the judge's refusal is no more informative for it, and asking instead whether the claim unit cites
 * it would send an array-only citation to the judge against the whole conjunction — the shape issue
 * #284 is about.
 *
 * <p><strong>A residual the selection creates, stated rather than closed.</strong> Where one record is
 * cited by BOTH a compound claim unit and a single-claim sentence, {@link #selectClaim}'s cosine
 * argmax decides which it is asked about — and if it lands on the compound one, the citation is
 * withheld although a claim unit that IS its own claim was a candidate. Measured: the same answer and
 * the same citation publish {@code null} with no judge pair, or {@code true} with one, depending only
 * on which candidate the record's vector is nearer. Preferring a non-compound candidate would close it
 * and was NOT taken here: {@link #selectClaim} documents that its argmax runs exactly as
 * {@link #verdictTier1} would so the chosen statement is byte-identical across modes, and restricting
 * the candidate set under entailment alone breaks that parity — a change that needs its own evidence.
 * The cost of leaving it is a verdict withheld, not a wrong one.
 *
 * <p><strong>Cost: this rule only removes work.</strong> Nothing is published for these citations, so
 * the judge is never asked and the lazy Tier-1 fallback never runs. Claim SELECTION still embeds where
 * several sentences cite one record and the cosine argmax has to choose between them — that predates
 * this rule and is unchanged by it, which is why the A/B below adds no passes rather than removing
 * them all. Measured by A/B through the 6-arg {@link #verify} over a 12-citation
 * answer with entailment on, counting the real {@link TextEmbedder} and {@link LlmProvider} calls: one
 * compound line citing all 12 drops the batch entirely (1 {@code entailsBatch} call to 0, 12 pairs to
 * 0) and adds no embedding passes; 8 sentences of which 4 are compound, covering 9 of the 12, keep the
 * batch for the rest (1 call to 1, 12 pairs to 3) and likewise add none. Tier-1-only mode is
 * unchanged and under {@code clauseScoped} nothing moves at all. Neither degraded deployment is a
 * special case either: with no Tier-1 embedder, or with the judge unavailable, a compound unit renders
 * {@code null} exactly as it does everywhere else. The gate still keys on the CONFIGURED mode rather
 * than on whether the judge answered, because conditioning on "Tier-2 reached some verdict for this
 * answer" would switch the rule off for a single-compound-sentence answer — #302's own headline case.
 *
 * <p><strong>What it gives up.</strong> Compute is not the only thing this rule removes: a compound
 * unit under entailment now has NO tier at all, so a genuinely off-topic or mis-pointed citation
 * inside the module's most common answer shape gets no signal either. That is accepted because the
 * signal it replaces did not discriminate — the judge refuses every conjunction, and cosine against a
 * conjunction is diluted for the correct record too, which is the sweep's finding that all 8 published
 * {@code false} sat on correct, active records. It is a real loss all the same, and it is stated here
 * because this is the paragraph a reader consults for what the rule costs.
 *
 * <p><strong>The two rules above and below are disjoint by construction, and the difference between
 * them is which half of the claim the record is missing.</strong> A COMPOUND unit asserts several
 * things and cites a different record for each, so no record answers for the rest of its own unit;
 * a COMPOSITE claim asserts ONE thing that two records jointly support, so the chart record is
 * missing the relationship its co-citation supplies. A compound unit never reaches the judge at
 * all, so it can carry no Tier-2 negative for the composite rule to withhold.
 * <p><strong>A COMPOSITE claim cannot be denied by entailment.</strong> A drug-safety answer's claim
 * rests on TWO records: the chart record for the co-medication or the allergen, and the module's own
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_SAFETY_FINDING} for the RELATIONSHIP between them
 * ("Gentamicin interacts with active order lidocaine [4], a Minor problem [239]"). The composite
 * CLAIM — two records, one sentence, both cited — is what the safety few-shot in {@link LlmProvider}
 * demonstrates, so it is expected output rather than an exotic case; the few-shot writes it with a
 * pronoun, which decides whether {@link #splitEnumeration} takes the sentence apart but not whether
 * the claim is composite. No single record entails that statement, so a correct judge answers "no" for the chart half
 * BY CONSTRUCTION, and the verdict published was {@code false} — which a client renders as
 * <em>Unsupported</em>, in red, on a correct citation (issue #284, measured live on two shapes). So
 * where a chart citation's claim statement rests on module-supplied reference material, a Tier-2
 * NEGATIVE is withheld and the citation renders {@code null} ("could not verify") — the
 * distinction issue #201 was filed over.
 *
 * <p>Splitting the statement further is not the alternative, and that was measured rather than
 * assumed: an enumerating answer of this shape is ALREADY split per item by
 * {@link #splitEnumeration}, in either mode, and the minimal item still asserts the relationship,
 * because the chart record supplies the co-medication and the finding supplies the relation. The
 * composition is semantic, not syntactic, so this is not another instance of #278's wrong-sized
 * claim to be cut down further.
 *
 * <p>What the rule does and does not reach:
 *
 * <ul>
 * <li><strong>The trigger set is wider than the drug-safety answer this rule was measured on</strong>
 * (issue #354). It is membership in the reference GROUP, and since that issue a third type is in it:
 * a {@link ChartSearchAiConstants#RESOURCE_TYPE_DRUG_CLASS_NOTE} is injected where the QUESTION
 * carries a curated drug-class term, resolves no substance, and the question-driven injection toggle
 * is on — which includes a plain retrospective chart question ("is she on any NSAIDs?") raising no
 * chip at all. Neither half of that is new on its own — the #143 order-driven arm already injects a
 * reference-group record on a question resolving no substance, and a plain dose question already
 * injects a {@code drug_reference} and raises no chip. What is new is the two together: a
 * reference-group record on a question that resolves no substance AND raises no chip. So a chart citation on such a
 * question now has its entailment negative withheld too, and — the note being an ordinary cited
 * record — the unanchored path below reaches every claim in that answer. The remedy is NOT to re-key
 * this on a type name, which is the #122 mistake; it is stated here so a reader of a {@code null}
 * verdict on a non-prescribing question knows what put it there. See ADR Decision 67.</li>
 * <li><strong>Only the negative.</strong> The composition guarantees the "no"; it does not guarantee
 * the "yes", so a positive verdict still verifies the citation. That is the check the demote-only
 * carve-out is deliberately NOT extended to for
 * {@link ChartSearchAiConstants#RESOURCE_TYPE_ACTIVE_DRUG_ORDER} — the record issue #118 injected for
 * reconciliation, kept gradable by the carve-out comment in {@link #verify} — and it is why a
 * composite citation is not simply made demote-only. Issue #294's rule is not a counter-example to
 * that: it withholds the "yes" as well, because it rests on the record asserting nothing rather than
 * on the claim being composed, and so it is UNVERIFIABLE rather than an extension of demote-only.
 * And NOT because a "yes" on a genuinely composite
 * statement would be informative — by the paragraph above it cannot be, since a correct judge answers
 * "no" there by construction. It is kept because the TRIGGER is a proxy that over-fires (see the cost
 * paragraph below), and on the shapes it is wrong about a "yes" is a real verification.</li>
 * <li><strong>Only where a judge spoke.</strong> With no Tier-2 verdict there is nothing guaranteed
 * to withhold, so Tier-1-only mode is unchanged — including its off-topic {@code false}. Deliberate:
 * every measurement on #284 was taken with entailment enabled, and no claim is made here about what a
 * cosine floor does to a composite statement. The other two ways a judge reaches no verdict are not
 * modes but per-answer accidents, and they leave the defect standing where they happen: a composite
 * claim past
 * {@link ChartSearchAiConstants#GROUNDING_ENTAILMENT_MAX_CHECKS}, or one whose engine call failed,
 * falls to Tier-1 and can publish {@code false} — so two citations of ONE composite sentence can
 * publish differently depending on where the cap fell between them.</li>
 * <li><strong>Not decided by the model's punctuation.</strong> Either side of the pairing can be
 * cited in the structured array with no inline marker; #284 measured the chart side that way and the
 * reference side is the same shape reversed. So a chart citation nothing anchors has its statement —
 * and what that statement rests on — read out of the whole answer, and an UNANCHORED reference
 * citation counts toward every claim, because it was offered in support of the answer without saying
 * where. See {@link AnswerCitations}. Two subclasses have no statement selected for them AT ALL, claim selection being
 * skipped: a citation the MODULE attached, which is anchored by nothing (issue #305), and a citation
 * of a record that names no drug, which is anchored like any other but has nothing to be asked about
 * (issue #294).</li>
 * </ul>
 *
 * <p>The cost, stated rather than implied: a chart citation the model attached to the WRONG record
 * now renders unverified instead of unsupported wherever its graded statement rests on reference
 * material, so the mis-attribution signal #122 deliberately kept for reference citations has no
 * counterpart here AS A VERDICT — and since issue #377 there is a counterpart of another kind, which
 * this paragraph goes on to scope: {@link ActiveOrderCitationFidelityCheck} covers part of what
 * follows, deterministically and outside grounding entirely. Issue #377's body points a maintainer
 * at this sentence as the sole record of the residue, so read the scoping below before concluding
 * from it that nothing looks. Read "its graded statement", not "its sentence", and not "a safety sentence" —
 * both are wider than they look. An enumeration ITEM is graded on its own text but rests on its
 * parent sentence's citations, so one item citing a finding withholds every sibling item's negative;
 * and an UNANCHORED finding rests on the whole answer, so it withholds the negative of every chart
 * citation in it, including ones in sentences about something else entirely. Both follow from the
 * proxy this rule uses — see the last bullet above — and neither is separable from the cases it was
 * written for: the same syntactic shape carries the gentamicin claim, which must be withheld, and a
 * recorded-allergy list beside a finding, which need not be. The alternative —
 * falling back to Tier-1 after withholding — was rejected because it makes the fix a function of
 * {@code chartsearchai.grounding.minCosine}, which this module's own global-property text says to
 * raise to ~0.82 on an e5 querystore deployment: at that floor a composite statement — carrying the
 * other record's words as well as its own — is PREDICTED to fall below it and re-publish
 * {@code false}, returning #284 for any operator who followed the advice. Predicted and not measured,
 * because under entailment a single-candidate claim defers Tier-1 entirely, so no cosine was computed
 * for #284's cells at any floor. PART of this answer class is now checked deterministically, and
 * only part: {@link ActiveOrderCitationFidelityCheck} (issue #377) asks, of a sentence stating this
 * module's own {@code DrugSafetyValidator.ACTIVE_ORDER_INTERACTION_PHRASE}, whether the chart
 * citations offered for it can be the order at all — a condition, a visit and an encounter cannot,
 * and those were the three the ticket measured. It is a test of what a record CAN be, so a citation
 * of the WRONG in-force drug order still passes it, and it ACCUSES nothing unless the answer
 * reproduces that phrase and puts its markers directly after it. Since issue #379 that check answers
 * a second question on the same walk, published as {@code activeOrderClaims} — how many such claims
 * the answer made and how many offered no chart record — and THAT half is exactly what a claim
 * whose markers do not directly follow it produces, so the sentence above is about the accusation
 * and not about the check. Everything else this paragraph
 * describes is untouched: an enumeration ITEM resting on a sibling's finding, an UNANCHORED finding
 * withholding every chart citation in the answer, and any composite sentence whose claim is not an
 * active-order one. The {@code DrugSafetyValidator} chips are still not it — this javadoc named them
 * until #337 and they carry the deterministic text as an independent list nothing reconciles against
 * the answer — and neither are the checks that compare what the answer states about the REFERENCE
 * records it cites, which this class's own javadoc enumerates. {@code README.md} and
 * ADR Decision 41 say the same of it; an earlier draft of an earlier correction pasted the
 * reference-content sentence here and made the three disagree.
 *
 * <p>The verifier never throws into the search path: any failure (embedding
 * error, missing text) degrades to a {@code null} verdict — "could not verify"
 * — which renders as unverified, exactly as if grounding were disabled.
 */
@Service("chartSearchAi.citationGroundingVerifier")
public class CitationGroundingVerifier {

	private static final Logger log = LoggerFactory.getLogger(CitationGroundingVerifier.class);

	/**
	 * Splits an answer into claim units, on terminal punctuation followed by
	 * whitespace OR on line breaks. The line-break case matters: the system
	 * prompt instructs the model to "use numbered lines or simple newlines to
	 * structure lists", so a multi-item answer often has no sentence-ending
	 * punctuation — without splitting on newlines every citation would be scored
	 * against the whole answer instead of its own line.
	 *
	 * <p>The rule itself is {@link DrugSafetyText#SENTENCE_BOUNDARY} (ADR Decision 836), shared since
	 * issue #337 gave it a second consumer ({@code ReferenceProseFidelityCheck}, which asks whether a boundary stands
	 * in one GAP rather than splitting). Two spellings of one boundary rule is the shape #260 records
	 * the cost of. This name is kept because what this class does with it is SPLIT, which is a
	 * different operand shape from that one's question.
	 */
	private static final Pattern SENTENCE_SPLIT = DrugSafetyText.SENTENCE_BOUNDARY;

	@Autowired
	private LlmProvider llmProvider;

	/** Test seam: production wires {@link LlmProvider} via {@link Autowired}. */
	void setLlmProvider(LlmProvider llmProvider) {
		this.llmProvider = llmProvider;
	}

	/** Embeds text to a vector — abstracts over which module's provider is used. */
	interface TextEmbedder {

		float[] embed(String text);
	}

	/**
	 * Resolves the embedding provider for a grounding run: querystore's configured provider
	 * (the same e5/ONNX model that built the index), so the verifier embeds with the same model
	 * as retrieval and no separate chartsearchai embedding model has to be installed. Returns
	 * {@code null} when querystore's provider can't be resolved — Tier-1 cosine checks are then
	 * skipped and Tier-2 entailment (the authoritative pass) still applies to every citation it is
	 * asked about. Since issue #302 it is not asked about a citation of a compound claim unit — nor,
	 * since #305, one the module attached, nor, since #294, one of a record that names no drug, the
	 * last two selecting no claim at all — the first of which
	 * renders unverified on any deployment, so an absent embedder cannot change its verdict. It can
	 * still change the LOG: where several sentences cite the record, claim selection embeds to choose
	 * between them, and that failure is counted in the run's embedding-failure summary. Never throws.
	 *
	 * <p>chartsearchai's own ONNX embedding provider was removed in the querystore migration (#51);
	 * querystore is now the only grounding embedder. querystore is a {@code provided}-scope
	 * dependency (compiled against, not bundled) and a required module, so it should be present at
	 * runtime; the {@code LinkageError} catch (covering {@code NoClassDefFoundError}) is kept as
	 * defense-in-depth, mirroring {@code QueryStoreChartBuilder}'s guard.
	 *
	 * <p>Overridable as a test seam (matching the {@code resolveX()} pattern elsewhere) so tests can
	 * inject a deterministic {@link TextEmbedder} without an OpenMRS context.
	 */
	TextEmbedder resolveEmbedder() {
		try {
			org.openmrs.module.querystore.embedding.EmbeddingProvider qs =
					org.openmrs.api.context.Context.getRegisteredComponent(
							"querystore.embedding.dispatcher",
							org.openmrs.module.querystore.embedding.EmbeddingProvider.class);
			if (qs != null) {
				return qs::embed;
			}
		}
		catch (RuntimeException | LinkageError e) {
			log.warn("Grounding: querystore embedding provider unavailable ({}); Tier-1 cosine "
					+ "checks will be skipped (Tier-2 entailment still applies).", e.toString());
		}
		return null;
	}

	/**
	 * How much of a verdict a citation may be given, decided once per reference in Pass 1 and read
	 * everywhere else. One value rather than two booleans because the three cases are exclusive and
	 * ordered, and because expressing judge candidacy as {@code == GRADED} keeps any disposition added
	 * later out of Tier-2 by construction — which is the property #110/#122 lost when a new reference
	 * type was remembered at one of two sites and not the other.
	 */
	private enum Disposition {

		/** Both tiers apply and whatever they conclude is published. */
		GRADED,

		/**
		 * Module-supplied reference material (#106/#122): Tier-2 is not asked because its yes is false
		 * assurance on recited prose, Tier-1 still runs, and its FAIL is kept while a PASS renders
		 * {@code null}.
		 */
		DEMOTE_ONLY,

		/**
		 * Nothing is published in either direction, because neither tier is asked a question that is
		 * this citation's own. The arrangements below reach that from different directions — what the
		 * citation is missing is the claim, the claimant, or the record's content in turn.
		 *
		 * <p><b>Do not read "nothing is published" as "nothing is spent".</b> Two drafts of a rule
		 * about which arm pays an embedding have now been refuted by measurement, so none is made
		 * here: what a given arrangement costs depends on which branch of {@link #selectClaim} it
		 * took, and the answer is read off that method rather than from a rule in this declaration.
		 * The attached-citation arm's own site states what it is decided before, and why that
		 * matters there.
		 *
		 * <p>A compound claim unit under entailment (#302): the statement attaches different citations
		 * to different pieces of itself, so no single record entails it.
		 *
		 * <p>A citation the MODULE attached rather than the model (#305): the model made no claim about
		 * this record at all, so there is no pairing to check. Unlike the first, this one is NOT scoped
		 * to entailment mode — with Tier-2 off the cosine would stand in for a judge that was never
		 * asked, and publishing its FALSE would render the module's own deterministic provenance as
		 * <em>Unsupported</em>, which is issue #201's defect one record over.
		 *
		 * <p>A record that NAMES NO DRUG though it is about one (#294): the code-only stand-in issue
		 * #290 injects for an active order the module could read no name for, whose whole text is its
		 * ATC codes labelled as codes. The claim is not that the record is worthless — it is the #118
		 * reconciliation's own evidence that the prescription EXISTS — but that neither tier can weigh
		 * a medication claim against it. A correct judge refuses one by construction, because the
		 * record cannot name the drug whatever the citation is worth; and the cosine that would stand
		 * in has nothing but an identifier to compare a sentence against. Published, the refusal reads as a verdict
		 * about the claim when it is a statement about the module's own naming gap, and a client keying
		 * its badge on {@code resourceType} renders the module's own reconciliation record
		 * <em>Unsupported</em>, in red — #201's defect reached through the chart group its carve-out
		 * does not cover. A real query has done exactly that, on a sentence the record supports; ADR
		 * Decision 38's owed-measurement section carries the run.
		 *
		 * <p>NOT scoped to entailment mode. The OUTCOME is what it shares with the attached case — a
		 * published FAIL is a false <em>Unsupported</em> either way — and not the mechanism, which is
		 * the opposite one: there the cosine would stand in for a judge that was never asked, here the
		 * judge could have been asked and still could not weigh the pair. What makes Tier-1 no better
		 * is the record, not the mode: it is measured against a text that asserts nothing. That is what
		 * separates this from DEMOTE_ONLY, which keeps the fail — demoting would have left #294's own
		 * harm standing through Tier-1, the more so at the raised floor
		 * {@link ChartSearchAiConstants#GP_GROUNDING_MIN_COSINE} advises for an e5 deployment.
		 * Membership is the mapping's own
		 * {@code RecordMapping.getOrderDrugNamed()} stamp, so it reaches the RECORD that names no drug
		 * and not the TYPE: a NAMED {@code active_drug_order} citation is graded and published exactly
		 * as before, which a carve-out in {@link ChartSearchAiUtils#isGroundingDemoteOnly} could not
		 * have preserved.
		 *
		 * <p>Ranks above {@link #DEMOTE_ONLY} — a reference-group citation inside a compound unit is
		 * unverifiable, not merely demotable. That precedence is why this is one ordered choice rather
		 * than two independent flags — though the ordering lives in the arms of the Pass-1 ternary, not
		 * in this declaration order, which nothing reads. It is pinned by
		 * {@code compoundClaim_outranksTheReferenceGroupRuleWhereBothApply}.
		 */
		UNVERIFIABLE
	}

	/** Accumulates embedding failures across a run so they are logged once, not per citation. */
	private static final class GroundingStats {

		int embedFailures;

		String firstError;

		void recordFailure(Throwable t) {
			embedFailures++;
			if (firstError == null) {
				firstError = t.getClass().getSimpleName() + ": " + t.getMessage();
			}
		}
	}

	/**
	 * Returns a copy of {@code references} with each entry's grounding verdict
	 * set. A citation the MODEL emitted is grounded when its record's text is at least
	 * {@link ChartSearchAiUtils#getGroundingMinCosine()} cosine-similar to the
	 * best-matching answer sentence that cites it (or, when no sentence cites it
	 * inline — e.g. it appeared only in the structured citations array — to the
	 * best-matching sentence anywhere in the answer). That whole-answer argmax is NOT applied to a
	 * citation the MODULE attached: such a citation is anchored by no sentence by construction, and
	 * grading it against a claim selected for it out of the whole answer is exactly what ADR
	 * Decision 80 refuses (issue #305) — no statement is selected for it and nothing is published.
	 * Under entailment the selected claim is not the only one judged: a record cited inline for
	 * several claim units is judged against each that is not compound, and is published {@code false}
	 * if any is refuted and {@code true} only if every one is entailed — a citation attached to a claim
	 * its record does not support is wrong however well that record supports another claim.
	 * References whose record
	 * carries no text, or that cannot be embedded, are returned with a
	 * {@code null} verdict ("could not verify"). Citations are also held back deliberately, by
	 * different amounts and under different conditions: module-supplied reference material, a
	 * COMPOUND claim unit under entailment, a citation the MODULE attached, and a citation of a record
	 * that NAMES NO DRUG though it is about one — the last two in either mode.
	 * {@link Disposition} says how much each is held back and the class javadoc says why; the
	 * reasons a published {@code grounded} reads {@code null} are enumerated once, in ADR
	 * Decision 11's {@code grounded} paragraph, and neither set is restated here.
	 *
	 * @param answer the full answer prose, with inline {@code [N]} markers
	 * @param references the index-validated references to annotate
	 * @param mappings the record mappings carrying each index's source text
	 * @return a new list, same order, with grounding verdicts attached
	 */
	public List<RecordReference> verify(String answer, List<RecordReference> references,
			List<RecordMapping> mappings) {
		return verify(answer, references, mappings, ChartSearchAiUtils.getGroundingMinCosine(),
				ChartSearchAiUtils.isGroundingEntailmentEnabled(),
				ChartSearchAiUtils.isGroundingClauseScoped());
	}

	/**
	 * Backward-compatible 5-arg overload — sentence-scoped grounding (the original behaviour).
	 * Existing tests pin this; the public {@link #verify} now delegates to the 6-arg form.
	 */
	List<RecordReference> verify(String answer, List<RecordReference> references,
			List<RecordMapping> mappings, double floor, boolean entailmentEnabled) {
		return verify(answer, references, mappings, floor, entailmentEnabled, false);
	}

	/**
	 * Flag-explicit overload — the seam the public {@link #verify} delegates to
	 * after reading {@code chartsearchai.grounding.minCosine} and
	 * {@code chartsearchai.grounding.entailment.enabled}. Package-private so unit
	 * tests can exercise the grounding logic without an OpenMRS context.
	 *
	 * <p>When {@code entailmentEnabled}, every reference with a resolvable claim sentence and
	 * record text — except the kinds that never enter Tier-2: citations of module-supplied reference
	 * material, citations of a COMPOUND claim unit (both in the class javadoc), since issue #305 a
	 * citation the MODULE attached, and since issue #294 a citation of a record that NAMES NO DRUG
	 * though it is about one (the last two {@link Disposition#UNVERIFIABLE}) — is confirmed by a
	 * Tier-2 LLM entailment verdict that is authoritative
	 * (cosine errs in both directions, and the dangerous error — a high-overlap
	 * but unsupported citation — is exactly the case Tier-1 cannot self-detect,
	 * so the LLM must see Tier-1 passes too, not only failures). Authoritative in both directions
	 * except one: a chart citation whose claim also rests on module-supplied reference material has
	 * its NEGATIVE withheld, because the composition guarantees it (issue #284, class javadoc). They are confirmed in a batched
	 * call ({@link LlmProvider#entailsBatch}), capped at
	 * {@link ChartSearchAiConstants#GROUNDING_ENTAILMENT_MAX_CHECKS} pairs per answer; references
	 * beyond the cap keep their Tier-1 verdict (but see the clause-scoped exception below).
	 * Tier-1's own cosine verdict is computed lazily in this mode — see the class javadoc's
	 * "Lazy Tier-1 under entailment" section.
	 *
	 * <p>When {@code clauseScoped}, a sentence citing multiple records is split so each citation is
	 * checked against the answer text up to and including its own {@code [N]} marker, not the whole
	 * compound sentence (see {@link #splitIntoClauseScopedSentences}). Independently of this flag, an
	 * ENUMERATING sentence is split per item (#278) — so a split fragment is not evidence that
	 * {@code clauseScoped} was set. Both splits are bounded by the answer's split allowance,
	 * {@link #MAX_SPLIT_FRAGMENT_CHARS}, past which the sentence is graded whole. Those split citations are each
	 * Tier-2 verified in their OWN entailment call rather than co-batched: batched entailment is not
	 * per-pair independent, so co-batching a compound sentence's citations (whose clause statements
	 * overlap) lets the LLM couple their verdicts. Every other citation is still confirmed in the one
	 * shared batched call.
	 */
	List<RecordReference> verify(String answer, List<RecordReference> references,
			List<RecordMapping> mappings, double floor, boolean entailmentEnabled, boolean clauseScoped) {
		if (references == null || references.isEmpty()) {
			return references;
		}

		Map<Integer, String> textByIndex = new HashMap<Integer, String>();
		// Module-supplied records get demote-only verdicts (see class javadoc): an answer sentence
		// citing one is typically a recitation of module-rendered reference prose, which embeds
		// near-identically to its source whether or not it swaps subject roles — so a passing
		// verdict would be false assurance (issue #106).
		Set<Integer> demoteOnlyIndexes = new HashSet<Integer>();
		// Records that NAME NO DRUG though they are about one (issue #294). Read off the mapping's own
		// stamp, RecordMapping.getOrderDrugNamed, written once by the injector off the ORDER — never
		// re-derived from the text below, which is the rule #317 states for the sibling stamp and for
		// the same reason. FALSE is the only membership: null is "the module cannot say", which is
		// every retrieved chart record, and reading it as membership would blank the grounding feature
		// for chart evidence — the inverse of the #201 rule and the cost the type-keyed carve-out was
		// measured to have.
		Set<Integer> namesNoDrugIndexes = new HashSet<Integer>();
		if (mappings != null) {
			for (RecordMapping mapping : mappings) {
				textByIndex.put(mapping.getIndex(), mapping.getText());
				// Membership is DERIVED from the reference group (ChartSearchAiUtils.referenceGroup,
				// read through isGroundingDemoteOnly), not from a list of type names, so
				// "module-supplied material is demote-only" is one rule keyed off one classification
				// and a newly injected type inherits the right side of it. It had to be remembered
				// here once and was not: #110's safety_finding was classified as reference material
				// and left out of this set, so the module's own deterministic findings were graded as
				// retrieved chart evidence and published verdicts that tracked embedding noise —
				// grounded=false on a MAJOR finding beside two byte-identical siblings at true, and
				// one finding flipping across runs of a single probe (issue #122). Since issue #201 the
				// REST serializer withholds the whole verdict for a reference-group citation, derived
				// from the same classification, so a type left out HERE no longer reaches a client as
				// grounded=true — but do not read that as cover. Two consequences are this set's
				// alone: the omitted type spends Tier-2 cap slots meant for chart claims, and it
				// records an entailment verdict on its RecordReference that the judge cannot
				// competently give on recited prose. A THIRD is visible downstream, since issue
				// #284: a CHART citation co-cited with this record has its Tier-2 negative withheld,
				// so a type left out of the group leaves #284 open for every answer citing it. Nor
				// is the wire a reason to relax it on the assumption that a client re-filters by group —
				// `group` is a provenance DISCLOSURE, not a second gate, which is why the withholding
				// is stated server-side in README's reference contract.
				//
				// active_drug_order (#118) is the case that fixes the rule's SHAPE, and the reason it
				// cannot be "everything the module injects": it is chart evidence, so withholding a
				// pass would cost a real check, and the #106 hazard does not apply — that is about
				// reference prose whose subject roles can swap while still embedding near-identically ("A
				// interacts with B"), whereas this record is one drug name asserted of this patient,
				// so a passing verdict is real assurance. Keyed off the group it stays graded, with
				// nothing to remember.
				//
				// "One drug name" is the ordinary shape and not every shape: a codes-only
				// active-order display asserts none. That is issue #294, and the remedy did NOT mutate
				// this gate — the record is still chart evidence and still not reference material, so
				// this set is unchanged. It is held back one step further instead, by
				// namesNoDrugIndexes above, which reads the injector's own per-record stamp rather
				// than a type. That set's own comment carries the pointer to what a carve-out HERE
				// was measured to cost; it is not repeated at both sites.
				if (ChartSearchAiUtils.isGroundingDemoteOnly(mapping.getResourceType())) {
					demoteOnlyIndexes.add(Integer.valueOf(mapping.getIndex()));
				}
				if (Boolean.FALSE.equals(mapping.getOrderDrugNamed())) {
					namesNoDrugIndexes.add(Integer.valueOf(mapping.getIndex()));
				}
			}
		}

		List<Sentence> sentences = clauseScoped
				? splitIntoClauseScopedSentences(answer)
				: splitIntoCitedSentences(answer);
		AnswerCitations citations = new AnswerCitations(sentences, references);
		TextEmbedder embedder = resolveEmbedder();

		// Embedding caches: each record and each sentence is embedded at most
		// once per call, even when an index is cited by several sentences.
		Map<Integer, float[]> recordVectors = new HashMap<Integer, float[]>();
		Map<Integer, float[]> sentenceVectors = new HashMap<Integer, float[]>();
		GroundingStats stats = new GroundingStats();

		// Pass 1: claim selection (and, where still needed, Tier-1 cosine) for every reference,
		// collecting the claim/record pairs Tier-2 should confirm — up to the per-answer cap.
		// Tier-2 runs on Tier-1 passes AND failures: the dangerous case (high cosine but
		// unsupported, e.g. a family-history flip) is a Tier-1 pass, so confirming only failures
		// would miss it.
		//
		// When entailment is enabled, Tier-1's cosine verdict is computed LAZILY (the "Lazy
		// Tier-1" block below, after the Tier-2 calls and before Pass 2): the
		// authoritative Tier-2 verdict overrides it wherever Tier-2 reaches one, so the eager
		// cosine work — a full embedding-model forward pass per record and per sentence, the
		// dominant grounding cost on CPU-only servers — would be discarded for exactly the
		// references it ran for. Eager Tier-1 here is needed only to CHOOSE the claim sentence
		// when the choice is ambiguous (more than one candidate); the common list-answer case
		// (every citation has exactly one citing sentence) selects deterministically and runs
		// no embeds at all.
		int entailmentBudget = ChartSearchAiConstants.GROUNDING_ENTAILMENT_MAX_CHECKS;
		int cappedCount = 0;
		Tier1Result[] tier1Results = new Tier1Result[references.size()];
		// How much of a verdict each citation may be given: one ordered Disposition, decided ONCE per
		// reference and read at all three sites below (judge candidacy, the lazy Tier-1 skip, and what
		// Pass 2 publishes). The reasons feeding it do not all get the same treatment, which is why
		// this is one ordered choice rather than a boolean. Decided from the
		// value claim selection returned, never re-read off tier1Results (cosineVerdict REBUILDS those
		// for every reference reaching the lazy Tier-1 block, and a flag lost in a rebuild would fail
		// open). Wiring a new reason into only one site is not hypothetical: #110's safety_finding was
		// left out of the reference-group set and spent Tier-2 cap slots meant for chart claims for two
		// releases (#122).
		//
		//   * the RECORD is module-supplied reference material (issue #106/#122), in either mode:
		//     DEMOTE-ONLY. Tier-1 still runs and its FAIL is kept — it says the citation is not about
		//     the record at all — while a PASS renders null, because a recitation embeds like its
		//     source whether or not it swapped roles. Where a reference-group citation is ALSO inside a
		//     compound claim unit, the stronger rule below wins and its fail is withheld too; nothing
		//     downstream can tell, because #201 withholds every reference-group verdict at the wire.
		//   * the MODULE attached the citation rather than the model emitting it (issue #305), in
		//     either mode: UNVERIFIABLE. The enum constant is canonical for why; asked before claim
		//     selection, so none runs.
		//   * the RECORD names no drug though it is about one — the code-only active-order stand-in of
		//     issue #290 — in either mode: UNVERIFIABLE (issue #294). The enum constant is canonical
		//     for why. Read off the mapping's own stamp and asked before claim selection, like the
		//     one above, so none runs and no cosine is spent.
		//   * its CLAIM UNIT is compound and entailment is on (issue #302): UNVERIFIABLE, no verdict in
		//     either direction. Both tiers are asking the wrong-sized question there — the judge is
		//     asked to entail a conjunction the record answers for only part of, and cosine is measured
		//     against that same conjunction, so a correct citation's score is diluted by the items it
		//     is not cited for. Keeping the cosine FAIL was measured to reintroduce #302's own harm:
		//     where the judge's YES had rescued a diluted score, main published true and this branch
		//     published false on a correct, active citation. So nothing is published, and no embedding
		//     is spent computing a verdict that would be discarded.
		//     With entailment OFF this does not apply: cosine is then the only tier, every verdict in
		//     the mode is that same comparison, and withholding a compound unit's alone would cost a
		//     correct citation its verdict for no defect removed. That restriction is guarded here AND
		//     by verdictTier1 reporting the flag false; each alone suffices, so neither is individually
		//     observable to the suite — see the note at that method. clauseScoped remains this module's
		//     remedy for sentence-scope dilution, unchanged by #302.
		//
		// UNVERIFIABLE outranks DEMOTE_ONLY where both apply, and one value makes that explicit where
		// two booleans left it implicit in the order of Pass 2's branches.
		Disposition[] disposition = new Disposition[references.size()];
		// Non-isolate candidates share ONE batch. That is safe for the citations of DIFFERENT claim
		// units, whose statements are different text. It is a known residue for CO-CITATION — several
		// citations of one claim unit with nothing but a list separator between their markers
		// ("Infections [1], [2]") — whose statements are not merely overlapping but IDENTICAL, and
		// which is non-isolate and co-batched here. That predates issue #302 and is unchanged by it;
		// #302 only records it, because that issue's rule deliberately leaves co-citation graded
		// (Sentence.compoundClaim()) and so depends on this batch. Whether such a pair should be
		// isolated is a separate question on its own evidence, and isolating it would cost a call per
		// citation (see splitEnumeration's measured note on that trade).
		List<Integer> batchPositions = new ArrayList<Integer>();
		List<String> batchSources = new ArrayList<String>();
		List<String> batchStatements = new ArrayList<String>();
		// What each pair's statement rests on, beside it, so the composite-claim rule (issue #284) is
		// asked of the claim that pair judged rather than of the reference's selected claim.
		List<ClaimSupport> batchSupport = new ArrayList<ClaimSupport>();
		// Isolate candidates — the citations of ONE sentence whose per-citation statements overlap: a
		// clause-scoped compound (prefixes overlapping by length) or an enumeration in either mode
		// (items sharing a preamble). Each is verified in its OWN single-pair call so the LLM cannot
		// couple their verdicts (see this class's Tier-2 javadoc).
		List<Integer> isolatePositions = new ArrayList<Integer>();
		List<String> isolateSources = new ArrayList<String>();
		List<String> isolateStatements = new ArrayList<String>();
		List<ClaimSupport> isolateSupport = new ArrayList<ClaimSupport>();
		// An enumeration item's header and item, asked about apart (ADR Decision 187); null for any other unit.
		List<Sentence> isolateClaims = new ArrayList<Sentence>();
		// How many claim units each reference is cited for and queued to be judged on, capped or not.
		int[] uses = new int[references.size()];
		for (int i = 0; i < references.size(); i++) {
			RecordReference reference = references.get(i);
			// A citation the MODULE attached selects no claim at all (issue #305) — why, is on
			// Disposition.UNVERIFIABLE, which is canonical for it. Asked BEFORE the selection rather
			// than only in the disposition below, because that is what makes the "no embedding is
			// spent" half true HERE: such a citation is anchored by no sentence, so selectClaim's
			// candidate set is EVERY sentence — the ambiguous branch, where the cosine argmax runs
			// eagerly and would be paid for a verdict Pass 2 discards.
			//
			// ONE local, read at both sites, so the skip and the disposition cannot be edited apart.
			// They are NOT equally observable: the arm below is a statement of intent that no case
			// discriminates, because with it gone the empty Tier1Result withholds by accident — no
			// claim sentence means no Tier-2 candidate and no deferred cosine. Which mutation reddens
			// what is measured and recorded once, beside the cases, in
			// CitationGroundingVerifierTest.aCitationTheModuleAttachedPublishesNoVerdictAndSpendsNothing;
			// a tally here would be a second home for a count that tracks the suite. The arm stays
			// because candidacy is expressed as `== GRADED` (see Disposition): a later change that
			// gave the skipped result a claim sentence would make an attached citation a judge
			// candidate the moment this arm was gone.
			boolean attachedByTheModule = reference.isAttachedByTheModule();
			// A record that NAMES NO DRUG selects no claim either (issue #294), for the reason on
			// Disposition.UNVERIFIABLE: nothing published means nothing to choose a statement for. It
			// joins the skip above rather than only the disposition below so that no cosine is spent
			// where selectClaim's argmax would run — several sentences citing one record — and so that
			// a Tier-1-only pass spends none at all. Unlike the attached case this citation IS
			// anchored, so the skip is an economy here and a necessity there.
			//
			// The two sites are NOT equally observable, and the pair behaves exactly as #305's does.
			// Measured: THIS skip is what the suite sees — remove it and
			// codesOnlyActiveOrder_spendsNoEmbeddingEvenWhereTheClaimWouldHaveToBeChosen reddens with
			// 3 embedding passes, and it alone. The arm in the disposition below is a statement of
			// intent that NO case discriminates: with it gone the empty Tier1Result withholds by
			// accident, because no claim sentence means no Tier-2 candidate and no deferred cosine, so
			// the whole suite stays green. It stays for the reason the attached arm stays — candidacy
			// is expressed as `== GRADED` (see Disposition), so a later change that gave the skipped
			// result a claim sentence would make this citation a judge candidate the moment the arm
			// was gone.
			boolean namesNoDrug = namesNoDrugIndexes.contains(Integer.valueOf(reference.getIndex()));
			Tier1Result tier1 = attachedByTheModule || namesNoDrug
					? new Tier1Result(null, null, null, false)
					: entailmentEnabled
							? selectClaim(reference.getIndex(), textByIndex, sentences, citations,
									floor, recordVectors, sentenceVectors, embedder, stats)
							: verdictTier1(reference.getIndex(), textByIndex, sentences, citations,
									floor, recordVectors, sentenceVectors, embedder, stats);
			tier1Results[i] = tier1;
			// The three reasons are named in one local rather than left as a multi-line condition in
			// the arm: this ternary's ORDER is what makes UNVERIFIABLE outrank DEMOTE_ONLY, the class
			// javadoc calls that precedence load-bearing and says it lives here, and a wrapped
			// condition makes the arms the hardest part of it to read.
			boolean unverifiable =
					attachedByTheModule || namesNoDrug || (entailmentEnabled && tier1.compoundClaim);
			disposition[i] = unverifiable
					? Disposition.UNVERIFIABLE
					: demoteOnlyIndexes.contains(Integer.valueOf(reference.getIndex()))
							? Disposition.DEMOTE_ONLY
							: Disposition.GRADED;
			// Tier-2 candidate: needs a concrete claim sentence to fact-check against the record.
			// Candidacy deliberately does NOT require a Tier-1 verdict: for an unambiguous claim
			// sentence the verdict is deferred (and may never be needed), and a broken Tier-1
			// embedder must not block the authoritative Tier-2 check it has no part in.
			// Citations of module-supplied reference material are never candidates: the judge's "yes"
			// is false assurance on recited reference prose (issue #106), and the skipped pair must
			// not consume the per-answer entailment cap that chart citations rely on — which the
			// safety findings were doing until issue #122, several per polypharmacy answer.
			// A COMPOUND claim unit is excluded for the parallel reason (issue #302): its statement
			// attaches different citations to different pieces of itself, so the record is asked to
			// entail a conjunction it answers for only part of, and a correct judge replies "no"
			// whether the citation is right or wrong. Published, that is what marked correct
			// medication citations as unsupported. EVERY exclusion sits OUTSIDE the budget branch
			// below, so the skipped pairs do not spend the per-answer cap single-claim citations rely
			// on.
			// One pair per claim unit the record is cited FOR, not only the one selected above: a record
			// cited correctly in one place and wrongly in another is a wrong citation, and grading the
			// claim nearest the record published it true (the "any allergies?" answer whose shellfish
			// record [232] was also cited for a sufentanil allergy). The selected claim comes first, so
			// a record cited once is judged exactly as before.
			if (entailmentEnabled && tier1.bestSentence != null
					&& tier1.recordText != null
					&& disposition[i] == Disposition.GRADED) {
				for (int s : claimUnitsCitedFor(reference.getIndex(), tier1, sentences)) {
					uses[i]++;
					if (entailmentBudget <= 0) {
						cappedCount++;
						continue;
					}
					entailmentBudget--;
					boolean selected = s == tier1.bestSentenceIdx;
					Sentence claim = sentences.get(s);
					String statement = stripCitationMarkers(selected ? tier1.bestSentence : claim.text);
					ClaimSupport support = selected ? tier1.claimRestsOn : citations.restsOn(claim, false);
					if (selected ? tier1.isolate : claim.isolate) {
						isolatePositions.add(i);
						isolateSources.add(tier1.recordText);
						isolateStatements.add(statement);
						isolateSupport.add(support);
						isolateClaims.add(claim);
					} else {
						batchPositions.add(i);
						batchSources.add(tier1.recordText);
						batchStatements.add(statement);
						batchSupport.add(support);
					}
				}
			}
		}

		// Per reference: whether some use was refuted, how many were entailed, and whether a refusal
		// was WITHHELD because that use's claim also rests on module-supplied reference material.
		boolean[] refuted = new boolean[references.size()];
		int[] entailedUses = new int[references.size()];
		boolean[] withheld = new boolean[references.size()];
		int withheldNegatives = 0;
		// One batched call confirms all NON-isolate pairs at once (the latency win); a null/short
		// result leaves those pairs unanswered.
		if (!batchSources.isEmpty()) {
			List<Boolean> batchVerdicts = safeEntailsBatch(batchSources, batchStatements);
			for (int k = 0; k < batchPositions.size(); k++) {
				Boolean verdict = (batchVerdicts != null && k < batchVerdicts.size())
						? batchVerdicts.get(k) : null;
				withheldNegatives += recordUse(batchPositions.get(k), verdict, batchSupport.get(k),
						demoteOnlyIndexes, refuted, entailedUses, withheld);
			}
		}
		// Isolate pairs (one sentence's overlapping fragments — a clause-scoped compound, or an
		// enumeration in either mode) get a single-pair call each, so the batched LLM cannot couple
		// their statements into each other's verdicts. Same contract as the batch.
		for (int k = 0; k < isolatePositions.size(); k++) {
			Sentence claim = isolateClaims.get(k);
			Boolean verdict;
			if (claim.listHeader != null) {
				verdict = safeEntailsListItem(isolateSources.get(k), claim.listHeader, claim.listItem);
			} else {
				List<Boolean> verdicts = safeEntailsBatch(Collections.singletonList(isolateSources.get(k)),
						Collections.singletonList(isolateStatements.get(k)));
				verdict = (verdicts != null && !verdicts.isEmpty()) ? verdicts.get(0) : null;
			}
			withheldNegatives += recordUse(isolatePositions.get(k), verdict, isolateSupport.get(k),
					demoteOnlyIndexes, refuted, entailedUses, withheld);
		}
		// A reference is refuted if ANY use was, entailed only if EVERY use was, and otherwise has no
		// Tier-2 verdict: a use the judge could not answer, or one past the cap, leaves the Tier-1
		// verdict standing as it always has. A null entry means "not a Tier-2 candidate" OR "Tier-2
		// could not verify" — Pass 2 keeps the Tier-1 verdict for both, so they collapse to one null
		// with no information lost. A withheld refusal is not that null: Pass 2 publishes nothing for
		// it, as it did when a reference had one use.
		Boolean[] tier2Verdict = new Boolean[references.size()];
		for (int i = 0; i < references.size(); i++) {
			if (refuted[i]) {
				tier2Verdict[i] = Boolean.FALSE;
			} else if (!withheld[i] && uses[i] > 0 && entailedUses[i] == uses[i]) {
				tier2Verdict[i] = Boolean.TRUE;
			}
		}

		// Lazy Tier-1: references whose cosine verdict was deferred at claim-selection time get it
		// computed now, but ONLY where Tier-2 did not reach a verdict — everywhere else the eager
		// cosine would have been overridden and its embedding cost (the dominant grounding cost on
		// CPU) wasted. Tier-2 reaches none where it failed or could not answer (cap overflow, engine
		// failure, unparseable reply) and where it was never asked — a reference-group citation, which
		// still needs its cosine because its FAIL is kept, and anything UNVERIFIABLE, which does not:
		// that publishes nothing either way, so computing the cosine would spend the pass this block
		// exists to avoid on a verdict Pass 2 discards. The guard below reads the DISPOSITION rather
		// than any one of its reasons, so a reason added to it is covered without an edit here.
		for (int i = 0; i < references.size(); i++) {
			if (tier2Verdict[i] == null && !withheld[i] && tier1Results[i].deferred
					&& disposition[i] != Disposition.UNVERIFIABLE) {
				tier1Results[i] = cosineVerdict(tier1Results[i], floor, references.get(i).getIndex(),
						sentences, recordVectors, sentenceVectors, embedder, stats);
			}
		}

		// Pass 2: assemble — Tier-2 is authoritative when it reached a verdict, else keep Tier-1. The
		// one exception is a chart citation whose claim is COMPOSITE, where Tier-2's negative is
		// withheld rather than published (issue #284, below).
		List<RecordReference> annotated = new ArrayList<RecordReference>(references.size());
		for (int i = 0; i < references.size(); i++) {
			Boolean verdict = tier1Results[i].verdict;
			Boolean llmVerdict = tier2Verdict[i];
			if (llmVerdict != null) {
				verdict = llmVerdict; // authoritative; null (no Tier-2 or unverifiable) -> keep Tier-1
			}
			// Composite claim (issue #284): the statement this chart record was graded against also
			// rests on a module-supplied finding, which supplies the RELATIONSHIP the record cannot
			// carry — so the judge's "no" is guaranteed by the composition and is a statement about
			// the question, not about the citation. It renders "could not verify" rather than "not
			// supported", the distinction #201 was filed over. Only the NEGATIVE is guaranteed, so a
			// "yes" still verifies; and with no Tier-2 verdict there is nothing guaranteed to
			// withhold, which is why Tier-1-only mode is untouched.
			//
			// Decided per USE in recordUse, against the claim that use judged, and published here: a
			// refusal from another of the record's uses still refutes it. Only GRADED references are
			// judged at all, which is what scopes it to a chart citation.
			if (withheld[i] && !refuted[i]) {
				verdict = null;
			}
			if (disposition[i] == Disposition.UNVERIFIABLE) {
				// Every arrangement reaching here publishes nothing, one of them a citation the
				// module attached (issue #305), in either mode. The enum constant is canonical for the
				// set and for why; what follows is #302's own case, which predates it.
				//
				// A compound claim unit under entailment publishes nothing (issue #302). Neither tier
				// asked a question about THIS citation: the judge was handed a conjunction the record
				// answers for only part of, and the cosine that would stand in for it is measured
				// against that same conjunction. Withholding only the pass and keeping the fail was
				// measured to reintroduce the issue's own harm — a correct citation whose diluted
				// cosine failed while the judge's yes had rescued it under main went from true to a
				// published false.
				//
				// The guard for THIS branch is compoundClaim_anEagerlyScoredCosineFailIsWithheldToo,
				// and only that one — weaken the test to `&& Boolean.TRUE.equals(verdict)` and it is
				// the single case in the suite that reddens. NOT
				// compoundClaim_publishesNothingWhicheverWayTheJudgeWouldHaveAnswered: its citations
				// take the deferred path, where no cosine is computed at all and the null it asserts
				// comes from the lazy-Tier-1 skip above rather than from here, so it stays green under
				// that mutation. Its own comment says as much; this one used to name it anyway.
				verdict = null;
			} else if (Boolean.TRUE.equals(verdict) && disposition[i] == Disposition.DEMOTE_ONLY) {
				// Demote-only: a cosine pass on a recited reference record carries no faithfulness
				// signal, so it renders unverified rather than verified; a fail (an off-topic
				// citation) still flags. What DOES check reference content is the family of
				// deterministic post-answer comparisons this class's javadoc enumerates — not this
				// pass, and not the DrugSafetyValidator chips, which this comment named until #337
				// and which are an independent list nothing reconciles against the answer. Named
				// rather than listed here deliberately: this comment and ADR Decision 25 are the two
				// homes of that list which defeated the previous two sweeps of it — ADR Decision 61
				// records what defeated each.
				verdict = null;
			}
			annotated.add(references.get(i).withGrounded(verdict));
		}
		if (cappedCount > 0) {
			log.info("Tier-2 entailment cap ({}) reached; {} citation(s) kept their Tier-1 verdict only",
					ChartSearchAiConstants.GROUNDING_ENTAILMENT_MAX_CHECKS, cappedCount);
		}
		// The withheld negative is the one verdict this pass computes and keeps nowhere: unlike the
		// reference-group false, which #201 leaves on the RecordReference and withholds at the wire,
		// this one is overwritten here, so without a line it is unrecoverable after the fact.
		//
		// INFO, matching the cap line above it, and that bounds what it is for: core ships
		// org.openmrs at WARN, so this reaches a maintainer who has raised the logger and nobody
		// else. It is a diagnostic for someone already looking, not the arriving signal #149 argues
		// a configuration error needs — the withholding is deliberate behaviour, not a misconfigured
		// deployment, so nothing here is the operator's to fix.
		if (withheldNegatives > 0) {
			log.info("Citation grounding: withheld {} not-entailed verdict(s) whose claim also rested on "
					+ "module-supplied reference material; those citations render unverified (issue #284)",
					withheldNegatives);
		}
		// One summary line instead of a per-citation stacktrace: the usual cause is a
		// misconfigured/absent embedding model, which would otherwise spam the log once
		// per citation and bury the root cause.
		if (stats.embedFailures > 0) {
			log.warn("Citation grounding: could not verify {} of {} citation(s) — querystore's embedding "
					+ "provider failed ({}); those citations are left unverified (Tier-2 entailment still "
					+ "applies wherever it was asked). Ensure querystore's embedding model is configured.",
					stats.embedFailures, references.size(), stats.firstError);
		}
		return annotated;
	}

	/**
	 * Claim selection for entailment-enabled grounding: identifies the claim sentence Tier-2 will
	 * fact-check for one cited index — or, where that sentence turns out to be a COMPOUND claim unit,
	 * the one whose verdict {@link #verify} will discard, since it asks Tier-2 nothing about such a
	 * citation and publishes nothing for it (issue #302). The choice still has to be made: this method
	 * runs before the disposition is known, and on the ambiguous branch its argmax is what computes the
	 * cosine that Pass 2 then throws away.
	 * Runs Tier-1 embeds ONLY when the choice is ambiguous.
	 * The common case — exactly one candidate sentence (a list-style answer where each line cites
	 * its own record, a clause under clause-scope, or an enumeration item in either mode) — selects
	 * deterministically with no
	 * embedding work, and the cosine verdict is DEFERRED ({@link Tier1Result#deferred}): it is
	 * computed lazily by {@link #cosineVerdict} only if Tier-2 fails to produce a verdict.
	 * With several candidates the eager cosine argmax runs exactly as {@link #verdictTier1}
	 * would, so the chosen statement is byte-identical to the eager path's; the verdict then
	 * comes for free and is not deferred. Never throws: a selection-embedding failure yields a
	 * {@code null}-verdict, no-claim result (no Tier-2 candidate), mirroring the eager path.
	 */
	private Tier1Result selectClaim(int index, Map<Integer, String> textByIndex,
			List<Sentence> sentences, AnswerCitations citations, double floor,
			Map<Integer, float[]> recordVectors, Map<Integer, float[]> sentenceVectors,
			TextEmbedder embedder, GroundingStats stats) {
		String recordText = textByIndex.get(index);
		if (recordText == null || recordText.trim().isEmpty()) {
			return new Tier1Result(null, null, null, false); // nothing to compare against
		}
		// Candidate claim sentences: the ones citing this index inline; when none does
		// (citations-array-only), every sentence is a candidate — same fallback as the
		// eager path, so the selected statement cannot differ from it.
		List<Integer> candidates = new ArrayList<Integer>();
		for (int s = 0; s < sentences.size(); s++) {
			if (sentences.get(s).cites(index)) {
				candidates.add(Integer.valueOf(s));
			}
		}
		// No sentence attributed this record to anything, so whatever statement is selected below is
		// the module's GUESS out of the whole answer — which is what AnswerCitations.restsOn widens
		// for: otherwise the composite-claim rule in Pass 2 would turn on which sentence the cosine
		// argmax happened to land on, and the same answer written as two sentences instead of one
		// would grade differently (issue #284).
		boolean guessed = candidates.isEmpty();
		if (guessed) {
			for (int s = 0; s < sentences.size(); s++) {
				candidates.add(Integer.valueOf(s));
			}
		}
		if (candidates.isEmpty()) {
			return new Tier1Result(null, null, recordText, false); // no sentences (empty answer)
		}
		if (candidates.size() == 1) {
			int only = candidates.get(0).intValue();
			Sentence claim = sentences.get(only);
			return new Tier1Result(null, claim.text, recordText, claim.isolate, claim.compoundClaim(),
					only, true, citations.restsOn(claim, guessed));
		}
		try {
			float[] recordVector = embedRecord(index, recordText, recordVectors, embedder);
			double best = -Double.MAX_VALUE;
			int bestIdx = -1;
			for (Integer candidate : candidates) {
				int s = candidate.intValue();
				double sim = similarity(recordVector, s, sentences, sentenceVectors, embedder);
				if (sim > best) {
					best = sim;
					bestIdx = s;
				}
			}
			Sentence claim = sentences.get(bestIdx);
			return new Tier1Result(Boolean.valueOf(best >= floor), claim.text, recordText,
					claim.isolate, claim.compoundClaim(), bestIdx, false,
					citations.restsOn(claim, guessed));
		}
		catch (RuntimeException e) {
			stats.recordFailure(e);
			return new Tier1Result(null, null, recordText, false);
		}
	}

	/**
	 * Every claim unit Tier-2 judges a reference against: the one {@link #selectClaim} selected, first,
	 * then each other unit citing the record inline. A record cited once is judged exactly as before;
	 * one cited for several claims must hold for each, because a citation attached to a claim its record
	 * does not support is wrong however well the same record supports another.
	 *
	 * <p>A COMPOUND unit is left out, for the reason {@link Sentence#compoundClaim()} gives: the judge's
	 * answer there says nothing about this citation. Where the SELECTED unit is compound the reference
	 * never reaches here, since {@link #verify} makes it {@link Disposition#UNVERIFIABLE}.
	 * A record no sentence cites inline has only its selected (guessed) unit.
	 */
	private static List<Integer> claimUnitsCitedFor(int index, Tier1Result selected,
			List<Sentence> sentences) {
		List<Integer> units = new ArrayList<Integer>();
		units.add(Integer.valueOf(selected.bestSentenceIdx));
		for (int s = 0; s < sentences.size(); s++) {
			Sentence sentence = sentences.get(s);
			if (s != selected.bestSentenceIdx && sentence.cites(index) && !sentence.compoundClaim()) {
				units.add(Integer.valueOf(s));
			}
		}
		return units;
	}

	/**
	 * Records one judged use of a reference into the per-reference tallies {@link #verify} combines,
	 * and answers 1 where it WITHHELD the use's refusal, 0 otherwise, for the summary log line.
	 *
	 * <p>A refusal is withheld when the claim that use judged also rests on module-supplied reference
	 * material (issue #284): the composition guarantees the "no", so it says nothing about the
	 * citation. Asked of the use's OWN claim, so that a composite claim elsewhere cannot withhold the
	 * refusal of a plain one, nor the reverse.
	 */
	private static int recordUse(int position, Boolean verdict, ClaimSupport support,
			Set<Integer> demoteOnlyIndexes, boolean[] refuted, int[] entailedUses, boolean[] withheld) {
		if (Boolean.FALSE.equals(verdict)) {
			if (restsOnReferenceMaterial(support, demoteOnlyIndexes)) {
				withheld[position] = true;
				return 1;
			}
			refuted[position] = true;
		} else if (Boolean.TRUE.equals(verdict)) {
			entailedUses[position]++;
		}
		return 0;
	}

	/**
	 * The citations one answer carries, split by whether any sentence ANCHORS them with an inline
	 * {@code [N]} marker — computed once per {@link #verify} call and the input to every
	 * {@link Tier1Result#claimRestsOn}.
	 *
	 * <p>The split matters because an UNANCHORED citation — one the model listed only in the
	 * structured {@code citations} array — is attached to no statement in particular, so it is
	 * evidence offered for the answer as a whole. Either side of a composite claim can be unanchored.
	 * #284 measured the CHART side that way (its second live shape puts the allergy record in the
	 * array only); the reference side is the same shape reversed and is covered by symmetry, not by
	 * a measurement. Reading markers alone would make the verdict turn on which half the model
	 * happened to punctuate.
	 */
	private static final class AnswerCitations {

		/** Every index the prose marks up, from the sentences' own carried sets rather than a
		 *  re-parse of the answer. */
		final Set<Integer> anchored;

		/**
		 * Every cited index no sentence marks up. Belongs to no statement, therefore to all.
		 *
		 * <p><b>Since issue #305 that is not true of every member.</b> A citation the MODULE attached
		 * carries no marker either, so it lands here — and it was offered in support of nothing at
		 * all, rather than of the answer as a whole. It joins every claim's {@link #restsOn} anyway,
		 * and that is inert rather than right: the only reader,
		 * {@link CitationGroundingVerifier#restsOnReferenceMaterial}, asks only whether some
		 * {@code demoteOnlyIndexes} member is among them, and an attached index is always
		 * chart-group — the derivation
		 * resolves allergy and condition uuids, and the {@code safety_finding} mappings are appended
		 * after the injector's uuid index is built, so a finding can never attach a finding. Stated
		 * because the #284 widening rests on the sentence above, and it is now weaker than it reads:
		 * excluding an attached index here would be a behaviour change with no case to its name, so
		 * the residue is disclosed rather than closed.
		 */
		final Set<Integer> unanchored;

		AnswerCitations(List<Sentence> sentences, List<RecordReference> references) {
			// Once per DISTINCT set, by identity, and not once per sentence. Since issue #448 every
			// fragment of a sentence SHARES that sentence's set rather than copying it, so the
			// sentences of one split all present the same instance — and unioning it per fragment
			// would cost the fragment count times the marker count, both of which are the marker
			// count. That is the answer-quadratic shape #448 is about, surviving in the consumer
			// after the splitter was bounded, and invisible to an allowance counted in characters.
			Set<Integer> merged = new HashSet<Integer>();
			Set<Set<Integer>> unioned = Collections
					.newSetFromMap(new IdentityHashMap<Set<Integer>, Boolean>());
			for (Sentence sentence : sentences) {
				if (unioned.add(sentence.sourceCitedIndexes)) {
					merged.addAll(sentence.sourceCitedIndexes);
				}
			}
			anchored = Collections.unmodifiableSet(merged);
			Set<Integer> unmarked = new HashSet<Integer>();
			for (RecordReference reference : references) {
				Integer index = Integer.valueOf(reference.getIndex());
				if (!anchored.contains(index)) {
					unmarked.add(index);
				}
			}
			unanchored = Collections.unmodifiableSet(unmarked);
		}

		/**
		 * What the statement selected for one citation rests on: its claim sentence's own source
		 * citations — or, where the pairing was GUESSED because nothing anchored this record, every
		 * anchored citation, since the statement was then chosen out of the whole answer. The
		 * unanchored citations join either case, for the reason above.
		 *
		 * <p>A VIEW over those two sets and never a copy of them, because this is called once per
		 * reference and the claim's own set holds one entry per distinct marker in its sentence —
		 * so a copy is the reference count times the marker count, retained in
		 * {@link Tier1Result#claimRestsOn} for the length of the pass — so a marker-dense answer at
		 * a handful of cited records exhausted the heap through this method while the splitter's own
		 * allowance had already refused the split and logged that it had. ADR Decision 103 carries
		 * the heap sweep that bounds it. Both operands are unmodifiable, so sharing them is safe.
		 */
		ClaimSupport restsOn(Sentence claim, boolean guessed) {
			return new ClaimSupport(unanchored, guessed ? anchored : claim.sourceCitedIndexes);
		}
	}

	/**
	 * The citations one selected statement rests on, as a membership question over the two sets that
	 * answer it rather than as their union — see {@link AnswerCitations#restsOn} for why the union is
	 * not materialised, and {@link Tier1Result#claimRestsOn} for what reads it.
	 */
	private static final class ClaimSupport {

		/** What a reference with no selected claim sentence rests on: nothing. */
		static final ClaimSupport NONE = new ClaimSupport(Collections.<Integer> emptySet(),
				Collections.<Integer> emptySet());

		private final Set<Integer> unanchored;

		/** The claim's own citations, or every anchored citation where the pairing was guessed. */
		private final Set<Integer> own;

		ClaimSupport(Set<Integer> unanchored, Set<Integer> own) {
			this.unanchored = unanchored;
			this.own = own;
		}

		boolean contains(Integer index) {
			return own.contains(index) || unanchored.contains(index);
		}
	}

	/**
	 * Whether one citation's claim statement rests on module-supplied reference material as well as
	 * on its own record — a COMPOSITE claim, whose Tier-2 negative is guaranteed by the composition
	 * and therefore says nothing about the citation (issue #284; see the class javadoc).
	 *
	 * <p>Membership is the caller's {@code demoteOnlyIndexes}, derived once per call through
	 * {@link ChartSearchAiUtils#isGroundingDemoteOnly} — never a resource type compared here, which
	 * is the mistake #122 exists to stop being made a second time.
	 */
	private static boolean restsOnReferenceMaterial(ClaimSupport claimRestsOn,
			Set<Integer> demoteOnlyIndexes) {
		// Iterates the reference-group indexes and not the claim's citations: the first is bounded by
		// the chart's cited records, the second by the answer's markers, which a remote endpoint
		// chooses. Same answer, and the loop no longer grows with the answer (#448).
		for (Integer demoteOnly : demoteOnlyIndexes) {
			if (claimRestsOn.contains(demoteOnly)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Lazily computes the deferred Tier-1 cosine verdict for a reference whose Tier-2 check
	 * produced no verdict — because it failed or could not answer (cap overflow, engine failure,
	 * unparseable reply), or because it was never asked AND a Tier-1 verdict could still be published.
	 * A compound claim unit does not reach here at all: it publishes nothing, so its caller skips it. Reuses the per-call
	 * record/sentence vector caches, so the work and the result are exactly what the eager path
	 * would have produced for the same (record, claim sentence) pair. Never throws: an embedding
	 * failure degrades to a {@code null} ("could not verify") verdict.
	 *
	 * <p>{@link Tier1Result#claimRestsOn} is carried across because it is part of the selection this
	 * copy replaces, not because a caller reads it afterwards: the composite-claim rule fires only
	 * where Tier-2 DID reach a verdict, which is the one case this method is not called in. Dropping
	 * it on the copy would be invisible today and wrong the moment that gate widens.
	 */
	private Tier1Result cosineVerdict(Tier1Result selected, double floor, int index,
			List<Sentence> sentences, Map<Integer, float[]> recordVectors,
			Map<Integer, float[]> sentenceVectors, TextEmbedder embedder, GroundingStats stats) {
		try {
			float[] recordVector = embedRecord(index, selected.recordText, recordVectors, embedder);
			double sim = similarity(recordVector, selected.bestSentenceIdx, sentences,
					sentenceVectors, embedder);
			return new Tier1Result(Boolean.valueOf(sim >= floor), selected.bestSentence,
					selected.recordText, selected.isolate, selected.compoundClaim,
					selected.bestSentenceIdx, false, selected.claimRestsOn);
		}
		catch (RuntimeException e) {
			stats.recordFailure(e);
			return new Tier1Result(null, selected.bestSentence, selected.recordText,
					selected.isolate, selected.compoundClaim, selected.bestSentenceIdx, false,
					selected.claimRestsOn);
		}
	}

	/**
	 * Computes the Tier-1 cosine verdict for one cited index and identifies the single best-matching
	 * claim sentence — a per-citation fragment wherever the sentence was split, by clause scope or by
	 * enumeration — used as the Tier-2 entailment target. Never throws: an embedding failure yields a {@code null} verdict.
	 */
	private Tier1Result verdictTier1(int index, Map<Integer, String> textByIndex,
			List<Sentence> sentences, AnswerCitations citations, double floor,
			Map<Integer, float[]> recordVectors, Map<Integer, float[]> sentenceVectors,
			TextEmbedder embedder, GroundingStats stats) {
		String recordText = textByIndex.get(index);
		if (recordText == null || recordText.trim().isEmpty()) {
			return new Tier1Result(null, null, null, false); // nothing to compare against
		}
		try {
			float[] recordVector = embedRecord(index, recordText, recordVectors, embedder);

			// Track whether ANY comparison happened separately from the best
			// score: a negative cosine is the strongest "not grounded" signal,
			// so it must produce FALSE, not be mistaken for "nothing to compare".
			double best = -Double.MAX_VALUE;
			String bestSentence = null;
			boolean bestIsolate = false;
			int bestIdx = -1;
			boolean compared = false;
			boolean anyInlineCite = false;
			for (int s = 0; s < sentences.size(); s++) {
				if (sentences.get(s).cites(index)) {
					anyInlineCite = true;
					compared = true;
					double sim = similarity(recordVector, s, sentences, sentenceVectors, embedder);
					if (sim > best) {
						best = sim;
						bestSentence = sentences.get(s).text;
						bestIsolate = sentences.get(s).isolate;
						bestIdx = s;
					}
				}
			}
			// No sentence cited this index inline (citations-array-only): fall
			// back to the best match against any sentence, so a record wholly
			// unrelated to the answer is still flagged without over-flagging a
			// record the model legitimately listed but did not inline-cite.
			if (!anyInlineCite) {
				for (int s = 0; s < sentences.size(); s++) {
					compared = true;
					double sim = similarity(recordVector, s, sentences, sentenceVectors, embedder);
					if (sim > best) {
						best = sim;
						bestSentence = sentences.get(s).text;
						bestIsolate = sentences.get(s).isolate;
						bestIdx = s;
					}
				}
			}

			if (!compared) {
				return new Tier1Result(null, null, recordText, false); // no sentences (empty answer)
			}
			// compoundClaim is reported false, not computed: this method runs only when entailment is
			// OFF (it is the other arm of the ternary that calls selectClaim), and the withholding the
			// flag feeds is gated on entailment being ON, so nothing can read a value computed here.
			//
			// The mode restriction is therefore guarded TWICE — here and by `entailmentEnabled &&` in
			// verify's Disposition fill — and each guard alone is sufficient, which means neither is
			// individually observable: measured, breaking either one leaves all of
			// CitationGroundingVerifierTest green and only breaking BOTH reddens
			// compoundClaim_leavesTheTier1OnlyPathUntouched. Do not read that case as a guard on this
			// line. If the gate is ever deliberately removed, both places have to move together.
			if (bestIdx < 0) {
				// Compared, but no comparison ever won: only a non-finite similarity does that, and
				// then there is no claim sentence to record. Returned without one rather than
				// indexing on -1, which would throw into the catch below and report an embedding
				// failure for an arithmetic edge — turning this branch's FALSE into a null.
				return new Tier1Result(Boolean.valueOf(best >= floor), bestSentence, recordText,
						bestIsolate, false, -1, false, ClaimSupport.NONE);
			}
			// claimRestsOn is recorded on this path too, though nothing reads it here: the
			// composite-claim rule fires only on a Tier-2 negative and this is the Tier-1-only path.
			// Populated anyway so the field means the same thing wherever a claim was selected —
			// ClaimSupport.NONE is "no claim", not "a claim that rests on nothing", and the
			// difference is fail-OPEN if the rule's gate ever widens.
			return new Tier1Result(Boolean.valueOf(best >= floor), bestSentence, recordText, bestIsolate,
					false, bestIdx, false, citations.restsOn(sentences.get(bestIdx), !anyInlineCite));
		}
		catch (RuntimeException e) {
			// Never break the search path on a verification failure; count it for the
			// single summary log in verify() rather than spamming per citation.
			stats.recordFailure(e);
			return new Tier1Result(null, null, recordText, false);
		}
	}

	/**
	 * Wraps the batched Tier-2 call so a failure degrades to all-"could not verify" ({@code null}),
	 * leaving every affected citation on its Tier-1 verdict — the verifier never breaks the search
	 * path. Returns {@code null} (not an empty list) on failure so the caller can tell "batch failed"
	 * from "batch ran and returned verdicts".
	 */
	private Boolean safeEntailsListItem(String source, String header, String item) {
		try {
			return llmProvider.entailsListItem(source, header, item);
		}
		catch (RuntimeException e) {
			log.warn("Tier-2 list-item entailment failed; keeping the Tier-1 verdict", e);
			return null;
		}
	}

	private List<Boolean> safeEntailsBatch(List<String> sources, List<String> statements) {
		try {
			return llmProvider.entailsBatch(sources, statements);
		}
		catch (RuntimeException e) {
			log.warn("Tier-2 batch entailment failed for {} citation(s); keeping Tier-1 verdicts",
					sources.size(), e);
			return null;
		}
	}

	/**
	 * Removes inline {@code [N]} citation markers so the entailment STATEMENT is
	 * the clinical claim alone — the markers are UI metadata, not part of what
	 * the record must support, and leaving them in only adds noise the fact-check
	 * LLM has to ignore.
	 */
	static String stripCitationMarkers(String text) {
		return ChartSearchAiUtils.INLINE_CITATION.matcher(text).replaceAll("").trim();
	}

	/** Tier-1 outcome plus the claim sentence/clause, record text, whether that clause must be
	 *  Tier-2 verified in isolation, and whether it is a compound claim unit — what {@link #verify}
	 *  needs to decide whether Tier-2 runs at all and, if it does, how. */
	private static class Tier1Result {

		final Boolean verdict;

		final String bestSentence;

		final String recordText;

		/** True when {@link #bestSentence} is a per-citation fragment of a multi-citation sentence —
		 *  a clause under clause-scope, or an enumeration item in either mode — so it must be Tier-2
		 *  verified in its own call rather than co-batched. */
		final boolean isolate;

		/** Index of {@link #bestSentence} in the verify-call's sentence list, or -1 when there is
		 *  none — lets the lazy cosine pass reuse the per-call sentence-vector cache. */
		final int bestSentenceIdx;

		/** True when the Tier-1 cosine verdict was deferred at claim-selection time (entailment
		 *  mode, unambiguous claim sentence) and must be computed lazily by
		 *  {@link #cosineVerdict} if Tier-2 yields no verdict for the reference. */
		final boolean deferred;

		/** True when the selected claim unit is a COMPOUND claim ({@link Sentence#compoundClaim()}).
		 *  {@link #verify} reads it once, at claim selection, folding it with the entailment mode into
		 *  the reference's {@link Disposition}, and decides from that afterwards — so
		 *  {@link #cosineVerdict} rebuilding a Tier1Result cannot drop it. A flag lost in that rebuild would fail OPEN: the withholding silently
		 *  ceases and whatever cosine verdict exists is published, in either direction. The rebuild
		 *  carries it anyway, so the field is not stale for a later reader; that is belt-and-braces,
		 *  not what correctness rests on. */
		final boolean compoundClaim;

		/** Every citation the SELECTED statement rests on: the claim sentence's own
		 *  {@link Sentence#sourceCitedIndexes} — or every ANCHORED citation in the answer where the
		 *  pairing was GUESSED (see {@link #selectClaim}) — and, on either branch, the answer's
		 *  UNANCHORED citations, which belong to no statement and therefore to all. See
		 *  {@link AnswerCitations#restsOn}, which is the only thing that builds this. Supports nothing
		 *  where no claim sentence was selected. Read by the composite-claim rule in Pass 2 of
		 *  {@link #verify}. */
		final ClaimSupport claimRestsOn;

		Tier1Result(Boolean verdict, String bestSentence, String recordText, boolean isolate) {
			this(verdict, bestSentence, recordText, isolate, false, -1, false);
		}

		Tier1Result(Boolean verdict, String bestSentence, String recordText, boolean isolate,
				boolean compoundClaim, int bestSentenceIdx, boolean deferred) {
			this(verdict, bestSentence, recordText, isolate, compoundClaim, bestSentenceIdx, deferred,
					ClaimSupport.NONE);
		}

		Tier1Result(Boolean verdict, String bestSentence, String recordText, boolean isolate,
				boolean compoundClaim, int bestSentenceIdx, boolean deferred,
				ClaimSupport claimRestsOn) {
			this.verdict = verdict;
			this.bestSentence = bestSentence;
			this.recordText = recordText;
			this.isolate = isolate;
			this.compoundClaim = compoundClaim;
			this.bestSentenceIdx = bestSentenceIdx;
			this.deferred = deferred;
			this.claimRestsOn = claimRestsOn;
		}
	}

	private double similarity(float[] recordVector, int sentenceIdx,
			List<Sentence> sentences, Map<Integer, float[]> sentenceVectors, TextEmbedder embedder) {
		float[] sentenceVector = sentenceVectors.get(sentenceIdx);
		if (sentenceVector == null) {
			sentenceVector = embedder.embed(sentences.get(sentenceIdx).text);
			sentenceVectors.put(sentenceIdx, sentenceVector);
		}
		return ChartSearchAiUtils.cosineSimilarity(recordVector, sentenceVector);
	}

	private float[] embedRecord(int index, String recordText, Map<Integer, float[]> recordVectors,
			TextEmbedder embedder) {
		float[] vector = recordVectors.get(index);
		if (vector == null) {
			vector = embedder.embed(recordText);
			recordVectors.put(index, vector);
		}
		return vector;
	}

	/**
	 * The characters one answer's PER-MARKER splitting may materialise, across both splitters
	 * together — {@link FragmentBudget} spends it, and a sentence it cannot pay for is graded whole.
	 *
	 * <p>Both splitters build one fragment per inline {@code [N]} marker whose length is of the
	 * order of its sentence's own, so a sentence of length L with M markers costs about
	 * M&times;L characters, and neither M nor L is bounded: {@code SENTENCE_BOUNDARY} reads a
	 * one-line answer as a single sentence of the whole answer's length, and with the remote engine
	 * the answer's length is the endpoint's choice. The allowance is spent per ANSWER rather than
	 * per sentence, which is what makes the total linear in the answer length. Why it is a fixed
	 * constant, which alternatives were rejected and what the sizing measured: ADR Decision 103,
	 * issue #448.
	 *
	 * <p><strong>What the value is a bound OF.</strong> Fragment TEXT, and the heap a split holds is
	 * a small multiple of that once each fragment's own {@code Sentence}, {@code String} and
	 * singleton set are counted — so size a change to it against the characters and then measure,
	 * rather than reading the characters as the heap. Splitting a 16&nbsp;KB answer (this module's own local engine is capped
	 * at {@link ChartSearchAiConstants#DEFAULT_LLM_MAX_OUTPUT_TOKENS} tokens, on that order) whose
	 * every sentence carried ten markers costs about 8e4, a twelfth of it.
	 *
	 * <p><strong>What crosses it is markers times sentence length, not length alone.</strong> Two
	 * figures, both measured 2026-09-17 by driving {@link #splitIntoClauseScopedSentences}. A degenerate
	 * one-line answer of 3,457 characters carrying 594 distinct markers is refused, the smallest of
	 * that shape which is — 593 markers, 3,451 characters, still split into 593 clauses. And over
	 * the 52 captured answers under {@code eval/drift-metric/fixtures}, 37 of which carry markers,
	 * the largest split either splitter CHARGES for is 474 characters, on a 346-character answer.
	 * Those two points are what is recorded, rather than a rule about which answers reach the
	 * allowance: successive drafts of such a rule were each refuted by the next measurement, so
	 * measure the shape in front of you instead. What follows from the arithmetic alone is enough: a
	 * refusal is not a remote-endpoint-only event, and on the degenerate shape it is the rule
	 * working rather than a gap in it, since such a sentence has no clause worth grading.
	 */
	static final long MAX_SPLIT_FRAGMENT_CHARS = 1_000_000L;

	/**
	 * One answer's running allowance over {@link #MAX_SPLIT_FRAGMENT_CHARS}, spent by
	 * {@link #newFragment} and shared by both splitters so neither can spend a full one of its own.
	 * Charged exactly, as each fragment is built, and never refunded — ADR Decision 103 records why
	 * a refund puts the copying work back.
	 *
	 * <p>One is created at the two answer entry points and nowhere else, and everything below them
	 * is handed it as a parameter — {@code ArchitectureGuardTest.aSplitAllowanceIsCreatedOnlyAtTheTwoAnswerEntryPoints}.
	 * A splitter that makes one of its own is bounded per SENTENCE, which is the cap Decision 103
	 * rejects, and it passes every other rule this change added.
	 *
	 * <p>The fragment is built before it is charged, so a sentence whose split is refused has
	 * materialised one fragment it discards — and a sentence can be refused by each splitter in
	 * turn, so that is up to two per sentence, each at most its own sentence's length. The
	 * characters one answer materialises are therefore bounded by
	 * {@link #MAX_SPLIT_FRAGMENT_CHARS} plus about twice the answer: a constant plus O(answer),
	 * which is the linearity issue #448 asks for.
	 */
	private static final class FragmentBudget {

		private long remaining = MAX_SPLIT_FRAGMENT_CHARS;

		/**
		 * Sentences graded whole because this answer could not pay to split them, by IDENTITY —
		 * because both splitters can refuse the SAME sentence in turn (an enumeration refused by
		 * {@link #splitEnumeration} is handed on whole and offered to {@link #splitIntoClauses}),
		 * and it is one sentence graded whole either way. Counting the refusals rather than the
		 * sentences reported up to twice the truth.
		 */
		private final Set<Sentence> refusedSentences = Collections
				.newSetFromMap(new IdentityHashMap<Sentence, Boolean>());

		/** Deducts {@code chars} and answers true, or answers false having deducted nothing. */
		boolean charge(long chars) {
			if (chars > remaining) {
				return false;
			}
			remaining -= chars;
			return true;
		}

		void refused(Sentence sentence) {
			refusedSentences.add(sentence);
		}

		/**
		 * Says how many sentences of this answer were graded whole — once, for the whole answer, and
		 * only where it happened. An answer that crosses the allowance refuses on most of the
		 * sentences after it, so a line per refusal would write the attacker's own answer length into
		 * the log that many times over; and the count a maintainer needs is the answer's total, not
		 * the first sentence's.
		 *
		 * <p>Counts only, never the sentence: a grounding line that quoted it would write the
		 * patient's own clinical text into the default server log, which is the rule issue #439
		 * established for this class of message.
		 *
		 * <p><strong>WARN and not the INFO its neighbours use.</strong> The cap and withholding lines
		 * above report deliberate behaviour "nothing here is the operator's to fix". This one is the
		 * opposite: what produces an answer this long is the configured LLM endpoint, and whether
		 * that endpoint is merely misbehaving or hostile is the operator's to find out.
		 */
		void report() {
			if (refusedSentences.isEmpty()) {
				return;
			}
			log.warn("Citation grounding: per-marker claim splitting refused for {} sentence(s) of "
					+ "this answer — one answer may materialise {} characters of claim fragments and "
					+ "this one asked for more, so those sentences are graded whole rather than split "
					+ "per citation.",
					Integer.valueOf(refusedSentences.size()),
					Long.valueOf(MAX_SPLIT_FRAGMENT_CHARS));
		}
	}

	/**
	 * Splits the answer into sentences, recording for each the set of {@code [N]}
	 * indices it cites inline. Returns an empty list for null/blank answers.
	 *
	 * <p>A sentence that ENUMERATES its citations is split per item by
	 * {@link #splitEnumeration} — in BOTH scoping modes, because an enumeration's claim is
	 * mis-identified rather than merely wide-scoped (issue #278), and in both subject to the
	 * answer's split allowance, {@link #MAX_SPLIT_FRAGMENT_CHARS}. Every other sentence is returned
	 * whole, so sentence-scope keeps handing a compound sentence's citations one shared statement.
	 */
	static List<Sentence> splitIntoCitedSentences(String answer) {
		FragmentBudget budget = new FragmentBudget();
		List<Sentence> sentences = splitIntoCitedSentences(answer, budget);
		budget.report();
		return sentences;
	}

	/**
	 * The same split against a caller's allowance, so {@link #splitIntoClauseScopedSentences} spends
	 * ONE {@link FragmentBudget} over both the enumeration pass and its own clauses.
	 *
	 * <p>Consequence worth naming: that whole enumeration pass runs before the first clause is
	 * built, so enumeration spending has priority over clause spending rather than competing with
	 * it. An answer whose enumerations exhaust the allowance leaves every later sentence
	 * clause-unsplit. The alternative — an allowance per PASS — is not the per-sentence cap the
	 * constant's javadoc rejects, which grows with the answer; it is a silently doubled one, which
	 * is what {@code oneAllowanceIsSharedBySplittingBOTHShapesOfOneAnswer} refuses.
	 */
	private static List<Sentence> splitIntoCitedSentences(String answer, FragmentBudget budget) {
		List<Sentence> sentences = new ArrayList<Sentence>();
		if (answer == null || answer.trim().isEmpty()) {
			return sentences;
		}
		for (String raw : SENTENCE_SPLIT.split(answer)) {
			if (raw.trim().isEmpty()) {
				continue;
			}
			Sentence sentence = newSentence(raw);
			List<Sentence> items = splitEnumeration(sentence, budget);
			if (items != null) {
				sentences.addAll(items);
			} else {
				sentences.add(sentence);
			}
		}
		return sentences;
	}

	/**
	 * Most whitespace-separated words an enumerated item may carry and still be treated as a NAME
	 * rather than a clause. The split is only sound while the shared preamble carries the sentence's
	 * SUBJECT; an item long enough to be a clause may carry its own, and then the siblings' claims lose
	 * it — "Findings: the patient has diabetes [1] and asthma [2]" would ask about "Findings: asthma",
	 * which a family-history record for someone else's asthma entails. That is a citation published
	 * grounded=true that the whole-sentence claim correctly refused: fail-OPEN, in the exact
	 * subject-flip case Tier-2 exists to catch, so the bound refuses the split instead.
	 *
	 * <p><strong>This is a heuristic and the honest limit of it is stated rather than implied.</strong>
	 * Whether the preamble holds the subject is not decidable from the text without parsing it, and I
	 * could not establish a general discriminator. Word count is a proxy for "noun phrase, not clause":
	 * 3 admits the widest name-with-qualifier form the live answers produce ("Aspirin (drug allergen)")
	 * and the bare names beside it, and refuses a four-word clause. Candidates considered and NOT
	 * chosen, with no evidence separating them: requiring a comma between markers (a serial-list
	 * signal, but it admits "…diabetes [1], and asthma [2]" and refuses the common two-item "X [1] and
	 * Y [2]" list), and testing only the FIRST item (the subject can only be lost from item 1, but a
	 * later clause-shaped item is equally a sign the colon is a lead-in rather than a list header).
	 * Both directions of error are bounded the same way: too strict leaves a citation mis-scoped, which
	 * is today's behaviour and visible; too loose publishes a wrong verdict silently. So when in doubt
	 * this refuses to split.
	 *
	 * <p>Length is not the subject test at all, and this bound was measured down from doing that job.
	 * {@link #CLAUSE_MARKER} refuses a clause by its GRAMMAR at any length, which is both sharper and
	 * sufficient for every subject-bearing shape tested — a long item with no pronoun and no finite verb
	 * is a noun phrase, and splitting on it is correct rather than unsafe. What remains here is only a
	 * backstop against runaway text, so the claim handed to the judge stays bounded.
	 *
	 * <p><strong>Measured 2026-08-18, which is why it is 8 and not 3.</strong> Driving
	 * {@link #splitIntoCitedSentences} (the production splitter, no predicate re-expressed) over the
	 * 7452 names the real {@code DdiDrugReferenceSource.parse} publishes from the shipped 19 MB KB, a
	 * bound of 3 refuses <strong>1190</strong> of them — 16% of real drug names, a far bigger loss than
	 * the clause it was added to catch, and every one a citation left mis-scoped. 8 refuses 93 (1.2%).
	 * Raise this only with a fresh sweep; the distribution is long-tailed, so a value chosen by eye is
	 * wrong in the tail that matters.
	 */
	private static final int MAX_ENUMERATION_ITEM_WORDS = 8;

	/**
	 * Marks an enumerated item as a CLAUSE rather than a name, at any length — a personal pronoun or
	 * possessive, or a finite verb of clinical assertion. Any of these means the
	 * item carries its own subject, so the shared preamble is not the sentence's subject and splitting
	 * would strip it from the siblings (see {@link #MAX_ENUMERATION_ITEM_WORDS} for the failure that
	 * causes).
	 *
	 * <p>This exists because the word bound alone is POROUS, which is worth stating plainly rather than
	 * leaving for the next reader to rediscover: "he has diabetes" is three words, so it clears the
	 * bound while being exactly the clause the bound was added to refuse. Length is a proxy for
	 * "name, not clause"; these tokens say so directly, so the two nets are independent rather than
	 * redundant — one bounds size, the other detects grammar.
	 *
	 * <p>This net does NOT make the rule sound, and no claim is made that it does; it refuses the
	 * subject-bearing shapes that have been constructed and tested, and a verbless clause would pass.
	 *
	 * <p><strong>The set was measured against real names, and that removed two members.</strong> Both
	 * sweeps drive {@link #splitIntoCitedSentences} — the production splitter, no predicate
	 * re-expressed — and attribute each refusal at the CURRENT bound, so these figures are this net's
	 * own and not the length net's.
	 *
	 * <ul>
	 * <li><strong>Drug names</strong>, the 7452 the real {@code DdiDrugReferenceSource.parse} publishes
	 * from the shipped 19 MB KB: a version including the pronoun {@code i} refused <strong>14</strong>,
	 * every one a radioisotope form where {@code I} is iodine rather than a pronoun ({@code Iodide
	 * I-131}, {@code Iobenguane (I-123)}, {@code Iodine,I-125} …).</li>
	 * <li><strong>Condition, diagnosis and allergen names</strong>, the 1194 distinct forms behind the
	 * 704 conditions, 704 diagnoses and 23 allergies on the 3.7.1 demo database: a version including
	 * {@code patient} refused <strong>2</strong> — {@code Patient died} and {@code Smear positive, new
	 * tuberculosis patient}. It bought no safety in exchange: the clause it was added for ("the patient
	 * has diabetes") is caught by {@code has}, and both cycle-1 regression tests still fail closed
	 * without it.</li>
	 * </ul>
	 *
	 * <p><strong>Family and relative terms were measured and REJECTED — do not re-propose them.</strong>
	 * They look obviously right, because the family-history flip is the canonical case Tier-2 exists for
	 * and a verbless clause like "mother with asthma [1] and diabetes [2]" really does slip through this
	 * net, costing item 2 the qualifier. Adding {@code mother|father|sibling|child|family|maternal…}
	 * refused <strong>13</strong> real names across the two corpora: 6 on {@code child} alone
	 * ({@code Child Aspirin}, {@code Aspirin Child Chewable}, {@code Well child visit, newborn},
	 * {@code pfizer-biontech covid-19 vaccine (child)} …), and the rest on names such as
	 * {@code Family history of hypertension}, {@code Sibling rivalry disorder} and {@code Malaria in
	 * mother complicating pregnancy}. That is not merely a cost — it is aimed at the wrong position. An
	 * item that CARRIES a family qualifier is safe to split, because its own claim keeps it; the danger
	 * is a LATER item that lacks one. So the terms refuse exactly the lists they were meant to protect
	 * and leave the case they were meant to catch, whose item-1 text they cannot be keyed on without
	 * knowing which position it occupies. The verbless-clause residual is therefore accepted and stated
	 * rather than papered over.
	 *
	 * <p>With {@code i} and {@code patient} dropped, <strong>0</strong> of either corpus matches (93 and
	 * 24 refusals respectively, all by length). The earlier form of this comment — asserting that no
	 * drug, condition or allergen name carries a member as a whole token — was an over-claim twice
	 * over: it covered three name kinds while only drugs had been swept, and it was false for the kind
	 * that had been. Re-run BOTH sweeps before adding a member; short words are exactly what chemistry
	 * and clinical phrasing reuse. Residual errors are refusals ({@code IT band syndrome} matches
	 * {@code it}), which cost a mis-scoped citation rather than a wrong verdict.
	 */
	private static final Pattern CLAUSE_MARKER = Pattern.compile(
			"\\b(?:we|you|he|she|they|it|his|her|their"
					+ "|has|have|had|is|are|was|were|shows|showed|reports|reported"
					+ "|denies|denied|takes|took|receives|received|presents|remains)\\b",
			Pattern.CASE_INSENSITIVE);

	/**
	 * Leading separator of an enumerated item — the punctuation and coordinating conjunction that
	 * join it to its siblings ({@code ", "}, {@code ", and "}, {@code " or "}). Stripped so a
	 * claim reads as its own statement rather than a dangling continuation.
	 *
	 * <p>The {@code \b} after {@code and|or} is load-bearing: without it a first item named
	 * {@code Orphenadrine} loses its {@code Or} and the claim asks about "phenadrine", a drug that
	 * does not exist. The conjunction is optional and the punctuation classes around it are not, so
	 * {@code ", Ketoconazole"} strips exactly {@code ", "}.
	 */
	private static final Pattern LEADING_ITEM_SEPARATOR =
			Pattern.compile("^[\\s,;]*(?:(?:and|or)\\b[\\s,;]*)?", Pattern.CASE_INSENSITIVE);

	/**
	 * What joins two ITEMS of a list inside a claim — the separators {@link #LEADING_ITEM_SEPARATOR}
	 * strips from the front of one, found anywhere instead. {@link #coCitedClaimNamesSeveralItems} reads
	 * it, and only between two non-empty pieces of text.
	 */
	private static final Pattern LIST_JOIN = Pattern.compile("[,;]|\\b(?:and|or)\\b", Pattern.CASE_INSENSITIVE);

	/**
	 * One word opening a claim and closed by a comma — {@code "Yes,"}, {@code "No,"},
	 * {@code "Additionally,"}. Its comma joins no items, and an answer opens with one more often than
	 * not, so {@link #coCitedClaimNamesSeveralItems} drops it before looking for a list.
	 */
	private static final Pattern INTRODUCTORY_WORD = Pattern.compile("^\\s*\\p{L}+\\s*,");

	/**
	 * Splits a sentence that ENUMERATES its cited records into one claim per record — the shared
	 * preamble plus that record's OWN item — or returns {@code null} when the sentence is not an
	 * enumeration and must be left to the caller's normal scoping.
	 *
	 * <p><strong>Why this exists.</strong> Both scoping modes ask the wrong-sized question of an
	 * enumeration (issue #278). Sentence-scope hands every citation the whole sentence, so each
	 * allergy record is asked to entail a conjunction naming the OTHER allergens too; clause-scope
	 * hands citation <em>k</em> the cumulative prefix, which still names items 1..<em>k</em>−1. Only
	 * the first citation is ever asked about its own claim, and a correct judge answers "no" to
	 * every other one — measured live as {@code grounded=false} on all three citations of a correct,
	 * fully-cited allergy list, which a client renders as <em>Unsupported</em>.
	 *
	 * <p><strong>Why it is keyed on a colon.</strong> The claim for one item is "preamble + that
	 * item", and the preamble is the text the items hang off — so the split needs the boundary
	 * between the preamble and the FIRST item. That boundary is not recoverable in general: in
	 * "Has diabetes [1] and hypertension [2]" the preamble could be "Has" or "Has diabetes", and
	 * guessing it short strips the subject, which is the one thing the cumulative prefix exists to
	 * retain (a subject-stripped fragment cannot catch the family-history / negation flips Tier-2 is
	 * for). A list-introducing colon is the sentence declaring that boundary itself, so it is taken
	 * as the only reliable signal rather than as a convenience. Consequence, stated rather than
	 * hidden: a comma-only enumeration ("The patient has diabetes [1], hypertension [2]") is NOT
	 * split and remains mis-scoped. Narrow and correct beats broad and
	 * subject-stripping, because this decides whether a TRUE citation is published as unsupported.
	 *
	 * <p><strong>What that consequence costs is no longer a wrong verdict (issue #302).</strong> An
	 * unsplit sentence of this shape is a COMPOUND claim unit, so under entailment its citations
	 * publish no verdict — see {@link Sentence#compoundClaim()} and this class's javadoc. They stay mis-scoped, which is
	 * what the boundary problem above makes unavoidable here, but the module no longer publishes the
	 * conjunction's refusal as each citation's own verdict.
	 *
	 * <p>Returns {@code null} — meaning "not an enumeration" — for a single-citation sentence, for a
	 * sentence with no colon before its first marker, for one whose FIRST marker contributes no text of
	 * its OWN, for one naming fewer than two items, and for one where any item is longer than
	 * {@link #MAX_ENUMERATION_ITEM_WORDS} words or matches {@link #CLAUSE_MARKER} (either means the
	 * item is a clause, so the colon is a lead-in rather than a list header and the preamble is not the
	 * subject — see those two constants, which are independent nets over size and grammar). That last guard is why it tests the MARKER-STRIPPED item: the
	 * substring always ends in {@code [N]}, whose characters {@link #LEADING_ITEM_SEPARATOR} cannot
	 * consume, so an emptiness check on the raw item is unreachable. A colon followed immediately by
	 * a citation ("allergies: [1], Ketoconazole [2]") is not a list of NAMED items, so reading it as
	 * one is a misread — falling back beats handing that citation a preamble-only claim that asserts
	 * nothing. A LATER marker with no text of its own is different: it follows a named item, so it is
	 * CO-CITATION of that item ("shellfish [1] [2]") and gets that item's claim with its own marker.
	 * Refusing the split for it made the whole list one {@link Sentence#compoundClaim()}, so a single
	 * co-cited item cost every citation in the list its verdict, the wrong co-citation included. With
	 * only one named item there is nothing to separate, and the unsplit sentence is graded as
	 * co-citation. It returns {@code null} for one reason that is not about the sentence's SHAPE at all:
	 * the answer's split allowance cannot pay for the items ({@link #MAX_SPLIT_FRAGMENT_CHARS}), the
	 * same fallback reached for a different question.
	 * Each returned item is flagged {@link Sentence#isolate}: the items share a preamble, so
	 * co-batching them would let the not-per-pair-independent LLM couple their verdicts.
	 *
	 * <p><strong>That isolation has a measured cost, and it is paid deliberately.</strong> N items
	 * become N single-pair Tier-2 calls where the whole sentence was one batched call. Measured
	 * 2026-08-18 on the streaming endpoint of a local 3.7.1 standalone (gemma-4-E4B-it-Q4_K_M, same
	 * patient and session, from the {@code [timing] searchStreaming groundMs} field): a three-item
	 * enumeration grounded in 2387 ms against 1335 ms for a one-pair batched answer, so roughly half a
	 * second per additional citation. The existing
	 * {@link ChartSearchAiConstants#GROUNDING_ENTAILMENT_MAX_CHECKS} cap bounds the worst case. Do not
	 * "optimise" this back into the shared batch: coupled verdicts flip a correct citation to
	 * not-grounded SILENTLY, which is the failure class this method exists to remove, and a slower
	 * honest verdict beats a fast wrong one. Note what is NOT claimed — no before/after of the same
	 * question was measured, because the comparison above is between two shapes within one build.
	 */
	private static List<Sentence> splitEnumeration(Sentence sentence, FragmentBudget budget) {
		if (sentence.citedIndexes.size() <= 1) {
			return null;
		}
		Matcher marker = ChartSearchAiUtils.INLINE_CITATION.matcher(sentence.text);
		if (!marker.find()) {
			return null;
		}
		// lastIndexOf, not indexOf: with several colons before the items the one nearest the first
		// item is the one introducing the list ("Findings: allergies: X [1], Y [2]").
		int colon = sentence.text.lastIndexOf(':', marker.start());
		if (colon < 0) {
			return null;
		}
		String preamble = sentence.text.substring(0, colon + 1);

		List<Sentence> items = new ArrayList<Sentence>();
		int itemStart = colon + 1;
		// The bare text of the last item that named something, and how many did. A marker naming
		// nothing of its own AFTER a named item is CO-CITATION of that item ("shellfish [1] [2]"), so
		// it is asked about that item; only one with no item before it ("allergies: [1], ...") makes
		// the colon a lead-in rather than a list header.
		String lastNamed = null;
		int namedItems = 0;
		marker.reset();
		while (marker.find()) {
			// `item` keeps its marker because the fragment's text is built from it below; `named` is
			// the same slice with the marker gone. Both come from itemSlice, so the guard below, the
			// fragment handed to the judge, and claimTextSeparatesCitations cannot disagree about
			// where this item starts.
			String item = itemSlice(sentence.text, itemStart, marker.end());
			String named = stripCitationMarkers(item);
			String fragment;
			String listItem;
			if (named.isEmpty()) {
				if (lastNamed == null) {
					return null;
				}
				fragment = lastNamed + " " + marker.group();
				listItem = lastNamed;
			} else if (named.split("\\s+").length > MAX_ENUMERATION_ITEM_WORDS
					|| CLAUSE_MARKER.matcher(named).find()) {
				return null;
			} else {
				fragment = item;
				listItem = named;
				lastNamed = named;
				namedItems++;
			}
			Sentence built = newFragment(budget, preamble + " " + fragment,
					Collections.singleton(Integer.valueOf(marker.group(1))),
					sentence.sourceCitedIndexes, preamble, listItem);
			if (built == null) {
				budget.refused(sentence);
				return null;
			}
			items.add(built);
			itemStart = marker.end();
		}
		// One named item is already one claim, co-cited or not: there is nothing to separate, and the
		// unsplit sentence is graded as co-citation.
		return namedItems > 1 ? items : null;
	}

	/**
	 * One enumerated item, from {@code fromIndex} to the end of the marker that closes it, with the
	 * leading separator that joins it to its siblings stripped ({@link #LEADING_ITEM_SEPARATOR}) —
	 * where one item ends and the next begins, defined once.
	 *
	 * <p>Three things read this boundary and all three must agree: the FRAGMENT TEXT
	 * {@link #splitEnumeration} publishes as the claim Tier-2 is asked about, that method's guard on
	 * whether the item names anything of its own, and {@link #claimTextSeparatesCitations}. The first
	 * two are the pair worth naming — a separator rule that moved for the guard but not for the
	 * fragment would let an item pass as "names something" while the statement handed to the judge
	 * still carried the joining words, silently, in the method that decides whether a TRUE citation is
	 * published as unsupported.
	 *
	 * <p>The slice keeps its citation marker, because {@link #splitEnumeration} builds the published
	 * fragment text from it; both readers that want the item's BARE text put
	 * {@link #stripCitationMarkers} over the result, and an empty answer there means the item names
	 * nothing beyond its marker.
	 */
	private static String itemSlice(String text, int fromIndex, int toIndex) {
		return LEADING_ITEM_SEPARATOR.matcher(text.substring(fromIndex, toIndex)).replaceFirst("").trim();
	}

	/**
	 * True when some pair of consecutive {@code [N]} markers in {@code text} has claim text between
	 * them — anything left once {@link #itemSlice} has taken the punctuation and coordinating
	 * conjunction that merely join a list.
	 *
	 * <p>Reads the TEXT deliberately, and only ever as a question about shape — never to re-derive
	 * which citations a claim unit is attributed to, which {@link Sentence} warns against because a
	 * clause-scoped fragment's text carries markers it is not attributed to. {@link
	 * Sentence#compoundClaim()} is the only caller and it guards this with the attributed count for
	 * exactly that reason.
	 */
	private static boolean claimTextSeparatesCitations(String text) {
		Matcher marker = ChartSearchAiUtils.INLINE_CITATION.matcher(text);
		if (!marker.find()) {
			return false;
		}
		int previousEnd = marker.end();
		while (marker.find()) {
			if (!stripCitationMarkers(itemSlice(text, previousEnd, marker.end())).isEmpty()) {
				return true;
			}
			previousEnd = marker.end();
		}
		return false;
	}

	/**
	 * True when the claim a run of co-cited markers closes NAMES SEVERAL ITEMS — a list join
	 * ({@link #LIST_JOIN}) between two non-empty pieces of the claim text before the first marker,
	 * read after the last colon there (what a colon introduces is the list; what precedes it is its
	 * header) and after an {@link #INTRODUCTORY_WORD}.
	 *
	 * <p>Why that makes the unit compound (ADR Decision 201): {@code "Advil 400mg, Celebrex 200mg, and
	 * Diclofenac Co 50mg are all NSAIDs [10], [11], [13]"} gathers its markers at the end, so
	 * {@link #claimTextSeparatesCitations} reads co-citation — but each record is the ORDER for one of the
	 * three drugs, so each is asked to entail a list naming the other two and a correct judge refuses all
	 * three, whether the citations are right or wrong. Measured live on that answer: all eight citations
	 * of a correct two-sentence answer published {@code grounded=false}. From the text alone the module
	 * cannot tell "each record supports the whole list" from "the records support its items in turn",
	 * and only the second is the shape the answers produce, so the question is malformed and the verdict
	 * is withheld, as #302 withholds it.
	 *
	 * <p>What it gives up, stated so it is not mistaken for nothing: a list that every co-cited record
	 * DOES support whole is no longer graded either — a withheld verdict rather than a wrong one, the
	 * direction #302 is safe in. A comma that joins no items still reads as a join ({@code "The patient,
	 * aged 64, has hypertension [1], [2]"}); only the single introductory word is exempt, because only it
	 * is common enough to cost the co-citation shape its grading wholesale.
	 */
	private static boolean coCitedClaimNamesSeveralItems(String text) {
		Matcher marker = ChartSearchAiUtils.INLINE_CITATION.matcher(text);
		if (!marker.find()) {
			return false;
		}
		String claim = text.substring(0, marker.start());
		claim = claim.substring(claim.lastIndexOf(':') + 1);
		claim = INTRODUCTORY_WORD.matcher(claim).replaceFirst("");
		Matcher join = LIST_JOIN.matcher(claim);
		while (join.find()) {
			if (!claim.substring(0, join.start()).trim().isEmpty() && !claim.substring(join.end()).trim().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Clause-scoped variant of {@link #splitIntoCitedSentences}: a sentence citing MORE than one
	 * record is split so each citation is checked against the answer text up to and including its
	 * own {@code [N]} marker, not the whole compound sentence. An ENUMERATING sentence never reaches
	 * this rule — {@link #splitIntoCitedSentences} has already split it per item, in either mode, so
	 * every fragment arriving here cites exactly one record and passes through unchanged (#278). The
	 * one exception is an enumeration whose split the answer's allowance refused
	 * ({@link #MAX_SPLIT_FRAGMENT_CHARS}): it arrives whole, cites more than one record, and is
	 * offered to the cumulative prefix like any other compound sentence. The cumulative prefix below
	 * governs every compound sentence that reaches it — the ones that are not enumerations, and the
	 * enumerations whose own split the allowance turned down. This grounds a citation that supports
	 * its own clause but not a later clause cited by a different record — e.g. "Hearing Loss was
	 * noted as a condition [89] and diagnosed as a provisional condition [91]", where [89] (an
	 * active condition) does not support the "provisional diagnosis" clause that [91] backs. The
	 * clause is the cumulative prefix through the marker, so it retains the sentence subject whenever
	 * the subject precedes the first marker (the normal case — answers state the finding before its
	 * citation): a family-history / negation flip in a later clause is then still judged against the
	 * full preceding claim, not a subject-stripped fragment. A leading {@code [N]} with no text
	 * before it yields an empty clause, which grounds conservatively (not-grounded) rather than
	 * spuriously. Single-citation sentences are returned unchanged. Each split clause is flagged for
	 * isolation ({@link Sentence#isolate}) so Tier-2 verifies it in its OWN call rather than
	 * co-batching the sentence's citations, whose overlapping clause statements would otherwise couple
	 * the (not per-pair-independent) batched LLM verdict.
	 */
	static List<Sentence> splitIntoClauseScopedSentences(String answer) {
		FragmentBudget budget = new FragmentBudget();
		List<Sentence> clauses = new ArrayList<Sentence>();
		for (Sentence sentence : splitIntoCitedSentences(answer, budget)) {
			if (sentence.citedIndexes.size() <= 1) {
				clauses.add(sentence);
				continue;
			}
			List<Sentence> split = splitIntoClauses(sentence, budget);
			if (split == null) {
				clauses.add(sentence);
			} else {
				clauses.addAll(split);
			}
		}
		budget.report();
		return clauses;
	}

	/**
	 * One cumulative-prefix clause per marker, or {@code null} when the answer's split allowance
	 * cannot pay for them — see {@link #MAX_SPLIT_FRAGMENT_CHARS} for why one exists.
	 *
	 * <p><strong>All-or-nothing.</strong> A half-split sentence would attribute some of its markers
	 * and silently drop the rest, so a refusal discards the clauses already built and the caller
	 * grades the sentence whole. That is the sentence-scoped unit, and it is a real loss whose shape
	 * depends on the sentence. Where claim text separates two of its markers the whole sentence is a
	 * {@link Sentence#compoundClaim()}, so under entailment every citation of it publishes NO
	 * verdict (#302) — a larger loss than the co-batching, and the ordinary prose case. Where only
	 * separators stand between the markers it is a co-citation, still graded, and what it loses is
	 * {@code isolate}: its citations are co-batched for Tier-2 again, the coupling
	 * {@link Sentence#isolate} exists to prevent. What either buys is that the alternative is not a
	 * better verdict but heap exhaustion for every user of the OpenMRS instance.
	 */
	private static List<Sentence> splitIntoClauses(Sentence sentence, FragmentBudget budget) {
		List<Sentence> clauses = new ArrayList<Sentence>();
		Matcher marker = ChartSearchAiUtils.INLINE_CITATION.matcher(sentence.text);
		while (marker.find()) {
			Integer idx = Integer.valueOf(marker.group(1));
			Sentence clause = newFragment(budget, sentence.text.substring(0, marker.end()),
					Collections.singleton(idx), sentence.sourceCitedIndexes);
			if (clause == null) {
				budget.refused(sentence);
				return null;
			}
			clauses.add(clause);
		}
		return clauses;
	}

	/**
	 * The ONE place a per-citation FRAGMENT is built, so the allowance issue #448 added cannot be
	 * forgotten at one splitter and charged at the other — and so a third splitter cannot reopen the
	 * defect by constructing one directly. Answers {@code null} when the answer's allowance is
	 * spent; the caller then keeps its sentence whole.
	 *
	 * <p>{@code sourceCitedIndexes} is the PARENT's set, passed through and shared rather than
	 * copied: it holds one entry per distinct marker in that sentence, so copying it per fragment
	 * would cost the marker count SQUARED in set entries — quadratic again, and invisible to an
	 * allowance counted in characters.
	 */
	private static Sentence newFragment(FragmentBudget budget, String text,
			Set<Integer> citedIndexes, Set<Integer> sourceCitedIndexes) {
		return newFragment(budget, text, citedIndexes, sourceCitedIndexes, null, null);
	}

	/** The fragment factory, carrying an enumeration item's header and item where it is one (ADR Decision 187). */
	private static Sentence newFragment(FragmentBudget budget, String text, Set<Integer> citedIndexes,
			Set<Integer> sourceCitedIndexes, String listHeader, String listItem) {
		if (!budget.charge(text.length())) {
			return null;
		}
		return new Sentence(text, citedIndexes, true, sourceCitedIndexes, listHeader, listItem);
	}

	/**
	 * The one place a WHOLE sentence unit is built, beside {@link #newFragment} and deliberately
	 * apart from the splitter that calls it: the two constructions are not interchangeable, and
	 * keeping each in a factory of its own is what lets
	 * {@code ArchitectureGuardTest.aClaimFragmentIsBuiltOnlyThroughTheBudgetChargedFactory} name the
	 * CONSTRUCTION rather than the method it sits in. A per-marker split written inside
	 * {@link #splitIntoCitedSentences(String, FragmentBudget)} — the natural home for a third one,
	 * since it already holds the budget — constructs a {@code Sentence} outside both factories, so
	 * that rule reports it rather than admitting it for its neighbourhood (issue #448, round two of
	 * its review).
	 *
	 * <p><b>What that rule cannot see is a per-marker split that CALLS this factory</b>, once per
	 * marker, instead of constructing one: the construction is then this factory's own and
	 * legitimate, and only the number of call sites tells the two uses apart. That is a second
	 * rule, {@code ArchitectureGuardTest.theWholeSentenceFactoryHasOneCallSiteAndItIsTheSentenceSplitter},
	 * and it is why this method has exactly one caller (issue #448, round three).
	 *
	 * <p>It spends no allowance, and that is the difference from {@link #newFragment}: this copies
	 * text the answer already holds, once per SENTENCE, so the characters it materialises are the
	 * answer's own length. A fragment is one per MARKER and is the copy that multiplies.
	 *
	 * <p>The unit is its own source, so its {@code sourceCitedIndexes} is its own
	 * {@code citedIndexes} — unmodifiable here, because {@link Sentence} stores both sets rather
	 * than copying them.
	 */
	private static Sentence newSentence(String text) {
		return new Sentence(text,
				Collections.unmodifiableSet(ChartSearchAiUtils.citedIndexes(text)), false);
	}

	/**
	 * An answer sentence, or a per-citation fragment of one — a clause under clause-scoped grounding,
	 * or one item of an enumerating sentence in either mode — and the citation indices it is scored
	 * against. For a whole sentence {@link #citedIndexes} is exactly the {@code [N]} markers in
	 * {@link #text}; for a clause-scoped fragment the text may contain EARLIER markers while
	 * {@code citedIndexes} holds only the one citation it is attributed to. So do NOT re-derive
	 * citedIndexes by re-parsing the text — that an enumeration item happens to carry exactly its own
	 * marker does not make re-parsing safe, because the clause-scoped fragment beside it does not.
	 */
	static class Sentence {

		final String text;

		final java.util.Set<Integer> citedIndexes;

		/**
		 * Every citation of the SENTENCE this unit was split from — identical to
		 * {@link #citedIndexes} for a whole sentence, and the full set for a fragment, whose own
		 * {@code citedIndexes} is the single citation it is attributed to. It answers "what else does
		 * the statement this citation is graded against rest on?", which a fragment cannot answer
		 * about itself: an enumeration item's set is a singleton by construction, so the co-citation
		 * that makes its claim composite is invisible from the item alone (issue #284).
		 *
		 * <p>Carried from the parent, never re-derived by re-parsing the text — same reason as
		 * {@code citedIndexes}, and sharper here, because a clause-scoped fragment's text contains
		 * EARLIER markers and an enumeration item's contains only its own, so re-parsing would give
		 * two different wrong answers.
		 */
		final java.util.Set<Integer> sourceCitedIndexes;

		/**
		 * True when this is a per-citation FRAGMENT of a multi-citation sentence, so its citation must
		 * be Tier-2 verified ALONE — not co-batched with the sentence's other citations, whose
		 * statements overlap (they share text) and would otherwise couple the (not
		 * per-pair-independent) batched LLM verdict. Two splitters produce such fragments: clause
		 * scope, whose cumulative prefixes overlap by length, and enumeration splitting, whose items
		 * share a preamble — the latter in EITHER mode, so this is not a clause-scope-only flag.
		 * False for a whole sentence, which is what both modes keep for a single-citation sentence,
		 * what sentence-scope keeps for a non-enumerating compound, and what EITHER mode keeps for a
		 * compound whose split the answer's allowance refused
		 * ({@link CitationGroundingVerifier#MAX_SPLIT_FRAGMENT_CHARS}). What that last one costs
		 * depends on the sentence, and {@link CitationGroundingVerifier#splitIntoClauses} says how.
		 */
		final boolean isolate;

		/**
		 * For one item of a colon-introduced list, the header up to that colon and the item's own text without its
		 * marker; {@code null} for every other unit. Tier-2 asks the judge about the item UNDER the header
		 * ({@code LlmProvider.entailsListItem}), not about {@link #text}, which glues the two and so makes one item's
		 * record answer for whatever the header says of the whole list (ADR Decision 187).
		 */
		final String listHeader;

		final String listItem;

		/** Whole-sentence constructor: the unit is its own source, so {@link #sourceCitedIndexes}
		 *  is the same instance as {@code citedIndexes}, which the caller has made unmodifiable. A
		 *  whole sentence reaches it through {@link CitationGroundingVerifier#newSentence}, as a
		 *  fragment reaches the constructor below through
		 *  {@link CitationGroundingVerifier#newFragment}. */
		Sentence(String text, java.util.Set<Integer> citedIndexes, boolean isolate) {
			this(text, citedIndexes, isolate, citedIndexes);
		}

		/**
		 * Fragment constructor: text, an explicit cited-index set, whether the fragment must be
		 * Tier-2 verified in isolation, and the citations of the sentence it was split from. Every
		 * FRAGMENT reaches it through {@link CitationGroundingVerifier#newFragment}, which serves
		 * both splitters — clause-scoped splitting, whose text may contain earlier markers while
		 * being attributed to one citation only, and enumeration splitting, whose text is a preamble
		 * plus one item. The whole-sentence constructor above delegates here too, which is why the
		 * immutability requirement below is stated of both callers and not of fragments alone.
		 *
		 * <p><strong>Both sets are STORED, not copied, so both must already be immutable.</strong>
		 * Every fragment of one sentence therefore shares that sentence's
		 * {@code sourceCitedIndexes} instance. That is not a micro-optimisation: the set holds one
		 * entry per distinct marker in the parent, so a copy per fragment is quadratic in the marker
		 * count, which is the shape issue #448 is about. Nothing mutates either set after
		 * construction, and both callers hand over something unmodifiable.
		 */
		Sentence(String text, java.util.Set<Integer> citedIndexes, boolean isolate,
				java.util.Set<Integer> sourceCitedIndexes) {
			this(text, citedIndexes, isolate, sourceCitedIndexes, null, null);
		}

		/** An enumeration item: a fragment that also carries its list's header and its own item text. */
		Sentence(String text, java.util.Set<Integer> citedIndexes, boolean isolate,
				java.util.Set<Integer> sourceCitedIndexes, String listHeader, String listItem) {
			this.text = text;
			this.citedIndexes = citedIndexes;
			this.isolate = isolate;
			this.sourceCitedIndexes = sourceCitedIndexes;
			this.listHeader = listHeader;
			this.listItem = listItem;
		}

		boolean cites(int index) {
			return citedIndexes.contains(Integer.valueOf(index));
		}

		/**
		 * True when this claim unit attaches its citations to DIFFERENT pieces of its own text: it is
		 * attributed to more than one citation AND claim text stands between two of its {@code [N]}
		 * markers. Its statement is then a conjunction, and no one cited record answers for all of it
		 * — so an entailment "no" is the expected reply whether the citation is right or wrong, and
		 * publishing that as the citation's verdict marks a correct list unsupported (issue #302).
		 *
		 * <p><strong>Both halves are load-bearing.</strong> The citation count alone would catch
		 * CO-CITATION, where nothing but a list separator stands between the markers
		 * ({@code "Infections [5], [12], [15]"}) — several records cited for ONE claim, which is a
		 * shape this module manufactures: {@code LlmAnswerExtractor.normalizeSlashCitations} rewrites
		 * a corroborated {@code [5/12/15]} group into exactly that. There the statement IS each
		 * citation's own claim, the judge's question is well-formed, and both directions of its answer
		 * are worth publishing. The text test alone would catch a clause-scoped fragment, whose text
		 * carries EARLIER markers while it is attributed to one citation; that is a real residual of
		 * the cumulative prefix and it is deliberately not closed here — clause scope is off by
		 * default, and {@link #splitIntoClauseScopedSentences} owns that trade.
		 *
		 * <p>One more residual, measured by a pathological-input sweep: {@link #LEADING_ITEM_SEPARATOR}
		 * consumes {@code \s}, so a co-citation joined by an INVISIBLE non-{@code \s} character — a
		 * comma and a no-break space, or a zero-width space — reads as claim text, and the pair is
		 * classified compound. Under entailment it then publishes {@code null} where the same shape
		 * with a plain space publishes {@code true}. That is a verdict withheld rather than a wrong
		 * one, the direction this rule is deliberately safe in, so it is recorded rather than closed:
		 * widening the separator to every Unicode space would move the boundary {@link #itemSlice}
		 * shares with {@link #splitEnumeration}, and that needs its own evidence.
		 *
		 * <p><strong>Co-citation of a LIST is not co-citation</strong> (ADR Decision 201). The markers of
		 * {@code "Advil, Celebrex and Diclofenac are all NSAIDs [1], [2], [3]"} have nothing but separators
		 * between them, yet the claim names three items and each record answers for one: the conjunction
		 * above with its markers gathered at the end. {@link #coCitedClaimNamesSeveralItems} says when.
		 */
		boolean compoundClaim() {
			return citedIndexes.size() > 1
					&& (claimTextSeparatesCitations(text) || coCitedClaimNamesSeveralItems(text));
		}
	}
}
