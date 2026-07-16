package io.obsagent.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.obsagent.tools.ToolRegistry;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.ArrayList;
import static org.assertj.core.api.Assertions.assertThat;

class ChatEndpointTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentLoopExecutesToolCallsAndReturnsAnswer() throws Exception {
    ToolRegistry tools = new ToolRegistry();
    tools.register(new io.obsagent.tools.Tool("get_answer","desc", M.createObjectNode(),
        args -> M.createObjectNode().put("value","42")));
    // stub LLM: round 1 -> tool_call get_answer; round 2 -> final text "answer is 42"
    java.util.concurrent.atomic.AtomicInteger round = new java.util.concurrent.atomic.AtomicInteger();
    LlmClient stub = new LlmClient("x","k","m") {
      @Override public LlmResponse chat(List<Msg> messages, List<ToolSpec> ts) {
        if (round.getAndIncrement() == 0) return new LlmResponse(null, List.of(new ToolCall("1","get_answer", M.createObjectNode())));
        return new LlmResponse("answer is 42", List.of());
      }
    };
    ChatEndpoint ep = new ChatEndpoint(stub, tools, new PermissionGuard(false), new SensitiveScrubber(List.of()),
        "You are an observability assistant.");
    var result = ep.handle(M.createObjectNode().put("message","what is the answer?"));
    assertThat(result.path("answer").asText()).isEqualTo("answer is 42");
    assertThat(result.path("toolCalls").size()).isEqualTo(1);
  }
}
