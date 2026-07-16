# java-obs-agent — 设计文档

- **日期**: 2026-07-16
- **状态**: Draft（待评审）
- **仓库**: `E:\workspace\java-obs-agent`
- **代号**: java-obs-agent（工作名，可改）

---

## 1. 背景与动机

用户想要一个**自建、可 attach 到任意 Java 服务、对话式、又能跨业务域**的可观测 sidecar。市面现状各有缺口：

| 工具 | 形态 | 缺什么 |
|---|---|---|
| Arthas | JVM 内按需 attach | 无聚合指标、无分布式链路、无 AI 对话、无业务域 |
| SkyWalking | Java agent 常驻 + OAP | 无对话 agent；所谓 "AI" 仅 R3（RESTful URL 归一化，非 LLM） |
| Datadog Bits AI | SaaS 平台级 | 非自建、必须灌进 Datadog、平台级而非可 attach 的单服务 sidecar |
| New Relic / Dynatrace / Grafana / Splunk / Honeycomb | SaaS 平台级 | 同上，绑自家后端 |
| HyperDX（9.7k★）/ DeepFlow（4.2k★） | 开源底座 | 对话/agent 层很薄 |

**空白**：一个自建、可丢到任意 Java 服务、对话式、进程内即可用、又能演进到跨服务业务链路的 sidecar agent。本仓库就是建它。

## 2. 目标与非目标（Phase 1）

### Goals
- 单个 `-javaagent` jar，丢到任意 Java（Servlet）服务即用，零代码改动：`java -javaagent:obs-agent.jar=... -jar your-app.jar`。
- 通过 MCP 对话，获取本服务：实时请求量/分布/耗时/慢调用/异常/日志/线程/方法级诊断。
- 数据全部进程内（环形缓冲），**零外部存储依赖**。
- 留好 Source SPI，Phase 3 可**零改工具**地插入 SkyWalking 分布式 trace。
- LLM 无关：默认只暴露 MCP，BYO 客户端（Claude Code/Cursor/自带 ChatClient）；可选内置 chat（BYO key）。
- 框架无关核心 + 可选 Spring Boot 适配器。

### Non-goals（Phase 1）
- 不做持久存储、告警、历史查询（Phase 2）。
- 不做跨服务/分布式 trace（Phase 3）。
- 不绑死 Spring（核心框架无关，Spring 仅可选适配器）。
- 不内置 LLM 模型/不强制某 provider。
- 不覆盖非 Servlet（WebFlux/Netty 响应式）—— 列为已知限制，Phase 1.5 再处理。

## 3. 关键决策（brainstorm 结论）

| # | 决策点 | 选择 |
|---|---|---|
| D1 | 数据来源 | 混合：进程内诊断 +（后续）可选后端 |
| D2 | Phase 1 范围 | 进程内诊断 + 最近 N 分钟指标，零外部存储 |
| D3 | sidecar 形态 | 常驻 `-javaagent` + MCP |
| D4 | 框架范围 | 框架无关核心 + 可选 Spring 适配器 |
| D5 | 对话层 | MCP（LLM 无关）为主 + 可选内置 chat（BYO key） |
| D6 | 后端扩展口 | 分层 Source SPI（Metrics/Log/Trace/Topology）+ 能力位 |
| D7 | SkyWalking 关系 | 消费（查 OAP GraphQL/REST），不自建后端、不做 span 生产者 |

## 4. 架构

三产物分层：

