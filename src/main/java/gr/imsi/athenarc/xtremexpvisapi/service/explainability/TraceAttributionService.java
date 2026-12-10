package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.InvalidProtocolBufferException;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.Observation;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.TraceDetail;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.CounterfactualReplayService;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.LlmClient;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.ObservabilityServiceFactory;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.ReplayCall;
import explainabilityService.ExplanationsRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

/**
 * "Why this answer?" for a traced RAG answer: Shapley attribution of each retrieved document
 * plus a counterfactual without the top one, computed by the explainability module's existing
 * rag_attribution handler. Everything the handler needs is read from the trace itself (the last
 * retriever's documents and the generation that answered from them), so it works for any traced
 * RAG call, not only runs that logged the old predictions.json/prompts files.
 */
@Service
public class TraceAttributionService {

  /** Exact Shapley values cost 2^n model calls: 8 documents is 256, already many minutes. */
  public static final int MAX_DOCUMENTS = 8;

  private final ObservabilityServiceFactory observabilityServiceFactory;
  private final ExplainabilityService explainabilityService;
  private final LlmClient llmClient;

  public TraceAttributionService(
      ObservabilityServiceFactory observabilityServiceFactory,
      ExplainabilityService explainabilityService,
      LlmClient llmClient) {
    this.observabilityServiceFactory = observabilityServiceFactory;
    this.explainabilityService = explainabilityService;
    this.llmClient = llmClient;
  }

  /** What the attribution will run on, read from a trace. */
  public record Plan(
      String question,
      List<String> chunks,
      List<String> sources,
      String promptTemplate,
      String model,
      String providerHint,
      double temperature,
      int maxTokens,
      List<String> notes) {}

  // Results are cached: the same trace gives the same request, and a rerun costs minutes.
  @Cacheable(value = "ragExplanations", key = "'trace:' + #traceId")
  public JsonNode explain(String traceId) throws InvalidProtocolBufferException, JsonProcessingException {
    TraceDetail trace = observabilityServiceFactory.getObservabilityService().getTrace(traceId);
    Plan plan = plan(trace);

    String model = llmClient.resolveModel(plan.model(), plan.providerHint());
    if (!model.startsWith("ollama/")) {
      throw new IllegalArgumentException(
          "Attribution re-asks the model hundreds of times, so it only runs on a local Ollama model; "
              + "this answer came from " + model + ".");
    }

    ExplanationsRequest request =
        ExplanationsRequest.newBuilder()
            .setExplanationType("llmExplanation")
            .setExplanationMethod("rag_attribution")
            .setRagQuestion(plan.question())
            .addAllRagRetrievedChunks(plan.chunks())
            .addAllRagRetrievedSources(plan.sources())
            .setRagPromptTemplate(plan.promptTemplate())
            .setRagModelName(model)
            .setRagTemperature(plan.temperature())
            .setRagMaxTokens(plan.maxTokens())
            .setRagGranularity("chunk")
            .setRunCounterfactual(true)
            .build();

    ObjectNode result = new ObjectMapper().createObjectNode();
    result.set("explanation", explainabilityService.explainRag(request));
    result.put("model", model);
    result.put("documents", plan.chunks().size());
    result.put("traceAnswer", CounterfactualReplayService.outputText(trace.getOutput()));
    result.set("notes", new ObjectMapper().valueToTree(plan.notes()));
    return result;
  }

  /** Reads the attribution's inputs from the trace; throws IllegalArgumentException if it can't. */
  public static Plan plan(TraceDetail trace) {
    List<Observation> steps = new ArrayList<>(trace.getObservations() == null ? List.of() : trace.getObservations());
    steps.sort(Comparator.comparing(Observation::getStartTime, Comparator.nullsLast(Comparator.naturalOrder())));

    int retrieverAt = -1;
    List<String[]> docs = List.of();
    for (int i = steps.size() - 1; i >= 0 && docs.isEmpty(); i--) {
      if ("RETRIEVER".equalsIgnoreCase(steps.get(i).getType())) {
        docs = documents(steps.get(i).getOutput());
        retrieverAt = i;
      }
    }
    if (docs.isEmpty()) {
      throw new IllegalArgumentException("This trace has no retriever step with readable documents to attribute.");
    }
    if (docs.size() > MAX_DOCUMENTS) {
      throw new IllegalArgumentException(
          "The retriever returned " + docs.size() + " documents; attribution handles up to " + MAX_DOCUMENTS
              + " (it costs 2^n model calls).");
    }

    Observation generation =
        steps.subList(retrieverAt + 1, steps.size()).stream()
            .filter(o -> "GENERATION".equalsIgnoreCase(o.getType()))
            .filter(o -> o.getModel() != null && !o.getModel().isBlank())
            .filter(o -> o.getName() == null || !o.getName().toLowerCase().startsWith("judge"))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("No model call answers from the retrieved documents in this trace."));

    ReplayCall call = ReplayCall.of(generation.getInput(), generation.getModelParameters(), null);
    String system = contents(call.messages(), "system");
    List<String> userMessages =
        call.messages().stream().filter(m -> "user".equals(m.get("role"))).map(m -> (String) m.get("content")).toList();
    String user = userMessages.isEmpty() ? "" : userMessages.get(userMessages.size() - 1);

