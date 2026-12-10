package gr.imsi.athenarc.xtremexpvisapi.domain.observability;

import java.util.Date;
import java.util.List;
import java.util.Map;

public class ReplayResult {
  private String traceId;
  private String observationId;
  private Object originalInput;
  private Object newInput;
  private Object originalOutput;
  private Object newOutput;
  private double diffRatio;
  private String replayModel;
  private Map<String, Object> parameters;
  private List<String> warnings;
  private Date createdAt;

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getObservationId() {
    return observationId;
  }

  public void setObservationId(String observationId) {
    this.observationId = observationId;
  }

  public Object getOriginalInput() {
    return originalInput;
  }

  public void setOriginalInput(Object originalInput) {
    this.originalInput = originalInput;
  }

  public Object getNewInput() {
    return newInput;
  }

  public void setNewInput(Object newInput) {
    this.newInput = newInput;
  }

  public Object getOriginalOutput() {
    return originalOutput;
  }

  public void setOriginalOutput(Object originalOutput) {
    this.originalOutput = originalOutput;
  }

  public Object getNewOutput() {
    return newOutput;
  }

  public void setNewOutput(Object newOutput) {
    this.newOutput = newOutput;
  }

  public double getDiffRatio() {
    return diffRatio;
  }

  public void setDiffRatio(double diffRatio) {
    this.diffRatio = diffRatio;
  }

  public Date getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Date createdAt) {
    this.createdAt = createdAt;
  }

  /** The {@code <provider>/<model>} the replay ran on, which can differ from what the trace recorded. */
  public String getReplayModel() {
    return replayModel;
  }

  public void setReplayModel(String replayModel) {
    this.replayModel = replayModel;
  }

  /** The sampling settings the replay was sent with, under the names the original call used. */
  public Map<String, Object> getParameters() {
    return parameters;
  }

  public void setParameters(Map<String, Object> parameters) {
    this.parameters = parameters;
  }

  /** What couldn't be resent as the original call made it (tool definitions, images...). */
  public List<String> getWarnings() {
    return warnings;
  }

  public void setWarnings(List<String> warnings) {
    this.warnings = warnings;
  }
}
