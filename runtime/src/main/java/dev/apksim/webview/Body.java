package dev.apksim.webview;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

/** What a page is given for one address, in pieces that are used again: a page may ask for many megabytes many times. */
final class Body {
  private static final int PIECE = 65536;
  private static final LinkedBlockingQueue<byte[]> spare = new LinkedBlockingQueue<>(256);

  private final List<byte[]> pieces = new ArrayList<>();
  private long length;

  static Body of(byte[] all) {
    Body b = new Body();
    b.add(all, all.length);
    return b;
  }

  void add(byte[] data, int size) {
    for (int from = 0; from < size; ) {
      int at = (int) (length % PIECE), n = Math.min(size - from, PIECE - at);
      if (at == 0) {
        byte[] p = spare.poll();
        pieces.add(p != null ? p : new byte[PIECE]);
      }
      System.arraycopy(data, from, pieces.get(pieces.size() - 1), at, n);
      from += n;
      length += n;
    }
  }

  long length() {
    return length;
  }

  void writeTo(OutputStream out) throws IOException {
    long left = length;
    for (byte[] p : pieces) {
      out.write(p, 0, (int) Math.min(left, PIECE));
      left -= PIECE;
    }
  }

  /** It is not used any more. */
  void free() {
    for (byte[] p : pieces) spare.offer(p);
    pieces.clear();
    length = 0;
  }
}
