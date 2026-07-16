package io.obsagent.source;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SourceRegistryTest {
  @Test
  void returnsRegisteredSourcesAndCapabilityFlags() {
    MetricsSource m = mock(MetricsSource.class);
    TraceSource t = mock(TraceSource.class);
    when(t.supportsDistributed()).thenReturn(false);
    SourceRegistry reg = new SourceRegistry(List.of(m), List.of(), List.of(t), List.of());
    assertThat(reg.hasMetrics()).isTrue();
    assertThat(reg.hasTrace()).isTrue();
    assertThat(reg.hasLog()).isFalse();
    assertThat(reg.hasTopology()).isFalse();
    assertThat(reg.metrics()).isSameAs(m);
    assertThat(reg.trace().supportsDistributed()).isFalse();
  }
}
