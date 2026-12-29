package dev.apksim.art;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Talk adb directly, without commandeering the user's adb server or requiring platform-tools. */
public final class AdbTest {
  private final Socket socket;
  private final DataInputStream in;
  private int local;

  private static void expect(boolean ok) { if (!ok) throw new AssertionError(); }

  private AdbTest(Socket socket) throws IOException {
    this.socket = socket;
    socket.setSoTimeout(5000);
    in = new DataInputStream(socket.getInputStream());
  }

  private void send(String tag, int a, int b, byte[] data) throws IOException {
    ByteBuffer buf = ByteBuffer.allocate(24 + data.length).order(LITTLE_ENDIAN).put(tag.getBytes(UTF_8));
    buf.putInt(a).putInt(b).putInt(data.length).putInt(0).putInt(~buf.getInt(0)).put(data);
    socket.getOutputStream().write(buf.array());
  }

  private byte[] read(String tag) throws IOException {
    ByteBuffer buf = ByteBuffer.allocate(24).order(LITTLE_ENDIAN);
    in.readFully(buf.array());
    expect(new String(buf.array(), 0, 4, UTF_8).equals(tag));
    expect(buf.getInt(20) == ~buf.getInt(0));
    if (tag.equals("OKAY")) local = buf.getInt(4);
    if (!tag.equals("CNXN")) expect(buf.getInt(8) == 7 && buf.getInt(4) == local);
    byte[] data = new byte[buf.getInt(12)];
    in.readFully(data);
    if (tag.equals("WRTE")) send("OKAY", 7, local, new byte[0]);
    return data;
  }

  private void open(String service) throws IOException {
    send("OPEN", 7, 0, (service + "\0").getBytes(UTF_8));
    read("OKAY");
  }

  private String result(int exit) throws IOException {
    ByteBuffer header = ByteBuffer.wrap(read("WRTE")).order(LITTLE_ENDIAN);
    expect(header.get() == (exit == 0 ? 1 : 2));
    byte[] message = read("WRTE");
    expect(header.getInt() == message.length);
    expect(Arrays.equals(read("WRTE"), new byte[]{3, 1, 0, 0, 0, (byte) exit}));
    read("CLSE");
    return new String(message, UTF_8);
  }

  private void shell(Control control) throws Exception {
    send("CNXN", 0x01000001, 4096, "host::".getBytes(UTF_8));
    expect(new String(read("CNXN"), UTF_8).startsWith("device::"));
    open("shell,v2,raw:pm list packages");
    expect(result(0).equals("package:dev.apksim.fixture\n"));
    open("exec:getprop ro.build.version.sdk");
    expect(new String(read("WRTE"), UTF_8).equals(dev.apksim.ArtManifest.DEVICE_SDK + "\n"));
    read("CLSE");
    open("shell,v2,raw:apksim shot forbidden.png");
    expect(result(1).contains("unsupported"));
    open("shell,v2,raw:input tap 5 7");
    Control.Request tap = control.requests.poll(5, TimeUnit.SECONDS);
    expect(tap != null && tap.line().equals("tap 5 7"));
    tap.answer().complete("error: test input failure");
    expect(result(1).contains("test input failure"));
    expect(tap.sent().await(5, TimeUnit.SECONDS));
    open("shell,v2,raw:apksim ping");
    Control.Request ping = control.requests.poll(5, TimeUnit.SECONDS);
    expect(ping != null && ping.line().equals("ping"));
    ping.answer().complete("pong");
    expect(result(0).equals("pong\n"));
  }

  private void block(String tag, String data) throws IOException {
    byte[] bytes = data.getBytes(UTF_8);
    send("WRTE", 7, local, ByteBuffer.allocate(8 + bytes.length).order(LITTLE_ENDIAN)
        .put(tag.getBytes(UTF_8)).putInt(bytes.length).put(bytes).array());
    read("OKAY");
  }

  private void sync(GuestFiles files) throws IOException {
    String path = "/sdcard/folder/text";
    open("sync:");
    block("SEND", path + ",33206");
    block("DATA", "one");
    block("DATA", "two");
    block("DONE", "");
    expect(new String(read("WRTE"), UTF_8).startsWith("OKAY"));
    expect(new String(files.read("/storage/emulated/0/folder/text"), UTF_8).equals("onetwo"));
    block("RECV", path);
    expect(new String(read("WRTE"), UTF_8).startsWith("DATA"));
    expect(new String(read("WRTE"), UTF_8).equals("onetwo"));
    expect(new String(read("WRTE"), UTF_8).startsWith("DONE"));
    block("SEND", path + ",33206");
    block("DATA", "uncommitted");
    block("BAD!", "");
    expect(new String(read("WRTE"), UTF_8).startsWith("FAIL"));
    read("WRTE");
    read("CLSE");
    expect(new String(files.read("/storage/emulated/0/folder/text"), UTF_8).equals("onetwo"));
    for (String name : List.of("/sdcard/../data", "/sdcard2/file", "/data/user/0", "/tmp")) {
      open("sync:");
      block("RECV", name);
      expect(new String(read("WRTE"), UTF_8).startsWith("FAIL"));
      read("WRTE");
      read("CLSE");
    }
  }

