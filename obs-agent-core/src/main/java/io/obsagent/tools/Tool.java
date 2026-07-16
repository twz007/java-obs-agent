package io.obsagent.tools;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.Function;
public record Tool(String name, String description, JsonNode inputSchema,
    Function<JsonNode, JsonNode> handler) {}
