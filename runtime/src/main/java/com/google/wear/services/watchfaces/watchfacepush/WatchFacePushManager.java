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
        throw new AddException(AddException.ADD_INVALID_VALIDATION_TOKEN_ERROR);
      }
      synchronized (LOCK) {
        if (slot != null) throw new AddException(AddException.ADD_SLOT_LIMIT_REACHED_ERROR);
        PackageInfo face = read(apk);
        if (face == null) throw new AddException(AddException.ADD_INVALID_CONTENT_ERROR);
        if (!named(face.packageName)) throw new AddException(AddException.ADD_INVALID_PACKAGE_NAME_ERROR);
        slot = slot("slot-" + ++last, face);
        return slot;
      }
    });
  }

  public void updateWatchFace(String slotId, ParcelFileDescriptor apk, String validationToken, Executor executor,
      OutcomeReceiver<WatchFaceSlot, UpdateException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new UpdateException(UpdateException.UPDATE_INVALID_SLOT_ID_ERROR);
        if (validationToken == null || validationToken.isBlank()) {
          throw new UpdateException(UpdateException.UPDATE_INVALID_VALIDATION_TOKEN_ERROR);
        }
        PackageInfo face = read(apk);
        if (face == null) throw new UpdateException(UpdateException.UPDATE_INVALID_CONTENT_ERROR);
        if (!named(face.packageName)) throw new UpdateException(UpdateException.UPDATE_INVALID_PACKAGE_NAME_ERROR);
        slot = slot(slotId, face);
        return slot;
      }
    });
  }

  public void removeWatchFace(String slotId, Executor executor, OutcomeReceiver<Void, RemoveException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new RemoveException(RemoveException.REMOVE_INVALID_SLOT_ID_ERROR);
        slot = null;
        active = false;
        return null;
      }
    });
  }

  public void setWatchFaceAsActive(String slotId, Executor executor, OutcomeReceiver<Void, SetActiveException> receiver) {
    answer(executor, receiver, () -> {
      synchronized (LOCK) {
        if (!known(slotId)) throw new SetActiveException(SetActiveException.SET_ACTIVE_INVALID_SLOT_ID_ERROR);
        if (activated) throw new SetActiveException(SetActiveException.SET_ACTIVE_MAXIMUM_ATTEMPTS_REACHED_ERROR);
        activated = active = true;
        return null;
      }
    });
  }

  public void isWatchFaceActive(String packageName, Executor executor, OutcomeReceiver<Boolean, IsActiveException> receiver) {
    answer(executor, receiver, () -> {
      if (!named(packageName)) throw new IsActiveException(IsActiveException.IS_ACTIVE_FORBIDDEN_ERROR);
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

  /** Each of the SDK's exceptions has this method. */
  abstract static class Coded extends RuntimeException {
    private final int errorCode;

    Coded(int errorCode) {
      super("error " + errorCode);
      this.errorCode = errorCode;
    }

    /** An error of any other kind: the code that says so is 1 in all of them. */
    Coded(Throwable cause) {
      super(cause);
      this.errorCode = 1;
    }

    public int getErrorCode() {
      return errorCode;
    }
  }

  public static class AddException extends Coded {
    public static final int ADD_UNKNOWN_ERROR = 1;
    public static final int ADD_SECURITY_ERROR = 2;
    public static final int ADD_INVALID_PACKAGE_NAME_ERROR = 3;
    public static final int ADD_INVALID_CONTENT_ERROR = 4;
    public static final int ADD_SLOT_LIMIT_REACHED_ERROR = 5;
    public static final int ADD_INVALID_VALIDATION_TOKEN_ERROR = 6;

    public AddException(int errorCode) {
      super(errorCode);
    }

    public AddException(Throwable cause) {
      super(cause);
    }
  }

  public static class UpdateException extends Coded {
    public static final int UPDATE_UNKNOWN_ERROR = 1;
    public static final int UPDATE_SECURITY_ERROR = 2;
    public static final int UPDATE_INVALID_PACKAGE_NAME_ERROR = 3;
    public static final int UPDATE_INVALID_CONTENT_ERROR = 4;
    public static final int UPDATE_INVALID_SLOT_ID_ERROR = 5;
    public static final int UPDATE_INVALID_VALIDATION_TOKEN_ERROR = 6;

    public UpdateException(int errorCode) {
      super(errorCode);
    }

    public UpdateException(Throwable cause) {
      super(cause);
    }
  }

  public static class RemoveException extends Coded {
    public static final int REMOVE_UNKNOWN_ERROR = 1;
    public static final int REMOVE_INVALID_SLOT_ID_ERROR = 2;

    public RemoveException(int errorCode) {
      super(errorCode);
    }

    public RemoveException(Throwable cause) {
      super(cause);
    }
  }

  public static class ListException extends Coded {
    public static final int LIST_UNKNOWN_ERROR = 1;

    public ListException(int errorCode) {
      super(errorCode);
    }

    public ListException(Throwable cause) {
      super(cause);
    }
  }

  public static class SetActiveException extends Coded {
    public static final int SET_ACTIVE_UNKNOWN_ERROR = 1;
    public static final int SET_ACTIVE_MAXIMUM_ATTEMPTS_REACHED_ERROR = 2;
    public static final int SET_ACTIVE_INVALID_SLOT_ID_ERROR = 3;

    public SetActiveException(int errorCode) {
      super(errorCode);
    }

    public SetActiveException(Throwable cause) {
      super(cause);
    }
  }

  public static class IsActiveException extends Coded {
    public static final int IS_ACTIVE_UNKNOWN_ERROR = 1;
    public static final int IS_ACTIVE_FORBIDDEN_ERROR = 2;

    public IsActiveException(int errorCode) {
      super(errorCode);
    }

    public IsActiveException(Throwable cause) {
      super(cause);
    }
  }
}
