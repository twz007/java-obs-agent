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

  @Test
  void echoesStringIdBack() throws Exception {
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (method, params) -> M.createObjectNode().put("ok", true));
    server.start();
    try {
      HttpClient c = HttpClient.newHttpClient();
      ObjectNode req = M.createObjectNode().put("jsonrpc", "2.0").put("id", "abc").put("method", "test");
      req.set("params", M.createObjectNode());
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/mcp"))
          .header("Content-Type", "application/json").header("Authorization", "Bearer tok")
          .POST(HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req)))
          .build(), HttpResponse.BodyHandlers.ofString());
      JsonNode resp = M.readTree(r.body());
      assertThat(resp.path("id").isTextual()).isTrue();
      assertThat(resp.path("id").asText()).isEqualTo("abc");
    } finally { server.stop(); }
  }

  @Test
  void malformedJsonReturns200WithErrorEnvelope() throws Exception {
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (m, p) -> M.createObjectNode());
    server.start();
    try {
      HttpClient c = HttpClient.newHttpClient();
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/mcp"))
          .header("Content-Type", "application/json").header("Authorization", "Bearer tok")
          .POST(HttpRequest.BodyPublishers.ofString("this is not json"))
          .build(), HttpResponse.BodyHandlers.ofString());
      assertThat(r.statusCode()).isEqualTo(200);
      JsonNode resp = M.readTree(r.body());
      assertThat(resp.has("error")).isTrue();
      assertThat(resp.path("error").path("code").asInt()).isEqualTo(-32603);
    } finally { server.stop(); }
  }

  @Test
  void getChatServesHtmlUiWithTokenEmbedded() throws Exception {
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (m, p) -> M.createObjectNode());
    server.setChatHandler(j -> M.createObjectNode().put("answer", "ok"));
    server.start();
    try {
      HttpClient c = HttpClient.newHttpClient();
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/chat"))
          .header("Authorization", "Bearer tok").GET().build(), HttpResponse.BodyHandlers.ofString());
      assertThat(r.statusCode()).isEqualTo(200);
      assertThat(r.headers().firstValue("Content-Type").orElse("")).contains("text/html");
      assertThat(r.body()).contains("obs-agent chat");
      assertThat(r.body()).contains("\"tok\""); // token embedded for the browser fetch
    } finally { server.stop(); }
  }

  @Test
  void getChatAcceptsTokenQueryParamForBrowser() throws Exception {
    JdkHttpMcpServer server = new JdkHttpMcpServer(0, "tok", (m, p) -> M.createObjectNode());
    server.setChatHandler(j -> M.createObjectNode().put("answer", "ok"));
    server.start();
    try {
      HttpClient c = HttpClient.newHttpClient();
      HttpResponse<String> ok = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/chat?token=tok"))
          .GET().build(), HttpResponse.BodyHandlers.ofString());
      assertThat(ok.statusCode()).isEqualTo(200);
      assertThat(ok.body()).contains("obs-agent chat");
      HttpResponse<String> bad = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/chat?token=wrong"))
          .GET().build(), HttpResponse.BodyHandlers.ofString());
      assertThat(bad.statusCode()).isEqualTo(401);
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
