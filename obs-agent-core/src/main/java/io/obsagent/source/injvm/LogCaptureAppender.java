package io.obsagent.source.injvm;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.obsagent.data.model;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class LogCaptureAppender extends AppenderBase<ILoggingEvent> {
  private final int cap;
  private final Deque<model.LogEvent> deque = new ArrayDeque<>();
  public LogCaptureAppender(int cap) { this.cap = cap; }
  @Override protected void append(ILoggingEvent e) {
    String traceId = e.getMDCPropertyMap() != null ? e.getMDCPropertyMap().get("traceId") : null;
    synchronized (deque) {
      deque.addFirst(new model.LogEvent(e.getLevel().levelStr, e.getLoggerName(),
          e.getFormattedMessage(), traceId, e.getTimeStamp()));
      while (deque.size() > cap) deque.removeLast();
    }
  }
  public List<model.LogEvent> snapshot() {
    synchronized (deque) { return new ArrayList<>(deque); }
  }

  /** Attach to the Logback root logger if Logback is on the classpath; return null otherwise (no-op). */
  public static LogCaptureAppender tryAttach(int cap) {
    try {
      Class.forName("ch.qos.logback.classic.LoggerContext");
      ch.qos.logback.classic.LoggerContext ctx =
          (ch.qos.logback.classic.LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory();
      LogCaptureAppender app = new LogCaptureAppender(cap);
      app.setContext(ctx);
      app.start();
      ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(app);
      return app;
    } catch (ClassNotFoundException | NoClassDefFoundError | ClassCastException e) {
      return null;
    }
  }
}
