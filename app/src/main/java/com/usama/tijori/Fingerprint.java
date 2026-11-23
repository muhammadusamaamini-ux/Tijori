package com.usama.tijori;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.Executor;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Fingerprint unlock.
 *
 * When it is switched on, the vault key is locked with a second key that lives inside the phone's
 * secure hardware (Android Keystore). That hardware key can only be used right after a successful
 * fingerprint scan, it can never be copied out of the phone, and Android destroys it automatically
 * if a fingerprint is added or removed in the phone's settings.
 */
final class Fingerprint {
    interface Done { void result(String r); }

    private static final String ALIAS = "tijori_fingerprint";
    private final Activity activity;
    private final SharedPreferences prefs;
    private CancellationSignal cancel;

    Fingerprint(Activity a) {
        activity = a;
        prefs = a.getSharedPreferences("fingerprint", Context.MODE_PRIVATE);
    }

    /** "ready", "noenroll" (no fingerprint added yet) or "none" (no sensor / Android too old). */
    @SuppressWarnings("deprecation")
    String status() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricManager bm = activity.getSystemService(BiometricManager.class);
                if (bm == null) return "none";
                int r = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                if (r == BiometricManager.BIOMETRIC_SUCCESS) return "ready";
                if (r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return "noenroll";
                return "none";
            }
            if (Build.VERSION.SDK_INT >= 28) {
                FingerprintManager fm = activity.getSystemService(FingerprintManager.class);
                if (fm == null || !fm.isHardwareDetected()) return "none";
                return fm.hasEnrolledFingerprints() ? "ready" : "noenroll";
            }
        } catch (Exception ignored) { }
        return "none";
    }

    boolean enabled() {
        return prefs.contains("ct") && key() != null;
    }

    void disable() {
        if (cancel != null) cancel.cancel();
        prefs.edit().clear().apply();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            ks.deleteEntry(ALIAS);
        } catch (Exception ignored) { }
    }

    private SecretKey key() {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            return (SecretKey) ks.getKey(ALIAS, null);
        } catch (Exception e) {
            return null;
        }
    }

    private SecretKey newKey() throws Exception {
        disable();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30) {
            // A fresh fingerprint scan for every single use. The phone's PIN does not count.
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        }
        kg.init(b.build());
        return kg.generateKey();
    }

    /** Switch on: scan a finger, then lock the vault key with the hardware key. */
    void enable(String vaultKeyB64, Done done) {
        if (Build.VERSION.SDK_INT < 28 || !"ready".equals(status())) { done.result("error:This phone can't use fingerprint unlock."); return; }
        final Cipher c;
        try {
            SecretKey k = newKey();
            c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, k);
        } catch (Exception e) {
            disable();
            done.result("error:Fingerprint unlock couldn't be switched on. Make sure your phone has a screen lock and a fingerprint.");
            return;
        }
        prompt("Switch on fingerprint unlock", "Touch the sensor to confirm it's you", c, new Done() {
            @Override public void result(String r) {
                if (!"ok".equals(r)) { disable(); done.result(r); }
            }
        }, cipher -> {
            byte[] vk = Base64.decode(vaultKeyB64, Base64.NO_WRAP);
            try {
                byte[] ct = cipher.doFinal(vk);
                prefs.edit()
                        .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                        .putString("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
                        .apply();
                done.result("ok");
            } catch (Exception e) {
                disable();
                done.result("error:Fingerprint unlock couldn't be switched on.");
            } finally {
                Arrays.fill(vk, (byte) 0);
            }
        });
    }

    /** Unlock: scan a finger, then give the vault key back to the page. */
    void unlock(Done done) {
        if (Build.VERSION.SDK_INT < 28 || !enabled()) { done.result("error:"); return; }
        final Cipher c;
        try {
            byte[] iv = Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP);
            c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        } catch (KeyPermanentlyInvalidatedException e) {
            disable();
            done.result("invalid");
            return;
        } catch (Exception e) {
            disable();
            done.result("invalid");
            return;
        }
        prompt("Unlock Tijori", "Touch the fingerprint sensor", c, done, cipher -> {
            byte[] vk = null;
            try {
                vk = cipher.doFinal(Base64.decode(prefs.getString("ct", ""), Base64.NO_WRAP));
                done.result("key:" + Base64.encodeToString(vk, Base64.NO_WRAP));
            } catch (Exception e) {
                done.result("error:Fingerprint did not work. Enter your master password.");
            } finally {
                if (vk != null) Arrays.fill(vk, (byte) 0);
            }
        });
    }

    private interface Use { void with(Cipher c); }

    private void prompt(String title, String subtitle, Cipher c, Done fail, Use success) {
        if (Build.VERSION.SDK_INT < 28) { fail.result("error:"); return; }
        Executor ex = activity.getMainExecutor();
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton("Use master password", ex, (d, w) -> fail.result("cancel"));
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        if (Build.VERSION.SDK_INT >= 29) b.setConfirmationRequired(false);
        BiometricPrompt p = b.build();
        cancel = new CancellationSignal();
        p.authenticate(new BiometricPrompt.CryptoObject(c), cancel, ex, new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                BiometricPrompt.CryptoObject co = result.getCryptoObject();
                if (co == null || co.getCipher() == null) { fail.result("error:Fingerprint did not work."); return; }
                success.with(co.getCipher());
            }

            @Override
            public void onAuthenticationError(int code, CharSequence msg) {
                if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                        || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                    fail.result("cancel");
                } else {
                    fail.result("error:" + (msg == null ? "Fingerprint did not work." : msg) + " Enter your master password.");
                }
            }
            // onAuthenticationFailed (wrong finger): Android shows "Try again" itself.
        });
    }
}
