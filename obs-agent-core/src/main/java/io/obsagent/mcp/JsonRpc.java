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
