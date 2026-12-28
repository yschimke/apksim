package com.google.wear.services.watchfaces.watchfacepush;

import java.util.List;
import java.util.Map;

/** One pushed watch face of the app, as {@link WatchFacePushManager} answers it. */
public final class WatchFaceSlot {
  private final String slotId;
  private final String packageName;
  private final long versionCode;
  private final Map<String, String> metaData;

  WatchFaceSlot(String slotId, String packageName, long versionCode, Map<String, String> metaData) {
    this.slotId = slotId;
    this.packageName = packageName;
    this.versionCode = versionCode;
    this.metaData = metaData;
  }

  public String getSlotId() {
    return slotId;
  }

  public String getPackageName() {
    return packageName;
  }

  public long getVersionCode() {
    return versionCode;
  }

  public List<String> getMetaDataValues(String key) {
    String value = metaData.get(key);
    return value == null ? List.of() : List.of(value);
  }
}
