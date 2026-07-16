package io.obsagent.safety;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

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
  public JsonNode scrubJson(JsonNode node) {
    if (node == null) return null;
    if (node.isObject()) {
      ObjectNode copy = node.deepCopy();
      copy.fields().forEachRemaining(entry -> {
        copy.set(entry.getKey(), scrubJson(entry.getValue()));
      });
      return copy;
    } else if (node.isArray()) {
      ArrayNode copy = node.deepCopy();
      for (int i = 0; i < copy.size(); i++) {
        copy.set(i, scrubJson(copy.get(i)));
      }
      return copy;
    } else if (node.isTextual()) {
      return new TextNode(scrub(node.asText()));
    } else {
      return node.deepCopy();
    }
  }
}
