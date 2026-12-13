package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Metric;
import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Param;
import gr.imsi.athenarc.xtremexpvisapi.domain.experiment.Run;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The table an LLM surrogate model is fitted on: one row per run, holding the run's settings and
 * one metric.
 *
 * <p>Runs of one experiment need not set the same params: a run without retrieval has no {@code
 * top_k}. Every run that carries the metric gets a row, and a param a run doesn't set reads {@value
 * #NOT_SET}. A param is numeric only when every row holds a number, so a column is never half
 * numbers, half text. Params that split the runs exactly like another param (top_k = 4 on every
 * retrieval run and only there) are the same variable to the model and would share its effect
 * between them, so only one of them is kept.
 */
final class LlmSurrogateTable {

  /** The value of a param on a run that does not set it. */
  static final String NOT_SET = "none";

  static final String NUMERIC = "numeric";
  static final String CATEGORICAL = "categorical";

  /** One run: its id, the metric, and a value for every kept param. */
  record Row(String runId, double metric, Map<String, String> values) {}

  private final List<Row> rows;
  private final Map<String, String> types;
  private final List<String> droppedAliases;
  private final int runsWithoutMetric;

  private LlmSurrogateTable(
      List<Row> rows, Map<String, String> types, List<String> droppedAliases, int runsWithoutMetric) {
    this.rows = rows;
    this.types = types;
    this.droppedAliases = droppedAliases;
    this.runsWithoutMetric = runsWithoutMetric;
  }

  /**
   * @param runs the runs to fit on
   * @param metric the metric to explain; when blank, each run's first metric (the old default)
   * @param ignored params that label a run rather than configure it
   * @param keep the param being explained: never dropped, whatever else it duplicates
   */
  static LlmSurrogateTable build(List<Run> runs, String metric, Set<String> ignored, String keep) {
    int withoutMetric = 0;
    List<Run> kept = new ArrayList<>();
    List<Double> metrics = new ArrayList<>();
    for (Run run : runs) {
      Optional<Double> value = metricValue(run, metric);
      if (value.isEmpty()) {
        withoutMetric++;
        continue;
      }
      kept.add(run);
      metrics.add(value.get());
    }

    // Sorted, so the columns and the choice among aliases don't depend on the order runs arrive in.
    Set<String> names = new TreeSet<>();
    kept.forEach(run -> params(run).forEach(p -> names.add(p.getName())));
    names.removeIf(name -> ignored.contains(name) && !name.equals(keep));

    List<Map<String, String>> values = new ArrayList<>();
    for (Run run : kept) {
      Map<String, String> byName = new LinkedHashMap<>();
      params(run).forEach(p -> byName.put(p.getName(), p.getValue()));
      Map<String, String> row = new LinkedHashMap<>();
      names.forEach(name -> row.put(name, Optional.ofNullable(byName.get(name)).orElse(NOT_SET)));
      values.add(row);
    }

    List<String> dropped = aliases(names, values, keep);
    names.removeAll(dropped);

    Map<String, String> types = new LinkedHashMap<>();
    for (String name : names) {
      boolean numeric = values.stream().allMatch(row -> isNumeric(row.get(name)));
      types.put(name, numeric ? NUMERIC : CATEGORICAL);
    }

    List<Row> rows = new ArrayList<>();
    for (int i = 0; i < kept.size(); i++) {
      Map<String, String> row = new LinkedHashMap<>(values.get(i));
      row.keySet().retainAll(names);
      rows.add(new Row(kept.get(i).getId(), metrics.get(i), row));
    }
    return new LlmSurrogateTable(rows, types, dropped, withoutMetric);
  }

  List<Row> rows() {
    return rows;
  }

  /** {@value #NUMERIC} or {@value #CATEGORICAL}, for each kept param. */
  Map<String, String> types() {
    return types;
  }

  /** Params left out because another param splits the runs the same way. */
  List<String> droppedAliases() {
    return droppedAliases;
  }

  /** Runs left out because they don't carry the metric. */
  int runsWithoutMetric() {
    return runsWithoutMetric;
  }

  /** The first kept param, in name order, whose value differs between runs. */
  Optional<String> firstVaryingParam() {
    return types.keySet().stream()
        .filter(name -> rows.stream().map(r -> r.values().get(name)).distinct().count() > 1)
        .findFirst();
  }

  /**
   * Of each group of params that split the runs identically, all but one. Kept first: the
   * explained param, then one every run sets, then a named one over numbers (it reads better in
   * a chart), then the first by name.
   */
  private static List<String> aliases(
      Set<String> names, List<Map<String, String>> rows, String keep) {
    Map<String, List<String>> bySplit = new LinkedHashMap<>();
    for (String name : names) {
      Map<String, Integer> ids = new LinkedHashMap<>();
      StringBuilder split = new StringBuilder();
      for (Map<String, String> row : rows) {
        split.append(ids.computeIfAbsent(row.get(name), v -> ids.size())).append(',');
      }
      bySplit.computeIfAbsent(split.toString(), k -> new ArrayList<>()).add(name);
    }

    Comparator<String> preferred =
        Comparator.<String>comparingInt(name -> name.equals(keep) ? 0 : 1)
            .thenComparingInt(name -> rows.stream().anyMatch(r -> NOT_SET.equals(r.get(name))) ? 1 : 0)
            .thenComparingInt(name -> rows.stream().allMatch(r -> isNumeric(r.get(name))) ? 1 : 0)
            .thenComparing(Comparator.naturalOrder());

    List<String> dropped = new ArrayList<>();
    for (List<String> group : bySplit.values()) {
      if (group.size() < 2) {
        continue;
      }
      group.sort(preferred);
      dropped.addAll(group.subList(1, group.size()));
    }
    return dropped;
  }

  private static Optional<Double> metricValue(Run run, String metric) {
    List<Metric> metrics = Optional.ofNullable(run.getMetrics()).orElse(List.of());
    if (metric == null || metric.isBlank()) {
      return metrics.stream().findFirst().map(Metric::getValue);
    }
    return metrics.stream()
        .filter(m -> m.getName() != null && m.getName().equalsIgnoreCase(metric.trim()))
        .findFirst()
        .map(Metric::getValue)
        .filter(v -> !v.isNaN());
  }

  private static List<Param> params(Run run) {
    return Optional.ofNullable(run.getParams()).orElse(List.of());
  }

  static boolean isNumeric(String value) {
    if (value == null) {
      return false;
    }
    try {
      Double.parseDouble(value);
      return true;
    } catch (NumberFormatException e) {
      return false;
    }
  }
}
