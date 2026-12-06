/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai.api.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.openmrs.Patient;
import org.openmrs.module.chartsearchai.ChartSearchAiConstants;
import org.openmrs.module.chartsearchai.api.ChartSearchService;
import org.openmrs.module.chartsearchai.api.ChartTooLargeException;
import org.openmrs.module.chartsearchai.reference.DrugSafetySettings;

/**
 * {@link BundledClinicalAnswerProvider} adapts the bundled ChartSearchAI pipeline (the
 * {@code ChartSearchService} router) onto the provider-neutral {@link ClinicalAnswerProvider}
 * boundary without changing bundled behavior. These tests drive the adapter through the real
 * production boundary — {@code execute} — with a scripted downstream service, and hold every
 * emitted sequence to the canonical lifecycle the conformance fixture pins.
 */
public class BundledClinicalAnswerProviderTest {

	private static final String QUESTION = "What medications is this patient on?";

	private static Patient patient() {
		Patient patient = new Patient();
		patient.setUuid("patient-uuid-1");
		return patient;
	}

	private static TurnRequest request() {
		return new TurnRequest(patient(), QUESTION, "conversation-1", "request-1", null, null, Collections.emptyList(), AccountContext.unavailable());
	}

	/** Collects every event the provider emits, in order. */
	private static class CollectingSink implements TurnEventSink {

		final List<TurnEvent> events = new ArrayList<>();

		@Override
		public void accept(TurnEvent event) {
			events.add(event);
		}

		List<TurnEventType> types() {
			return events.stream().map(TurnEvent::getType).collect(Collectors.toList());
		}

		TurnEvent single(TurnEventType type) {
			List<TurnEvent> matches = events.stream().filter(e -> e.getType() == type)
					.collect(Collectors.toList());
			assertEquals(1, matches.size(), "expected exactly one " + type.getWireName());
			return matches.get(0);
		}
	}

	/**
	 * Scripted stand-in for the bundled router: drives the streaming consumers exactly the way
	 * the production {@code LlmInferenceService} does (reasoning, tokens, ungrounded answer,
	 * then the grounded return), so the adapter is exercised against the real seam contract.
	 */
	private static class ScriptedChartSearchService implements ChartSearchService {

		ChartAnswer ungrounded;

		ChartAnswer groundedResult;

		RuntimeException failure;

		boolean fireUngroundedSeam = true;

		@Override
		public ChartAnswer search(Patient patient, String question) {
			throw new UnsupportedOperationException("adapter must use the streaming path");
		}

		@Override
		public ChartAnswer searchStreaming(Patient patient, String question, Consumer<String> tokenConsumer) {
			throw new UnsupportedOperationException("adapter must use the full streaming overload");
		}

		@Override
		public ChartAnswer searchStreaming(Patient patient, String question, Consumer<String> tokenConsumer,
				Consumer<String> reasoningConsumer, Consumer<List<RecordReference>> citationsConsumer,
				Consumer<ChartAnswer> ungroundedAnswerConsumer) {
			return searchStreaming(patient, question, tokenConsumer, reasoningConsumer, citationsConsumer,
					ungroundedAnswerConsumer, ignored -> {
					});
		}

		@Override
		public ChartAnswer searchStreaming(Patient patient, String question, Consumer<String> tokenConsumer,
				Consumer<String> reasoningConsumer, Consumer<List<RecordReference>> citationsConsumer,
				Consumer<ChartAnswer> ungroundedAnswerConsumer, Consumer<String> preliminaryReasoningConsumer) {
			if (failure != null) {
				throw failure;
			}
			preliminaryReasoningConsumer.accept("preview ");
			reasoningConsumer.accept("thinking ");
			tokenConsumer.accept("Aspirin ");
			tokenConsumer.accept("81mg");
			if (fireUngroundedSeam) {
				citationsConsumer.accept(ungrounded.getReferences());
				ungroundedAnswerConsumer.accept(ungrounded);
			}
			return groundedResult;
		}
	}

	private static ChartSearchService.RecordReference reference(int index, Boolean grounded) {
		return new ChartSearchService.RecordReference(index, "obs", "obs-uuid-" + index, new Date(), grounded);
	}

