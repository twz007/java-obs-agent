# java-obs-agent: Built-in Chat + trace_request Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Add two deferred features: (1) a built-in chat endpoint (the agent self-hosts an LLM chat with tool-calling, BYO API key - no external MCP client needed); (2) `trace_request` - a full method call-tree capture (Arthas `trace` equivalent) via ByteBuddy + a ThreadLocal call stack.

**Architecture:**
- **Chat:** `LlmClient` (OpenAI-compatible `/chat/completions`, JDK `HttpClient`, non-streaming, with tool-calling) + `ChatEndpoint` (`POST /chat`, runs the LLM<->tools agent loop) registered on the same `JdkHttpMcpServer` HTTP server. Gated by `cfg.isChatEnabled()` (only if `chat.apiKey` set); else MCP-only (unchanged).
- **trace_request:** `MethodTracer` instruments all methods of classes matching a pattern, builds a per-thread call tree via a `ThreadLocal` stack (entry push / exit pop + assemble), auto-uninstalls after N trees or TTL. Backs the `trace_request` MCP tool (instrumentation tier, gated by `PermissionGuard`).

**Tech Stack:** Java 17, JDK 21 build, ByteBuddy 1.14.x, Jackson (shaded), JDK `java.net.http.HttpClient` (no new deps - critical for classpath isolation), JUnit 5 + Mockito + AssertJ + Jetty (test).

## Global Constraints (same as Phase 1/2)

- **Java target: 17**, built with JDK 21 (Oracle GraalVM 21.0.11 at `D:/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1`). **All `./gradlew` run with `JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1"`.** (System default java is JDK 8.)
- **No host-classpath pollution** (shaded ByteBuddy/Jackson; slf4j compileOnly uses host's). **No new dependencies** - chat uses JDK `HttpClient`; trace uses ByteBuddy (already a dep). Do NOT add OkHttp/Netty/etc.
- Instrumenting tools default OFF (`enableInstrumentation=false`); `trace_request` gated by `PermissionGuard`.
- Chat gated by `chat.apiKey` (only enabled if configured; else MCP-only).
- 2-space indent, no wildcard imports, no `throw new RuntimeException` for business failures, advice never throws into user code (try/catch + JUL).
- Commit after every task; branch `master`.

## Scope decisions

- **Chat is non-streaming** (POST `/chat/completions` with `stream=false`, returns the full final answer after the tool-calling loop). Live token-streaming is a follow-up - non-streaming is robust and avoids fragile SSE parsing of OpenAI tool-call deltas.
- **trace_request is pattern-based, not traceId-based**: `trace_request(class_pattern, ttl_seconds, limit)` instruments all methods of classes whose name matches `class_pattern` (regex) and captures the call tree of top-level invocations within that scope. (traceId-based would require the host to set MDC traceId - currently it doesn't; pattern-based is universally useful. A `traceId` filter can be added later.) "Complete" = within the matched class scope; cross-class calls appear when both caller+callee classes match the pattern.
- **Plan 3 (SkyWalking distributed trace) NOT in scope** per user.

## File Structure (new files)

```
obs-agent-core/src/main/java/io/obsagent/
├── chat/LlmClient.java            # Task 1 - OpenAI-compatible chat completions + tool-calling
├── chat/ChatEndpoint.java         # Task 2 - /chat agent loop (LLM <-> ToolRegistry)
├── instr/MethodTracer.java        # Task 3 - ByteBuddy call-tree tracer
├── tools/InstrumentingTools.java  # Task 4 - add trace_request tool (extend existing)
├── mcp/JdkHttpMcpServer.java      # Task 2 - add /chat context routing
└── AgentPremain.java              # Task 2/4 - wire ChatEndpoint + MethodTracer
```

---

## Task 1: LlmClient (OpenAI-compatible, tool-calling)

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/chat/LlmClient.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/chat/LlmClientTest.java`

**Interfaces:**
- Consumes: JDK `java.net.http.HttpClient`, Jackson.
- Produces: `LlmClient(String baseUrl, String apiKey, String model)`, `LlmResponse chat(List<Msg> messages, List<ToolSpec> tools)` where `LlmResponse` has `String content` + `List<ToolCall> toolCalls` (each `ToolCall` = `String id, String name, JsonNode arguments`). `Msg` = `String role, String content` (+ `tool_call_id`/`name` for tool results). `ToolSpec` = `String name, String description, JsonNode parameters`.

- [ ] **Step 1: Write the failing test** (uses a local mock HTTP server returning canned OpenAI responses)

```java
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
    assertThat(r.content).isNull();
    assertThat(r.toolCalls).hasSize(1);
    assertThat(r.toolCalls.get(0).name).isEqualTo("recent_metrics");
    assertThat(r.toolCalls.get(0).arguments.path("route").asText()).isEqualTo("/x");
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
    assertThat(r.content).isEqualTo("all good");
    assertThat(r.toolCalls).isEmpty();
    s.stop(0);
  }
}
```

- [ ] **Step 2: Run RED; Step 3: Write `LlmClient`**

```java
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

