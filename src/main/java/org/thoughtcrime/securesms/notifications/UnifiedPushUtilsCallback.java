package org.thoughtcrime.securesms.notifications;

public class UnifiedPushUtilsCallback {

  /** Used to update the UI with broadcasts if something fails */
  public static final String PUSH_ERROR_ACTION = "push_event";

  public interface InitCallback {
    void onInit(InitStatus status);
  }

  public interface TryPickCallback {
    void run(boolean success);
  }

  public enum InitStatus {
    /** Push is configured */
    HasPush,
    /** There is no push: we need to ask for doze reminder */
    NoPush,
    /** Push is being setting up, we <i>should</i> have Push in a few seconds */
    PushInit
  }
}
