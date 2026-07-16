package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
import java.util.List;
public interface TopologySource {
  List<model.Route> knownRoutes();
  default boolean supportsServiceTopology() { return false; }
  default model.MethodTree serviceTopology(String operationId, Duration window) {
    throw new UnsupportedOperationException("topology source not configured");
  }
}
