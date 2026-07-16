package io.obsagent.data;

import java.util.List;

public final class model {
  private model() {}
  public record MetricsSnapshot(String route, long count, long errorCount, double qps,
      double p50Ms, double p95Ms, double p99Ms) {}
  public record SlowCall(String route, long latencyMs, String traceId, long timestampMs) {}
  public record ErrorRecord(String route, String exceptionType, String traceId,
      long timestampMs, String message) {}
  public record Route(String name, long count, double errorRate, double p95Ms) {}
  public record LogEvent(String level, String logger, String message, String traceId,
      long timestampMs) {}
  public record MethodTree(String className, String methodName, long durationMs,
      List<MethodTree> children) {}
  public record WatchCapture(String className, String methodName, String args,
      String returnValue, long durationMs, String thrown, long timestampMs) {}
}
