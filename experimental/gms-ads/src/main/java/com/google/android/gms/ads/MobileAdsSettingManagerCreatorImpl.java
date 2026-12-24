package com.google.android.gms.ads;

/** What the ads client loads from Play services by this name; the rest is dev.apksim.AdsCreator. */
public final class MobileAdsSettingManagerCreatorImpl extends dev.apksim.AdsCreator {
  public MobileAdsSettingManagerCreatorImpl() {
    super(SETTINGS);
  }
}
