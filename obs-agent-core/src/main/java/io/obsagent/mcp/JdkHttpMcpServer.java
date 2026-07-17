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
import java.util.function.Function;

public final class JdkHttpMcpServer {
  private static final ObjectMapper M = new ObjectMapper();
  private static final int MAX_BODY_BYTES = 2 * 1024 * 1024; // 2MB request-body cap (DoS hardening)
  private final int configuredPort;
  private final String host;
  private final String token;
  private final BiFunction<String, JsonNode, JsonNode> dispatcher;
  private Function<JsonNode, JsonNode> chatHandler;
  private HttpServer server;
  private ExecutorService executor;

  public JdkHttpMcpServer(int port, String token, BiFunction<String, JsonNode, JsonNode> dispatcher) {
    this("127.0.0.1", port, token, dispatcher);
  }

  public JdkHttpMcpServer(String host, int port, String token, BiFunction<String, JsonNode, JsonNode> dispatcher) {
    this.host = (host == null || host.isBlank()) ? "127.0.0.1" : host;
    this.configuredPort = port; this.token = token; this.dispatcher = dispatcher;
  }

  public void setChatHandler(Function<JsonNode, JsonNode> handler) {
    this.chatHandler = handler;
  }

  public synchronized void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(host, configuredPort), 0);
    server.createContext("/mcp", this::handle);
    server.createContext("/chat", this::handleChat);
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

  private void handleChat(HttpExchange ex) throws IOException {
    try {
      if (token != null && !token.isBlank()) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String expected = "Bearer " + token;
        boolean authed = auth != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), auth.getBytes(StandardCharsets.UTF_8));
        if (!authed) {
          // also accept ?token= query param (browser GET of the UI page can't send a Bearer header)
          String query = ex.getRequestURI().getQuery();
          if (query != null) {
            for (String pair : query.split("&")) {
              int eq = pair.indexOf('=');
              if (eq > 0 && "token".equals(pair.substring(0, eq))
                  && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8))) {
                authed = true; break;
              }
            }
          }
        }
        if (!authed) { write(ex, 401, err("unauthorized", -32001)); return; }
      }
      if (chatHandler == null) {
        write(ex, 404, err("chat not enabled (configure chat.apiKey)", -32601));
        return;
      }
      if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
        byte[] html = io.obsagent.chat.ChatPage.render(token).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(200, html.length);
        try (java.io.OutputStream os = ex.getResponseBody()) { os.write(html); }
        return;
      }
      JsonNode req = readJson(ex);
      JsonNode result = chatHandler.apply(req);
      write(ex, 200, result);
    } catch (Throwable t) {
      t.printStackTrace(System.err);
      ObjectNode resp = M.createObjectNode();
      resp.set("error", err("server error", -32603));
      write(ex, 200, resp);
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
      JsonNode req = readJson(ex);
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
      t.printStackTrace(System.err);
      ObjectNode resp = M.createObjectNode().put("jsonrpc", "2.0");
      resp.set("error", err("server error", -32603));
      write(ex, 200, resp);
    }
  }

  private ObjectNode err(String msg, int code) {
    return M.createObjectNode().put("code", code).put("message", msg);
  }

  private static JsonNode readJson(HttpExchange ex) throws IOException {
    byte[] body = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length > MAX_BODY_BYTES) {
      throw new IOException("request body too large (limit " + MAX_BODY_BYTES + " bytes)");
    }
    return M.readTree(body);
  }

  private void write(HttpExchange ex, int code, JsonNode body) throws IOException {
    byte[] out = M.writeValueAsBytes(body);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(code, out.length);
    try (OutputStream os = ex.getResponseBody()) { os.write(out); }
  }
}
