package dev.apksim.video;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/** The standalone runtime uses the same demuxers as the default runtime. They only see guest reads. */
public final class ContainerReader {
  public interface Input extends MediaProbe.Source {}
  private final Mp4 file;
  private final String mime;
  private final boolean[] selected;
  private final int[] next;

  public ContainerReader(Input input) throws IOException {
    if (Mp4.looksLike(input)) {
      file = Mp4.read(input);
      mime = file.first(true) == null ? "audio/mp4" : "video/mp4";
    } else if (WebM.looksLike(input)) {
      file = WebM.read(input);
      mime = file != null && file.first(true) != null ? "video/webm" : "audio/webm";
    } else {
      file = OggOpus.read(input);
      mime = "audio/ogg";
    }
    if (file == null) throw new IOException("Unsupported media container");
    selected = new boolean[file.tracks.size()];
    next = new int[selected.length];
  }

  /** Android's MediaMetadataRetriever keys, independent of track selection and decoder availability. */
  public String metadata(int key) {
    Mp4.Track video = file.first(true), audio = file.first(false);
    long us = file.durationUs();
    return switch (key) {
      case 1 -> file.album;
      case 2 -> file.artist;
      case 4 -> file.composer;
      case 6 -> file.genre;
      case 7 -> file.title;
      case 8 -> file.year;
      case 9 -> us < 0 ? null : Long.toString(us / 1000);
      case 10 -> Integer.toString(count());
      case 12 -> mime;
      case 13 -> file.albumArtist;
      case 16 -> audio == null ? null : "yes";
      case 17 -> video == null ? null : "yes";
      case 18 -> video == null ? null : Integer.toString(video.width);
      case 19 -> video == null ? null : Integer.toString(video.height);
      case 20 -> us <= 0 ? null : Long.toString(file.length * 8_000_000L / us);
      case 24 -> video == null ? null : Integer.toString(video.rotation);
      case 32 -> video == null ? null : Integer.toString(video.count);
      case 38 -> audio == null ? null : Integer.toString(audio.rate);
      default -> null;
    };
  }

  public int frameIndex(long time, int option) {
    Mp4.Track t = file.first(true);
    if (t == null || t.count == 0) return -1;
    if (time < 0) return 0;
    int before = t.syncBefore(time), after = t.syncAfter(time);
    int sample = switch (option) {
      case 0 -> before;
      case 1 -> after;
      case 2 -> after < 0 || time <= t.pts[before] || time - t.pts[before] <= t.pts[after] - time ? before : after;
      case 3 -> {
        int nearest = 0;
        for (int i = 1; i < t.count; i++)
          if (Math.abs((double) t.pts[i] - time) < Math.abs((double) t.pts[nearest] - time)) nearest = i;
        yield nearest;
      }
      default -> throw new IllegalArgumentException("Invalid frame option");
    };
    if (sample < 0) return -1;
    int index = 0;
    for (int i = 0; i < t.count; i++)
      if (t.pts[i] < t.pts[sample] || t.pts[i] == t.pts[sample] && i < sample) index++;
    return index;
  }

  public int[][] frames(int index, int count, int[] dimensions) {
    try { return FrameReader.read(file, index, count, dimensions); }
    catch (IOException e) { throw new IllegalStateException("Cannot decode frame " + index, e); }
  }

  public int count() { return selected.length; }

  private Mp4.Track track(int i) {
    if (i < 0 || i >= count()) throw new IllegalArgumentException("track " + i + " of " + count());
    return file.tracks.get(i);
  }

  public Map<String, Object> format(int index) {
    Mp4.Track t = track(index);
    var fields = new LinkedHashMap<String, Object>();
    fields.put("mime", t.mime == null ? "application/octet-stream" : t.mime);
    fields.put("track-id", t.id);
    fields.put("language", t.language);
    if (t.durationUs >= 0) fields.put("durationUs", t.durationUs);
    if (t.count > 0) fields.put("max-input-size", (int) Math.min(t.maxSize(), file.length) + (t.nalLength == 4 ? 20 : 1024));
    if (t.video()) {
      fields.put("width", t.width);
      fields.put("height", t.height);
      if (t.rotation != 0) fields.put("rotation-degrees", t.rotation);
      if (t.durationUs > 0 && t.count > 0) fields.put("frame-rate", (int) Math.round(t.count * 1e6 / t.durationUs));
    } else if (t.audio()) {
      fields.put("sample-rate", t.rate);
      fields.put("channel-count", t.channels);
    }
    for (int i = 0; i < t.csd.size(); i++) fields.put("csd-" + i, ByteBuffer.wrap(t.csd.get(i).clone()));
    return fields;
  }

  public int current() {
    int best = -1;
    for (int i = 0; i < count(); i++) {
      if (!selected[i] || next[i] >= track(i).count) continue;
      if (best == -1 || track(i).pts[next[i]] < track(best).pts[next[best]]) best = i;
    }
    return best;
  }

  public void select(int i, boolean enable) {
    Mp4.Track t = track(i);
    if (enable && !selected[i]) {
      int at = current();
      next[i] = at == -1 || next[at] == 0 ? 0 : t.syncBefore(track(at).pts[next[at]]);
    }
    selected[i] = enable;
  }

  public void seek(long time, int mode) {
    if (mode < 0 || mode > 2) throw new IllegalArgumentException("seek mode " + mode);
    for (int i = 0; i < count(); i++) {
      Mp4.Track t = track(i);
      if (t.count == 0) continue;
      int prev = t.syncBefore(time), after = t.syncAfter(time);
      next[i] = switch (mode) {
        case 1 -> after < 0 ? t.count : after;
        case 2 -> after < 0 || time <= t.pts[prev] || time - t.pts[prev] <= t.pts[after] - time ? prev : after;
        default -> prev;
      };
    }
  }

  public long time() { int i = current(); return i < 0 ? -1 : track(i).pts[next[i]]; }
  public int flags() { int i = current(); return i < 0 ? -1 : track(i).sync[next[i]] ? 1 : 0; }
  public boolean advance() {
    int i = current();
    if (i < 0) return false;
    next[i]++;
    return current() >= 0;
  }

  public long size() throws IOException {
    int i = current();
    return i < 0 ? -1 : file.sampleSize(track(i), next[i]);
  }

  public int read(ByteBuffer out, int offset) throws IOException {
    int i = current();
    if (i < 0) return -1;
    int bytes = track(i).size[next[i]];
    if (offset < 0 || offset > out.capacity() || bytes > out.capacity() - offset)
      throw new IllegalArgumentException("Not enough room for the sample");
    byte[] sample = file.sample(track(i), next[i]);
    if (sample.length > out.capacity() - offset) throw new IllegalArgumentException("Not enough room for the sample");
    out.clear().position(offset).put(sample).limit(offset + sample.length).position(offset);
    return sample.length;
  }
}
