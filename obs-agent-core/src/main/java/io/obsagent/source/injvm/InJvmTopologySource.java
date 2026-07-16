package io.obsagent.source.injvm;

import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.model;
import io.obsagent.source.TopologySource;
import java.util.List;

public final class InJvmTopologySource implements TopologySource {
  private final RequestMetricsRingBuffer metrics;
  public InJvmTopologySource(RequestMetricsRingBuffer m) { this.metrics = m; }
  @Override public List<model.Route> knownRoutes() { return metrics.knownRoutes(); }
}
