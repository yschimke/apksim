package dev.apksim.art;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** libz, libjnigraphics, hardware buffers, and libEGL and libGLES without a GPU, as native code calls them. */
final class ArmNativeLibsTest {
  private final Vm vm;
  private final ArmRuntime rt;
  private final ArmRuntime.State state;
  private final ArmCpu cpu;
  private final ArmMemory mem;

  static void run(Path apk) throws Exception {
    Vm vm = new Vm(List.of(), "test.libs");
    try (var threads = vm.threads) {
      vm.natives.enable(apk, true);
      ArmNativeLibsTest test = new ArmNativeLibsTest(vm);
      test.zlib();
      test.bitmaps();
      test.buffers();
      test.gl();
      threads.checkFailure();
    }
  }

  private ArmNativeLibsTest(Vm vm) throws Exception {
    this.vm = vm;
    rt = vm.natives.armRuntime();
    mem = rt.mem;
    state = rt.new State();
    rt.attach(state);
    cpu = new ArmCpu(mem);
    cpu.tls = state.tls;
  }

  private long call(String name, long... args) {
    System.arraycopy(args, 0, cpu.x, 0, args.length);
    return rt.libc.call(name, cpu, state);
  }

  private static void check(long expected, long value) {
    if (expected != value) throw new AssertionError("expected " + expected + ", got " + value);
  }

  private long copy(byte[] bytes) {
    long at = mem.allocate(bytes.length + 1);
    mem.put(at, bytes);
    return at;
  }

  /** Run a stream over the input, both sides in steps. Returns the output, and the input bytes used in used[0]. */
  private byte[] stream(String step, long z, byte[] in, int give, int room, long[] used) {
    long from = copy(in), to = mem.allocate(room);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int given = 0;
    mem.write(z, 8, from);
    mem.write(z + 8, 4, 0);
    for (int turns = 0; ; turns++) {
      if (turns > 1 << 20) throw new AssertionError("no end");
      if (mem.read(z + 8, 4) == 0) {
        int n = Math.min(give, in.length - given);
        given += n;
        mem.write(z + 8, 4, n);
      }
      mem.write(z + 24, 8, to);
      mem.write(z + 32, 4, room);
      int code = (int) call(step, z, given == in.length && step.equals("deflate") ? 4 : 0);
      out.write(mem.get(to, room - (int) mem.read(z + 32, 4)), 0, room - (int) mem.read(z + 32, 4));
      if (code == 1) break;
      check(0, code);
    }
    used[0] = mem.read(z + 16, 8);
    check(out.size(), mem.read(z + 40, 8));
    return out.toByteArray();
  }

  private void zlib() throws Exception {
    byte[] data = new byte[200_000];
    for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 251 * (i / 1000));
    CRC32 crc = new CRC32();
    crc.update(data);
    long at = copy(data), half = call("crc32", 0, at, 70_001);
    check(0, call("crc32", 0, 0, 0));
    check(crc.getValue(), call("crc32", half, at + 70_001, data.length - 70_001));
    check(0x11e60398, call("adler32", 1, copy("Wikipedia".getBytes()), 9));
    check(0x77073096, mem.read(call("get_crc_table") + 4, 4));

    ByteArrayOutputStream gz = new ByteArrayOutputStream();
    try (GZIPOutputStream out = new GZIPOutputStream(gz)) { out.write(data); }
    byte[] tail = Arrays.copyOf(gz.toByteArray(), gz.size() + 5); // bytes after the end stay unread
    long[] used = new long[1];
    long z = mem.allocate(112), version = copy("1.2.11\0".getBytes());
    for (int bits : new int[] {31, 47}) {
      mem.fill(z, 112, 0);
      check(0, call("inflateInit2_", z, bits, version, 112));
      for (int again = 0; again < 2; again++) {
        if (!Arrays.equals(data, stream("inflate", z, tail, 777, 5000, used))) throw new AssertionError("gzip " + bits);
        check(gz.size(), used[0]);
        check(0, call("inflateReset", z));
      }
      check(0, call("inflateEnd", z));
      check(-2, (int) call("inflate", z, 0));
    }
    for (int bits : new int[] {15, -15, 31}) {
      mem.fill(z, 112, 0);
      check(0, call("deflateInit2_", z, 6, 8, bits, 8, 0, version, 112));
      byte[] packed = stream("deflate", z, data, 30_000, 1000, used);
      check(data.length, used[0]);
      check(0, call("deflateEnd", z));
      if (bits == 31 && !Arrays.equals(data, new GZIPInputStream(new ByteArrayInputStream(packed)).readAllBytes())) throw new AssertionError("gzip");
      mem.fill(z, 112, 0);
      check(0, call("inflateInit2_", z, bits, version, 112));
      if (!Arrays.equals(data, stream("inflate", z, packed, packed.length, 65536, used))) throw new AssertionError("inflate " + bits);
      check(0, call("inflateEnd", z));
    }
    // A sync flush gives out everything so far, on a byte boundary.
    mem.fill(z, 112, 0);
    check(0, call("deflateInit2_", z, 6, 8, -15, 8, 0, version, 112));
    long to = mem.allocate(300_000);
    mem.write(z, 8, at);
    mem.write(z + 8, 4, 1000);
    mem.write(z + 24, 8, to);
    mem.write(z + 32, 4, 300_000);
    check(0, call("deflate", z, 2));
    check(0, mem.read(z + 8, 4));
    check(0xffff0000L, mem.read(mem.read(z + 24, 8) - 4, 4));
    call("deflateEnd", z);

