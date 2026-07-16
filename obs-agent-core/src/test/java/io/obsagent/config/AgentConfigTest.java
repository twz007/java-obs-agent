package io.obsagent.config;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentConfigTest {
  @Test
  void parsesCommaArgsAndAppliesDefaults() {
    AgentConfig c = AgentConfig.parse("port=9000,token=sek,window=300s,enableInstrumentation=true");
    assertThat(c.getPort()).isEqualTo(9000);
    assertThat(c.getToken()).isEqualTo("sek");
    assertThat(c.getWindow()).isEqualTo(Duration.ofSeconds(300));
    assertThat(c.isEnableInstrumentation()).isTrue();
    // defaults
    assertThat(c.getBucket()).isEqualTo(Duration.ofSeconds(1));
    assertThat(c.getSlowThreshold()).isEqualTo(Duration.ofMillis(500));
    assertThat(c.getLogBuffer()).isEqualTo(2000);
    assertThat(c.getWatchLimit()).isEqualTo(10);
    assertThat(c.getWatchTtl()).isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  void nullArgsUsesDefaults() {
    AgentConfig c = AgentConfig.parse(null);
    assertThat(c.getPort()).isEqualTo(9000);
    assertThat(c.isEnableInstrumentation()).isFalse();
  }

  @Test
  void envOverridesArgs() {
    AgentConfig c = AgentConfig.parseWithEnv("port=9000", env -> "OBSAGENT_PORT".equals(env) ? "7070" : null);
    // parseWithEnv(args, lookup): when an OBSAGENT_<UPPER> env var is present it overrides
    assertThat(c.getPort()).isEqualTo(7070);
  }

  @Test
  void scrubPatternsIsImmutable() {
    AgentConfig c = AgentConfig.parse("scrubPatterns=a;b");
    assertThat(c.getScrubPatterns()).containsExactly("a", "b");
    assertThatThrownBy(() -> c.getScrubPatterns().add("c"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> c.getScrubPatterns().set(0, "x"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void invalidValueThrowsWithKeyAndValue() {
    assertThatThrownBy(() -> AgentConfig.parse("port=abc"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("port")
        .hasMessageContaining("abc");

    assertThatThrownBy(() -> AgentConfig.parse("window=xyz"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("window")
        .hasMessageContaining("xyz");

    assertThatThrownBy(() -> AgentConfig.parseWithEnv("port=1234", env -> "OBSAGENT_PORT".equals(env) ? "invalid" : null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("OBSAGENT_PORT")
        .hasMessageContaining("invalid");
  }
}
