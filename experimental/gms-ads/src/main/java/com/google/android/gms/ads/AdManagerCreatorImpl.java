package com.google.android.gms.ads;

/** What the ads client loads from Play services by this name; the rest is dev.apksim.AdsCreator. */
public final class AdManagerCreatorImpl extends dev.apksim.AdsCreator {
  public AdManagerCreatorImpl() {
    super(ADS);
  }
}
