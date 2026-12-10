package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import gr.imsi.athenarc.xtremexpvisapi.domain.observability.IssueScanTraceInput;
import gr.imsi.athenarc.xtremexpvisapi.domain.observability.IssueScanTraceInput.FailedStep;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IssueDetectionServiceTest {

  private static IssueScanTraceInput trace(List<FailedStep> errors) {
    IssueScanTraceInput t = new IssueScanTraceInput();
    t.setTraceId("t1");
    t.setQuestion("What is the capital of France?");
    t.setAnswer("Paris.");
    t.setErrors(errors);
    return t;
  }

  @Test
  void promptWithoutErrorsIsJustQuestionAndAnswer() {
    assertEquals(
        "Question/Input:\nWhat is the capital of France?\n\nAnswer/Output:\nParis.",
        IssueDetectionService.buildUserPrompt(trace(null)));
  }

  @Test
  void failedStepsAreListedAsFacts() {
    String prompt =
        IssueDetectionService.buildUserPrompt(
            trace(List.of(new FailedStep("search_web", "TOOL", "HTTP 503:\n  upstream timeout"))));

    assertTrue(prompt.endsWith("\n\nFailed steps:\n- search_web (TOOL): HTTP 503: upstream timeout"), prompt);
  }

  @Test
  void aRetryStormIsCappedAndLongMessagesTruncated() {
    List<FailedStep> errors = new ArrayList<>();
    for (int i = 0; i < 25; i++) {
      errors.add(new FailedStep("retry_" + i, "SPAN", "x".repeat(1000)));
    }
    String prompt = IssueDetectionService.buildUserPrompt(trace(errors));

    assertTrue(prompt.contains("- retry_9 (SPAN)"));
    assertFalse(prompt.contains("retry_10 "));
    assertTrue(prompt.endsWith("- ... and 15 more"));
    assertFalse(prompt.contains("x".repeat(301)));
  }
}
