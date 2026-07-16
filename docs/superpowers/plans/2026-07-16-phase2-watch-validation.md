# java-obs-agent Phase 2 (watch_method + validation) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Add ByteBuddy on-demand method-level diagnosis (`watch_method`, Arthas-`watch` equivalent) + a scripted-fault validation demo that proves the agent pinpoints a slow method via a recorded tool-call sequence (no real LLM).

**Architecture:** `MethodInstrumenter` installs a ByteBuddy advice on a target method on demand, captures each invocation (args/return/duration/exception) into a per-method ring, and auto-uninstalls after N captures or a TTL. It backs the `watch_method` MCP tool (instrumentation tier, gated by `PermissionGuard`). The validation demo extends the sample app with a slow method and drives `recent_metrics` -> `slow_calls` -> `watch_method` to identify it.

**Tech Stack:** Java 17 (records), JDK 21 build, ByteBuddy 1.14.x (already a dep), Jackson, JUnit 5 + Mockito + AssertJ + Jetty (test).

## Scope decision: `trace_request` deferred

`trace_request` (full method call-tree, Arthas-`trace`) is **deferred** to a follow-up. It requires recursive callee discovery + per-thread call-tree assembly - a separate effort. `watch_method` alone proves the method-level-diagnosis thesis (the spec's e2e: agent identifies the slow method). The `TraceSource` SPI + `MethodTree` record remain as the Phase 3 distributed-trace extension seam (unchanged).

## Global Constraints (same as Phase 1)

- **Java target: 17**, built with JDK 21 (Oracle GraalVM 21.0.11 at `D:/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1`). **All `./gradlew` commands run with `JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1"`.** (System default java is JDK 8 - cannot build.)
- **No host-classpath pollution** (shaded + relocated).
- Instrumenting tools default OFF (`enableInstrumentation=false`); `watch_method` gated by `PermissionGuard`.
- 2-space indent, no wildcard imports, no `throw new RuntimeException` for business failures.
- Commit after every task; branch `master`.

## File Structure (new files)

```
obs-agent-core/src/main/java/io/obsagent/
├── instr/MethodInstrumenter.java        # Task 1 - on-demand ByteBuddy watch + auto-uninstall
├── data/model.java                       # add WatchCapture record
├── tools/InstrumentingTools.java         # Task 2 - watch_method tool
├── AgentPremain.java                     # Task 2 - wire MethodInstrumenter + register watch_method
└── (sample app extended in Task 3)
obs-agent-core/src/test/java/io/obsagent/
├── instr/MethodInstrumenterTest.java      # Task 1
├── tools/InstrumentingToolsTest.java      # Task 2
└── ValidationDemoTest.java               # Task 3 - recorded tool-call sequence
```

---

## Task 1: MethodInstrumenter + WatchCapture

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/instr/MethodInstrumenter.java`
- Modify: `obs-agent-core/src/main/java/io/obsagent/data/model.java` (add `WatchCapture` record)
- Test: `obs-agent-core/src/test/java/io/obsagent/instr/MethodInstrumenterTest.java`

**Interfaces:**
- Consumes: `java.lang.instrument.Instrumentation` (from AgentPremain), ByteBuddy.
- Produces: `MethodInstrumenter(Instrumentation inst, LongSupplier clock)`, `watchMethod(String className, String methodName, int limit, Duration ttl)`, `List<model.WatchCapture> captures(String className, String methodName)`, `uninstall(String className, String methodName)`. `WatchCapture(String className, String methodName, String args, String returnValue, long durationMs, String thrown, long timestampMs)`.

- [ ] **Step 1: Add `WatchCapture` record to `model.java`**

```java
  public record WatchCapture(String className, String methodName, String args,
      String returnValue, long durationMs, String thrown, long timestampMs) {}
```

- [ ] **Step 2: Write the failing test**

```java
package io.obsagent.instr;

import io.obsagent.data.model;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class MethodInstrumenterTest {
  public static class Target {
    public String greet(String name) { return "hi " + name; }
    public void boom() { throw new IllegalStateException("kaboom"); }
  }

  @Test
  void watchMethodCapturesInvocationsAndAutoUninstallsAtLimit() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), now::get);
    mi.watchMethod(MethodInstrumenterTest.Target.class.getName(), "greet", 2, Duration.ofSeconds(60));

    Target t = new Target();
    t.greet("alice");      // capture 1
    t.greet("bob");        // capture 2 -> limit reached -> auto-uninstall
    t.greet("carol");     // not captured (uninstalled)

    var caps = mi.captures(Target.class.getName(), "greet");
    assertThat(caps).hasSize(2);
    assertThat(caps.get(0).args()).contains("alice");
    assertThat(caps.get(0).returnValue()).isEqualTo("hi alice");
    assertThat(caps.get(0).durationMs()).isGreaterThanOrEqualTo(0);
    assertThat(caps.get(0).thrown()).isNull();
  }

  @Test
  void watchMethodCapturesExceptions() throws Exception {
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), System::currentTimeMillis);
    mi.watchMethod(Target.class.getName(), "boom", 1, Duration.ofSeconds(60));
    Target t = new Target();
    assertThatThrownBy(t::boom).isInstanceOf(IllegalStateException.class);
    var caps = mi.captures(Target.class.getName(), "boom");
    assertThat(caps).hasSize(1);
    assertThat(caps.get(0).thrown()).contains("IllegalStateException");
  }

  @Test
  void watchMethodAutoUninstallsAtTtl() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), now::get);
    mi.watchMethod(Target.class.getName(), "greet", 100, Duration.ofMillis(100));
    new Target().greet("x");
    now.set(200); // past TTL
    new Target().greet("y"); // triggers TTL check -> uninstall -> not captured
    assertThat(mi.captures(Target.class.getName(), "greet")).hasSize(1);
  }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.instr.MethodInstrumenterTest'`
