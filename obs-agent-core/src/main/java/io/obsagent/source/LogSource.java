package io.obsagent.source;
import io.obsagent.data.model;
import java.util.List;
public interface LogSource {
  List<model.LogEvent> searchLogs(String query, String level, String traceId, int limit);
}
