package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.ThreadSnapshotService;
import java.time.Duration;

public final class ReadOnlyTools {
  private static final ObjectMapper M = new ObjectMapper();
  private ReadOnlyTools() {}

  public static void registerAll(ToolRegistry r, SourceRegistry reg, ThreadSnapshotService threads) {
    r.register(new Tool("recent_metrics",
      "Recent request metrics for a route (in-JVM ring buffer).",
      schema(new String[]{"route","string"}, new String[]{"window_seconds","integer"}),
      args -> {
        if (reg.metrics() == null) return M.createObjectNode().put("error","metrics source not configured");
        String route = args.path("route").asText(null);
        long w = args.path("window_seconds").asLong(60);
        var s = reg.metrics().recentMetrics(null, route, Duration.ofSeconds(w));
        return toJson(s);
      }));
    r.register(new Tool("slow_calls", "Slowest recent calls.",
      schema(new String[]{"top","integer"}),
      args -> {
        if (reg.metrics() == null) return M.createObjectNode().put("error","metrics source not configured");
        return reg.metrics().slowCalls(args.path("top").asInt(10)).stream()
          .map(ReadOnlyTools::toJson).collect(jsonArray());
      }));
    r.register(new Tool("recent_errors", "Recent error requests.",
      schema(new String[]{"top","integer"}),
      args -> {
        if (reg.metrics() == null) return M.createObjectNode().put("error","metrics source not configured");
        return reg.metrics().recentErrors(args.path("top").asInt(10)).stream()
          .map(ReadOnlyTools::toJson).collect(jsonArray());
      }));
    r.register(new Tool("search_logs", "Search in-JVM captured logs.",
      schema(new String[]{"query","string"}, new String[]{"level","string"}, new String[]{"traceId","string"}),
      args -> reg.log() == null ? M.createObjectNode().put("error","no log source")
        : reg.log().searchLogs(args.path("query").asText(null), args.path("level").asText(null),
            args.path("traceId").asText(null), args.path("limit").asInt(50)).stream()
              .map(ReadOnlyTools::toJson).collect(jsonArray())));
    r.register(new Tool("thread_dump", "Top threads by CPU + deadlocks.",
      schema(new String[]{"top","integer"}),
      args -> {
        ObjectNode o = M.createObjectNode();
        var arr = o.putArray("threads");
        threads.topByCpu(args.path("top").asInt(10)).forEach(t -> arr.add(M.valueToTree(t)));
        o.set("deadlocks", M.valueToTree(threads.deadlocks()));
        return o;
      }));
    r.register(new Tool("get_routes", "Known routes with current health.",
      schema(),
      args -> {
        if (reg.topology() == null) return M.createObjectNode().put("error","topology source not configured");
        return M.valueToTree(reg.topology().knownRoutes());
      }));
  }

  private static JsonNode schema(String[]... props) {
    ObjectNode s = M.createObjectNode().put("type","object");
    ObjectNode p = s.putObject("properties");
    for (String[] pr : props) p.putObject(pr[0]).put("type", pr[1]);
    return s;
  }
  private static JsonNode toJson(Object o) { return M.valueToTree(o); }
  private static java.util.stream.Collector<JsonNode, ?, JsonNode> jsonArray() {
    return java.util.stream.Collectors.collectingAndThen(
      java.util.stream.Collectors.toList(),
      list -> {
        com.fasterxml.jackson.databind.node.ArrayNode arr = M.createArrayNode();
        list.forEach(arr::add);
        return arr;
      });
  }
}
