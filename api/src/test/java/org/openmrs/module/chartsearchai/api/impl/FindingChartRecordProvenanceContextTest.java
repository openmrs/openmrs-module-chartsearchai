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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergy;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Concept;
import org.openmrs.ConceptName;
import org.openmrs.Condition;
import org.openmrs.ConditionClinicalStatus;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.reference.DrugReferenceTestSupport;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContext;
import org.openmrs.module.chartsearchai.reference.PatientClinicalContextBuilder;
import org.openmrs.module.chartsearchai.reference.SafetyWarning;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.PatientChart;
import org.openmrs.module.chartsearchai.serializer.PatientChartSerializer.RecordMapping;
import org.openmrs.test.jupiter.BaseModuleContextSensitiveTest;

/**
 * Issue #305: an injected {@code safety_finding} names the chart record it fired on, so the
 * clinician can reach the source record whether or not the model cited it.
 *
 * <p><b>The defect.</b> An answer can assert a fact about the patient's chart — "the patient's
 * allergy to Acetylsalicylic acid" — and cite no chart record for it, leaving only the module's own
 * {@code safety_finding} cited. Measured on the 3.7.1 standalone over two wordings of one question
 * a single character apart, agreeing on everything upstream of the model and disagreeing on whether
 * the allergy record was cited at all — so the click-through to the source record was decided by the
 * wording of the question. ADR Decision 80 carries the run counts and the arrangement; they are not
 * repeated here, because a measurement with three homes is a correction that reaches one of them.
 *
 * <p><b>Why it was unfixable downstream.</b> The provenance was discarded at read time:
 * {@link PatientClinicalContextBuilder} read the patient's allergies and conditions into flat token
 * SETS, dropping each record's uuid, so {@link SafetyWarning} had no record to name and the injected
 * finding carried no link to the chart record behind it.
 *
 * <p><b>Context-sensitive and driven through the real builder</b>, because the defect is in what the
 * builder puts into the context: a hand-built {@link PatientClinicalContext} would bypass the whole
 * change. A real {@link Allergy} is saved through {@code PatientService} and a real {@link Condition}
 * through {@code ConditionService}, and the chart carries the querystore record shape for each — the
 * resource uuid being the {@code Allergy}/{@code Condition} uuid, which is
 * {@code DrugReferenceChartTestSupport.allergyRecord}'s measured contract.
 *
 * <p>Patient 7 is the arrangement, and its single active drug order (order 111, concept 88 "ASPIRIN")
 * is left in place rather than voided: it raises an INTERACTION finding beside the contraindication
 * under test, through the curated NSAID cross-reactivity group, and that second finding is what
 * {@link #anInteractionFindingNamesNoContraindicationRecord} asserts about. So every case here selects the
 * finding it is about rather than asserting over a set.
 */
public class FindingChartRecordProvenanceContextTest extends BaseModuleContextSensitiveTest {

	/** Concept 88 (ASPIRIN) — nominated as the {@code allergy.concept.otherNonCoded} placeholder so a
	 *  free-text allergen can be saved, which is what {@code AllergyValidator} requires. */
	private static final int OTHER_NON_CODED_CONCEPT = 88;

	private static final String QUESTION = "Can I give ibuprofen?";

	private Patient patient;

	@BeforeEach
	public void setUp() {
		Context.getAdministrationService()
				.setGlobalProperty(DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED, "true");
		patient = Context.getPatientService().getPatient(7);
	}

	/**
	 * Saves a recorded allergy to {@code allergen}, as free text — the shape a clinician types, and
	 * the one whose token {@code PatientClinicalContextBuilder.addRaw} collects. Through the shared
	 * fixture, which carries why a free-text allergen needs a coded one behind it.
	 *
	 * @return the saved {@code Allergy}'s uuid, which is what a querystore {@code allergy} chart
	 *         record carries as its resource uuid
	 */
	private String recordAllergyTo(String allergen) {
		return DrugReferenceTestSupport.recordFreeTextAllergy(patient, OTHER_NON_CODED_CONCEPT,
				allergen);
	}

