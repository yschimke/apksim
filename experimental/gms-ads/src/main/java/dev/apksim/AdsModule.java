package dev.apksim;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Parcel;

/**
 * Play services' loader of modules (IDynamiteLoader, its second version), which has the ads module and no other. The
 * module is newer than any in an app, and its classes are those of Play services' package.
 */
public class AdsModule extends ModuleBinder {
  private static final int NEWEST = 999_999_999;

  protected AdsModule() {
    super("com.google.android.gms.dynamite.IDynamiteLoader");
  }

  @Override
  boolean call(int code, Parcel data, Parcel reply) {
    switch (code) {
      case 2, 4 -> {  // the module's context
        Context context = (Context) unwrap(data.readStrongBinder());
        answer(reply, wrap(has(data.readString()) ? module(context) : null));
      }
      case 3, 5 -> {  // the module's version
        data.readStrongBinder();
        answer(reply, has(data.readString()) ? NEWEST : 0);
      }
      case 6 -> answer(reply, 2);  // the loader's
      default -> {
        return false;
      }
    }
    return true;
  }

  private static boolean has(String module) {
    return "com.google.android.gms.ads.dynamite".equals(module);
  }

  private static Context module(Context context) {
    try {
      return context.createPackageContext(GmsPackages.GMS, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
    } catch (PackageManager.NameNotFoundException e) {
      throw new IllegalStateException(e);
    }
  }
}
