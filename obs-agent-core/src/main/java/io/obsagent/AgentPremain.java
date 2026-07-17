package io.obsagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.obsagent.chat.ChatEndpoint;
import io.obsagent.chat.LlmClient;
import io.obsagent.config.AgentConfig;
import io.obsagent.data.ErrorRing;
import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.SlowCallRing;
import io.obsagent.instr.MethodInstrumenter;
import io.obsagent.instr.MethodTracer;
import io.obsagent.instr.ServletMetricsInstrumentation;
import io.obsagent.mcp.JdkHttpMcpServer;
import io.obsagent.safety.PermissionGuard;
import io.obsagent.safety.SensitiveScrubber;
import io.obsagent.source.SourceRegistry;
import io.obsagent.source.injvm.InJvmLogSource;
import io.obsagent.source.injvm.InJvmMetricsSource;
import io.obsagent.source.injvm.InJvmTopologySource;
import io.obsagent.source.injvm.LogCaptureAppender;
import io.obsagent.source.injvm.ThreadSnapshotService;
import io.obsagent.tools.InstrumentingTools;
import io.obsagent.tools.ReadOnlyTools;
import io.obsagent.tools.ToolRegistry;
import java.lang.instrument.Instrumentation;
import java.util.List;
import java.util.function.BiFunction;

public final class AgentPremain {
  private static final ObjectMapper M = new ObjectMapper();

  public static void premain(String args, Instrumentation inst) {
    try { buildAndStart(args, inst); }
    catch (Throwable t) { System.err.println("[obs-agent] startup failed: " + t); }
  }

  /** Dynamic attach entry point (VirtualMachine.loadAgent). Same startup as premain. */
  public static void agentmain(String args, Instrumentation inst) {
    premain(args, inst);
  }

  private static ObjectNode textBlock(String text) {
    ObjectNode b = M.createObjectNode();
    b.put("type", "text");
    b.put("text", text);
    return b;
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

    MethodInstrumenter methodInstrumenter = null;
    MethodTracer methodTracer = null;
    if (inst != null) {
      methodInstrumenter = new MethodInstrumenter(inst, System::currentTimeMillis);
      methodTracer = new MethodTracer(inst, System::currentTimeMillis);
      InstrumentingTools.registerWatchMethod(tools, methodInstrumenter, guard, scrub);
      InstrumentingTools.registerTraceRequest(tools, methodTracer, guard, scrub);
    }

    BiFunction<String, JsonNode, JsonNode> dispatcher = (method, params) -> {
      if ("initialize".equals(method)) {
        String proto = params != null && params.has("protocolVersion")
            ? params.path("protocolVersion").asText("2024-11-05") : "2024-11-05";
        ObjectNode init = M.createObjectNode();
        init.put("protocolVersion", proto);
        init.putObject("capabilities").putObject("tools");
        ObjectNode info = init.putObject("serverInfo");
        info.put("name", "obs-agent").put("version", "0.1.0");
        return init;
      }
      if ("tools/list".equals(method)) return tools.toolsListJson();
      if ("tools/call".equals(method)) {
        String toolName = params.path("name").asText();
        var decision = guard.allow(toolName);
        ObjectNode callResult = M.createObjectNode();
        callResult.put("isError", false);
        com.fasterxml.jackson.databind.node.ArrayNode content = callResult.putArray("content");
        try {
          if (!decision.allowed()) {
            callResult.put("isError", true);
            content.add(textBlock(decision.reason()));
          } else {
            JsonNode result = tools.call(toolName, params.path("arguments"));
            result = scrub.scrubJson(result);
            content.add(textBlock(M.writeValueAsString(result)));
          }
        } catch (Throwable t) {
          callResult.put("isError", true);
          content.add(textBlock("tool error: " + t.getMessage()));
        }
        return callResult;
      }
      return null;
    };
    JdkHttpMcpServer server = new JdkHttpMcpServer(cfg.getHost(), cfg.getPort(), cfg.getToken(), dispatcher);
    if (cfg.isChatEnabled()) {
      LlmClient llm = new LlmClient(
        cfg.getChatBaseUrl(),
        cfg.getChatApiKey(),
        cfg.getChatModel()
      );
      ChatEndpoint chatEndpoint = new ChatEndpoint(
        llm,
        tools,
        guard,
        scrub,
        "You are an observability assistant. Use the provided tools to answer questions about the application's performance, logs, and behavior."
      );
      server.setChatHandler(chatEndpoint::handle);
    }
    server.start();

    if (inst != null) ServletMetricsInstrumentation.install(inst, metrics, slow, errors, cfg.getSlowThreshold());

    Context ctx = new Context(cfg, reg, tools, server, guard, scrub, methodInstrumenter, methodTracer);
    return ctx;
  }

  public static final class Context {
    private final AgentConfig cfg;
    private final SourceRegistry registry;
    private final ToolRegistry tools;
    private final JdkHttpMcpServer mcpServer;
    private final PermissionGuard guard;
    private final SensitiveScrubber scrubber;
    private final MethodInstrumenter methodInstrumenter;
    private final MethodTracer methodTracer;
    public Context(AgentConfig c, SourceRegistry r, ToolRegistry t, JdkHttpMcpServer s,
        PermissionGuard g, SensitiveScrubber sc, MethodInstrumenter mi, MethodTracer mt) {
      this.cfg=c; this.registry=r; this.tools=t; this.mcpServer=s; this.guard=g; this.scrubber=sc; this.methodInstrumenter=mi; this.methodTracer=mt;
    }
    public SourceRegistry getRegistry() { return registry; }
    public ToolRegistry getTools() { return tools; }
    public JdkHttpMcpServer getMcpServer() { return mcpServer; }
    public PermissionGuard getGuard() { return guard; }
    public SensitiveScrubber getScrubber() { return scrubber; }
    public AgentConfig getConfig() { return cfg; }
    public MethodInstrumenter getMethodInstrumenter() { return methodInstrumenter; }
    public MethodTracer getMethodTracer() { return methodTracer; }
  }
}