	/**
	 * A SECOND recorded allergy, to a CODED allergen of its own — a concept created here and named
	 * {@code conceptName}.
	 *
	 * <p>A distinct concept rather than a second free-text spelling of the placeholder, because
	 * {@code AllergyValidator} rejects that: {@code Allergen.equals} compares the coded allergen when
	 * one is set, so two free-text allergens sharing the {@code otherNonCoded} placeholder are
	 * duplicates to the validator however different the clinician's words are. What the pair stands
	 * for is unchanged and real — two chart rows spelling one allergy, which is what
	 * {@code RecordedAllergen.alsoNames} exists to merge.
	 *
	 * @return the saved {@code Allergy}'s uuid
	 */
	private String recordCodedAllergyTo(String conceptName) {
		Concept allergen = new Concept();
		allergen.addName(new ConceptName(conceptName, Locale.ENGLISH));
		allergen.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		allergen.setConceptClass(Context.getConceptService().getConceptClassByName("Drug"));
		Context.getConceptService().saveConcept(allergen);
		Allergy allergy = new Allergy(patient,
				new Allergen(AllergenType.DRUG, allergen, null), null, null, null);
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		Context.clearSession();
		return allergy.getUuid();
	}

	/**
	 * Saves an active condition recorded as a CODED concept — the fourth of the builder's four
	 * attribution legs, and the one no other case here reaches.
	 *
	 * <p>Its own case rather than a variant of the free-text one because the legs are siblings that
	 * fail independently: {@code addConceptName} and {@code addRaw} are separate collectors, asked of
	 * separate columns, once per list. Three of the four were covered and this was the fourth, so a
	 * coded condition's provenance could have been dropped with the suite green.
	 *
	 * @return the saved {@code Condition}'s uuid
	 */
	private String recordCodedConditionOf(String conceptName) {
		Concept coded = new Concept();
		coded.addName(new ConceptName(conceptName, Locale.ENGLISH));
		coded.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		coded.setConceptClass(Context.getConceptService().getConceptClassByName("Diagnosis"));
		Context.getConceptService().saveConcept(coded);
		Condition c = new Condition();
		c.setPatient(patient);
		c.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
		CodedOrFreeText value = new CodedOrFreeText();
		value.setCoded(coded);
		c.setCondition(value);
		Context.getConditionService().saveCondition(c);
		Context.flushSession();
		Context.clearSession();
		return c.getUuid();
	}

	/** Saves an active condition recorded as free text, through the shared fixture — which carries
	 *  why the ACTIVE status and the flush/clear pair are both required. */
	private String recordConditionOf(String condition) {
		return DrugReferenceTestSupport.recordFreeTextCondition(patient, condition);
	}

	/**
	 * The findings this arrangement raised, split by whether their sentence states an INTERACTION.
	 * Selected on the rendered claim rather than counted, because the active order raises a second
	 * finding of its own — see the class javadoc.
	 */
	private static List<RecordMapping> findings(PatientChart chart, boolean interaction) {
		List<RecordMapping> out = new ArrayList<RecordMapping>();
		for (RecordMapping finding : DrugReferenceChartTestSupport.injectedFindings(chart)) {
			if (finding.getText().contains("interacts with") == interaction) {
				out.add(finding);
			}
		}
		return out;
	}

	/** The one contraindication finding the arrangement raised. */
	private static RecordMapping contraindicationFinding(PatientChart chart) {
		List<RecordMapping> found = findings(chart, false);
		assertEquals(1, found.size(), "exactly one contraindication finding was expected, of the "
				+ DrugReferenceChartTestSupport.injectedFindings(chart).size() + " raised: "
				+ DrugReferenceChartTestSupport.injectedFindings(chart));
		return found.get(0);
	}

	private PatientChart inject(PatientChart chart) {
		return inject(chart, QUESTION);
	}

