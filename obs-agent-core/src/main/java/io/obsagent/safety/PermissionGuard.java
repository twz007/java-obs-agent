package io.obsagent.safety;
import java.util.Set;

public final class PermissionGuard {
  private static final Set<String> INSTRUMENTING = Set.of("watch_method", "trace_request");
  private final boolean instrumentationEnabled;
  public PermissionGuard(boolean enabled) { this.instrumentationEnabled = enabled; }
  public Decision allow(String toolName) {
    if (!INSTRUMENTING.contains(toolName)) return new Decision(true, null);
    if (!instrumentationEnabled) return new Decision(false, "instrumentation disabled (enableInstrumentation=false)");
    return new Decision(true, null);
  }
  public record Decision(boolean allowed, String reason) {}
}
