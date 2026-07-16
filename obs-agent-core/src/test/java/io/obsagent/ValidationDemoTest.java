package io.obsagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.File;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "e2e", matches = "true")
class ValidationDemoTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentDiagnosesSlowMethodViaRecordedToolSequence() throws Exception {
    // SampleApp runs Jetty:8899 + agent MCP:9911 (via -javaagent with enableInstrumentation=true)
    String javaExe = System.getProperty("java.home") + "/bin/java.exe";
    String jarPath = new File("build/libs/obs-agent-core-0.1.0-all.jar").getAbsolutePath();
    Process app = new ProcessBuilder(javaExe,
        "-javaagent:" + jarPath + "=port=9911,token=tok,enableInstrumentation=true",
        "-cp", System.getProperty("java.class.path"), "io.obsagent.sample.SampleApp").inheritIO().start();
    try {
      Thread.sleep(3000);
      HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
      // 1. hit the slow endpoint a few times
      for (int i = 0; i < 3; i++)
        c.send(HttpRequest.newBuilder(URI.create("http://localhost:8899/order/slow")).build(),
            HttpResponse.BodyHandlers.ofString());
      Thread.sleep(300);
      // 2. recent_metrics(/order/slow) -> slow
      JsonNode metrics = call(c, "recent_metrics", M.createObjectNode().put("route", "/order/slow"));
      assertThat(metrics.path("p95Ms").asDouble()).isGreaterThan(40.0);
      // 3. watch_method(OrderService, process) -> capture the slow method
      // Start a thread to hit the endpoint while watch_method is sleeping
      Thread hitThread = new Thread(() -> {
        try {
          for (int i = 0; i < 3; i++) {
            c.send(HttpRequest.newBuilder(URI.create("http://localhost:8899/order/slow")).build(),
                HttpResponse.BodyHandlers.ofString());
          }
        } catch (Exception e) {
          e.printStackTrace();
        }
      });
      hitThread.start();
      // Call watch_method (which will install and sleep for ~2s, during which the hitThread is hitting the endpoint)
      JsonNode watch = call(c, "watch_method", M.createObjectNode()
          .put("class", "io.obsagent.sample.OrderService").put("method", "process").put("limit", 3).put("ttl_seconds", 5));
      hitThread.join();
      Thread.sleep(500);
      // Get the captures (without reinstalling the watch)
      JsonNode caps = call(c, "watch_method", M.createObjectNode()
          .put("class", "io.obsagent.sample.OrderService").put("method", "process"));
      // assert the slow method was captured
      assertThat(caps.path("captures").size()).isGreaterThan(0);
      assertThat(caps.path("captures").get(0).path("durationMs").asLong()).isGreaterThanOrEqualTo(50);
      assertThat(caps.path("captures").get(0).path("returnValue").asText()).contains("processed-");
    } finally { app.destroyForcibly(); }
  }

  private JsonNode call(HttpClient c, String tool, ObjectNode args) throws Exception {
    ObjectNode call = M.createObjectNode().put("name", tool); call.set("arguments", args);
    ObjectNode req = M.createObjectNode().put("jsonrpc","2.0").put("id",1).put("method","tools/call");
    req.set("params", call);
    HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:9911/mcp"))
        .header("Content-Type","application/json").header("Authorization","Bearer tok")
        .POST(HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req)))
        .build(), HttpResponse.BodyHandlers.ofString());
    return M.readTree(r.body()).path("result").path("content");
  }
}
