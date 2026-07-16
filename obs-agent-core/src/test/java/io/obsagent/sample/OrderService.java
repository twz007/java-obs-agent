package io.obsagent.sample;

public final class OrderService {
  public String process(String orderId) {
    try { Thread.sleep(60); } catch (InterruptedException ignored) {}
    return "processed-" + orderId;
  }
}
