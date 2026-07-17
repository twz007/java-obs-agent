import com.sun.tools.attach.VirtualMachine;

/**
 * Tiny helper to dynamically attach the obs-agent jar into a running JVM
 * (Arthas-style, via {@code VirtualMachine.loadAgent} -> agent's {@code agentmain}).
 *
 * Compile once (JDK 9+, needs jdk.attach module):
 *   "$JAVA_HOME/bin/javac" --add-modules jdk.attach -d scripts scripts/Attach.java
 *
 * Run:
 *   "$JAVA_HOME/bin/java" --add-modules jdk.attach -cp scripts Attach <pid> <jar> "<agentArgs>"
 *
 * Example agentArgs: port=9911,token=<strong-token>,enableInstrumentation=true
 */
public class Attach {
  public static void main(String[] args) throws Exception {
    if (args.length < 3) {
      System.err.println("usage: Attach <pid> <jar> <agentArgs>");
      System.err.println("  agentArgs example: port=9911,token=<strong-token>,enableInstrumentation=true");
      System.exit(1);
    }
    String pid = args[0], jar = args[1], agentArgs = args[2];
    System.out.println("attaching to pid " + pid + " ...");
    VirtualMachine vm = VirtualMachine.attach(pid);
    try {
      vm.loadAgent(jar, agentArgs);
      System.out.println("OK: loaded " + jar + " args=" + agentArgs);
    } finally {
      vm.detach();
    }
  }
}
