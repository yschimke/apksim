package android.hardware.biometrics;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.os.CancellationSignal;
import java.security.Signature;
import java.util.Objects;
import java.util.concurrent.Executor;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;

/** Asks for a fingerprint or a face, or for the screen lock. This device has neither, and says so to the app as a phone without them does. */
public class BiometricPrompt {
  public static final int AUTHENTICATION_RESULT_TYPE_BIOMETRIC = 2, AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL = 1,
      BIOMETRIC_ACQUIRED_GOOD = 0, BIOMETRIC_ACQUIRED_IMAGER_DIRTY = 3, BIOMETRIC_ACQUIRED_INSUFFICIENT = 2,
      BIOMETRIC_ACQUIRED_PARTIAL = 1, BIOMETRIC_ACQUIRED_TOO_FAST = 5, BIOMETRIC_ACQUIRED_TOO_SLOW = 4,
      BIOMETRIC_ERROR_CANCELED = 5, BIOMETRIC_ERROR_HW_NOT_PRESENT = 12, BIOMETRIC_ERROR_HW_UNAVAILABLE = 1,
      BIOMETRIC_ERROR_IDENTITY_CHECK_NOT_ACTIVE = 20, BIOMETRIC_ERROR_LOCKOUT = 7,
      BIOMETRIC_ERROR_LOCKOUT_PERMANENT = 9, BIOMETRIC_ERROR_NOT_ENABLED_FOR_APPS = 21,
      BIOMETRIC_ERROR_NO_BIOMETRICS = 11, BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL = 14, BIOMETRIC_ERROR_NO_SPACE = 4,
      BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED = 15, BIOMETRIC_ERROR_TIMEOUT = 3,
      BIOMETRIC_ERROR_UNABLE_TO_PROCESS = 2, BIOMETRIC_ERROR_USER_CANCELED = 10, BIOMETRIC_ERROR_VENDOR = 8;
  public static final long BIOMETRIC_NO_AUTHENTICATION = -1l;
  private static final int WEAK = 0xff, CREDENTIAL = 1 << 15;
  private final Context context;
  private final Builder made;

  private BiometricPrompt(Builder made) { this.made = made; context = made.context; }

  public CharSequence getTitle() { return made.title; }
  public CharSequence getSubtitle() { return made.subtitle; }
  public CharSequence getDescription() { return made.description; }
  public CharSequence getNegativeButtonText() { return made.negative; }
  public boolean isConfirmationRequired() { return made.confirm; }
  public int getAllowedAuthenticators() { return made.authenticators; }

  public void authenticate(CancellationSignal cancel, Executor executor, AuthenticationCallback callback) { ask(cancel, executor, callback); }
  public void authenticate(CryptoObject crypto, CancellationSignal cancel, Executor executor, AuthenticationCallback callback) {
    if (crypto == null) throw new IllegalArgumentException("Must supply a crypto object");
    ask(cancel, executor, callback);
  }
  private void ask(CancellationSignal cancel, Executor executor, AuthenticationCallback callback) {
    if (cancel == null) throw new IllegalArgumentException("Must supply a cancellation signal");
    if (executor == null) throw new IllegalArgumentException("Must supply an executor");
    if (callback == null) throw new IllegalArgumentException("Must supply a callback");
    if (context.checkSelfPermission("android.permission.USE_BIOMETRIC") != 0) throw new SecurityException("Must have USE_BIOMETRIC permission");
    if (cancel.isCanceled()) return;
    boolean credential = (made.authenticators & CREDENTIAL) != 0;
    executor.execute(() -> callback.onAuthenticationError(credential ? BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL : BIOMETRIC_ERROR_HW_NOT_PRESENT,
        credential ? "No PIN, pattern, or password set" : "Biometric hardware not available"));
  }

  public static class Builder {
    private final Context context;
    private CharSequence title, subtitle, description, negative;
    private boolean confirm = true;
    private int authenticators;
    public Builder(Context context) { this.context = context; }
    public Builder setTitle(CharSequence title) { this.title = title; return this; }
    public Builder setSubtitle(CharSequence subtitle) { this.subtitle = subtitle; return this; }
    public Builder setDescription(CharSequence description) { this.description = description; return this; }
    public Builder setNegativeButton(CharSequence text, Executor executor, DialogInterface.OnClickListener listener) {
      if (text == null || text.length() == 0) throw new IllegalArgumentException("Text must be set and non-empty");
      if (executor == null) throw new IllegalArgumentException("Executor must not be null");
      if (listener == null) throw new IllegalArgumentException("Listener must not be null");
      negative = text;
      return this;
    }
    public Builder setConfirmationRequired(boolean requireConfirmation) { confirm = requireConfirmation; return this; }
    public Builder setDeviceCredentialAllowed(boolean allowed) { authenticators = allowed ? WEAK | CREDENTIAL : authenticators; return this; }
    public Builder setAllowedAuthenticators(int authenticators) { this.authenticators = authenticators; return this; }
    public BiometricPrompt build() {
      if (title == null || title.length() == 0) throw new IllegalArgumentException("Title must be set and non-empty");
      boolean credential = (authenticators & CREDENTIAL) != 0;
      if ((negative == null || negative.length() == 0) && !credential) throw new IllegalArgumentException("Negative text must be set and non-empty");
      if (negative != null && negative.length() > 0 && credential) throw new IllegalArgumentException("Can't have both negative button behavior and device credential enabled");
      return new BiometricPrompt(this);
    }
  }

  public static final class CryptoObject {
    private final Object of;
    public CryptoObject(Signature signature) { of = signature; }
    public CryptoObject(Cipher cipher) { of = cipher; }
    public CryptoObject(Mac mac) { of = mac; }
    public CryptoObject(KeyAgreement keyAgreement) { of = keyAgreement; }
    public Signature getSignature() { return of instanceof Signature s ? s : null; }
    public Cipher getCipher() { return of instanceof Cipher c ? c : null; }
    public Mac getMac() { return of instanceof Mac m ? m : null; }
    public KeyAgreement getKeyAgreement() { return of instanceof KeyAgreement k ? k : null; }
    // The two constructors that take these are not offered: this device has no identity credential store.
    public android.security.identity.IdentityCredential getIdentityCredential() { return null; }
    public android.security.identity.PresentationSession getPresentationSession() { return null; }
  }
  public static class AuthenticationResult {
    private final CryptoObject crypto;
    private final int type;
    AuthenticationResult(CryptoObject crypto, int type) { this.crypto = crypto; this.type = type; }
    public CryptoObject getCryptoObject() { return crypto; }
    public int getAuthenticationType() { return type; }
  }
  public abstract static class AuthenticationCallback {
    public void onAuthenticationError(int errorCode, CharSequence errString) {}
    public void onAuthenticationHelp(int helpCode, CharSequence helpString) {}
    public void onAuthenticationSucceeded(AuthenticationResult result) {}
    public void onAuthenticationFailed() {}
  }
}
