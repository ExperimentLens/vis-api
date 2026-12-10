package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import explainabilityService.ExplanationsRequest;
import io.grpc.Status;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraceAttributionJobsTest {

  /** Prepares a fixed request and counts runs; each run waits for the test to release it. */
  static final class FakeAttribution extends TraceAttributionService {
    final AtomicInteger runs = new AtomicInteger();
    volatile CountDownLatch release = new CountDownLatch(0);
    volatile String question = "q";
    volatile RuntimeException failWith;

    FakeAttribution() {
      super(null, null, null);
    }

    @Override
    public Prepared prepare(String traceId) {
      ExplanationsRequest request = ExplanationsRequest.newBuilder().setRagQuestion(question).build();
      return new Prepared(traceId, request, "ollama/m", 4, "answer", List.of());
    }

    @Override
    public ObjectNode run(Prepared prepared) {
      runs.incrementAndGet();
      try {
        release.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      if (failWith != null) {
        throw failWith;
      }
      return new ObjectMapper().createObjectNode().put("model", prepared.model());
    }
  }

  private static Map<String, Object> waitFor(TraceAttributionJobs jobs, String traceId, TraceAttributionJobs.State state)
      throws InterruptedException {
    for (int i = 0; i < 200; i++) {
      Map<String, Object> view = jobs.get(traceId);
      if (view.get("state") == state) {
        return view;
      }
      Thread.sleep(10);
    }
    throw new AssertionError("never reached " + state + ": " + jobs.get(traceId));
  }

  @Test
  void aSecondStartJoinsTheRunningJob(@TempDir Path dir) throws Exception {
    FakeAttribution fake = new FakeAttribution();
    fake.release = new CountDownLatch(1);
    TraceAttributionJobs jobs = new TraceAttributionJobs(fake, dir.toString());

    jobs.start("t1", false);
    waitFor(jobs, "t1", TraceAttributionJobs.State.running);
    jobs.start("t1", false);
    fake.release.countDown();
    Map<String, Object> done = waitFor(jobs, "t1", TraceAttributionJobs.State.done);

    assertEquals(1, fake.runs.get());
    assertEquals(18, done.get("expectedCalls"));
    assertTrue(done.containsKey("result"));
  }

  @Test
  void aStoredResultSurvivesARestartAndIsReusedUntilRerunOrTheRequestChanges(@TempDir Path dir) throws Exception {
    FakeAttribution fake = new FakeAttribution();
    TraceAttributionJobs first = new TraceAttributionJobs(fake, dir.toString());
    first.start("t1", false);
    waitFor(first, "t1", TraceAttributionJobs.State.done);
    assertTrue(Files.exists(dir.resolve("t1.json")));

    TraceAttributionJobs restarted = new TraceAttributionJobs(fake, dir.toString());
    assertEquals(TraceAttributionJobs.State.done, restarted.get("t1").get("state"));
    assertEquals(TraceAttributionJobs.State.done, restarted.start("t1", false).get("state"));
    assertEquals(1, fake.runs.get());

    restarted.start("t1", true);
    waitFor(restarted, "t1", TraceAttributionJobs.State.done);
    assertEquals(2, fake.runs.get());

    fake.question = "a different prompt";
    restarted.start("t1", false);
    waitFor(restarted, "t1", TraceAttributionJobs.State.done);
    assertEquals(3, fake.runs.get());
  }

  @Test
  void aSecondTraceWaitsItsTurn(@TempDir Path dir) throws Exception {
    FakeAttribution fake = new FakeAttribution();
    fake.release = new CountDownLatch(1);
    TraceAttributionJobs jobs = new TraceAttributionJobs(fake, dir.toString());

    jobs.start("t1", false);
    waitFor(jobs, "t1", TraceAttributionJobs.State.running);
    Map<String, Object> queued = jobs.start("t2", false);

    assertEquals(TraceAttributionJobs.State.queued, queued.get("state"));
    assertEquals(1L, queued.get("ahead"));
    fake.release.countDown();
    waitFor(jobs, "t2", TraceAttributionJobs.State.done);
  }

  @Test
  void aStoppedServiceFailsWithAReadableMessage(@TempDir Path dir) throws Exception {
    FakeAttribution fake = new FakeAttribution();
    fake.failWith = Status.UNAVAILABLE.asRuntimeException();
    TraceAttributionJobs jobs = new TraceAttributionJobs(fake, dir.toString());

    jobs.start("t1", false);
    Map<String, Object> failed = waitFor(jobs, "t1", TraceAttributionJobs.State.failed);

    assertEquals("The explainability service isn't running (it listens on port 50051).", failed.get("message"));
    assertEquals(TraceAttributionJobs.State.none, new TraceAttributionJobs(fake, dir.toString()).get("t1").get("state"));
  }
}
