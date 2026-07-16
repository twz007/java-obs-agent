package io.obsagent.data;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

public final class RequestMetricsRingBuffer {
  private final Duration window;
  private final Duration bucket;
  private final int maxSamplesPerRoute;
  private final LongSupplier clock;
  private final ConcurrentHashMap<String, RouteState> routes = new ConcurrentHashMap<>();

  private static final class RouteState {
    final Deque<long[]> buckets = new LinkedList<>(); // [bucketStartMs, count, errCount]
    final Deque<Long> latencies = new LinkedList<>(); // ms
  }

  public RequestMetricsRingBuffer(Duration window, Duration bucket, int maxSamplesPerRoute, LongSupplier clock) {
    this.window = window; this.bucket = bucket; this.maxSamplesPerRoute = maxSamplesPerRoute;
    this.clock = clock;
  }

  public void record(String route, long latencyNanos, int status, String error) {
    RouteState st = routes.computeIfAbsent(route, k -> new RouteState());
    synchronized (st) {
      long nowMs = clock.getAsLong();
      long bucketStart = nowMs - (nowMs % bucket.toMillis());
      long[] lastBucket = st.buckets.peekLast();
      if (lastBucket != null && lastBucket[0] == bucketStart) {
        lastBucket[1]++;
        if (error != null) lastBucket[2]++;
      } else {
        st.buckets.addLast(new long[]{bucketStart, 1, error != null ? 1 : 0});
      }
      st.latencies.addLast(latencyNanos / 1_000_000);
      // cap latency reservoir
      while (st.latencies.size() > maxSamplesPerRoute) st.latencies.pollFirst();
      evict(st, nowMs);
    }
  }

  private void evict(RouteState st, long nowMs) {
    long cutoff = nowMs - window.toMillis();
    while (!st.buckets.isEmpty() && st.buckets.peekFirst()[0] < cutoff) st.buckets.pollFirst();
  }

  public model.MetricsSnapshot snapshot(String route, Duration queryWindow) {
    RouteState st = routes.get(route);
    if (st == null) return new model.MetricsSnapshot(route, 0, 0, 0, 0, 0, 0);
    synchronized (st) {
      long nowMs = clock.getAsLong();
      long cutoff = nowMs - Math.min(queryWindow.toMillis(), window.toMillis());
      long count = 0, errCount = 0;
      for (long[] b : st.buckets) if (b[0] >= cutoff) { count += b[1]; errCount += b[2]; }
      double qps = queryWindow.toSeconds() > 0 ? (double) count / queryWindow.toSeconds() : 0;
      List<Long> lats = new ArrayList<>(st.latencies);
      java.util.Collections.sort(lats);
      return new model.MetricsSnapshot(route, count, errCount, qps,
        percentile(lats, 0.50), percentile(lats, 0.95), percentile(lats, 0.99));
    }
  }

  private static double percentile(List<Long> sorted, double q) {
    if (sorted.isEmpty()) return 0;
    int idx = (int) Math.ceil(q * sorted.size()) - 1;
    idx = Math.max(0, Math.min(sorted.size() - 1, idx));
    return sorted.get(idx);
  }

  public List<model.Route> knownRoutes() {
    List<model.Route> out = new ArrayList<>();
    for (Map.Entry<String, RouteState> e : routes.entrySet()) {
      var snap = snapshot(e.getKey(), window);
      out.add(new model.Route(e.getKey(), snap.count(),
          snap.count() > 0 ? (double) snap.errorCount() / snap.count() : 0, snap.p95Ms()));
    }
    return out;
  }

  // Package-private for testing only
  int bucketCount(String route) {
    RouteState st = routes.get(route);
    if (st == null) return 0;
    synchronized (st) {
      return st.buckets.size();
    }
  }
}
