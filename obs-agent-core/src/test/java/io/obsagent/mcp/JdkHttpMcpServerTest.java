package io.obsagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import static org.assertj.core.api.Assertions.assertThat;

class JdkHttpMcpServerTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void handlesInitializeAndToolsListWithToken() throws Exception {
    ObjectNode listResult = M.createObjectNode().put("tools", 0);
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (method, params) -> {
      if ("tools/list".equals(method)) return listResult;
      if ("initialize".equals(method)) return M.createObjectNode().put("protocolVersion", "2024-11-05");
      return null;
    });
    server.start();
    int port = server.port();
    try {
      JsonNode init = call(port, "tok", "initialize", M.createObjectNode());
      assertThat(init.path("protocolVersion").asText()).isEqualTo("2024-11-05");
      JsonNode list = call(port, "tok", "tools/list", M.createObjectNode());
      assertThat(list.path("tools").asInt()).isZero();
    } finally { server.stop(); }
  }

  @Test
  void rejectsMissingToken() throws Exception {
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (m, p) -> M.createObjectNode());
    server.start();
    try {
      HttpClient c = HttpClient.newHttpClient();
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/mcp"))
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
          .build(), HttpResponse.BodyHandlers.ofString());
      assertThat(r.statusCode()).isEqualTo(401);
    } finally { server.stop(); }
  }

  private JsonNode call(int port, String token, String method, JsonNode params) throws Exception {
    ObjectNode req = M.createObjectNode().put("jsonrpc", "2.0").put("id", 1).put("method", method);
    req.set("params", params);
    HttpClient c = HttpClient.newHttpClient();
    HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
        .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
        .POST(HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req)))
        .build(), HttpResponse.BodyHandlers.ofString());
    return M.readTree(r.body()).path("result");
  }
}