```
┌──────────────────────────────────────────────────────┐
│  LLM 客户端 (BYO): Claude Code / Cursor /             │
│  obs-agent-cli / 宿主应用自己的 ChatClient            │
└──────────────────┬───────────────────────────────────┘
                   │ MCP (SSE/stdio), token 鉴权
┌──────────────────▼───────────────────────────────────┐
│  obs-agent-core  (-javaagent, 跑在目标 JVM 内)        │
│  ┌───────────┐  ┌────────────┐  ┌─────────────────┐  │
│  │ MCP server│  │ ChatEndpoint│  │  ToolRegistry   │  │
│  │ (LLM无关)│  │ (可选,BYOkey)│  │ (工具,依赖 SPI) │  │
│  └───────────┘  └────────────┘  └────────┬────────┘  │
│  ┌───────────────────────────────────────▼─────────┐ │
│  │ Source SPI（扩展口）                              │ │
│  │ MetricsSource / LogSource /                       │ │
│  │ TraceSource / TopologySource                     │ │
│  └──────────────────────┬────────────────────────────┘ │
│  ┌──────────────────────▼──────────────────────────┐  │
│  │ Phase 1 实现：InJvm*Source                       │  │
│  │ RequestMetricsRing / SlowCallRing / ErrorRing    │  │
│  │ LogRing(Logback) / ThreadSnapshot(JMX) /          │  │
│  │ ByteBuddy 方法织入(watch/trace)                   │  │
│  └──────────────────────────────────────────────────┘  │
│  ┌──────────────────────────────────────────────────┐ │
│  │ 织入层 (ByteBuddy, 隔离 classloader + shaded 依赖) │ │
│  └──────────────────────────────────────────────────┘ │
└───────────────────────┬──────────────────────────────┘
            (可选) ┌────▼──────────────────────────────┐
                   │ obs-agent-spring (Spring Boot starter)│
                   │ 路由模板名 / Actuator / Micrometer    │
                   │ traceId / 可选 Spring AI @Tool        │
                   └─────────────────────────────────────┘
                   (后续) ┌────▼──────────────────────┐
                          │ obs-agent-cli (聊天客户端) │
                          └───────────────────────────┘
```

**形态**：`java -javaagent:obs-agent.jar=port=9000,token=xxx -jar your-app.jar`。

## 5. 组件

| 组件 | 产物 | 职责 | 实现 |
|---|---|---|---|
| `AgentPremain` | core | `-javaagent` 入口 | ByteBuddy `AgentBuilder`；**隔离 classloader + shaded 依赖**，不污染宿主 classpath（头号工程风险） |
| `ServletMetricsAdvice` | core | 按 HTTP 路由采 count/延迟/状态/异常 | ByteBuddy 织入 Servlet `Filter`/`service` |
| `RequestMetricsRingBuffer` / `SlowCallRing` / `ErrorRing` | core | 最近 N 分钟指标，带 traceId | 时间桶 + O(1) 写入 + 自动驱逐 |
| `LogCaptureAppender` | core | 最近 N 条日志，带 MDC(traceId/level) | 运行时挂载 Logback appender；无 Logback 则 no-op |
| `ThreadSnapshot` | core | 线程 CPU top/死锁/阻塞 | `ThreadMXBean`（JMX），零织入 |
| `MethodInstrumenter` | core | `watch_method`/`trace_request` | ByteBuddy 按需织入，N 次或 TTL 后自动卸载（Arthas `watch`/`trace` 同款） |
| `SourceRegistry` | core | 按 SPI 解析可用 Source，能力位查询 | 启动装配，热插拔（Phase 2+） |
| `ToolRegistry` | core | 工具实现一次双注册 | MCP 工具 = 内置 chat function tools |
| `McpServer` | core | 对外 MCP（SSE/stdio） | 内嵌 JDK `HttpServer`（避免依赖冲突）+ token 鉴权 |
| `ChatEndpoint` | core（可选） | 内置对话 | OpenAI-compatible 客户端 + SSE 流式；未配 key 则不启用 |
| `SensitiveScrubber` | core | 方法参数/日志脱敏 | 可配正则，脱敏后再给 LLM |
| `PermissionGuard` | core | 工具分级 + 限流 + TTL | 只读自动放行；织入类工具默认关 + 限流 + TTL 自动关 |
| `AgentConfig` | core | 集中配置 | agent args + 可选 yaml/env，无宿主依赖 |
| `SpringAdapter` | spring（可选） | 更深 Spring 集成 | auto-config：路由模板名/Actuator/Micrometer traceId |

## 6. Source SPI（扩展口，D6）

工具只依赖 SPI，不直连 ring buffer。Phase 1 提供 in-JVM 实现；Phase 3 提供后端实现，**工具签名不变**。

### 接口（草案）

