package io.obsagent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class LlmClientTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void parsesChatResponseWithToolCalls() throws Exception {
    // mock OpenAI endpoint returning a tool_call
    HttpServer s = HttpServer.create(new InetSocketAddress(0), 0);
    s.createContext("/chat/completions", ex -> {
      String body = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"recent_metrics\",\"arguments\":\"{\\\"route\\\":\\\"/x\\\"}\"}}]}}]}";
      ex.getResponseHeaders().add("Content-Type","application/json");
      ex.sendResponseHeaders(200, body.length());
      ex.getResponseBody().write(body.getBytes()); ex.getResponseBody().close();
    });
    s.setExecutor(null); s.start();
    LlmClient c = new LlmClient("http://127.0.0.1:"+s.getAddress().getPort(), "k", "m");
    LlmClient.LlmResponse r = c.chat(List.of(new LlmClient.Msg("user","why slow?")),
        List.of(new LlmClient.ToolSpec("recent_metrics","desc", M.createObjectNode())));
    assertThat(r.content()).isNull();
    assertThat(r.toolCalls()).hasSize(1);
    assertThat(r.toolCalls().get(0).name()).isEqualTo("recent_metrics");
    assertThat(r.toolCalls().get(0).arguments().path("route").asText()).isEqualTo("/x");
    s.stop(0);
  }

  @Test
  void parsesPlainTextResponse() throws Exception {
    HttpServer s = HttpServer.create(new InetSocketAddress(0), 0);
    s.createContext("/chat/completions", ex -> {
      String body = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"all good\"}}]}";
      ex.getResponseHeaders().add("Content-Type","application/json");
      ex.sendResponseHeaders(200, body.length());
      ex.getResponseBody().write(body.getBytes()); ex.getResponseBody().close();
    });
    s.setExecutor(null); s.start();
    LlmClient c = new LlmClient("http://127.0.0.1:"+s.getAddress().getPort(), "k", "m");
    LlmClient.LlmResponse r = c.chat(List.of(new LlmClient.Msg("user","hi")), List.of());
    assertThat(r.content()).isEqualTo("all good");
    assertThat(r.toolCalls()).isEmpty();
    s.stop(0);
  }

  @Test
  void msgWithToolCallIdSerializesToolCallId() {
    LlmClient.Msg toolResultMsg = new LlmClient.Msg("tool", "result content", "call_123", "get_answer");
    var json = toolResultMsg.toJson();
    assertThat(json.path("role").asText()).isEqualTo("tool");
    assertThat(json.path("content").asText()).isEqualTo("result content");
    assertThat(json.path("tool_call_id").asText()).isEqualTo("call_123");
    assertThat(json.path("name").asText()).isEqualTo("get_answer");
  }

  @Test
  void msgWithoutToolCallIdDoesNotIncludeIt() {
    LlmClient.Msg userMsg = new LlmClient.Msg("user", "hello");
    var json = userMsg.toJson();
    assertThat(json.path("role").asText()).isEqualTo("user");
    assertThat(json.path("content").asText()).isEqualTo("hello");
    assertThat(json.has("tool_call_id")).isFalse();
    assertThat(json.has("name")).isFalse();
  }
}
