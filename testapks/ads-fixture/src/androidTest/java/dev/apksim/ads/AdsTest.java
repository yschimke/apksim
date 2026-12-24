package dev.apksim.ads;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.ads.AdSize;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** The unmodified Google Mobile Ads client. */
@RunWith(AndroidJUnit4.class)
public class AdsTest {
  private static final Instrumentation IN = InstrumentationRegistry.getInstrumentation();
  private MainActivity activity;

  @Before
  public void launch() throws Exception {
    activity = (MainActivity) IN.startActivitySync(
        new Intent(IN.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    until("initialized [READY]");
  }

  /** What was heard until {@code last}. */
  private List<String> until(String last) throws InterruptedException {
    CountDownLatch never = new CountDownLatch(1);
    for (int i = 0; i < 1000 && !activity.said.contains(last); i++) never.await(10, TimeUnit.MILLISECONDS);
    assertTrue("no '" + last + "' in " + activity.said, activity.said.contains(last));
    List<String> heard = List.copyOf(activity.said);
    activity.said.clear();
    return heard;
  }

  private List<String> after(Runnable action, String last) throws InterruptedException {
    IN.runOnMainSync(action);
    return until(last);
  }

  private static String ads(String arguments) throws IOException {
    try (var in = new ParcelFileDescriptor.AutoCloseInputStream(IN.getUiAutomation().executeShellCommand(("apksim ads " + arguments).trim()))) {
      return new String(in.readAllBytes()).trim();
    }
  }

  @Test
  public void aBannerIsShownAndClicked() throws Exception {
    assertTrue(ads("click").startsWith("error: no banner"));
    assertEquals(List.of("banner loaded 320x50_mb id=true", "banner impression"), after(activity::banner, "banner impression"));
    float dp = activity.getResources().getDisplayMetrics().density;
    assertEquals(Math.round(320 * dp), activity.banner.getChildAt(0).getWidth());
    assertEquals(Math.round(50 * dp), activity.banner.getChildAt(0).getHeight());
    assertEquals("ok", ads("click"));
    until("banner clicked");
    IN.runOnMainSync(activity.banner::destroy);
  }

  /** Such a banner is asked for with the screen's height as its most. */
  @Test
  public void anInlineBannerIsNoTallerThanAnAd() throws Exception {
    after(() -> activity.banner(AdSize.getCurrentOrientationInlineAdaptiveBannerAdSize(activity, 320)), "banner impression");
    float dp = activity.getResources().getDisplayMetrics().density;
    assertEquals(Math.round(320 * dp), activity.banner.getChildAt(0).getWidth());
    assertEquals(Math.round(250 * dp), activity.banner.getChildAt(0).getHeight());
    assertEquals(250, activity.banner.getAdSize().getHeight());
    IN.runOnMainSync(activity.banner::destroy);
  }

  @Test
  public void theInspectorIsClosed() throws Exception {
    after(activity::inspect, "inspector closed ");
  }

  @Test
  public void aLoadFailsAsTold() throws Exception {
    assertEquals("ok", ads("load no-fill"));
    String noFill = "failed 3 No fill. com.google.android.gms.ads";
    after(activity::banner, "banner " + noFill);
    after(activity::loadInterstitial, "interstitial " + noFill);
    after(activity::loadRewarded, "rewarded " + noFill);
    after(activity::loadRewardedInterstitial, "rewarded interstitial " + noFill);
    after(activity::loadAppOpen, "app open " + noFill);
    assertEquals("ok", ads("load network"));
    after(activity::banner, "banner failed 2 Network error. com.google.android.gms.ads");
    assertEquals("initialized=true load=network show=watch loaded={}", ads(""));
    assertEquals("ok", ads("load ok"));
    after(activity::banner, "banner impression");
    assertTrue(ads("load often").startsWith("usage: ads"));
  }

  @Test
  public void anInterstitialIsShownOnce() throws Exception {
    after(activity::loadInterstitial, "interstitial loaded");
    assertEquals(List.of("interstitial shown", "interstitial impression", "interstitial dismissed"),
        after(activity::showInterstitial, "interstitial dismissed"));
    after(activity::showInterstitial, "interstitial failed 1 The ad has already been shown. com.google.android.gms.ads");
  }

  @Test
  public void aRewardIsEarnedByWatching() throws Exception {
    after(activity::loadRewarded, "rewarded loaded 10 coins");
    assertEquals(List.of("rewarded shown", "rewarded impression", "reward 10 coins", "rewarded dismissed"),
        after(activity::showRewarded, "rewarded dismissed"));
    ads("show skip");
    after(activity::loadRewarded, "rewarded loaded 10 coins");
    assertFalse(after(activity::showRewarded, "rewarded dismissed").contains("reward 10 coins"));
    after(activity::loadRewardedInterstitial, "rewarded interstitial loaded");
    ads("show watch");
    assertTrue(after(() -> activity.rewardedInterstitial.show(activity, item -> activity.say("reward " + item.getAmount())),
        "rewarded interstitial dismissed").contains("reward 10"));
  }

  @Test
  public void anAppOpenAdIsShown() throws Exception {
    after(activity::loadAppOpen, "app open loaded");
    ads("show fail");
    after(() -> activity.appOpen.show(activity), "app open failed 0 Internal error. com.google.android.gms.ads");
    ads("show click");
    assertEquals(List.of("app open shown", "app open impression", "app open clicked", "app open dismissed"),
        after(() -> activity.appOpen.show(activity), "app open dismissed"));
  }

  @Test
  public void thereAreNoNativeAds() throws Exception {
    after(activity::nativeAd, "native failed 3 No fill. com.google.android.gms.ads");
  }
}
