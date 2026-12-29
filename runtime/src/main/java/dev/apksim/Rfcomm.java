package dev.apksim;

import android.app.compat.CompatChanges;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Build;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBluetoothSocket;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;
import org.robolectric.util.reflector.Reflector;

/**
 * Serial (RFCOMM) sockets to {@link ClassicBluetooth}'s devices: a headset's own control channel, a serial port. A socket
 * connects when the device is connected and has the service's UUID, and otherwise fails with a device's IOException.
 * What the app writes is told to `rfcommwatch` connections, `rfcomm write SOCKET ADDR UUID HEX`, and
 * `bluetooth rfcomm send ADDR HEX` is what the app reads; so a script or a program plays the device.
 */
public final class Rfcomm {
  private Rfcomm() {}

  private static final Map<Integer, Link> links = new LinkedHashMap<>();  // the open ones, guarded by itself
  private static int nextId = 1;
  private static final List<LinkedBlockingQueue<String>> watchers = new CopyOnWriteArrayList<>();

  /** BluetoothSocket's compat change, hidden. */
  private static final long MAKE_SOCKET_READ_BEHAVIOR_CONSISTENT = 383671392L;

  private static final class Link {
    final int id;
    final String address;
    final UUID uuid;
    // Guarded by the link: what the device sent and the app has not read yet.
    private final ArrayDeque<byte[]> sent = new ArrayDeque<>();
    private int read;  // of the first
    private boolean over;

    Link(int id, String address, UUID uuid) {
      this.id = id;
      this.address = address;
      this.uuid = uuid;
    }

    synchronized void send(byte[] value) {
      if (value.length > 0) sent.add(value);
      notifyAll();
    }

    /** Ended by either side. What the device sent before can still be read; a read of more fails. */
    synchronized void end(boolean discard) {
      over = true;
      if (discard) sent.clear();
      notifyAll();
    }

    synchronized int available() {
      int n = -read;
      for (byte[] b : sent) n += b.length;
      return Math.max(0, n);
    }

    synchronized int read(byte[] to, int at, int count) throws IOException {
      if (count == 0) return 0;
      while (sent.isEmpty()) {
        if (over) return ended();
        try {
          wait();
        } catch (InterruptedException e) {
          // The native read a device waits in does not end either.
          Thread.currentThread().interrupt();
          throw new IOException("interrupted");
        }
      }
      byte[] first = sent.peek();
      int n = Math.min(count, first.length - read);
      System.arraycopy(first, read, to, at, n);
      read += n;
      if (read == first.length) {
        sent.poll();
        read = 0;
      }
      return n;
    }

    /** What BluetoothSocket.read makes of the end: its IOException, or -1 for an app that targets Android 17. */
    private static int ended() throws IOException {
      if (Build.VERSION.SDK_INT >= 37 && CompatChanges.isChangeEnabled(MAKE_SOCKET_READ_BEHAVIOR_CONSISTENT)) return -1;
      throw new IOException("bt socket closed, read return: -1");
    }

    synchronized void check() throws IOException {
      if (over) throw new IOException("Broken pipe");
    }
  }

  // ---------------------------------------------------------------- the device's side

  static void reset() {
    synchronized (links) {
      for (Link l : links.values()) l.end(true);
      links.clear();
    }
  }

  /** The device of ADDRESS is gone. */
  static void gone(String address) {
    List<Link> ending = new ArrayList<>();
    synchronized (links) {
      for (Link l : links.values()) if (l.address.equals(address)) ending.add(l);
    }
    for (Link l : ending) end(l, true);
  }

  private static void end(Link l, boolean discard) {
    boolean was;
    synchronized (links) {
      was = links.remove(l.id) != null;
    }
    l.end(discard);
    if (was) tell("close " + l.id + " " + l.address + " " + l.uuid);
  }

  /** bluetooth rfcomm [send ADDR[#SOCKET] HEX | close ADDR[#SOCKET]] */
  static String command(String[] a) {
    if (a.length == 2) return describe();
    if (!(a[2].equals("send") && a.length == 5 || a[2].equals("close") && a.length == 4)) {
      return Answers.failed("usage: bluetooth rfcomm [send ADDR[#SOCKET] HEX | close ADDR[#SOCKET]]");
    }
    String[] to = a[3].split("#", 2);
    if (to.length > 1 && !to[1].matches("[0-9]{1,9}")) return Answers.failed("error: not a socket's number: " + to[1]);
    Link link = null;  // the newest one open
    synchronized (links) {
      for (Link l : links.values()) {
        if (l.address.equals(to[0].toUpperCase(Locale.ROOT)) && (to.length < 2 || l.id == Integer.parseInt(to[1]))) link = l;
      }
    }
    if (link == null) return Answers.failed("error: the app has no open RFCOMM socket to " + a[3]);
    if (a[2].equals("close")) {
      end(link, false);
      return "ok (socket " + link.id + ")";
    }
    byte[] value;
    try {
      value = HexFormat.of().parseHex(a[4]);
    } catch (IllegalArgumentException e) {
      return Answers.failed("error: not hex: " + Answers.oneLine(e));
    }
    link.send(value);
    return "ok (socket " + link.id + ")";
  }

  private static String describe() {
    synchronized (links) {
      StringBuilder b = new StringBuilder(links.size() + (links.size() == 1 ? " socket" : " sockets"));
      for (Link l : links.values()) b.append("; ").append(l.id).append(' ').append(l.address).append(' ').append(l.uuid);
      return b.toString();
    }
  }

