package dev.apksim;

import android.app.Activity;
import android.app.Application;
import dev.apksim.GoogleAccounts.Account;
import java.util.List;
import java.util.function.Consumer;

/**
 * Play services' account sheet. A test run has nobody to choose (on a device the sheet is another app's window), so
 * there the first account is taken at once.
 */
final class AccountChooser {
  private AccountChooser() {}

  /** Answers with the account chosen, or null when the sheet is closed without one. */
  static void choose(Activity over, Application app, List<Account> from, Consumer<Account> answer) {
    if (from.isEmpty()) {
      System.err.println("[apksim] Google sign-in: no account on the device, cancelled");
      answer.accept(null);
      return;
    }
    if (TestActivities.testRun()) {
      answer.accept(from.get(0));
      return;
    }
    CharSequence[] names = from.stream()
        .map(a -> a.google() ? a.name() + "\n" + a.email() : a.email() + "\nSaved password").toArray(CharSequence[]::new);
    CharSequence label = app.getApplicationInfo().loadLabel(app.getPackageManager());
    Sheet.<Account>show(over, (sheet, done) -> sheet.setTitle("Choose an account for " + label)
        .setItems(names, (d, at) -> done.accept(from.get(at)))
        .setNegativeButton(android.R.string.cancel, (d, w) -> done.accept(null)), answer);
  }
}