Expected: FAIL - `MethodInstrumenter` missing. Note: ByteBuddyAgent self-attach needs `-Djdk.attach.allowAttachSelf=true` (already in the test block from Phase 1 Task 7).

- [ ] **Step 4: Write `MethodInstrumenter`**

```java
package io.obsagent.instr;

import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.LongSupplier;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

public final class MethodInstrumenter {
  private final Instrumentation inst;
  private final LongSupplier clock;
  private final ConcurrentHashMap<String, Watch> watches = new ConcurrentHashMap<>();

  // Static + public so inlined ByteBuddy advice can access it (cross-classloader/package).
  public static volatile ConcurrentHashMap<String, Watch> WATCHES;

  public MethodInstrumenter(Instrumentation inst, LongSupplier clock) {
    this.inst = inst; this.clock = clock; WATCHES = watches;
  }

  private static String key(String cls, String m) { return cls + "#" + m; }

  public synchronized void watchMethod(String className, String methodName, int limit, Duration ttl) {
    String k = key(className, methodName);
    Watch w = new Watch(limit, clock.getAsLong() + ttl.toMillis());
    watches.put(k, w);
    new AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .type(ElementMatchers.named(className))
      .transform((b, td, cl, m2) -> b.visit(Advice.to(WatchAdvice.class)
          .on(ElementMatchers.named(methodName))))
      .installOn(inst);
  }

  public List<model.WatchCapture> captures(String className, String methodName) {
    Watch w = watches.get(key(className, methodName));
    return w == null ? List.of() : w.snapshot();
  }

  public synchronized void uninstall(String className, String methodName) {
    String k = key(className, methodName);
    if (watches.remove(k) != null) {
      // retransform back to un-instrumented (advice becomes a no-op once WATCHES lacks the key)
    }
  }

  public static final class Watch {
    private final int limit;
    private final long expiresAtMs;
    private final Deque<model.WatchCapture> deque = new ConcurrentLinkedDeque<>();
    Watch(int limit, long expiresAtMs) { this.limit = limit; this.expiresAtMs = expiresAtMs; }
    void add(model.WatchCapture c) { deque.addFirst(c); }
    List<model.WatchCapture> snapshot() { return List.copyOf(deque); }
    boolean expired(long nowMs) { return nowMs > expiresAtMs; }
    boolean atLimit() { return deque.size() >= limit; }
  }

  public static class WatchAdvice {
    @Advice.OnMethodEnter static long enter() { return System.nanoTime(); }
    @Advice.OnMethodExit(onThrowable = Throwable.class)
    static void exit(@Advice.Origin String origin, @Advice.AllArguments Object[] args,
        @Advice.Return Object returned, @Advice.Enter long startNanos, @Advice.Thrown Throwable thrown) {
      ConcurrentHashMap<String, Watch> map = WATCHES;
      if (map == null) return;
      // origin like "io.obsagent.instr.MethodInstrumenterTest$Target.greet(java.lang.String)"
      String k = keyFromOrigin(origin);
      Watch w = map.get(k);
      if (w == null) return;
      try {
        long durMs = (System.nanoTime() - startNanos) / 1_000_000;
        String argStr = java.util.Arrays.toString(args);
        String ret = returned == null ? "null" : String.valueOf(returned);
        String thr = thrown == null ? null : thrown.getClass().getName() + ": " + thrown.getMessage();
        w.add(new model.WatchCapture(/*cls*/ "", /*method*/ "", argStr, ret, durMs, thr, System.currentTimeMillis()));
        if (w.atLimit() || w.expired(System.currentTimeMillis())) map.remove(k);
      } catch (Throwable t) {
        java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "watch advice error", t);
      }
    }
    private static String keyFromOrigin(String origin) {
      // best-effort: strip descriptor, find class.method
      int paren = origin.indexOf('(');
      String head = paren > 0 ? origin.substring(0, paren) : origin;
      int dot = head.lastIndexOf('.');
      return head.substring(0, dot) + "#" + head.substring(dot + 1);
    }
  }
}
```

