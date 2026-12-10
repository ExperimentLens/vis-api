package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import gr.imsi.athenarc.xtremexpvisapi.domain.observability.Observation;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.TraceDetail;
import gr.imsi.athenarc.xtremexpvisapi.service.explainability.TraceAttributionService.Plan;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TraceAttributionServiceTest {

  private static Observation step(String type, String name, long at, Object input, Object output) {
    Observation o = new Observation();
    o.setType(type);
    o.setName(name);
    o.setStartTime(new Date(at));
    o.setInput(input);
    o.setOutput(output);
    return o;
  }

  private static TraceDetail trace(Observation... steps) {
    TraceDetail t = new TraceDetail();
    t.setInput(Map.of("question", "Who makes the X1?"));
    t.setOutput(Map.of("answer", "Acme makes it [1]."));
    t.setObservations(new ArrayList<>(List.of(steps)));
    return t;
  }

  // The RAG benchmark's layout: format_context headers, then the question, with the SDK's flattened prompt.
  private static final String PROMPT =
      "system: You are a grounded QA assistant.\n\nuser: Answer using only the supplied sources {strictly}.\n\n"
          + "Sources:\n[1] doc_id=a | source=wiki | title=Acme\nAcme makes the X1.\n\n"
          + "[2] doc_id=b | source=news | title=Beta\nBeta sells the X2.\n\nQuestion:\nWho makes the X1?\n";

  private static Observation retriever(long at) {
    return step(
        "RETRIEVER", "retrieve", at, Map.of("query", "x"),
        List.of(
            Map.of("doc_id", "a", "source", "wiki", "title", "Acme", "content", "Acme makes the X1."),
            Map.of("doc_id", "b", "source", "news", "title", "Beta", "content", "Beta sells the X2.")));
  }

  private static Observation generation(String name, long at) {
    Observation gen = step("GENERATION", name, at, Map.of("prompt", PROMPT, "temperature", 0.0), "Acme makes it [1].");
    gen.setModel("ollama/qwen2.5:7b");
    return gen;
  }

  @Test
  void readsEverythingFromTheTrace() {
    Plan plan = TraceAttributionService.plan(trace(retriever(1), generation("llm_call", 2), generation("judge_faithfulness", 3)));

    assertEquals("Who makes the X1?", plan.question());
    assertEquals(List.of("Acme makes the X1.", "Beta sells the X2."), plan.chunks());
    assertEquals(List.of("Acme", "Beta"), plan.sources());
    assertEquals("ollama/qwen2.5:7b", plan.model());
    assertEquals(0.0, plan.temperature());
    assertEquals(
        "system: You are a grounded QA assistant.\n\nuser: Answer using only the supplied sources {{strictly}}.\n\n"
            + "Sources:\n\nContext:\n{context}\n\nQuestion: {question}",
        plan.promptTemplate());
    assertTrue(plan.notes().isEmpty());
  }

  @Test
  void theJudgeIsNotTheAnswer() {
    // Only a judge runs after the retriever: nothing answered from the documents.
    assertThrows(
        IllegalArgumentException.class,
        () -> TraceAttributionService.plan(trace(retriever(1), generation("judge_faithfulness", 2))));
  }

  @Test
  void documentsMissingFromThePromptFallBackToAGenericInstruction() {
    Observation gen = generation("llm_call", 2);
    gen.setInput(Map.of("prompt", "Answer briefly: Who makes the X1?"));
    Plan plan = TraceAttributionService.plan(trace(retriever(1), gen));

    assertTrue(plan.promptTemplate().startsWith("Answer the question using only the context below."));
    assertEquals(1, plan.notes().size());
  }

  @Test
  void refusesWhatItCantDo() {
    assertThrows(IllegalArgumentException.class, () -> TraceAttributionService.plan(trace(generation("llm_call", 1))));

    List<String> thirteen = new ArrayList<>();
    for (int i = 0; i < 13; i++) {
      thirteen.add("doc " + i);
    }
    IllegalArgumentException tooMany =
        assertThrows(
            IllegalArgumentException.class,
            () -> TraceAttributionService.plan(trace(step("RETRIEVER", "r", 1, null, thirteen), generation("llm_call", 2))));
    assertTrue(tooMany.getMessage().contains("up to 12"));
  }

  @Test
  void readsCommonRetrieverShapes() {
    assertEquals("a.pdf", TraceAttributionService.documents(Map.of("documents", List.of(Map.of("page_content", "A", "metadata", Map.of("source", "a.pdf"))))).get(0)[1]);
    assertEquals("document 1", TraceAttributionService.documents(List.of("plain text")).get(0)[1]);
    assertTrue(TraceAttributionService.documents(List.of("A", Map.of("score", 0.3))).isEmpty());
  }

  @Test
  void expectedCallsMatchTheSamplerInRagAttribution() {
    // Exact up to 5 documents (2^n), then orderings within the budget; +2 for the counterfactual.
    assertEquals(18, TraceAttributionService.expectedCalls(4));
    assertEquals(34, TraceAttributionService.expectedCalls(5));
    assertEquals(9 * 5 + 2 + 2, TraceAttributionService.expectedCalls(6));
    assertEquals(4 * 11 + 2 + 2, TraceAttributionService.expectedCalls(12));
  }

  @Test
  void samplingNoteIsReadFromTheDescription() {
    assertEquals(
        "Estimated from 6 random orderings of the 8 documents.",
        TraceAttributionService.samplingNote("Shapley-value attribution of each chunk. Estimated from 6 random orderings of the 8 documents."));
    assertEquals(null, TraceAttributionService.samplingNote("Shapley-value attribution of each chunk."));
  }
}
