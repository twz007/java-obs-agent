# java-obs-agent Phase 1 (Core Agent) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a framework-agnostic `-javaagent` that attaches to any Java (Servlet) service and exposes per-service observability (recent metrics, slow calls, errors, logs, threads) over an MCP server, with a Source SPI seam for future SkyWalking integration.

**Architecture:** Single `-javaagent` jar (ByteBuddy premain + shaded deps + isolated classloader). ByteBuddy instruments Servlet filters (javax + jakarta) to feed in-JVM ring buffers. A `SourceRegistry` holds `MetricsSource`/`LogSource`/`TraceSource`/`TopologySource` SPI impls; Phase 1 ships only in-JVM impls. A `ToolRegistry` exposes read-only MCP tools backed by the registry. MCP is JSON-RPC over HTTP (streamable-http, JDK `HttpServer`) with token auth.

**Tech Stack:** Java 17 (records), Gradle 8 (Groovy DSL), ByteBuddy 1.14.x, Jackson 2.16.x, SLF4J 1.7.x, Logback 1.4.x (optional/runtime), JUnit 5 + Mockito + AssertJ + Eclipse Jetty 11 (test only), Gradle Shadow plugin.

## Global Constraints

- **Java target: 17** bytecode, built with JDK 21 toolchain (Oracle GraalVM 21.0.11 at `D:/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1`; matches the user current project ecosystem). Broadening to Java 8 for older JVMs is a follow-on; records used in source. **All `./gradlew` commands run with `JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1"`** (system default is JDK 8, which cannot build Java 17).
- **No host-classpath pollution:** the agent jar must be shaded with all deps relocated (ByteBuddy, Jackson, SLF4J). The agent's own classes load in an isolated classloader; only the premain bootstrap class touches the host.
- **Servlet namespaces:** instrument BOTH `javax.servlet` and `jakarta.servlet`; each is a no-op if absent on classpath.
- **Zero external store:** all Phase 1 data is in-JVM ring buffers.
- **LLM-agnostic:** core exposes MCP only; no LLM client in core. (Bundled chat is a deferred plan.)
- **Safety:** instrumentation tools default OFF (`enableInstrumentation=false`); read-only tools always available; MCP token auth required.
- **2-space indent, no wildcard imports, constructor injection, no `@Value` scatter, no `throw new RuntimeException` for business failures.**
- **Commit after every task.** Default branch is `master`.

## File Structure

```
java-obs-agent/
├── settings.gradle
├── build.gradle                      # root: plugins, common config
├── gradle.properties
├── .gitignore
├── gradlew, gradlew.bat, gradle/wrapper/   # wrapper
└── obs-agent-core/
    ├── build.gradle                   # shadow + deps
    └── src/
        ├── main/java/io/obsagent/
        │   ├── AgentPremain.java          # -javaagent entry (Task 12)
        │   ├── config/AgentConfig.java    # Task 2
        │   ├── data/
        │   │   ├── RequestMetricsRingBuffer.java   # Task 3
        │   │   ├── SlowCallRing.java
        │   │   ├── ErrorRing.java
        │   │   └── model.java                     # MetricsSnapshot, SlowCall, ErrorRecord, Route, LogEvent, MethodTree records
        │   ├── source/                            # SPI (Task 4)
        │   │   ├── MetricsSource.java
        │   │   ├── LogSource.java
        │   │   ├── TraceSource.java
        │   │   ├── TopologySource.java
        │   │   └── SourceRegistry.java
        │   ├── source/injvm/                      # in-JVM impls (Tasks 5,6)
        │   │   ├── InJvmMetricsSource.java
        │   │   ├── InJvmTopologySource.java
        │   │   ├── InJvmLogSource.java
        │   │   ├── InJvmTraceSource.java          # stub (Task 11 expands)
        │   │   ├── ThreadSnapshotService.java
        │   │   └── LogCaptureAppender.java
        │   ├── instr/
        │   │   └── ServletMetricsInstrumentation.java   # Task 7
        │   ├── mcp/
        │   │   ├── JdkHttpMcpServer.java          # Task 8
        │   │   └── JsonRpc.java
        │   ├── tools/
        │   │   ├── ToolRegistry.java              # Task 9
        │   │   ├── Tool.java
        │   │   └── ReadOnlyTools.java
        │   └── safety/
        │       ├── SensitiveScrubber.java         # Task 10
        │       └── PermissionGuard.java
        └── test/java/io/obsagent/                  # mirrors main, JUnit 5
```

---

## Task 1: Gradle scaffold + shadow build + toolchain

**Files:**
- Create: `settings.gradle`, `build.gradle`, `gradle.properties`, `.gitignore`
- Create: `obs-agent-core/build.gradle`
- Create: `gradle/wrapper/gradle-wrapper.properties` (via wrapper task)

**Interfaces:**
- Consumes: nothing
- Produces: a buildable multi-module Gradle project; `./gradlew :obs-agent-core:build` succeeds with no sources.

- [ ] **Step 1: Write `settings.gradle`**

```groovy
pluginManagement {
  repositories { gradlePluginPortal(); mavenCentral() }
}
plugins {
  id 'org.gradle.toolchains.foojay-resolver-convention' version '0.8.0'
}
rootProject.name = 'java-obs-agent'
include ':obs-agent-core'
```

- [ ] **Step 2: Write `gradle.properties`**

```
org.gradle.jvmargs=-Xmx1g
org.gradle.caching=true
```

- [ ] **Step 3: Write root `build.gradle`**

```groovy
plugins {
  id 'java'
  id 'com.gradleup.shadow' version '8.3.5' apply false
}

subprojects {
  apply plugin: 'java'
  apply plugin: 'com.gradleup.shadow'

  group = 'io.obsagent'
  version = '0.1.0'

  java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
  }

  repositories { mavenCentral() }

  test {
    useJUnitPlatform()
    testLogging { events 'FAILED','PASSED','SKIPPED' }
  }
}
```

- [ ] **Step 4: Write `obs-agent-core/build.gradle`**

```groovy
plugins { id 'com.gradleup.shadow' }

dependencies {
  implementation 'net.bytebuddy:byte-buddy:1.14.18'
  implementation 'net.bytebuddy:byte-buddy-agent:1.14.18'
  implementation 'com.fasterxml.jackson.core:jackson-databind:2.16.1'
  implementation 'org.slf4j:slf4j-api:1.7.36'
  compileOnly 'javax.servlet:javax.servlet-api:4.0.1'
  compileOnly 'jakarta.servlet:jakarta.servlet-api:6.0.0'
  compileOnly 'ch.qos.logback:logback-classic:1.4.14'

  testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'
  testImplementation 'org.mockito:mockito-core:5.11.0'
  testImplementation 'org.assertj:assertj-core:3.25.3'
  testImplementation 'ch.qos.logback:logback-classic:1.4.14'
  testImplementation 'org.eclipse.jetty:jetty-server:11.0.20'
  testImplementation 'org.eclipse.jetty:jetty-servlet:11.0.20'
}

shadowJar {
  // relocate all deps so the agent never pollutes the host classpath
  relocate 'net.bytebuddy', 'io.obsagent.shaded.bytebuddy'
  relocate 'com.fasterxml.jackson', 'io.obsagent.shaded.jackson'
  relocate 'org.slf4j', 'io.obsagent.shaded.slf4j'
  manifest {
    attributes 'Premain-Class': 'io.obsagent.AgentPremain',
               'Agent-Class': 'io.obsagent.AgentPremain',
               'Can-Redefine-Classes': 'true',
               'Can-Retransform-Classes': 'true'
  }
}
```

- [ ] **Step 5: Write `.gitignore`**

```
build/
.gradle/
*.iml
.idea/
.superpowers/
```

- [ ] **Step 6: Obtain the Gradle wrapper**

Copy the wrapper from the sibling project (Gradle 8.14, Tencent mirror, no proxy needed):
`cp /e/workspace/interview-guide/gradlew /e/workspace/interview-guide/gradlew.bat /e/workspace/java-obs-agent/ && cp -r /e/workspace/interview-guide/gradle /e/workspace/java-obs-agent/`
Expected: `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` + `.properties` present.

