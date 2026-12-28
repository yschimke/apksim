package com.google.wear.services.watchfaces.watchfacepush;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.OutcomeReceiver;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Wear OS 6's Watch Face Push, with the methods {@code androidx.wear.watchfacepush} calls. One slot, as a watch gives an
 * app, kept in memory: a face pushed there is known by its package and version, and is not shown. The errors are the
 * SDK's: an empty token, a file that is no APK, a package not named {@code APP.watchfacepush.NAME}, a second face, an
 * unknown slot, and a second {@code setWatchFaceAsActive} (a watch lets an app do that once).
 */
public final class WatchFacePushManager {
  private static final int SLOTS = 1;
  private static final Object LOCK = new Object();
  private static WatchFaceSlot slot;
  private static boolean active;
  private static boolean activated;
  private static int last;

  private final Context context;

  public WatchFacePushManager(Context context) {
    this.context = context;
  }

  public void listWatchFaceSlots(Executor executor, OutcomeReceiver<ListWatchFaceSlotsResponse, ListException> receiver) {
    ListWatchFaceSlotsResponse response;
    synchronized (LOCK) {
      List<WatchFaceSlot> installed = slot == null ? List.of() : List.of(slot);
      response = new ListWatchFaceSlotsResponse(installed, SLOTS - installed.size());
    }
    executor.execute(() -> receiver.onResult(response));
  }

  public void addWatchFace(ParcelFileDescriptor apk, String validationToken, Executor executor,
      OutcomeReceiver<WatchFaceSlot, AddException> receiver) {
    answer(executor, receiver, () -> {
      if (validationToken == null || validationToken.isBlank()) {
        throw new AddException(AddException.ERROR_INVALID_VALIDATION_TOKEN, "no validation token");
      }
      synchronized (LOCK) {
        if (slot != null) throw new AddException(AddException.ERROR_SLOT_LIMIT_REACHED, "the app's slot is taken");
        PackageInfo face = read(apk);
        if (face == null) throw new AddException(AddException.ERROR_MALFORMED_WATCHFACE_APK, "not an APK");
        if (!named(face.packageName)) throw new AddException(AddException.ERROR_INVALID_PACKAGE_NAME, face.packageName);
        slot = slot("slot-" + ++last, face);
        return slot;
      }
    });
  }

