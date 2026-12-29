package android.os;

/**
 * Not part of the SDK, but on every phone, and libraries look it up by name to talk to services without their managers.
 * No service runs behind a binder in this engine, so each name is one the phone does not know.
 */
public final class ServiceManager {
  private ServiceManager() {}

  public static IBinder getService(String name) { return null; }
  public static IBinder checkService(String name) { return null; }
  public static String[] listServices() { return new String[0]; }
}
