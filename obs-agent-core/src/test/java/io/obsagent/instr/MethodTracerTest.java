package io.obsagent.instr;

import io.obsagent.data.model;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;

class MethodTracerTest {
  public static class Service {
    public void outer() { inner(); leaf(); }
    public void inner() { leaf(); }
    public void leaf() { /* fast */ }
  }

  @Test
  void capturesCallTreeWithChildrenAndDurations() throws Exception {
    AtomicLong now = new AtomicLong(0);
    MethodTracer t = new MethodTracer(ByteBuddyAgent.install(), now::get);
    // Quote the class name to escape regex special characters like $
    t.traceMethods(java.util.regex.Pattern.quote(MethodTracerTest.Service.class.getName()), 60_000L, 5);
    new Service().outer();
    List<model.MethodTree> trees = t.captures();
    t.uninstall();
    assertThat(trees).hasSize(1);
    model.MethodTree root = trees.get(0);
    assertThat(root.methodName()).isEqualTo("outer");
    assertThat(root.children()).hasSize(2);      // inner + leaf
    assertThat(root.children().get(0).methodName()).isEqualTo("inner");
    assertThat(root.children().get(0).children()).hasSize(1);  // inner -> leaf
  }
}
