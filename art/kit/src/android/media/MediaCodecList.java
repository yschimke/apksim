package android.media;

/** The codecs of this device: it has none. */
public final class MediaCodecList {
  public static final int REGULAR_CODECS = 0, ALL_CODECS = 1;
  public MediaCodecList(int kind) {}
  public static int getCodecCount() { return 0; }
  public static MediaCodecInfo getCodecInfoAt(int index) { throw new IllegalArgumentException(); }
  public MediaCodecInfo[] getCodecInfos() { return new MediaCodecInfo[0]; }
  public String findDecoderForFormat(MediaFormat format) { format.getString(MediaFormat.KEY_MIME); return null; }
  public String findEncoderForFormat(MediaFormat format) { format.getString(MediaFormat.KEY_MIME); return null; }
}
