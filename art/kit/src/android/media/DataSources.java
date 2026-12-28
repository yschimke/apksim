package android.media;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Checks shared by classes that open local media or defer access until playback. */
final class DataSources {
  private DataSources() {}

  static String scheme(Uri uri) { return uri.getScheme() == null ? "file" : uri.getScheme(); }

  /** Throws what opening it would, and leaves nothing open. */
  static void open(Context context, Uri uri) throws IOException {
    String scheme = scheme(uri);
    if (scheme.equals(ContentResolver.SCHEME_FILE)) { path(uri.getPath()); return; }
    if (scheme.startsWith("http") || scheme.equals("rtsp") || scheme.equals("data")) return; // read when it is prepared
    AssetFileDescriptor fd = context.getContentResolver().openAssetFileDescriptor(uri, "r");
    if (fd == null) throw new FileNotFoundException(uri.toString());
    fd.close();
  }

  static void path(String path) throws IOException {
    if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("rtsp://")) return;
    File file = new File(path.startsWith("file://") ? Uri.parse(path).getPath() : path);
    if (!file.exists()) throw new FileNotFoundException(path + ": open failed: ENOENT (No such file or directory)");
  }
}
