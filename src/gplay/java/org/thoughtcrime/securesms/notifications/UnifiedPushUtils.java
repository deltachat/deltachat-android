package org.thoughtcrime.securesms.notifications;

import android.app.Activity;
import android.content.Context;
import androidx.annotation.Nullable;
import org.thoughtcrime.securesms.notifications.UnifiedPushUtilsCallback.InitCallback;
import org.thoughtcrime.securesms.notifications.UnifiedPushUtilsCallback.InitStatus;
import org.thoughtcrime.securesms.notifications.UnifiedPushUtilsCallback.TryPickCallback;
import org.thoughtcrime.securesms.util.Prefs;

public class UnifiedPushUtils {
  public static void mayInitUnifiedPush(Activity activity, InitCallback initCallback) {
    if (Prefs.isFcmPushEnabled(activity)) {
      initCallback.onInit(InitStatus.HasPush);
    } else {
      initCallback.onInit(InitStatus.NoPush);
    }
  }

  public static void tryPickUnifiedPushDistributor(Activity activity, TryPickCallback callback) {
    callback.run(false);
  }

  public static boolean hasPushDistributor(Context context, boolean confirmed) {
    return false;
  }

  public static int countAvailableDistributors(Context context) {
    return 0;
  }

  public static @Nullable String getDistributorName(Context context) {
    return null;
  }

  public static void waitForRegisterFinished(Context context) {}

  public static void register(Context context) {}

  public static void unregister(Context context) {}

  @Nullable
  public static String dbgGetToken() {
    return null;
  }

  @Nullable
  public static String dbgGetAckDistributor(Context context) {
    return null;
  }
}
