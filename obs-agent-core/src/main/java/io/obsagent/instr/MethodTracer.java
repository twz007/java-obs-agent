package io.obsagent.instr;

import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

public final class MethodTracer {
  private final Instrumentation inst;
  // Static + public so inlined advice can access it.
  public static volatile TraceState STATE;
  public static volatile LongSupplier CLOCK;

  public MethodTracer(Instrumentation inst, LongSupplier clock) {
    this.inst = inst;
    CLOCK = clock;
  }

  private net.bytebuddy.agent.builder.ResettableClassFileTransformer resolution;

  public synchronized void traceMethods(String classPatternRegex, long ttlMs, int limit) {
    // Reset any prior trace install first - otherwise repeated trace_request calls stack ByteBuddy
    // transformers (advice fires N times -> duplicate/nested captures).
    if (resolution != null) {
      try { resolution.reset(inst, AgentBuilder.RedefinitionStrategy.RETRANSFORMATION); } catch (Throwable t) {
        java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "trace reset failed", t);
      }
    }
    TraceState st = new TraceState(CLOCK.getAsLong() + ttlMs, limit);
    STATE = st;
    resolution = new AgentBuilder.Default()
        .disableClassFormatChanges()
        .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
        .type(ElementMatchers.nameMatches(classPatternRegex))
        .transform((b, td, cl, module, pd) -> b.visit(Advice.to(TraceAdvice.class).on(ElementMatchers.isMethod().and(ElementMatchers.isVirtual()))))
        .installOn(inst);
  }

  public List<model.MethodTree> captures() {
    return STATE == null ? List.of() : STATE.captures();
  }

  public synchronized void uninstall() {
    STATE = null;
    if (resolution != null) { try { resolution.reset(inst, AgentBuilder.RedefinitionStrategy.RETRANSFORMATION); } catch (Throwable ignored) {} resolution = null; }
  }

  public static final class TraceState {
    final long expiresAtMs;
    final int limit;
    final AtomicInteger count = new AtomicInteger();
    final ConcurrentLinkedDeque<model.MethodTree> trees = new ConcurrentLinkedDeque<>();

    TraceState(long expiresAtMs, int limit) {
      this.expiresAtMs = expiresAtMs;
      this.limit = limit;
    }

    List<model.MethodTree> captures() {
      return new ArrayList<>(trees);
    }
  }

  // Per-thread frame: building tree node. Public so the inlined ByteBuddy advice (running in
  // target classes in other packages) can construct/access it - same reason STATE/CLOCK are public.
  public static final class Frame {
    final String cls;
    final String method;
    final long startNanos;
    final List<model.MethodTree> children = new ArrayList<>();

    Frame(String c, String m, long s) {
      cls = c;
      method = m;
      startNanos = s;
    }
  }

  static final ThreadLocal<Deque<Frame>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

  // --- Advice logic, encapsulated in public static methods. The INLINED advice (running in target
  // classes in OTHER packages) only makes public static calls to these - it does NOT directly
  // access MethodTracer's package-private fields (STACK/TraceState fields/Frame), which would
  // IllegalAccessError from a cross-package target. ---
  public static Object onEnter(String origin) {
    TraceState st = STATE;
    if (st == null) return null;
    try {
      int paren = origin.indexOf('(');
      String beforeParen = paren > 0 ? origin.substring(0, paren) : origin;
      int lastSpace = beforeParen.lastIndexOf(' ');
      String classAndMethod = lastSpace >= 0 ? beforeParen.substring(lastSpace + 1) : beforeParen;
      int dot = classAndMethod.lastIndexOf('.');
      if (dot <= 0) return null;
      Frame f = new Frame(classAndMethod.substring(0, dot), classAndMethod.substring(dot + 1), System.nanoTime());
      STACK.get().push(f);
      return f;
    } catch (Throwable t) {
      java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "trace enter error", t);
      return null;
    }
  }

  public static void onExit(Object handle) {
    if (!(handle instanceof Frame)) return;
    Frame f = (Frame) handle;
    try {
      Deque<Frame> stack = STACK.get();
      stack.pop(); // this frame
      long durMs = (System.nanoTime() - f.startNanos) / 1_000_000;
      model.MethodTree node = new model.MethodTree(f.cls, f.method, durMs, f.children);
      if (stack.isEmpty()) {
        // top-level invocation done -> capture if under limit + not expired
        TraceState st = STATE;
        LongSupplier clock = CLOCK;
        if (st != null && clock != null && st.count.getAndIncrement() < st.limit && clock.getAsLong() < st.expiresAtMs) {
          st.trees.add(node);
        }
      } else {
        stack.peek().children.add(node); // child of caller
      }
    } catch (Throwable t) {
      java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "trace exit error", t);
    }
  }

  public static class TraceAdvice {
    @Advice.OnMethodEnter
    static Object enter(@Advice.Origin String origin) { return onEnter(origin); }
    @Advice.OnMethodExit
    static void exit(@Advice.Enter Object handle) { onExit(handle); }
  }
}
