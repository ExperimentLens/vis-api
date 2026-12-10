package gr.imsi.athenarc.xtremexpvisapi.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.protobuf.InvalidProtocolBufferException;
import gr.imsi.athenarc.xtremexpvisapi.service.explainability.ExplainabilityService;
import gr.imsi.athenarc.xtremexpvisapi.service.explainability.TraceAttributionJobs;
import java.util.Map;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * On-demand "Explain this answer" entry point for RAG runs: reads the run's {@code
 * predictions.json} example at {@code exampleId} and proxies to the explainability-module's {@code
 * llmExplanation}/{@code rag_attribution} handler (llmSHAP chunk attribution + a counterfactual
 * check on the top-attributed chunk, run against a local Ollama model). Cached under {@code
 * ragExplanations} so re-clicking "Explain" on the same example doesn't recompute.
 */
@RestController
@CrossOrigin
@RequestMapping("/api/rag-explainability")
public class RagExplainabilityController {

  private static final Logger LOG = LoggerFactory.getLogger(RagExplainabilityController.class);

  private final ExplainabilityService explainabilityService;
  private final TraceAttributionJobs traceAttributionJobs;

  public RagExplainabilityController(
      ExplainabilityService explainabilityService, TraceAttributionJobs traceAttributionJobs) {
    this.explainabilityService = explainabilityService;
    this.traceAttributionJobs = traceAttributionJobs;
  }

  /**
   * Starts "Why this answer?" for a traced RAG answer (see TraceAttributionService) as a background
   * run, or returns the run already going or a stored result; {@code rerun=true} ignores a stored
   * result. Poll {@code GET} on the same path. A trace that can't be attributed gives 400 {@code
   * {"message": ...}} right away.
   */
  @PostMapping("/traces/{traceId}/attribution")
  public ResponseEntity<?> startTraceAttribution(
      @PathVariable String traceId, @RequestParam(defaultValue = "false") boolean rerun) {
    LOG.info("Trace attribution requested for trace {} (rerun={})", traceId, rerun);
    try {
      return ResponseEntity.accepted().body(traceAttributionJobs.start(traceId, rerun));
    } catch (IllegalArgumentException | NoSuchElementException e) {
      return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }
  }

  /** The trace's attribution: state none, queued (with how many runs go first), running, done (with the result) or failed. */
  @GetMapping("/traces/{traceId}/attribution")
  public Map<String, Object> getTraceAttribution(@PathVariable String traceId) {
    return traceAttributionJobs.get(traceId);
  }

  /**
   * Optional body to override defaults, e.g.:
   *
   * <pre>{@code
   * { "run_counterfactual": false }
   * }</pre>
   */
  @PostMapping("/{experimentId}/{runId}/{exampleId}")
  public JsonNode explainExample(
      @RequestBody(required = false) String explainabilityRequest,
      @PathVariable String experimentId,
      @PathVariable String runId,
      @PathVariable int exampleId,
      @RequestHeader(value = "Authorization", required = false) String authorization)
      throws JsonProcessingException, InvalidProtocolBufferException {
    LOG.info(
        "Received RAG chunk-attribution explainability request for run {} example {}",
        runId,
        exampleId);

    return explainabilityService.GetRagExplains(
        explainabilityRequest == null ? "{}" : explainabilityRequest,
        experimentId,
        runId,
        exampleId,
        authorization);
  }
}
