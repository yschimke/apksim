package com.google.wear.services.watchfaces.watchfacepush;

import java.util.List;

/** What {@link WatchFacePushManager#listWatchFaceSlots} answers. */
public final class ListWatchFaceSlotsResponse {
  private final List<WatchFaceSlot> installed;
  private final int available;

  ListWatchFaceSlotsResponse(List<WatchFaceSlot> installed, int available) {
    this.installed = List.copyOf(installed);
    this.available = available;
  }

  public List<WatchFaceSlot> getInstalledWatchFaceSlots() {
    return installed;
  }

  public int getAvailableSlotCount() {
    return available;
  }
}
