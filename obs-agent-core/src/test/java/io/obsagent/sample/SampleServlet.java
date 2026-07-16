package io.obsagent.sample;
import jakarta.servlet.http.*;
import jakarta.servlet.annotation.WebServlet;
import java.io.IOException;

@WebServlet("/order/*")
public class SampleServlet extends HttpServlet {
  @Override protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
    if (req.getPathInfo() != null && req.getPathInfo().contains("slow")) { try { Thread.sleep(60);} catch (InterruptedException ignored){} }
    resp.getWriter().write("ok");
  }
}
