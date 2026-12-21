package dev.apksim.client;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Immutable launch specification for {@link ApksimClient}.
 *
 * <p>Supports explicit {@code --plugin} / {@code --plugin-opt} activation, caller-supplied
 * {@link #processWrapper()} (e.g. {@code bwrap} or Seatbelt), and optional token authentication.
 */
public final class ApksimLaunchSpec {
  private final ApksimHome home;
  private final Path apk;
  private final String device;
  private final boolean headless;
  private final boolean noActivity;
  private final int controlPort;
  private final String controlToken;
  private final List<String> plugins;
  private final Map<String, String> pluginOptions;
  private final List<String> jvmArgs;
  private final List<String> extraArgs;
  private final Path javaHome;
  private final Path workingDir;
  private final Path logFile;
  private final Duration readyTimeout;
  private final UnaryOperator<List<String>> processWrapper;

  private ApksimLaunchSpec(Builder b) {
    this.home = Objects.requireNonNull(b.home, "home");
    this.apk = Objects.requireNonNull(b.apk, "apk").toAbsolutePath().normalize();
    this.device = b.device;
    this.headless = b.headless;
    this.noActivity = b.noActivity;
    this.controlPort = b.controlPort;
    this.controlToken = b.controlToken;
    this.plugins = List.copyOf(b.plugins);
    this.pluginOptions = Collections.unmodifiableMap(new LinkedHashMap<>(b.pluginOptions));
    this.jvmArgs = List.copyOf(b.jvmArgs);
    this.extraArgs = List.copyOf(b.extraArgs);
    this.javaHome = b.javaHome;
    this.workingDir = b.workingDir != null ? b.workingDir : home.root();
    this.logFile = b.logFile;
    this.readyTimeout = b.readyTimeout;
    this.processWrapper = b.processWrapper;
  }

  public static Builder builder(ApksimHome home, Path apk) {
    return new Builder(home, apk);
  }

  public ApksimHome home() { return home; }
  public Path apk() { return apk; }
  public String device() { return device; }
  public boolean headless() { return headless; }
  public boolean noActivity() { return noActivity; }
  public int controlPort() { return controlPort; }
  public String controlToken() { return controlToken; }
  public List<String> plugins() { return plugins; }
  public Map<String, String> pluginOptions() { return pluginOptions; }
  public List<String> jvmArgs() { return jvmArgs; }
  public List<String> extraArgs() { return extraArgs; }
  public Path javaHome() { return javaHome; }
  public Path workingDir() { return workingDir; }
  public Path logFile() { return logFile; }
  public Duration readyTimeout() { return readyTimeout; }
  public UnaryOperator<List<String>> processWrapper() { return processWrapper; }

  /**
   * Builds the full launcher command line (invoking {@code APKSIM_HOME/apksim}) for the resolved
   * control port and optional token file, wrapped by {@link #processWrapper()} if configured.
   */
  public List<String> buildCommand(int resolvedControlPort, Path tokenFile) {
    List<String> cmd = new ArrayList<>();
    cmd.add(home.launcherScript().toString());
    if (headless) cmd.add("--headless");
    if (noActivity) cmd.add("--no-activity");
    if (device != null && !device.isBlank()) {
      cmd.add("--device");
      cmd.add(device);
    }
    cmd.add("--control");
    cmd.add(Integer.toString(resolvedControlPort));
    if (tokenFile != null) {
      cmd.add("--control-token-file");
      cmd.add(tokenFile.toString());
    }
    for (String p : plugins) {
      cmd.add("--plugin");
      cmd.add(p);
    }
    for (Map.Entry<String, String> e : pluginOptions.entrySet()) {
      cmd.add("--plugin-opt");
      cmd.add(e.getKey() + "=" + e.getValue());
    }
    for (String j : jvmArgs) {
      cmd.add("--jvm");
      cmd.add(j);
    }
    cmd.addAll(extraArgs);
    cmd.add(apk.toString());
    return processWrapper != null ? processWrapper.apply(Collections.unmodifiableList(cmd)) : cmd;
  }

  public static final class Builder {
    private final ApksimHome home;
    private final Path apk;
    private String device;
    private boolean headless = true;
    private boolean noActivity;
    private int controlPort = 0; // 0 = auto-pick free loopback port
    private String controlToken;
    private final List<String> plugins = new ArrayList<>();
    private final Map<String, String> pluginOptions = new LinkedHashMap<>();
    private final List<String> jvmArgs = new ArrayList<>();
    private final List<String> extraArgs = new ArrayList<>();
    private Path javaHome;
    private Path workingDir;
    private Path logFile;
    private Duration readyTimeout = Duration.ofSeconds(45);
    private UnaryOperator<List<String>> processWrapper;

    private Builder(ApksimHome home, Path apk) {
      this.home = home;
      this.apk = apk;
    }

    public Builder device(String device) { this.device = device; return this; }
    public Builder headless(boolean headless) { this.headless = headless; return this; }
    public Builder noActivity(boolean noActivity) { this.noActivity = noActivity; return this; }
    public Builder controlPort(int port) { this.controlPort = port; return this; }
    public Builder controlToken(String token) { this.controlToken = token; return this; }
    public Builder plugin(String idOrJar) { this.plugins.add(Objects.requireNonNull(idOrJar)); return this; }
    public Builder pluginOpt(String pluginId, String key, String value) {
      this.pluginOptions.put(pluginId + "." + key, value);
      return this;
    }
    public Builder jvmArg(String arg) { this.jvmArgs.add(Objects.requireNonNull(arg)); return this; }
    public Builder extraArg(String arg) { this.extraArgs.add(Objects.requireNonNull(arg)); return this; }
    public Builder javaHome(Path javaHome) { this.javaHome = javaHome; return this; }
    public Builder workingDir(Path workingDir) { this.workingDir = workingDir; return this; }
    public Builder logFile(Path logFile) { this.logFile = logFile; return this; }
    public Builder readyTimeout(Duration timeout) { this.readyTimeout = Objects.requireNonNull(timeout); return this; }
    public Builder processWrapper(UnaryOperator<List<String>> wrapper) { this.processWrapper = wrapper; return this; }

    public ApksimLaunchSpec build() {
      return new ApksimLaunchSpec(this);
    }
  }
}
