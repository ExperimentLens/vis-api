package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Runs trace attributions in the background, one at a time (a local model answers one call at a
 * time anyway), so a run survives the page moving to another trace. A second start for a trace that
 * is already queued or running joins that run. Finished results are written to disk and reused
 * while the trace's request is unchanged, so a restart doesn't throw away minutes of model calls.
 */
@Service
public class TraceAttributionJobs {

  private static final Logger LOG = LoggerFactory.getLogger(TraceAttributionJobs.class);
  /** Seconds per model call before any run has finished: about a 7B model on a laptop. */
  private static final double DEFAULT_SECONDS_PER_CALL = 7.0;
  /** How much a finished run moves the per-call estimate. */
  private static final double ESTIMATE_WEIGHT = 0.3;

  public enum State { none, queued, running, done, failed }

  /** One run; fields change as it moves through the queue. */
  static final class Job {
    final String traceId;
    final String key;
    final long order;
    final int documents;
    final int expectedCalls;
    volatile State state = State.queued;
    volatile Instant startedAt;
    volatile Instant finishedAt;
    volatile JsonNode result;
    volatile String message;

    Job(String traceId, String key, long order, int documents, int expectedCalls) {
      this.traceId = traceId;
      this.key = key;
      this.order = order;
      this.documents = documents;
      this.expectedCalls = expectedCalls;
    }
  }