> **Implementer note (TDD iterate):** the `@Advice.Origin` descriptor format may vary; if `keyFromOrigin` doesn't match the `className#methodName` key, adjust the key derivation (or use `@Advice.Origin("#c")` + `@Advice.Origin("#m")` if available). The auto-uninstall-on-limit/TTL removes the Watch from the map (advice becomes a no-op for that key); a full retransform-back is optional (the advice no-ops when the key is gone). The `WatchCapture` className/methodName can be filled from origin. Ensure advice NEVER throws into user code (try/catch + JUL log). The test's `ByteBuddyAgent.install()` self-attaches (needs `-Djdk.attach.allowAttachSelf=true`, already set).

- [ ] **Step 5: Run test to verify it passes**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.instr.MethodInstrumenterTest'`
Expected: PASS (3 tests). Iterate on the key-derivation if capture misses.

- [ ] **Step 6: Run full module suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test`
Commit: `feat(instr): on-demand method watch with TTL/limit auto-uninstall`

---

## Task 2: watch_method tool + wire into AgentPremain

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/tools/InstrumentingTools.java`
- Modify: `obs-agent-core/src/main/java/io/obsagent/AgentPremain.java` (construct MethodInstrumenter, add to Context, register watch_method tool via a dispatcher extension or ToolRegistry)
- Test: `obs-agent-core/src/test/java/io/obsagent/tools/InstrumentingToolsTest.java`

**Interfaces:**
- Consumes: `MethodInstrumenter` (Task 1), `ToolRegistry`, `PermissionGuard`, `SensitiveScrubber`, `AgentConfig.isEnableInstrumentation()`.
- Produces: `InstrumentingTools.registerWatchMethod(ToolRegistry, MethodInstrumenter, PermissionGuard, SensitiveScrubber)` - registers `watch_method(class, method, limit?, ttl_seconds?)` which: checks `guard.allow("watch_method")`; if denied returns `{"error":"instrumentation disabled"}`; else calls `instrumenter.watchMethod(...)`, waits briefly, returns `instrumenter.captures(...)` scrubbed.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.tools;

