package io.obsagent.instr;

import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.LongSupplier;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;
import net.bytebuddy.matcher.ElementMatchers;

public final class MethodInstrumenter {
  private final Instrumentation inst;
  private final LongSupplier clock;
  private final ConcurrentHashMap<String, Watch> allWatches = new ConcurrentHashMap<>();

  public static volatile ConcurrentHashMap<String, Watch> WATCHES = new ConcurrentHashMap<>();
  public static volatile LongSupplier CLOCK;

  public MethodInstrumenter(Instrumentation inst, LongSupplier clock) {
    this.inst = inst;
    this.clock = clock;
    CLOCK = clock;
  }

  private static String key(String cls, String m) {
    return cls + "#" + m;
  }

  public synchronized void watchMethod(String className, String methodName, int limit, Duration ttl) {
    String k = key(className, methodName);
    Watch w = new Watch(className, methodName, limit, clock.getAsLong() + ttl.toMillis());
    allWatches.put(k, w);
    WATCHES.put(k, w);
    new AgentBuilder.Default()
      .disableClassFormatChanges()
      .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
      .type(ElementMatchers.named(className))
      .transform((b, td, cl, module, pd) -> b.visit(Advice.to(WatchAdvice.class)
          .on(ElementMatchers.named(methodName))))
      .installOn(inst);

    for (Class<?> clazz : inst.getAllLoadedClasses()) {
      if (className.equals(clazz.getName())) {
        try {
          inst.retransformClasses(clazz);
        } catch (Exception ex) {
          java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "Failed to retransform " + className, ex);
        }
        break;
      }
    }
  }

  public List<model.WatchCapture> captures(String className, String methodName) {
    Watch w = allWatches.get(key(className, methodName));
    return w == null ? List.of() : w.snapshot();
  }

  public synchronized void uninstall(String className, String methodName) {
    String k = key(className, methodName);
    allWatches.remove(k);
    WATCHES.remove(k);
  }

  public static final class Watch {
    public final String className;
    public final String methodName;
    private final int limit;
    private final long expiresAtMs;
    private final Deque<model.WatchCapture> deque = new ConcurrentLinkedDeque<>();

    public Watch(String className, String methodName, int limit, long expiresAtMs) {
      this.className = className;
      this.methodName = methodName;
      this.limit = limit;
      this.expiresAtMs = expiresAtMs;
    }

    public void add(model.WatchCapture c) {
      deque.addLast(c);
    }

    public List<model.WatchCapture> snapshot() {
      return List.copyOf(deque);
    }

    public boolean expired(long nowMs) {
      return nowMs > expiresAtMs;
    }

    public boolean atLimit() {
      return deque.size() >= limit;
    }
  }

  public static class WatchAdvice {
    @Advice.OnMethodEnter
    static long enter() {
      return System.nanoTime();
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class)
    static void exit(
        @Advice.Origin String origin,
        @Advice.AllArguments Object[] args,
        @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object returned,
        @Advice.Enter long startNanos,
        @Advice.Thrown Throwable thrown) {
      try {
        ConcurrentHashMap<String, Watch> map = WATCHES;
        LongSupplier clock = CLOCK;
        if (map == null || clock == null) return;

        String k = keyFromOrigin(origin);
        Watch w = map.get(k);
        if (w == null) return;

        long nowMs = clock.getAsLong();

        // Check expiration FIRST - don't capture if already expired
        if (w.expired(nowMs)) {
          map.remove(k);
          return;
        }

        long durMs = (System.nanoTime() - startNanos) / 1_000_000;
        String argStr = Arrays.toString(args);
        String ret = returned == null ? "null" : String.valueOf(returned);
        String thr = thrown == null ? null : thrown.getClass().getName() + ": " + thrown.getMessage();

        w.add(new model.WatchCapture(w.className, w.methodName, argStr, ret, durMs, thr, nowMs));

        // Check again after capture - if we hit limit or expired during capture, remove
        if (w.atLimit() || w.expired(clock.getAsLong())) {
          map.remove(k);
        }
      } catch (Throwable t) {
        java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.SEVERE, "Advice error", t);
      }
    }

    public static String keyFromOrigin(String origin) {
      int paren = origin.indexOf('(');
      String beforeParen = paren > 0 ? origin.substring(0, paren) : origin;
      int lastSpace = beforeParen.lastIndexOf(' ');
      String classAndMethod = lastSpace >= 0 ? beforeParen.substring(lastSpace + 1) : beforeParen;
      int dot = classAndMethod.lastIndexOf('.');
      if (dot <= 0) return origin;
      return classAndMethod.substring(0, dot) + "#" + classAndMethod.substring(dot + 1);
    }
  }
}
