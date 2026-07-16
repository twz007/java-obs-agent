package io.obsagent.source.injvm;

import io.obsagent.data.model;
import io.obsagent.source.LogSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class InJvmLogSource implements LogSource {
  private final LogCaptureAppender appender;
  public InJvmLogSource(LogCaptureAppender a) { this.appender = a; }
  @Override public List<model.LogEvent> searchLogs(String query, String level, String traceId, int limit) {
    List<model.LogEvent> out = new ArrayList<>();
    for (model.LogEvent e : appender.snapshot()) {
      if (level != null && !level.equalsIgnoreCase(e.level())) continue;
      if (traceId != null && !traceId.equals(e.traceId())) continue;
      if (query != null && !e.message().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) continue;
      out.add(e);
      if (out.size() >= limit) break;
    }
    return out;
  }
}