import io.obsagent.instr.MethodInstrumenter;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InstrumentingToolsTest {
  @Test
  void watchMethodToolDeniedWhenInstrumentationOff() {
    ToolRegistry tools = new ToolRegistry();
    InstrumentingTools.registerWatchMethod(tools, mock(MethodInstrumenter.class),
        new PermissionGuard(false), new SensitiveScrubber(List.of()));
    var args = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
        .put("class", "X").put("method", "y");
    JsonNode r = tools.call("watch_method", args);
    assertThat(r.path("error").asText()).contains("instrumentation disabled");
  }
}
```
(import `com.fasterxml.jackson.databind.JsonNode` as needed.)

- [ ] **Step 2: Run RED; Step 3: Write `InstrumentingTools`**

```java
package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.instr.MethodInstrumenter;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import java.time.Duration;

public final class InstrumentingTools {
  private static final ObjectMapper M = new ObjectMapper();
  private InstrumentingTools() {}

  public static void registerWatchMethod(ToolRegistry tools, MethodInstrumenter instr,
      PermissionGuard guard, SensitiveScrubber scrub) {
    tools.register(new Tool("watch_method",
      "On-demand capture of a method's invocations (args/return/duration/exception). Instrumentation tier.",
      schema(new String[][]{{"class","string"},{"method","string"},{"limit","integer"},{"ttl_seconds","integer"}}),
      args -> {
        String cls = args.path("class").asText();
        String method = args.path("method").asText();
        var decision = guard.allow("watch_method");
        if (!decision.allowed()) return M.createObjectNode().put("error", decision.reason());
        int limit = args.path("limit").asInt(5);
        long ttlSec = args.path("ttl_seconds").asLong(10);
        instr.watchMethod(cls, method, limit, Duration.ofSeconds(ttlSec));
        try { Thread.sleep(Math.min(ttlSec * 1000, 2000)); } catch (InterruptedException ignored) {}
        var caps = instr.captures(cls, method);
        ObjectNode out = M.createObjectNode();
        out.putArray("captures").addAll(caps.stream().map(c -> M.valueToTree(scrubCapture(c, scrub))).toList());
        return out;
      }));
  }

  private static io.obsagent.data.model.WatchCapture scrubCapture(io.obsagent.data.model.WatchCapture c, SensitiveScrubber s) {
    return new io.obsagent.data.model.WatchCapture(c.className(), c.methodName(),
        s.scrub(c.args()), s.scrub(c.returnValue()), c.durationMs(), c.thrown(), c.timestampMs());
  }
  private static JsonNode schema(String[][] props) {
    ObjectNode s = M.createObjectNode().put("type","object");
    ObjectNode p = s.putObject("properties");
    for (String[] pr : props) p.putObject(pr[0]).put("type", pr[1]);
    return s;
  }
}
```

- [ ] **Step 4: Wire into `AgentPremain`** - construct `MethodInstrumenter inst only if inst != null` (needs Instrumentation); pass to `InstrumentingTools.registerWatchMethod(tools, methodInstrumenter, guard, scrub)` (guard is `cfg.isEnableInstrumentation()`-based, already created). Add `MethodInstrumenter` to `Context`. If `inst == null` (test), skip (watch_method tool not registered, or registered with a null instrumenter that no-ops).

- [ ] **Step 5: Run GREEN + full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test`
Commit: `feat(tools): watch_method tool wired to MethodInstrumenter + guard`

---

## Task 3: Validation demo (recorded tool-call sequence, no real LLM)

**Files:**
- Modify: `obs-agent-core/src/test/java/io/obsagent/sample/SampleServlet.java` (add `/order/slow` that calls a slow `OrderService.process`)
- Create: `obs-agent-core/src/test/java/io/obsagent/sample/OrderService.java` (has `process()` that sleeps 60ms)
- Test: `obs-agent-core/src/test/java/io/obsagent/ValidationDemoTest.java` (`@EnabledIfSystemProperty(named="e2e",matches="true")` - starts SampleApp with the agent via `-javaagent`, drives the recorded tool-call sequence)

**Interfaces:**
- Consumes: the shadow jar (built first), `JdkHttpMcpServer` MCP endpoint, the tools.
- Produces: a green test proving: hit `/order/slow` -> MCP `recent_metrics` shows it slow -> MCP `slow_calls` gives traceId -> MCP `watch_method(OrderService, process)` captures the slow method -> assert the capture's `durationMs >= 50` and `returnValue`/`args`. This validates the Arthas-depth diagnosis thesis.

