package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import gr.imsi.athenarc.xtremexpvisapi.domain.observability.Observation;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ReplayRequest;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ReplayResult;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.TraceDetail;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

/**
 * Replays a single GENERATION observation from a trace with an edited input, so a user can see what
 * the agent would have proposed/decided had the prompt been different. This is a reasoning
 * counterfactual only: it re-runs the LLM call, not the underlying training/evaluation code, so any
 * metrics quoted in the counterfactual output are the model's own claims, not re-measured.
 */
@Service
public class CounterfactualReplayService {

  private final ObservabilityServiceFactory observabilityServiceFactory;
  private final LlmClient llmClient;

  public CounterfactualReplayService(
      ObservabilityServiceFactory observabilityServiceFactory, LlmClient llmClient) {
    this.observabilityServiceFactory = observabilityServiceFactory;
    this.llmClient = llmClient;
  }

  public ReplayResult runCounterfactual(String traceId, ReplayRequest request) {
    TraceDetail trace = observabilityServiceFactory.getObservabilityService().getTrace(traceId);

    Observation target =
        trace.getObservations().stream()
            .filter(o -> o.getId().equals(request.getObservationId()))
            .findFirst()
            .orElseThrow(
                () ->
                    new NoSuchElementException(
                        "Observation "
                            + request.getObservationId()
                            + " not found in trace "
                            + traceId));

    if (target.getModel() == null || target.getModel().isBlank()) {
      throw new IllegalArgumentException(
          "Observation "
              + target.getId()
              + " ("
              + target.getType()
              + ") has no model attached; only GENERATION observations can be replayed");
    }

    ReplayCall call = ReplayCall.of(target.getInput(), target.getModelParameters(), request.getOverrides());

    String providerHint = providerHint(target.getMetadata());
    String replayModel = llmClient.resolveModel(target.getModel(), providerHint);
    String newOutput = llmClient.chat(call.messages(), call.parameters(), target.getModel(), providerHint);

    double diffRatio = DiffUtils.tokenDiffRatio(outputText(target.getOutput()), newOutput);

    ReplayResult result = new ReplayResult();
    result.setTraceId(traceId);
    result.setObservationId(target.getId());
    result.setOriginalInput(target.getInput());
    result.setNewInput(Map.of("messages", call.messages()));
    result.setParameters(call.parameters());
    result.setWarnings(call.warnings());
    result.setOriginalOutput(target.getOutput());
    result.setNewOutput(newOutput);
    result.setDiffRatio(diffRatio);
    result.setReplayModel(replayModel);
    result.setCreatedAt(new Date());
    return result;
  }

  /**
   * The provider the instrumentation recorded, per OpenTelemetry's GenAI conventions
   * ({@code gen_ai.system}, newer {@code gen_ai.provider.name}); Langfuse keeps span attributes in
   * the observation's metadata, either flat or under {@code attributes}. Null when absent.
   */
  public static String providerHint(Object metadata) {
    if (!(metadata instanceof Map<?, ?> map)) {
      return null;
    }
    for (String key : new String[] {"gen_ai.provider.name", "gen_ai.system"}) {
      if (map.get(key) instanceof String value && !value.isBlank()) {
        return value;
      }
    }
    return providerHint(map.get("attributes"));
  }

  /**
   * The text of a recorded output, to diff against the replay's: a string as is, the text of an
   * assistant message ({@code {"role", "content"}}), or the SDK's {@code {"answer": ...}}.
   */
  @SuppressWarnings("unchecked")
  public static String outputText(Object output) {
    if (output instanceof Map<?, ?> m) {
      Map<String, Object> map = (Map<String, Object>) m;
      for (String key : new String[] {"content", "answer", "text", "completion"}) {
        if (map.get(key) != null) {
          return ReplayCall.text(map.get(key), new LinkedHashSet<>());
        }
      }
    }
    return output instanceof String s ? s : String.valueOf(output);
  }
}
