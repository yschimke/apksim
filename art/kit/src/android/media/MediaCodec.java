package android.media;

import android.os.Handler;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;

/** This device has no codecs, so none can be made. The types that apps use to talk to one are here. */
public final class MediaCodec {
  public static final int BUFFER_FLAG_CODEC_CONFIG = 2, BUFFER_FLAG_DECODE_ONLY = 32, BUFFER_FLAG_END_OF_STREAM = 4,
      BUFFER_FLAG_KEY_FRAME = 1, BUFFER_FLAG_PARTIAL_FRAME = 8, BUFFER_FLAG_SYNC_FRAME = 1,
      CONFIGURE_FLAG_DETACHED_SURFACE = 8, CONFIGURE_FLAG_ENCODE = 1, CONFIGURE_FLAG_USE_BLOCK_MODEL = 2,
      CONFIGURE_FLAG_USE_CRYPTO_ASYNC = 4, CRYPTO_MODE_AES_CBC = 2, CRYPTO_MODE_AES_CTR = 1,
      CRYPTO_MODE_UNENCRYPTED = 0, INFO_OUTPUT_BUFFERS_CHANGED = -3, INFO_OUTPUT_FORMAT_CHANGED = -2,
      INFO_TRY_AGAIN_LATER = -1, VIDEO_SCALING_MODE_SCALE_TO_FIT = 1,
      VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING = 2;
  public static final String PARAMETER_KEY_HDR10_PLUS_INFO = "hdr10-plus-info",
      PARAMETER_KEY_LOW_LATENCY = "low-latency", PARAMETER_KEY_OFFSET_TIME = "time-offset-us",
      PARAMETER_KEY_QP_OFFSET_MAP = "qp-offset-map", PARAMETER_KEY_QP_OFFSET_RECTS = "qp-offset-rects",
      PARAMETER_KEY_REQUEST_SYNC_FRAME = "request-sync", PARAMETER_KEY_SUSPEND = "drop-input-frames",
      PARAMETER_KEY_SUSPEND_TIME = "drop-start-time-us", PARAMETER_KEY_TUNNEL_PEEK = "tunnel-peek",
      PARAMETER_KEY_VIDEO_BITRATE = "video-bitrate";

  private MediaCodec() {}

  private static IllegalArgumentException none(String name) {
    return new IllegalArgumentException("Failed to initialize " + name + ", error 0xfffffffe (NAME_NOT_FOUND)");
  }
  public static MediaCodec createDecoderByType(String type) throws IOException { throw none(type); }
  public static MediaCodec createEncoderByType(String type) throws IOException { throw none(type); }
  public static MediaCodec createByCodecName(String name) throws IOException { throw none(name); }
  public static Surface createPersistentInputSurface() { throw new IllegalStateException("this device has no encoder for a surface"); }

  public static final class BufferInfo {
    public int offset, size, flags;
    public long presentationTimeUs;
    public void set(int newOffset, int newSize, long newTimeUs, int newFlags) { offset = newOffset; size = newSize; presentationTimeUs = newTimeUs; flags = newFlags; }
  }

  public static final class CryptoInfo {
    private static final Pattern NONE = new Pattern(0, 0);
    public int numSubSamples, mode;
    public int[] numBytesOfClearData, numBytesOfEncryptedData;
    public byte[] key, iv;
    private Pattern pattern = NONE;
    public void set(int newNumSubSamples, int[] newNumBytesOfClearData, int[] newNumBytesOfEncryptedData, byte[] newKey, byte[] newIV, int newMode) {
      numSubSamples = newNumSubSamples;
      numBytesOfClearData = newNumBytesOfClearData;
      numBytesOfEncryptedData = newNumBytesOfEncryptedData;
      key = newKey;
      iv = newIV;
      mode = newMode;
      pattern = NONE;
    }
    public Pattern getPattern() { return new Pattern(pattern.getEncryptBlocks(), pattern.getSkipBlocks()); }
    public void setPattern(Pattern newPattern) { pattern = newPattern == null ? NONE : newPattern; }
    @Override public String toString() { return numSubSamples + " subsamples, key " + java.util.Arrays.toString(key) + ", iv " + java.util.Arrays.toString(iv); }

