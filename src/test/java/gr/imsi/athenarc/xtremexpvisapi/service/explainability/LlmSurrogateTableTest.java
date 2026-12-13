package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Metric;
import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Param;
import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Run;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class LlmSurrogateTableTest {

  private static Run run(String id, Double labelCorrect, String... params) {
    Run run = new Run();
    run.setId(id);
    List<Param> list = new ArrayList<>();
    for (int i = 0; i < params.length; i += 2) {
      list.add(new Param(params[i], params[i + 1]));
    }
    run.setParams(list);
    List<Metric> metrics = new ArrayList<>();
    Metric latency = new Metric();
    latency.setName("latency_ms");
    latency.setValue(5000);
    metrics.add(latency);
    if (labelCorrect != null) {
      Metric metric = new Metric();
      metric.setName("label_correct");
      metric.setValue(labelCorrect);
      metrics.add(metric);
    }
    run.setMetrics(metrics);
    return run;
  }

  // A sweep like greenwashing v17: only the retrieval runs set top_k.
  private static List<Run> sweep() {
    return List.of(
        run("a", 0.55, "pipeline", "baseline", "model", "qwen", "variant", "zs_q25_base"),
        run("b", 0.70, "pipeline", "baseline", "model", "granite", "variant", "zs_g33_base"),
        run("c", 0.70, "pipeline", "rag", "top_k", "4", "model", "qwen", "variant", "fs_q25_rag"),
        run("d", 0.60, "pipeline", "rag", "top_k", "4", "model", "granite", "variant", "fs_g33_rag"));
  }

  private static Map<String, String> valuesOf(LlmSurrogateTable table, String runId) {
    return table.rows().stream().filter(r -> r.runId().equals(runId)).findFirst().orElseThrow().values();
  }

  @Test
  void fitsRunsWhateverParamsTheySet() {
    LlmSurrogateTable table = LlmSurrogateTable.build(sweep(), "label_correct", Set.of("variant"), "");

    assertEquals(4, table.rows().size());
    assertEquals(
        List.of("a", "b", "c", "d"),
        table.rows().stream().map(LlmSurrogateTable.Row::runId).collect(Collectors.toList()));
    assertEquals(Map.of("model", "categorical", "pipeline", "categorical"), table.types());
  }

  @Test
  void keepsTheNamedParamOfTwoThatSplitTheRunsAlike() {
    LlmSurrogateTable table = LlmSurrogateTable.build(sweep(), "label_correct", Set.of("variant"), "");

    // top_k = 4 on exactly the retrieval runs: the same variable as pipeline.
    assertEquals(List.of("top_k"), table.droppedAliases());
    assertEquals(Map.of("model", "qwen", "pipeline", "baseline"), valuesOf(table, "a"));
  }

  @Test
  void anExplainedParamIsKeptAndAMissingValueReadsNone() {
    LlmSurrogateTable table = LlmSurrogateTable.build(sweep(), "label_correct", Set.of("variant"), "top_k");

    assertEquals(List.of("pipeline"), table.droppedAliases());
    // "4" on two runs and "none" on two: text, so the column is never half numbers.
    assertEquals("categorical", table.types().get("top_k"));
    assertEquals(LlmSurrogateTable.NOT_SET, valuesOf(table, "a").get("top_k"));
    assertEquals("4", valuesOf(table, "c").get("top_k"));
  }

  @Test
  void aParamSetOnEveryRunWithNumbersStaysNumeric() {
    List<Run> runs = List.of(
        run("a", 0.5, "temperature", "0.1", "model", "qwen"),
        run("b", 0.6, "temperature", "0.7", "model", "qwen"),
        run("c", 0.7, "temperature", "0.7", "model", "llama"));

    LlmSurrogateTable table = LlmSurrogateTable.build(runs, "label_correct", Set.of(), "");

    assertEquals("numeric", table.types().get("temperature"));
    assertEquals("categorical", table.types().get("model"));
  }

  @Test
  void leavesOutRunsWithoutTheMetricInsteadOfUsingAnotherOne() {
    List<Run> runs = new ArrayList<>(sweep());
    runs.add(run("e", null, "pipeline", "rag", "top_k", "4", "model", "llama"));

    LlmSurrogateTable table = LlmSurrogateTable.build(runs, "label_correct", Set.of("variant"), "");

    assertEquals(4, table.rows().size());
    assertEquals(1, table.runsWithoutMetric());
    assertTrue(table.rows().stream().allMatch(r -> r.metric() < 1));
  }

  @Test
  void theFirstVaryingParamIsTheDefaultForAle() {
    LlmSurrogateTable table = LlmSurrogateTable.build(sweep(), "label_correct", Set.of("variant"), "");

    assertEquals(Optional.of("model"), table.firstVaryingParam());
  }
}
