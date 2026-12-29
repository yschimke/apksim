package dev.apksim;

import android.Manifest;
import android.app.Application;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.Intent;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRouter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelUuid;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBluetoothA2dp;
import org.robolectric.shadows.ShadowBluetoothDevice;
import org.robolectric.shadows.ShadowBluetoothHeadset;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * Classic Bluetooth devices, headphones or a headset with a serial channel: paired with the device, connecting and
 * disconnecting as the `bluetooth connect|disconnect` commands say, and what the Bluetooth stack and the audio service
 * tell apps of it. A connection is ACL_CONNECTED, then for each profile (A2DP, HFP) its CONNECTION_STATE_CHANGED steps
 * and the adapter's; a lost one is ACTION_AUDIO_BECOMING_NOISY first, which media apps pause on, then the steps back
 * and ACL_DISCONNECTED. While it is connected the profile proxies list it, AudioManager has it as an output (an
 * AudioDeviceCallback is told) and media is said to play there, and MediaRouter has its route. The sound itself still
 * comes from the computer. The adapter going off disconnects every device; they stay paired. Its serial sockets are
 * {@link Rfcomm}. BLE peripherals are something else ({@link dev.apksim.ble.Ble}).
 *
 * <p>Until a command pairs a device there is only the empty map, which each start clears and the lists of outputs ask. All state is
 * guarded by the class; broadcasts and callbacks go out without the lock.
 */
public final class ClassicBluetooth {
  private ClassicBluetooth() {}

  /** Hidden in the SDK. */
  private static final String ACTION_BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
  private static final String EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL";
  /** AudioSystem's, hidden too. */
  private static final int DEVICE_OUT_BLUETOOTH_SCO_HEADSET = 0x20;
  private static final int DEVICE_OUT_BLUETOOTH_A2DP = 0x80;

  /** Audio/video, headphones, with the audio and rendering service bits, as headphones say of themselves. */
  private static final int HEADPHONES = 0x240418;
  private static final int UNCATEGORIZED = 0x1f00;
  private static final String BASE_UUID = "-0000-1000-8000-00805f9b34fb";

  private static final String USAGE = "usage: bluetooth connect ADDR [profiles=a2dp,hfp|none] [battery=N] [uuids=UUID,...] [class=HEX] [name=NAME]"
      + " | pair ADDR [profiles=] [uuids=] [class=] [name=] | disconnect ADDR | forget ADDR | battery ADDR N | devices | rfcomm [send ADDR[#SOCKET] HEX | close ADDR[#SOCKET]]";

  private static final class Remote {
    final String address;
    String name;
    int battery = -1;
    int deviceClass;
    final Set<UUID> uuids = new LinkedHashSet<>();
    boolean connected;
    /** What it connects with when it is not told. */
    Set<Integer> supported = Set.of();
    /** Those connected now. */
    final Set<Integer> profiles = new LinkedHashSet<>();
    AudioDeviceInfo media, call;

    Remote(String address) {
      this.address = address;
    }
  }

  private static final Map<String, Remote> remotes = new LinkedHashMap<>();
  private static int nextAudioId = 100;  // the built-in ports have the numbers below

  /** At the application's (a test's) start: nothing is paired. */
  static void reset(Application app) {
    boolean headphones;
    synchronized (ClassicBluetooth.class) {
      headphones = media() != null;
      remotes.clear();
    }
    Rfcomm.reset();
    if (headphones) route(app);  // MediaRouter's statics outlive a test
  }

