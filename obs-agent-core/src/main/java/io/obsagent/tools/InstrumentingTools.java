package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.instr.MethodInstrumenter;
import io.obsagent.instr.MethodTracer;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import java.time.Duration;
import java.util.List;

public final class InstrumentingTools {
  private static final ObjectMapper M = new ObjectMapper();
  private InstrumentingTools() {}

  public static void registerWatchMethod(ToolRegistry tools, MethodInstrumenter instr,
      PermissionGuard guard, SensitiveScrubber scrub) {
    tools.register(new Tool("watch_method",
      "START capturing a method's invocations (args/return/duration/exception). Returns IMMEDIATELY; the watch stays active for ttl_seconds (default 10). Two-phase: after calling this, GENERATE TRAFFIC (hit the endpoint, or wait for requests), THEN call watch_results to read captures. Instrumentation tier.",
      schema(new String[][]{{"class","string"},{"method","string"},{"limit","integer"},{"ttl_seconds","integer"}}),
      args -> {
        var decision = guard.allow("watch_method");
        if (!decision.allowed()) return M.createObjectNode().put("error", decision.reason());
        String cls = args.path("class").asText();
        String method = args.path("method").asText();
        int limit = args.path("limit").asInt(5);
        long ttlSec = args.path("ttl_seconds").asLong(10);
        instr.watchMethod(cls, method, limit, Duration.ofSeconds(ttlSec));
        return M.createObjectNode().put("status", "watching").put("class", cls).put("method", method)
            .put("ttl_seconds", ttlSec).put("limit", limit)
            .put("hint", "watch active for " + ttlSec + "s. Generate traffic now, then call watch_results.");
      }));
    tools.register(new Tool("watch_results",
      "Read the captures collected by a prior watch_method call (same class+method).",
      schema(new String[][]{{"class","string"},{"method","string"}}),
      args -> {
        String cls = args.path("class").asText();
        String method = args.path("method").asText();
        var caps = instr.captures(cls, method);
        ObjectNode out = M.createObjectNode();
        var arr = out.putArray("captures");
        for (var c : caps) arr.add(M.valueToTree(scrubCapture(c, scrub)));
        return out;
      }));
  }

  public static void registerTraceRequest(ToolRegistry tools, MethodTracer tracer,
      PermissionGuard guard, SensitiveScrubber scrub) {
    tools.register(new Tool("trace_request",
      "START capturing a method call tree (Arthas-trace) for classes whose name matches a regex. Returns IMMEDIATELY; the trace stays active for ttl_seconds (default 10). Two-phase: after calling this, GENERATE TRAFFIC (hit the endpoint, or wait for requests), THEN call trace_results to read the trees. Best with a SPECIFIC class (e.g. the service/controller FQCN) - broad patterns may miss cross-class callees. Instrumentation tier.",
      schema(new String[][]{{"class_pattern","string"},{"ttl_seconds","integer"},{"limit","integer"}}),
      args -> {
        var decision = guard.allow("trace_request");
        if (!decision.allowed()) return M.createObjectNode().put("error", decision.reason());
        String pattern = args.path("class_pattern").asText();
        long ttlSec = args.path("ttl_seconds").asLong(10);
        int limit = args.path("limit").asInt(3);
        tracer.traceMethods(pattern, ttlSec * 1000, limit);
        return M.createObjectNode().put("status", "tracing").put("class_pattern", pattern)
            .put("ttl_seconds", ttlSec).put("limit", limit)
            .put("hint", "trace active for " + ttlSec + "s. Generate traffic now, then call trace_results.");
      }));
    tools.register(new Tool("trace_results",
      "Read the call trees captured by a prior trace_request call.",
      schema(new String[][]{}),
      args -> {
        var caps = tracer.captures();
        ObjectNode out = M.createObjectNode();
        var trees = out.putArray("trees");
        for (var c : caps) trees.add(M.valueToTree(scrubTree(c, scrub)));
        return out;
      }));
  }

  private static io.obsagent.data.model.WatchCapture scrubCapture(io.obsagent.data.model.WatchCapture c, SensitiveScrubber s) {
    return new io.obsagent.data.model.WatchCapture(c.className(), c.methodName(),
        s.scrub(c.args()), s.scrub(c.returnValue()), c.durationMs(), c.thrown(), c.timestampMs());
  }

  private static io.obsagent.data.model.MethodTree scrubTree(io.obsagent.data.model.MethodTree t, SensitiveScrubber s) {
    List<io.obsagent.data.model.MethodTree> kids = t.children().stream().map(c -> scrubTree(c, s)).toList();
    return new io.obsagent.data.model.MethodTree(t.className(), t.methodName(), t.durationMs(), kids);
  }

  private static JsonNode schema(String[][] props) {
    ObjectNode s = M.createObjectNode().put("type","object");
    ObjectNode p = s.putObject("properties");
    for (String[] pr : props) p.putObject(pr[0]).put("type", pr[1]);
    return s;
  }
}
