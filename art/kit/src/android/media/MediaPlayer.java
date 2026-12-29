package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * This device cannot decode media: a player takes its source and then fails to prepare, as a phone's does with a format
 * it does not know. The states, the exceptions and the order of the callbacks are a phone's.
 */
public class MediaPlayer implements AudioRouting, VolumeAutomation {
  public static final int MEDIA_ERROR_IO = -1004, MEDIA_ERROR_MALFORMED = -1007,
      MEDIA_ERROR_NOT_VALID_FOR_PROGRESSIVE_PLAYBACK = 200, MEDIA_ERROR_SERVER_DIED = 100,
      MEDIA_ERROR_TIMED_OUT = -110, MEDIA_ERROR_UNKNOWN = 1, MEDIA_ERROR_UNSUPPORTED = -1010,
      MEDIA_INFO_AUDIO_NOT_PLAYING = 804, MEDIA_INFO_BAD_INTERLEAVING = 800, MEDIA_INFO_BUFFERING_END = 702,
      MEDIA_INFO_BUFFERING_START = 701, MEDIA_INFO_METADATA_UPDATE = 802, MEDIA_INFO_NOT_SEEKABLE = 801,
      MEDIA_INFO_STARTED_AS_NEXT = 2, MEDIA_INFO_SUBTITLE_TIMED_OUT = 902, MEDIA_INFO_UNKNOWN = 1,
      MEDIA_INFO_UNSUPPORTED_SUBTITLE = 901, MEDIA_INFO_VIDEO_NOT_PLAYING = 805, MEDIA_INFO_VIDEO_RENDERING_START = 3,
      MEDIA_INFO_VIDEO_TRACK_LAGGING = 700, PREPARE_DRM_STATUS_PREPARATION_ERROR = 3,
      PREPARE_DRM_STATUS_PROVISIONING_NETWORK_ERROR = 1, PREPARE_DRM_STATUS_PROVISIONING_SERVER_ERROR = 2,
      PREPARE_DRM_STATUS_SUCCESS = 0, SEEK_CLOSEST = 3, SEEK_CLOSEST_SYNC = 2, SEEK_NEXT_SYNC = 1,
      SEEK_PREVIOUS_SYNC = 0, VIDEO_SCALING_MODE_SCALE_TO_FIT = 1, VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING = 2;
  public static final String MEDIA_MIMETYPE_TEXT_SUBRIP = "application/x-subrip";
  private static final int WRONG_STATE = -38, UNKNOWN = Integer.MIN_VALUE;
  private static final int IDLE = 0, INITIALIZED = 1, PREPARING = 2, FAILED = 3, END = 4;
  private static int sessions = 200001;

  private final Handler handler;
  private int state, session;
  private boolean looping;
  private OnErrorListener onError;
  private OnCompletionListener onCompletion;
  private AudioDeviceInfo preferred;

  public MediaPlayer() {
    handler = Looper.myLooper() != null ? new Handler(Looper.myLooper()) : Looper.getMainLooper() != null ? new Handler(Looper.getMainLooper()) : null;
    synchronized (MediaPlayer.class) { session = sessions += 8; }
  }
  public MediaPlayer(Context context) { this(); Objects.requireNonNull(context); }

  public static MediaPlayer create(Context context, Uri uri) { return create(context, uri, null); }
  public static MediaPlayer create(Context context, Uri uri, SurfaceHolder holder) { return create(context, uri, holder, null, 0); }
  public static MediaPlayer create(Context context, Uri uri, SurfaceHolder holder, AudioAttributes audioAttributes, int audioSessionId) {
    try {
      MediaPlayer mp = new MediaPlayer(context);
      mp.setDataSource(context, uri);
      mp.prepare();
      return mp;
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      Log.d("MediaPlayer", "create failed:", e);
      return null;
    }
  }
  public static MediaPlayer create(Context context, int resid) { return create(context, resid, null, 0); }
  public static MediaPlayer create(Context context, int resid, AudioAttributes audioAttributes, int audioSessionId) {
    try (AssetFileDescriptor afd = context.getResources().openRawResourceFd(resid)) {
      if (afd == null) return null;
      MediaPlayer mp = new MediaPlayer(context);
      mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
      mp.prepare();
      return mp;
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      Log.d("MediaPlayer", "create failed:", e);
      return null;
    }
  }

