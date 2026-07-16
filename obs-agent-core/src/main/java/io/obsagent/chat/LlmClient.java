package io.obsagent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

public class LlmClient {
  private static final ObjectMapper M = new ObjectMapper();
  private final String baseUrl, apiKey, model;
  private final HttpClient http = HttpClient.newHttpClient();

  public LlmClient(String baseUrl, String apiKey, String model) {
    this.baseUrl = baseUrl; this.apiKey = apiKey; this.model = model;
  }

  public record Msg(String role, String content, String toolCallId, String name) {
    public Msg(String role, String content) { this(role, content, null, null); }
    public ObjectNode toJson() {
      ObjectNode o = M.createObjectNode().put("role", role);
      if (content!=null) o.put("content", content);
      if (toolCallId!=null) o.put("tool_call_id", toolCallId);
      if (name!=null) o.put("name", name);
      return o;
    }
  }
  public record ToolSpec(String name, String description, JsonNode parameters) {}
  public record ToolCall(String id, String name, JsonNode arguments) {}
  public record LlmResponse(String content, List<ToolCall> toolCalls) {}

  public LlmResponse chat(List<Msg> messages, List<ToolSpec> tools) throws Exception {
    ObjectNode req = M.createObjectNode().put("model", model).put("stream", false);
    ArrayNode msgs = req.putArray("messages"); for (Msg m : messages) msgs.add(m.toJson());
    if (!tools.isEmpty()) {
      ArrayNode ts = req.putArray("tools");
      for (ToolSpec t : tools) {
        ObjectNode f = ts.addObject().put("type","function").putObject("function");
        f.put("name", t.name()).put("description", t.description()).set("parameters", t.parameters());
      }
    }
    HttpRequest hr = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
        .header("Content-Type","application/json").header("Authorization","Bearer " + apiKey)
        .POST(HttpRequest.BodyPublishers.ofString(M.writeValueAsString(req))).build();
    HttpResponse<String> resp = http.send(hr, HttpResponse.BodyHandlers.ofString());
    if (resp.statusCode() != 200) throw new RuntimeException("LLM HTTP " + resp.statusCode() + ": " + resp.body());
    JsonNode choice = M.readTree(resp.body()).path("choices").path(0).path("message");
    String content = choice.path("content").isNull() ? null : choice.path("content").asText();
    java.util.List<ToolCall> calls = new java.util.ArrayList<>();
    for (JsonNode tc : choice.path("tool_calls")) {
      JsonNode fn = tc.path("function");
      JsonNode args = fn.has("arguments") ? M.readTree(fn.path("arguments").asText("{}")) : M.createObjectNode();
      calls.add(new ToolCall(tc.path("id").asText(), fn.path("name").asText(), args));
    }
    return new LlmResponse(content, calls);
  }
}