	private PatientChart inject(PatientChart chart, String question) {
		return DrugReferenceChartTestSupport.injectorWithSafety(DrugReferenceTestSupport.curatedService())
				.injectRecords(chart, PatientClinicalContextBuilder.build(patient), question);
	}

	/**
	 * THE case. The finding fired on the patient's recorded allergy, so it names the number of the
	 * chart record that allergy IS — the record the answer in issue #305's second form asserted and
	 * cited nothing for.
	 */
	@Test
	public void aFindingRaisedByARecordedAllergyNamesTheChartRecordThatAllergyIs() {
		String allergyUuid = recordAllergyTo("Ibuprofen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80"),
				DrugReferenceChartTestSupport.allergyRecord(2, allergyUuid, "Allergy: Ibuprofen (drug)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertEquals(Collections.singletonList(Integer.valueOf(2)), finding.getDerivedFrom(),
				"the finding fired on the recorded allergy, and record [2] IS that allergy — so the "
						+ "module must say so rather than leaving the clinician's click-through to "
						+ "whether the model happened to cite it (issue #305). Finding was: "
						+ finding.getText());
	}

	/**
	 * The condition leg, through the curated-rule arm. The shipped DDInter source publishes no
	 * contraindication rules at all, so this arm is reachable only over a curated file — which is why
	 * this case uses the curated seed's {@code peptic ulcer} rule on its Ibuprofen entry rather than
	 * the default dataset.
	 */
	@Test
	public void aFindingRaisedByARecordedConditionNamesTheChartRecordThatConditionIs() {
		String conditionUuid = recordConditionOf("Peptic ulcer disease");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80"),
				DrugReferenceChartTestSupport.conditionRecord(2, conditionUuid,
						"Condition: Peptic ulcer disease (active)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertEquals(Collections.singletonList(Integer.valueOf(2)), finding.getDerivedFrom(),
				"a condition rule's finding names the condition record it matched, for the reason the "
						+ "allergy case above gives: both lists are one rule everywhere else in this "
						+ "subsystem (recordedContraindicationKind's two type-exclusive legs). Finding "
						+ "was: " + finding.getText());
	}

	/**
	 * The coded-condition leg, which is the sibling of the coded-allergen one below and the fourth of
	 * the four attribution legs. Same rule, a different collector and a different column.
	 */
	@Test
	public void aCodedConditionsRecordIsNamedToo() {
		String conditionUuid = recordCodedConditionOf("Peptic ulcer");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.conditionRecord(1, conditionUuid,
						"Condition: Peptic ulcer (active)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertEquals(Collections.singletonList(Integer.valueOf(1)), finding.getDerivedFrom(),
				"a condition the chart records as a CODED concept names its record exactly as a "
						+ "free-text one does. Finding was: " + finding.getText());
	}