  /** The commands that make another process of the app know of the same devices (ProcessDevice). */
  static synchronized List<String[]> states() {
    List<String[]> l = new ArrayList<>();
    List<Remote> inOrder = new ArrayList<>(remotes.values());
    inOrder.sort(Comparator.comparingInt(r -> r.media == null ? 0 : r.media.getId()));  // media plays on those that connect last
    for (Remote r : inOrder) {
      List<String> c = new ArrayList<>(List.of("bluetooth", r.connected ? "connect" : "pair", r.address,
          "profiles=" + (r.supported.isEmpty() ? "none" : names(r.supported).replace(' ', ',')), "class=" + Integer.toHexString(r.deviceClass)));
      if (!r.uuids.isEmpty()) c.add("uuids=" + String.join(",", r.uuids.stream().map(UUID::toString).toList()));
      if (r.battery >= 0) c.add("battery=" + r.battery);
      c.addAll(List.of(("name=" + r.name).split(" ")));
      l.add(c.toArray(String[]::new));
    }
    return l;
  }

  // ---------------------------------------------------------------- the command

  /** What `bluetooth` was asked when the word after it is not about the adapter itself, or null. Main thread. */
  static String command(Application app, String[] a) {
    switch (a[1]) {
      case "devices" -> {
        return describe();
      }
      case "rfcomm" -> {
        return Rfcomm.command(a);
      }
      case "connect", "pair", "disconnect", "forget", "battery" -> {
        String address = a.length > 2 ? a[2].toUpperCase(Locale.ROOT) : "";
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return Answers.failed(USAGE);
        if (a[1].matches("connect|pair")) return connect(app, address, a);
        Remote r = remote(address);
        if (r == null) return Answers.failed("error: no device " + address + " is paired (bluetooth connect)");
        if (a[1].equals("disconnect")) {
          if (a.length > 3) return Answers.failed(USAGE);
          if (!r.connected) return Answers.failed("error: " + address + " is not connected");
          disconnect(app, r);
          return "ok (disconnected)";
        }
        if (a[1].equals("forget")) {
          if (a.length > 3) return Answers.failed(USAGE);
          forget(device(address));
          return "ok (forgotten)";
        }
        if (!r.connected) return Answers.failed("error: " + address + " is not connected");
        int level = a.length == 4 ? level(a[3]) : -1;
        if (level < 0) return Answers.failed("error: the battery is 0 to 100");
        battery(app, r, level);
        return "ok (battery " + level + ")";
      }
      default -> {
        return null;
      }
    }
  }

  private static synchronized Remote remote(String address) {
    return remotes.get(address);
  }

  private static synchronized List<Remote> all() {
    return new ArrayList<>(remotes.values());
  }

  private static int level(String s) {
    return s.matches("[0-9]{1,3}") && Integer.parseInt(s) <= 100 ? Integer.parseInt(s) : -1;
  }

  /** `N devices; ADDR "NAME" connected (a2dp hfp), battery 70; ADDR ...`. */
  private static synchronized String describe() {
    StringBuilder b = new StringBuilder(remotes.size() + (remotes.size() == 1 ? " device" : " devices"));
    for (Remote r : remotes.values()) {
      b.append("; ").append(r.address).append(" \"").append(r.name).append("\" ").append(r.connected ? "connected" : "disconnected");
      if (r.connected) b.append(" (").append(r.profiles.isEmpty() ? "no profile" : names(r.profiles)).append(')');
      if (r.battery >= 0) b.append(", battery ").append(r.battery);
    }
    return b.toString();
  }

  private static String names(Set<Integer> profiles) {
    List<String> l = new ArrayList<>();
    for (int p : profiles) l.add(p == BluetoothProfile.A2DP ? "a2dp" : "hfp");
    return String.join(" ", l);
  }

  // ---------------------------------------------------------------- connecting