```java
interface MetricsSource {
  MetricsSnapshot recentMetrics(String service, String route, Duration window);
  List<SlowCall> slowCalls(int top);
  List<ErrorRecord> recentErrors(int top);
}

interface LogSource {
  List<LogEvent> searchLogs(String query, Level level, String traceId, int limit);
}

interface TraceSource {
  /** 本 JVM 方法级 trace（ByteBuddy），Phase 1 永远支持 */
  MethodTree traceRequest(String traceId, Duration window);
  /** 分布式 trace，仅 Phase 3 后端源支持 */
  default boolean supportsDistributed() { return false; }
  default DistributedTrace distributedTrace(String traceId) {
    throw new UnsupportedOperationException("distributed trace source not configured");
  }
}

interface TopologySource {
  List<Route> knownRoutes();
  default boolean supportsServiceTopology() { return false; }
  default ServiceTopology serviceTopology(String operationId, Duration window) {
    throw new UnsupportedOperationException("topology source not configured");
  }
}
```

### 实现矩阵

| Source | Phase 1（in-JVM） | Phase 3（SkyWalking，消费 OAP） |
|---|---|---|
| `MetricsSource` | `InJvmMetricsSource`（ring） | `SkyWalkingMetricsSource`（任意服务/任意时间窗/端点指标） |
| `LogSource` | `InJvmLogSource`（Logback ring） | 可叠 `LokiLogSource`/`EsLogSource`（跨服务日志） |
| `TraceSource` | `InJvmTraceSource`（ByteBuddy 方法树，`supportsDistributed()=false`） | `SkyWalkingTraceSource`（`supportsDistributed()=true`） |
| `TopologySource` | `InJvmTopologySource`（已知路由） | `SkyWalkingTopologySource`（`supportsServiceTopology()=true`，服务依赖图 + 业务链路） |

### 能力降级

- 工具启动时查 `SourceRegistry`：若某 Source 未配置，对应工具从 MCP 工具列表中**不暴露**，或暴露但返回"未配置该数据源"。
- 价值：Phase 1 与 Phase 3 能在同一 agent 共存——`distributed_trace` 定位链路哪段慢（SkyWalking 广度）→ `trace_request` 钻到该段在本服务的方法级（ByteBuddy 深度）。**Arthas + SkyWalking 合体**。

## 7. MCP 工具集

**Phase 1（in-JVM Source 全支持）**：
- `get_routes()` — 列已知路由 + 当前健康概览（帮 LLM 知道问什么）
- `recent_metrics(route?, window)` — per-route QPS / p50/p95/p99 / 错误率
- `slow_calls(top)` — 最慢近期请求，带 traceId
- `recent_errors(top)` — 近期异常，带路由/traceId/堆栈摘要
- `search_logs(query, level?, traceId?)` — 查进程内日志环
- `thread_dump(top, by=cpu|blocked)` — 线程 CPU top/死锁/阻塞
- `watch_method(class, method, limit, ttl)` — ByteBuddy 按需织入，抓参数/返回/耗时/异常
- `trace_request(traceId)` — 单请求本 JVM 方法调用树

**能力位门控（Phase 3 才出现）**：
- `distributed_trace(traceId)` — 仅当 `TraceSource.supportsDistributed()`
- `service_topology(operationId, window)` — 仅当 `TopologySource.supportsServiceTopology()`

## 8. 端到端数据流（验证北极星）

任意 Java 服务上 `-javaagent`，Claude Code 连 MCP，问"为什么 `/api/order/create` 最近慢了？"：

1. `recent_metrics("/api/order/create")` → p95 从 200ms 跳到 1.8s
2. `slow_calls(5)` → 3 条慢调用，traceId=t1,t2,t3
3. `trace_request("t1")` → ByteBuddy 织入 `OrderService.*`，发现 `PaymentClient.charge` 占 1.5s
4. `search_logs(traceId="t1", level="WARN")` → 命中 Payment 超时日志
5. 答案："/api/order/create 慢根因是下游 `PaymentClient.charge` 超时 1.5s（traceId t1），非本服务 CPU/DB 问题。"

该链路在**任何 Java 服务**上跑通 + 零外部存储 = 想法验证通过。

## 9. 安全与开销