    List<String> notes = new ArrayList<>();
    List<String> chunks = docs.stream().map(d -> d[0]).toList();
    String template = template(system, user, chunks, notes);
    String question = question(trace.getInput(), user);

    Map<String, Object> parameters = call.parameters();
    double temperature = parameters.get("temperature") instanceof Number t ? t.doubleValue() : 0.0;
    Object maxTokens = parameters.getOrDefault("max_tokens", parameters.get("max_completion_tokens"));

    return new Plan(
        question,
        chunks,
        docs.stream().map(d -> d[1]).toList(),
        template,
        generation.getModel(),
        CounterfactualReplayService.providerHint(generation.getMetadata()),
        temperature,
        maxTokens instanceof Number n ? n.intValue() : 0,
        notes);
  }

  /**
   * The generation's prompt as the handler's template: its own instruction (the user message up to
   * where the documents start), then the handler's Context/Question layout. The call's system prompt
   * rides along as "system: ...\n\nuser: ..." (rag_attribution._split_system), since the proto has no
   * field for it.
   */
  static String template(String system, String user, List<String> chunks, List<String> notes) {
    int first = Integer.MAX_VALUE;
    boolean allFound = !user.isEmpty();
    for (String chunk : chunks) {
      int at = user.indexOf(chunk.strip());
      if (at < 0) {
        allFound = false;
        break;
      }
      first = Math.min(first, at);
    }

    String instruction;
    if (allFound) {
      // Include a "[1] source=..." header line that precedes the first document.
      int header = user.lastIndexOf("[1]", first);
      int start = header >= 0 && first - header < 400 ? header : first;
      instruction = user.substring(0, start).strip();
    } else {
      notes.add(
          "The retrieved documents weren't found word for word in the prompt, so the attribution "
              + "uses a generic instruction rather than the original one.");
      instruction = "";
    }
    if (instruction.isEmpty()) {
      instruction = "Answer the question using only the context below.";
    }
    String body = instruction.replace("{", "{{").replace("}", "}}") + "\n\nContext:\n{context}\n\nQuestion: {question}";
    return system.isBlank() ? body : "system: " + system + "\n\nuser: " + body;
  }

  @SuppressWarnings("unchecked")
  static String question(Object traceInput, String user) {
    if (traceInput instanceof Map<?, ?> m && ((Map<String, Object>) m).get("question") instanceof String q && !q.isBlank()) {
      return q;
    }
    if (traceInput instanceof String s && !s.isBlank()) {
      return s;
    }
    int at = user.lastIndexOf("Question:");
    if (at >= 0 && !user.substring(at + "Question:".length()).isBlank()) {
      return user.substring(at + "Question:".length()).strip();
    }
    throw new IllegalArgumentException("Couldn't find the question this trace answered.");
  }

  /** The retriever's documents as [content, source label], or empty if any item is unreadable. */
  @SuppressWarnings("unchecked")
  static List<String[]> documents(Object output) {
    Object items = output;
    if (output instanceof Map<?, ?> m) {
      Map<String, Object> map = (Map<String, Object>) m;
      items = firstNonNull(map.get("documents"), map.get("docs"), map.get("results"), map.get("chunks"));
    }
    if (!(items instanceof List<?> list)) {
      return List.of();
    }
    List<String[]> docs = new ArrayList<>();
    for (Object item : list) {
      int n = docs.size() + 1;
      if (item instanceof String s && !s.isBlank()) {
        docs.add(new String[] {s, "document " + n});
        continue;
      }
      if (!(item instanceof Map<?, ?> raw)) {
        return List.of();
      }
      Map<String, Object> doc = (Map<String, Object>) raw;
      if (doc.get("document") instanceof Map<?, ?> inner) {
        doc = (Map<String, Object>) inner;
      }
      Map<String, Object> meta = doc.get("metadata") instanceof Map<?, ?> md ? (Map<String, Object>) md : Map.of();
      String content = text(doc.get("content"), doc.get("page_content"), doc.get("pageContent"), doc.get("text"), doc.get("chunk"));
      if (content == null) {
        return List.of();
      }
      String source =
          text(doc.get("title"), meta.get("title"), doc.get("source"), meta.get("source"), doc.get("doc_id"), doc.get("id"));
      docs.add(new String[] {content, source == null ? "document " + n : source});
    }
    return docs;
  }

  private static String contents(List<Map<String, Object>> messages, String role) {
    return messages.stream()
        .filter(m -> role.equals(m.get("role")))
        .map(m -> (String) m.get("content"))
        .collect(Collectors.joining("\n\n"));
  }

  private static String text(Object... values) {
    for (Object v : values) {
      if (v instanceof String s && !s.isBlank()) {
        return s;
      }
      if (v instanceof Number n) {
        return String.valueOf(n);
      }
    }
    return null;
  }

  private static Object firstNonNull(Object... values) {
    for (Object v : values) {
      if (v != null) {
        return v;
      }
    }
    return null;
  }
}