  private static String connect(Application app, String address, String[] a) {
    boolean link = a[1].equals("connect");
    if (link && !BluetoothAdapter.getDefaultAdapter().isEnabled()) return Answers.failed("error: Bluetooth is off (bluetooth on)");
    Remote before = remote(address);
    Set<Integer> profiles = new LinkedHashSet<>(before != null ? before.supported : List.of(BluetoothProfile.A2DP, BluetoothProfile.HEADSET));
    Set<UUID> uuids = new LinkedHashSet<>();
    String name = null;
    int battery = -1, deviceClass = -1;
    for (int i = 3; i < a.length; i++) {
      String value = a[i].substring(a[i].indexOf('=') + 1);
      try {
        if (a[i].startsWith("name=")) {
          // The rest of the line: a name has spaces.
          name = String.join(" ", Arrays.asList(a).subList(i, a.length)).substring("name=".length()).trim();
          break;
        } else if (a[i].startsWith("profiles=")) {
          profiles.clear();
          for (String p : value.equals("none") ? new String[0] : value.split(",")) {
            profiles.add(switch (p) {
              case "a2dp" -> BluetoothProfile.A2DP;
              case "hfp" -> BluetoothProfile.HEADSET;
              default -> throw new IllegalArgumentException("profiles are a2dp and hfp, not " + p);
            });
          }
        } else if (link && a[i].startsWith("battery=")) {
          battery = level(value);
          if (battery < 0) throw new IllegalArgumentException("the battery is 0 to 100");
        } else if (a[i].startsWith("uuids=")) {
          for (String u : value.split(",")) uuids.add(uuid(u));
        } else if (a[i].startsWith("class=")) {
          deviceClass = Integer.parseInt(value.replaceFirst("^0[xX]", ""), 16);
        } else {
          return Answers.failed(USAGE);
        }
      } catch (IllegalArgumentException e) {
        return Answers.failed("error: " + Answers.oneLine(e));
      }
    }

    Remote r;
    boolean known, fresh, first;
    BluetoothDevice device = device(address);
    synchronized (ClassicBluetooth.class) {
      known = remotes.containsKey(address);
      first = remotes.values().stream().allMatch(o -> o.profiles.isEmpty());
      r = remotes.computeIfAbsent(address, Remote::new);
      if (name != null && !name.isEmpty()) r.name = name;
      if (r.name == null) r.name = "Bluetooth " + address.substring(12).replace(":", "");
      if (profiles.contains(BluetoothProfile.A2DP)) r.uuids.addAll(List.of(uuid("110b"), uuid("110e")));  // audio sink, AVRCP
      if (profiles.contains(BluetoothProfile.HEADSET)) r.uuids.add(uuid("111e"));  // hands-free
      r.uuids.addAll(uuids);
      if (deviceClass >= 0) r.deviceClass = deviceClass;
      if (r.deviceClass == 0) r.deviceClass = profiles.isEmpty() ? UNCATEGORIZED : HEADPHONES;
      r.supported = new LinkedHashSet<>(profiles);
      fresh = link && !r.connected;
      if (link) r.connected = true;
      profiles.removeAll(r.profiles);
    }
    ShadowBluetoothDevice s = Shadow.extract(device);
    s.setName(r.name);
    s.setType(BluetoothDevice.DEVICE_TYPE_CLASSIC);
    s.setBluetoothClass(ReflectionHelpers.callConstructor(BluetoothClass.class, ClassParameter.from(int.class, r.deviceClass)));
    s.setUuids(r.uuids.stream().map(ParcelUuid::new).toArray(ParcelUuid[]::new));
    if (fresh) s.setBatteryLevel(BluetoothDevice.BATTERY_LEVEL_UNKNOWN);
    if (link) s.setConnected(true);
    s.setBondState(BluetoothDevice.BOND_BONDED);
    if (!known) {
      send(app, new Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
          .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
          .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING), device);
    }
    if (!link) return "ok (paired)";
    if (fresh) send(app, new Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_BREDR), device);
    if (first && !profiles.isEmpty()) adapterState(app, device, BluetoothAdapter.STATE_DISCONNECTED, BluetoothAdapter.STATE_CONNECTING);
    for (int p : profiles) {
      profileState(app, device, p, BluetoothProfile.STATE_DISCONNECTED, BluetoothProfile.STATE_CONNECTING);
      AudioDeviceInfo output;
      synchronized (ClassicBluetooth.class) {
        r.profiles.add(p);
        boolean media = p == BluetoothProfile.A2DP;
        output = AudioDevices.make(nextAudioId++, media ? DEVICE_OUT_BLUETOOTH_A2DP : DEVICE_OUT_BLUETOOTH_SCO_HEADSET, r.name, address);
        if (media) r.media = output;
        else r.call = output;
      }
      profileState(app, device, p, BluetoothProfile.STATE_CONNECTING, BluetoothProfile.STATE_CONNECTED);
      SystemBroadcasts.ShadowSimAudioManager.outputs(true, output);
    }
    if (first && !profiles.isEmpty()) adapterState(app, device, BluetoothAdapter.STATE_CONNECTING, BluetoothAdapter.STATE_CONNECTED);
    if (profiles.contains(BluetoothProfile.A2DP)) route(app);
    if (battery >= 0) battery(app, r, battery);
    return "ok (connected)";
  }

  private static UUID uuid(String s) {
    if (s.matches("[0-9a-fA-F]{4}")) s = "0000" + s;
    if (s.matches("[0-9a-fA-F]{8}")) s += BASE_UUID;
    if (!s.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw new IllegalArgumentException("not a UUID: " + s);
    return UUID.fromString(s);
  }

  /** The device went: it was turned off, is out of range, or the adapter shuts down. */
  private static void disconnect(Application app, Remote r) {
    BluetoothDevice device = device(r.address);
    Set<Integer> profiles;
    AudioDeviceInfo media, call;
    boolean playing;
    synchronized (ClassicBluetooth.class) {
      if (!r.connected) return;
      playing = r.media != null && r.media == media();
      r.connected = false;
      profiles = new LinkedHashSet<>(r.profiles);
      media = r.media;
      call = r.call;
      r.media = r.call = null;
      r.profiles.clear();
    }
    Rfcomm.gone(r.address);
    if (media != null) {
      if (playing) app.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));  // not when media stays on another's
      SystemBroadcasts.ShadowSimAudioManager.outputs(false, media);
    }
    if (call != null) SystemBroadcasts.ShadowSimAudioManager.outputs(false, call);
    for (int p : profiles) {
      profileState(app, device, p, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_DISCONNECTING);
      profileState(app, device, p, BluetoothProfile.STATE_DISCONNECTING, BluetoothProfile.STATE_DISCONNECTED);
    }
    if (!profiles.isEmpty() && all().stream().allMatch(o -> o.profiles.isEmpty())) {
      adapterState(app, device, BluetoothAdapter.STATE_CONNECTED, BluetoothAdapter.STATE_DISCONNECTING);
      adapterState(app, device, BluetoothAdapter.STATE_DISCONNECTING, BluetoothAdapter.STATE_DISCONNECTED);
    }
    if (media != null) route(app);
    battery(app, r, BluetoothDevice.BATTERY_LEVEL_UNKNOWN);
    ShadowBluetoothDevice s = Shadow.extract(device);
    s.setConnected(false);
    send(app, new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_BREDR), device);
  }

  /** The adapter is about to be off: no link survives it. */
  static void adapterOff(Application app) {
    for (Remote r : all()) disconnect(app, r);
  }

  /** The pairing is removed, by the command or by removeBond(): false where DEVICE is none of these. */
  public static boolean forget(BluetoothDevice device) {
    Remote r = remote(device.getAddress());
    if (r == null) return false;
    Application app = RuntimeEnvironment.getApplication();
    disconnect(app, r);
    synchronized (ClassicBluetooth.class) {
      remotes.remove(r.address);
    }
    ShadowBluetoothDevice s = Shadow.extract(device);
    s.setBondState(BluetoothDevice.BOND_NONE);
    send(app, new Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
        .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDED), device);
    return true;
  }

  private static void battery(Application app, Remote r, int level) {
    synchronized (ClassicBluetooth.class) {
      if (r.battery == level) return;
      r.battery = level;
    }
    BluetoothDevice device = device(r.address);
    ShadowBluetoothDevice s = Shadow.extract(device);
    s.setBatteryLevel(level);
    send(app, new Intent(ACTION_BATTERY_LEVEL_CHANGED).putExtra(EXTRA_BATTERY_LEVEL, level), device);
  }

  // ---------------------------------------------------------------- what apps are told

  private static void profileState(Application app, BluetoothDevice device, int profile, int from, int to) {
    send(app, new Intent(profile == BluetoothProfile.A2DP ? BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED : BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        .putExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, from)
        .putExtra(BluetoothProfile.EXTRA_STATE, to), device);
  }

  private static void adapterState(Application app, BluetoothDevice device, int from, int to) {
    send(app, new Intent(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
        .putExtra(BluetoothAdapter.EXTRA_PREVIOUS_CONNECTION_STATE, from)
        .putExtra(BluetoothAdapter.EXTRA_CONNECTION_STATE, to), device);
  }

  /** As the stack sends them: to those who may hear of devices, BLUETOOTH_CONNECT from API 31. */
  private static void send(Application app, Intent intent, BluetoothDevice device) {
    if (app.getApplicationInfo().targetSdkVersion >= 31
        && app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
    app.sendBroadcast(intent.putExtra(BluetoothDevice.EXTRA_DEVICE, device));
  }

  /**
   * The framework MediaRouter's Bluetooth route, named after the headphones and selected, which AndroidX's MediaRouter
   * shows too; or none. AudioService says so with an AudioRoutesInfo, whose only constructor with a name is from a Parcel.
   */
  private static void route(Application app) {
    if (Looper.myLooper() != Looper.getMainLooper()) {  // removeBond() and disable() can be called on any; the callbacks are the main one's
      new Handler(Looper.getMainLooper()).post(() -> route(app));
      return;
    }
    AudioDeviceInfo to = media();
    MediaRouter router = app.getSystemService(MediaRouter.class);
    Object routes = ReflectionHelpers.getStaticField(MediaRouter.class, "sStatic");
    if (router == null || routes == null) return;
    Parcel p = Parcel.obtain();
    try {
      TextUtils.writeToParcel(to == null ? null : to.getProductName(), p, 0);
      p.writeInt(0);  // MAIN_SPEAKER
      p.setDataPosition(0);
      Class<?> type = Class.forName("android.media.AudioRoutesInfo", false, MediaRouter.class.getClassLoader());
      android.os.Parcelable.Creator<?> creator = ReflectionHelpers.getStaticField(type, "CREATOR");
      ReflectionHelpers.callInstanceMethod(routes, "updateAudioRoutes", new ClassParameter(type, creator.createFromParcel(p)));
      MediaRouter.RouteInfo selected = ReflectionHelpers.getField(routes, to == null ? "mDefaultAudioVideo" : "mBluetoothA2dpRoute");
      if (selected != null) router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, selected);
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException(e);
    } finally {
      p.recycle();
    }
  }

  // ---------------------------------------------------------------- what the shadows ask

  private static BluetoothDevice device(String address) {
    return BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address);
  }

  /** The paired devices. */
  public static List<BluetoothDevice> paired() {
    List<BluetoothDevice> l = new ArrayList<>();
    for (Remote r : all()) l.add(device(r.address));
    return l;
  }

  static synchronized boolean any(int profile) {
    return remotes.values().stream().anyMatch(r -> r.profiles.contains(profile));
  }

  static List<BluetoothDevice> connected(int profile) {
    List<BluetoothDevice> l = new ArrayList<>();
    for (Remote r : all()) if (has(r.address, profile)) l.add(device(r.address));
    return l;
  }

  private static synchronized boolean has(String address, int profile) {
    Remote r = remotes.get(address);
    return r != null && r.profiles.contains(profile);
  }

  /** Whether the device is connected and has the serial service. */
  static synchronized boolean offers(String address, UUID service) {
    Remote r = remotes.get(address);
    return r != null && r.connected && r.uuids.contains(service);
  }

  /** The headphones media plays on, those that connected last; or null. */
  static synchronized AudioDeviceInfo media() {
    AudioDeviceInfo last = null;
    for (Remote r : remotes.values()) if (r.media != null && (last == null || r.media.getId() > last.getId())) last = r.media;
    return last;
  }

  /** The outputs there are for calls, and with MEDIA those for media. */
  static synchronized List<AudioDeviceInfo> outputs(boolean media) {
    if (remotes.isEmpty()) return List.of();
    List<AudioDeviceInfo> l = new ArrayList<>();
    for (Remote r : remotes.values()) {
      if (media && r.media != null) l.add(r.media);
      if (r.call != null) l.add(r.call);
    }
    return l;
  }

  /** A proxy for PROFILE, handed to LISTENER on the main thread as the profile's service connects; false: not one of these. */
  static boolean proxy(BluetoothProfile.ServiceListener listener, int profile) {
    Class<? extends BluetoothProfile> type = profile == BluetoothProfile.A2DP ? BluetoothA2dp.class : BluetoothHeadset.class;
    BluetoothProfile proxy = Shadow.newInstanceOf(type);
    new Handler(Looper.getMainLooper()).post(() -> listener.onServiceConnected(profile, proxy));
    return true;
  }

  private static List<BluetoothDevice> connectedFor(int profile, List<BluetoothDevice> tests) {
    dev.apksim.ble.Ble.enforceConnect("getConnectedDevices", RuntimeEnvironment.getApplication().getAttributionSource());
    List<BluetoothDevice> l = connected(profile);
    for (BluetoothDevice d : tests) if (!l.contains(d)) l.add(d);
    return l;
  }

  private static boolean isConnected(int profile, BluetoothDevice device) {
    dev.apksim.ble.Ble.enforceConnect("getConnectionState", RuntimeEnvironment.getApplication().getAttributionSource());
    return device != null && has(device.getAddress(), profile);
  }

  private static List<BluetoothDevice> matching(int profile, int[] states, List<BluetoothDevice> tests) {
    boolean wanted = Arrays.stream(states).anyMatch(s -> s == BluetoothProfile.STATE_CONNECTED);
    return wanted ? connectedFor(profile, tests) : tests;
  }

  /** The proxies' answers: the devices connected here, and any a test gave Robolectric's shadow. */
  @Implements(BluetoothA2dp.class)
  public static class ShadowSimBluetoothA2dp extends ShadowBluetoothA2dp {
    @Implementation
    @Override
    protected List<BluetoothDevice> getConnectedDevices() {
      return connectedFor(BluetoothProfile.A2DP, super.getConnectedDevices());
    }

    @Implementation
    @Override
    protected List<BluetoothDevice> getDevicesMatchingConnectionStates(int[] states) {
      return matching(BluetoothProfile.A2DP, states, super.getDevicesMatchingConnectionStates(states));
    }

    @Implementation
    @Override
    protected int getConnectionState(BluetoothDevice device) {
      return isConnected(BluetoothProfile.A2DP, device) ? BluetoothProfile.STATE_CONNECTED : super.getConnectionState(device);
    }
  }

  @Implements(BluetoothHeadset.class)
  public static class ShadowSimBluetoothHeadset extends ShadowBluetoothHeadset {
    @Implementation
    @Override
    protected List<BluetoothDevice> getConnectedDevices() {
      return connectedFor(BluetoothProfile.HEADSET, super.getConnectedDevices());
    }

    @Implementation
    @Override
    protected List<BluetoothDevice> getDevicesMatchingConnectionStates(int[] states) {
      return matching(BluetoothProfile.HEADSET, states, super.getDevicesMatchingConnectionStates(states));
    }

    @Implementation
    @Override
    protected int getConnectionState(BluetoothDevice device) {
      return isConnected(BluetoothProfile.HEADSET, device) ? BluetoothProfile.STATE_CONNECTED : super.getConnectionState(device);
    }
  }
}
