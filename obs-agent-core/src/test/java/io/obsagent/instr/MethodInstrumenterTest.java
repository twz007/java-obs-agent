package io.obsagent.instr;

import io.obsagent.data.model;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MethodInstrumenterTest {

  public static class LimitTestTarget {
    public String greet(String name) { return "hi " + name; }
  }

  public static class ExceptionTestTarget {
    public void boom() { throw new IllegalStateException("kaboom"); }
  }

  public static class TtlTestTarget {
    public String greet(String name) { return "hi " + name; }
  }

  @Test
  void keyFromOriginWorks() {
    String origin1 = "public java.lang.String io.obsagent.instr.MethodInstrumenterTest$LimitTestTarget.greet(java.lang.String)";
    String expected1 = "io.obsagent.instr.MethodInstrumenterTest$LimitTestTarget#greet";
    String actual1 = MethodInstrumenter.WatchAdvice.keyFromOrigin(origin1);
    assertThat(actual1).isEqualTo(expected1);

    String origin2 = "public void io.obsagent.instr.MethodInstrumenterTest$ExceptionTestTarget.boom()";
    String expected2 = "io.obsagent.instr.MethodInstrumenterTest$ExceptionTestTarget#boom";
    String actual2 = MethodInstrumenter.WatchAdvice.keyFromOrigin(origin2);
    assertThat(actual2).isEqualTo(expected2);
  }

  @Test
  void watchMethodCapturesInvocationsAndAutoUninstallsAtLimit() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), now::get);
    mi.watchMethod(LimitTestTarget.class.getName(), "greet", 2, Duration.ofSeconds(60));

    LimitTestTarget t = new LimitTestTarget();
    t.greet("alice");
    t.greet("bob");
    t.greet("carol");

    var caps = mi.captures(LimitTestTarget.class.getName(), "greet");
    assertThat(caps).hasSize(2);
    assertThat(caps.get(0).args()).contains("alice");
    assertThat(caps.get(0).returnValue()).isEqualTo("hi alice");
    assertThat(caps.get(0).durationMs()).isGreaterThanOrEqualTo(0);
    assertThat(caps.get(0).thrown()).isNull();
  }

  @Test
  void watchMethodCapturesExceptions() throws Exception {
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), System::currentTimeMillis);
    mi.watchMethod(ExceptionTestTarget.class.getName(), "boom", 1, Duration.ofSeconds(60));
    ExceptionTestTarget t = new ExceptionTestTarget();
    assertThatThrownBy(t::boom).isInstanceOf(IllegalStateException.class);
    var caps = mi.captures(ExceptionTestTarget.class.getName(), "boom");
    assertThat(caps).hasSize(1);
    assertThat(caps.get(0).thrown()).contains("IllegalStateException");
  }

  @Test
  void watchMethodAutoUninstallsAtTtl() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodInstrumenter mi = new MethodInstrumenter(ByteBuddyAgent.install(), now::get);
    mi.watchMethod(TtlTestTarget.class.getName(), "greet", 100, Duration.ofMillis(100));
    new TtlTestTarget().greet("x");
    now.set(200);
    new TtlTestTarget().greet("y");
    assertThat(mi.captures(TtlTestTarget.class.getName(), "greet")).hasSize(1);
  }
}
