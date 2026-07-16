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
class EndToEndSmokeTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentAttachedToRealJvmExposesMetricsOverMcp() throws Exception {
    // Use the same JDK running the test for the subprocess
    String javaExe = System.getProperty("java.home") + "/bin/java.exe";
    // Use absolute path for the jar (test runs in obs-agent-core directory)
    String jarPath = new File("build/libs/obs-agent-core-0.1.0-all.jar").getAbsolutePath();
    Process app = new ProcessBuilder(javaExe,
        "-javaagent:" + jarPath + "=port=9911,token=tok",
        "-cp", System.getProperty("java.class.path"),
        "io.obsagent.sample.SampleApp").inheritIO().start();
    try {
      Thread.sleep(3000); // wait for jetty + agent
      // hit the servlet a few times
      HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
      for (int i = 0; i < 3; i++)
        c.send(HttpRequest.newBuilder(URI.create("http://localhost:8899/order/slow")).build(),
            HttpResponse.BodyHandlers.ofString());
      Thread.sleep(300);
      // query MCP
      ObjectNode args = M.createObjectNode().put("route", "/order/slow");
      ObjectNode call = M.createObjectNode().put("name", "recent_metrics");
      call.set("arguments", args);
      ObjectNode req = M.createObjectNode().put("jsonrpc","2.0").put("id",1).put("method","tools/call");
      req.set("params", call);
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:9911/mcp"))
          .header("Content-Type","application/json").header("Authorization","Bearer tok")
          .POST(HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req)))
          .build(), HttpResponse.BodyHandlers.ofString());
      JsonNode result = M.readTree(r.body()).path("result");
      assertThat(result.toString()).contains("/order/slow");
    } finally { app.destroyForcibly(); }
  }
}
