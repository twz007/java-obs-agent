package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
public interface TraceSource {
  model.MethodTree traceRequest(String traceId, Duration window);
  default boolean supportsDistributed() { return false; }
  default model.MethodTree distributedTrace(String traceId) {
    throw new UnsupportedOperationException("distributed trace source not configured");
  }
}
