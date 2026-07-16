package io.obsagent.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.LongSupplier;

public final class SlowCallRing {
  private final int cap;
  private final LongSupplier clock;
  private final Deque<model.SlowCall> deque = new ArrayDeque<>();
  public SlowCallRing(int cap, LongSupplier clock) { this.cap = cap; this.clock = clock; }
  public synchronized void add(model.SlowCall c) {
    deque.addFirst(c);
    while (deque.size() > cap) deque.removeLast();
  }
  public synchronized List<model.SlowCall> recent(int top) {
    List<model.SlowCall> out = new ArrayList<>();
    int i = 0;
    for (model.SlowCall c : deque) { if (i++ >= top) break; out.add(c); }
    return out;
  }
}