    long size = mem.allocate(8);
    mem.write(size, 8, 300_000);
    check(0, call("compress", to, size, at, data.length));
    byte[] packed = mem.get(to, (int) mem.read(size, 8));
    Deflater same = new Deflater();
    same.setInput(data);
    same.finish();
    byte[] expected = new byte[300_000];
    check(same.deflate(expected), packed.length);
    long back = mem.allocate(data.length);
    mem.write(size, 8, data.length - 1);
    check(-5, call("uncompress", back, size, to, packed.length));
    mem.write(size, 8, data.length);
    check(0, call("uncompress", back, size, to, packed.length));
    check(0, mem.compare(at, back, data.length));
    packed[10] ^= 0x55;
    check(-3, call("uncompress", back, size, copy(packed), packed.length));
  }

  private void bitmaps() {
    Bitmaps.Pixels image = new Bitmaps.Pixels(3, 2);
    int[] pixels = Bitmaps.pixels(image);
    pixels[4] = 0x80402010;
    long ref = state.refs.local(Bitmaps.peer(vm, image)), out = mem.allocate(24);
    check(0, call("AndroidBitmap_getInfo", state.env, ref, out));
    check(3L | 2L << 32, mem.read(out, 8));
    check(12L | 1L << 32, mem.read(out + 8, 8));
    check(0, call("AndroidBitmap_lockPixels", state.env, ref, out));
    long at = mem.read(out, 8);
    check(0x80102040L, mem.read(at + 16, 4)); // red first in memory
    check(0, call("AndroidBitmap_lockPixels", state.env, ref, out));
    check(at, mem.read(out, 8));
    mem.write(at, 4, 0xff0000ffL);
    check(0, call("AndroidBitmap_unlockPixels", state.env, ref));
    check(0xffff0000, pixels[0]);
    check(0, call("AndroidBitmap_unlockPixels", state.env, ref));
    check(-1, call("AndroidBitmap_unlockPixels", state.env, ref));
    image.config = "RGB_565";
    pixels[0] = 0xffff8000;
    call("AndroidBitmap_lockPixels", state.env, ref, out);
    check(0xfc00, mem.read(mem.read(out, 8), 2));
    call("AndroidBitmap_unlockPixels", state.env, ref);
    check(0xffff8200, pixels[0]);
    check(-1, call("AndroidBitmap_getInfo", state.env, state.refs.local("text"), out));
  }

  private void buffers() {
    long about = mem.allocate(40), out = mem.allocate(8);
    mem.fill(about, 40, 0);
    mem.write(about, 4, 5);
    mem.write(about + 4, 4, 4);
    mem.write(about + 8, 4, 1);
    mem.write(about + 12, 4, 1);
    mem.write(about + 16, 8, 0x33);
    check(0, call("AHardwareBuffer_allocate", about, out));
    long buffer = mem.read(out, 8);
    mem.fill(about, 40, 0);
    call("AHardwareBuffer_describe", buffer, about);
    check(5L | 4L << 32, mem.read(about, 8));
    check(5, mem.read(about + 24, 4));
    check(0, call("AHardwareBuffer_lock", buffer, 0x33, -1, 0, out));
    mem.write(mem.read(out, 8) + 5 * 4 * 4 - 4, 4, 1);
    check(0, call("AHardwareBuffer_unlock", buffer, 0));
    call("AHardwareBuffer_release", buffer);
    mem.write(about + 8, 4, 2);
    check(-22, call("AHardwareBuffer_allocate", about, out));
  }

  private void gl() {
    check(0, call("eglGetDisplay", 0));
    check(0x3000, call("eglGetError"));
    check(0, call("eglInitialize", 0, 0, 0));
    check(0x3008, call("eglGetError"));
    check(0x3000, call("eglGetError"));
    check(0, call("glCreateShader", 0x8b31));
    check(0, call("glGetError"));
    long draw = call("eglGetProcAddress", copy("glDrawArrays\0".getBytes()));
    if (draw == 0 || draw != rt.system("glDrawArrays")) throw new AssertionError("glDrawArrays at " + draw);
    check(0, call("eglGetProcAddress", copy("noSuchFunction\0".getBytes())));
    check(0, rt.system("noSuchFunction"));
  }
}
