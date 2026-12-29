package dev.apksim.art;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Every cell of testapks/graphics-fixture against what Android's own renderer drew (expected.txt beside the APK). */
public final class DrawingTest {
  private static final int COLUMNS = 6, PITCH = 134, BLOCKS = 6, BLOCK = 20;
  private static long millis;

  public static void main(String[] args) throws Exception {
    Path folder = Path.of("testapks/graphics-fixture");
    Path file = folder.resolve("graphics-fixture.apk");
    var apk = Apk.read(file);
    var manifest = apk.manifest();
    Vm vm = new Vm(apk.files(), manifest.packageName());
    vm.resources.configure(file, "en-US");
    Framework app = vm.framework;
    app.manifest = manifest;
    app.clock = () -> millis;
    app.application(manifest.application());
    app.launch(manifest.activity(null));
    List<String> failed = new ArrayList<>();
    BufferedImage image = null;
    int cell = 0, all = 0;
    String page = "";
    for (String line : Files.readAllLines(folder.resolve("expected.txt"))) {
      if (line.startsWith("#")) continue;
      if (line.startsWith("page ")) {
        page = line.substring(5);
        String opened = app.command("open graphicsfixture://page?n=" + page);
        if (!opened.equals("ok")) throw new AssertionError(opened);
        app.tick();
        app.render();
        // Let the animations finish.
        for (int i = 0; i < 40; i++) { millis += 16; app.tick(); }
        image = app.render();
        cell = 0;
        continue;
      }
      int bar = line.indexOf('|');
      double off = distance(image, cell++, line.substring(bar + 1));
      all++;
      if (line.charAt(bar - 1) == '~') {
        double ink = distance(image, cell - 1, "f2f2f2".repeat(BLOCKS * BLOCKS));
        if (ink < 5) failed.add(page + "/" + line.substring(0, bar) + " is empty");
      } else if (off > 4) failed.add(page + "/" + line.substring(0, bar) + String.format(" is off by %.1f", off));
    }
    if (!failed.isEmpty()) throw new AssertionError(failed.size() + " of " + all + " cells differ:\n" + String.join("\n", failed));
    System.out.println(all + " drawing cells match");
  }

  /** The root mean square difference of the block colors, 0..255. */
  private static double distance(BufferedImage image, int cell, String blocks) {
    int left = 9 + cell % COLUMNS * PITCH, top = 20 + cell / COLUMNS * PITCH;
    double sum = 0;
    for (int b = 0; b < BLOCKS * BLOCKS; b++) {
      int expected = Integer.parseInt(blocks.substring(b * 6, b * 6 + 6), 16);
      int[] mean = new int[3];
      for (int y = 0; y < BLOCK; y++) for (int x = 0; x < BLOCK; x++) {
        int argb = image.getRGB(left + b % BLOCKS * BLOCK + x, top + b / BLOCKS * BLOCK + y);
        for (int k = 0; k < 3; k++) mean[k] += argb >> 16 - 8 * k & 255;
      }
      for (int k = 0; k < 3; k++) {
        double d = mean[k] / (double) (BLOCK * BLOCK) - (expected >> 16 - 8 * k & 255);
        sum += d * d;
      }
    }
    return Math.sqrt(sum / (3 * BLOCKS * BLOCKS));
  }
}
