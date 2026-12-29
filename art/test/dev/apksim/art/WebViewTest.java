package dev.apksim.art;

import dev.apksim.webview.Mac;
import java.awt.image.BufferedImage;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Opt-in only. No network, host paths, application window or installed browser profile. */
public final class WebViewTest implements Mac.Client {
  private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
  private String title, result;
  private BufferedImage picture;

  @Override public void post(Runnable task) { queue.add(task); }
  @Override public void picture(BufferedImage image) { picture = image; }
  @Override public void finished(String title, int height) { this.title = title; }
  @Override public void failed(String message) { throw new AssertionError(message); }

  private void until(BooleanSupplier ready) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!ready.getAsBoolean()) {
      Runnable task = queue.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
      if (task == null) throw new AssertionError("WebView timeout, title=" + title + " result=" + result);
      task.run();
    }
  }

  private void check(boolean scripts) throws Exception {
    String html = """
        <!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>plain</title>
        <style>body { background: #00cc00; margin: 0; height: 100vh }</style>
        <body onclick="document.body.style.background='#ff0000'">
        <script>document.title = 'scripted';</script>
        """;
    try (Mac page = new Mac(this, 240, 200, "apksim", html, scripts)) {
      if (!Mac.loading()) throw new AssertionError("load was not tracked");
      until(() -> title != null && picture != null && picture.getRGB(120, 100) == 0xff00cc00);
      if (Mac.loading()) throw new AssertionError("load still pending");
      if (!title.equals(scripts ? "scripted" : "plain")) throw new AssertionError(title);
      if (scripts) {
        page.evaluate("[innerWidth, innerHeight, devicePixelRatio, typeof window.app]", value -> result = value);
        until(() -> result != null);
        if (!result.equals("[120,100,2,\"undefined\"]")) throw new AssertionError(result);
        page.tap(120, 100);
        until(() -> picture.getRGB(120, 100) == 0xffff0000);
        page.resize(360, 280);
        until(() -> picture.getWidth() == 360 && picture.getHeight() == 280 && picture.getRGB(300, 210) == 0xffff0000);
      }
    }
  }

  public static void main(String[] args) throws Exception {
    Mac.require();
    new WebViewTest().check(true);
    new WebViewTest().check(false);
    System.out.println("ART offline WebView passed");
  }
}
