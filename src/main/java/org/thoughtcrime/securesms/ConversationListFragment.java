/*
 * Copyright (C) 2015 Open Whisper Systems
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.thoughtcrime.securesms;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.content.PermissionChecker;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.b44t.messenger.DcChatlist;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcEvent;
import com.b44t.messenger.DcMsg;
import java.util.Timer;
import java.util.TimerTask;
import org.thoughtcrime.securesms.ConversationListAdapter.ItemClickListener;
import org.thoughtcrime.securesms.components.recyclerview.DeleteItemAnimator;
import org.thoughtcrime.securesms.components.reminder.DozeReminder;
import org.thoughtcrime.securesms.connect.DcEventCenter;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.mms.GlideApp;
import org.thoughtcrime.securesms.notifications.FcmReceiveService;
import org.thoughtcrime.securesms.notifications.UnifiedPushUtils;
import org.thoughtcrime.securesms.notifications.UnifiedPushUtilsCallback;
import org.thoughtcrime.securesms.permissions.Permissions;
import org.thoughtcrime.securesms.updater.AppUpdate;
import org.thoughtcrime.securesms.util.Prefs;
import org.thoughtcrime.securesms.util.ShareUtil;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

public class ConversationListFragment extends BaseConversationListFragment
    implements ItemClickListener, DcEventCenter.DcEventDelegate {
  public static final String ARCHIVE = "archive";
  public static final String RELOAD_LIST = "reload_list";

  private static final String TAG = "ConversationListFrag";

  private RecyclerView list;
  private View emptyState;
  private TextView emptySearch;
  private boolean archive;
  private Timer reloadTimer;
  private boolean chatlistJustLoaded;
  private boolean reloadTimerInstantly;
  private boolean resetScrollPosition;

  @Override
  public void onCreate(Bundle icicle) {
    super.onCreate(icicle);
    archive = getArguments().getBoolean(ARCHIVE, false);

    DcEventCenter eventCenter = DcHelper.getEventCenter(requireActivity());
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_INCOMING_MSG, this);
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_MSGS_NOTICED, this);
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_CHAT_DELETED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_CHAT_MODIFIED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_CONTACTS_CHANGED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_MSGS_CHANGED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_MSG_DELIVERED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_MSG_FAILED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_MSG_READ, this);
    eventCenter.addObserver(DcContext.DC_EVENT_REACTIONS_CHANGED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_CONNECTIVITY_CHANGED, this);
    eventCenter.addObserver(DcContext.DC_EVENT_SELFAVATAR_CHANGED, this);

    updateReminders(true);
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    DcHelper.getEventCenter(requireActivity()).removeObservers(this);
  }

  @SuppressLint("RestrictedApi")
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle bundle) {
    final View view = inflater.inflate(R.layout.conversation_list_fragment, container, false);

    list = ViewUtil.findById(view, R.id.list);
    fab = ViewUtil.findById(view, R.id.fab);
    emptyState = ViewUtil.findById(view, R.id.empty_state);
    emptySearch = ViewUtil.findById(view, R.id.empty_search);

    // add padding to avoid content hidden behind system bars
    ViewUtil.applyWindowInsets(list, true, archive, true, true);

    if (archive) {
      fab.setVisibility(View.GONE);
      TextView emptyTitle = ViewUtil.findById(view, R.id.empty_title);
      emptyTitle.setText(R.string.archive_empty_hint);
    } else {
      fab.setVisibility(View.VISIBLE);
    }
    // Apply insets to prevent fab from being covered by system bars
    ViewUtil.applyWindowInsetsAsMargin(fab);

    list.setHasFixedSize(true);
    list.setLayoutManager(new LinearLayoutManager(getActivity()));
    list.setItemAnimator(new DeleteItemAnimator());

    return view;
  }

  @Override
  public void onActivityCreated(Bundle bundle) {
    super.onActivityCreated(bundle);

    setHasOptionsMenu(true);
    initializeFabClickListener(false);
    list.setAdapter(new ConversationListAdapter(requireActivity(), GlideApp.with(this), this));
    loadChatlistAsync();
    chatlistJustLoaded = true;
  }

  @Override
  public void onResume() {
    super.onResume();

    if (requireActivity().getIntent().getIntExtra(RELOAD_LIST, 0) == 1 && !chatlistJustLoaded) {
      loadChatlist();
      reloadTimerInstantly = false;
    }
    chatlistJustLoaded = false;

    reloadTimer = new Timer();
    reloadTimer.scheduleAtFixedRate(
        new TimerTask() {
          @Override
          public void run() {
            Util.runOnMain(
                () -> {
                  list.getAdapter().notifyDataSetChanged();
                });
          }
        },
        reloadTimerInstantly ? 0 : 60 * 1000,
        60 * 1000);
  }

  @Override
  public void onPause() {
    super.onPause();

    reloadTimer.cancel();
    reloadTimerInstantly = true;

    fab.stopPulse();
  }

  public void onNewIntent() {
    initializeFabClickListener(actionMode != null);
  }

  @Override
  public BaseConversationListAdapter getListAdapter() {
    return (BaseConversationListAdapter) list.getAdapter();
  }

  @SuppressLint({"StaticFieldLeak", "NewApi"})
  private void updateReminders(boolean initialRun) {
    // by the time onPostExecute() is asynchronously run, getActivity() might return null, so get
    // the activity here:
    Activity activity = getActivity();
    if (activity == null) {
      // The activity has been lost: the theme may have been switched to dark mode
      // or the language settings has changed
      Log.w(
          TAG,
          "Can't update reminders without an activity."
              + "Will run again next time the activity runs");
      return;
    }
    new AsyncTask<Context, Void, Void>() {
      @Override
      protected Void doInBackground(Context... params) {
        final Context context = params[0];
        try {
          if (DozeReminder.isEligible(context)) {
            DozeReminder.addDozeReminderDeviceMsg(context);
          }
          AppUpdate.cleanupUpdated(context);
          AppUpdate.maybeCheckUpdate(context);
          FcmReceiveService.waitForRegisterFinished();
          UnifiedPushUtils.waitForRegisterFinished(context);
        } catch (Exception e) {
          e.printStackTrace();
        }
        return null;
      }

      @Override
      protected void onPostExecute(Void result) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          if (!Prefs.getBooleanPreference(
              activity, Prefs.ASKED_FOR_NOTIFICATION_PERMISSION, false)) {
            Prefs.setBooleanPreference(activity, Prefs.ASKED_FOR_NOTIFICATION_PERMISSION, true);
            Permissions.with(activity)
                .request(Manifest.permission.POST_NOTIFICATIONS)
                .ifNecessary()
                .onAllGranted(
                    () -> {
                      onPostNotificationsGranted();
                    })
                .onAnyDenied(
                    () -> {
                      final DcContext dcContext = DcHelper.getContext(activity);
                      DcMsg msg = new DcMsg(dcContext, DcMsg.DC_MSG_TEXT);
                      msg.setText(
                          "\uD83D\uDC49 "
                              + activity.getString(R.string.notifications_disabled)
                              + " \uD83D\uDC48\n\n"
                              + activity.getString(
                                  R.string.perm_explain_access_to_notifications_denied));
                      dcContext.addDeviceMsg("android.notifications-disabled", msg);
                    })
                .execute();
          } else if (PermissionChecker.checkSelfPermission(
                  activity, Manifest.permission.POST_NOTIFICATIONS)
              == PermissionChecker.PERMISSION_GRANTED) {
            onPostNotificationsGranted();
          }
        } else {
          onPostNotificationsGranted();
        }
      }

      private void onPostNotificationsGranted() {
        UnifiedPushUtilsCallback.InitCallback initCallback =
            status -> {
              switch (status) {
                case NoPush:
                  DozeReminder.maybeAskDirectly(activity);
                  break;
                case PushInit:
                  // If reliable service is enabled while an UnifiedPush distributor is installed on
                  // the
                  // system, it disables UnifiedPush, and mayInitUnifiedPush always calls this
                  // callback
                  // with NoPush => we never enter this switch branch, and never
                  // reset reliable service in this case.
                  //
                  // But, if reliableService was set before UnifiedPush support, or when the user
                  // didn't
                  // have any UnifiedPush service installed, then UnifiedPush isn't disabled.
                  // So, if this callback is called with PushInit, it means the user now have a
                  // distributor on their system, and we need to reset reliableService to the
                  // default.
                  Prefs.resetReliableService(activity);
                  // This will wait for UnifiedPush to be registered
                  updateReminders(false);
                  // We ask for the permission to run in the background without restriction
                  // even if it shouldn't be needed:
                  // - The permission doesn't lead to battery drain by itself.
                  //   It's a protection to avoid some unwanted app to abuse some features
                  //   that can lead to battery drain.
                  // - It is mainly useful to be allowed to start a foreground service from the bg
                  // - UnifiedPush already raise to the foreground the receiving app
                  //   to allow it to start a foreground service without the permission
                  //   but Conversations (and fork) doesn't implement it yet, but it's planned.
                  DozeReminder.maybeAskDirectly(activity);
                  break;
                case HasPush:
                  // Do nothing
                  break;
              }
            };

        if (initialRun) UnifiedPushUtils.mayInitUnifiedPush(activity, initCallback);
      }
    }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, activity);
  }

  private final Object loadChatlistLock = new Object();
  private boolean inLoadChatlist;
  private boolean needsAnotherLoad;

  public void loadChatlistAsync() {
    synchronized (loadChatlistLock) {
      if (inLoadChatlist) {
        Log.i(TAG, "chatlist loading debounced");
        needsAnotherLoad = true;
        return;
      }
      inLoadChatlist = true;
    }

    Util.runOnAnyBackgroundThread(
        () -> {
          while (true) {
            Log.i(TAG, "executing debounced chatlist loading");
            loadChatlist();

            synchronized (loadChatlistLock) {
              if (!needsAnotherLoad) {
                inLoadChatlist = false;
                return;
              }
              needsAnotherLoad = false;
            }

            Util.sleep(100);
          }
        });
  }

  private void loadChatlist() {
    int listflags = 0;
    if (archive) {
      listflags |= DcContext.DC_GCL_ARCHIVED_ONLY;
    } else if (ShareUtil.isRelayingMessageContent(getActivity())) {
      listflags |= DcContext.DC_GCL_FOR_FORWARDING;
    } else {
      listflags |= DcContext.DC_GCL_ADD_ALLDONE_HINT;
    }

    Context context = getContext();
    if (context == null) {
      // can't load chat list at this time, see:
      // https://github.com/deltachat/deltachat-android/issues/2012
      Log.w(TAG, "Ignoring call to loadChatlist()");
      return;
    }
    long startMs = System.currentTimeMillis();
    DcChatlist chatlist = DcHelper.getContext(context).getChatlist(listflags, null, 0);
    Log.i(TAG, "⏰ getChatlist(): " + (System.currentTimeMillis() - startMs) + "ms");

    Util.runOnMain(
        () -> {
          if (chatlist.getCnt() <= 0) {
            list.setVisibility(View.INVISIBLE);
            emptyState.setVisibility(View.VISIBLE);
            emptySearch.setVisibility(View.INVISIBLE);
            fab.startPulse(3 * 1000);
          } else {
            list.setVisibility(View.VISIBLE);
            emptyState.setVisibility(View.GONE);
            emptySearch.setVisibility(View.INVISIBLE);
            fab.stopPulse();
          }

          ((ConversationListAdapter) list.getAdapter()).changeData(chatlist);

          if (resetScrollPosition) {
            list.scrollToPosition(0);
            resetScrollPosition = false;
          }
        });
  }

  @Override
  protected boolean offerToArchive() {
    return !archive;
  }

  @Override
  protected void setFabVisibility(boolean isActionMode) {
    fab.setVisibility((isActionMode || !archive) ? View.VISIBLE : View.GONE);
  }

  @Override
  public void onItemClick(ConversationListItem item) {
    onItemClick(item.getChatId());
  }

  @Override
  public void onItemLongClick(ConversationListItem item) {
    onItemLongClick(item.getChatId());
  }

  @Override
  public void onSwitchToArchive() {
    ((ConversationSelectedListener) requireActivity()).onSwitchToArchive();
  }

  @Override
  public void handleEvent(@NonNull DcEvent event) {
    Activity activity = getActivity();
    if (activity == null) {
      Log.w(TAG, "Tried to handle DcEvent but the activity has been lost.");
      return;
    }
    final int accId = event.getAccountId();
    if (event.getId() == DcContext.DC_EVENT_CHAT_DELETED) {
      DcHelper.getNotificationCenter(activity).removeNotifications(accId, event.getData1Int());
    } else if (accId != DcHelper.getContext(activity).getAccountId()) {
      if (activity instanceof ConversationListActivity) {
        ((ConversationListActivity) activity).refreshUnreadIndicator();
      }

    } else if (event.getId() == DcContext.DC_EVENT_CONNECTIVITY_CHANGED) {
      if (activity instanceof ConversationListActivity) {
        ((ConversationListActivity) activity).refreshTitle();
      }

    } else if (event.getId() == DcContext.DC_EVENT_SELFAVATAR_CHANGED) {
      if (activity instanceof ConversationListActivity) {
        ((ConversationListActivity) activity).refreshAvatar();
      }

    } else {
      loadChatlistAsync();
    }
  }

  public void resetScrollPosition() {
    resetScrollPosition = true;
  }
}
