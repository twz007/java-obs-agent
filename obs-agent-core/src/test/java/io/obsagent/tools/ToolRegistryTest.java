package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.data.*;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ToolRegistryTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void listsAndCallsReadOnlyTools() {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, System::currentTimeMillis);
    rb.record("/order", 3_000_000L, 200, null);
    SourceRegistry reg = new SourceRegistry(
      List.of(new InJvmMetricsSource(rb, new SlowCallRing(10), new ErrorRing(10))),
      List.of(), List.of(), List.of(new InJvmTopologySource(rb)));
    ToolRegistry tools = new ToolRegistry();
    ReadOnlyTools.registerAll(tools, reg, new ThreadSnapshotService());

    assertThat(tools.list().stream().map(Tool::name)).contains("recent_metrics", "slow_calls", "recent_errors",
        "search_logs", "thread_dump", "get_routes");

    ObjectNode args = M.createObjectNode().put("route", "/order");
    JsonNode res = tools.call("recent_metrics", args);
    assertThat(res.path("count").asInt()).isEqualTo(1);
    JsonNode routes = tools.call("get_routes", M.createObjectNode());
    assertThat(routes.toString()).contains("/order");
  }

  @Test
  void toolsGracefullyDegradeWhenSourcesMissing() {
    SourceRegistry reg = new SourceRegistry(List.of(), List.of(), List.of(), List.of());
    ToolRegistry tools = new ToolRegistry();
    ReadOnlyTools.registerAll(tools, reg, new ThreadSnapshotService());

    // Test recent_metrics
    JsonNode recentMetricsRes = tools.call("recent_metrics", M.createObjectNode());
    assertThat(recentMetricsRes.has("error")).isTrue();

    // Test slow_calls
    JsonNode slowCallsRes = tools.call("slow_calls", M.createObjectNode());
    assertThat(slowCallsRes.has("error")).isTrue();

    // Test recent_errors
    JsonNode recentErrorsRes = tools.call("recent_errors", M.createObjectNode());
    assertThat(recentErrorsRes.has("error")).isTrue();

    // Test get_routes
    JsonNode getRoutesRes = tools.call("get_routes", M.createObjectNode());
    assertThat(getRoutesRes.has("error")).isTrue();

    // Test search_logs (already had null check)
    JsonNode searchLogsRes = tools.call("search_logs", M.createObjectNode());
    assertThat(searchLogsRes.has("error")).isTrue();
  }
}
