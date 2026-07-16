package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
import java.util.List;
public interface MetricsSource {
  model.MetricsSnapshot recentMetrics(String service, String route, Duration window);
  List<model.SlowCall> slowCalls(int top);
  List<model.ErrorRecord> recentErrors(int top);
}
