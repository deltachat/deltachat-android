package org.thoughtcrime.securesms.calls;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;
import org.thoughtcrime.securesms.R;

/** Bar that keeps an active call visible while the user is in a chat or the chat list. */
public class OutgoingCallBar extends LinearLayout {

  private static final int NO_FILTER = Integer.MIN_VALUE;
  private static final long TICK_INTERVAL_MS = 1000L;

  private final TextView nameView;
  private final TextView durationView;
  private final Handler tickerHandler = new Handler(Looper.getMainLooper());
  private final Runnable durationTicker =
      new Runnable() {
        @Override
        public void run() {
          if (!ticking) return;
          updateDuration();
          tickerHandler.postDelayed(this, TICK_INTERVAL_MS);
        }
      };

  private CallCoordinator callCoordinator;
  private int filterAccountId = NO_FILTER;
  private int filterChatId = NO_FILTER;
  private boolean ticking;
  private boolean bound;

  public OutgoingCallBar(Context context) {
    this(context, null);
  }

  public OutgoingCallBar(Context context, @Nullable AttributeSet attrs) {
    this(context, attrs, 0);
  }

  public OutgoingCallBar(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);

    setOrientation(HORIZONTAL);
    setGravity(Gravity.CENTER_VERTICAL);
    setMinimumHeight(getResources().getDimensionPixelSize(R.dimen.outgoing_call_bar_min_height));
    int horizontalPadding =
        getResources().getDimensionPixelSize(R.dimen.outgoing_call_bar_horizontal_padding);
    setPadding(horizontalPadding, 0, horizontalPadding, 0);
    setBackgroundResource(R.color.calls_bar_background);
    setClickable(true);
    setFocusable(true);
    setVisibility(GONE);

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      TypedValue rippleAttr = new TypedValue();
      if (context
          .getTheme()
          .resolveAttribute(android.R.attr.selectableItemBackground, rippleAttr, true)) {
        setForeground(context.getDrawable(rippleAttr.resourceId));
      }
    }

    LayoutInflater.from(context).inflate(R.layout.outgoing_call_bar, this, true);
    nameView = findViewById(R.id.outgoing_call_bar_name);
    durationView = findViewById(R.id.outgoing_call_bar_duration);
    durationView.setText(android.text.format.DateUtils.formatElapsedTime(0));
  }

  public void bind(@NonNull LifecycleOwner owner) {
    bind(owner, NO_FILTER, NO_FILTER);
  }

  public void bind(@NonNull LifecycleOwner owner, int accountId, int chatId) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
    if (bound) {
      setChatFilter(accountId, chatId);
      return;
    }

    bound = true;
    filterAccountId = accountId;
    filterChatId = chatId;
    callCoordinator = CallCoordinator.getInstance(getContext());

    setOnClickListener(
        v -> {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
              && callCoordinator.hasActiveCall()) {
            CallUtil.openCallActivity(getContext());
          }
        });
    callCoordinator.getCallActive().observe(owner, active -> updateVisibility());
    callCoordinator
        .getDisplayName()
        .observe(owner, name -> nameView.setText(name != null ? name : ""));

    LifecycleEventObserver lifecycleObserver =
        (source, event) -> {
          if (event == Lifecycle.Event.ON_START) {
            updateVisibility();
          } else if (event == Lifecycle.Event.ON_STOP) {
            stopTicker();
          }
        };
    owner.getLifecycle().addObserver(lifecycleObserver);
  }

  public void setChatFilter(int accountId, int chatId) {
    if (filterAccountId == accountId && filterChatId == chatId) return;

    filterAccountId = accountId;
    filterChatId = chatId;
    if (bound) {
      updateVisibility();
    }
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (bound) {
      updateVisibility();
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    stopTicker();
    super.onDetachedFromWindow();
  }

  private void updateVisibility() {
    boolean show =
        bound
            && callCoordinator != null
            && Boolean.TRUE.equals(callCoordinator.getCallActive().getValue())
            && matchesFilter();

    setVisibility(show ? VISIBLE : GONE);
    if (show) {
      String name = callCoordinator.getDisplayName().getValue();
      nameView.setText(name != null ? name : "");
      startTicker();
    } else {
      stopTicker();
    }
  }

  private boolean matchesFilter() {
    if (filterAccountId == NO_FILTER && filterChatId == NO_FILTER) return true;

    return filterChatId >= 0
        && callCoordinator.getActiveCallAccountId() == filterAccountId
        && callCoordinator.getActiveCallChatId() == filterChatId;
  }

  private void startTicker() {
    if (ticking) {
      updateDuration();
      return;
    }

    ticking = true;
    updateDuration();
    tickerHandler.postDelayed(durationTicker, TICK_INTERVAL_MS);
  }

  private void stopTicker() {
    ticking = false;
    tickerHandler.removeCallbacks(durationTicker);
  }

  private void updateDuration() {
    long elapsedMillis = 0;
    if (callCoordinator != null) {
      long connectedAt = callCoordinator.getCallConnectedAtElapsedRealtime();
      if (connectedAt > 0) {
        elapsedMillis = Math.max(0, SystemClock.elapsedRealtime() - connectedAt);
      }
    }

    durationView.setText(android.text.format.DateUtils.formatElapsedTime(elapsedMillis / 1000));
  }
}
