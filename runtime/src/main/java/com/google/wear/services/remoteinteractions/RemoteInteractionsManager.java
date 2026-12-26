package com.google.wear.services.remoteinteractions;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.OutcomeReceiver;
import android.os.ResultReceiver;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * The Wear SDK's part of opening an activity on the phone, which androidx.wear's {@code RemoteActivityHelper} asks for
 * its {@code availabilityStatus}: available while a phone is connected, as the Data Layer's pilot tells
 * ({@code WearableActivities}). A start goes the way the helper's own does, by the companion app's broadcast.
 */
public class RemoteInteractionsManager {
  public static final int STATUS_UNKNOWN = 0;
  public static final int STATUS_UNAVAILABLE = 1;
  public static final int STATUS_TEMPORARILY_UNAVAILABLE = 2;
  public static final int STATUS_AVAILABLE = 3;

  private static final String COMPANION_PACKAGE = "com.google.android.wearable.app";
  private static final String ACTION_REMOTE_INTENT = "com.google.android.wearable.intent.action.REMOTE_INTENT";
  private static final String EXTRA_INTENT = "com.google.android.wearable.intent.extra.INTENT";
  private static final String EXTRA_RESULT_RECEIVER = "com.google.android.wearable.intent.extra.RESULT_RECEIVER";

  private record StatusListener(Executor executor, Consumer<Integer> listener) {}

  private static final List<StatusListener> LISTENERS = new ArrayList<>();
  private static volatile int status = STATUS_UNAVAILABLE;

  private final Context context;

  public RemoteInteractionsManager(Context context) {
    this.context = context;
  }

  /** apksim's: whether a phone is connected. Each listener hears of a change. */
  public static void connected(boolean phone) {
    int now = phone ? STATUS_AVAILABLE : STATUS_UNAVAILABLE;
    List<StatusListener> listeners;
    synchronized (LISTENERS) {
      if (status == now) return;
      status = now;
      listeners = new ArrayList<>(LISTENERS);
    }
    for (StatusListener l : listeners) l.executor.execute(() -> l.listener.accept(now));
  }

  public int getStatus() {
    return status;
  }

  public void registerRemoteActivityHelperStatusListener(Executor executor, Consumer<Integer> listener) {
    int now;
    synchronized (LISTENERS) {
      LISTENERS.removeIf(l -> l.listener == listener);
      LISTENERS.add(new StatusListener(executor, listener));
      now = status;
    }
    executor.execute(() -> listener.accept(now));
  }

  public void unregisterRemoteActivityHelperStatusListener(Consumer<Integer> listener) {
    synchronized (LISTENERS) {
      LISTENERS.removeIf(l -> l.listener == listener);
    }
  }

  public void startRemoteActivity(Uri dataUri, List<String> additionalCategories, Executor executor,
      OutcomeReceiver<Void, Throwable> outcomeReceiver) {
    if (status != STATUS_AVAILABLE) {
      executor.execute(() -> outcomeReceiver.onError(new IllegalStateException("no phone is connected")));
      return;
    }
    Intent view = new Intent(Intent.ACTION_VIEW, dataUri).addCategory(Intent.CATEGORY_BROWSABLE);
    for (String category : additionalCategories) view.addCategory(category);
    ResultReceiver result = new ResultReceiver(null) {
      @Override
      protected void onReceiveResult(int code, Bundle data) {
        if (code == 0) executor.execute(() -> outcomeReceiver.onResult(null));
        else executor.execute(() -> outcomeReceiver.onError(new IllegalStateException("the phone did not open " + dataUri)));
      }

      // Robolectric's instrumented ResultReceiver has this, which javac does not see.
      public Object $$robo$getData() {
        try {
          return ResultReceiver.class.getField("__robo_data__").get(this);
        } catch (ReflectiveOperationException e) {
          throw new IllegalStateException(e);
        }
      }
    };
    context.sendBroadcast(new Intent(ACTION_REMOTE_INTENT).setPackage(COMPANION_PACKAGE)
        .putExtra(EXTRA_INTENT, view).putExtra(EXTRA_RESULT_RECEIVER, result));
  }

  /** Between the tests of a run, whose instances share the pilot and its connection. */
  public static void reset() {
    synchronized (LISTENERS) {
      LISTENERS.clear();
    }
  }
}