  public void updateWatchFace(String slotId, ParcelFileDescriptor apk, String validationToken, Executor executor,
      OutcomeReceiver<WatchFaceSlot, UpdateException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new UpdateException(UpdateException.ERROR_INVALID_SLOT_ID, "no slot " + slotId);
        if (validationToken == null || validationToken.isBlank()) {
          throw new UpdateException(UpdateException.ERROR_INVALID_VALIDATION_TOKEN, "no validation token");
        }
        PackageInfo face = read(apk);
        if (face == null) throw new UpdateException(UpdateException.ERROR_MALFORMED_WATCHFACE_APK, "not an APK");
        if (!named(face.packageName)) throw new UpdateException(UpdateException.ERROR_INVALID_PACKAGE_NAME, face.packageName);
        slot = slot(slotId, face);
        return slot;
      }
    });
  }

  public void removeWatchFace(String slotId, Executor executor, OutcomeReceiver<Void, RemoveException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new RemoveException(RemoveException.ERROR_INVALID_SLOT_ID, "no slot " + slotId);
        slot = null;
        active = false;
        return null;
      }
    });
  }

  public void setWatchFaceAsActive(String slotId, Executor executor, OutcomeReceiver<Void, SetActiveException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new SetActiveException(SetActiveException.ERROR_INVALID_SLOT_ID, "no slot " + slotId);
        if (activated) throw new SetActiveException(SetActiveException.ERROR_MAXIMUM_ATTEMPTS_REACHED, "done once already");
        activated = active = true;
        return null;
      }
    });
  }

  public void isWatchFaceActive(String packageName, Executor executor, OutcomeReceiver<Boolean, IsActiveException> receiver) {
    answer(executor, receiver, () -> {
      if (!named(packageName)) throw new IsActiveException(IsActiveException.ERROR_INVALID_PACKAGE_NAME, packageName);
      synchronized (LOCK) {
        return active && slot != null && slot.getPackageName().equals(packageName);
      }
    });
  }

  private interface Call<R, E extends Coded> {
    R run() throws E;
  }

  @SuppressWarnings("unchecked")  // Call throws nothing checked but the receiver's own exception
  private static <R, E extends Coded> void answer(Executor executor, OutcomeReceiver<R, E> receiver, Call<R, E> call) {
    try {
      R result = call.run();
      executor.execute(() -> receiver.onResult(result));
    } catch (Coded e) {
      executor.execute(() -> receiver.onError((E) e));
    }
  }

  private static boolean known(String slotId) {
    return slot != null && slot.getSlotId().equals(slotId);
  }

  private boolean named(String packageName) {
    return packageName != null && packageName.startsWith(context.getPackageName() + ".watchfacepush.");
  }

  private static WatchFaceSlot slot(String id, PackageInfo face) {
    Map<String, String> metaData = new HashMap<>();
    if (face.applicationInfo != null && face.applicationInfo.metaData != null) {
      for (String key : face.applicationInfo.metaData.keySet()) {
        metaData.put(key, String.valueOf(face.applicationInfo.metaData.get(key)));
      }
    }
    return new WatchFaceSlot(id, face.packageName, face.getLongVersionCode(), metaData);
  }

  /** The face's manifest, or null when what was sent is no APK. */
  private PackageInfo read(ParcelFileDescriptor apk) {
    if (apk == null) return null;
    Path copy = null;
    try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(apk.dup())) {
      copy = Files.createTempFile("apksim-face-", ".apk");
      Files.copy(in, copy, StandardCopyOption.REPLACE_EXISTING);
      return context.getPackageManager().getPackageArchiveInfo(copy.toString(), PackageManager.GET_META_DATA);
    } catch (IOException e) {
      return null;
    } finally {
      if (copy != null) copy.toFile().delete();
    }
  }

  /** For the next test. */
  public static void reset() {
    synchronized (LOCK) {
      slot = null;
      active = activated = false;
      last = 0;
    }
  }

  /** The SDK's exceptions each have this method; what is above them it does not say. */
  abstract static class Coded extends Exception {
    private final int errorCode;

    Coded(int errorCode, String message) {
      super(message);
      this.errorCode = errorCode;
    }

    public int getErrorCode() {
      return errorCode;
    }
  }

  public static final class AddException extends Coded {
    public static final int ERROR_UNKNOWN = 1;
    public static final int ERROR_UNEXPECTED_CONTENT = 2;
    public static final int ERROR_INVALID_PACKAGE_NAME = 3;
    public static final int ERROR_MALFORMED_WATCHFACE_APK = 4;
    public static final int ERROR_SLOT_LIMIT_REACHED = 5;
    public static final int ERROR_INVALID_VALIDATION_TOKEN = 6;

    AddException(int errorCode, String message) {
      super(errorCode, message);
    }
  }

  public static final class UpdateException extends Coded {
    public static final int ERROR_UNKNOWN = 1;
    public static final int ERROR_UNEXPECTED_CONTENT = 2;
    public static final int ERROR_INVALID_PACKAGE_NAME = 3;
    public static final int ERROR_MALFORMED_WATCHFACE_APK = 4;
    public static final int ERROR_INVALID_SLOT_ID = 5;
    public static final int ERROR_INVALID_VALIDATION_TOKEN = 6;

    UpdateException(int errorCode, String message) {
      super(errorCode, message);
    }
  }

  public static final class RemoveException extends Coded {
    public static final int ERROR_UNKNOWN = 1;
    public static final int ERROR_INVALID_SLOT_ID = 2;

    RemoveException(int errorCode, String message) {
      super(errorCode, message);
    }
  }

  public static final class ListException extends Coded {
    public static final int ERROR_UNKNOWN = 1;

    ListException(int errorCode, String message) {
      super(errorCode, message);
    }
  }

  public static final class SetActiveException extends Coded {
    public static final int ERROR_UNKNOWN = 1;
    public static final int ERROR_MAXIMUM_ATTEMPTS_REACHED = 2;
    public static final int ERROR_INVALID_SLOT_ID = 3;

    SetActiveException(int errorCode, String message) {
      super(errorCode, message);
    }
  }

  public static final class IsActiveException extends Coded {
    public static final int ERROR_UNKNOWN = 1;
    public static final int ERROR_INVALID_PACKAGE_NAME = 2;

    IsActiveException(int errorCode, String message) {
      super(errorCode, message);
    }
  }
}
