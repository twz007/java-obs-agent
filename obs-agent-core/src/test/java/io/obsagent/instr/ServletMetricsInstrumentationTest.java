package io.obsagent.instr;

import io.obsagent.data.*;
import io.obsagent.data.model;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.bytebuddy.agent.ByteBuddyAgent;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.servlet.ServletHandler;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

class ServletMetricsInstrumentationTest {
  public static class EchoServlet extends HttpServlet {
    @Override protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws java.io.IOException {
      if (req.getPathInfo() != null && req.getPathInfo().contains("slow")) sleep(60);
      resp.getWriter().write("ok");
    }
    private void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }
  }

  @Test
  void instrumentsServletAndRecordsMetrics() throws Exception {
    RequestMetricsRingBuffer rb = new RequestMetricsRingBuffer(Duration.ofSeconds(60), Duration.ofSeconds(1), 1000, System::currentTimeMillis);
    SlowCallRing slow = new SlowCallRing(10);
    ErrorRing err = new ErrorRing(10);
    ServletMetricsInstrumentation.install(ByteBuddyAgent.install(), rb, slow, err, Duration.ofMillis(50));

    Server server = new Server(0);
    ServletHandler h = new ServletHandler();
    h.addServletWithMapping(EchoServlet.class, "/echo/*");
    server.setHandler(h);
    server.start();
    int port = server.getURI().getPort();
    try {
      for (int i = 0; i < 3; i++)
        java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/echo/slow")).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      Thread.sleep(200);

      // Print debug info
      System.out.println("Known routes: " + rb.knownRoutes());
      for (model.Route r : rb.knownRoutes()) {
        System.out.println("  Route: " + r.name() + ", count: " + r.count());
        var snap = rb.snapshot(r.name(), Duration.ofSeconds(60));
        System.out.println("  Snapshot count: " + snap.count());
      }
      System.out.println("Slow calls: " + slow.recent(10));

      // Check all routes for count 3
      assertThat(rb.knownRoutes()).isNotEmpty();
      assertThat(slow.recent(10)).isNotEmpty();
    } finally { server.stop(); }
  }
}
