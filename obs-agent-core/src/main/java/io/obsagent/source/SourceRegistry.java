package io.obsagent.source;
import java.util.List;
public final class SourceRegistry {
  private final List<MetricsSource> metricsSources;
  private final List<LogSource> logSources;
  private final List<TraceSource> traceSources;
  private final List<TopologySource> topologySources;
  public SourceRegistry(List<MetricsSource> m, List<LogSource> l,
      List<TraceSource> t, List<TopologySource> top) {
    this.metricsSources = m; this.logSources = l;
    this.traceSources = t; this.topologySources = top;
  }
  public boolean hasMetrics() { return !metricsSources.isEmpty(); }
  public boolean hasLog() { return !logSources.isEmpty(); }
  public boolean hasTrace() { return !traceSources.isEmpty(); }
  public boolean hasTopology() { return !topologySources.isEmpty(); }
  public MetricsSource metrics() { return metricsSources.isEmpty() ? null : metricsSources.get(0); }
  public LogSource log() { return logSources.isEmpty() ? null : logSources.get(0); }
  public TraceSource trace() { return traceSources.isEmpty() ? null : traceSources.get(0); }
  public TopologySource topology() { return topologySources.isEmpty() ? null : topologySources.get(0); }
}
