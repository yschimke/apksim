package dev.apksim.signin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import androidx.credentials.GetPasswordOption;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** For the account ada.lovelace@example.com (scripts/signin-pilot-check.sh). */
@RunWith(AndroidJUnit4.class)
public class SignInTest {
  private static final String EMAIL = "ada.lovelace@example.com";
  private static final String TOKEN = "aud=" + MainActivity.CLIENT + " nonce=%s email=" + EMAIL;
  private MainActivity activity;

  @Before
  public void launch() {
    Instrumentation in = InstrumentationRegistry.getInstrumentation();
    assertEquals("accounts=[" + EMAIL + ", grace@example.com] choose=first signed-in=none", google(""));  // whatever a test before it did
    activity = (MainActivity) in.startActivitySync(
        new Intent(in.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }

  private static String google(String arguments) {
    try (var in = new ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().getUiAutomation()
        .executeShellCommand("apksim google " + arguments))) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private String after(Runnable action) throws InterruptedException {
    InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    CountDownLatch never = new CountDownLatch(1);
    for (int i = 0; i < 500 && activity.result == null; i++) never.await(10, TimeUnit.MILLISECONDS);
    assertNotNull("no answer", activity.result);
    return activity.result;
  }

  @Test
  public void playServicesAreThere() {
    assertEquals(0, GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity));
  }

  @Test
  public void legacySignInRemembersTheAccount() throws Exception {
    assertEquals("failed 4", after(activity::silent));
    String signedIn = "legacy " + EMAIL + " Ada Lovelace id=true code=true " + TOKEN.formatted("none");
    // A test run doesn't open the app's own activities for a result yet, so the client's is opened here.
    InstrumentationRegistry.getInstrumentation().startActivitySync(
        activity.client().getSignInIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    CountDownLatch never = new CountDownLatch(1);
    for (int i = 0; i < 500 && GoogleSignIn.getLastSignedInAccount(activity) == null; i++) never.await(10, TimeUnit.MILLISECONDS);
    assertEquals(EMAIL, GoogleSignIn.getLastSignedInAccount(activity).getEmail());
    assertEquals(signedIn, after(activity::silent));
    assertEquals("signed out, last null", after(activity::signOut));
    assertEquals("failed 4", after(activity::silent));
  }

  @Test
  public void oneTapOffersAuthorizedAccounts() throws Exception {
    assertEquals("failed 16", after(() -> activity.oneTap(true)));
    String tapped = "one tap " + EMAIL + " Ada Lovelace " + TOKEN.formatted("n1");
    assertEquals(tapped, after(() -> activity.oneTap(false)));
    assertEquals(tapped, after(() -> activity.oneTap(true)));
  }

  @Test
  public void theCommandChoosesTheAccount() throws Exception {
    google("choose grace@example.com");
    assertTrue(after(() -> activity.oneTap(false)).startsWith("one tap grace@example.com "));
    assertTrue(google("").endsWith("signed-in=grace@example.com"));
    google("accounts " + EMAIL);
    assertTrue(google("").endsWith("signed-in=none"));
    assertEquals("failed 16", after(() -> activity.oneTap(false)));  // Grace is not offered
    google("choose cancel");
    assertEquals("failed 16", after(() -> activity.oneTap(false)));
    google("choose first");
    assertTrue(after(() -> activity.oneTap(false)).startsWith("one tap " + EMAIL));
  }

  @Test
  public void googleButton() throws Exception {
    assertEquals("one tap " + EMAIL + " Ada Lovelace " + TOKEN.formatted("n2"), after(activity::googleButton));
  }

  @Test
  public void authorization() throws Exception {
    assertEquals("authorized token=true code=true asks=false [https://www.googleapis.com/auth/drive.appdata]",
        after(activity::authorize));
    assertTrue(after(() -> activity.authorize("grace@example.com")).startsWith("authorized "));
    assertEquals("failed 16", after(() -> activity.authorize("nobody@example.com")));
  }

  @Test
  public void credentialManagerGivesGoogleTokens() throws Exception {
    assertEquals("failed NoCredentialException", after(() -> activity.credential(MainActivity.googleId(true))));
    String given = "credential " + EMAIL + " Ada Lovelace ";
    assertEquals(given + TOKEN.formatted("n3"), after(() -> activity.credential(
        new GetSignInWithGoogleOption.Builder(MainActivity.CLIENT).setNonce("n3").build())));
    assertEquals(given + TOKEN.formatted("n4"), after(() -> activity.credential(MainActivity.googleId(true))));
    assertEquals(given + TOKEN.formatted("n4"), after(() -> activity.prepared(MainActivity.googleId(true))));
    assertEquals("cleared", after(activity::clearState));
  }

  @Test
  public void savedPasswordsComeBack() throws Exception {
    assertEquals("failed NoCredentialException", after(() -> activity.credential(new GetPasswordOption())));
    assertTrue(after(() -> activity.createPassword("grace", "cobol")).startsWith("created "));
    assertEquals("password grace/cobol", after(() -> activity.credential(new GetPasswordOption())));
    assertTrue(after(() -> activity.createPassword("cancel", "cobol")).startsWith("created "));
    google("choose cancel");  // and not the one of that name
    assertTrue(after(() -> activity.credential(new GetPasswordOption())).contains("Cancel"));
  }

  @Test
  public void identitySavesPasswords() throws Exception {
    assertEquals("saved true", after(activity::savePassword));
    assertEquals("password ada/engine", after(() -> activity.credential(new GetPasswordOption())));
  }
}
