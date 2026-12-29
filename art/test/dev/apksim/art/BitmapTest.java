package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Decoders, encoders and the Bitmap calls apps make. Reference pixels come from libwebp's dwebp. */
public final class BitmapTest {
  private static final String BITMAP = "Landroid/graphics/Bitmap;", CONFIG = "Landroid/graphics/Bitmap$Config;",
      FACTORY = "Landroid/graphics/BitmapFactory;", OPTIONS = "Landroid/graphics/BitmapFactory$Options;";
  private static Vm vm;

  private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
  private static void same(String what, Object expected, Object got) {
    if (!expected.equals(got)) throw new AssertionError(what + ": expected " + show(expected) + ", got " + show(got));
  }
  private static String show(Object o) { return o instanceof Integer i ? i + " (" + Integer.toHexString(i) + ")" : String.valueOf(o); }
  private static byte[] file(String name) throws IOException { return Files.readAllBytes(Path.of("art/test/images", name)); }
  private static Object constant(String type, String name) { return vm.framework.graphics.constant(type, name); }
  private static int pixel(Object bitmap, int x, int y) { return (int) vm.call(bitmap, "getPixel", "(II)I", x, y); }
  private static Obj bitmap(int w, int h, String config) {
    return (Obj) vm.callStatic(BITMAP, "createBitmap", "(II" + CONFIG + ")" + BITMAP, w, h, constant(CONFIG, config));
  }

  private static long crc(Obj bitmap) {
    int w = (int) vm.call(bitmap, "getWidth", "()I"), h = (int) vm.call(bitmap, "getHeight", "()I");
    int[] all = new int[w * h];
    vm.call(bitmap, "getPixels", "([IIIIIII)V", all, 0, w, 0, 0, w, h);
    CRC32 crc = new CRC32();
    for (int p : all) { crc.update(p >>> 16); crc.update(p >>> 8); crc.update(p); }
    return crc.getValue();
  }

  private static Obj decode(byte[] data, Obj options) {
    return (Obj) vm.callStatic(FACTORY, "decodeByteArray", "([BII" + OPTIONS + ")" + BITMAP, data, 0, data.length, options);
  }

