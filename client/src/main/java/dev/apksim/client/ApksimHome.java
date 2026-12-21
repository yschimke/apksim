package dev.apksim.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Resolves and validates an {@code APKSIM_HOME} distribution directory (either a git checkout
 * with {@code work/} built or an extracted standalone release tarball).
 *
 * <p>Stable layout:
 * <ul>
 *   <li>{@code apksim} — launcher script</li>
 *   <li>{@code work/apksim.jar} — core runtime JAR</li>
 *   <li>{@code work/runtime/lib/*.jar} — relocated runtime classpath</li>
 *   <li>{@code work/runtime/android-all-flat.jar} — flattened framework JAR (optional)</li>
 *   <li>{@code work/runtime/} — native shims, fonts, ICU data</li>
 *   <li>{@code work/plugins/<id>/<id>.jar} — opt-in plugins</li>
 *   <li>{@code work/app.aot} — optional Leyden AOT cache</li>
 * </ul>
 */
public final class ApksimHome {
  private final Path root;

  private ApksimHome(Path root) {
    this.root = root.toAbsolutePath().normalize();
  }

  /** Resolves {@code APKSIM_HOME} from an explicit directory path. */
  public static ApksimHome of(Path root) {
    Objects.requireNonNull(root, "root");
    ApksimHome home = new ApksimHome(root);
    home.validate();
    return home;
  }

  /**
   * Resolves {@code APKSIM_HOME} from the {@code APKSIM_HOME} environment variable, the
   * {@code apksim.home} system property, or the current working directory.
   */
  public static ApksimHome detect() {
    String prop = System.getProperty("apksim.home");
    if (prop != null && !prop.isBlank()) return of(Path.of(prop));
    String env = System.getenv("APKSIM_HOME");
    if (env != null && !env.isBlank()) return of(Path.of(env));
    Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
    if (Files.isRegularFile(cwd.resolve("work/apksim.jar"))) return of(cwd);
    throw new IllegalStateException(
        "Cannot locate APKSIM_HOME: set APKSIM_HOME env var, -Dapksim.home, or pass ApksimHome.of(path)");
  }

  public void validate() {
    if (!Files.isRegularFile(runtimeJar())) {
      throw new IllegalStateException("Missing runtime jar: " + runtimeJar());
    }
    if (!Files.isDirectory(runtimeLibDir())) {
      throw new IllegalStateException("Missing runtime lib dir: " + runtimeLibDir());
    }
  }

  public Path root() {
    return root;
  }

  public Path launcherScript() {
    return root.resolve("apksim");
  }

  public Path runtimeJar() {
    return root.resolve("work/apksim.jar");
  }

  public Path runtimeDir() {
    return root.resolve("work/runtime");
  }

  public Path runtimeLibDir() {
    return root.resolve("work/runtime/lib");
  }

  public Path flatFrameworkJar() {
    return root.resolve("work/runtime/android-all-flat.jar");
  }

  public Path pluginsDir() {
    return root.resolve("work/plugins");
  }

  public Path pluginJar(String id) {
    return pluginsDir().resolve(id).resolve(id + ".jar");
  }

  public Path aotCache() {
    return root.resolve("work/app.aot");
  }

  /**
   * Returns the JDK binary ({@code java}) to use: explicit {@code javaHome} if provided, else
   * bundled {@code work/jre/bin/java} or {@code work/jdk-24/bin/java}, else {@code java.home}.
   */
  public Path resolveJavaBinary(Path explicitJavaHome) {
    if (explicitJavaHome != null) {
      return explicitJavaHome.resolve("bin/java");
    }
    Path bundledJre = root.resolve("work/jre/bin/java");
    if (Files.isExecutable(bundledJre)) return bundledJre;
    Path bundledJdk = root.resolve("work/jdk-24/bin/java");
    if (Files.isExecutable(bundledJdk)) return bundledJdk;
    return Path.of(System.getProperty("java.home"), "bin", "java");
  }

  /**
   * Returns the read-only host paths that a sandbox wrapper (such as {@code bubblewrap} or
   * Seatbelt) needs mounted to execute {@code apksim} from this {@code APKSIM_HOME}.
   */
  public List<Path> readOnlyMountPaths() {
    List<Path> mounts = new ArrayList<>();
    mounts.add(runtimeJar());
    mounts.add(runtimeDir());
    if (Files.isDirectory(pluginsDir())) mounts.add(pluginsDir());
    if (Files.isRegularFile(aotCache())) mounts.add(aotCache());
    if (Files.isRegularFile(launcherScript())) mounts.add(launcherScript());
    return Collections.unmodifiableList(mounts);
  }
}
