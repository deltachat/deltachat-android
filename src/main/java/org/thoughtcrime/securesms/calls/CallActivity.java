package org.thoughtcrime.securesms.calls;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.util.Rational;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.telecom.CallEndpointCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import java.util.ArrayList;
import java.util.List;
import org.thoughtcrime.securesms.BuildConfig;
import org.thoughtcrime.securesms.EglUtils;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.permissions.LocalNetworkPermission;
import org.thoughtcrime.securesms.util.AccessibilityUtil;
import org.thoughtcrime.securesms.util.Prefs;
import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoTrack;

/** Full-screen call activity for VoIP calls */
@RequiresApi(api = Build.VERSION_CODES.O)
public class CallActivity extends AppCompatActivity {

  private static final String TAG = "CallActivity";
  private static final int MIC_PERMISSION_REQUEST_CODE = 1001;
  private static final int CAMERA_PERMISSION_REQUEST_CODE = 1002;
  private static final int CAMERA_MID_CALL_PERMISSION_REQUEST_CODE = 1003;
  private static final int LOCAL_NETWORK_PERMISSION_REQUEST_CODE = 1004;
  private static final String STATE_LOCAL_VIDEO_POSITION_X = "local_video_position_x";
  private static final String STATE_LOCAL_VIDEO_POSITION_Y = "local_video_position_y";
  private static final String STATE_LOCAL_VIDEO_SWAPPED = "local_video_swapped";
  private static final String STATE_CALL_OVERLAY_VISIBLE = "call_overlay_visible";
  private static final int CALL_OVERLAY_ANIMATION_DURATION_MS = 400;

  public static final String ACTION_ANSWER_CALL = BuildConfig.APPLICATION_ID + ".ANSWER_CALL";
  public static final String ACTION_DECLINE_CALL = BuildConfig.APPLICATION_ID + ".DECLINE_CALL";
  public static final String ACTION_HANGUP_CALL = BuildConfig.APPLICATION_ID + ".HANGUP_CALL";
  public static final String ACTION_CALL_BACK = BuildConfig.APPLICATION_ID + ".CALL_BACK";
  public static final String EXTRA_STARTS_WITH_VIDEO = "starts_with_video";

  // Views

  private CallViewModel viewModel;

  private SurfaceViewRenderer localVideoView;
  private SurfaceViewRenderer remoteVideoView;

  // Status and info
  private TextView statusText;
  private TextView displayNameText;
  private View incomingCallPrompt;

  private View callerIconContainer;
  private ImageView callerIconView;
  private ImageView remoteAvatarView;

  private MaterialButtonToggleGroup answerModeSelector;

  // Layouts and elements
  private ConstraintLayout topBar;
  private LinearLayout bottomLayoutContainer;
  private CardView localVideoContainer;

  // Translation of the local video preview, kept across PiP, background and activity recreation.
  private float localVideoPositionX;
  private float localVideoPositionY;
  private int localVideoMargin;
  private boolean localVideoSwapped;
  private Insets systemBarInsets = Insets.NONE;

  private ImageButton backButton;
  private ImageButton endCallButton;
  private MaterialButton answerButton;
  private MaterialButton declineButton;
  private ImageButton muteButton;
  private ImageButton videoButton;
  private ImageButton speakerButton;
  private ImageButton switchCameraButton;

  private final MediatorLiveData<Boolean> videoConfigChanged = new MediatorLiveData<>();

  // Misc

  private PowerManager.WakeLock proximityWakeLock;

  // States
  private boolean awaitingPermissionResult = false;
  private boolean pausedWhileAwaitingPermission = false;
  private boolean intentHandled = false;
  private boolean doNotAutoFinish = false;
  private boolean localNetworkAsked = false;
  private boolean callOverlayVisible = true;
  private int callOverlayAnimationId;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    // Destructive actions need nothing
    String action = getIntent() != null ? getIntent().getAction() : null;
    if (ACTION_DECLINE_CALL.equals(action) || ACTION_HANGUP_CALL.equals(action)) {
      Log.d(TAG, "Handling " + action + " action from notification");
      CallCoordinator.getInstance(getApplication()).endCall(false);
      finish();
      return;
    }

    setContentView(R.layout.activity_call);

    if (savedInstanceState != null) {
      localVideoPositionX = savedInstanceState.getFloat(STATE_LOCAL_VIDEO_POSITION_X);
      localVideoPositionY = savedInstanceState.getFloat(STATE_LOCAL_VIDEO_POSITION_Y);
      localVideoSwapped = savedInstanceState.getBoolean(STATE_LOCAL_VIDEO_SWAPPED);
      callOverlayVisible = savedInstanceState.getBoolean(STATE_CALL_OVERLAY_VISIBLE, true);
    }

    setupWindowFlags();

    setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);

    initializeViews();

    setupInsets();

    initializeProximityWakeLock();

    // PiP listener
    addOnPictureInPictureModeChangedListener(
        pipModeInfo -> {
          resetCallOverlayAnimation();
          boolean isInPipMode = pipModeInfo.isInPictureInPictureMode();

          if (isInPipMode) {
            topBar.setVisibility(View.GONE);
            bottomLayoutContainer.setVisibility(View.GONE);
            incomingCallPrompt.setVisibility(View.GONE);
          } else {
            topBar.setVisibility(View.VISIBLE);
            bottomLayoutContainer.setVisibility(View.VISIBLE);
            if (viewModel != null) {
              CallViewModel.CallState state = viewModel.getCallState().getValue();
              if (state != null) {
                updateUIForState(state);
              }
            }
          }

          layoutVideos();
          updateProximityWakeLock();
        });

    initializeViewModel();

    // Intent handling needs permissions
    if (!hasMicrophonePermission()) {
      awaitingPermissionResult = true;
      ActivityCompat.requestPermissions(
          this, new String[] {Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION_REQUEST_CODE);
      return;
    }

    if (shouldRequestCameraPermission()) {
      awaitingPermissionResult = true;
      ActivityCompat.requestPermissions(
          this, new String[] {Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST_CODE);
      return;
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
        && maybeAskLocalNetworkPermission()) {
      return;
    }

    handleIntents(getIntent());
    intentHandled = true;
  }

  private void handleIntents(Intent intent) {
    if (intent == null) {
      return;
    }

    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());

    String action = intent.getAction();
    Log.d(TAG, "handleIntents: action=" + action);

    if (ACTION_DECLINE_CALL.equals(action) || ACTION_HANGUP_CALL.equals(action)) {
      Log.d(TAG, "Handling " + action + " action");
      if (viewModel != null) {
        viewModel.endCall();
      } else {
        coordinator.endCall(false);
      }
      finish();
      return;
    }

    if (viewModel == null) {
      return;
    }

    if (!coordinator.hasActiveCall()) {
      Log.e(TAG, "No active call exists, cannot proceed");
      finish();
      return;
    }

    if (ACTION_ANSWER_CALL.equals(action)) {
      Log.d(TAG, "Handling ANSWER_CALL action from notification");
      viewModel.handleNotificationAnswer();
      return;
    }

    if (coordinator.hasOngoingCall()) {
      Log.d(TAG, "Resuming existing call");
    } else if (!coordinator.isIncomingCall()) {
      Log.d(TAG, "Starting outgoing call");
      coordinator.ensureServiceStarted();
      viewModel.startOutgoingCallWhenReady();
    } else if (coordinator.isAnswerInProgress()) {
      if (!hasMicrophonePermission()) {
        Log.d(TAG, "Headset answered but mic permission missing");
        awaitingPermissionResult = true;
        ActivityCompat.requestPermissions(
            this, new String[] {Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION_REQUEST_CODE);
        return;
      }
      Log.d(TAG, "Completing answer after permission grant");
      coordinator.answerAfterPermissions();
    }
  }

  private void setupInsets() {
    View rootView = findViewById(R.id.call_root_view);

    int topBarPaddingLeft = topBar.getPaddingLeft();
    int topBarPaddingTop = topBar.getPaddingTop();
    int topBarPaddingRight = topBar.getPaddingRight();
    int topBarPaddingBottom = topBar.getPaddingBottom();

    int controlsPaddingLeft = bottomLayoutContainer.getPaddingLeft();
    int controlsPaddingTop = bottomLayoutContainer.getPaddingTop();
    int controlsPaddingRight = bottomLayoutContainer.getPaddingRight();
    int controlsPaddingBottom = bottomLayoutContainer.getPaddingBottom();

    int promptPaddingLeft = incomingCallPrompt.getPaddingLeft();
    int promptPaddingTop = incomingCallPrompt.getPaddingTop();
    int promptPaddingRight = incomingCallPrompt.getPaddingRight();
    int promptPaddingBottom = incomingCallPrompt.getPaddingBottom();

    ViewCompat.setOnApplyWindowInsetsListener(
        rootView,
        (v, windowInsets) -> {
          systemBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());

          v.setPadding(0, 0, 0, 0);
          topBar.setPadding(
              topBarPaddingLeft + systemBarInsets.left,
              topBarPaddingTop + systemBarInsets.top,
              topBarPaddingRight + systemBarInsets.right,
              topBarPaddingBottom);
          bottomLayoutContainer.setPadding(
              controlsPaddingLeft + systemBarInsets.left,
              controlsPaddingTop,
              controlsPaddingRight + systemBarInsets.right,
              controlsPaddingBottom + systemBarInsets.bottom);
          incomingCallPrompt.setPadding(
              promptPaddingLeft + systemBarInsets.left,
              promptPaddingTop,
              promptPaddingRight + systemBarInsets.right,
              promptPaddingBottom + systemBarInsets.bottom);

          return windowInsets;
        });
  }

  private void setupWindowFlags() {
    WindowCompat.enableEdgeToEdge(getWindow());

    // Show when locked
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true);
      setTurnScreenOn(true);

      KeyguardManager keyguardManager =
          (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
      if (keyguardManager != null) {
        keyguardManager.requestDismissKeyguard(this, null);
      }
    } else {
      getWindow()
          .addFlags(
              WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                  | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                  | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
    }

    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    // Control status bar icon colors
    WindowInsetsControllerCompat controller =
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
    controller.setAppearanceLightStatusBars(false);
    controller.setAppearanceLightNavigationBars(false);
  }

  private void initializeProximityWakeLock() {
    PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);

    if (powerManager == null) {
      Log.w(TAG, "PowerManager not available");
      return;
    }

    if (powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
      proximityWakeLock =
          powerManager.newWakeLock(
              PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "DeltaChat:ProximityLock");
      proximityWakeLock.setReferenceCounted(false);
      Log.d(TAG, "Proximity wake lock initialized");
    } else {
      Log.w(TAG, "Proximity wake lock not supported on this device");
    }
  }

  private void initializeViews() {
    topBar = findViewById(R.id.top_bar);
    bottomLayoutContainer = findViewById(R.id.call_controls_layout);
    localVideoContainer = findViewById(R.id.local_video_container);
    localVideoMargin = getResources().getDimensionPixelSize(R.dimen.call_local_video_margin);

    localVideoView = findViewById(R.id.local_video_view);
    remoteVideoView = findViewById(R.id.remote_video_view);

    statusText = findViewById(R.id.status_text);
    displayNameText = findViewById(R.id.display_name_text);
    incomingCallPrompt = findViewById(R.id.incoming_call_prompt);

    callerIconContainer = findViewById(R.id.caller_icon_container);
    callerIconView = findViewById(R.id.caller_icon);
    remoteAvatarView = findViewById(R.id.remote_avatar_view);

    answerModeSelector = findViewById(R.id.answer_mode_selector);

    backButton = findViewById(R.id.back_button);
    endCallButton = findViewById(R.id.end_call_button);
    answerButton = findViewById(R.id.answer_button);
    declineButton = findViewById(R.id.decline_button);
    muteButton = findViewById(R.id.mute_button);
    videoButton = findViewById(R.id.video_button);
    speakerButton = findViewById(R.id.speaker_button);
    switchCameraButton = findViewById(R.id.switch_camera_button);

    initializeVideoRenderers();
    setupButtonListeners();
    setupAccessibility();
    setupLocalVideoInteraction();
    setupMainAreaTap();
  }

  private void initializeVideoRenderers() {
    // Local video preview (the small one)
    localVideoView.init(EglUtils.getEglBase().getEglBaseContext(), null);
    localVideoView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
    localVideoView.setZOrderMediaOverlay(true);
    localVideoView.setEnableHardwareScaler(true);

    // Remote video (full screen one)
    remoteVideoView.init(EglUtils.getEglBase().getEglBaseContext(), null);
    remoteVideoView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
    remoteVideoView.setEnableHardwareScaler(true);

    Log.d(TAG, "Video renderers initialized");
  }

  private void setupButtonListeners() {
    backButton.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

    answerButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            viewModel.answerCall();
          }
        });

    declineButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            viewModel.endCall();
          }
          finish();
        });

    endCallButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            viewModel.endCall();
          }
          finish();
        });

    muteButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            viewModel.toggleAudio();
          }
        });

    videoButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            Boolean currentEnabled = viewModel.getVideoEnabled().getValue();
            boolean needToEnable = currentEnabled == null || !currentEnabled;

            if (needToEnable && !hasCameraPermission()) {
              awaitingPermissionResult = true;
              ActivityCompat.requestPermissions(
                  this,
                  new String[] {Manifest.permission.CAMERA},
                  CAMERA_MID_CALL_PERMISSION_REQUEST_CODE);
              return;
            }

            viewModel.toggleVideo();
          }
        });

    speakerButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            showAudioDevicePicker();
          }
        });

    switchCameraButton.setOnClickListener(
        v -> {
          if (viewModel != null) {
            viewModel.switchCamera();
          }
        });

    getOnBackPressedDispatcher()
        .addCallback(
            this,
            new OnBackPressedCallback(true) {
              @Override
              public void handleOnBackPressed() {
                CallViewModel.CallState state = viewModel.getCallState().getValue();

                if (isDeviceLocked() || state == null) {
                  finish();
                  return;
                }

                switch (state) {
                  case RINGING:
                  case CONNECTING:
                  case CONNECTED:
                  case RECONNECTING:
                    minimizeCall();
                    break;

                  case INITIALIZING:
                  case PROMPTING_USER_ACCEPT:
                  case ENDED:
                  case ANSWERED_ELSEWHERE:
                  case ERROR:
                  default:
                    finish();
                    break;
                }
              }
            });
  }

  private void setupAccessibility() {
    muteButton.setContentDescription(getString(R.string.microphone));
    videoButton.setContentDescription(getString(R.string.camera));
    switchCameraButton.setContentDescription(getString(R.string.switch_camera));
    speakerButton.setContentDescription(getString(R.string.audio_output));
  }

  /** Handles dragging the local video preview and tapping it to swap the video sources. */
  @SuppressLint("ClickableViewAccessibility")
  private void setupLocalVideoInteraction() {
    View rootView = findViewById(R.id.call_root_view);
    rootView.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
            applyLocalVideoPosition(false));

    int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
    localVideoContainer.setOnTouchListener(
        new View.OnTouchListener() {
          private float downRawX;
          private float downRawY;
          private float startTranslationX;
          private float startTranslationY;
          private boolean dragging;

          @Override
          public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startTranslationX = v.getTranslationX();
                startTranslationY = v.getTranslationY();
                dragging = false;
                return true;

              case MotionEvent.ACTION_MOVE:
                if (!dragging) {
                  float dx = event.getRawX() - downRawX;
                  float dy = event.getRawY() - downRawY;
                  if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                    dragging = true;
                  }
                }
                if (dragging) {
                  localVideoPositionX = startTranslationX + event.getRawX() - downRawX;
                  localVideoPositionY = startTranslationY + event.getRawY() - downRawY;
                  applyLocalVideoPosition(true);
                }
                return true;

              case MotionEvent.ACTION_UP:
                if (!dragging) {
                  toggleLocalVideoSource();
                }
                dragging = false;
                return true;

              case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;

              default:
                return false;
            }
          }
        });
  }

  /** Toggles the call header and controls when the main call area is tapped. */
  @SuppressLint("ClickableViewAccessibility")
  private void setupMainAreaTap() {
    View rootView = findViewById(R.id.call_root_view);
    int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

    rootView.setOnTouchListener(
        new View.OnTouchListener() {
          private float downX;
          private float downY;
          private boolean tapCandidate;

          @Override
          public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                tapCandidate =
                    !isPointInCallOverlay(downX, downY) && canToggleCallOverlay();
                return tapCandidate;

              case MotionEvent.ACTION_MOVE:
                if (tapCandidate) {
                  float dx = event.getX() - downX;
                  float dy = event.getY() - downY;
                  if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                    tapCandidate = false;
                  }
                }
                return tapCandidate;

              case MotionEvent.ACTION_UP:
                if (tapCandidate) {
                  tapCandidate = false;
                  toggleCallOverlay();
                  return true;
                }
                return false;

              case MotionEvent.ACTION_CANCEL:
                tapCandidate = false;
                return false;

              default:
                return tapCandidate;
            }
          }
        });
  }

  private void toggleCallOverlay() {
    if (!canToggleCallOverlay()) return;

    callOverlayVisible = !callOverlayVisible;
    updateCallOverlayVisibility(viewModel.getCallState().getValue(), true);
    if (callOverlayVisible) {
      // Move the preview out of the header/controls area and commit that position.
      applyLocalVideoPosition(true);
    }
  }

  private boolean canToggleCallOverlay() {
    if (viewModel == null || isInPictureInPictureMode()) return false;

    return isCallOverlayAvailable(viewModel.getCallState().getValue());
  }

  private boolean isCallOverlayAvailable(CallViewModel.CallState state) {
    return state == CallViewModel.CallState.RINGING
        || state == CallViewModel.CallState.CONNECTING
        || state == CallViewModel.CallState.CONNECTED
        || state == CallViewModel.CallState.RECONNECTING;
  }

  private boolean isPointInCallOverlay(float x, float y) {
    return isPointInView(topBar, x, y) || isPointInView(bottomLayoutContainer, x, y);
  }

  private boolean isPointInView(View view, float x, float y) {
    return view.getVisibility() == View.VISIBLE
        && x >= view.getLeft()
        && x < view.getRight()
        && y >= view.getTop()
        && y < view.getBottom();
  }

  /**
   * Shows the preview at its saved position, clamped to the area available in the current layout.
   * Window resizes while minimizing must not overwrite the position the user chose, so the saved
   * position is only replaced when a drag or a restored call overlay requires it.
   */
  private void applyLocalVideoPosition(boolean commitPosition) {
    if (localVideoContainer.getVisibility() != View.VISIBLE || isInPictureInPictureMode()) {
      return;
    }

    View parent = (View) localVideoContainer.getParent();
    if (parent == null) return;

    int cardWidth = localVideoContainer.getWidth();
    int cardHeight = localVideoContainer.getHeight();
    if (parent.getWidth() == 0 || parent.getHeight() == 0 || cardWidth == 0 || cardHeight == 0) {
      return;
    }

    int minX = parent.getPaddingLeft() + systemBarInsets.left + localVideoMargin;
    int maxX =
        Math.max(
            minX,
            parent.getWidth()
                - parent.getPaddingRight()
                - systemBarInsets.right
                - localVideoMargin
                - cardWidth);

    // Stay clear of the system bars, and of the call overlay while it is visible.
    int minY = parent.getPaddingTop() + systemBarInsets.top + localVideoMargin;
    if (topBar.getVisibility() == View.VISIBLE) {
      minY = Math.max(minY, topBar.getBottom() + localVideoMargin);
    }
    int maxY =
        parent.getHeight()
            - parent.getPaddingBottom()
            - systemBarInsets.bottom
            - localVideoMargin
            - cardHeight;
    if (bottomLayoutContainer.getVisibility() == View.VISIBLE) {
      maxY = Math.min(maxY, bottomLayoutContainer.getTop() - localVideoMargin - cardHeight);
    }
    maxY = Math.max(minY, maxY);

    float minTranslationX = minX - localVideoContainer.getLeft();
    float maxTranslationX = maxX - localVideoContainer.getLeft();
    float minTranslationY = minY - localVideoContainer.getTop();
    float maxTranslationY = maxY - localVideoContainer.getTop();

    float translationX = Math.max(minTranslationX, Math.min(maxTranslationX, localVideoPositionX));
    float translationY = Math.max(minTranslationY, Math.min(maxTranslationY, localVideoPositionY));

    if (commitPosition) {
      localVideoPositionX = translationX;
      localVideoPositionY = translationY;
    }

    localVideoContainer.setTranslationX(translationX);
    localVideoContainer.setTranslationY(translationY);
  }

  private void toggleLocalVideoSource() {
    if (isInPictureInPictureMode() || !canSwapVideoSources()) {
      return;
    }

    localVideoSwapped = !localVideoSwapped;
    layoutVideos();
  }

  private boolean canSwapVideoSources() {
    if (viewModel == null) return false;

    CallViewModel.CallState state = viewModel.getCallState().getValue();
    return (state == CallViewModel.CallState.CONNECTED
            || state == CallViewModel.CallState.RECONNECTING)
        && viewModel.getLocalVideoTrack().getValue() != null
        && Boolean.TRUE.equals(viewModel.getVideoEnabled().getValue())
        && viewModel.getRemoteVideoTrack().getValue() != null
        && Boolean.TRUE.equals(viewModel.getRemoteVideoEnabled().getValue());
  }

  private void initializeViewModel() {
    viewModel = new ViewModelProvider(this).get(CallViewModel.class);

    observeViewModel();

    viewModel.initialize();

    Log.d(TAG, "CallViewModel initialized");
  }

  private void observeViewModel() {
    // Call state
    viewModel.getCallState().observe(this, this::updateUIForState);

    // Display info
    viewModel
        .getDisplayName()
        .observe(
            this,
            name -> {
              if (name != null) {
                displayNameText.setText(name);
              } else {
                displayNameText.setText(R.string.unknown);
              }
            });

    viewModel
        .getDisplayIcon()
        .observe(
            this,
            icon -> {
              if (callerIconView != null) {
                if (icon != null) {
                  callerIconView.setImageIcon(icon);
                } else {
                  callerIconView.setImageResource(R.drawable.ic_person);
                }
              }

              if (remoteAvatarView != null) {
                if (icon != null) {
                  remoteAvatarView.setImageIcon(icon);
                } else {
                  remoteAvatarView.setImageResource(R.drawable.ic_person);
                }
              }
            });

    // Audio/video state
    viewModel
        .getAudioEnabled()
        .observe(
            this,
            enabled -> {
              muteButton.setImageResource(enabled ? R.drawable.ic_mic_on : R.drawable.ic_mic_off);

              ViewCompat.setStateDescription(
                  muteButton, getString(enabled ? R.string.on : R.string.off));
            });

    viewModel
        .getVideoEnabled()
        .observe(
            this,
            enabled -> {
              videoButton.setImageResource(
                  enabled ? R.drawable.ic_videocam_on : R.drawable.ic_videocam_off);

              ViewCompat.setStateDescription(
                  videoButton, getString(enabled ? R.string.on : R.string.off));
            });

    viewModel
        .getIsFrontCamera()
        .observe(
            this,
            isFront -> {
              ViewCompat.setStateDescription(
                  switchCameraButton,
                  getString(isFront ? R.string.front_camera : R.string.back_camera));
            });

    viewModel
        .getCurrentAudioEndpoint()
        .observe(
            this,
            endpoint -> {
              updateSpeakerButton(endpoint);
              updateProximityWakeLock();

              ViewCompat.setStateDescription(
                  speakerButton, endpoint != null ? endpoint.getName() : null);
            });

    viewModel
        .getAvailableAudioEndpoints()
        .observe(
            this,
            endpoints -> {
              // Need observe to trigger flow emit
              Log.d(
                  TAG,
                  "Available endpoints updated, count: "
                      + (endpoints != null ? endpoints.size() : 0));
            });

    // Errors
    viewModel
        .getErrorMessage()
        .observe(
            this,
            error -> {
              if (error != null && !error.isEmpty()) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show();
              }
            });

    // Relay usage
    viewModel
        .getIsRelayUsed()
        .observe(
            this,
            isRelayUsed -> {
              if (isRelayUsed != null) {
                Log.d(TAG, "TURN relay is " + (isRelayUsed ? "being used" : "NOT being used"));
              }
            });

    // Set up LiveData sources
    videoConfigChanged.addSource(viewModel.getCallState(), v -> videoConfigChanged.setValue(true));
    videoConfigChanged.addSource(
        viewModel.getLocalVideoTrack(), v -> videoConfigChanged.setValue(true));
    videoConfigChanged.addSource(
        viewModel.getRemoteVideoTrack(), v -> videoConfigChanged.setValue(true));
    videoConfigChanged.addSource(
        viewModel.getVideoEnabled(), v -> videoConfigChanged.setValue(true));
    videoConfigChanged.addSource(
        viewModel.getRemoteVideoEnabled(), v -> videoConfigChanged.setValue(true));
    videoConfigChanged.addSource(
        viewModel.getIsFrontCamera(), v -> videoConfigChanged.setValue(true));

    // Video layout
    videoConfigChanged.observe(
        this,
        changed -> {
          if (!isFinishing() && !isDestroyed()) {
            layoutVideos();
          }
        });
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleIntents(intent);
    Log.d(TAG, "onNewIntent called - activity reused");
  }

  private void updateUIForState(CallViewModel.CallState state) {
    Log.d(TAG, "Call state: " + state);

    if (isInPictureInPictureMode()
        && state != CallViewModel.CallState.ENDED
        && state != CallViewModel.CallState.ERROR) {
      return;
    }

    switch (state) {
      case INITIALIZING:
        statusText.setText(R.string.call_initializing);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);
        break;

      case PROMPTING_USER_ACCEPT:
        statusText.setText(R.string.call_incoming);
        incomingCallPrompt.setVisibility(View.VISIBLE);
        callerIconContainer.setVisibility(View.VISIBLE);
        answerModeSelector.setVisibility(View.VISIBLE);
        initializeAnswerModeSelector();
        break;

      case RINGING:
        statusText.setText(R.string.call_ringing);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);
        break;

      case CONNECTING:
        statusText.setText(R.string.connectivity_connecting);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);
        break;

      case CONNECTED:
        statusText.setText(R.string.connectivity_connected);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);
        break;

      case RECONNECTING:
        statusText.setText(R.string.call_reconnecting);
        break;

      case ANSWERED_ELSEWHERE:
        statusText.setText(R.string.call_answered_elsewhere);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);

        new Handler(Looper.getMainLooper())
            .postDelayed(
                () -> {
                  if (!isFinishing() && !doNotAutoFinish) {
                    finish();
                  }
                },
                1500);
        break;

      case ENDED:
        statusText.setText(R.string.call_ended);
        if (!doNotAutoFinish) {
          finish();
        }
        break;

      case ERROR:
        statusText.setText(R.string.call_failed);
        incomingCallPrompt.setVisibility(View.GONE);
        callerIconContainer.setVisibility(View.GONE);
        answerModeSelector.setVisibility(View.GONE);

        new Handler(Looper.getMainLooper())
            .postDelayed(
                () -> {
                  if (!isFinishing() && !doNotAutoFinish) {
                    finish();
                  }
                },
                2500);
        break;
    }

    updateCallOverlayVisibility(state);
    updateProximityWakeLock();
  }

  private void updateCallOverlayVisibility(CallViewModel.CallState state) {
    updateCallOverlayVisibility(state, false);
  }

  private void updateCallOverlayVisibility(CallViewModel.CallState state, boolean animate) {
    if (isInPictureInPictureMode()) return;

    boolean showTopBar = callOverlayVisible;
    boolean showControls = callOverlayVisible && isCallOverlayAvailable(state);

    if (!animate || AccessibilityUtil.areAnimationsDisabled(this)) {
      resetCallOverlayAnimation();
      topBar.setVisibility(showTopBar ? View.VISIBLE : View.INVISIBLE);
      bottomLayoutContainer.setVisibility(
          showControls ? View.VISIBLE : (showTopBar ? View.GONE : View.INVISIBLE));
      return;
    }

    if (showTopBar) {
      showCallOverlay(showControls);
    } else {
      hideCallOverlay();
    }
  }

  private void showCallOverlay(boolean showControls) {
    callOverlayAnimationId++;
    topBar.animate().cancel();
    bottomLayoutContainer.animate().cancel();

    animateCallOverlayIn(topBar, -topBar.getHeight());
    if (showControls) {
      animateCallOverlayIn(bottomLayoutContainer, bottomLayoutContainer.getHeight());
    } else {
      bottomLayoutContainer.setAlpha(1f);
      bottomLayoutContainer.setTranslationY(0f);
      bottomLayoutContainer.setVisibility(View.GONE);
    }
  }

  private void animateCallOverlayIn(View view, float hiddenOffset) {
    if (view.getVisibility() != View.VISIBLE) {
      view.setAlpha(0f);
      view.setTranslationY(hiddenOffset);
      view.setVisibility(View.VISIBLE);
    }

    view.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(CALL_OVERLAY_ANIMATION_DURATION_MS)
        .setInterpolator(new FastOutSlowInInterpolator())
        .start();
  }

  private void hideCallOverlay() {
    callOverlayAnimationId++;
    int animationId = callOverlayAnimationId;
    topBar.animate().cancel();
    bottomLayoutContainer.animate().cancel();

    topBar
        .animate()
        .alpha(0f)
        .translationY(-topBar.getHeight())
        .setDuration(CALL_OVERLAY_ANIMATION_DURATION_MS)
        .setInterpolator(new FastOutSlowInInterpolator())
        .withEndAction(() -> finishHidingCallOverlay(animationId))
        .start();
    bottomLayoutContainer
        .animate()
        .alpha(0f)
        .translationY(bottomLayoutContainer.getHeight())
        .setDuration(CALL_OVERLAY_ANIMATION_DURATION_MS)
        .setInterpolator(new FastOutSlowInInterpolator())
        .start();
  }

  private void finishHidingCallOverlay(int animationId) {
    if (animationId != callOverlayAnimationId) return;

    topBar.setVisibility(View.INVISIBLE);
    bottomLayoutContainer.setVisibility(View.INVISIBLE);
    resetCallOverlayProperties();
  }

  private void resetCallOverlayAnimation() {
    callOverlayAnimationId++;
    topBar.animate().cancel();
    bottomLayoutContainer.animate().cancel();
    resetCallOverlayProperties();
  }

  private void resetCallOverlayProperties() {
    topBar.setAlpha(1f);
    topBar.setTranslationY(0f);
    bottomLayoutContainer.setAlpha(1f);
    bottomLayoutContainer.setTranslationY(0f);
  }

  private void updateSpeakerButton(CallEndpointCompat endpoint) {
    if (endpoint == null) {
      speakerButton.setImageResource(R.drawable.ic_volume_up);
      return;
    }

    int iconRes = CallUtil.getIconResByCallEndpoint(endpoint);

    speakerButton.setImageResource(iconRes);
    Log.d(TAG, "Speaker button updated for endpoint: " + endpoint.getName());
  }

  private void showAudioDevicePicker() {
    List<CallEndpointCompat> endpoints = viewModel.getAvailableAudioEndpoints().getValue();
    CallEndpointCompat currentEndpoint = viewModel.getCurrentAudioEndpoint().getValue();

    if (endpoints == null || endpoints.isEmpty()) {
      Log.w(TAG, "No audio endpoints available");
      Toast.makeText(this, "No audio devices available", Toast.LENGTH_SHORT).show();
      return;
    }

    // Create and show BottomSheetDialog
    AudioDevicePickerDialog dialog =
        new AudioDevicePickerDialog(
            this,
            endpoints,
            currentEndpoint,
            selectedEndpoint -> {
              viewModel.selectAudioDevice(selectedEndpoint);
            });

    dialog.show();
  }

  private void updateProximityWakeLock() {
    if (proximityWakeLock == null) {
      return;
    }

    boolean shouldHoldLock = shouldHoldLock();

    // Acquire or release based on conditions
    if (shouldHoldLock && !proximityWakeLock.isHeld()) {
      proximityWakeLock.acquire(10 * 60 * 1000L);
      Log.d(TAG, "Proximity wake lock acquired");
    } else if (!shouldHoldLock && proximityWakeLock.isHeld()) {
      // Prevent screen from turning on immediately if phone is still near face
      proximityWakeLock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY);
      Log.d(TAG, "Proximity wake lock released with wait flag");
    }
  }

  private boolean shouldHoldLock() {
    CallViewModel.CallState state = viewModel.getCallState().getValue();
    CallEndpointCompat endpoint = viewModel.getCurrentAudioEndpoint().getValue();

    return (state == CallViewModel.CallState.CONNECTED
            || state == CallViewModel.CallState.RINGING
            || state == CallViewModel.CallState.CONNECTING
            || state == CallViewModel.CallState.RECONNECTING)
        && endpoint != null
        && endpoint.getType() == CallEndpointCompat.TYPE_EARPIECE
        && !isInPictureInPictureMode();
  }

  private void initializeAnswerModeSelector() {
    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());

    // Set initial selection without triggering listener
    answerModeSelector.clearOnButtonCheckedListeners();
    answerModeSelector.check(
        coordinator.isStartsWithVideo() ? R.id.answer_video_button : R.id.answer_audio_only_button);

    // Set listener
    answerModeSelector.addOnButtonCheckedListener(
        (group, checkedId, isChecked) -> {
          if (isChecked && viewModel != null) {
            boolean startsWithVideo = (checkedId == R.id.answer_video_button);
            viewModel.setStartsWithVideo(startsWithVideo);
            viewModel.switchToEarpiece(!startsWithVideo);
            Log.d(TAG, "Answer mode changed to: " + (startsWithVideo ? "Video" : "Audio"));
          }
        });
  }

  private void layoutVideos() {
    if (isFinishing() || isDestroyed()) return;
    if (viewModel == null) return;

    CallViewModel.CallState state = viewModel.getCallState().getValue();
    if (state == CallViewModel.CallState.ENDED || state == CallViewModel.CallState.ERROR) return;

    detachAllTracks();

    Boolean videoEnabled = viewModel.getVideoEnabled().getValue();
    Boolean remoteVideoEnabled = viewModel.getRemoteVideoEnabled().getValue();
    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());
    VideoTrack localTrack = viewModel.getLocalVideoTrack().getValue();
    VideoTrack remoteTrack = viewModel.getRemoteVideoTrack().getValue();

    boolean isFront = Boolean.TRUE.equals(viewModel.getIsFrontCamera().getValue());
    boolean active =
        state == CallViewModel.CallState.CONNECTED || state == CallViewModel.CallState.RECONNECTING;
    boolean localVideoActive =
        active && localTrack != null && Boolean.TRUE.equals(videoEnabled);
    boolean remoteVideoActive =
        active && remoteTrack != null && Boolean.TRUE.equals(remoteVideoEnabled);

    boolean canSwap = localVideoActive && remoteVideoActive;
    if (localVideoSwapped && !canSwap) {
      localVideoSwapped = false;
    }
    boolean swapped = localVideoSwapped && !isInPictureInPictureMode();

    boolean showFullScreen = false;
    boolean showCorner = false;

    if (swapped) {
      // Swapped: self video full screen and remote participant in the preview.
      remoteVideoView.setMirror(isFront);
      localTrack.addSink(remoteVideoView);
      showFullScreen = true;

      localVideoView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
      localVideoView.setMirror(false);
      remoteTrack.addSink(localVideoView);
      showCorner = true;
    } else {
      if (remoteVideoActive) {
        remoteVideoView.setMirror(false);
        remoteTrack.addSink(remoteVideoView);
        showFullScreen = true;
      } else if (!coordinator.isIncomingCall()
          && (state == CallViewModel.CallState.RINGING
              || state == CallViewModel.CallState.CONNECTING)
          && localTrack != null
          && Boolean.TRUE.equals(videoEnabled)) {
        remoteVideoView.setMirror(isFront);
        localTrack.addSink(remoteVideoView);
        showFullScreen = true;
      }

      showCorner = localVideoActive && !isInPictureInPictureMode();
      if (showCorner) {
        localVideoView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        localVideoView.setMirror(isFront);
        localTrack.addSink(localVideoView);
      }
    }

    remoteVideoView.setVisibility(showFullScreen ? View.VISIBLE : View.GONE);

    localVideoContainer.setVisibility(showCorner ? View.VISIBLE : View.GONE);
    if (showCorner) {
      applyLocalVideoPosition(false);
    }

    boolean showAvatar =
        !showFullScreen
            && state != CallViewModel.CallState.PROMPTING_USER_ACCEPT
            && state != CallViewModel.CallState.INITIALIZING;

    remoteAvatarView.setVisibility(showAvatar ? View.VISIBLE : View.GONE);
  }

  private void detachAllTracks() {
    VideoTrack localTrack = viewModel.getLocalVideoTrack().getValue();
    VideoTrack remoteTrack = viewModel.getRemoteVideoTrack().getValue();

    // Clear all sinks first
    if (localTrack != null) {
      localTrack.removeSink(localVideoView);
      localTrack.removeSink(remoteVideoView);
    }
    if (remoteTrack != null) {
      remoteTrack.removeSink(localVideoView);
      remoteTrack.removeSink(remoteVideoView);
    }
  }

  // Permissions

  private boolean hasMicrophonePermission() {
    return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
        == PackageManager.PERMISSION_GRANTED;
  }

  private boolean hasCameraPermission() {
    return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
        == PackageManager.PERMISSION_GRANTED;
  }

  private boolean shouldRequestCameraPermission() {
    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());
    return coordinator.isStartsWithVideo() && !hasCameraPermission();
  }

  private void handleMicPermissionDenied() {
    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());

    if (coordinator.hasActiveCall() && !coordinator.hasOngoingCall()) {
      coordinator.endCall(false);
    }

    if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
      doNotAutoFinish = true;
      showPermissionSettingsDialog(
          getString(R.string.call_requires_mic_permission),
          () -> {
            doNotAutoFinish = false;
            if (!isFinishing()) finish();
          });
    } else {
      Toast.makeText(this, R.string.call_requires_mic_permission, Toast.LENGTH_LONG).show();
      finish();
    }
  }

  private void proceedAfterPermissions() {
    if (intentHandled) return;

    if (shouldRequestCameraPermission()) {
      awaitingPermissionResult = true;
      ActivityCompat.requestPermissions(
          this, new String[] {Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST_CODE);
      return;
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
        && maybeAskLocalNetworkPermission()) {
      return;
    }

    handleIntents(getIntent());
    intentHandled = true;
  }

  @RequiresApi(api = Build.VERSION_CODES.CINNAMON_BUN)
  private boolean maybeAskLocalNetworkPermission() {
    if (localNetworkAsked
        || LocalNetworkPermission.hasPermission(this)
        || Prefs.getBooleanPreference(this, Prefs.ASKED_FOR_LOCAL_NETWORK_PERMISSION, false)) {
      return false;
    }
    localNetworkAsked = true;
    Prefs.setBooleanPreference(this, Prefs.ASKED_FOR_LOCAL_NETWORK_PERMISSION, true);
    new AlertDialog.Builder(this)
        .setMessage(R.string.perm_explain_local_network_denied)
        .setPositiveButton(R.string.perm_continue, null)
        .setOnDismissListener(
            dialog -> {
              if (isFinishing() || isDestroyed()) return;
              awaitingPermissionResult = true;
              ActivityCompat.requestPermissions(
                  this,
                  new String[] {Manifest.permission.ACCESS_LOCAL_NETWORK},
                  LOCAL_NETWORK_PERMISSION_REQUEST_CODE);
            })
        .show();
    return true;
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);

    awaitingPermissionResult = false;
    pausedWhileAwaitingPermission = false;

    CallCoordinator coordinator = CallCoordinator.getInstance(getApplication());

    if (requestCode == CAMERA_MID_CALL_PERMISSION_REQUEST_CODE) {
      boolean cameraGranted =
          grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;

      if (cameraGranted && viewModel != null) {
        viewModel.toggleVideo();
      } else {
        if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
          showPermissionSettingsDialog(getString(R.string.call_requires_camera_permission), null);
        } else {
          Toast.makeText(this, R.string.call_requires_camera_permission, Toast.LENGTH_SHORT).show();
        }
      }
      return;
    }

    if (requestCode == LOCAL_NETWORK_PERMISSION_REQUEST_CODE) {
      proceedAfterPermissions();
      return;
    }

    if (requestCode == MIC_PERMISSION_REQUEST_CODE) {
      boolean micGranted =
          grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;

      if (!micGranted) {
        handleMicPermissionDenied();
        return;
      }

      if (coordinator.isAnswerInProgress()) {
        coordinator.answerAfterPermissions();
        return;
      }
    } else if (requestCode == CAMERA_PERMISSION_REQUEST_CODE) {
      boolean cameraGranted =
          grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;

      if (!cameraGranted) {
        Log.w(TAG, "Camera permission denied, switching to audio-only");
        if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
          Toast.makeText(
                  this,
                  "Camera permission permanently denied. Enable in app settings for video calls.",
                  Toast.LENGTH_LONG)
              .show();
        } else {
          Toast.makeText(
                  this, "Starting audio-only call (camera permission denied)", Toast.LENGTH_SHORT)
              .show();
        }
        coordinator.setStartsWithVideo(false);
      }
    }

    proceedAfterPermissions();
  }

  private void showPermissionSettingsDialog(String message, @Nullable Runnable onDismissAction) {
    if (isFinishing() || isDestroyed()) {
      if (onDismissAction != null) onDismissAction.run();
      return;
    }

    new AlertDialog.Builder(this)
        .setTitle("Permission Required")
        .setMessage(message)
        .setPositiveButton(
            "Open Settings",
            (dialog, which) -> {
              Intent intent =
                  new Intent(
                      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                      Uri.fromParts("package", getPackageName(), null));
              startActivity(intent);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .setOnDismissListener(
            dialog -> {
              if (onDismissAction != null) {
                onDismissAction.run();
              }
            })
        .show();
  }

  // Picture-in-Picture

  /** Minimizes the call to PiP when available, otherwise to the background. */
  private void minimizeCall() {
    if (isPictureInPictureAvailable() && enterPictureInPictureMode(createPipParams())) {
      return;
    }

    moveTaskToBack(true);
  }

  private boolean isPictureInPictureAvailable() {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
  }

  @Override
  public void onUserLeaveHint() {
    super.onUserLeaveHint();

    // Do not finish activity when a permission request is pending
    if (awaitingPermissionResult) {
      return;
    }

    // Enter PiP mode when user presses home button during active call
    if (viewModel != null) {
      CallViewModel.CallState state = viewModel.getCallState().getValue();

      if (state != null) {
        switch (state) {
          case RINGING:
          case CONNECTING:
          case CONNECTED:
          case RECONNECTING:
            enterPictureInPictureMode(createPipParams());
            break;

          case INITIALIZING:
          case PROMPTING_USER_ACCEPT:
            // Let's just ignore the hint in these cases, as it's most likely
            // unwanted, and caused issues on some setups.
            break;

          case ENDED:
          case ANSWERED_ELSEWHERE:
          case ERROR:
          default:
            finish();
            break;
        }
      }
    } else {
      Log.w(TAG, "No View Model exists");
    }
  }

  private PictureInPictureParams createPipParams() {
    Rational aspectRatio = new Rational(9, 16);
    PictureInPictureParams.Builder builder =
        new PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatio)
            .setActions(new ArrayList<>());

    // FIXME: PiP currently shows media controls.
    // Will fix later: to fix this, we may need changes to audio playback implementation.

    return builder.build();
  }

  // Helper

  private boolean isDeviceLocked() {
    KeyguardManager keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
    if (keyguardManager != null) {
      return keyguardManager.isKeyguardLocked();
    }
    return false;
  }

  // Cleanup

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);

    outState.putFloat(STATE_LOCAL_VIDEO_POSITION_X, localVideoPositionX);
    outState.putFloat(STATE_LOCAL_VIDEO_POSITION_Y, localVideoPositionY);
    outState.putBoolean(STATE_LOCAL_VIDEO_SWAPPED, localVideoSwapped);
    outState.putBoolean(STATE_CALL_OVERLAY_VISIBLE, callOverlayVisible);
  }

  @Override
  protected void onPause() {
    super.onPause();

    if (awaitingPermissionResult) {
      pausedWhileAwaitingPermission = true;
    }

    if (proximityWakeLock != null && proximityWakeLock.isHeld()) {
      proximityWakeLock.release();
      Log.d(TAG, "Proximity wake lock released in onPause");
    }
  }

  @Override
  protected void onResume() {
    super.onResume();

    // Fallback for Android 16 bug: onRequestPermissionsResult not called
    if (awaitingPermissionResult && pausedWhileAwaitingPermission) {
      Log.w(TAG, "Permission result callback not received, handling in onResume");

      awaitingPermissionResult = false;
      pausedWhileAwaitingPermission = false;

      if (!hasMicrophonePermission()) {
        handleMicPermissionDenied();
        return;
      }

      // Mic was granted without callback
      if (shouldRequestCameraPermission()) {
        awaitingPermissionResult = true;
        ActivityCompat.requestPermissions(
            this, new String[] {Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST_CODE);
        return;
      }

      proceedAfterPermissions();
    }

    CallCoordinator.getInstance(this).ensureServiceStartedFromForeground();
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();

    if (viewModel != null) {
      detachAllTracks();
    }

    // Release video renderers
    if (localVideoView != null) {
      localVideoView.release();
    }
    if (remoteVideoView != null) {
      remoteVideoView.release();
    }

    Log.d(TAG, "CallActivity destroyed");
  }
}
