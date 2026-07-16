package io.obsagent.source.injvm;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.obsagent.data.model;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class InJvmLogSourceTest {
  @Test
  void capturesAndSearchesLogEvents() {
    LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
    LogCaptureAppender appender = new LogCaptureAppender(100);
    appender.setContext(ctx);
    appender.start();
    Logger logger = ctx.getLogger("io.obsagent.testlog");
    logger.addAppender(appender);
    org.slf4j.MDC.put("traceId", "t9");
    logger.warn("payment timeout for order 123");
    org.slf4j.MDC.clear();

    InJvmLogSource src = new InJvmLogSource(appender);
    List<model.LogEvent> hits = src.searchLogs("payment", null, null, 10);
    assertThat(hits).hasSize(1);
    assertThat(hits.get(0).message()).contains("payment");
    assertThat(hits.get(0).traceId()).isEqualTo("t9");

    List<model.LogEvent> byTrace = src.searchLogs(null, null, "t9", 10);
    assertThat(byTrace).hasSize(1);
  }
}
