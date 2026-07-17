# java-obs-agent（中文）

> English: see [README.md](README.md)

一个**与框架无关的 Java 可观测性 Sidecar Agent**。把一个 `-javaagent` jar 丢到任意 Java（Servlet）服务上，然后**和它对话**（通过内置 Web UI、MCP 客户端如 Claude Code，或 curl），即可了解服务的实时状态：请求量、延迟、慢调用、错误、日志、线程快照、方法级链路追踪。

它做的事接近 **Arthas**（JVM 内诊断，但没有 AI/聚合）+ **SkyWalking**（APM 分布式链路，但没有对话式 agent）+ **Datadog Bits AI**（chat-with-your-service 模式），但定位是**自托管、可附加到单个 JVM**。

已在真实的 Spring Boot 服务（`interview-guide` 项目）上端到端验证：attach -> 对话 -> "哪条路由最慢？" -> agent 调用工具 -> 返回真实指标，再用 `trace_request` 在调用树里定位慢方法。

---

## 它是什么

将 agent 附加到运行中的 Java 服务（无需重启——像 Arthas 一样的动态 attach）。agent 运行**在目标 JVM 内部**：

- 捕获每条路由的请求指标（请求数、p50/p95/p99、错误率）、慢调用、错误——存入 JVM 内环形缓冲（**零外部存储**）。
- 捕获最近日志（Logback appender）+ 线程快照（JMX）。
- 暴露 **MCP server**（基于 HTTP 的 JSON-RPC）——任意 MCP 客户端（Claude Code、Cursor）都能和服务对话。
- 暴露**内置聊天 Web UI**（`/chat`），由 OpenAI 兼容的 LLM（自带 API key）编排工具，用自然语言回答问题。
- 按需的**方法级诊断**：`watch_method`（捕获方法的调用）与 `trace_request`（完整方法调用树，Arthas `trace` 风格）。
- 保留 **Source SPI** 扩展点，未来可无改动地接入 SkyWalking/Tempo 后端（Phase 3）。

---

## 构建

```bash
JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1" ./gradlew :obs-agent-core:shadowJar
```

产物：`obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar`

- 依赖 ByteBuddy/Jackson；`-all` 表示 shaded（已重定位，避免污染宿主 classpath）。
- 需要 JDK 21（GraalVM；也兼容 JDK 17；JDK 8 目标类不支持）——构建时务必把 `JAVA_HOME` 指向 JDK 21 再跑 `./gradlew`。

### 1. 附加到运行中的服务（动态，无需重启）

```bash
# 找到服务 PID（例如监听 8080 端口）
PID=$(netstat -ano | grep LISTENING | grep ":8080" | head -1 | awk '{print $NF}')

# 把 agent attach 进运行中的 JVM（Arthas 风格）
JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1"
JAR="E:/workspace/java-obs-agent/obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar"
ARGS='port=9911,token=<请设置一个强token>,enableInstrumentation=true,chat.apiKey=<YOUR_LLM_KEY>,chat.base_url=<https://...>,chat.model=<glm-4|gpt-4o-mini|...>'
"$JAVA_HOME/bin/java" --add-modules jdk.attach -cp scripts Attach "$PID" "$JAR" "$ARGS"
```

agent 会在目标 JVM 内、端口 `9911` 上启动 MCP server +（可选）聊天 UI。它一直驻留，直到 JVM 重启。

> `Attach` 是一个借助 `com.sun.tools.attach.VirtualMachine.loadAgent`（`agentmain` 入口）的一行式辅助类，随仓库附带于 `scripts/Attach.java`。使用前需编译一次：`"$JAVA_HOME/bin/javac" --add-modules jdk.attach -d scripts scripts/Attach.java`。

### 2b. 或在 JVM 启动时附加（`-javaagent`，重启后仍生效）

```bash
java -javaagent:E:/workspace/java-obs-agent/obs-agent-core/build/libs/obs-agent-core-0.1.0-all.jar=port=9911,token=<强token>,enableInstrumentation=true -jar your-app.jar
```

---

## 使用

**聊天 Web UI**（浏览器）：打开 `http://localhost:9911/chat?token=<你的token>` —— 一个聊天框；输入问题，LLM 会调用工具并作答。

**MCP 客户端**（如 Claude Code）：

```bash
claude mcp add --transport http obs-agent http://localhost:9911/mcp --header "Authorization: Bearer <你的token>"
```

**curl**（ad-hoc 调用工具）：

