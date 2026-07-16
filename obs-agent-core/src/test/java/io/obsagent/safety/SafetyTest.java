package io.obsagent.safety;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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

  @Test
  void scrubJsonScrubsStringLeaves() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    String inputJson = """
      {
        "nested": {
          "secret": "token=secret123",
          "number": 42
        },
        "array": [
          "message=secret456",
          123,
          { "inner": "key=secret789" }
        ]
      }
      """;
    JsonNode inputNode = mapper.readTree(inputJson);
    JsonNode originalInput = inputNode.deepCopy();

    SensitiveScrubber scrubber = new SensitiveScrubber(List.of("secret\\d+"));
    JsonNode result = scrubber.scrubJson(inputNode);

    // Verify input is unchanged
    assertThat(inputNode).isEqualTo(originalInput);

    // Verify result is scrubbed
    assertThat(result.path("nested").path("secret").asText()).isEqualTo("token=***");
    assertThat(result.path("nested").path("number").asInt()).isEqualTo(42);
    assertThat(result.path("array").get(0).asText()).isEqualTo("message=***");
    assertThat(result.path("array").get(1).asInt()).isEqualTo(123);
    assertThat(result.path("array").get(2).path("inner").asText()).isEqualTo("key=***");
  }
}