- **工具分级**：只读（metrics/slow/errors/logs/threads/get_routes）自动放行；**织入类**（watch_method/trace_request）默认关闭，需配置开启 + 限流 + TTL 自动卸载 + 捕获次数上限。
- **脱敏**：方法参数、日志在送给 LLM 前过 `SensitiveScrubber`（可配正则，token/PII/密钥）。
- **鉴权**：MCP server token，防内网任意人对话/窥探；可选绑定本机回环。
- **开销预算**：常驻织入走采样（默认 1/N），ring buffer 定容；目标 **<1–2% CPU**、可控堆。压测写进验证。
- **JVM 安全**：`watch_method` 等能力需显式 `--enable-instrumentation` 启动，默认只读。

## 10. 配置（AgentConfig）

集中、无宿主依赖。来源优先级：agent args > 环境变量 > 可选 yaml。

```
port=9000               # MCP/HTTP 端口
token=xxx               # 鉴权 token（必填才暴露）
window=300s             # 指标/日志保留窗口
bucket=1s               # 指标时间桶
slowThreshold=500ms     # 慢调用阈值
logBuffer=2000          # 日志环大小
enableInstrumentation=false  # 织入类工具总开关
watchLimit=10           # watch 单次最大捕获
watchTtl=60s            # watch 自动卸载
scrubPatterns=...       # 脱敏正则（逗号分隔）
chat.apiKey=            # 内置 chat（留空则仅 MCP）
chat.base_url=          # OpenAI-compatible
chat.model=
```

## 11. 测试与验证

- **单元**：环形缓冲时间窗驱逐、工具序列化、脱敏、配置解析、SPI 能力位。
- **集成**：测试用 sample servlet app + `-javaagent` 起来，断言指标/日志/工具正确（H2/嵌入式无外部依赖）。
- **想法验证 demo**：sample app + 脚本化故障（注入慢方法 / 抛异常 / 慢下游），LLM agent 或**录制好的工具调用序列**（不依赖真实 LLM）正确诊断 → 证明想法。这是"如何验证"的答案。
- **性能**：基准压测常驻织入开销（目标 <1–2% CPU）。
- **SPI 插入验证**：测试用 stub 后端 Source（实现 `supportsDistributed()=true`），确认 `distributed_trace`/`service_topology` 工具自动出现、降级正确——证明 Phase 3 零改工具可插入。

## 12. 分阶段路线

- **Phase 1（本 spec）**：core `-javaagent`（Servlet 指标 + Logback + JMX + ByteBuddy watch/trace + Source SPI + in-JVM 实现 + MCP + 脱敏 + 鉴权）+ sample demo app + 验证脚本。Spring 适配器 + 内置 chat 作为可选尾随。
- **Phase 2**：可插拔持久存储 + 告警（阈值/异常）+ 历史查询；`MetricsSource`/`LogSource` 加后端实现。
- **Phase 3**：`SkyWalkingTraceSource` + `SkyWalkingTopologySource`（消费 OAP）+ `distributed_trace`/`service_topology` 工具；跨服务业务链路（下单→支付）根因。

## 13. 风险与对策

| 风险 | 对策 |
|---|---|
| `-javaagent` 污染宿主 classpath / 依赖冲突 | 隔离 classloader + shaded 依赖；内嵌用 JDK `HttpServer` 避免引 Netty |
| 常驻织入开销 | 采样 + 定容 ring + TTL；默认只读，织入需显式开 |
| 响应式（WebFlux/Netty）不是 Servlet | Phase 1 限制为 Servlet；Phase 1.5 加 reactive 适配（基于 Reactor 上下文） |
| LLM 成本/幻觉 | 工具返回结构化数据，LLM 只做编排与归纳；脱敏降敏感面 |
| 生产安全 | token 鉴权 + 默认回环 + 织入总开关 + 脱敏 + 审计日志 |
| Servlet 路由名拿不到模板 | 无 Spring 时回退到按 URI 前缀聚类；Spring 适配器取 `HandlerMapping` 模板 |

## 14. 开放问题 / 待定

- **采样率默认值**与各服务 QPS 的关系，需在 sample app 上实测后定。
- **MCP 传输**优先 SSE 还是 stdio（SSE 利于远程客户端，stdio 利于 Claude Code 本地）。倾向 SSE 为主、stdio 可选。
- **内置 chat 的 provider 抽象**：是否复用一套通用 OpenAI-compatible 接口即可覆盖主流（GLM/Ark、OpenAI、DeepSeek 等）。倾向是。
- **仓库代号** java-obs-agent 是否最终采用，待用户定。
