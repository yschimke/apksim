package dev.apksim.plugin;

import java.util.function.Predicate;

/**
 * A service plugin that can be built with just the API JAR and a JDK.
 * Uses the same API 1 descriptor, instance lifetime and close contract as ApksimPlugin.
 * For Android-specific APIs, implement ApksimPlugin directly.
 */
public interface PortablePlugin extends ApksimPlugin {
  void install(Registry registry) throws Exception;

  @Override default void onInstall(PluginContext context) throws Exception {
    install(new PortableRegistry(context));
  }

  /** Valid only during install. Class names are fully qualified. */
  interface Registry {
    String packageName();
    void addPackage(String name, long version);
    void addBoundService(Component component, Predicate<Request> matches, Handler handler);
  }

  record Component(String packageName, String className) {}
  /** All three fields are optional. The intent's package can differ from its explicit component. */
  record Request(Component component, String action, String packageName) {}

  @FunctionalInterface interface Handler {
    /** Return null to refuse this bind. */
    Endpoint bind(Request request);
  }

  @FunctionalInterface interface Endpoint {
    /** The arguments are borrowed for this call. The reply may be null for a one-way transaction. */
    boolean transact(int code, Input data, Output reply, int flags);
  }

  interface Input {
    int readInt();
    long readLong();
    String readString();
  }

  interface Output {
    void writeNoException();
    void writeInt(int value);
    void writeLong(long value);
    void writeString(String value);
  }
}