  // ---------------------------------------------------------------- rfcommwatch

  private static void tell(String event) {
    for (LinkedBlockingQueue<String> w : watchers) w.add("rfcomm " + event);
  }

  /**
   * `rfcommwatch`: the connection gets a line for what happens on the sockets, those open now first: `rfcomm open SOCKET
   * ADDR UUID`, `rfcomm write SOCKET ADDR UUID HEX`, `rfcomm close SOCKET ADDR UUID`, and `rfcomm refused ADDR UUID` for a
   * connect() that failed. Until the program closes it.
   */
  static void serve(BufferedReader in, PrintWriter out) {
    LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
    synchronized (links) {
      for (Link l : links.values()) events.add("rfcomm open " + l.id + " " + l.address + " " + l.uuid);
      watchers.add(events);
    }
    out.println("ok rfcommwatch");
    Thread t = new Thread(() -> {
      try {
        while (!out.checkError()) out.println(events.take());
      } catch (InterruptedException e) {
        // the connection ended
      }
    }, "apksim-rfcommwatch");
    t.setDaemon(true);
    t.start();
    try {
      while (in.readLine() != null) {
        // nothing is asked on it
      }
    } catch (IOException e) {
      // the program went away
    } finally {
      watchers.remove(events);
      t.interrupt();
    }
  }

  // ---------------------------------------------------------------- the app's side

  /** The serial port service, which createRfcommSocket(channel) is taken to mean. */
  public static final UUID SERIAL_PORT = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");

  /** A new socket for each call, as a device makes one; Robolectric has one for all devices, which no longer connects once closed. */
  public static BluetoothSocket socket(BluetoothDevice device, UUID uuid) {
    BluetoothSocket socket = Shadow.newInstanceOf(BluetoothSocket.class);
    ShadowSimBluetoothSocket shadow = Shadow.extract(socket);
    shadow.device = device;
    shadow.uuid = Objects.requireNonNull(uuid);
    return socket;
  }

  /** A socket to a device's service. One that is not made here (an L2CAP channel) stays Robolectric's. */
  @Implements(BluetoothSocket.class)
  public static class ShadowSimBluetoothSocket extends ShadowBluetoothSocket {
    @RealObject BluetoothSocket real;
    private BluetoothDevice device;
    private UUID uuid;
    private volatile Link link;
    private volatile boolean closed;

    @Implementation
    @Override
    protected void connect() throws IOException {
      if (uuid == null) {
        super.connect();
        return;
      }
      dev.apksim.ble.Ble.enforceConnect("connect", RuntimeEnvironment.getApplication().getAttributionSource());
      if (closed) throw new IOException("socket closed");
      if (link != null) throw new IOException("already connected");
      String address = device.getAddress();
      Link l;
      synchronized (links) {  // with the check: a device that goes meanwhile finds the link, or there is none
        if (!ClassicBluetooth.offers(address, uuid)) {
          tell("refused " + address + " " + uuid);
          throw new IOException("read failed, socket might closed or timeout, read ret: -1");
        }
        l = new Link(nextId++, address, uuid);
        links.put(l.id, l);
        link = l;
        tell("open " + l.id + " " + address + " " + uuid);
      }
      if (closed) end(l, true);  // by another thread meanwhile
    }

    @Implementation
    @Override
    protected boolean isConnected() {
      return uuid == null ? super.isConnected() : link != null && !closed;
    }

    @Implementation
    @Override
    protected void close() throws IOException {
      if (uuid == null) {
        super.close();
        return;
      }
      closed = true;
      if (link != null) end(link, true);
    }

    @Implementation
    protected BluetoothDevice getRemoteDevice() {
      return uuid == null ? Reflector.reflector(SocketReflector.class, real).getRemoteDevice() : device;
    }

    @Implementation
    protected int getConnectionType() {
      return uuid == null ? Reflector.reflector(SocketReflector.class, real).getConnectionType() : BluetoothSocket.TYPE_RFCOMM;
    }

    @ForType(BluetoothSocket.class)
    interface SocketReflector {
      @Direct
      BluetoothDevice getRemoteDevice();

      @Direct
      int getConnectionType();
    }

    private Link open() throws IOException {
      Link l = link;
      if (l == null) throw new IOException("socket not connected");
      return l;
    }

    @Implementation
    @Override
    protected InputStream getInputStream() {
      if (uuid == null) return super.getInputStream();
      return new InputStream() {
        @Override
        public int read() throws IOException {
          byte[] one = new byte[1];
          return open().read(one, 0, 1) == 1 ? one[0] & 0xff : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
          Objects.checkFromIndexSize(off, len, b.length);
          return open().read(b, off, len);
        }

        @Override
        public int available() throws IOException {
          return open().available();
        }

        @Override
        public void close() throws IOException {
          real.close();
        }
      };
    }

    @Implementation
    @Override
    protected OutputStream getOutputStream() {
      if (uuid == null) return super.getOutputStream();
      return new OutputStream() {
        @Override
        public void write(int b) throws IOException {
          write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
          Objects.checkFromIndexSize(off, len, b.length);
          Link l = open();
          l.check();
          if (len > 0) tell("write " + l.id + " " + l.address + " " + l.uuid + " " + HexFormat.of().formatHex(b, off, off + len));
        }

        @Override
        public void close() throws IOException {
          real.close();
        }
      };
    }
  }
}
