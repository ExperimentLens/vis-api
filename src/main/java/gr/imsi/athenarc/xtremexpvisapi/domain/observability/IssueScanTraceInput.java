package gr.imsi.athenarc.xtremexpvisapi.domain.observability;

import java.util.List;

/** One trace's condensed input/output, as sent from the frontend for a local-LLM issue scan. */
public class IssueScanTraceInput {
  private String traceId;
  private String question;
  private String answer;
  // Steps the instrumentation recorded as failed (level ERROR or a status message): facts, not
  // something the judge has to guess from the answer text.
  private List<FailedStep> errors;

  /** A span that failed, as the trace recorded it. */
  public static class FailedStep {
    private String name;
    private String type;
    private String message;

    public FailedStep() {}

    public FailedStep(String name, String type, String message) {
      this.name = name;
      this.type = type;
      this.message = message;
    }

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    public String getType() {
      return type;
    }

    public void setType(String type) {
      this.type = type;
    }

    public String getMessage() {
      return message;
    }

    public void setMessage(String message) {
      this.message = message;
    }
  }

  public List<FailedStep> getErrors() {
    return errors;
  }

  public void setErrors(List<FailedStep> errors) {
    this.errors = errors;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getQuestion() {
    return question;
  }

  public void setQuestion(String question) {
    this.question = question;
  }

  public String getAnswer() {
    return answer;
  }

  public void setAnswer(String answer) {
    this.answer = answer;
  }
}
