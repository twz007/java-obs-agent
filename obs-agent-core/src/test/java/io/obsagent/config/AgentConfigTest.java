package io.obsagent.config;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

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
}
