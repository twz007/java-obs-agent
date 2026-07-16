package io.obsagent.safety;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class SensitiveScrubber {
  private final List<Pattern> patterns;
  public SensitiveScrubber(List<String> regexes) {
    this.patterns = new ArrayList<>();
    if (regexes != null) for (String r : regexes) patterns.add(Pattern.compile(r));
  }
  public String scrub(String text) {
    if (text == null) return null;
    String out = text;
    for (Pattern p : patterns) out = p.matcher(out).replaceAll("***");
    return out;
  }
}