```bash
curl -X POST http://localhost:9911/mcp \
  -H "Authorization: Bearer <你的token>" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"recent_metrics","arguments":{"route":"/api/x"}}}'
```

> 所有端点都要求 `Authorization: Bearer <token>`。聊天 **UI 页面**还接受 `?token=<token>`（浏览器在地址栏导航时无法发送请求头）。

---

## 配置

所有配置写在 agent 参数里（逗号分隔的 `key=value`），可被环境变量覆盖（`OBSAGENT_PORT`、`OBSAGENT_HOST`、`OBSAGENT_TOKEN`）。

| 参数 | 默认值 | 说明 |
|---|---|---|
| `port` | 9000 | MCP/聊天 HTTP 端口 |
| `host` | `127.0.0.1` | 绑定的网卡。默认回环（**不对外**暴露）。仅在防火墙/反向代理之后且已设置 `token` 时才设 `0.0.0.0`。 |
| `token` | （空 -> 不鉴权） | MCP/聊天的 Bearer token。**只要端口暴露到本机以外，就必须设置。** |
| `window` | 300s | 指标/日志保留窗口 |
| `bucket` | 1s | 指标时间桶 |
| `slowThreshold` | 500ms | 慢调用阈值 |
| `logBuffer` | 2000 | 日志环形缓冲大小 |
| `enableInstrumentation` | false | `watch_method`/`trace_request`（插桩层）的总开关 |
| `watchLimit` | 10 | 每次 `watch_method` 最大捕获数 |
| `watchTtl` | 60s | `watch_method` 自动卸载 TTL |
| `scrubPatterns` | （空） | 从工具结果中脱敏的正则（分号分隔；用于 token/PII） |
| `chat.apiKey` | （空 -> 聊天关闭） | LLM API key。设置后启用内置聊天。 |
| `chat.base_url` | - | OpenAI 兼容的 base URL（如 `https://api.openai.com/v1`、`https://open.bigmodel.cn/api/paas/v4`、`https://ark.cn-beijing.volces.com/api/coding/v3`） |
| `chat.model` | - | 模型名（如 `gpt-4o-mini`、`glm-4`、`glm-5.2`） |

未设置 `chat.apiKey` 时，只暴露 MCP（聊天 UI 返回 404）。

> ⚠️ **安全提示**：默认情况下 HTTP server 只监听回环地址 `127.0.0.1`（不对外暴露）。若 `token` 为空则不鉴权--只要保持回环绑定、不把端口暴露出去就安全。如确需对外（`host=0.0.0.0`），务必：① 设置强 `token`；② 用防火墙/反向代理限制访问；③ 不要把该端口直接暴露到公网。

---

## 工具

**只读**（始终可用）：

| 工具 | 作用 |
|---|---|
| `get_routes` | 已知路由及其健康度（请求数、错误率、p95） |
| `recent_metrics(route?, window_seconds)` | 某路由的请求数 / p50/p95/p99 / 错误率 / qps |
| `slow_calls(top)` | 最近的慢请求（若宿主设置了 MDC，含 traceId） |
| `recent_errors(top)` | 最近的错误请求 |
| `search_logs(query, level?, traceId?)` | 搜索 JVM 内捕获的日志 |
| `thread_dump(top)` | 按 CPU 排序的线程 + 死锁检测 |

**插桩**（需 `enableInstrumentation=true`）：

| 工具 | 作用 |
|---|---|
| `watch_method` | 捕获某方法的调用（入参/返回值/耗时/异常）。两阶段。 |
| `watch_results` | 读取 `watch_method` 的捕获 |
| `trace_request` | 捕获完整方法调用树（跨类）。两阶段。 |
| `trace_results` | 读取 `trace_request` 的调用树 |

**两阶段 = 安装 + 读取**：`watch_method`/`trace_request` 立即安装并返回；trace/watch 在 `ttl_seconds` 内持续生效。然后产生流量（打接口、靠前端流量），再调 `watch_results`/`trace_results` 读取。这一点很关键——单次阻塞式调用会让调用方（LLM）在 trace 窗口内无法产生流量（-> 结果为空）。

### trace_request 用法