  private void refuse(String destination) throws IOException {
    local = 0;
    send("OPEN", 7, 0, (destination + "\0").getBytes(UTF_8));
    read("CLSE");
  }

  private void forward(Vm vm) throws Exception {
    for (String invalid : List.of("tcp:0", "tcp:65536", "tcp:-1", "tcp:example.test:80", "localabstract:", "localfilesystem:/tmp/test"))
      refuse(invalid);
    // A host listener must be invisible, even if its port is exactly the one a guest binds.
    try (ServerSocket host = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      int port = host.getLocalPort();
      String destination = "tcp:" + port;
      refuse(destination);
      Object server = vm.construct("Ljava/net/ServerSocket;", "(I)V", port);
      expect((int) vm.call(server, "getLocalPort", "()I") == port);
      vm.call(server, "setSoTimeout", "(I)V", 3000);
      try {
        open(destination);
        Object peer = vm.call(server, "accept", "()Ljava/net/Socket;");
        var in = (InputStream) vm.call(peer, "getInputStream", "()Ljava/io/InputStream;");
        var out = (OutputStream) vm.call(peer, "getOutputStream", "()Ljava/io/OutputStream;");
        out.write("ready".getBytes(UTF_8)); // server speaks first
        expect(new String(read("WRTE"), UTF_8).equals("ready"));
        byte[] data = new byte[4096];
        new Random(7).nextBytes(data);
        for (int i = 0; i < 30; i++) {
          send("WRTE", 7, local, data);
          read("OKAY");
          expect(Arrays.equals(data, in.readNBytes(data.length)));
        }
        out.write(new byte[8200]);
        int total = 0;
        while (total < 8200) total += read("WRTE").length;
        expect(total == 8200);
        vm.call(peer, "close", "()V");
        read("CLSE");
        // Java clients still reach the same listener while offline.
        try (Socket client = new GuestSocket(vm)) {
          client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
          Object second = vm.call(server, "accept", "()Ljava/net/Socket;");
          client.getOutputStream().write(123);
          expect(((InputStream) vm.call(second, "getInputStream", "()Ljava/io/InputStream;")).read() == 123);
          vm.call(second, "close", "()V");
        }
      } finally { vm.call(server, "close", "()V"); }
      refuse(destination);
      host.setSoTimeout(80);
      try (Socket unwanted = host.accept()) { throw new AssertionError("forward reached host"); }
      catch (SocketTimeoutException expected) { }
    }
    Object listener = vm.construct("Landroid/net/LocalServerSocket;", "(Ljava/lang/String;)V", "test-bridge");
    try {
      open("localabstract:test-bridge");
      Object peer = vm.call(listener, "accept", "()Landroid/net/LocalSocket;");
      Object credentials = vm.call(peer, "getPeerCredentials", "()Landroid/net/Credentials;");
      expect((int) vm.call(credentials, "getUid", "()I") == 2000);
      var stream = (InputStream) vm.call(peer, "getInputStream", "()Ljava/io/InputStream;");
      send("WRTE", 7, local, "binary\0".getBytes(UTF_8));
      read("OKAY");
      expect(new String(stream.readNBytes(7), UTF_8).equals("binary\0"));
      send("CLSE", 7, local, new byte[0]);
      read("CLSE");
      expect(stream.read() == -1);
      vm.call(peer, "close", "()V");
    } finally { vm.call(listener, "close", "()V"); }
    refuse("localabstract:test-bridge");
    open("exec:getprop ro.build.version.release");
    expect(new String(read("WRTE"), UTF_8).equals("17\n"));
    read("CLSE");
  }

  public static void main(String[] args) throws Exception {
    Vm vm = new Vm(List.of(), "dev.apksim.fixture");
    vm.network = false;
    var shell = new AdbShell(vm, null);
    new Main.Environment(false, 1, 1, null, List.of("light 345", "proximity near"), List.of(), List.of()).apply(vm);
    expect(new String(shell.run("pm list features"), UTF_8).contains("feature:android.hardware.bluetooth_le\n"));
    shell.run("svc bluetooth disable");
    expect(new String(shell.run("dumpsys bluetooth_manager"), UTF_8).startsWith("off (STATE_OFF"));
    shell.run("cmd bluetooth_manager enable");
    expect(new String(shell.run("apksim bluetooth"), UTF_8).startsWith("on (STATE_ON"));
    expect(new String(shell.run("apksim ble"), UTF_8).contains("scans=0"));
    String readings = new String(shell.run("apksim sensor list"), UTF_8);
    expect(readings.contains("light: 345.00") && readings.contains("proximity: 0.00"));
    expect(new String(shell.run("apksim location 10 20"), UTF_8).equals("ok\n"));
    expect(new String(shell.run("apksim location"), UTF_8).equals("10.000000, 20.000000\n"));
    expect(new String(shell.run("apksim location none"), UTF_8).equals("ok\n"));
    try (Control control = new Control(-1, null); AdbServer server = AdbServer.listen(0, vm, control);
         Socket socket = new Socket("127.0.0.1", server.port())) {
      AdbTest adb = new AdbTest(socket);
      adb.shell(control);
      adb.sync(vm.storage);
      adb.forward(vm);
    }
    System.out.println("ART adb passed");
  }
}
