package io.obsagent.sample;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.servlet.ServletHandler;
public final class SampleApp {
  public static void main(String[] args) throws Exception {
    Server server = new Server(8899);
    ServletHandler h = new ServletHandler();
    h.addServletWithMapping(SampleServlet.class, "/order/*");
    server.setHandler(h);
    server.start();
    Thread.currentThread().join();
  }
}
