package io.obsagent.safety;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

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
}