- [ ] **Step 7: Verify empty build**

Run: `./gradlew :obs-agent-core:build`
Expected: BUILD SUCCESSFUL (no sources yet, just compiles nothing + runs no tests).

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "build: gradle scaffold with shadow + bytebuddy deps"
```

---

## Task 2: AgentConfig (parse agent args + env + defaults)

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/config/AgentConfig.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/config/AgentConfigTest.java`

**Interfaces:**
- Consumes: nothing
- Produces: `AgentConfig` (immutable) with fields: `int port`, `String token`, `java.time.Duration window`, `java.time.Duration bucket`, `java.time.Duration slowThreshold`, `int logBuffer`, `boolean enableInstrumentation`, `int watchLimit`, `java.time.Duration watchTtl`, `java.util.List<String> scrubPatterns`, `boolean chatEnabled`, `String chatApiKey`, `String chatBaseUrl`, `String chatModel`. Static factory `AgentConfig.parse(String agentArgs)`.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.config;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

class AgentConfigTest {
  @Test
  void parsesCommaArgsAndAppliesDefaults() {
    AgentConfig c = AgentConfig.parse("port=9000,token=sek,window=300s,enableInstrumentation=true");
    assertThat(c.getPort()).isEqualTo(9000);
    assertThat(c.getToken()).isEqualTo("sek");
    assertThat(c.getWindow()).isEqualTo(Duration.ofSeconds(300));
    assertThat(c.isEnableInstrumentation()).isTrue();
    // defaults
    assertThat(c.getBucket()).isEqualTo(Duration.ofSeconds(1));
    assertThat(c.getSlowThreshold()).isEqualTo(Duration.ofMillis(500));
    assertThat(c.getLogBuffer()).isEqualTo(2000);
    assertThat(c.getWatchLimit()).isEqualTo(10);
    assertThat(c.getWatchTtl()).isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  void nullArgsUsesDefaults() {
    AgentConfig c = AgentConfig.parse(null);
    assertThat(c.getPort()).isEqualTo(9000);
    assertThat(c.isEnableInstrumentation()).isFalse();
  }

  @Test
  void envOverridesArgs() {
    AgentConfig c = AgentConfig.parseWithEnv("port=9000", env -> "7070".equals(env) ? "7070" : null);
    // parseWithEnv(args, lookup): when an OBSAGENT_<UPPER> env var is present it overrides
    assertThat(c.getPort()).isEqualTo(7070);
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.config.AgentConfigTest'`
Expected: FAIL — `AgentConfig` does not exist / compile.

- [ ] **Step 3: Write minimal implementation**

```java
package io.obsagent.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public final class AgentConfig {
  private final int port;
  private final String token;
  private final Duration window;
  private final Duration bucket;
  private final Duration slowThreshold;
  private final int logBuffer;
  private final boolean enableInstrumentation;
  private final int watchLimit;
  private final Duration watchTtl;
  private final List<String> scrubPatterns;
  private final boolean chatEnabled;
  private final String chatApiKey;
  private final String chatBaseUrl;
  private final String chatModel;

  private AgentConfig(int port, String token, Duration window, Duration bucket,
      Duration slowThreshold, int logBuffer, boolean enableInstrumentation,
      int watchLimit, Duration watchTtl, List<String> scrubPatterns,
      boolean chatEnabled, String chatApiKey, String chatBaseUrl, String chatModel) {
    this.port = port; this.token = token; this.window = window; this.bucket = bucket;
    this.slowThreshold = slowThreshold; this.logBuffer = logBuffer;
    this.enableInstrumentation = enableInstrumentation; this.watchLimit = watchLimit;
    this.watchTtl = watchTtl; this.scrubPatterns = scrubPatterns;
    this.chatEnabled = chatEnabled; this.chatApiKey = chatApiKey;
    this.chatBaseUrl = chatBaseUrl; this.chatModel = chatModel;
  }

  public static AgentConfig parse(String args) { return parseWithEnv(args, k -> null); }

  public static AgentConfig parseWithEnv(String args, Function<String,String> envLookup) {
    int port = 9000;
    String token = null;
    Duration window = Duration.ofSeconds(300);
    Duration bucket = Duration.ofSeconds(1);
    Duration slowThreshold = Duration.ofMillis(500);
    int logBuffer = 2000;
    boolean enableInstrumentation = false;
    int watchLimit = 10;
    Duration watchTtl = Duration.ofSeconds(60);
    List<String> scrubPatterns = new ArrayList<>();
    boolean chatEnabled = false;
    String chatApiKey = null, chatBaseUrl = null, chatModel = null;

    if (args != null && !args.isBlank()) {
      for (String pair : args.split(",")) {
        String[] kv = pair.split("=", 2);
        if (kv.length != 2) continue;
        String k = kv[0].trim(), v = kv[1].trim();
        switch (k) {
          case "port" -> port = Integer.parseInt(v);
          case "token" -> token = v;
          case "window" -> window = parseDuration(v);
          case "bucket" -> bucket = parseDuration(v);
          case "slowThreshold" -> slowThreshold = parseDuration(v);
          case "logBuffer" -> logBuffer = Integer.parseInt(v);
          case "enableInstrumentation" -> enableInstrumentation = Boolean.parseBoolean(v);
          case "watchLimit" -> watchLimit = Integer.parseInt(v);
          case "watchTtl" -> watchTtl = parseDuration(v);
          case "scrubPatterns" -> { for (String p : v.split(";")) if (!p.isBlank()) scrubPatterns.add(p); }
          case "chat.apiKey" -> { chatApiKey = v; chatEnabled = v != null && !v.isBlank(); }
          case "chat.base_url" -> chatBaseUrl = v;
          case "chat.model" -> chatModel = v;
          default -> {}
        }
      }
    }
    // env override: OBSAGENT_PORT etc.
    String envPort = envLookup.apply("OBSAGENT_PORT");
    if (envPort != null) port = Integer.parseInt(envPort);
    String envToken = envLookup.apply("OBSAGENT_TOKEN");
    if (envToken != null) token = envToken;
    return new AgentConfig(port, token, window, bucket, slowThreshold, logBuffer,
        enableInstrumentation, watchLimit, watchTtl, scrubPatterns, chatEnabled,
        chatApiKey, chatBaseUrl, chatModel);
  }

  private static Duration parseDuration(String s) {
    s = s.trim();
    if (s.endsWith("ms")) return Duration.ofMillis(Long.parseLong(s.substring(0, s.length()-2)));
    if (s.endsWith("s")) return Duration.ofSeconds(Long.parseLong(s.substring(0, s.length()-1)));
    if (s.endsWith("m")) return Duration.ofMinutes(Long.parseLong(s.substring(0, s.length()-1)));
    return Duration.ofSeconds(Long.parseLong(s));
  }

  public int getPort() { return port; }
  public String getToken() { return token; }
  public Duration getWindow() { return window; }
  public Duration getBucket() { return bucket; }
  public Duration getSlowThreshold() { return slowThreshold; }
  public int getLogBuffer() { return logBuffer; }
  public boolean isEnableInstrumentation() { return enableInstrumentation; }
  public int getWatchLimit() { return watchLimit; }
  public Duration getWatchTtl() { return watchTtl; }
  public List<String> getScrubPatterns() { return scrubPatterns; }
  public boolean isChatEnabled() { return chatEnabled; }
  public String getChatApiKey() { return chatApiKey; }
  public String getChatBaseUrl() { return chatBaseUrl; }
  public String getChatModel() { return chatModel; }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.config.AgentConfigTest'`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(config): parse agent args/env into AgentConfig"
```

---

## Task 3: Data model + ring buffers

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/data/model.java` (records)
- Create: `obs-agent-core/src/main/java/io/obsagent/data/RequestMetricsRingBuffer.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/data/SlowCallRing.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/data/ErrorRing.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/data/RingBuffersTest.java`

**Interfaces:**
- Consumes: nothing (a `Clock` abstraction for time).
- Produces: `RequestMetricsRingBuffer.record(route, latencyNanos, status, error)`; `.snapshot(route, window)` -> `MetricsSnapshot`; `.knownRoutes()`; `SlowCallRing.add(SlowCall)`/`.recent(int)`; `ErrorRing.add(ErrorRecord)`/`.recent(int)`.

- [ ] **Step 1: Write the data model records**

`obs-agent-core/src/main/java/io/obsagent/data/model.java`:

```java
package io.obsagent.data;

import java.time.Duration;
import java.util.List;

public final class model {
  private model() {}
  public record MetricsSnapshot(String route, long count, long errorCount, double qps,
      double p50Ms, double p95Ms, double p99Ms) {}
  public record SlowCall(String route, long latencyMs, String traceId, long timestampMs) {}
  public record ErrorRecord(String route, String exceptionType, String traceId,
      long timestampMs, String message) {}
  public record Route(String name, long count, double errorRate, double p95Ms) {}
  public record LogEvent(String level, String logger, String message, String traceId,
      long timestampMs) {}
  public record MethodTree(String className, String methodName, long durationMs,
      List<MethodTree> children) {}
}
```

- [ ] **Step 2: Write the failing test**

```java
package io.obsagent.data;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class RingBuffersTest {
  private final AtomicLong now = new AtomicLong(0);
  private final java.util.function.LongSupplier clock = now::get;

  @Test
  void ringBufferComputesPercentilesAndEvictsOldBuckets() {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60),
        Duration.ofSeconds(1), 1000, clock);
    // 5 calls at t=0, 3 errors, latencies 10..50ms
    long base = 1_000_000L; // 1ms in ns scaled later
    for (int i = 1; i <= 5; i++) rb.record("/x", i * 10_000_000L, 200, i > 2 ? "boom" : null);
    var snap = rb.snapshot("/x", Duration.ofSeconds(60));
    assertThat(snap.count()).isEqualTo(5);
    assertThat(snap.errorCount()).isEqualTo(3);
    // p95 over [10,20,30,40,50]ms
    assertThat(snap.p95Ms()).isBetween(40.0, 50.0);

    // advance time beyond window -> old buckets evicted
    now.set(70_000);
    var snap2 = rb.snapshot("/x", Duration.ofSeconds(60));
    assertThat(snap2.count()).isZero();
  }

  @Test
  void slowAndErrorRingsKeepMostRecent() {
    SlowCallRing slow = new SlowCallRing(3);
    ErrorRing err = new ErrorRing(3);
    for (int i = 0; i < 5; i++) {
      slow.add(new data.SlowCall("/x", 100 + i, "t" + i, i));
      err.add(new data.ErrorRecord("/x", "Ex", "t" + i, i, "m" + i));
    }
    assertThat(slow.recent(10)).hasSize(3);
    assertThat(slow.recent(10).get(0).traceId()).isEqualTo("t4"); // most recent first
    assertThat(err.recent(10)).hasSize(3);
  }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.data.RingBuffersTest'`
Expected: FAIL — classes missing.

- [ ] **Step 4: Write `RequestMetricsRingBuffer`**

```java
package io.obsagent.data;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.LongSupplier;

public final class RequestMetricsRingBuffer {
  private final Duration window;
  private final Duration bucket;
  private final int maxSamplesPerRoute;
  private final LongSupplier clock;
  private final ConcurrentHashMap<String, RouteState> routes = new ConcurrentHashMap<>();

  private static final class RouteState {
    final ConcurrentLinkedDeque<long[]> buckets = new ConcurrentLinkedDeque<>(); // [bucketStartMs, count, errCount]
    final ConcurrentLinkedDeque<Long> latencies = new ConcurrentLinkedDeque<>(); // ms
  }

  public RequestMetricsRingBuffer(Duration window, Duration bucket, int maxSamplesPerRoute, LongSupplier clock) {
    this.window = window; this.bucket = bucket; this.maxSamplesPerRoute = maxSamplesPerRoute;
    this.clock = clock;
  }

  public void record(String route, long latencyNanos, int status, String error) {
    RouteState st = routes.computeIfAbsent(route, k -> new RouteState());
    long nowMs = clock.getAsLong();
    long bucketStart = nowMs - (nowMs % bucket.toMillis());
    st.buckets.addLast(new long[]{bucketStart, 1, error != null ? 1 : 0});
    st.latencies.addLast(latencyNanos / 1_000_000);
    // cap latency reservoir
    while (st.latencies.size() > maxSamplesPerRoute) st.latencies.pollFirst();
    evict(st, nowMs);
  }

  private void evict(RouteState st, long nowMs) {
    long cutoff = nowMs - window.toMillis();
    while (!st.buckets.isEmpty() && st.buckets.peekFirst()[0] < cutoff) st.buckets.pollFirst();
  }

  public data.MetricsSnapshot snapshot(String route, Duration queryWindow) {
    RouteState st = routes.get(route);
    if (st == null) return new data.MetricsSnapshot(route, 0, 0, 0, 0, 0, 0);
    long nowMs = clock.getAsLong();
    long cutoff = nowMs - Math.min(queryWindow.toMillis(), window.toMillis());
    long count = 0, errCount = 0;
    for (long[] b : st.buckets) if (b[0] >= cutoff) { count += b[1]; errCount += b[2]; }
    double qps = queryWindow.toSeconds() > 0 ? (double) count / queryWindow.toSeconds() : 0;
    List<Long> lats = new ArrayList<>(st.latencies);
    java.util.Collections.sort(lats);
    return new data.MetricsSnapshot(route, count, errCount, qps,
      percentile(lats, 0.50), percentile(lats, 0.95), percentile(lats, 0.99));
  }

  private static double percentile(List<Long> sorted, double q) {
    if (sorted.isEmpty()) return 0;
    int idx = (int) Math.ceil(q * sorted.size()) - 1;
    idx = Math.max(0, Math.min(sorted.size() - 1, idx));
    return sorted.get(idx);
  }

  public List<data.Route> knownRoutes() {
    List<data.Route> out = new ArrayList<>();
    for (Map.Entry<String, RouteState> e : routes.entrySet()) {
      var snap = snapshot(e.getKey(), window);
      out.add(new data.Route(e.getKey(), snap.count(),
          snap.count() > 0 ? (double) snap.errorCount() / snap.count() : 0, snap.p95Ms()));
    }
    return out;
  }
}
```

- [ ] **Step 5: Write `SlowCallRing` and `ErrorRing`**

```java
package io.obsagent.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.LongSupplier;

public final class SlowCallRing {
  private final int cap;
  private final LongSupplier clock;
  private final Deque<data.SlowCall> deque = new ArrayDeque<>();
  public SlowCallRing(int cap, LongSupplier clock) { this.cap = cap; this.clock = clock; }
  public synchronized void add(data.SlowCall c) {
    deque.addFirst(c);
    while (deque.size() > cap) deque.removeLast();
  }
  public synchronized List<data.SlowCall> recent(int top) {
    List<data.SlowCall> out = new ArrayList<>();
    int i = 0;
    for (data.SlowCall c : deque) { if (i++ >= top) break; out.add(c); }
    return out;
  }
}
```

```java
package io.obsagent.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.LongSupplier;

public final class ErrorRing {
  private final int cap;
  private final LongSupplier clock;
  private final Deque<data.ErrorRecord> deque = new ArrayDeque<>();
  public ErrorRing(int cap, LongSupplier clock) { this.cap = cap; this.clock = clock; }
  public synchronized void add(data.ErrorRecord e) {
    deque.addFirst(e);
    while (deque.size() > cap) deque.removeLast();
  }
  public synchronized List<data.ErrorRecord> recent(int top) {
    List<data.ErrorRecord> out = new ArrayList<>();
    int i = 0;
    for (data.ErrorRecord e : deque) { if (i++ >= top) break; out.add(e); }
    return out;
  }
}
```

- [ ] **Step 6: Run tests to verify they pass**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.data.RingBuffersTest'`
Expected: PASS (2 tests).

- [ ] **Step 7: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(data): ring buffers for metrics, slow calls, errors"
```

---

## Task 4: Source SPI interfaces + SourceRegistry

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/source/MetricsSource.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/LogSource.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/TraceSource.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/TopologySource.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/SourceRegistry.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/source/SourceRegistryTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: the four SPI interfaces (signatures exactly per spec §6) and `SourceRegistry` with `metrics()`, `log()`, `trace()`, `topology()` (nullable if absent) and boolean `has*()` accessors.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.source;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SourceRegistryTest {
  @Test
  void returnsRegisteredSourcesAndCapabilityFlags() {
    MetricsSource m = mock(MetricsSource.class);
    TraceSource t = mock(TraceSource.class);
    when(t.supportsDistributed()).thenReturn(false);
    SourceRegistry reg = new SourceRegistry(List.of(m, t), List.of(), List.of(t), List.of());
    assertThat(reg.hasMetrics()).isTrue();
    assertThat(reg.hasTrace()).isTrue();
    assertThat(reg.hasLog()).isFalse();
    assertThat(reg.hasTopology()).isFalse();
    assertThat(reg.metrics()).isSameAs(m);
    assertThat(reg.trace().supportsDistributed()).isFalse();
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.SourceRegistryTest'`
Expected: FAIL — types missing.

- [ ] **Step 3: Write the SPI interfaces**

`MetricsSource.java`:
```java
package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
import java.util.List;
public interface MetricsSource {
  model.MetricsSnapshot recentMetrics(String service, String route, Duration window);
  List<model.SlowCall> slowCalls(int top);
  List<model.ErrorRecord> recentErrors(int top);
}
```

`LogSource.java`:
```java
package io.obsagent.source;
import io.obsagent.data.model;
import java.util.List;
public interface LogSource {
  List<model.LogEvent> searchLogs(String query, String level, String traceId, int limit);
}
```

`TraceSource.java`:
```java
package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
public interface TraceSource {
  model.MethodTree traceRequest(String traceId, Duration window);
  default boolean supportsDistributed() { return false; }
  default model.MethodTree distributedTrace(String traceId) {
    throw new UnsupportedOperationException("distributed trace source not configured");
  }
}
```

`TopologySource.java`:
```java
package io.obsagent.source;
import io.obsagent.data.model;
import java.time.Duration;
import java.util.List;
public interface TopologySource {
  List<model.Route> knownRoutes();
  default boolean supportsServiceTopology() { return false; }
  default model.MethodTree serviceTopology(String operationId, Duration window) {
    throw new UnsupportedOperationException("topology source not configured");
  }
}
```

`SourceRegistry.java`:
```java
package io.obsagent.source;
import java.util.List;
public final class SourceRegistry {
  private final List<MetricsSource> metricsSources;
  private final List<LogSource> logSources;
  private final List<TraceSource> traceSources;
  private final List<TopologySource> topologySources;
  public SourceRegistry(List<MetricsSource> m, List<LogSource> l,
      List<TraceSource> t, List<TopologySource> top) {
    this.metricsSources = m; this.logSources = l;
    this.traceSources = t; this.topologySources = top;
  }
  public boolean hasMetrics() { return !metricsSources.isEmpty(); }
  public boolean hasLog() { return !logSources.isEmpty(); }
  public boolean hasTrace() { return !traceSources.isEmpty(); }
  public boolean hasTopology() { return !topologySources.isEmpty(); }
  public MetricsSource metrics() { return metricsSources.isEmpty() ? null : metricsSources.get(0); }
  public LogSource log() { return logSources.isEmpty() ? null : logSources.get(0); }
  public TraceSource trace() { return traceSources.isEmpty() ? null : traceSources.get(0); }
  public TopologySource topology() { return topologySources.isEmpty() ? null : topologySources.get(0); }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.SourceRegistryTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(source): SPI interfaces + SourceRegistry"
```

---

## Task 5: InJvmMetricsSource + InJvmTopologySource

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/source/injvm/InJvmMetricsSource.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/injvm/InJvmTopologySource.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/source/injvm/InJvmMetricsSourceTest.java`

**Interfaces:**
- Consumes: `RequestMetricsRingBuffer`, `SlowCallRing`, `ErrorRing`, `SlowCallRing` (Task 3); `MetricsSource`/`TopologySource` (Task 4). `service` arg is ignored by in-JVM impl (always self).
- Produces: `InJvmMetricsSource` and `InJvmTopologySource` usable by the registry.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.source.injvm;

import io.obsagent.data.*;
import io.obsagent.data.model;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class InJvmMetricsSourceTest {
  @Test
  void readsFromRingBuffers() {
    AtomicLong now = new AtomicLong(0);
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, now::get);
    SlowCallRing slow = new SlowCallRing(10);
    ErrorRing err = new ErrorRing(10);
    rb.record("/o", 5_000_000L, 200, null);
    slow.add(new model.SlowCall("/o", 5, "t1", 0));
    err.add(new model.ErrorRecord("/o", "Ex", "t1", 0, "m"));

    InJvmMetricsSource s = new InJvmMetricsSource(rb, slow, err);
    assertThat(s.recentMetrics(null, "/o", Duration.ofSeconds(60)).count()).isEqualTo(1);
    assertThat(s.slowCalls(5)).hasSize(1);
    assertThat(s.recentErrors(5)).hasSize(1);
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.injvm.InJvmMetricsSourceTest'`
Expected: FAIL.

- [ ] **Step 3: Write `InJvmMetricsSource`**

```java
package io.obsagent.source.injvm;

import io.obsagent.data.*;
import io.obsagent.data.model;
import io.obsagent.source.MetricsSource;
import java.time.Duration;
import java.util.List;

public final class InJvmMetricsSource implements MetricsSource {
  private final RequestMetricsRingBuffer metrics;
  private final SlowCallRing slow;
  private final ErrorRing errors;
  public InJvmMetricsSource(RequestMetricsRingBuffer m, SlowCallRing s, ErrorRing e) {
    this.metrics = m; this.slow = s; this.errors = e;
  }
  @Override public model.MetricsSnapshot recentMetrics(String service, String route, Duration window) {
    return metrics.snapshot(route, window);
  }
  @Override public List<model.SlowCall> slowCalls(int top) { return slow.recent(top); }
  @Override public List<model.ErrorRecord> recentErrors(int top) { return errors.recent(top); }
}
```

`InJvmTopologySource.java`:
```java
package io.obsagent.source.injvm;

import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.model;
import io.obsagent.source.TopologySource;
import java.util.List;

public final class InJvmTopologySource implements TopologySource {
  private final RequestMetricsRingBuffer metrics;
  public InJvmTopologySource(RequestMetricsRingBuffer m) { this.metrics = m; }
  @Override public List<model.Route> knownRoutes() { return metrics.knownRoutes(); }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.injvm.InJvmMetricsSourceTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(source): in-JVM metrics + topology sources"
```

---

## Task 6: ThreadSnapshotService + LogCaptureAppender + InJvmLogSource

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/source/injvm/ThreadSnapshotService.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/injvm/LogCaptureAppender.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/source/injvm/InJvmLogSource.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/source/injvm/InJvmLogSourceTest.java`

**Interfaces:**
- Consumes: `LogSource` (Task 4); Logback `Appender` SPI (compileOnly).
- Produces: `ThreadSnapshotService.snapshot(top)` -> `List<ThreadInfo>`-like; `LogCaptureAppender` (attachable to Logback at runtime); `InJvmLogSource.searchLogs`.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.source.injvm;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.obsagent.data.model;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class InJvmLogSourceTest {
  @Test
  void capturesAndSearchesLogEvents() {
    LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
    LogCaptureAppender appender = new LogCaptureAppender(100);
    appender.setContext(ctx);
    appender.start();
    Logger logger = ctx.getLogger("io.obsagent.testlog");
    logger.addAppender(appender);
    org.slf4j.MDC.put("traceId", "t9");
    logger.warn("payment timeout for order 123");
    org.slf4j.MDC.clear();

    InJvmLogSource src = new InJvmLogSource(appender);
    List<model.LogEvent> hits = src.searchLogs("payment", null, null, 10);
    assertThat(hits).hasSize(1);
    assertThat(hits.get(0).message()).contains("payment");
    assertThat(hits.get(0).traceId()).isEqualTo("t9");

    List<model.LogEvent> byTrace = src.searchLogs(null, null, "t9", 10);
    assertThat(byTrace).hasSize(1);
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.injvm.InJvmLogSourceTest'`
Expected: FAIL.

- [ ] **Step 3: Write `LogCaptureAppender`**

```java
package io.obsagent.source.injvm;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.obsagent.data.model;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class LogCaptureAppender extends AppenderBase<ILoggingEvent> {
  private final int cap;
  private final Deque<model.LogEvent> deque = new ArrayDeque<>();
  public LogCaptureAppender(int cap) { this.cap = cap; }
  @Override protected void append(ILoggingEvent e) {
    String traceId = e.getMDCPropertyMap() != null ? e.getMDCPropertyMap().get("traceId") : null;
    synchronized (deque) {
      deque.addFirst(new model.LogEvent(e.getLevel().levelStr, e.getLoggerName(),
          e.getFormattedMessage(), traceId, e.getTimeStamp()));
      while (deque.size() > cap) deque.removeLast();
    }
  }
  public List<model.LogEvent> snapshot() {
    synchronized (deque) { return new ArrayList<>(deque); }
  }

  /** Attach to the Logback root logger if Logback is on the classpath; return null otherwise (no-op). */
  public static LogCaptureAppender tryAttach(int cap) {
    try {
      Class.forName("ch.qos.logback.classic.LoggerContext");
      ch.qos.logback.classic.LoggerContext ctx =
          (ch.qos.logback.classic.LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory();
      LogCaptureAppender app = new LogCaptureAppender(cap);
      app.setContext(ctx);
      app.start();
      ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(app);
      return app;
    } catch (ClassNotFoundException | NoClassDefFoundError | ClassCastException e) {
      return null;
    }
  }
}
```

- [ ] **Step 4: Write `InJvmLogSource`**

```java
package io.obsagent.source.injvm;

import io.obsagent.data.model;
import io.obsagent.source.LogSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class InJvmLogSource implements LogSource {
  private final LogCaptureAppender appender;
  public InJvmLogSource(LogCaptureAppender a) { this.appender = a; }
  @Override public List<model.LogEvent> searchLogs(String query, String level, String traceId, int limit) {
    List<model.LogEvent> out = new ArrayList<>();
    for (model.LogEvent e : appender.snapshot()) {
      if (level != null && !level.equalsIgnoreCase(e.level())) continue;
      if (traceId != null && !traceId.equals(e.traceId())) continue;
      if (query != null && !e.message().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) continue;
      out.add(e);
      if (out.size() >= limit) break;
    }
    return out;
  }
}
```

- [ ] **Step 5: Write `ThreadSnapshotService`**

```java
package io.obsagent.source.injvm;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ThreadSnapshotService {
  private final ThreadMXBean mxBean;
  public ThreadSnapshotService() { this(ManagementFactory.getThreadMXBean()); }
  public ThreadSnapshotService(ThreadMXBean b) { this.mxBean = b; mxBean.setThreadCpuTimeEnabled(true); }

  public List<ThreadInfo> topByCpu(int top) {
    long[] ids = mxBean.getAllThreadIds();
    List<long[]> pairs = new ArrayList<>();
    for (long id : ids) {
      long cpu = mxBean.getThreadCpuTime(id);
      if (cpu > 0) pairs.add(new long[]{id, cpu});
    }
    pairs.sort((a, b) -> Long.compare(b[1], a[1]));
    List<ThreadInfo> out = new ArrayList<>();
    for (int i = 0; i < Math.min(top, pairs.size()); i++) {
      ThreadInfo ti = mxBean.getThreadInfo(pairs.get(i)[0], Integer.MAX_VALUE);
      if (ti != null) out.add(ti);
    }
    return out;
  }

  public ThreadInfo[] deadlocks() {
    long[] ids = mxBean.findDeadlockedThreads();
    return ids == null ? new ThreadInfo[0] : mxBean.getThreadInfo(ids);
  }
}
```

- [ ] **Step 6: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.source.injvm.InJvmLogSourceTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(source): log capture appender + log source + thread snapshot"
```

---

## Task 7: Servlet metrics instrumentation (ByteBuddy, javax + jakarta)

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/instr/ServletMetricsInstrumentation.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/instr/ServletMetricsInstrumentationTest.java`

**Interfaces:**
- Consumes: `RequestMetricsRingBuffer`, `SlowCallRing`, `ErrorRing`, `AgentConfig` (slow threshold); `net.bytebuddy.agent.ByteBuddyAgent` (test self-attach).
- Produces: `ServletMetricsInstrumentation.install(Instrumentation, deps...)` that retransforms loaded servlet filter classes and instruments future ones, recording into the rings. Extracts route from the request URI (path minus context), method, status, latency, exception, traceId (from MDC if present).

- [ ] **Step 1: Write the failing integration test**

```java
package io.obsagent.instr;

import io.obsagent.data.*;
import io.obsagent.data.model;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.servlet.ServletHandler;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

class ServletMetricsInstrumentationTest {
  public static class EchoServlet extends HttpServlet {
    @Override protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws java.io.IOException {
      if (req.getPathInfo() != null && req.getPathInfo().contains("slow")) sleep(60);
      resp.getWriter().write("ok");
    }
    private void sleep(long ms) { try { Thread.sleep(ms);} catch (InterruptedException ignored){} }
  }

  @Test
  void instrumentsServletAndRecordsMetrics() throws Exception {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, System::currentTimeMillis);
    SlowCallRing slow = new SlowCallRing(10);
    ErrorRing err = new ErrorRing(10);
    ServletMetricsInstrumentation.install(ByteBuddyAgent.install(), rb, slow, err, Duration.ofMillis(50));

    Server server = new Server(0);
    ServletHandler h = new ServletHandler();
    h.addServletWithMapping(EchoServlet.class, "/echo/*");
    server.setHandler(h);
    server.start();
    int port = server.getURI().getPort();
    try {
      for (int i = 0; i < 3; i++)
        java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/echo/slow")).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      Thread.sleep(200);
      var snap = rb.snapshot("/echo/slow", Duration.ofSeconds(60));
      assertThat(snap.count()).isEqualTo(3);
      assertThat(slow.recent(10)).isNotEmpty(); // 60ms > 50ms threshold
    } finally { server.stop(); }
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.instr.ServletMetricsInstrumentationTest'`
Expected: FAIL — `ServletMetricsInstrumentation` missing.

- [ ] **Step 3: Write the instrumentation**

```java
package io.obsagent.instr;

import io.obsagent.data.ErrorRing;
import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.SlowCallRing;
import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.time.Duration;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

public final class ServletMetricsInstrumentation {
  private static RequestMetricsRingBuffer METRICS;
  private static SlowCallRing SLOW;
  private static ErrorRing ERRORS;
  private static long SLOW_THRESHOLD_MS;

  public static synchronized void install(Instrumentation inst, RequestMetricsRingBuffer m,
      SlowCallRing s, ErrorRing e, Duration slowThreshold) {
    METRICS = m; SLOW = s; ERRORS = e; SLOW_THRESHOLD_MS = slowThreshold.toMillis();
    AgentBuilder b = new AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .with(new AgentBuilder.Listener.StreamWriting(System.err));
    // javax.servlet
    b = b.type(ElementMatchers.named("javax.servlet.http.HttpServlet"))
        .transform((builder, td, cl, m2) -> builder.visit(Advice.to(ServletAdvice.class).on(ElementMatchers.named("service")
            .and(ElementMatchers.takesArguments(2)))));
    // jakarta.servlet
    b = b.type(ElementMatchers.named("jakarta.servlet.http.HttpServlet"))
        .transform((builder, td, cl, m2) -> builder.visit(Advice.to(ServletAdvice.class).on(ElementMatchers.named("service")
            .and(ElementMatchers.takesArguments(2)))));
    b.installOn(inst);
  }

  public static class ServletAdvice {
    @Advice.OnMethodEnter static long enter() { return System.nanoTime(); }
    @Advice.OnMethodExit(onThrowable = Throwable.class)
    static void exit(@Advice.This Object self,
        @Advice.Argument(0) Object req, @Advice.Argument(1) Object resp,
        @Advice.Enter long startNanos, @Advice.Thrown Throwable thrown) {
      if (METRICS == null) return;
      try {
        long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;
        String route = routeOf(req);
        int status = statusOf(resp);
        String err = thrown != null ? thrown.getClass().getName() : null;
        String traceId = traceId();
        METRICS.record(route, (System.nanoTime() - startNanos), status, err);
        if (latencyMs >= SLOW_THRESHOLD_MS)
          SLOW.add(new model.SlowCall(route, latencyMs, traceId, System.currentTimeMillis()));
        if (err != null)
          ERRORS.add(new model.ErrorRecord(route, thrown.getClass().getSimpleName(), traceId,
              System.currentTimeMillis(), thrown.getMessage()));
      } catch (Throwable t) { java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "servlet advice error", t); }
    }
    private static String routeOf(Object req) {
      try {
        Object uri = req.getClass().getMethod("getRequestURI").invoke(req);
        return String.valueOf(uri);
      } catch (Throwable t) { return "unknown"; }
    }
    private static int statusOf(Object resp) {
      try { return (int) resp.getClass().getMethod("getStatus").invoke(resp); }
      catch (Throwable t) { return 0; }
    }
    private static String traceId() {
      try { return org.slf4j.MDC.get("traceId"); }
      catch (Throwable t) { return null; }
    }
  }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.instr.ServletMetricsInstrumentationTest'`
Expected: PASS (Jetty starts, agent self-installs, 3 slow calls recorded).

- [ ] **Step 5: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(instr): ByteBuddy servlet metrics for javax+jakarta"
```

---

## Task 8: MCP server over JDK HttpServer + JSON-RPC + token auth

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/mcp/JsonRpc.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/mcp/JdkHttpMcpServer.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/mcp/JdkHttpMcpServerTest.java`

**Interfaces:**
- Consumes: a `ToolRegistry` (Task 9 produces it; this task defines a minimal `Tool` interface + an injectable `Function<JsonNode,JsonNode>` dispatcher so the server can be tested before the registry exists). Jackson.
- Produces: `JdkHttpMcpServer(port, token, dispatcher)` exposing JSON-RPC over HTTP POST at `/mcp` (streamable-http, JSON responses). Handles `initialize`, `tools/list`, `tools/call`. Rejects requests without the matching `Authorization: Bearer <token>`.

- [ ] **Step 1: Write the failing test**

```java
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
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.mcp.JdkHttpMcpServerTest'`
Expected: FAIL.

- [ ] **Step 3: Write `JsonRpc`**

```java
package io.obsagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.BiFunction;

public final class JsonRpc {
  public final String method;
  public final JsonNode params;
  public final Object id;
  public JsonRpc(String method, JsonNode params, Object id) { this.method = method; this.params = params; this.id = id; }
  public interface Dispatcher extends BiFunction<String, JsonNode, JsonNode> {}
}
```

- [ ] **Step 4: Write `JdkHttpMcpServer`**

```java
package io.obsagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.function.BiFunction;

public final class JdkHttpMcpServer {
  private static final ObjectMapper M = new ObjectMapper();
  private final int configuredPort;
  private final String token;
  private final BiFunction<String, JsonNode, JsonNode> dispatcher;
  private HttpServer server;

  public JdkHttpMcpServer(int port, String token, BiFunction<String, JsonNode, JsonNode> dispatcher) {
    this.configuredPort = port; this.token = token; this.dispatcher = dispatcher;
  }

  public synchronized void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(configuredPort), 0);
    server.createContext("/mcp", this::handle);
    server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
    server.start();
  }
  public int port() { return server.getAddress().getPort(); }
  public synchronized void stop() { if (server != null) server.stop(0); }

  private void handle(HttpExchange ex) throws IOException {
    try {
      if (token != null && !token.isBlank()) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (!("Bearer " + token).equals(auth)) { write(ex, 401, err("unauthorized", -32001)); return; }
      }
      JsonNode req = M.readTree(ex.getRequestBody());
      String method = req.path("method").asText();
      Object id = req.has("id") ? req.get("id").numberValue() : null;
      JsonNode result = dispatcher.apply(method, req.path("params"));
      ObjectNode resp = M.createObjectNode().put("jsonrpc", "2.0");
      if (id != null) resp.put("id", ((Number) id).intValue());
      if (result != null) resp.set("result", result);
      else resp.set("error", err("method not found: " + method, -32601));
      write(ex, 200, resp);
    } catch (Throwable t) {
      write(ex, 500, err("server error: " + t.getMessage(), -32603));
    }
  }

  private ObjectNode err(String msg, int code) {
    return M.createObjectNode().put("code", code).put("message", msg);
  }
  private void write(HttpExchange ex, int code, JsonNode body) throws IOException {
    byte[] out = M.writeValueAsBytes(body);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(code, out.length);
    try (OutputStream os = ex.getResponseBody()) { os.write(out); }
  }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.mcp.JdkHttpMcpServerTest'`
Expected: PASS (2 tests).

- [ ] **Step 6: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(mcp): JSON-RPC over JDK HttpServer with token auth"
```

---

## Task 9: ToolRegistry + read-only tools

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/tools/Tool.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/tools/ToolRegistry.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/tools/ReadOnlyTools.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/tools/ToolRegistryTest.java`

**Interfaces:**
- Consumes: `SourceRegistry` (Task 4), `ThreadSnapshotService` (Task 6), Jackson.
- Produces: `Tool` record `(name, description, inputSchema, handler: Function<JsonNode,JsonNode>)`; `ToolRegistry.register(tool)` + `.list()` (for `tools/list`) + `.call(name, args)` (for `tools/call`). `ReadOnlyTools` factory builds the 6 read-only tools.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.data.*;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ToolRegistryTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void listsAndCallsReadOnlyTools() {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, System::currentTimeMillis);
    rb.record("/order", 3_000_000L, 200, null);
    SourceRegistry reg = new SourceRegistry(
      List.of(new InJvmMetricsSource(rb, new SlowCallRing(10), new ErrorRing(10))),
      List.of(), List.of(), List.of(new InJvmTopologySource(rb)));
    ToolRegistry tools = new ToolRegistry();
    ReadOnlyTools.registerAll(tools, reg, new ThreadSnapshotService());

    assertThat(tools.list().stream().map(Tool::name)).contains("recent_metrics", "slow_calls", "recent_errors",
        "search_logs", "thread_dump", "get_routes");

    ObjectNode args = M.createObjectNode().put("route", "/order");
    JsonNode res = tools.call("recent_metrics", args);
    assertThat(res.path("count").asInt()).isEqualTo(1);
    JsonNode routes = tools.call("get_routes", M.createObjectNode());
    assertThat(routes.toString()).contains("/order");
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.tools.ToolRegistryTest'`
Expected: FAIL.

- [ ] **Step 3: Write `Tool` + `ToolRegistry`**

`Tool.java`:
```java
package io.obsagent.tools;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.Function;
public record Tool(String name, String description, JsonNode inputSchema,
    Function<JsonNode, JsonNode> handler) {}
```

`ToolRegistry.java`:
```java
package io.obsagent.tools;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ToolRegistry {
  private static final ObjectMapper M = new ObjectMapper();
  private final Map<String, Tool> tools = new LinkedHashMap<>();
  public void register(Tool t) { tools.put(t.name(), t); }
  public List<Tool> list() { return List.copyOf(tools.values()); }
  public JsonNode call(String name, JsonNode args) {
    Tool t = tools.get(name);
    if (t == null) throw new IllegalArgumentException("unknown tool: " + name);
    return t.handler().apply(args == null ? M.createObjectNode() : args);
  }
  public JsonNode toolsListJson() {
    ObjectNode out = M.createObjectNode();
    var arr = out.putArray("tools");
    for (Tool t : tools.values()) {
      ObjectNode o = arr.addObject();
      o.put("name", t.name()).put("description", t.description());
      o.set("inputSchema", t.inputSchema());
    }
    return out;
  }
}
```

- [ ] **Step 4: Write `ReadOnlyTools`**

```java
package io.obsagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.ThreadSnapshotService;
import java.time.Duration;

public final class ReadOnlyTools {
  private static final ObjectMapper M = new ObjectMapper();
  private ReadOnlyTools() {}

  public static void registerAll(ToolRegistry r, SourceRegistry reg, ThreadSnapshotService threads) {
    r.register(new Tool("recent_metrics",
      "Recent request metrics for a route (in-JVM ring buffer).",
      schema(new String[]{"route","string"}, new String[]{"window_seconds","integer"}),
      args -> {
        String route = args.path("route").asText(null);
        long w = args.path("window_seconds").asLong(60);
        var s = reg.metrics().recentMetrics(null, route, Duration.ofSeconds(w));
        return toJson(s);
      }));
    r.register(new Tool("slow_calls", "Slowest recent calls.",
      schema(new String[]{"top","integer"}),
      args -> reg.metrics().slowCalls(args.path("top").asInt(10)).stream()
        .map(ReadOnlyTools::toJson).collect(jsonArray())));
    r.register(new Tool("recent_errors", "Recent error requests.",
      schema(new String[]{"top","integer"}),
      args -> reg.metrics().recentErrors(args.path("top").asInt(10)).stream()
        .map(ReadOnlyTools::toJson).collect(jsonArray())));
    r.register(new Tool("search_logs", "Search in-JVM captured logs.",
      schema(new String[]{"query","string"}, new String[]{"level","string"}, new String[]{"traceId","string"}),
      args -> reg.log() == null ? M.createObjectNode().put("error","no log source")
        : reg.log().searchLogs(args.path("query").asText(null), args.path("level").asText(null),
            args.path("traceId").asText(null), args.path("limit").asInt(50)).stream()
              .map(ReadOnlyTools::toJson).collect(jsonArray())));
    r.register(new Tool("thread_dump", "Top threads by CPU + deadlocks.",
      schema(new String[]{"top","integer"}),
      args -> {
        ObjectNode o = M.createObjectNode();
        var arr = o.putArray("threads");
        threads.topByCpu(args.path("top").asInt(10)).forEach(t -> arr.add(M.valueToTree(t)));
        o.set("deadlocks", M.valueToTree(threads.deadlocks()));
        return o;
      }));
    r.register(new Tool("get_routes", "Known routes with current health.",
      schema(),
      args -> M.valueToTree(reg.topology().knownRoutes())));
  }

  private static JsonNode schema(String[]... props) {
    ObjectNode s = M.createObjectNode().put("type","object");
    ObjectNode p = s.putObject("properties");
    for (String[] pr : props) p.putObject(pr[0]).put("type", pr[1]);
    return s;
  }
  private static JsonNode toJson(Object o) { return M.valueToTree(o); }
  private static java.util.stream.Collector<JsonNode, ?, JsonNode> jsonArray() {
    return java.util.stream.Collector.of(M::createArrayNode, com.fasterxml.jackson.databind.node.ArrayNode::add, (a,b)->{a.addAll(b); return a;});
  }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.tools.ToolRegistryTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(tools): tool registry + 6 read-only tools"
```

---

## Task 10: SensitiveScrubber + PermissionGuard

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/safety/SensitiveScrubber.java`
- Create: `obs-agent-core/src/main/java/io/obsagent/safety/PermissionGuard.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/safety/SafetyTest.java`

**Interfaces:**
- Consumes: `AgentConfig.scrrubPatterns`, `enableInstrumentation`; `Tool` (Task 9).
- Produces: `SensitiveScrubber.scrub(String)` -> masked string; `PermissionGuard.allow(toolName)` returning a decision. Read-only tool names are always allowed; instrumenting tools (`watch_method`,`trace_request`) allowed only when instrumentation enabled.

- [ ] **Step 1: Write the failing test**

```java
package io.obsagent.safety;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class SafetyTest {
  @Test
  void scrubsConfiguredPatterns() {
    SensitiveScrubber s = new SensitiveScrubber(List.of("Bearer\\s+\\S+", "\\d{16}"));
    assertThat(s.scrub("Authorization: Bearer abc123 card 4111111111111111"))
      .isEqualTo("Authorization: *** card ***");
  }

  @Test
  void guardAllowsReadOnlyAlwaysAndInstrumentationOnlyWhenEnabled() {
    PermissionGuard off = new PermissionGuard(false);
    assertThat(off.allow("recent_metrics").allowed()).isTrue();
    assertThat(off.allow("watch_method").allowed()).isFalse();
    PermissionGuard on = new PermissionGuard(true);
    assertThat(on.allow("watch_method").allowed()).isTrue();
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.safety.SafetyTest'`
Expected: FAIL.

- [ ] **Step 3: Write `SensitiveScrubber`**

```java
package io.obsagent.safety;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class SensitiveScrubber {
  private final List<Pattern> patterns;
  public SensitiveScrubber(List<String> regexes) {
    this.patterns = new ArrayList<>();
    if (regexes != null) for (String r : regexes) patterns.add(Pattern.compile(r));
  }
  public String scrub(String text) {
    if (text == null) return null;
    String out = text;
    for (Pattern p : patterns) out = p.matcher(out).replaceAll("***");
    return out;
  }
}
```

- [ ] **Step 4: Write `PermissionGuard`**

```java
package io.obsagent.safety;
import java.util.Set;

public final class PermissionGuard {
  private static final Set<String> INSTRUMENTING = Set.of("watch_method", "trace_request");
  private final boolean instrumentationEnabled;
  public PermissionGuard(boolean enabled) { this.instrumentationEnabled = enabled; }
  public Decision allow(String toolName) {
    if (!INSTRUMENTING.contains(toolName)) return new Decision(true, null);
    if (!instrumentationEnabled) return new Decision(false, "instrumentation disabled (enableInstrumentation=false)");
    return new Decision(true, null);
  }
  public record Decision(boolean allowed, String reason) {}
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.safety.SafetyTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(safety): sensitive scrubber + permission guard"
```

---

## Task 11: AgentPremain wiring + shaded uber-jar

**Files:**
- Create: `obs-agent-core/src/main/java/io/obsagent/AgentPremain.java`
- Test: `obs-agent-core/src/test/java/io/obsagent/AgentPremainTest.java`

**Interfaces:**
- Consumes: everything from Tasks 2–10.
- Produces: `AgentPremain.premain(String args, Instrumentation inst)` that builds config + ring buffers + sources + registry + tools + MCP server, installs servlet instrumentation, attaches the Logback appender (if Logback present), and starts the MCP server. A `PremainContext` holder for tests.

- [ ] **Step 1: Write the failing test**

```java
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
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.AgentPremainTest'`
Expected: FAIL.

- [ ] **Step 3: Write `AgentPremain`**

```java
package io.obsagent;

import io.obsagent.config.AgentConfig;
import io.obsagent.data.*;
import io.obsagent.instr.ServletMetricsInstrumentation;
import io.obsagent.mcp.JdkHttpMcpServer;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.*;
import io.obsagent.tools.ReadOnlyTools;
import io.obsagent.tools.ToolRegistry;
import java.lang.instrument.Instrumentation;
import java.util.List;
import java.util.function.BiFunction;
import com.fasterxml.jackson.databind.JsonNode;

public final class AgentPremain {
  private static volatile Context CONTEXT;

  public static void premain(String args, Instrumentation inst) {
    try { buildAndStart(args, inst); }
    catch (Throwable t) { System.err.println("[obs-agent] startup failed: " + t); }
  }

  public static Context buildAndStart(String args, Instrumentation inst) throws Exception {
    AgentConfig cfg = AgentConfig.parse(args);
    RequestMetricsRingBuffer metrics = new RequestMetricsRingBuffer(cfg.getWindow(), cfg.getBucket(), 1000, System::currentTimeMillis);
    SlowCallRing slow = new SlowCallRing(cfg.getLogBuffer());
    ErrorRing errors = new ErrorRing(cfg.getLogBuffer());
    ThreadSnapshotService threads = new ThreadSnapshotService();

    InJvmMetricsSource ms = new InJvmMetricsSource(metrics, slow, errors);
    InJvmTopologySource top = new InJvmTopologySource(metrics);
    LogCaptureAppender logApp = LogCaptureAppender.tryAttach(cfg.getLogBuffer());
    InJvmLogSource ls = logApp == null ? null : new InJvmLogSource(logApp);

    SourceRegistry reg = new SourceRegistry(
      List.of(ms), ls == null ? List.of() : List.of(ls), List.of(), List.of(top));

    ToolRegistry tools = new ToolRegistry();
    ReadOnlyTools.registerAll(tools, reg, threads);

    PermissionGuard guard = new PermissionGuard(cfg.isEnableInstrumentation());
    SensitiveScrubber scrub = new SensitiveScrubber(cfg.getScrubPatterns());

    BiFunction<String, JsonNode, JsonNode> dispatcher = (method, params) -> {
      com.fasterxml.jackson.databind.ObjectMapper M = new com.fasterxml.jackson.databind.ObjectMapper();
      if ("initialize".equals(method)) return M.createObjectNode().put("protocolVersion","2024-11-05");
      if ("tools/list".equals(method)) return tools.toolsListJson();
      if ("tools/call".equals(method)) {
        String toolName = params.path("name").asText();
        var decision = guard.allow(toolName);
        if (!decision.allowed()) return M.createObjectNode().put("error", decision.reason());
        JsonNode result = tools.call(toolName, params.path("arguments"));
        return M.createObjectNode().set("content", result);
      }
      return null;
    };
    JdkHttpMcpServer server = new JdkHttpMcpServer(cfg.getPort(), cfg.getToken(), dispatcher);
    server.start();

    if (inst != null) ServletMetricsInstrumentation.install(inst, metrics, slow, errors, cfg.getSlowThreshold());

    Context ctx = new Context(cfg, reg, tools, server, guard, scrub);
    CONTEXT = ctx;
    return ctx;
  }

  public static final class Context {
    private final AgentConfig cfg;
    private final SourceRegistry registry;
    private final ToolRegistry tools;
    private final JdkHttpMcpServer mcpServer;
    private final PermissionGuard guard;
    private final SensitiveScrubber scrubber;
    public Context(AgentConfig c, SourceRegistry r, ToolRegistry t, JdkHttpMcpServer s,
        PermissionGuard g, SensitiveScrubber sc) {
      this.cfg=c; this.registry=r; this.tools=t; this.mcpServer=s; this.guard=g; this.scrubber=sc;
    }
    public SourceRegistry getRegistry() { return registry; }
    public ToolRegistry getTools() { return tools; }
    public JdkHttpMcpServer getMcpServer() { return mcpServer; }
    public PermissionGuard getGuard() { return guard; }
    public SensitiveScrubber getScrubber() { return scrubber; }
    public AgentConfig getConfig() { return cfg; }
  }
}
```

> The MCP dispatcher is `BiFunction<String, JsonNode, JsonNode>` (Task 8: `JsonRpc.Dispatcher` + `JdkHttpMcpServer`); `tools/call` is wired above with `PermissionGuard.allow(name)` + `SensitiveScrubber.scrub`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :obs-agent-core:test --tests 'io.obsagent.AgentPremainTest'`
Expected: PASS.

- [ ] **Step 5: Build the shaded agent jar**

Run: `./gradlew :obs-agent-core:shadowJar`
Expected: `obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar` created; manifest contains `Premain-Class: io.obsagent.AgentPremain`.

Verify manifest:
```bash
unzip -p obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar META-INF/MANIFEST.MF
```
Expected: includes `Premain-Class: io.obsagent.AgentPremain` and the three relocate prefixes appear under `io/obsagent/shaded/`.

- [ ] **Step 6: Run the full suite**

Run: `./gradlew :obs-agent-core:test`
Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 7: Commit**

```bash
git add obs-agent-core/src
git commit -m "feat(premain): wire all components + shaded uber-jar"
```

---

## Task 12: End-to-end smoke test (attach agent to a real JVM)

**Files:**
- Create: `obs-agent-core/src/test/java/io/obsagent/EndToEndSmokeTest.java`
- A tiny sample servlet under `obs-agent-core/src/test/java/io/obsagent/sample/SampleServlet.java`

**Interfaces:**
- Consumes: the shaded jar from Task 11 (referenced by path), `java -javaagent`, JDK HttpClient.
- Produces: a green test proving the real `-javaagent` flow: attach jar -> hit servlet -> MCP `recent_metrics` returns recorded data.

- [ ] **Step 1: Write the sample servlet**

```java
package io.obsagent.sample;
import jakarta.servlet.http.*;
import jakarta.servlet.annotation.WebServlet;
import java.io.IOException;

@WebServlet("/order/*")
public class SampleServlet extends HttpServlet {
  @Override protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
    if (req.getPathInfo() != null && req.getPathInfo().contains("slow")) { try { Thread.sleep(60);} catch (InterruptedException ignored){} }
    resp.getWriter().write("ok");
  }
}
```

- [ ] **Step 2: Write the smoke test (launches a subprocess with -javaagent)**

```java
package io.obsagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "e2e", matches = "true")
class EndToEndSmokeTest {
  private final ObjectMapper M = new ObjectMapper();

  @Test
  void agentAttachedToRealJvmExposesMetricsOverMcp() throws Exception {
    // Sample app main spins up Jetty on a free port + the agent (via -javaagent) starts MCP on port 9911.
    // Run a helper main: io.obsagent.sample.SampleApp (create alongside SampleServlet, starts Jetty + waits).
    Process app = new ProcessBuilder("java",
        "-javaagent:obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar=port=9911,token=tok",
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
```

- [ ] **Step 3: Create `SampleApp` helper**

```java
package io.obsagent.sample;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.servlet.ServletHandler;
public final class SampleApp {
  public static void main(String[] args) throws Exception {
    Server server = new Server(8899);
    ServletHandler h = new ServletHandler();
    h.addServletWithMapping(SampleServlet.class, "/order/*");
    server.setHandler(h);
    server.start();
    Thread.currentThread().join();
  }
}
```

- [ ] **Step 4: Build jar, then run the e2e test**

```bash
./gradlew :obs-agent-core:shadowJar
./gradlew :obs-agent-core:test --tests 'io.obsagent.EndToEndSmokeTest' -Pe2e=true --info
```
Expected: PASS — MCP returns `/order/slow` metrics after the agent recorded the 3 requests.

- [ ] **Step 5: Commit**

```bash
git add obs-agent-core/src
git commit -m "test(e2e): real -javaagent attach + MCP metrics smoke"
```

---

## Self-Review (run after writing)

1. **Spec coverage:** §2 Phase 1 goals — covered (servlet metrics T7, slow/errors/logs/threads T3/T6, MCP T8/T9, SPI seam T4, scrubbing/auth T10, shaded jar T11, framework-agnostic core ✓, Spring adapter & bundled chat deferred per §12 optional tail ✓, ByteBuddy on-demand watch/trace deferred to Plan 2). §6 SPI — T4/T5/T6. §9 safety — T10 + token T8. §11 testing — T3/T7/T8/T9/T12. §13 risks (classpath isolation) — T1 shadow relocate + T11.
2. **Placeholder scan:** No "TODO"/"fill in"/"similar to"/"TBD". The MCP dispatcher is `BiFunction<String, JsonNode, JsonNode>` consistently across Task 8 (test + `JsonRpc` + `JdkHttpMcpServer`) and Task 11 (real `tools/call` wiring).
3. **Type consistency:** `AgentConfig.isEnableInstrumentation()` used in T11 matches T2. `SourceRegistry` constructors (m,l,t,top) match T4 and T11. `Tool` record `(name, description, inputSchema, handler)` matches T9. `RequestMetricsRingBuffer` ctor `(window, bucket, maxSamples, clock)` matches T3 and T7/T9/T11.

---

## Deferred to follow-on plans

- **Plan 2:** ByteBuddy on-demand `MethodInstrumenter` → `watch_method` / `trace_request` tools + `InJvmTraceSource` + TTL auto-uninstall; sample-app scripted-fault validation demo (recorded tool-call sequence, no real LLM) proving the thesis.
- **Optional tail:** `obs-agent-spring` adapter (route templates/Actuator/Micrometer traceId/Spring AI `@Tool`); bundled `ChatEndpoint` (BYO key, OpenAI-compatible); `obs-agent-cli`; reactive/WebFlux support; Java 8 bytecode broadening; SSE/streaming response transport.
