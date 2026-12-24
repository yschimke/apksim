package dev.apksim.plugin;

import android.app.Activity;
import android.content.Intent;

/**
 * Stands in for activities of other apps that the app starts, for a result or not (e.g. sign-in, billing sheet,
 * location settings). It is asked about each start, those of the app's own activities too.
 */
@FunctionalInterface
public interface ActivityResultHandler {
  /** Where the result goes: to the activity that asked, or nowhere for a start without one. Called once, on the main thread. */
  @FunctionalInterface
  interface ResultCallback {
    void deliver(int resultCode, Intent data);
  }

  /**
   * The app starts {@code intent}, from {@code requester} when an activity of its is there, else null.
   *
   * @return {@code true} if this handler claimed the request (and will invoke {@code callback}),
   *     {@code false} to pass to the next handler.
   */
  boolean handle(Activity requester, Intent intent, ResultCallback callback);
}