- `class_pattern` 是**正则**。用全限定类名（FQCN）定位具体类。
- 要看**跨类调用树**（controller -> service），用 `|` 同时 trace 两个类：例如 `class_pattern="interview.guide.modules.x.KnowledgeBaseController|interview.guide.modules.x.service.KnowledgeBaseListService"`。
- 重复调用 `trace_request` 会**先重置**之前的 trace 再安装新的（不会 advice 叠加）。
- 示例流程（经聊天或 MCP）：
  1. `trace_request("...KnowledgeBaseController|...KnowledgeBaseListService", ttl_seconds=15)`
  2. 打几次接口
  3. `trace_results()` -> 调用树：`controller.getStatistics (335ms) -> service.getStatistics (333ms)`

---

## 架构

```
┌──────────────────────────────────────────────────────────┐
│ LLM 客户端（自带 key）：聊天 UI (/chat) / Claude Code / curl │
└──────────────────┬───────────────────────────────────────┘
                  │ MCP（基于 HTTP 的 JSON-RPC）+ /chat（POST），token 鉴权
┌──────────────────▼───────────────────────────────────────┐
│ obs-agent-core（在目标 JVM 内，shaded jar）                │
│ ┌───────────┐  ┌────────────┐  ┌─────────────────────┐   │
│ │ MCP server │  │ ChatEndpoint│  │ ToolRegistry        │   │
│ │ (JdkHttp)  │  │ (LlmClient, │  │ (10 个工具)         │   │
│ │            │  │  agent loop)│  │                     │   │
│ └───────────┘  └────────────┘  └─────────────────────┘   │
│                  Source SPI                              │
│     MetricsSource  LogSource  TraceSource  TopologySource│
│                                                           │
│  in-JVM 实现：环形缓冲（指标/慢/错误）、Logback appender、  │
│  JMX 线程快照                                              │
│                                                           │
│  ByteBuddy 插桩：                                          │
│   ServletMetricsInstrumentation                           │
│   MethodInstrumenter / MethodTracer                       │
└───────────────────────────────────────────────────────────┘
                          │
            Phase 3: SkyWalkingTraceSource（查 OAP，零改动）
```

- ByteBuddy/Jackson 重定位到 `io.obsagent.shaded.*`；slf4j 为 `compileOnly`（用宿主的，这样 agent 才能读到宿主的 Logback/MDC）。不污染宿主 classpath。
- **聊天不引入新依赖**——用 JDK 自带的 `java.net.http.HttpClient`（OpenAI 兼容）。
- **Advice 绝不向用户代码抛异常**——所有 ByteBuddy advice 都用 try/catch + JUL 日志包裹。
- **Advice 访问的成员必须是 `public static`**——ByteBuddy 会把 advice 内联到*其它包*的目标类里；包私有字段/方法会 `IllegalAccessError`（这是真实踩坑点，见“排障”）。
- **`agentmain`**——支持动态 attach 到运行中的 JVM（不只是 `-javaagent` 启动）。

---

## 路线图

- ✅ **Phase 1** 核心 agent：servlet 指标环形缓冲 + Source SPI + in-JVM source + MCP server + 只读工具 + 脱敏/守卫 + shaded jar + 端到端冒烟测试。
- ✅ **Phase 2** —— `watch_method`（方法捕获）+ `trace_request`（调用树）+ 校验 demo。
- ✅ **内置聊天** —— LlmClient（OpenAI 兼容）+ ChatEndpoint（agent loop）+ `/chat` Web UI。
- ✅ **动态 attach**（`agentmain`）+ 两阶段 trace/watch + trace 重置（无叠加）+ 跨类调用树。
- ⏳ **Phase 3**（暂缓）—— `SkyWalkingTraceSource`/`SkyWalkingTopologySource`（查 OAP）-> `distributed_trace`/`service_topology` 工具 -> 跨服务业务链路根因（下单->支付）。Source SPI 已就位。
- ⏳ **可选尾巴** —— Spring Boot 适配器（路由模板/Actuator/Micrometer traceId）；流式聊天（token 级 SSE）；`obs-agent-cli`；reactive/WebFlux；Java 8 字节码兼容。

---

## 已知限制

- **链路追踪基于 pattern / traceId**——依赖 MDC（如 Logback `%X`）。跨类、跨服务链路需要宿主正确设置 traceId。
- **聊天非流式**（POST `/chat/completions`，工具调用走 follow-up）。
- **仅 Servlet**——reactive/WebFlux 暂不支持。
- **JDK 17+**（不支持 JDK 8 目标 JVM；JDK 8 构建不行）。构建务必用 `JAVA_HOME` 指向 JDK 21。
- **agent 无法在运行中的 JVM 内热更新**——重新 attach 新 jar 不会重定义已加载的类（系统 classloader 有缓存）。要生效代码改动，需重启目标 JVM + 重新 attach（或用 `-javaagent` 启动）。
- **`watch_method`/`trace_request` 默认关闭**——需设 `enableInstrumentation=true` 才能用。

