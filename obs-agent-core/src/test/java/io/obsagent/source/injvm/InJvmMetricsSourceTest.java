package io.obsagent.source.injvm;

import io.obsagent.data.*;
import io.obsagent.data.model;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class InJvmMetricsSourceTest {
  @Test
  void readsFromRingBuffers() {
    AtomicLong now = new AtomicLong(0);
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, now::get);
    SlowCallRing slow = new SlowCallRing(10);
    ErrorRing err = new ErrorRing(10);
    rb.record("/o", 5_000_000L, 200, null);
    slow.add(new model.SlowCall("/o", 5, "t1", 0));
    err.add(new model.ErrorRecord("/o", "Ex", "t1", 0, "m"));

    InJvmMetricsSource s = new InJvmMetricsSource(rb, slow, err);
    assertThat(s.recentMetrics(null, "/o", Duration.ofSeconds(60)).count()).isEqualTo(1);
    assertThat(s.slowCalls(5)).hasSize(1);
    assertThat(s.recentErrors(5)).hasSize(1);
  }
}