  private void alive() { if (state == END) throw new IllegalStateException(); }
  private void error(int what, int extra) {
    state = FAILED;
    if (handler == null) return;
    handler.postAtTime(() -> {
      if (state == END) return;
      Log.e("MediaPlayer", "Error (" + what + "," + extra + ")");
      boolean handled = onError != null && onError.onError(this, what, extra);
      if (onCompletion != null && !handled) onCompletion.onCompletion(this);
    }, this, android.os.SystemClock.uptimeMillis());
  }
  /** What a call in a state that does not allow it does: no exception, an error for the listener. */
  private void wrong() { alive(); Log.e("MediaPlayer", "called in a wrong state"); error(WRONG_STATE, 0); }
  private void source() { alive(); if (state != IDLE) throw new IllegalStateException(); state = INITIALIZED; }

  public void setDataSource(Context context, Uri uri) throws IOException, IllegalArgumentException, SecurityException, IllegalStateException { setDataSource(context, uri, null, null); }
  public void setDataSource(Context context, Uri uri, Map<String, String> headers) throws IOException, IllegalArgumentException, SecurityException, IllegalStateException { setDataSource(context, uri, headers, null); }
  public void setDataSource(Context context, Uri uri, Map<String, String> headers, List<java.net.HttpCookie> cookies) throws IOException {
    if (context == null) throw new NullPointerException("context param can not be null.");
    if (uri == null) throw new NullPointerException("uri param can not be null.");
    if (state == IDLE) DataSources.open(context, uri);
    source();
  }
  public void setDataSource(String path) throws IOException, IllegalArgumentException, SecurityException, IllegalStateException {
    if (path == null) throw new IllegalArgumentException();
    if (state == IDLE) DataSources.path(path);
    source();
  }
  public void setDataSource(AssetFileDescriptor afd) throws IOException, IllegalArgumentException, IllegalStateException { Objects.requireNonNull(afd); source(); }
  public void setDataSource(FileDescriptor fd) throws IOException, IllegalArgumentException, IllegalStateException { setDataSource(fd, 0, 0x7ffffffffffffffL); }
  public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException, IllegalArgumentException, IllegalStateException { if (fd == null) throw new IllegalArgumentException(); source(); }
  public void setDataSource(MediaDataSource dataSource) throws IllegalArgumentException, IllegalStateException { if (dataSource == null) throw new IllegalArgumentException(); source(); }

  public void prepare() throws IOException, IllegalStateException {
    alive();
    if (state != INITIALIZED) throw new IllegalStateException();
    state = FAILED;
    throw new IOException("Prepare failed.: status=0x1");
  }
  public void prepareAsync() throws IllegalStateException {
    alive();
    if (state != INITIALIZED) throw new IllegalStateException();
    state = PREPARING;
    error(MEDIA_ERROR_UNKNOWN, UNKNOWN);
  }
  public void start() throws IllegalStateException { wrong(); }
  public void pause() throws IllegalStateException { wrong(); }
  public void stop() throws IllegalStateException { wrong(); }
  public void seekTo(int msec) throws IllegalStateException { wrong(); }
  public void seekTo(long msec, int mode) { if (mode < SEEK_PREVIOUS_SYNC || mode > SEEK_CLOSEST) throw new IllegalArgumentException("Illegal seek mode: " + mode); wrong(); }
  public int getDuration() { wrong(); return -1; }
  public int getCurrentPosition() { alive(); return 0; }
  public boolean isPlaying() { alive(); return false; }
  public int getVideoWidth() { alive(); return 0; }
  public int getVideoHeight() { alive(); return 0; }
  public void reset() { alive(); if (handler != null) handler.removeCallbacksAndMessages(this); state = IDLE; }
  public void release() {
    if (handler != null) handler.removeCallbacksAndMessages(this);
    state = END;
    onError = null;
    onCompletion = null;
  }
  public TrackInfo[] getTrackInfo() throws IllegalStateException { alive(); throw new IllegalStateException(); }
  public PlaybackParams getPlaybackParams() { alive(); if (state == IDLE) throw new IllegalStateException(); return new PlaybackParams().allowDefaults(); }
  public void setPlaybackParams(PlaybackParams params) { Objects.requireNonNull(params); alive(); throw new IllegalStateException(); }

