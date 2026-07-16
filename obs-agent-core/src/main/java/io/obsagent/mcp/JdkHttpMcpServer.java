package io.obsagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.function.BiFunction;

public final class JdkHttpMcpServer {
  private static final ObjectMapper M = new ObjectMapper();
  private final int configuredPort;
  private final String token;
  private final BiFunction<String, JsonNode, JsonNode> dispatcher;
  private HttpServer server;
  private ExecutorService executor;

  public JdkHttpMcpServer(int port, String token, BiFunction<String, JsonNode, JsonNode> dispatcher) {
    this.configuredPort = port; this.token = token; this.dispatcher = dispatcher;
  }

  public synchronized void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(configuredPort), 0);
    server.createContext("/mcp", this::handle);
    executor = java.util.concurrent.Executors.newFixedThreadPool(4);
    server.setExecutor(executor);
    server.start();
  }

  public int port() {
    if (server == null) throw new IllegalStateException("server not started");
    return server.getAddress().getPort();
  }

  public synchronized void stop() {
    if (server != null) {
      server.stop(0);
      if (executor != null) executor.shutdownNow();
    }
  }

  private void handle(HttpExchange ex) throws IOException {
    try {
      if (token != null && !token.isBlank()) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String expected = "Bearer " + token;
        if (auth == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), auth.getBytes(StandardCharsets.UTF_8))) {
          write(ex, 401, err("unauthorized", -32001));
          return;
        }
      }
      JsonNode req = M.readTree(ex.getRequestBody());
      String method = req.path("method").asText();
      JsonNode idNode = req.has("id") ? req.get("id") : null;
      // MCP notification (no id): no JSON-RPC response - reply 202 Accepted, empty body.
      if (idNode == null || idNode.isNull()) {
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(202, -1);
        ex.getResponseBody().close();
        return;
      }
      JsonNode result = dispatcher.apply(method, req.path("params"));
      ObjectNode resp = M.createObjectNode().put("jsonrpc", "2.0");
      resp.set("id", idNode);
      if (result != null) resp.set("result", result);
      else resp.set("error", err("method not found: " + method, -32601));
      write(ex, 200, resp);
    } catch (Throwable t) {
      ObjectNode resp = M.createObjectNode().put("jsonrpc", "2.0");
      resp.set("error", err("server error: " + t.getMessage(), -32603));
      write(ex, 200, resp);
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
