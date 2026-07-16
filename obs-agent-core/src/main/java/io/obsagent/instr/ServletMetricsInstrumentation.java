package io.obsagent.instr;

import io.obsagent.data.ErrorRing;
import io.obsagent.data.RequestMetricsRingBuffer;
import io.obsagent.data.SlowCallRing;
import io.obsagent.data.model;
import java.lang.instrument.Instrumentation;
import java.time.Duration;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

public final class ServletMetricsInstrumentation {
  public static RequestMetricsRingBuffer METRICS;
  public static SlowCallRing SLOW;
  public static ErrorRing ERRORS;
  public static long SLOW_THRESHOLD_MS;

  public static synchronized void install(Instrumentation inst, RequestMetricsRingBuffer m,
      SlowCallRing s, ErrorRing e, Duration slowThreshold) {
    METRICS = m; SLOW = s; ERRORS = e; SLOW_THRESHOLD_MS = slowThreshold.toMillis();
    AgentBuilder b = new AgentBuilder.Default()
        .disableClassFormatChanges()
        .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
        .with(new AgentBuilder.Listener.StreamWriting(System.err));
    // javax.servlet
    b = b.type(ElementMatchers.named("javax.servlet.http.HttpServlet"))
        .transform((builder, td, cl, module, pd) -> builder.visit(Advice.to(ServletAdvice.class).on(ElementMatchers.named("service").and(ElementMatchers.takesArguments(2)))));
    // jakarta.servlet
    b = b.type(ElementMatchers.named("jakarta.servlet.http.HttpServlet"))
        .transform((builder, td, cl, module, pd) -> builder.visit(Advice.to(ServletAdvice.class).on(ElementMatchers.named("service").and(ElementMatchers.takesArguments(2)))));
    b.installOn(inst);

    // Retransform any already loaded servlet classes
    for (Class<?> clazz : inst.getAllLoadedClasses()) {
      String name = clazz.getName();
      if ("javax.servlet.http.HttpServlet".equals(name) || "jakarta.servlet.http.HttpServlet".equals(name)) {
        try {
          inst.retransformClasses(clazz);
        } catch (Exception ex) {
          java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "Failed to retransform " + name, ex);
        }
      }
    }
  }

  public static class ServletAdvice {
    @Advice.OnMethodEnter static long enter() { return System.nanoTime(); }
    @Advice.OnMethodExit(onThrowable = Throwable.class)
    static void exit(@Advice.This Object self,
        @Advice.Argument(0) Object req, @Advice.Argument(1) Object resp,
        @Advice.Enter long startNanos, @Advice.Thrown Throwable thrown) {
      if (ServletMetricsInstrumentation.METRICS == null) return;
      try {
        long latencyNs = System.nanoTime() - startNanos;
        long latencyMs = latencyNs / 1_000_000;
        String route;
        try {
          Object uri = req.getClass().getMethod("getRequestURI").invoke(req);
          route = String.valueOf(uri);
        } catch (Throwable t) {
          route = "unknown";
        }
        int status;
        try {
          status = (int) resp.getClass().getMethod("getStatus").invoke(resp);
        } catch (Throwable t) {
          status = 0;
        }
        String err = thrown != null ? thrown.getClass().getName() : null;
        String traceId = null;
        try {
          traceId = org.slf4j.MDC.get("traceId");
        } catch (Throwable t) {
          // ignore
        }
        ServletMetricsInstrumentation.METRICS.record(route, latencyNs, status, err);
        if (latencyMs >= ServletMetricsInstrumentation.SLOW_THRESHOLD_MS)
          ServletMetricsInstrumentation.SLOW.add(new model.SlowCall(route, latencyMs, traceId, System.currentTimeMillis()));
        if (err != null)
          ServletMetricsInstrumentation.ERRORS.add(new model.ErrorRecord(route, thrown.getClass().getSimpleName(), traceId, System.currentTimeMillis(), thrown.getMessage()));
      } catch (Throwable t) {
        java.util.logging.Logger.getLogger("obs-agent").log(java.util.logging.Level.WARNING, "servlet advice error", t);
      }
    }
  }
}