  private static void near(String what, Obj a, Obj b, int tolerance) {
    int w = (int) vm.call(a, "getWidth", "()I"), h = (int) vm.call(a, "getHeight", "()I");
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
      int p = pixel(a, x, y), q = pixel(b, x, y);
      // Straight colors of faint pixels carry no information.
      if (p >>> 24 < 32 && Math.abs((p >>> 24) - (q >>> 24)) <= 1) continue;
      for (int s = 0; s < 32; s += 8) if (Math.abs((p >>> s & 255) - (q >>> s & 255)) > tolerance)
        throw new AssertionError(what + " at " + x + "," + y + ": " + Integer.toHexString(p) + " and " + Integer.toHexString(q));
    }
  }

  private static void formats() throws IOException {
    Obj lossy = decode(file("lossy.webp"), null);
    same("lossy webp pixels", 0x6821d7a6L, crc(lossy));
    check(vm.call(lossy, "hasAlpha", "()Z").equals(0), "alpha in an opaque file");
    Obj png = decode(file("alpha.png"), null), webp = decode(file("alpha.webp"), null);
    check(vm.call(webp, "hasAlpha", "()Z").equals(1), "lost alpha");
    int[] lossless = {0xffff0000, 0xff00ff00, 0xff0000ff};
    Obj first = decode(file("animated.webp"), null);
    for (int i = 0; i < 3; i++) same("first frame " + i, i == 0 ? lossless[0] : 0, pixel(first, 8 * i + 4, 8));
    near("lossless webp", decode(file("lossless.webp"), null), decode(file("lossless.png"), null), 0);
    for (int i = 0; i < 64; i++) same("alpha plane " + i, pixel(png, i, i) >>> 24, pixel(webp, i, i) >>> 24);
    // Every encoder's output reads back.
    for (String format : new String[]{"PNG", "WEBP", "WEBP_LOSSLESS", "JPEG"}) {
      var out = new java.io.ByteArrayOutputStream();
      check(vm.call(lossy, "compress", "(Landroid/graphics/Bitmap$CompressFormat;ILjava/io/OutputStream;)Z",
          constant("Landroid/graphics/Bitmap$CompressFormat;", format), 100, out).equals(1), format);
      near(format, lossy, decode(out.toByteArray(), null), format.equals("JPEG") ? 90 : 0);
    }
    Images.Movie movie = Images.movie(file("animated.webp"));
    same("frames", 3, movie.frames().size());
    byte[] damaged = Arrays.copyOf(file("lossy.webp"), 200);
    decode(damaged, null); // a cut file may show its top part, or nothing, but does not throw
    check(decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13}, null) == null, "decoded noise");
  }

  private static void options() throws IOException {
    Obj options = vm.construct(OPTIONS);
    options.fields.put("inJustDecodeBounds", 1);
    check(decode(file("lossy.webp"), options) == null, "bounds only");
    same("outWidth", 123, options.fields.get("outWidth"));
    same("outHeight", 77, options.fields.get("outHeight"));
    same("outMimeType", "image/webp", options.fields.get("outMimeType"));
    options.fields.put("inJustDecodeBounds", 0);
    options.fields.put("inSampleSize", 4);
    Obj small = decode(file("lossy.webp"), options);
    int sampled = (int) vm.call(small, "getWidth", "()I");
    check(sampled == 30 || sampled == 31, "sampled width " + sampled);
    options.fields.put("inSampleSize", 1);
    options.fields.put("inDensity", 160);
    options.fields.put("inTargetDensity", 320);
    same("scaled width", 246, vm.call(decode(file("lossy.webp"), options), "getWidth", "()I"));
    options.fields.put("inMutable", 1);
    check(vm.call(decode(file("lossy.webp"), options), "isMutable", "()Z").equals(1), "inMutable");
  }

  private static void pixels() {
    Obj b = bitmap(4, 4, "ARGB_8888");
    vm.call(b, "setPixel", "(III)V", 1, 2, 0x80ff0000);
    same("half red", 0x80ff0000, pixel(b, 1, 2));
    vm.call(b, "eraseColor", "(I)V", 0xff102030);
    same("erased", 0xff102030, pixel(b, 3, 3));
    Obj copy = (Obj) vm.call(b, "copy", "(" + CONFIG + "Z)" + BITMAP, constant(CONFIG, "RGB_565"), 0);
    same("565", 0xff102031, pixel(copy, 0, 0));
    try {
      vm.call(copy, "setPixel", "(III)V", 0, 0, 0);
      throw new AssertionError("wrote an immutable bitmap");
    } catch (Vm.Thrown e) { check(e.value instanceof IllegalStateException, String.valueOf(e.value)); }
    int[] block = new int[16];
    for (int i = 0; i < 16; i++) block[i] = 0xff000000 | i * 0x101010;
    vm.call(b, "setPixels", "([IIIIIII)V", block, 0, 4, 0, 0, 4, 4);
    int[] read = new int[8];
    vm.call(b, "getPixels", "([IIIIIII)V", read, 1, 3, 2, 1, 2, 2);
    check(Arrays.equals(read, new int[]{0, block[6], block[7], 0, block[10], block[11], 0, 0}), Arrays.toString(read));
    Obj part = (Obj) vm.callStatic(BITMAP, "createBitmap", "(" + BITMAP + "IIII)" + BITMAP, b, 1, 1, 2, 2);
    same("crop", block[10], pixel(part, 1, 1));
    Obj big = (Obj) vm.callStatic(BITMAP, "createScaledBitmap", "(" + BITMAP + "IIZ)" + BITMAP, b, 8, 8, 0);
    same("nearest", block[5], pixel(big, 3, 3));
    Obj turn = vm.construct("Landroid/graphics/Matrix;");
    vm.call(turn, "postRotate", "(F)V", Gfx.bits(90));
    Obj turned = (Obj) vm.callStatic(BITMAP, "createBitmap", "(" + BITMAP + "IIIILandroid/graphics/Matrix;Z)" + BITMAP, b, 0, 0, 4, 4, turn, 0);
    same("rotated corner", block[12], pixel(turned, 0, 0));
    same("bytes", 64, vm.call(b, "getByteCount", "()I"));
    check(vm.call(b, "sameAs", "(" + BITMAP + ")Z", b).equals(1), "sameAs");
    vm.call(b, "recycle", "()V");
    check(vm.call(b, "isRecycled", "()Z").equals(1), "recycled");
    try {
      pixel(b, 0, 0);
      throw new AssertionError("read a recycled bitmap");
    } catch (Vm.Thrown e) { check(e.value instanceof IllegalStateException, String.valueOf(e.value)); }
  }

  public static void main(String[] args) throws IOException {
    vm = new Vm(java.util.List.of(), "bitmap");
    formats();
    options();
    pixels();
    System.out.println("bitmap checks passed");
  }
}