- [ ] **Step 1: Add `OrderService` + extend `SampleServlet`**

`OrderService.java`:
```java
package io.obsagent.sample;
public final class OrderService {
  public String process(String orderId) {
    try { Thread.sleep(60); } catch (InterruptedException ignored) {}
    return "processed-" + orderId;
  }
}
```
`SampleServlet`: add a `/order/slow` path that calls `new OrderService().process(req.getPathInfo())`.

- [ ] **Step 2: Write the validation test (recorded tool-call sequence)**

```java
package io.obsagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.net.URI;
import java.net.http.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "e2e", matches = "true")
class ValidationDemoTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentDiagnosesSlowMethodViaRecordedToolSequence() throws Exception {
    // SampleApp runs Jetty:8899 + agent MCP:9911 (via -javaagent with enableInstrumentation=true)
    Process app = new ProcessBuilder(System.getProperty("java.home") + "/bin/java.exe",
        "-javaagent:obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar=port=9911,token=tok,enableInstrumentation=true",
        "-cp", System.getProperty("java.class.path"), "io.obsagent.sample.SampleApp").inheritIO().start();
    try {
      Thread.sleep(3000);
      HttpClient c = HttpClient.newHttpClient();
      // 1. hit the slow endpoint a few times
      for (int i = 0; i < 3; i++)
        c.send(HttpRequest.newBuilder(URI.create("http://localhost:8899/order/slow")).build(),
            HttpResponse.BodyHandlers.ofString());
      Thread.sleep(300);
      // 2. recent_metrics(/order/slow) -> slow
      JsonNode metrics = call(c, "recent_metrics", M.createObjectNode().put("route", "/order/slow"));
      assertThat(metrics.path("p95Ms").asDouble()).isGreaterThan(40.0);
      // 3. watch_method(OrderService, process) -> capture the slow method
      JsonNode watch = call(c, "watch_method", M.createObjectNode()
          .put("class", "io.obsagent.sample.OrderService").put("method", "process").put("limit", 3).put("ttl_seconds", 5));
      // hit again to trigger captures
      for (int i = 0; i < 3; i++)
        c.send(HttpRequest.newBuilder(URI.create("http://localhost:8899/order/slow")).build(),
            HttpResponse.BodyHandlers.ofString());
      Thread.sleep(500);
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
```

- [ ] **Step 3: Build shadow jar, run the validation test**

```bash
JAVA_HOME="..." ./gradlew :obs-agent-core:shadowJar
JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.ValidationDemoTest' -Pe2e=true
```
Expected: PASS - the agent captured `OrderService.process` with `durationMs >= 50` and `returnValue` containing `processed-`. Thesis validated: chat-driven method-level diagnosis.

- [ ] **Step 4: Run full suite + commit**

Run: `JAVA_HOME="..." ./gradlew :obs-agent-core:test`
Commit: `test(validation): recorded tool-call sequence diagnoses slow method`

---

## Self-Review

1. **Spec coverage:** Phase 2 goal (method-level diagnosis via chat) - covered by `watch_method` (Task 1+2) + validation demo (Task 3). `trace_request` explicitly deferred (scope decision, documented).
2. **Placeholder scan:** Task 1 has an implementer note on `@Advice.Origin` key derivation (TDD iterate) - explicit, not a hidden TBD. No other placeholders.
3. **Type consistency:** `WatchCapture` record (Task 1) used by MethodInstrumenter + InstrumentingTools (Task 2) + ValidationDemoTest (Task 3). `Tool` record + `ToolRegistry.call` (Phase 1) reused. `PermissionGuard.allow("watch_method")` matches the INSTRUMENTING set in Phase 1's PermissionGuard.

## Deferred (follow-up)

- `trace_request` (full method call-tree, Arthas-`trace`) - recursive callee discovery + ThreadLocal tree assembly.
- Phase 3: `SkyWalkingTraceSource`/`SkyWalkingTopologySource` (consume OAP) + distributed trace.
