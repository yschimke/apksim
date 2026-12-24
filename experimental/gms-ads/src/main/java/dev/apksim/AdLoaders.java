package dev.apksim;

import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;

/** An AdLoader and its builder. There are no native ads here: each request ends with "no fill", or as the command says. */
final class AdLoaders extends ModuleBinder {
  private final String unit;
  private IBinder listener;

  AdLoaders(String unit) {
    super(AdsCreator.CLIENT + "IAdLoaderBuilder");
    this.unit = unit;
  }

  @Override
  boolean call(int code, Parcel data, Parcel reply) {
    switch (code) {
      case 1 -> answer(reply, new Loader());
      case 2 -> listener = data.readStrongBinder();
      case 3, 4, 5, 6, 7, 8, 9, 10, 13, 14, 15 -> {}  // who gets which kind of ad, and options
      default -> {
        return false;
      }
    }
    return true;
  }

  private final class Loader extends ModuleBinder {
    Loader() {
      super(AdsCreator.CLIENT + "IAdLoader");
    }

    @Override
    boolean call(int code, Parcel data, Parcel reply) {
      switch (code) {
        case 1, 5 -> new Handler(Looper.getMainLooper()).post(() -> {
          AdsPilot.Failure said = AdsPilot.failure();
          AdsPilot.Failure failure = said == null ? AdsPilot.Failure.NO_FILL : said;
          if (said == null) System.err.println("[apksim] ads: there are no native ads here, so " + unit + " has no fill");
          if (listener == null) return;
          send(listener, AdsCreator.CLIENT + "IAdListener", 8, p -> AdsPilot.writeError(p, failure.code, failure.message));
        });
        case 2, 4 -> answer(reply, (String) null);
        case 3 -> answer(reply, false);
        default -> {
          return false;
        }
      }
      return true;
    }
  }
}
