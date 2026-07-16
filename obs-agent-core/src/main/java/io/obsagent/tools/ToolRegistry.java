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
