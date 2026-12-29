package android.media;

import android.content.Context;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;

/** This device has nothing to record from and no encoder: a recorder takes its settings, in the order a phone wants them, and fails to prepare. */
public class MediaRecorder {
  public static final int MEDIA_ERROR_SERVER_DIED = 100, MEDIA_RECORDER_ERROR_UNKNOWN = 1,
      MEDIA_RECORDER_INFO_MAX_DURATION_REACHED = 800, MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING = 802,
      MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED = 801, MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED = 803,
      MEDIA_RECORDER_INFO_UNKNOWN = 1;
  private boolean audio, video, format, output, released;

  public MediaRecorder() {}
  public MediaRecorder(Context context) { java.util.Objects.requireNonNull(context); }
  public static final int getAudioSourceMax() { return 10; }

  private void when(boolean right) { if (released || !right) throw new IllegalStateException(); }
  public void setAudioSource(int audioSource) throws IllegalStateException { when(!format); if (audioSource < 0 || audioSource > getAudioSourceMax()) throw new RuntimeException("setAudioSource failed."); audio = true; }
  public void setVideoSource(int video_source) throws IllegalStateException { when(!format); video = true; }
  public void setOutputFormat(int output_format) throws IllegalStateException { when((audio || video) && !format); format = true; }
  public void setAudioEncoder(int audio_encoder) throws IllegalStateException { when(audio && format); }
  public void setVideoEncoder(int video_encoder) throws IllegalStateException { when(video && format); }
  public void setVideoSize(int width, int height) throws IllegalStateException { when(video && format); }
  public void setVideoFrameRate(int rate) throws IllegalStateException { when(video && format); }
  public void setVideoEncodingBitRate(int bitRate) { if (bitRate <= 0) throw new IllegalArgumentException("Video encoding bit rate is not positive"); when(format); }
  public void setAudioEncodingBitRate(int bitRate) { if (bitRate <= 0) throw new IllegalArgumentException("Audio encoding bit rate is not positive"); when(format); }
  public void setAudioSamplingRate(int samplingRate) { if (samplingRate <= 0) throw new IllegalArgumentException("Audio sampling rate is not positive"); when(format); }
  public void setAudioChannels(int numChannels) { if (numChannels <= 0) throw new IllegalArgumentException("Number of channels is not positive"); when(format); }
  public void setCaptureRate(double fps) { when(format); }
  public void setOrientationHint(int degrees) { if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) throw new IllegalArgumentException("Unsupported angle: " + degrees); when(true); }
  public void setLocation(float latitude, float longitude) { when(true); }
  public void setMaxDuration(int max_duration_ms) throws IllegalArgumentException { when(format); }
  public void setMaxFileSize(long max_filesize_bytes) throws IllegalArgumentException { when(format); }
  public void setOutputFile(FileDescriptor fd) throws IllegalStateException { when(true); output = fd != null; }
  public void setOutputFile(String path) throws IllegalStateException { when(true); output = path != null; }
  public void setOutputFile(File file) { when(true); output = file != null; }
  public void setOnErrorListener(OnErrorListener l) {} // tells of a recording that runs
  public void setOnInfoListener(OnInfoListener listener) {}
  public void prepare() throws IllegalStateException, IOException {
    when(format);
    if (!output) throw new IOException("No valid output file");
    throw new IOException("prepare failed.: this device has no recorder");
  }
  public void start() throws IllegalStateException { when(false); }
  public void stop() throws IllegalStateException { when(false); }
  public void pause() throws IllegalStateException { when(false); }
  public void resume() throws IllegalStateException { when(false); }
  public int getMaxAmplitude() throws IllegalStateException { when(true); return 0; }
  public void reset() { when(true); audio = video = format = output = false; }
  public void release() { released = true; }

  public interface OnErrorListener { void onError(MediaRecorder mr, int what, int extra); }
  public interface OnInfoListener { void onInfo(MediaRecorder mr, int what, int extra); }
}
