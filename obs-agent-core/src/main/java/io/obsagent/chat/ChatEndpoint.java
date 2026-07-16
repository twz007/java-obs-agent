package io.obsagent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.tools.Tool;
import io.obsagent.tools.ToolRegistry;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import java.util.ArrayList;
import java.util.List;

public final class ChatEndpoint {
  private static final ObjectMapper M = new ObjectMapper();
  private static final int MAX_ITER = 8;
  private final LlmClient llm;
  private final ToolRegistry tools;
  private final PermissionGuard guard;
  private final SensitiveScrubber scrub;
  private final String systemPrompt;

  public ChatEndpoint(LlmClient llm, ToolRegistry tools, PermissionGuard guard, SensitiveScrubber scrub, String systemPrompt) {
    this.llm = llm; this.tools = tools; this.guard = guard; this.scrub = scrub; this.systemPrompt = systemPrompt;
  }

  public JsonNode handle(JsonNode body) {
    String userMsg = body.path("message").asText();
    List<LlmClient.Msg> messages = new ArrayList<>();
    messages.add(new LlmClient.Msg("system", systemPrompt));
    messages.add(new LlmClient.Msg("user", userMsg));
    List<LlmClient.ToolSpec> specs = buildSpecs();
    ArrayNode toolCallLog = M.createArrayNode();
    StringBuilder answer = new StringBuilder();
    try {
      for (int i = 0; i < MAX_ITER; i++) {
        LlmClient.LlmResponse r = llm.chat(messages, specs);
        if (r.content() != null) answer.append(r.content());
        if (r.toolCalls().isEmpty()) break;
        // append assistant message with tool_calls, then execute + append tool results
        messages.add(new LlmClient.Msg("assistant", r.content()));
        for (LlmClient.ToolCall tc : r.toolCalls()) {
          toolCallLog.addObject().put("name", tc.name()).set("arguments", tc.arguments());
          JsonNode result;
          if (!guard.allow(tc.name()).allowed()) result = M.createObjectNode().put("error","tool not allowed");
          else { result = tools.call(tc.name(), tc.arguments()); result = scrub.scrubJson(result); }
          messages.add(toolResultMsg(tc.id(), tc.name(), M.writeValueAsString(result)));
        }
      }
    } catch (Exception e) {
      answer.append("\n[error: ").append(e.getMessage()).append("]");
    }
    ObjectNode out = M.createObjectNode().put("answer", answer.toString());
    out.set("toolCalls", toolCallLog);
    return out;
  }

  private List<LlmClient.ToolSpec> buildSpecs() {
    List<LlmClient.ToolSpec> specs = new ArrayList<>();
    for (Tool t : tools.list()) specs.add(new LlmClient.ToolSpec(t.name(), t.description(), t.inputSchema()));
    return specs;
  }
  private static LlmClient.Msg toolResultMsg(String toolCallId, String name, String content) {
    return new LlmClient.Msg("tool", content, toolCallId, name);
  }
}