public final class LlmClient {
  private static final ObjectMapper M = new ObjectMapper();
  private final String baseUrl, apiKey, model;
  private final HttpClient http = HttpClient.newHttpClient();

  public LlmClient(String baseUrl, String apiKey, String model) {
    this.baseUrl = baseUrl; this.apiKey = apiKey; this.model = model;
  }

  public record Msg(String role, String content) {
    public ObjectNode toJson() { ObjectNode o = M.createObjectNode().put("role", role); if (content!=null) o.put("content", content); return o; }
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
```

- [ ] **Step 4: Run GREEN + full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.chat.LlmClientTest'`, then `:obs-agent-core:test`.
Commit: `feat(chat): OpenAI-compatible LlmClient with tool-calling`

---

## Task 2: ChatEndpoint + agent loop + wire

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/chat/ChatEndpoint.java`
- Modify: `obs-agent-core/src/main/java/io/obsagent/mcp/JdkHttpMcpServer.java` (add `/chat` context routing)
- Modify: `obs-agent-core/src/main/java/io/obsagent/AgentPremain.java` (construct ChatEndpoint if chatEnabled, register `/chat`)
- Test: `obs-agent-core/src/test/java/io/obsagent/chat/ChatEndpointTest.java`

**Interfaces:**
- Consumes: `LlmClient` (Task 1), `ToolRegistry`, `PermissionGuard`, `SensitiveScrubber`, `AgentConfig` (chat fields).
- Produces: `ChatEndpoint(LlmClient, ToolRegistry, guard, scrub, systemPrompt)`. Handles `POST /chat` body `{"message":"..."}` -> runs the agent loop (LLM calls tools via `ToolRegistry.call`, results scrubbed, fed back) up to N iterations -> returns `{"answer":"...","toolCalls":[...]}`. `JdkHttpMcpServer` gains an optional `setChatHandler(BiFunction<JsonNode,JsonNode>)` and routes `/chat` (with token auth) to it.

- [ ] **Step 1: Write the failing test** (mock LlmClient via a stub `Function` returning canned LlmResponse)

```java
package io.obsagent.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.obsagent.tools.ToolRegistry;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ChatEndpointTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentLoopExecutesToolCallsAndReturnsAnswer() throws Exception {
    ToolRegistry tools = new ToolRegistry();
    tools.register(new io.obsagent.tools.Tool("get_answer","d", M.createObjectNode(),
        args -> M.createObjectNode().put("value","42")));
    // stub LLM: round 1 -> tool_call get_answer; round 2 -> final text "answer is 42"
    java.util.concurrent.atomic.AtomicInteger round = new java.util.concurrent.atomic.AtomicInteger();
    LlmClient stub = new LlmClient("x","k","m") {
      @Override public LlmResponse chat(java.util.List<Msg> messages, java.util.List<ToolSpec> ts) throws Exception {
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
```

- [ ] **Step 2: Run RED; Step 3: Write `ChatEndpoint`**

```java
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
        if (r.content != null) answer.append(r.content);
        if (r.toolCalls.isEmpty()) break;
        // append assistant message with tool_calls, then execute + append tool results
        messages.add(new LlmClient.Msg("assistant", r.content));
        for (LlmClient.ToolCall tc : r.toolCalls) {
          toolCallLog.addObject().put("name", tc.name).set("arguments", tc.arguments);
          JsonNode result;
          if (!guard.allow(tc.name).allowed()) result = M.createObjectNode().put("error","tool not allowed");
          else { result = tools.call(tc.name, tc.arguments); result = scrub.scrubJson(result); }
          messages.add(toolResultMsg(tc.id, M.writeValueAsString(result)));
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
  private static LlmClient.Msg toolResultMsg(String toolCallId, String content) {
    // Msg only carries role+content in the minimal Msg; for tool results we need role=tool + tool_call_id.
    // (See implementer note: extend Msg to carry tool_call_id if the LLM requires it.)
    LlmClient.Msg m = new LlmClient.Msg("tool", content);
    return m;
  }
}
```

> **Implementer note (iterate via TDD):** OpenAI requires tool-result messages to have `role:"tool"`, `tool_call_id`, and `content`. The minimal `Msg(role,content)` above doesn't carry `tool_call_id`. Extend `LlmClient.Msg` to include an optional `toolCallId` field and emit it in `toJson()` when present (and `name` for the tool). The stub-based test uses a stubbed `LlmClient` so it passes regardless, but real OpenAI/GLM endpoints require `tool_call_id` - extend `Msg` accordingly and assert in a test that `toJson()` includes `tool_call_id` when set.

- [ ] **Step 4: Wire into `JdkHttpMcpServer` + `AgentPremain`**
  - `JdkHttpMcpServer`: add `private BiFunction<JsonNode,JsonNode> chatHandler;` + `setChatHandler(...)`. In `handle()`, route `ex.getRequestURI().getPath()` starting with `/chat` to the chat handler (after token auth), returning its result as JSON. Keep `/mcp` as-is.
  - `AgentPremain.buildAndStart`: if `cfg.isChatEnabled()`, construct `LlmClient(cfg.getChatBaseUrl(), cfg.getChatApiKey(), cfg.getChatModel())` + `ChatEndpoint(...)`, and call `server.setChatHandler(ep::handle)`. If not enabled, skip (MCP-only).

- [ ] **Step 5: Run GREEN + full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test`. Commit: `feat(chat): ChatEndpoint agent loop + /chat endpoint (gated by chat.apiKey)`

---

## Task 3: MethodTracer (ByteBuddy call-tree)

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/instr/MethodTracer.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/instr/MethodTracerTest.java`

**Interfaces:**
- Consumes: `Instrumentation`, ByteBuddy, `model.MethodTree` (exists).
- Produces: `MethodTracer(Instrumentation inst, LongSupplier clock)`, `traceMethods(String classPatternRegex, long ttlMs, int limit)`, `List<model.MethodTree> captures()`, `uninstall()`. Captures `limit` top-level invocation call-trees within `ttlMs`; auto-uninstalls.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.instr;

import io.obsagent.data.model;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class MethodTracerTest {
  public static class Service {
    public void outer() { inner(); leaf(); }
    public void inner() { leaf(); }
    public void leaf() { /* fast */ }
  }

  @Test
  void capturesCallTreeWithChildrenAndDurations() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodTracer t = new MethodTracer(ByteBuddyAgent.install(), now::get);
    t.traceMethods(MethodTracerTest.Service.class.getName(), 60_000L, 5);
    new Service().outer();
    List<model.MethodTree> trees = t.captures();
    t.uninstall();
    assertThat(trees).hasSize(1);
    model.MethodTree root = trees.get(0);
    assertThat(root.methodName()).isEqualTo("outer");
    assertThat(root.children()).hasSize(2);      // inner + leaf
    assertThat(root.children().get(0).methodName()).isEqualTo("inner");
    assertThat(root.children().get(0).children()).hasSize(1);  // inner -> leaf
  }
}
```

- [ ] **Step 2: Run RED; Step 3: Write `MethodTracer`**

```java
package io.obsagent.instr;

import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

public final class MethodTracer {
  private final Instrumentation inst;
  private final LongSupplier clock;
  // Static + public so inlined advice can access it.
  public static volatile TraceState STATE;

  public MethodTracer(Instrumentation inst, LongSupplier clock) { this.inst = inst; this.clock = clock; }

  public synchronized void traceMethods(String classPatternRegex, long ttlMs, int limit) {
    TraceState st = new TraceState(clock.getAsLong() + ttlMs, limit);
    STATE = st;
    new AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .type(ElementMatchers.nameMatches(classPatternRegex))
      .transform((b, td, cl, m) -> b.visit(Advice.to(TraceAdvice.class).on(ElementMatchers.isMethod().and(ElementMatchers.isVirtual()))))
      .installOn(inst);
  }

  public List<model.MethodTree> captures() { return STATE == null ? List.of() : STATE.captures(); }
  public synchronized void uninstall() { STATE = null; /* advice no-ops when STATE null */ }

  public static final class TraceState {
    final long expiresAtMs; final int limit;
    final AtomicInteger count = new AtomicInteger();
    final ConcurrentLinkedDeque<model.MethodTree> trees = new ConcurrentLinkedDeque<>();
    TraceState(long expiresAtMs, int limit) { this.expiresAtMs = expiresAtMs; this.limit = limit; }
    List<model.MethodTree> captures() { return new ArrayList<>(trees); }
  }

  // Per-thread frame: building tree node.
  static final class Frame {
    final String cls, method; final long startNanos; final List<model.MethodTree> children = new ArrayList<>();
    Frame(String c, String m, long s) { cls=c; method=m; startNanos=s; }
  }
  static final ThreadLocal<Deque<Frame>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

  public static class TraceAdvice {
    @Advice.OnMethodEnter static Frame enter(@Advice.Origin("#t") String origin) {
      TraceState st = STATE; if (st == null) return null;
      try {
        int paren = origin.indexOf('('); String head = paren>0?origin.substring(0,paren):origin;
        int dot = head.lastIndexOf('.'); String cls = head.substring(0,dot), m = head.substring(dot+1);
        Frame f = new Frame(cls, m, System.nanoTime());
        STACK.get().push(f); return f;
      } catch (Throwable t) { return null; }
    }
    @Advice.OnMethodExit static void exit(@Advice.Enter Frame f) {
      if (f == null) return;
      try {
        Deque<Frame> stack = STACK.get();
        stack.pop(); // this frame
        long durMs = (System.nanoTime() - f.startNanos) / 1_000_000;
        model.MethodTree node = new model.MethodTree(f.cls, f.method, durMs, f.children);
        if (stack.isEmpty()) {
          // top-level invocation done -> capture if under limit + not expired
          TraceState st = STATE;
          if (st != null && st.count.getAndIncrement() < st.limit && System.currentTimeMillis() < st.expiresAtMs) st.trees.add(node);
        } else {
          stack.peek().children.add(node);  // child of caller
        }
      } catch (Throwable t) { java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING,"trace advice error",t); }
    }
  }
}
```

> **Implementer note (iterate via TDD):** `@Advice.Origin("#t")` yields the fully-qualified method descriptor (e.g. `pkg.Service.outer()`). Adjust parsing if the format differs. The advice uses a `ThreadLocal` stack + builds `model.MethodTree` (immutable record) on exit - children are accumulated in the mutable `Frame`, then the record is built at exit. Instrumenting virtual methods only (`isVirtual`) avoids constructors/static. The test self-attaches via `ByteBuddyAgent.install()` (needs `-Djdk.attach.allowAttachSelf=true`, already set). Verify the tree structure matches the test (outer -> [inner -> [leaf], leaf]). If children are empty, the origin-parse or stack logic is wrong - iterate.

- [ ] **Step 4: Run GREEN + full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.instr.MethodTracerTest'`, then `:obs-agent-core:test`.
Commit: `feat(instr): MethodTracer - ByteBuddy call-tree with ThreadLocal stack`

---

## Task 4: trace_request tool + wire

**Files:**
- Modify: `obs-agent-core/src/main/java/io/obsagent/tools/InstrumentingTools.java` (add `registerTraceRequest`)
- Modify: `obs-agent-core/src/main/java/io/obsagent/AgentPremain.java` (construct MethodTracer, register trace_request)
- Test: extend `obs-agent-core/src/test/java/io/obsagent/tools/InstrumentingToolsTest.java`

**Interfaces:**
- Consumes: `MethodTracer` (Task 3), `ToolRegistry`, `PermissionGuard`, `SensitiveScrubber`.
- Produces: `InstrumentingTools.registerTraceRequest(tools, tracer, guard, scrub)` - registers `trace_request(class_pattern, ttl_seconds, limit)` which: checks `guard.allow("trace_request")`; calls `tracer.traceMethods(pattern, ttl, limit)`; waits; returns `tracer.captures()` (MethodTree[], serialized + scrubbed).

- [ ] **Step 1: Write the failing test** (guard-denies when instrumentation off - same pattern as watch_method)

```java
@Test
void traceRequestDeniedWhenInstrumentationOff() {
  ToolRegistry tools = new ToolRegistry();
  InstrumentingTools.registerTraceRequest(tools, null, new PermissionGuard(false), new SensitiveScrubber(List.of()));
  var args = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("class_pattern","X").put("ttl_seconds",5);
  JsonNode r = tools.call("trace_request", args);
  assertThat(r.path("error").asText()).contains("instrumentation disabled");
}
```
(import `JsonNode` etc. as needed.)

- [ ] **Step 2: Run RED; Step 3: Add `registerTraceRequest` to `InstrumentingTools`**

```java
public static void registerTraceRequest(ToolRegistry tools, MethodTracer tracer,
    PermissionGuard guard, SensitiveScrubber scrub) {
  tools.register(new Tool("trace_request",
    "Capture a method call tree (Arthas-trace) for classes matching a pattern. Instrumentation tier.",
    schema(new String[][]{{"class_pattern","string"},{"ttl_seconds","integer"},{"limit","integer"}}),
    args -> {
      var decision = guard.allow("trace_request");
      if (!decision.allowed()) return M.createObjectNode().put("error", decision.reason());
      String pattern = args.path("class_pattern").asText();
      long ttlSec = args.path("ttl_seconds").asLong(5);
      int limit = args.path("limit").asInt(3);
      tracer.traceMethods(pattern, ttlSec*1000, limit);
      try { Thread.sleep(Math.min(ttlSec*1000, 3000)); } catch (InterruptedException ignored) {}
      var caps = tracer.captures();
      ObjectNode out = M.createObjectNode();
      out.putArray("trees").addAll(caps.stream().map(c -> M.valueToTree(scrubTree(c, scrub))).toList());
      return out;
    }));
}
private static io.obsagent.data.model.MethodTree scrubTree(io.obsagent.data.model.MethodTree t, SensitiveScrubber s) {
  List<io.obsagent.data.model.MethodTree> kids = t.children().stream().map(c -> scrubTree(c, s)).toList();
  return new io.obsagent.data.model.MethodTree(t.className(), t.methodName(), t.durationMs(), kids);
}
```

- [ ] **Step 4: Wire into `AgentPremain`** - construct `MethodTracer` (when `inst != null`, alongside `MethodInstrumenter`); call `InstrumentingTools.registerTraceRequest(tools, methodTracer, guard, scrub)`. Add MethodTracer to Context.

- [ ] **Step 5: Run GREEN + full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test`. Commit: `feat(tools): trace_request tool wired to MethodTracer`

---

## Self-Review

1. **Spec coverage:** Built-in chat (Tasks 1-2) + trace_request call-tree (Tasks 3-4). Plan 3 (SkyWalking) explicitly out of scope.
2. **Placeholder scan:** Task 2 + Task 3 have implementer notes (Msg.tool_call_id extension; @Advice.Origin parse) - explicit, not hidden TBDs.
3. **Type consistency:** `LlmClient.Msg/ToolSpec/ToolCall/LlmResponse` (Task 1) used by ChatEndpoint (Task 2). `MethodTracer` + `model.MethodTree` (Task 3) used by trace_request tool (Task 4). `Tool`/`ToolRegistry` (Phase 1) reused. `PermissionGuard.allow("trace_request")` - ensure "trace_request" is in the INSTRUMENTING set in PermissionGuard (currently `watch_method`,`trace_request` - verify trace_request is present; if not, add it).
4. **Constraint check:** No new deps (HttpClient + ByteBuddy); chat gated by chatEnabled; trace gated by guard; advice never throws.

## Pre-flight (controller to verify before dispatching Task 4)
- Confirm `PermissionGuard`'s INSTRUMENTING set includes `"trace_request"` (it should, from Phase 1 - verify; if it only has `watch_method`, add `trace_request`).
