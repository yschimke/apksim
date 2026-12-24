package dev.apksim;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

/**
 * One set of notifications and channels for all of an app's processes ({@link AppProcesses}), as the system keeps on a
 * device: a player's service in {@code :playback} shows its notification where the app's others show, and any process
 * may cancel it. Each process keeps Robolectric's own set; what the app changes in one goes to the default process,
 * which shows it ({@link Notifications}) and passes it on to the others. A process that starts is given what there is as it attaches.
 *
 * <p>Changes reach the others in the order they were made, one process's between another's in any order.
 */
final class ProcessNotifications {
  static final int POST = 1, CANCEL = 2, CANCEL_ALL = 3, CHANNEL = 4, NO_CHANNEL = 5, GROUP = 6, NO_GROUP = 7;

  /** One change. VALUE: the notification, channel or group; TAG also has a deleted channel's or group's id. */
  record Change(int op, String tag, int id, android.os.Parcelable value) {
    void write(Parcel p) {
      p.writeInt(op);
      p.writeString(tag);
      p.writeInt(id);
      p.writeTypedObject(value, 0);
    }

    static Change read(Parcel p) {
      int op = p.readInt();
      return new Change(op, p.readString(), p.readInt(), switch (op) {
        case POST -> p.readTypedObject(Notification.CREATOR);
        case CHANNEL -> p.readTypedObject(NotificationChannel.CREATOR);
        case GROUP -> p.readTypedObject(NotificationChannelGroup.CREATOR);
        default -> p.readTypedObject(Notification.CREATOR);  // null
      });
    }
  }

  private record Key(String tag, int id) {}

  /** In the default process: whose foreground service each such notification is of. */
  private static final Map<Key, String> FOREGROUND = new ConcurrentHashMap<>();
  /** Set while another process's change is made here, which is not one of this process's to pass on. */
  private static final ThreadLocal<Boolean> APPLYING = new ThreadLocal<>();

  private ProcessNotifications() {}

  /** The app made this change in this process ({@link ShadowSimNotificationManager}). */
  static void changed(int op, String tag, int id, android.os.Parcelable value) {
    if (APPLYING.get() != null) return;
    if (op == CANCEL) FOREGROUND.remove(new Key(tag, id));
    if (op == CANCEL_ALL) FOREGROUND.clear();
    if (op == POST) reduce((Notification) value);
    AppProcesses.tellNotifications(new Change(op, tag, id, value));
  }

  /** Makes a change of process FROM's here: on the main thread, which shows the notifications. */
  static void apply(Change c, String from) {
    Application app = RuntimeEnvironment.getApplication();
    NotificationManager m = app.getSystemService(NotificationManager.class);
    Key key = new Key(c.tag, c.id);
    APPLYING.set(true);
    try {
      switch (c.op) {
        case POST -> {
          Notification n = (Notification) c.value;
          // An update by notify() is still the service's: the system keeps the flag, whoever posts it.
          if ((n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) FOREGROUND.put(key, from);
          else if (FOREGROUND.containsKey(key)) n.flags |= Notification.FLAG_FOREGROUND_SERVICE;
          m.notify(c.tag, c.id, n);
        }
        case CANCEL -> {
          m.cancel(c.tag, c.id);
          FOREGROUND.remove(key);
        }
        case CANCEL_ALL -> {
          m.cancelAll();
          FOREGROUND.clear();
        }
        case CHANNEL -> m.createNotificationChannel((NotificationChannel) c.value);
        case NO_CHANNEL -> m.deleteNotificationChannel(c.tag);
        case GROUP -> m.createNotificationChannelGroup((NotificationChannelGroup) c.value);
        case NO_GROUP -> m.deleteNotificationChannelGroup(c.tag);
        default -> throw new IllegalArgumentException("notification change " + c.op);
      }
    } finally {
      APPLYING.remove();
    }
  }

  /** The channels and notifications there are, for a process that starts. From any thread. */
  static List<Change> all() {
    NotificationManager m = RuntimeEnvironment.getApplication().getSystemService(NotificationManager.class);
    List<Change> l = new ArrayList<>();
    for (NotificationChannelGroup g : m.getNotificationChannelGroups()) l.add(new Change(GROUP, null, 0, g));
    for (NotificationChannel c : m.getNotificationChannels()) l.add(new Change(CHANNEL, null, 0, c));
    for (StatusBarNotification n : m.getActiveNotifications()) l.add(new Change(POST, n.getTag(), n.getId(), n.getNotification()));
    return l;
  }

  /** The images at the size a notification shows them, as NotificationManager.notify does on a device: they are copied. */
  private static void reduce(Notification n) {
    try {
      ReflectionHelpers.callInstanceMethod(n, "reduceImageSizes",
          ReflectionHelpers.ClassParameter.from(android.content.Context.class, RuntimeEnvironment.getApplication()));
    } catch (RuntimeException e) {
      // As they are.
    }
  }

  /** In the default process: process NAME has ended, and its foreground services' notifications go; others stay. */
  static void ended(String name) {
    onMain(() -> {
      NotificationManager m = RuntimeEnvironment.getApplication().getSystemService(NotificationManager.class);
      for (var e : Map.copyOf(FOREGROUND).entrySet()) {
        if (!e.getValue().equals(name)) continue;
        FOREGROUND.remove(e.getKey());
        m.cancel(e.getKey().tag, e.getKey().id);  // which tells the others
      }
    });
  }

  static void onMain(Runnable r) {
    new Handler(Looper.getMainLooper()).post(r);
  }
}
