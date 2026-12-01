package gr.imsi.athenarc.xtremexpvisapi.domain.queryv2;

import lombok.Data;

@Data
public class HistogramResponse {
  private String column;
  private double min;
  private double max;
  private int buckets;
  private long totalCount;
  private long nullCount;
  // Stringified JSON array of { bucket, bin_lo, bin_hi, count }
  private String data;
}
