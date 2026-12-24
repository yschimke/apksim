package dev.apksim.ads;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.appopen.AppOpenAd;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.gms.ads.rewarded.RewardItem;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAd;
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAdLoadCallback;
import java.util.ArrayList;
import java.util.List;

/** One of each kind of ad, with Google's test units, and in one line what was last heard of them. */
public final class MainActivity extends Activity {
  private static final String UNIT = "ca-app-pub-3940256099942544/";

  final List<String> said = new ArrayList<>();
  private TextView last;
  private LinearLayout column;
  AdView banner;
  InterstitialAd interstitial;
  RewardedAd rewarded;
  RewardedInterstitialAd rewardedInterstitial;
  AppOpenAd appOpen;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    column = new LinearLayout(this);
    column.setOrientation(LinearLayout.VERTICAL);
    column.setFitsSystemWindows(true);
    last = new TextView(this);
    column.addView(last);
    button("Banner", this::banner);
    button("Load interstitial", this::loadInterstitial);
    button("Show interstitial", this::showInterstitial);
    button("Load rewarded", this::loadRewarded);
    button("Show rewarded", this::showRewarded);
    button("Load app open", this::loadAppOpen);
    button("Show app open", () -> show(appOpen::show));
    button("Native", this::nativeAd);
    setContentView(column);
    MobileAds.initialize(this, status -> say("initialized " + status.getAdapterStatusMap().values().stream()
        .map(s -> s.getInitializationState().name()).toList()));
  }

  private void button(String text, Runnable action) {
    Button b = new Button(this);
    b.setText(text);
    b.setOnClickListener(v -> action.run());
    column.addView(b);
  }

  void say(String line) {
    said.add(line);
    last.setText(line);
  }

  private void show(java.util.function.Consumer<Activity> ad) {
    ad.accept(this);
  }

  void banner() {
    banner(AdSize.BANNER);
  }

  void inspect() {
    MobileAds.openAdInspector(this, e -> say("inspector closed " + (e == null ? "" : e.getMessage()).trim()));
  }

  void banner(AdSize size) {
    banner = new AdView(this);
    banner.setAdUnitId(UNIT + "9214589741");
    banner.setAdSize(size);
    banner.setAdListener(new AdListener() {
      @Override
      public void onAdLoaded() {
        say("banner loaded " + banner.getAdSize() + " id=" + (banner.getResponseInfo().getResponseId() != null)
            + (banner.isCollapsible() ? " collapsible" : ""));
      }

      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("banner " + text(e));
      }

      @Override
      public void onAdImpression() {
        say("banner impression");
      }

      @Override
      public void onAdClicked() {
        say("banner clicked");
      }
    });
    column.addView(banner);
    banner.loadAd(new AdRequest.Builder().build());
  }

  void loadInterstitial() {
    InterstitialAd.load(this, UNIT + "1033173712", new AdRequest.Builder().build(), new InterstitialAdLoadCallback() {
      @Override
      public void onAdLoaded(InterstitialAd ad) {
        interstitial = ad;
        ad.setFullScreenContentCallback(new Told("interstitial"));
        say("interstitial loaded");
      }

      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("interstitial " + text(e));
      }
    });
  }

  void showInterstitial() {
    interstitial.show(this);
  }

  void loadRewarded() {
    RewardedAd.load(this, UNIT + "5224354917", new AdRequest.Builder().build(), new RewardedAdLoadCallback() {
      @Override
      public void onAdLoaded(RewardedAd ad) {
        rewarded = ad;
        ad.setFullScreenContentCallback(new Told("rewarded"));
        say("rewarded loaded " + text(ad.getRewardItem()));
      }

      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("rewarded " + text(e));
      }
    });
  }

  void showRewarded() {
    rewarded.show(this, item -> say("reward " + text(item)));
  }

  void loadRewardedInterstitial() {
    RewardedInterstitialAd.load(this, UNIT + "5354046379", new AdRequest.Builder().build(), new RewardedInterstitialAdLoadCallback() {
      @Override
      public void onAdLoaded(RewardedInterstitialAd ad) {
        rewardedInterstitial = ad;
        ad.setFullScreenContentCallback(new Told("rewarded interstitial"));
        say("rewarded interstitial loaded");
      }

      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("rewarded interstitial " + text(e));
      }
    });
  }

  void loadAppOpen() {
    AppOpenAd.load(this, UNIT + "9257395921", new AdRequest.Builder().build(), new AppOpenAd.AppOpenAdLoadCallback() {
      @Override
      public void onAdLoaded(AppOpenAd ad) {
        appOpen = ad;
        ad.setFullScreenContentCallback(new Told("app open"));
        say("app open loaded");
      }

      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("app open " + text(e));
      }
    });
  }

  void nativeAd() {
    new AdLoader.Builder(this, UNIT + "2247696110").forNativeAd(ad -> say("native loaded")).withAdListener(new AdListener() {
      @Override
      public void onAdFailedToLoad(LoadAdError e) {
        say("native " + text(e));
      }
    }).build().loadAd(new AdRequest.Builder().build());
  }

  private static String text(AdError e) {
    return "failed " + e.getCode() + " " + e.getMessage() + " " + e.getDomain();
  }

  private static String text(RewardItem item) {
    return item.getAmount() + " " + item.getType();
  }

  private final class Told extends FullScreenContentCallback {
    private final String what;

    Told(String what) {
      this.what = what;
    }

    @Override
    public void onAdShowedFullScreenContent() {
      say(what + " shown");
    }

    @Override
    public void onAdImpression() {
      say(what + " impression");
    }

    @Override
    public void onAdClicked() {
      say(what + " clicked");
    }

    @Override
    public void onAdDismissedFullScreenContent() {
      say(what + " dismissed");
    }

    @Override
    public void onAdFailedToShowFullScreenContent(AdError e) {
      say(what + " " + text(e));
    }
  }
}
