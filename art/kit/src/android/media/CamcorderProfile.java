package android.media;

/** The formats that a camera records in: none here. */
public class CamcorderProfile {
  public static final int QUALITY_1080P = 6, QUALITY_2160P = 8, QUALITY_2K = 12, QUALITY_480P = 4, QUALITY_4KDCI = 10,
      QUALITY_720P = 5, QUALITY_8KUHD = 13, QUALITY_CIF = 3, QUALITY_HIGH = 1, QUALITY_HIGH_SPEED_1080P = 2004,
      QUALITY_HIGH_SPEED_2160P = 2005, QUALITY_HIGH_SPEED_480P = 2002, QUALITY_HIGH_SPEED_4KDCI = 2008,
      QUALITY_HIGH_SPEED_720P = 2003, QUALITY_HIGH_SPEED_CIF = 2006, QUALITY_HIGH_SPEED_HIGH = 2001,
      QUALITY_HIGH_SPEED_LOW = 2000, QUALITY_HIGH_SPEED_VGA = 2007, QUALITY_LOW = 0, QUALITY_QCIF = 2,
      QUALITY_QHD = 11, QUALITY_QVGA = 7, QUALITY_TIME_LAPSE_1080P = 1006, QUALITY_TIME_LAPSE_2160P = 1008,
      QUALITY_TIME_LAPSE_2K = 1012, QUALITY_TIME_LAPSE_480P = 1004, QUALITY_TIME_LAPSE_4KDCI = 1010,
      QUALITY_TIME_LAPSE_720P = 1005, QUALITY_TIME_LAPSE_8KUHD = 1013, QUALITY_TIME_LAPSE_CIF = 1003,
      QUALITY_TIME_LAPSE_HIGH = 1001, QUALITY_TIME_LAPSE_LOW = 1000, QUALITY_TIME_LAPSE_QCIF = 1002,
      QUALITY_TIME_LAPSE_QHD = 1011, QUALITY_TIME_LAPSE_QVGA = 1007, QUALITY_TIME_LAPSE_VGA = 1009, QUALITY_VGA = 9;
  public int duration, quality, fileFormat, videoCodec, videoBitRate, videoFrameRate, videoFrameWidth, videoFrameHeight, audioCodec, audioBitRate, audioSampleRate, audioChannels;
  private CamcorderProfile() {}
  public static boolean hasProfile(int quality) { return false; }
  public static boolean hasProfile(int cameraId, int quality) { return false; }
  public static CamcorderProfile get(int quality) { return get(0, quality); }
  public static CamcorderProfile get(int cameraId, int quality) {
    if (quality < 0 || quality > 3000) throw new IllegalArgumentException("Unsupported quality level: " + quality);
    throw new RuntimeException("Error retrieving camcorder profile params");
  }
  public static EncoderProfiles getAll(String cameraId, int quality) { Integer.parseInt(cameraId); return null; }
}