  public void setLooping(boolean looping) { alive(); this.looping = looping; }
  public boolean isLooping() { alive(); return looping; }
  public void setVolume(float leftVolume, float rightVolume) { alive(); }
  public void setAudioStreamType(int streamtype) { alive(); }
  public void setAudioAttributes(AudioAttributes attributes) throws IllegalArgumentException { alive(); if (attributes == null) throw new IllegalArgumentException("Cannot set AudioAttributes to null"); }
  public int getAudioSessionId() { alive(); return session; }
  public void setAudioSessionId(int sessionId) throws IllegalArgumentException, IllegalStateException {
    alive();
    if (sessionId < 0) throw new IllegalArgumentException();
    if (state != IDLE) throw new IllegalStateException();
    if (sessionId > 0) session = sessionId;
  }
  public void setNextMediaPlayer(MediaPlayer next) { alive(); if (next == this) throw new IllegalArgumentException(); if (next != null) throw new IllegalStateException(); }
  // Nothing is ever shown or kept awake, because nothing plays.
  public void setDisplay(SurfaceHolder sh) { alive(); }
  public void setSurface(Surface surface) { alive(); }
  public void setScreenOnWhilePlaying(boolean screenOn) {}
  public void setWakeMode(Context context, int mode) {}
  public void setVideoScalingMode(int mode) { alive(); if (mode != VIDEO_SCALING_MODE_SCALE_TO_FIT && mode != VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING) throw new IllegalArgumentException("Scaling mode " + mode + " is not supported"); }
  public void attachAuxEffect(int effectId) { alive(); }
  public void setAuxEffectSendLevel(float level) { alive(); }

  public void setOnErrorListener(OnErrorListener listener) { onError = listener; }
  public void setOnCompletionListener(OnCompletionListener listener) { onCompletion = listener; }
  // What these tell of happens only to a player that was prepared.
  public void setOnPreparedListener(OnPreparedListener listener) {}
  public void setOnBufferingUpdateListener(OnBufferingUpdateListener listener) {}
  public void setOnSeekCompleteListener(OnSeekCompleteListener listener) {}
  public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {}
  public void setOnInfoListener(OnInfoListener listener) {}
  public void setOnTimedTextListener(OnTimedTextListener listener) {}
  public void setOnTimedMetaDataAvailableListener(OnTimedMetaDataAvailableListener listener) {}
  public void setOnSubtitleDataListener(OnSubtitleDataListener listener) {}
  public void setOnSubtitleDataListener(OnSubtitleDataListener listener, Handler handler) {}
  public void clearOnSubtitleDataListener() {}

  @Override public boolean setPreferredDevice(AudioDeviceInfo deviceInfo) { if (deviceInfo != null && !deviceInfo.isSink()) return false; preferred = deviceInfo; return true; }
  @Override public AudioDeviceInfo getPreferredDevice() { return preferred; }
  @Override public AudioDeviceInfo getRoutedDevice() { return null; }
  @Override public List<AudioDeviceInfo> getRoutedDevices() { return List.of(); }
  @Override public void addOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener listener, Handler handler) {}
  @Override public void removeOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener listener) {}
  @Override public VolumeShaper createVolumeShaper(VolumeShaper.Configuration configuration) { throw new IllegalStateException("no player to shape"); }

  public interface OnPreparedListener { void onPrepared(MediaPlayer mp); }
  public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
  public interface OnBufferingUpdateListener { void onBufferingUpdate(MediaPlayer mp, int percent); }
  public interface OnSeekCompleteListener { void onSeekComplete(MediaPlayer mp); }
  public interface OnVideoSizeChangedListener { void onVideoSizeChanged(MediaPlayer mp, int width, int height); }
  public interface OnTimedTextListener { void onTimedText(MediaPlayer mp, TimedText text); }
  public interface OnTimedMetaDataAvailableListener { void onTimedMetaDataAvailable(MediaPlayer mp, TimedMetaData data); }
  public interface OnSubtitleDataListener { void onSubtitleData(MediaPlayer mp, SubtitleData data); }
  public interface OnErrorListener { boolean onError(MediaPlayer mp, int what, int extra); }
  public interface OnInfoListener { boolean onInfo(MediaPlayer mp, int what, int extra); }

  public static class TrackInfo {
    public static final int MEDIA_TRACK_TYPE_UNKNOWN = 0, MEDIA_TRACK_TYPE_VIDEO = 1, MEDIA_TRACK_TYPE_AUDIO = 2, MEDIA_TRACK_TYPE_TIMEDTEXT = 3, MEDIA_TRACK_TYPE_SUBTITLE = 4, MEDIA_TRACK_TYPE_METADATA = 5;
    private TrackInfo() {}
  }
}
