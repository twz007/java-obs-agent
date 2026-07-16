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
}