---

## 排障

**MCP 客户端（Claude Code）连接失败 "expected object, received undefined"（`capabilities`/`serverInfo`）** —— `initialize` 结果必须同时包含两者（MCP 规范）。已修复（返回 `{"protocolVersion","capabilities":{"tools":{}},"serverInfo":{"name":"obs-agent","version":"0.1.0"}}`）。

**MCP 工具返回 "content expected array, received object" / content 块校验失败** —— `tools/call` 结果必须是 `{"content":[{"type":"text","text":"<json>"}],"isError":false}`（content 是数组、每个块有 `type`）。已修复。

**`search_logs` 返回 "no log source" / `traceId` 一直为 null** —— slf4j 不能被 shade（agent 要用宿主的 slf4j 才能触达 Logback + MDC）。slf4j 是 `compileOnly` 且未重定位。若遇到此问题，检查 shadow 配置。

**浏览器打开 `/chat` -> `{"code":-32001,"message":"unauthorized"}`** —— 浏览器在地址栏导航时无法发送 `Authorization` 头。改用 `http://localhost:9911/chat?token=<你的token>`（接受 query 参数）。

**`trace_request` 返回空 `{"trees":[]}`** —— (1) 它是**两阶段**的：先调 `trace_request`（安装），产生流量，再调 `trace_results`（读取）。安装调用立即返回，**不**捕获。(2) 确认 `enableInstrumentation=true`。(3) 确认 `class_pattern` 正则能匹配（用 FQCN；`.` 匹配任意字符，`*` 不当通配符用）。

**ByteBuddy 跨包访问包私有成员 `IllegalAccessError`** —— advice 内联到其它包的目标类里，访问的成员必须是 `public static`。所有 advice 都用 try/catch 包裹（如 `MethodTracer`）。同包内访问不受此限；跨包则受限于 JVM 的跨包可见性。

**始终用 JDK 21 跑 `./gradlew`**（JDK 17 可编译但工具链锁定 21；JDK 8 不行）。始终 `JAVA_HOME="/d/Program files/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.11+9.1"`。

**重新 attach 第二个 agent 不生效** —— 第一次 attach 的类已被系统 classloader 加载；`loadAgent` 不会重定义它们。重启目标 JVM + 只 attach 一次。

---

## 开发

```bash
# 构建
JAVA_HOME="..." ./gradlew :obs-agent-core:build
# 测试
JAVA_HOME="..." ./gradlew :obs-agent-core:test
# 端到端冒烟（真实 -javaagent attach + MCP）
JAVA_HOME="..." ./gradlew :obs-agent-core:test --tests 'io.obsagent.EndToEndSmokeTest' -Pe2e=true
# shaded agent jar
JAVA_HOME="..." ./gradlew :obs-agent-core:shadowJar
```

目录结构：
- `obs-agent-core/src/main/java/io/obsagent/` —— `AgentPremain`、`config/`、`data/`（环形缓冲 + `model` records）、`source/`（SPI + `injvm/` 实现）、`instr/`（ByteBuddy：servlet/watch/trace）、`mcp/`（`JdkHttpMcpServer`）、`tools/`（`ReadOnlyTools` + `InstrumentingTools`）、`safety/`（`Scrubber` + `Guard`）、`chat/`（`LlmClient` + `ChatEndpoint` + `ChatPage`）。
- `docs/superpowers/specs/` —— 设计规格。
- `docs/superpowers/plans/` —— Phase 1 / Phase 2 / chat+trace 实现计划。
- `.superpowers/sdd/progress.md` —— SDD 执行台账（已 gitignore）。

---

## 如何构建出来的

经 头脑风暴 -> 规格 -> 实现计划 -> 子 agent 驱动开发（12 个 Phase-1 任务 + 4 个 Phase-2/chat-trace 任务），任务实现子 agent + 评审 + 修复。约 40 次提交，29 个主代码 + 20 个测试 Java 文件。在真实 `interview-guide` Spring Boot 后端上实测（动态 attach -> MCP 对话 -> 真实指标 -> `trace_request` 调用树定位慢方法）。

设计规格在 `docs/superpowers/specs/`，实现计划在 `docs/superpowers/plans/`。