  private final TraceAttributionService attribution;
  private final Path directory;
  private final ObjectMapper mapper = new ObjectMapper();
  private final Map<String, Job> jobs = new ConcurrentHashMap<>();
  private final AtomicLong sequence = new AtomicLong();
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "trace-attribution");
        t.setDaemon(true);
        return t;
      });
  private volatile double secondsPerCall = DEFAULT_SECONDS_PER_CALL;

  public TraceAttributionJobs(
      TraceAttributionService attribution,
      @Value("${app.trace-attribution.directory:${user.home}/.experimentlens/trace-attributions}") String directory) {
    this.attribution = attribution;
    this.directory = Path.of(directory);
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }

  /**
   * Starts a run unless one is queued or running, or a stored result matches the trace's current
   * request (pass rerun to ignore it). Throws IllegalArgumentException when the trace can't be attributed.
   */
  public Map<String, Object> start(String traceId, boolean rerun) {
    TraceAttributionService.Prepared prepared = attribution.prepare(traceId);
    String key = prepared.key();

    synchronized (this) {
      Job current = jobs.get(traceId);
      if (current != null && (current.state == State.queued || current.state == State.running)) {
        return view(current);
      }
      if (!rerun) {
        if (current != null && current.state == State.done && current.key.equals(key)) {
          return view(current);
        }
        Job stored = load(traceId);
        if (stored != null && stored.key.equals(key)) {
          jobs.put(traceId, stored);
          return view(stored);
        }
      }

      Job job = new Job(traceId, key, sequence.incrementAndGet(), prepared.documents(), prepared.expectedCalls());
      jobs.put(traceId, job);
      executor.submit(() -> run(job, prepared));
      LOG.info("Queued attribution for trace {} ({} documents, ~{} model calls)", traceId, job.documents, job.expectedCalls);
      return view(job);
    }
  }

  /** The trace's run or stored result; state "none" when there is neither. */
  public Map<String, Object> get(String traceId) {
    Job job = jobs.get(traceId);
    if (job == null) {
      job = load(traceId);
      if (job != null) {
        jobs.putIfAbsent(traceId, job);
      }
    }
    if (job == null) {
      Map<String, Object> none = new LinkedHashMap<>();
      none.put("traceId", traceId);
      none.put("state", State.none);
      return none;
    }
    return view(job);
  }

  private void run(Job job, TraceAttributionService.Prepared prepared) {
    job.startedAt = Instant.now();
    job.state = State.running;
    try {
      ObjectNode result = attribution.run(prepared);
      job.result = result;
      job.finishedAt = Instant.now();
      double seconds = Duration.between(job.startedAt, job.finishedAt).toMillis() / 1000.0;
      secondsPerCall = (1 - ESTIMATE_WEIGHT) * secondsPerCall + ESTIMATE_WEIGHT * seconds / job.expectedCalls;
      // Stored before it reads as done, so a restart right after still finds it.
      save(job);
      job.state = State.done;
      LOG.info("Attribution for trace {} took {}s", job.traceId, Math.round(seconds));
    } catch (StatusRuntimeException e) {
      fail(job, failureMessage(e));
    } catch (Exception e) {
      LOG.warn("Attribution for trace {} failed", job.traceId, e);
      fail(job, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }
  }

  private void fail(Job job, String message) {
    job.message = message;
    job.finishedAt = Instant.now();
    job.state = State.failed;
  }

  static String failureMessage(StatusRuntimeException e) {
    return e.getStatus().getCode() == Status.Code.UNAVAILABLE
        ? "The explainability service isn't running (it listens on port 50051)."
        : "The explainability service failed: " + e.getStatus().getDescription();
  }

  private Map<String, Object> view(Job job) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("traceId", job.traceId);
    v.put("state", job.state);
    v.put("documents", job.documents);
    v.put("expectedCalls", job.expectedCalls);
    v.put("estimatedSeconds", Math.round(job.expectedCalls * secondsPerCall));
    if (job.state == State.queued) {
      v.put("ahead", queuedAhead(job));
    }
    if (job.startedAt != null) {
      Instant end = job.finishedAt != null ? job.finishedAt : Instant.now();
      v.put("elapsedSeconds", Duration.between(job.startedAt, end).toSeconds());
    }
    if (job.result != null) {
      v.put("result", job.result);
    }
    if (job.message != null) {
      v.put("message", job.message);
    }
    return v;
  }

  /** Runs that go before this one: the running one, and queued ones submitted earlier. */
  private long queuedAhead(Job job) {
    return jobs.values().stream()
        .filter(j -> j.state == State.running || (j.state == State.queued && j.order < job.order))
        .count();
  }

  private Path file(String traceId) {
    String safe = traceId.replaceAll("[^A-Za-z0-9_-]", "_");
    return directory.resolve(safe + ".json");
  }

  private void save(Job job) {
    try {
      Files.createDirectories(directory);
      ObjectNode stored = mapper.createObjectNode();
      stored.put("traceId", job.traceId);
      stored.put("key", job.key);
      stored.put("documents", job.documents);
      stored.put("expectedCalls", job.expectedCalls);
      stored.put("seconds", Duration.between(job.startedAt, job.finishedAt).toSeconds());
      stored.set("result", job.result);
      Files.writeString(file(job.traceId), mapper.writeValueAsString(stored), StandardCharsets.UTF_8);
    } catch (IOException e) {
      LOG.warn("Couldn't store the attribution for trace {}", job.traceId, e);
    }
  }

  /** A stored result as a finished job, or null if there is none or it can't be read. */
  private Job load(String traceId) {
    Path path = file(traceId);
    if (!Files.isRegularFile(path)) {
      return null;
    }
    try {
      JsonNode stored = mapper.readTree(Files.readString(path, StandardCharsets.UTF_8));
      if (!traceId.equals(stored.path("traceId").asText())) {
        return null;
      }
      Job job =
          new Job(traceId, stored.path("key").asText(), 0, stored.path("documents").asInt(), stored.path("expectedCalls").asInt());
      Instant finished = Files.getLastModifiedTime(path).toInstant();
      job.startedAt = finished.minusSeconds(stored.path("seconds").asLong());
      job.finishedAt = finished;
      job.result = stored.get("result");
      job.state = State.done;
      return job;
    } catch (IOException e) {
      LOG.warn("Couldn't read the stored attribution for trace {}", traceId, e);
      return null;
    }
  }
}
