package gr.imsi.athenarc.xtremexpvisapi.controller;

import gr.imsi.athenarc.xtremexpvisapi.domain.observability.IssueScanRequest;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.IssueScanResponse;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ReplayRequest;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ReplayResult;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.Score;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ScoreCreateRequest;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.ScoresResponse;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.TraceDetail;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.TracesResponse;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.CounterfactualReplayService;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.IssueDetectionService;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.ObservabilityService;
import gr.imsi.athenarc.xtremexpvisapi.service.observability.ObservabilityServiceFactory;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/observability")
public class ObservabilityController {

  private final ObservabilityService observabilityService;
  private final CounterfactualReplayService counterfactualReplayService;
  private final IssueDetectionService issueDetectionService;

  public ObservabilityController(
      ObservabilityServiceFactory observabilityServiceFactory,
      CounterfactualReplayService counterfactualReplayService,
      IssueDetectionService issueDetectionService) {
    this.observabilityService = observabilityServiceFactory.getObservabilityService();
    this.counterfactualReplayService = counterfactualReplayService;
    this.issueDetectionService = issueDetectionService;
  }

  @GetMapping("/traces")
  @Operation(summary = "Get traces", description = "Get traces from the observability service.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved traces"),
        @ApiResponse(responseCode = "400", description = "Invalid input"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<TracesResponse> getTraces(
      @Parameter(description = "Langfuse project ID; optional, Langfuse resolves it from the API keys") @RequestParam(required = false) String projectId,
      @Parameter(description = "The session ID") @RequestParam(required = false) String sessionId,
      @Parameter(description = "The user ID") @RequestParam(required = false) String userId) {
    TracesResponse traces = observabilityService.getTraces(projectId, sessionId, userId);
    return ResponseEntity.ok(traces);
  }

  @GetMapping("/traces/details")
  @Operation(
      summary = "Get every trace of a user with full details",
      description =
          "Get all traces of a user (an experiment), each with its observations and scores, in one call.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved the traces"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<List<TraceDetail>> getTraceDetails(
      @Parameter(description = "Langfuse project ID; optional, Langfuse resolves it from the API keys") @RequestParam(required = false) String projectId,
      @Parameter(description = "The user ID (experiment ID)", required = true) @RequestParam String userId) {
    return ResponseEntity.ok(observabilityService.getTraceDetails(projectId, userId));
  }

  @GetMapping("/traces/{traceId}")
  @Operation(
      summary = "Get a specific trace by ID",
      description =
          "Get a full trace from the observability service, including observations and scores.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved the trace"),
        @ApiResponse(responseCode = "404", description = "Trace not found"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<TraceDetail> getTrace(
      @Parameter(description = "The ID of the trace", required = true) @PathVariable
          String traceId) {
    TraceDetail trace = observabilityService.getTrace(traceId);
    return ResponseEntity.ok(trace);
  }

  @PostMapping("/traces/{traceId}/counterfactual")
  @Operation(
      summary = "Run a counterfactual replay of one LLM observation in a trace",
      description =
          "Re-runs a single GENERATION observation on the model and provider it recorded, with its "
              + "messages (or prompt) and sampling settings. Overrides: 'messages' (the edited "
              + "role/content list) or 'prompt' (one user message). The result lists anything that "
              + "couldn't be resent, such as tool definitions. This replays reasoning only; it does "
              + "not re-execute training/evaluation.")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully ran the counterfactual replay"),
        @ApiResponse(
            responseCode = "400",
            description = "Invalid request or non-replayable observation"),
        @ApiResponse(responseCode = "404", description = "Trace or observation not found"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<ReplayResult> runCounterfactual(
      @Parameter(description = "The ID of the trace", required = true) @PathVariable String traceId,
      @RequestBody ReplayRequest request) {
    ReplayResult result = counterfactualReplayService.runCounterfactual(traceId, request);
    return ResponseEntity.ok(result);
  }

  @PostMapping("/scores")
  @Operation(
      summary = "Create a human annotation",
      description =
          "Attaches a score (thumbs/rating + comment) to a trace, or to one observation within it "
              + "when observationId is set.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully created the annotation"),
        @ApiResponse(responseCode = "400", description = "Invalid input"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<Score> createScore(@RequestBody ScoreCreateRequest request) {
    Score score = observabilityService.createScore(request);
    return ResponseEntity.ok(score);
  }

  @GetMapping("/scores")
  @Operation(
      summary = "List annotations",
      description =
          "Lists scores for a project, optionally narrowed to one trace and/or score name — "
              + "the source for an 'all annotations across the experiment' view.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved annotations"),
        @ApiResponse(responseCode = "400", description = "Invalid input"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<ScoresResponse> getScores(
      @Parameter(description = "Langfuse project ID; optional, Langfuse resolves it from the API keys") @RequestParam(required = false) String projectId,
      @Parameter(description = "The trace ID") @RequestParam(required = false) String traceId,
      @Parameter(description = "The score name") @RequestParam(required = false) String name,
      @Parameter(description = "Page number (1-indexed)") @RequestParam(required = false) Integer page,
      @Parameter(description = "Page size") @RequestParam(required = false) Integer limit) {
    ScoresResponse scores = observabilityService.getScores(projectId, traceId, name, page, limit);
    return ResponseEntity.ok(scores);
  }

  @PostMapping("/detect-issues")
  @Operation(
      summary = "Scan a batch of traces for issues using an LLM judge",
      description =
          "Runs an LLM judge (Ollama, Anthropic or OpenAI-compatible, picked by the model prefix) over each supplied trace's question/answer, "
              + "against MLflow's CLEARS framework (Correctness, Latency, Execution, Adherence, "
              + "Relevance, Safety). Only traces the model flags are returned; a failure on one "
              + "trace (bad JSON, timeout, unreachable model) doesn't abort the rest of the scan.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Successfully ran the scan"),
        @ApiResponse(responseCode = "400", description = "Invalid input"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  public ResponseEntity<IssueScanResponse> detectIssues(@RequestBody IssueScanRequest request) {
    IssueScanResponse response = issueDetectionService.scan(request);
    return ResponseEntity.ok(response);
  }
}
