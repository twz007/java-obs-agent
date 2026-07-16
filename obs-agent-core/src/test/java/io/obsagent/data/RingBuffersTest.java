package io.obsagent.data;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class RingBuffersTest {
  private final AtomicLong now = new AtomicLong(0);
  private final java.util.function.LongSupplier clock = now::get;

  @Test
  void ringBufferComputesPercentilesAndEvictsOldBuckets() {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60),
        Duration.ofSeconds(1), 1000, clock);
    // 5 calls at t=0, 3 errors, latencies 10..50ms
    long base = 1_000_000L; // 1ms in ns scaled later
    for (int i = 1; i <= 5; i++) rb.record("/x", i * 10_000_000L, 200, i > 2 ? "boom" : null);
    var snap = rb.snapshot("/x", Duration.ofSeconds(60));
    assertThat(snap.count()).isEqualTo(5);
    assertThat(snap.errorCount()).isEqualTo(3);
    // p95 over [10,20,30,40,50]ms
    assertThat(snap.p95Ms()).isBetween(40.0, 50.0);

    // advance time beyond window -> old buckets evicted
    now.set(70_000);
    var snap2 = rb.snapshot("/x", Duration.ofSeconds(60));
    assertThat(snap2.count()).isZero();
  }

  @Test
  void slowAndErrorRingsKeepMostRecent() {
    SlowCallRing slow = new SlowCallRing(3, clock);
    ErrorRing err = new ErrorRing(3, clock);
    for (int i = 0; i < 5; i++) {
      slow.add(new model.SlowCall("/x", 100 + i, "t" + i, i));
      err.add(new model.ErrorRecord("/x", "Ex", "t" + i, i, "m" + i));
    }
    assertThat(slow.recent(10)).hasSize(3);
    assertThat(slow.recent(10).get(0).traceId()).isEqualTo("t4"); // most recent first
    assertThat(err.recent(10)).hasSize(3);
  }
}