    public static final class Pattern {
      private int encrypt, skip;
      public Pattern(int blocksToEncrypt, int blocksToSkip) { set(blocksToEncrypt, blocksToSkip); }
      public void set(int blocksToEncrypt, int blocksToSkip) { encrypt = blocksToEncrypt; skip = blocksToSkip; }
      public int getEncryptBlocks() { return encrypt; }
      public int getSkipBlocks() { return skip; }
    }
  }

  public static final class CodecException extends IllegalStateException {
    public static final int ERROR_INSUFFICIENT_RESOURCE = 1100, ERROR_RECLAIMED = 1101;
    private final int error, action;
    CodecException(int errorCode, int actionCode, String detail) { super(detail); error = errorCode; action = actionCode; }
    public boolean isTransient() { return action == 1; }
    public boolean isRecoverable() { return action == 2; }
    public int getErrorCode() { return error; }
    public String getDiagnosticInfo() { return "android.media.MediaCodec.error_" + (error < 0 ? "neg_" : "") + Math.abs(error); }
  }

  public static final class CryptoException extends RuntimeException {
    public static final int ERROR_FRAME_TOO_LARGE = 8, ERROR_INSUFFICIENT_OUTPUT_PROTECTION = 4, ERROR_INSUFFICIENT_SECURITY = 7, ERROR_KEY_EXPIRED = 2,
        ERROR_LOST_STATE = 9, ERROR_NO_KEY = 1, ERROR_RESOURCE_BUSY = 3, ERROR_SESSION_NOT_OPENED = 5, ERROR_UNSUPPORTED_OPERATION = 6;
    private final int error;
    public CryptoException(int errorCode, String detailMessage) { super(detailMessage); error = errorCode; }
    public int getErrorCode() { return error; }
  }

  public static final class IncompatibleWithBlockModelException extends RuntimeException { IncompatibleWithBlockModelException() {} }
  public static final class InvalidBufferFlagsException extends RuntimeException { InvalidBufferFlagsException(String message) { super(message); } }

  public abstract static class Callback {
    public abstract void onInputBufferAvailable(MediaCodec codec, int index);
    public abstract void onOutputBufferAvailable(MediaCodec codec, int index, BufferInfo info);
    public abstract void onError(MediaCodec codec, CodecException e);
    public abstract void onOutputFormatChanged(MediaCodec codec, MediaFormat format);
    public void onCryptoError(MediaCodec codec, CryptoException e) { throw new IllegalStateException("Client must override onCryptoError when the codec is configured with CONFIGURE_FLAG_USE_CRYPTO_ASYNC.", e); }
    public void onMetricsFlushed(MediaCodec codec, android.os.PersistableBundle metrics) {}
    public void onLargeFrameOutputBufferAvailable(MediaCodec codec, int index, java.util.ArrayDeque<BufferInfo> infos) { throw new IllegalStateException("Client must override onLargeFrameOutputBufferAvailable when the codec is configured to operate with large audio frames"); }
  }

  public interface OnFrameRenderedListener { void onFrameRendered(MediaCodec codec, long presentationTimeUs, long nanoTime); }
  public interface OnFirstTunnelFrameReadyListener { void onFirstTunnelFrameReady(MediaCodec codec); }

  /** Memory that codecs share with the app. No codec here works with it. */
  public static final class LinearBlock {
    private ByteBuffer buffer;
    private LinearBlock(int capacity) { buffer = ByteBuffer.allocateDirect(capacity); }
    public static LinearBlock obtain(int capacity, String[] codecNames) { return new LinearBlock(capacity); }
    public static boolean isCodecCopyFreeCompatible(String[] codecNames) { if (codecNames.length > 0) throw new IllegalArgumentException("unrecognized codec name: " + codecNames[0]); return true; }
    public ByteBuffer map() { if (buffer == null) throw new IllegalStateException(); return buffer; }
    public boolean isMappable() { if (buffer == null) throw new IllegalStateException(); return true; }
    public void recycle() { if (buffer == null) throw new IllegalStateException(); buffer = null; }
  }
}
