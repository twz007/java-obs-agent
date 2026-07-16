package io.obsagent;

import io.obsagent.data.*;
import io.obsagent.mcp.JdkHttpMcpServer;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

class AgentPremainTest {
  @Test
  void premainWiresContextAndStartsMcpServer() throws Exception {
    AgentPremain.Context ctx = AgentPremain.buildAndStart("port=0,token=tok", null);
    assertThat(ctx.getRegistry().hasMetrics()).isTrue();
    assertThat(ctx.getRegistry().hasLog()).isTrue();        // logback on test cp
    assertThat(ctx.getTools().list().size()).isGreaterThanOrEqualTo(6);
    assertThat(ctx.getMcpServer().port()).isGreaterThan(0);
    ctx.getMcpServer().stop();
  }
}