	/**
	 * The two legs are exclusive BY TYPE, not merely both present: an {@code allergy} rule takes its
	 * witnesses from the allergy list alone, so a token that also occurs in a recorded CONDITION
	 * brings back no condition record.
	 *
	 * <p>This is the property {@code recordedContraindicationKind}'s javadoc states of the match and
	 * that {@code matchedContraindicationRecords} has to state of the provenance. Its own text claimed
	 * "mutate either leg here and this class reddens", which is true of each leg's PRESENCE and says
	 * nothing about the exclusivity — replacing both {@code if}s with unconditional blocks, so every
	 * rule reads both lists, left the whole build green until this case. The chart records a condition
	 * whose wording contains the curated {@code ibuprofen} allergy rule's own token, which is what
	 * makes the two answers differ.
	 */
	@Test
	public void anAllergyRulesProvenanceComesFromTheAllergyListAlone() {
		String allergyUuid = recordAllergyTo("Ibuprofen");
		String conditionUuid = recordConditionOf("Ibuprofen-induced gastritis");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, allergyUuid, "Allergy: Ibuprofen (drug)"),
				DrugReferenceChartTestSupport.conditionRecord(2, conditionUuid,
						"Condition: Ibuprofen-induced gastritis (active)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertTrue(finding.getText().contains("contraindicated by an active allergy"),
				"the premise: the ALLERGY rule is the one that won the key. Was: " + finding.getText());
		assertEquals(Collections.singletonList(Integer.valueOf(1)), finding.getDerivedFrom(),
				"an allergy rule's evidence is a recorded ALLERGY, so the condition record whose "
						+ "wording happens to carry the same token is not published. Was: "
						+ finding.getDerivedFrom());
	}

	/**
	 * An INTERACTION finding names no allergy or condition record: its provenance is the patient's
	 * active ORDERS, whose records {@code InteractionFindingOrderProvenanceTest} asserts (ADR Decision
	 * 554) — and this chart carries none. Two findings of one response, and only the one whose evidence
	 * is a chart record of the contraindication family carries a derivation here.
	 */
	@Test
	public void anInteractionFindingNamesNoContraindicationRecord() {
		String allergyUuid = recordAllergyTo("Ibuprofen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, allergyUuid, "Allergy: Ibuprofen (drug)")));

		List<RecordMapping> interactions = findings(injected, true);
		assertEquals(1, interactions.size(), "the active aspirin order must raise one interaction "
				+ "finding through the curated NSAID group, was: " + interactions);
		// The positive control, and it is the whole point of asserting the two in ONE arrangement: a
		// green emptiness below says nothing unless something in the same chart is non-empty. Without
		// this, a change that stopped resolving provenance altogether would leave the case green.
		assertEquals(Collections.singletonList(Integer.valueOf(1)),
				contraindicationFinding(injected).getDerivedFrom(),
				"control: the contraindication finding of this same response names record [1]");
		assertTrue(interactions.get(0).getDerivedFrom().isEmpty(),
				"an interaction finding's evidence is an ORDER, not a contraindication record, so it "
						+ "names no derivation here. Was: " + interactions.get(0).getDerivedFrom());
	}

	/**
	 * One {@code Allergy} contributes up to TWO tokens — {@code addConceptName} on the coded allergen
	 * and {@code addRaw} on the free text — so the token the rule matched need not be the one the
	 * clinician typed. Either way the record behind it is the same one, which is what keying the
	 * provenance on the record's uuid rather than on a name buys.
	 */
	@Test
	public void theRecordIsNamedThroughWhicheverOfItsTwoTokensTheFindingMatched() {
		DrugReferenceTestSupport.nameTheConcept(OTHER_NON_CODED_CONCEPT, "Amoxicillin");
		String allergyUuid = recordAllergyTo("Ibuprofen");
		// A row carries two allergens only where its coded one is a REAL concept: the placeholder a free-text allergen is
		// saved on names no allergen (ADR Decision 227), so the placeholder property is pointed at another concept,
		// leaving "Amoxicillin" coded beside the free text.
		Context.getAdministrationService().setGlobalProperty("allergy.concept.otherNonCoded",
				Context.getConceptService().getConcept(5089).getUuid());

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, allergyUuid, "Allergy: Amoxicillin (drug)")),
				"Can I give amoxicillin?");

		RecordMapping finding = contraindicationFinding(injected);
		assertEquals(Collections.singletonList(Integer.valueOf(1)), finding.getDerivedFrom(),
				"the finding matched the CODED allergen's token while the same record also carries the "
						+ "free text, and the provenance is the record either way. Finding was: "
						+ finding.getText());
	}

	/**
	 * The refusal that keeps this additive: a chart carrying no record for the allergy the finding
	 * fired on names nothing, and renders exactly as it did before issue #305. A query-scoped slice
	 * need not carry the patient's allergies at all, so this is the ordinary case rather than a
	 * corner one.
	 */
	@Test
	public void aFindingWhoseRecordThisChartDoesNotCarryNamesNothing() {
		recordAllergyTo("Ibuprofen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.obsRecord(1, "BP 120/80")));

		RecordMapping finding = contraindicationFinding(injected);
		assertTrue(finding.getDerivedFrom().isEmpty(),
				"this chart carries no allergy record, so there is nothing to name — and emptiness "
						+ "must not be read as 'this claim rests on nothing'. Was: "
						+ finding.getDerivedFrom());
	}

	/**
	 * The second refusal, and the one ADR Decision 77 is the precedent for: citing is an affirmative
	 * claim about WHICH record, so a uuid two records of this chart both carry names neither. The uuid
	 * index the injector reads keeps every record under a uuid, and each reading of it decides what a
	 * second one means: issue #118's substantiation leg answers with them (fail-open — its caller asks
	 * only whether there is one at all), and this one refuses, which is what the assertion below
	 * states. It was a LAST-wins index until issue #379's second round, when the order-record citation
	 * turned out to be reading the fail-open leg for an affirmative claim.
	 */
	@Test
	public void aUuidTwoRecordsOfThisChartBothCarryNamesNeither() {
		String allergyUuid = recordAllergyTo("Ibuprofen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, allergyUuid, "Allergy: Ibuprofen (drug)"),
				DrugReferenceChartTestSupport.allergyRecord(2, allergyUuid, "Allergy: Ibuprofen (drug)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertTrue(finding.getDerivedFrom().isEmpty(),
				"two records carry the allergy's uuid, so the module cannot say which one the finding "
						+ "is evidence of, and must name neither rather than the last one indexed. Was: "
						+ finding.getDerivedFrom());
	}

	/**
	 * Two recorded allergies whose spellings resolve alike are ONE {@code RecordedAllergen} — the
	 * de-duplication {@code DrugSafetyValidator.resolvedAlike} performs, and the merge
	 * {@code RecordedAllergen.alsoNames} carries evidence across. So the one finding they raise names
	 * BOTH records: each is a record of the fact it states, and keeping only the surviving spelling's
	 * would make the click-through depend on the order {@code PatientService} returned them in — the
	 * dependence that merge exists to remove.
	 *
	 * <p><b>The residue, stated rather than implied:</b> nothing here discriminates the ASCENDING
	 * sort {@code chartRecordNumbers} applies. Whether an unsorted implementation would produce
	 * {@code [1, 2]} or {@code [2, 1]} depends on the order {@code getAllergies} returns the two
	 * rows in, which no case controls, so a case built to catch it would pass a wrong implementation
	 * whenever that order went the other way. The sort is defensive determinism, read off the code.
	 *
	 * <p>Paracetamol rather than the Ibuprofen entry the other cases use, and the reason is the fold:
	 * the seed files a self-named {@code ibuprofen} allergy rule, which #146 keys onto the same
	 * SUBSTANCE as the allergen arm's chip and which wins that key — so an ibuprofen arrangement would
	 * assert about the curated-rule arm's sentence rather than the allergen arm's merge. The seed's
	 * {@code paracetamol} rule token reaches neither {@code acetaminophen} nor {@code panadol} by
	 * containment, so here the allergen arm's chip is the one that survives.
	 */
	@Test
	public void oneFindingRaisedByTwoRecordsOfOneAllergyNamesBoth() {
		String first = recordAllergyTo("Acetaminophen");
		String second = recordCodedAllergyTo("Panadol");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, first, "Allergy: Acetaminophen (drug)"),
				DrugReferenceChartTestSupport.allergyRecord(2, second, "Allergy: Panadol (drug)")),
				"Can I give paracetamol?");

		RecordMapping finding = contraindicationFinding(injected);
		assertTrue(finding.getText().contains("recorded allergy to Paracetamol"),
				"the premise: the ALLERGEN arm's sentence is the one that survived the fold, so this "
						+ "case is about its merge and not about the curated-rule arm. Was: "
						+ finding.getText());
		assertEquals(Arrays.asList(Integer.valueOf(1), Integer.valueOf(2)), finding.getDerivedFrom(),
				"both records are records of the allergy this finding states, so both are named. Was: "
						+ finding.getDerivedFrom());
	}

	/**
	 * The provenance is the SURVIVING sentence's own evidence, never a union over the rules a
	 * contraindication key collapsed.
	 *
	 * <p>The arrangement is the merge case's, on the Ibuprofen entry instead of Paracetamol — and the
	 * difference is the fold. The curated seed files a self-named {@code ibuprofen} allergy rule,
	 * which issue #146 keys onto the same SUBSTANCE as the allergen arm's chip, and the rule wins that
	 * key: one finding, stating the rule's sentence. Its witnesses are the allergens the token
	 * {@code ibuprofen} reached, which is the first record and not the second, while the
	 * {@code RecordedAllergen} the losing chip was built from had merged BOTH.
	 *
	 * <p>So the two are distinguishable here, and the published list is the winner's. That is the
	 * decision rather than an accident: a citation is offered as evidence for the sentence the finding
	 * states, and naming a record that supported a sentence the ledger discarded would attach it to a
	 * claim it did not ground. Union the two at the fold and this case reddens; the merge case beside
	 * it, whose rule matches neither spelling, is what keeps the union itself pinned.
	 */
	@Test
	public void aFoldedFindingNamesTheRecordsOfTheSentenceItStatesAndNotOfTheOneItDiscarded() {
		String matchedByTheRule = recordAllergyTo("Ibuprofen");
		String reachedOnlyByTheAllergenArm = recordCodedAllergyTo("Brufen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, matchedByTheRule, "Allergy: Ibuprofen (drug)"),
				DrugReferenceChartTestSupport.allergyRecord(2, reachedOnlyByTheAllergenArm,
						"Allergy: Brufen (drug)")));

		RecordMapping finding = contraindicationFinding(injected);
		assertTrue(finding.getText().contains("contraindicated by an active allergy"),
				"the premise: the curated RULE's sentence is the one that won the key, so this case is "
						+ "about the winner's evidence. Was: " + finding.getText());
		assertEquals(Collections.singletonList(Integer.valueOf(1)), finding.getDerivedFrom(),
				"only record [1] is evidence for the sentence this finding states — record [2] "
						+ "supported the allergen arm's sentence, which the fold discarded. Was: "
						+ finding.getDerivedFrom());
	}

	/** The chart's own records name no provenance: an allergy record IS the allergy, so there is
	 *  nothing behind it, and only the records this module injects can carry a derivation. */
	@Test
	public void aChartRecordNamesNoProvenanceOfItsOwn() {
		String allergyUuid = recordAllergyTo("Ibuprofen");

		PatientChart injected = inject(DrugReferenceChartTestSupport.chartOf(
				DrugReferenceChartTestSupport.allergyRecord(1, allergyUuid, "Allergy: Ibuprofen (drug)")));

		// Control first, for the reason the interaction case gives: this walk asserts emptiness of
		// everything BUT the finding, so it has to be run on a chart where the finding itself is
		// non-empty or it passes on a pipeline that resolved nothing at all.
		assertEquals(Collections.singletonList(Integer.valueOf(1)),
				contraindicationFinding(injected).getDerivedFrom(),
				"control: the finding in this same chart names record [1]");
		for (RecordMapping mapping : injected.getMappings()) {
			assertNotNull(mapping.getDerivedFrom(), mapping.getResourceType()
					+ ": the list is never null, so no reader branches on absence");
			if (!ChartSearchAiConstants.RESOURCE_TYPE_SAFETY_FINDING.equals(mapping.getResourceType())) {
				assertTrue(mapping.getDerivedFrom().isEmpty(), mapping.getResourceType()
						+ " must name no provenance — only an injected finding is derived from a chart "
						+ "record. Was: " + mapping.getDerivedFrom());
			}
		}
	}
}
