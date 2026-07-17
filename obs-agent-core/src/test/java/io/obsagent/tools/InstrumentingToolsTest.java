package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import io.obsagent.instr.MethodInstrumenter;
import io.obsagent.instr.MethodTracer;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InstrumentingToolsTest {
  @Test
  void watchMethodToolDeniedWhenInstrumentationOff() {
    ToolRegistry tools = new ToolRegistry();
    InstrumentingTools.registerWatchMethod(tools, mock(MethodInstrumenter.class),
        new PermissionGuard(false), new SensitiveScrubber(List.of()));
    var args = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
        .put("class", "X").put("method", "y");
    JsonNode r = tools.call("watch_method", args);
    assertThat(r.path("error").asText()).contains("instrumentation disabled");
  }

  @Test
  void traceRequestDeniedWhenInstrumentationOff() {
    ToolRegistry tools = new ToolRegistry();
    InstrumentingTools.registerTraceRequest(tools, null, new PermissionGuard(false), new SensitiveScrubber(List.of()));
    var args = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("class_pattern","X").put("ttl_seconds",5);
    JsonNode r = tools.call("trace_request", args);
    assertThat(r.path("error").asText()).contains("instrumentation disabled");
  }

  @Test
  void traceRequestStartsAndTraceResultsReads() {
    ToolRegistry tools = new ToolRegistry();
    MethodTracer tracer = mock(MethodTracer.class);
    when(tracer.captures()).thenReturn(List.of());
    InstrumentingTools.registerTraceRequest(tools, tracer, new PermissionGuard(true), new SensitiveScrubber(List.of()));
    var args = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("class_pattern","io.x.Y").put("ttl_seconds",5);
    JsonNode start = tools.call("trace_request", args);
    assertThat(start.path("status").asText()).isEqualTo("tracing");
    assertThat(start.path("hint").asText()).contains("trace_results");
    JsonNode res = tools.call("trace_results", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
    assertThat(res.path("trees").isArray()).isTrue();
  }
}
