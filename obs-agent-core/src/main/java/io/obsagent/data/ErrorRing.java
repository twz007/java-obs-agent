package io.obsagent.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class ErrorRing {
  private final int cap;
  private final Deque<model.ErrorRecord> deque = new ArrayDeque<>();
  public ErrorRing(int cap) { this.cap = cap; }
  public synchronized void add(model.ErrorRecord e) {
    deque.addFirst(e);
    while (deque.size() > cap) deque.removeLast();
  }
  public synchronized List<model.ErrorRecord> recent(int top) {
    List<model.ErrorRecord> out = new ArrayList<>();
    int i = 0;
    for (model.ErrorRecord e : deque) { if (i++ >= top) break; out.add(e); }
    return out;
  }
}
