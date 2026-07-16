package io.obsagent.source.injvm;

import io.obsagent.data.ErrorRing;
import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.SlowCallRing;
import io.obsagent.data.model;
import io.obsagent.source.MetricsSource;
import java.time.Duration;
import java.util.List;

public final class InJvmMetricsSource implements MetricsSource {
  private final RequestMetricsRingBuffer metrics;
  private final SlowCallRing slow;
  private final ErrorRing errors;
  public InJvmMetricsSource(RequestMetricsRingBuffer m, SlowCallRing s, ErrorRing e) {
    this.metrics = m; this.slow = s; this.errors = e;
  }
  @Override public model.MetricsSnapshot recentMetrics(String service, String route, Duration window) {
    return metrics.snapshot(route, window);
  }
  @Override public List<model.SlowCall> slowCalls(int top) { return slow.recent(top); }
  @Override public List<model.ErrorRecord> recentErrors(int top) { return errors.recent(top); }
}
