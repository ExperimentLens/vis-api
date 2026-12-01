package gr.imsi.athenarc.xtremexpvisapi.domain.queryv2;

import gr.imsi.athenarc.xtremexpvisapi.domain.queryv2.params.DataSource;
import gr.imsi.athenarc.xtremexpvisapi.domain.queryv2.params.filter.AbstractFilter;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.lang.NonNull;

@Data
@AllArgsConstructor
public class HistogramRequest {
  @NonNull DataSource dataSource;
  @NonNull String column;
  List<AbstractFilter> filters;
  Integer buckets;
  // Optional shared bin edges: when both are set, bins span [min, max] instead of this
  // dataset's own range, so callers can align histograms across several datasets.
  Double min;
  Double max;
}
