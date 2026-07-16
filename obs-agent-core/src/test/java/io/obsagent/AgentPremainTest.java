package io.obsagent;

import io.obsagent.data.*;
import io.obsagent.mcp.JdkHttpMcpServer;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

class AgentPremainTest {
  @Test
  void premainWiresContextAndStartsMcpServer() throws Exception {
    AgentPremain.Context ctx = AgentPremain.buildAndStart("port=0,token=tok", null);
    assertThat(ctx.getRegistry().hasMetrics()).isTrue();
    assertThat(ctx.getRegistry().hasLog()).isTrue();        // logback on test cp
    assertThat(ctx.getTools().list().size()).isGreaterThanOrEqualTo(6);
    assertThat(ctx.getMcpServer().port()).isGreaterThan(0);
    ctx.getMcpServer().stop();
  }

  @Test
  void toolsCallReturnsMcpCompliantContentBlocks() throws Exception {
    AgentPremain.Context ctx = AgentPremain.buildAndStart("port=0,token=tok", null);
    try {
      int port = ctx.getMcpServer().port();
      com.fasterxml.jackson.databind.ObjectMapper M = new com.fasterxml.jackson.databind.ObjectMapper();
      com.fasterxml.jackson.databind.node.ObjectNode call = M.createObjectNode().put("name", "get_routes");
      call.set("arguments", M.createObjectNode());
      com.fasterxml.jackson.databind.node.ObjectNode req = M.createObjectNode().put("jsonrpc","2.0").put("id",1).put("method","tools/call");
      req.set("params", call);
      java.net.http.HttpClient c = java.net.http.HttpClient.newHttpClient();
      java.net.http.HttpResponse<String> r = c.send(java.net.http.HttpRequest.newBuilder()
          .uri(java.net.URI.create("http://127.0.0.1:" + port + "/mcp"))
          .header("Content-Type","application/json").header("Authorization","Bearer tok")
          .POST(java.net.http.HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req)))
          .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
      com.fasterxml.jackson.databind.JsonNode result = M.readTree(r.body()).path("result");
      assertThat(result.path("isError").asBoolean()).isFalse();
      assertThat(result.path("content").isArray()).isTrue();
      assertThat(result.path("content").get(0).path("type").asText()).isEqualTo("text");
      assertThat(result.path("content").get(0).path("text").asText()).isNotEmpty();
    } finally { ctx.getMcpServer().stop(); }
  }
}
