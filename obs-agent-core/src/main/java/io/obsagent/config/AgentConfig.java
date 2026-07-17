package io.obsagent.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public final class AgentConfig {
  private final int port;
  private final String host;
  private final String token;
  private final Duration window;
  private final Duration bucket;
  private final Duration slowThreshold;
  private final int logBuffer;
  private final boolean enableInstrumentation;
  private final int watchLimit;
  private final Duration watchTtl;
  private final List<String> scrubPatterns;
  private final boolean chatEnabled;
  private final String chatApiKey;
  private final String chatBaseUrl;
  private final String chatModel;

  private AgentConfig(int port, String host, String token, Duration window, Duration bucket,
      Duration slowThreshold, int logBuffer, boolean enableInstrumentation,
      int watchLimit, Duration watchTtl, List<String> scrubPatterns,
      boolean chatEnabled, String chatApiKey, String chatBaseUrl, String chatModel) {
    this.port = port; this.host = host; this.token = token; this.window = window; this.bucket = bucket;
    this.slowThreshold = slowThreshold; this.logBuffer = logBuffer;
    this.enableInstrumentation = enableInstrumentation; this.watchLimit = watchLimit;
    this.watchTtl = watchTtl; this.scrubPatterns = List.copyOf(scrubPatterns);
    this.chatEnabled = chatEnabled; this.chatApiKey = chatApiKey;
    this.chatBaseUrl = chatBaseUrl; this.chatModel = chatModel;
  }

  public static AgentConfig parse(String args) { return parseWithEnv(args, k -> null); }

  public static AgentConfig parseWithEnv(String args, Function<String,String> envLookup) {
    int port = 9000;
    String host = "127.0.0.1";
    String token = null;
    Duration window = Duration.ofSeconds(300);
    Duration bucket = Duration.ofSeconds(1);
    Duration slowThreshold = Duration.ofMillis(500);
    int logBuffer = 2000;
    boolean enableInstrumentation = false;
    int watchLimit = 10;
    Duration watchTtl = Duration.ofSeconds(60);
    List<String> scrubPatterns = new ArrayList<>();
    boolean chatEnabled = false;
    String chatApiKey = null, chatBaseUrl = null, chatModel = null;

    if (args != null && !args.isBlank()) {
      for (String pair : args.split(",")) {
        String[] kv = pair.split("=", 2);
        if (kv.length != 2) continue;
        String k = kv[0].trim(), v = kv[1].trim();
        try {
          switch (k) {
            case "port" -> port = Integer.parseInt(v);
            case "host" -> host = v;
            case "token" -> token = v;
            case "window" -> window = parseDuration(v, k);
            case "bucket" -> bucket = parseDuration(v, k);
            case "slowThreshold" -> slowThreshold = parseDuration(v, k);
            case "logBuffer" -> logBuffer = Integer.parseInt(v);
            case "enableInstrumentation" -> enableInstrumentation = Boolean.parseBoolean(v);
            case "watchLimit" -> watchLimit = Integer.parseInt(v);
            case "watchTtl" -> watchTtl = parseDuration(v, k);
            case "scrubPatterns" -> { for (String p : v.split(";")) if (!p.isBlank()) scrubPatterns.add(p); }
            case "chat.apiKey" -> { chatApiKey = v; chatEnabled = v != null && !v.isBlank(); }
            case "chat.base_url" -> chatBaseUrl = v;
            case "chat.model" -> chatModel = v;
            default -> {}
          }
        } catch (NumberFormatException e) {
          throw new IllegalArgumentException("obs.agent: invalid value '" + v + "' for '" + k + "'", e);
        }
      }
    }
    // env override: OBSAGENT_PORT etc.
    String envPort = envLookup.apply("OBSAGENT_PORT");
    if (envPort != null) {
      try {
        port = Integer.parseInt(envPort);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("obs.agent: invalid value '" + envPort + "' for 'OBSAGENT_PORT'", e);
      }
    }
    String envToken = envLookup.apply("OBSAGENT_TOKEN");
    if (envToken != null) token = envToken;
    String envHost = envLookup.apply("OBSAGENT_HOST");
    if (envHost != null) host = envHost;
    return new AgentConfig(port, host, token, window, bucket, slowThreshold, logBuffer,
        enableInstrumentation, watchLimit, watchTtl, scrubPatterns, chatEnabled,
        chatApiKey, chatBaseUrl, chatModel);
  }

  private static Duration parseDuration(String s, String key) {
    s = s.trim();
    try {
      if (s.endsWith("ms")) return Duration.ofMillis(Long.parseLong(s.substring(0, s.length()-2)));
      if (s.endsWith("s")) return Duration.ofSeconds(Long.parseLong(s.substring(0, s.length()-1)));
      if (s.endsWith("m")) return Duration.ofMinutes(Long.parseLong(s.substring(0, s.length()-1)));
      return Duration.ofSeconds(Long.parseLong(s));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("obs.agent: invalid value '" + s + "' for '" + key + "'", e);
    }
  }

  public int getPort() { return port; }
  public String getHost() { return host; }
  public String getToken() { return token; }
  public Duration getWindow() { return window; }
  public Duration getBucket() { return bucket; }
  public Duration getSlowThreshold() { return slowThreshold; }
  public int getLogBuffer() { return logBuffer; }
  public boolean isEnableInstrumentation() { return enableInstrumentation; }
  public int getWatchLimit() { return watchLimit; }
  public Duration getWatchTtl() { return watchTtl; }
  public List<String> getScrubPatterns() { return scrubPatterns; }
  public boolean isChatEnabled() { return chatEnabled; }
  public String getChatApiKey() { return chatApiKey; }
  public String getChatBaseUrl() { return chatBaseUrl; }
  public String getChatModel() { return chatModel; }
}
