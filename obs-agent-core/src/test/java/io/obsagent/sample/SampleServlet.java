package io.obsagent.sample;
import jakarta.servlet.http.*;
import jakarta.servlet.annotation.WebServlet;
import java.io.IOException;

@WebServlet("/order/*")
public class SampleServlet extends HttpServlet {
  private final OrderService orderService = new OrderService();

  @Override protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
    String pathInfo = req.getPathInfo();
    if (pathInfo != null && pathInfo.contains("slow")) {
      String result = orderService.process(pathInfo);
      resp.getWriter().write(result);
    } else {
      resp.getWriter().write("ok");
    }
  }
}
