package org.thoughtcrime.securesms.util;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultCaller;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class ScreenLockUtil {

  private static boolean applyScreenLock(
      Activity activity, String title, String descr, ActivityResultLauncher<Intent> launcher) {
    KeyguardManager keyguardManager =
        (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
    Intent intent;
    if (keyguardManager != null) {
      intent = keyguardManager.createConfirmDeviceCredentialIntent(title, descr);
      if (intent != null) {
        launcher.launch(intent);
        return true;
      }
    }
    return false;
  }

  /**
   * Runs an action only after the user confirms with the device lock (or immediately, if no lock
   * screen is configured).
   *
   * <p>Create one instance per activity/fragment, before it is started (e.g. in onCreate).
   */
  public static class AuthorizedRunner {
    private final Activity activity;
    private final ActivityResultLauncher<Intent> launcher;
    private Runnable pendingAction;
    private Runnable pendingCancelAction;

    public AuthorizedRunner(@NonNull ComponentActivity activity) {
      this(activity, activity);
    }

    public AuthorizedRunner(@NonNull ActivityResultCaller caller, @NonNull Activity activity) {
      this.activity = activity;
      this.launcher =
          caller.registerForActivityResult(
              new ActivityResultContracts.StartActivityForResult(),
              result -> {
                Runnable action = pendingAction;
                Runnable cancelAction = pendingCancelAction;
                pendingAction = null;
                pendingCancelAction = null;
                if (result.getResultCode() == Activity.RESULT_OK) {
                  if (action != null) {
                    action.run();
                  }
                } else if (cancelAction != null) {
                  cancelAction.run();
                }
              });
    }

    public void run(String title, String descr, @NonNull Runnable action) {
      run(title, descr, action, null);
    }

    public void run(
        String title, String descr, @NonNull Runnable action, @Nullable Runnable onCancelled) {
      pendingAction = action;
      pendingCancelAction = onCancelled;
      if (!applyScreenLock(activity, title, descr, launcher)) {
        pendingAction = null;
        pendingCancelAction = null;
        action.run();
      }
    }
  }
}
