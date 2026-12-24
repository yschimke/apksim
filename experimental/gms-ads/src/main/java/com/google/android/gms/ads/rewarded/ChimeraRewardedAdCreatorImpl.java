package com.google.android.gms.ads.rewarded;

/** What the ads client loads from Play services by this name; the rest is dev.apksim.AdsCreator. */
public final class ChimeraRewardedAdCreatorImpl extends dev.apksim.AdsCreator {
  public ChimeraRewardedAdCreatorImpl() {
    super(REWARDED);
  }
}
