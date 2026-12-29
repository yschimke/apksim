package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.Handler;
import android.os.Looper;
import java.io.FileDescriptor;

/** Short sounds. This device has no decoder for them: a load gets its number and then reports that it failed, as a phone does with a file it cannot read. */
public class SoundPool {
  private static final int UNKNOWN_ERROR = Integer.MIN_VALUE;
  private final int streams;
  private int samples;
  private OnLoadCompleteListener listener;
  private Handler handler;
  private boolean released;

  public SoundPool(int maxStreams, int streamType, int srcQuality) { this(maxStreams); }
  private SoundPool(int streams) { if (streams <= 0) throw new IllegalArgumentException("Strictly positive value required for the maximum number of streams"); this.streams = streams; }

  private int sample() {
    int id = ++samples;
    if (listener != null) handler.post(() -> { if (!released && listener != null) listener.onLoadComplete(this, id, UNKNOWN_ERROR); });
    return id;
  }
  public int load(String path, int priority) { return new java.io.File(path).exists() ? sample() : 0; }
  public int load(Context context, int resId, int priority) {
    AssetFileDescriptor afd = context.getResources().openRawResourceFd(resId);
    if (afd == null) return 0;
    try { afd.close(); } catch (java.io.IOException e) { return 0; }
    return sample();
  }
  public int load(AssetFileDescriptor afd, int priority) { return afd == null ? 0 : sample(); }
  public int load(FileDescriptor fd, long offset, long length, int priority) { return fd == null ? 0 : sample(); }
  public final boolean unload(int soundID) { return false; }
  public final int play(int soundID, float leftVolume, float rightVolume, int priority, int loop, float rate) { return 0; } // a sample that is not loaded does not play
  // Every stream number is unknown, which a phone ignores in these.
  public final void pause(int streamID) {}
  public final void resume(int streamID) {}
  public final void stop(int streamID) {}
  public final void autoPause() {}
  public final void autoResume() {}
  public final void setVolume(int streamID, float leftVolume, float rightVolume) {}
  public final void setPriority(int streamID, int priority) {}
  public final void setLoop(int streamID, int loop) {}
  public final void setRate(int streamID, float rate) {}
  public void setOnLoadCompleteListener(OnLoadCompleteListener listener) {
    this.listener = listener;
    handler = listener == null ? null : new Handler(Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper());
  }
  public final void release() { released = true; }

  public interface OnLoadCompleteListener { void onLoadComplete(SoundPool soundPool, int sampleId, int status); }

  public static class Builder {
    private int streams = 1;
    public Builder setMaxStreams(int maxStreams) throws IllegalArgumentException {
      if (maxStreams <= 0) throw new IllegalArgumentException("Strictly positive value required for the maximum number of streams");
      streams = maxStreams;
      return this;
    }
    public Builder setAudioAttributes(AudioAttributes attributes) throws IllegalArgumentException { if (attributes == null) throw new IllegalArgumentException("Invalid null AudioAttributes"); return this; }
    public Builder setAudioSessionId(int sessionId) { if (sessionId < 0) throw new IllegalArgumentException("Invalid session ID " + sessionId); return this; }
    public Builder setContext(Context context) { java.util.Objects.requireNonNull(context); return this; }
    public SoundPool build() { return new SoundPool(streams); }
  }
}