	private static ChartSearchService.RecordReference referenceWithProvenance(int index, Boolean grounded) {
		return new ChartSearchService.RecordReference(index,
				ChartSearchAiConstants.RESOURCE_TYPE_DRUG_REFERENCE, "drug-uuid-" + index,
				new Date(), grounded, "who-atc", 3);
	}

	private static ChartSearchService.ChartAnswer answer(String text,
			List<ChartSearchService.RecordReference> references) {
		return new ChartSearchService.ChartAnswer(text, references, 100, 20, 5);
	}

	/** The references of the answer an envelope was built from; their wire shape is the REST layer's. */
	private static List<ChartSearchService.RecordReference> references(AnswerEnvelope answer) {
		return answer.getSource().getReferences();
	}

	/** Provider with grounding enabled so the full canonical lifecycle (evidence_updated) runs. */
	private static BundledClinicalAnswerProvider provider(ChartSearchService service) {
		return new BundledClinicalAnswerProvider(service) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_GROUNDING_ENABLED.equals(property)) {
					return "true";
				}
				return defaultValue;
			}
		};
	}

	/** Provider with every optional GP left at its upstream default (grounding and drug safety off). */
	private static BundledClinicalAnswerProvider defaultConfigProvider(ChartSearchService service) {
		return new BundledClinicalAnswerProvider(service) {

			@Override
			protected String gp(String property, String defaultValue) {
				return defaultValue;
			}
		};
	}

	@Test
	public void aLiveStreamedTurnEmitsTheCanonicalLifecycle() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.PRELIMINARY_DELTA,
				TurnEventType.REASONING_DELTA, TurnEventType.ANSWER_DELTA, TurnEventType.ANSWER_DELTA,
				TurnEventType.ANSWER_DONE, TurnEventType.EVIDENCE_UPDATED, TurnEventType.TURN_DONE),
				sink.types());
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty(),
				"emitted events must satisfy the provider's own advertised capabilities");

		assertEquals("Aspirin ", sink.events.get(3).getTextDelta());
		TurnEvent answerDone = sink.single(TurnEventType.ANSWER_DONE);
		assertEquals("Aspirin 81mg [1]", answerDone.getAnswer().getText());
		assertNull(references(answerDone.getAnswer()).get(0).getGrounded(),
				"answer_done fires before grounding, so verdicts are still null");
		TurnEvent evidence = sink.single(TurnEventType.EVIDENCE_UPDATED);
		assertEquals(Boolean.TRUE, references(evidence.getAnswer()).get(0).getGrounded());
		TurnEvent terminal = sink.single(TurnEventType.TURN_DONE);
		assertEquals(Boolean.TRUE, references(terminal.getAnswer()).get(0).getGrounded(),
				"turn_done must carry the final grounded envelope");

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals(BundledClinicalAnswerProvider.PROVIDER_ID, result.getProviderId());
		assertEquals(Boolean.TRUE, references(result.getAnswer()).get(0).getGrounded(),
				"the result carries the grounded answer");
		assertEquals(100, result.getAnswer().getPayload().get("inputTokens"));
		assertEquals(20, result.getAnswer().getPayload().get("outputTokens"));
		assertEquals(5, result.getAnswer().getPayload().get("cachedTokens"));
		Map<?, ?> safetyCheck = result.getAnswer().getSource().getSafetyCheck();
		assertEquals("drug_safety.v1", safetyCheck.get("schema_version"));
		assertEquals("unavailable", safetyCheck.get("status"));
		// The chips are the REST layer's to publish, with their pair extent beside them; raw SafetyWarning objects
		// here would be a second chip list carrying none.
		assertEquals(new java.util.LinkedHashSet<String>(Arrays.asList("schema_version", "status", "issues")),
				safetyCheck.keySet());
		assertNull(result.getProblemCode());
	}

	@Test
	public void aClientThatLeavesBeforeTheEvidenceEventStillLeavesTheGroundedAnswerStored() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		AtomicBoolean gone = new AtomicBoolean();
		// The client left while grounding ran: the keep-alive found it gone, so every later write fails.
		TurnEventSink departed = event -> {
			if (event.getType() == TurnEventType.EVIDENCE_UPDATED) {
				gone.set(true);
			}
			if (gone.get()) {
				throw new IllegalStateException("the client has gone");
			}
		};

		TurnResult result = provider(service).execute(request(), departed, gone::get)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg [1]", result.getAnswer().getText());
		assertEquals(Boolean.TRUE, references(result.getAnswer()).get(0).getGrounded());
	}

	@Test
	public void aClientThatLeavesAtTheAnswerStillLeavesTheRetainedAnswerStored() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		AtomicBoolean gone = new AtomicBoolean();
		// The client left as the answer was announced: that write and every later one fail, and the
		// failure inside the pipeline's callback ends the pipeline.
		TurnEventSink departed = event -> {
			if (event.getType() == TurnEventType.ANSWER_DONE) {
				gone.set(true);
			}
			if (gone.get()) {
				throw new IllegalStateException("the client has gone");
			}
		};

		TurnResult result = provider(service).execute(request(), departed, gone::get)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg [1]", result.getAnswer().getText());
	}

	/**
	 * The pipeline streams THREE text channels, and the preview is not the third spelling of the
	 * second. It reasons over an independently-numbered top-K chart
	 * ({@code chartsearchai.progressiveReasoning.topK}), so its {@code [N]} markers do not index the
	 * records the committed answer cites, and it is provisional: the committed reasoning REPLACES it
	 * rather than continuing it. Folding it into {@code reasoning_delta} left a client no way to
	 * strip those markers or to know when to discard the preview, which is the misreading the legacy
	 * {@code /search/stream} contract names its own third channel to prevent.
	 */
	@Test
	public void thePreviewReasoningIsItsOwnChannelAndNotAnotherCommittedReasoningDelta()
			throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		provider.execute(request(), sink, CancellationSignal.NONE).toCompletableFuture().get();

		assertEquals("preview ", sink.single(TurnEventType.PRELIMINARY_DELTA).getTextDelta(),
				"the progressive preview must arrive on its own channel");
		assertEquals("thinking ", sink.single(TurnEventType.REASONING_DELTA).getTextDelta(),
				"committed reasoning must not carry the preview's text");
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty(),
				"the preview channel must satisfy the provider's advertised capabilities");
	}

	// The wire shape of citations, chips and module statements is the REST layer's alone (groundedForWire,
	// putModuleStatements); a second serializer here would publish a raw verdict on a reference citation and
	// chips without their pair extent to any consumer that skipped the controller.
	@Test
	public void thePayloadCarriesTheAnswerAndItsAccountingAndNoWireShapeOfItsOwn() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Naproxen [1]", Arrays.asList(referenceWithProvenance(1, null)));
		service.groundedResult = answer("Naproxen [1]", Arrays.asList(referenceWithProvenance(1, Boolean.FALSE)));

		TurnResult result = provider(service).execute(request(), new CollectingSink(), CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(new java.util.LinkedHashSet<String>(Arrays.asList("answer", "blocks", "inputTokens",
				"outputTokens", "cachedTokens")), result.getAnswer().getPayload().keySet());
		assertEquals(Boolean.FALSE, references(result.getAnswer()).get(0).getGrounded(),
				"the verdict stays on the answer the envelope carries, for the REST layer to publish or withhold");
	}

	@Test
	public void everyEventCarriesTheProviderIdentityAndAMonotonicSequence() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("a", Collections.emptyList());
		service.groundedResult = answer("a", Collections.emptyList());
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		provider.execute(request(), sink, CancellationSignal.NONE).toCompletableFuture().get();

		int previous = -1;
		for (TurnEvent event : sink.events) {
			assertEquals(BundledClinicalAnswerProvider.PROVIDER_ID, event.getProviderId());
			assertTrue(event.getSequence() > previous, "sequence must increase monotonically");
			previous = event.getSequence();
		}
	}

	@Test
	public void aCachedAnswerEmitsAnswerDoneFromTheFinalResultWithoutASeparateEvidenceEvent()
			throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.fireUngroundedSeam = false;
		service.groundedResult = answer("cached [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		TurnEvent answerDone = sink.single(TurnEventType.ANSWER_DONE);
		assertEquals("cached [1]", answerDone.getAnswer().getText());
		assertEquals(Boolean.TRUE, references(answerDone.getAnswer()).get(0).getGrounded(),
				"a cached answer is already final, so answer_done carries its grounded verdicts");
		assertFalse(sink.types().contains(TurnEventType.EVIDENCE_UPDATED),
				"no separate evidence event when the answer arrived final");
		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
	}

	@Test
	public void aPipelineFailureEndsInTurnErrorWithANormalizedProblemCode() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.failure = new IllegalStateException("engine exploded");
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR), sink.types());
		assertEquals("provider_failure", result.getProblemCode());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
		assertNull(result.getAnswer());
		assertEquals("provider_failure", sink.single(TurnEventType.TURN_ERROR).getProblemCode());
	}

	@Test
	public void aTooLargeChartMapsToItsOwnProblemCode() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.failure = new ChartTooLargeException("chart exceeds context window");
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals("chart_too_large", result.getProblemCode());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
	}

	@Test
	public void mandatoryContextOverflowMapsToInsufficientContext() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.failure = new org.openmrs.module.chartsearchai.api.InsufficientContextException(
				"mandatory evidence exceeds the model input budget",
				java.util.Collections.singletonList("allergy-1"));
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals("insufficient_context", result.getProblemCode());
		assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
	}

	@Test
	public void anIncompleteChartReadMapsToIncompleteChart() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.failure = new org.openmrs.module.chartsearchai.api.IncompleteChartException(
				"querystore bootstrap has not completed",
				org.openmrs.module.chartsearchai.api.IncompleteChartException.Reason.INDEXING_UNFINISHED);
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertEquals("incomplete_chart", result.getProblemCode());
		assertEquals("incomplete_chart", sink.single(TurnEventType.TURN_ERROR).getProblemCode());
	}

	@Test
	public void theDescriptorAdvertisesBundledIdentityAndTruthfulDefaultCapabilities() {
		BundledClinicalAnswerProvider provider = defaultConfigProvider(new ScriptedChartSearchService());

		ProviderDescriptor descriptor = provider.descriptor();
		assertEquals(BundledClinicalAnswerProvider.PROVIDER_ID, descriptor.getId());
		assertNotNull(descriptor.getLabel());
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.ANSWER));
		assertTrue(descriptor.getCapabilities().contains(ProviderCapability.TOKEN_STREAMING));
		assertFalse(descriptor.getCapabilities().contains(ProviderCapability.GROUNDING),
				"grounding defaults off upstream, so it must not be advertised");
		assertFalse(descriptor.getCapabilities().contains(ProviderCapability.DRUG_SAFETY),
				"drug reference defaults off upstream, so it must not be advertised");
		assertFalse(descriptor.getCapabilities().contains(ProviderCapability.INDEPTH),
				"bundled has no In-Depth stage");
		assertEquals(Collections.singletonList(ProviderMode.FULL_CHART_STABLE), descriptor.getModes(),
				"bundled advertises the configured chart mode (fullChart is the upstream default)");
	}

	@Test
	public void groundingAndDrugSafetyCapabilitiesFollowTheirGlobalProperties() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_GROUNDING_ENABLED.equals(property)
						|| DrugSafetySettings.GP_DRUG_REFERENCE_ENABLED.equals(property)) {
					return "true";
				}
				return defaultValue;
			}
		};

		assertTrue(provider.descriptor().getCapabilities().contains(ProviderCapability.GROUNDING));
		assertTrue(provider.descriptor().getCapabilities().contains(ProviderCapability.DRUG_SAFETY));
	}

	@Test
	public void withGroundingOffTheAnswerIsFinalAtAnswerDoneAndNoEvidenceEventFollows()
			throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		// With grounding off the pipeline returns the same answer the ungrounded seam carried.
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = service.ungrounded;
		BundledClinicalAnswerProvider provider = defaultConfigProvider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, CancellationSignal.NONE)
				.toCompletableFuture().get();

		assertFalse(sink.types().contains(TurnEventType.EVIDENCE_UPDATED),
				"a provider that does not advertise grounding must not emit evidence_updated");
		assertTrue(TurnLifecycleValidator
				.violations(provider.descriptor().getCapabilities(), sink.types()).isEmpty());
		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
	}

	@Test
	public void theConfiguredFullChartModeIsAdvertisedAsFullChartStable() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_CHART_MODE.equals(property)) {
					return ChartSearchAiConstants.CHART_MODE_FULL_CHART;
				}
				return defaultValue;
			}
		};

		assertEquals(Collections.singletonList(ProviderMode.FULL_CHART_STABLE),
				provider.descriptor().getModes());
	}

	@Test
	public void anUnrecognizedChartModeAdvertisesTheSameFailSafeFullChartPathThePipelineUses() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_CHART_MODE.equals(property)) {
					return "queryScopeTypo";
				}
				return defaultValue;
			}
		};

		assertEquals(Collections.singletonList(ProviderMode.FULL_CHART_STABLE),
				provider.descriptor().getModes(),
				"an unrecognized value fails toward full-chart in the underlying pipeline");
	}

	@Test
	public void aRequestForAModeTheProviderDoesNotOfferFailsExplicitlyInsteadOfSilentlySwitching()
			throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("a", Collections.emptyList());
		service.groundedResult = answer("a", Collections.emptyList());
		for (ProviderMode configured : Arrays.asList(ProviderMode.FULL_CHART_STABLE, ProviderMode.QUERY_SCOPED)) {
			BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(service) {
				@Override
				protected String gp(String property, String defaultValue) {
					if (ChartSearchAiConstants.GP_CHART_MODE.equals(property)) {
						return configured == ProviderMode.QUERY_SCOPED ? "queryScoped" : "fullChart";
					}
					return defaultValue;
				}
			};
			ProviderMode unsupported = configured == ProviderMode.QUERY_SCOPED
					? ProviderMode.FULL_CHART_STABLE : ProviderMode.QUERY_SCOPED;
			CollectingSink sink = new CollectingSink();
			TurnRequest unsupportedRequest = new TurnRequest(patient(), QUESTION, "conversation-1", "request-1",
					unsupported, null, Collections.emptyList(), AccountContext.unavailable());
			TurnResult result = provider.execute(unsupportedRequest, sink, CancellationSignal.NONE)
					.toCompletableFuture().get();
			assertEquals(TurnEventType.TURN_ERROR, result.getTerminalState());
			assertEquals("unsupported_mode", result.getProblemCode());
			assertEquals(unsupported, result.getMode());
		}
	}

	@Test
	public void aCancelledRequestNeverReachesThePipeline() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		// If cancellation is honored the pipeline never runs; if it runs anyway, this failure
		// surfaces as provider_failure instead of cancelled and the assertion below catches it.
		service.failure = new IllegalStateException("pipeline must not run after cancellation");
		BundledClinicalAnswerProvider provider = provider(service);

		CollectingSink sink = new CollectingSink();
		TurnResult result = provider.execute(request(), sink, () -> true).toCompletableFuture().get();

		assertEquals(Arrays.asList(TurnEventType.TURN_STARTED, TurnEventType.TURN_ERROR), sink.types());
		assertEquals("cancelled", result.getProblemCode());
		assertEquals(ProviderMode.FULL_CHART_STABLE, result.getMode());
	}

	@Test
	public void disconnectAfterAnswerDoneStillReturnsTheVisibleAnswerForPersistence() throws Exception {
		ScriptedChartSearchService service = new ScriptedChartSearchService();
		service.ungrounded = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, null)));
		service.groundedResult = answer("Aspirin 81mg [1]", Arrays.asList(reference(1, Boolean.TRUE)));
		BundledClinicalAnswerProvider provider = provider(service);
		TurnCancellation cancellation = new TurnCancellation();
		List<TurnEventType> observed = new ArrayList<>();
		TurnEventSink disconnectingSink = event -> {
			observed.add(event.getType());
			if (event.getType() == TurnEventType.ANSWER_DONE) {
				cancellation.cancel();
				throw new IllegalStateException("browser disconnected");
			}
		};

		TurnResult result = provider.execute(request(), disconnectingSink, cancellation)
				.toCompletableFuture().get();

		assertEquals(TurnEventType.TURN_DONE, result.getTerminalState());
		assertEquals("Aspirin 81mg [1]", result.getAnswer().getText());
		assertNull(result.getProblemCode());
		assertEquals(TurnEventType.TURN_DONE, observed.get(observed.size() - 1));
	}

	// Readiness must reflect whether the configured engine is actually usable: a provider that
	// advertises ready:true while its engine cannot serve breaks the picker AND every readiness
	// gate downstream (registry.require rejects with provider_not_ready instead of failing
	// mid-turn with provider_failure).

	@Test
	public void remoteEngineWithoutAnEndpointIsNotReady() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_LLM_ENGINE.equals(property)) {
					return ChartSearchAiConstants.LLM_ENGINE_REMOTE;
				}
				return defaultValue;
			}
		};

		ProviderDescriptor descriptor = provider.descriptor();
		assertFalse(descriptor.isReady());
		assertTrue(descriptor.getUnavailableReason()
				.contains(ChartSearchAiConstants.GP_LLM_REMOTE_ENDPOINT_URL));
	}

	@Test
	public void readinessParsesTheRemoteEngineNameExactlyLikeTheInferenceRouter() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_LLM_ENGINE.equals(property)) {
					return "  ReMoTe  ";
				}
				if (ChartSearchAiConstants.GP_LLM_REMOTE_ENDPOINT_URL.equals(property)) {
					return "http://engine.example/v1/chat/completions";
				}
				if (ChartSearchAiConstants.GP_LLM_REMOTE_MODEL_NAME.equals(property)) {
					return "gemma-e4b";
				}
				return defaultValue;
			}

			@Override
			protected boolean engineReachable(String endpointUrl) {
				return true;
			}

			@Override
			protected String requireLocalModel(String configuredPath) {
				throw new AssertionError("the inference router selects remote for this value");
			}
		};

		assertTrue(provider.descriptor().isReady(),
				"readiness and inference must select the same configured engine");
	}

	@Test
	public void remoteEngineWithAnUnreachableEndpointIsNotReady() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				if (ChartSearchAiConstants.GP_LLM_ENGINE.equals(property)) {
					return ChartSearchAiConstants.LLM_ENGINE_REMOTE;
				}
				if (ChartSearchAiConstants.GP_LLM_REMOTE_ENDPOINT_URL.equals(property)) {
					return "http://engine.invalid/v1/chat/completions";
				}
				if (ChartSearchAiConstants.GP_LLM_REMOTE_MODEL_NAME.equals(property)) {
					return "gemma-e4b";
				}
				return defaultValue;
			}

			@Override
			protected boolean engineReachable(String endpointUrl) {
				return false; // deterministic stand-in for a stopped engine server
			}
		};

		ProviderDescriptor descriptor = provider.descriptor();
		assertFalse(descriptor.isReady());
		assertTrue(descriptor.getUnavailableReason().contains("unreachable"));
		// GET /providers shows this reason to every clinician, and an endpoint URL can carry a key.
		assertFalse(descriptor.getUnavailableReason().contains("engine.invalid"), descriptor.getUnavailableReason());
	}

	@Test
	public void remoteEngineWithAReachableEndpointIsReady() throws Exception {
		com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer
				.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		// Any HTTP response proves the engine endpoint is up — a chat-completions URL
		// answers GET with 405, which must still count as reachable.
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(405, -1);
			exchange.close();
		});
		server.start();
		try {
			String endpoint = new java.net.URI("http", null, server.getAddress().getHostString(),
					server.getAddress().getPort(), "/v1/chat/completions", null, null).toString();
			BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
					new ScriptedChartSearchService()) {

				@Override
				protected String gp(String property, String defaultValue) {
					if (ChartSearchAiConstants.GP_LLM_ENGINE.equals(property)) {
						return ChartSearchAiConstants.LLM_ENGINE_REMOTE;
					}
					if (ChartSearchAiConstants.GP_LLM_REMOTE_ENDPOINT_URL.equals(property)) {
						return endpoint;
					}
					if (ChartSearchAiConstants.GP_LLM_REMOTE_MODEL_NAME.equals(property)) {
						return "gemma-e4b";
					}
					return defaultValue;
				}
			};

			ProviderDescriptor descriptor = provider.descriptor();
			assertTrue(descriptor.isReady(),
					"a live engine endpoint must probe as ready through the real reachability check");
			assertNull(descriptor.getUnavailableReason());
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	public void aRemoteEngineThatHoldsItsBodyOpenDoesNotStallTheReadinessProbe() throws Exception {
		// Headers sent, body held open: a probe reading the body would wait for it past its timeout.
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer
				.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(503, 0);
			exchange.getResponseBody().write("{".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			exchange.getResponseBody().flush();
			try {
				release.await(10, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		server.start();
		try {
			String endpoint = new java.net.URI("http", null, server.getAddress().getHostString(),
					server.getAddress().getPort(), "/v1/chat/completions", null, null).toString();
			long start = System.nanoTime();
			boolean reachable = new org.openmrs.module.chartsearchai.api.impl.RemoteLlmEngine().endpointReachable(endpoint);
			long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

			assertFalse(reachable, "a 503 is not ready");
			assertTrue(elapsedMs < 2000, "the probe returned on the headers, not the body; took " + elapsedMs + " ms");
		}
		finally {
			release.countDown();
			server.stop(0);
		}
	}

	@Test
	public void remoteEngineBehindAProxyWhoseUpstreamIsDownIsNotReady() throws Exception {
		// A relay in front of the engine (tap/gateway) answers 502 when the engine is down —
		// an HTTP response that must still count as NOT ready, or a dead engine hides behind
		// its proxy.
		com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer
				.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(502, -1);
			exchange.close();
		});
		server.start();
		try {
			String endpoint = new java.net.URI("http", null, server.getAddress().getHostString(),
					server.getAddress().getPort(), "/v1/chat/completions", null, null).toString();
			BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
					new ScriptedChartSearchService()) {

				@Override
				protected String gp(String property, String defaultValue) {
					if (ChartSearchAiConstants.GP_LLM_ENGINE.equals(property)) {
						return ChartSearchAiConstants.LLM_ENGINE_REMOTE;
					}
					if (ChartSearchAiConstants.GP_LLM_REMOTE_ENDPOINT_URL.equals(property)) {
						return endpoint;
					}
					if (ChartSearchAiConstants.GP_LLM_REMOTE_MODEL_NAME.equals(property)) {
						return "gemma-e4b";
					}
					return defaultValue;
				}
			};

			ProviderDescriptor descriptor = provider.descriptor();
			assertFalse(descriptor.isReady(),
					"a 5xx from the engine endpoint means the engine cannot serve");
			assertTrue(descriptor.getUnavailableReason().contains("unreachable"));
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	public void localEngineWithAMissingModelFileIsNotReady() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				return defaultValue; // engine defaults to local
			}

			@Override
			protected String requireLocalModel(String configuredPath) {
				throw new IllegalStateException(
						"Model file not found: /openmrs/data/chartsearchai/gemma-4-E4B-it-Q4_K_M.gguf");
			}
		};

		ProviderDescriptor descriptor = provider.descriptor();
		assertFalse(descriptor.isReady());
		assertTrue(descriptor.getUnavailableReason().contains(ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH));
		assertFalse(descriptor.getUnavailableReason().contains("/openmrs/data/"));
	}

	@Test
	public void realMissingModelResolutionKeepsTheServerDirectoryOutOfReadiness() {
		String missing = "chartsearchai/" + java.util.UUID.randomUUID() + "/missing.gguf";
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(null) {
			@Override protected String gp(String property, String fallback) {
				return ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH.equals(property) ? missing : fallback;
			}
		};
		ProviderDescriptor descriptor = provider.descriptor();
		assertFalse(descriptor.isReady());
		assertTrue(descriptor.getUnavailableReason().contains(ChartSearchAiConstants.GP_LLM_MODEL_FILE_PATH));
		assertFalse(descriptor.getUnavailableReason().contains(org.openmrs.util.OpenmrsUtil.getApplicationDataDirectory()));
		assertFalse(descriptor.getUnavailableReason().contains(missing));
	}

	@Test
	public void localEngineWithAResolvableModelFileIsReady() {
		BundledClinicalAnswerProvider provider = new BundledClinicalAnswerProvider(
				new ScriptedChartSearchService()) {

			@Override
			protected String gp(String property, String defaultValue) {
				return defaultValue;
			}

			@Override
			protected String requireLocalModel(String configuredPath) {
				return "/openmrs/data/chartsearchai/gemma-4-E4B-it-Q4_K_M.gguf";
			}
		};

		ProviderDescriptor descriptor = provider.descriptor();
		assertTrue(descriptor.isReady());
		assertNull(descriptor.getUnavailableReason());
	}
}
