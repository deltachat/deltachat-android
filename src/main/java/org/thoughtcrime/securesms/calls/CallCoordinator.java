package org.thoughtcrime.securesms.calls;

import static org.thoughtcrime.securesms.calls.CallUtil.getIconFromChat;
import static org.thoughtcrime.securesms.calls.CallUtil.getNameFromChat;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.telecom.DisconnectCause;
import android.text.TextUtils;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.telecom.CallAttributesCompat;
import androidx.core.telecom.CallControlResult;
import androidx.core.telecom.CallControlScope;
import androidx.core.telecom.CallEndpointCompat;
import androidx.core.telecom.CallsManager;
import androidx.lifecycle.FlowLiveDataConversions;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.RpcException;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.Dispatchers;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.flow.FlowKt;
import org.thoughtcrime.securesms.ApplicationContext;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcEventCenter;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.util.Util;
import org.webrtc.PeerConnection;
import org.webrtc.VideoTrack;

@RequiresApi(api = Build.VERSION_CODES.O)
public class CallCoordinator implements DcEventCenter.DcEventDelegate {
  private static final String TAG = "CallCoordinator";

  // Notification channels
  private static final String CHANNEL_ID_INCOMING = "voip_incoming_calls_v2";
  private static final String CHANNEL_ID_ONGOING = "voip_ongoing_calls";
  private static final String CHANNEL_ID_MISSED = "voip_missed_calls";
  private static final int NOTIFICATION_ID_CALL = 1001;

  private static final int PI_ANSWER = 0;
  private static final int PI_DECLINE = 1;
  private static final int PI_FULLSCREEN = 2;
  private static final int PI_HANGUP = 3;
  private static final int PI_ONGOING_CONTENT = 4;

  private static final String CALL_IDENTIFIER_SCHEME = "deltachat:";

  private static CallCoordinator instance;
  private final Context appContext;
  private final CallsManager callsManager;
  private final NotificationManagerCompat notificationManager;
  private final Rpc rpc;
  private CoroutineScope audioFlowScope;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService eventExecutor = Executors.newSingleThreadExecutor();

  // LiveData for Observable State
  private final MutableLiveData<PeerConnection.PeerConnectionState> connectionState =
      new MutableLiveData<>(PeerConnection.PeerConnectionState.NEW);
  private final MutableLiveData<VideoTrack> localVideoTrack = new MutableLiveData<>();
  private final MutableLiveData<VideoTrack> remoteVideoTrack = new MutableLiveData<>();
  private final MutableLiveData<Boolean> localAudioEnabled = new MutableLiveData<>(true);
  private final MutableLiveData<Boolean> localVideoEnabled = new MutableLiveData<>(true);
  private final MutableLiveData<Boolean> remoteAudioEnabled = new MutableLiveData<>(true);
  private final MutableLiveData<Boolean> remoteVideoEnabled = new MutableLiveData<>(true);
  private final MutableLiveData<Boolean> isRelayUsed = new MutableLiveData<>(false);
  private final MutableLiveData<String> errorMessage = new MutableLiveData<>();
  private final MutableLiveData<String> displayName = new MutableLiveData<>();
  private final MutableLiveData<Icon> displayIcon = new MutableLiveData<>();
  private final MutableLiveData<Boolean> outgoingCallPlaced = new MutableLiveData<>(false);
  private final MutableLiveData<Boolean> answeredElsewhere = new MutableLiveData<>(false);
  private final MutableLiveData<Boolean> isFrontCamera = new MutableLiveData<>(true);
  private final MutableLiveData<Boolean> mediaCaptureReady = new MutableLiveData<>(false);
  private final MutableLiveData<Boolean> callActive = new MutableLiveData<>(false);

  // Audio Routing Support
  private final MediatorLiveData<CallEndpointCompat> currentAudioEndpoint =
      new MediatorLiveData<>();
  private final MediatorLiveData<List<CallEndpointCompat>> availableAudioEndpoints =
      new MediatorLiveData<>();
  private LiveData<CallEndpointCompat> currentAudioEndpointSource;
  private LiveData<List<CallEndpointCompat>> availableAudioEndpointsSource;

  private CallService callService;
  private ServiceConnection serviceConnection;
  private boolean isServiceBound = false;

  // Call metadata, single source of truth
  private boolean hasAutoSelectedEndpoint = false;
  private volatile boolean telecomRegistered = false;
  private boolean pendingMediaCapture = false;
  private Observer<Boolean> answerMediaObserver;
  private final List<CallSession> sessions = new ArrayList<>();
  private CallSession activeSession;
  private volatile long callConnectedAtElapsedRealtime;

  private CallViewModel activeCallViewModel;

  private final Runnable outgoingRingtoneRunnable =
      () -> {
        synchronized (CallCoordinator.this) {
          if (callService != null && hasActiveCall()) {
            callService.startOutgoingRingtone();
          }
        }
      };

  private CallCoordinator(Context context) {
    this.appContext = context.getApplicationContext();
    this.rpc = DcHelper.getRpc(this.appContext);
    this.callsManager = new CallsManager(this.appContext);
    this.notificationManager = NotificationManagerCompat.from(this.appContext);

    addEventListeners();
    createNotificationChannels();
    ensureTelecomRegistered();
    createServiceConnection();
  }

  public static synchronized CallCoordinator getInstance(Context context) {
    if (instance == null) {
      instance = new CallCoordinator(context);
    }
    return instance;
  }

  private void createNotificationChannels() {
    notificationManager.deleteNotificationChannel("voip_incoming_calls");

    Uri ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
    AudioAttributes ringtoneAttributes =
        new AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setLegacyStreamType(AudioManager.STREAM_RING)
            .build();

    NotificationChannel incomingChannel =
        new NotificationChannel(
            CHANNEL_ID_INCOMING, "Incoming Calls", NotificationManager.IMPORTANCE_HIGH);
    incomingChannel.setDescription("Notifications for incoming DeltaChat calls");
    incomingChannel.setSound(ringtoneUri, ringtoneAttributes);
    incomingChannel.setVibrationPattern(new long[] {0, 1000, 1000});

    NotificationChannel ongoingChannel =
        new NotificationChannel(
            CHANNEL_ID_ONGOING, "Active Calls", NotificationManager.IMPORTANCE_DEFAULT);
    ongoingChannel.setDescription("Notifications for active DeltaChat calls");
    ongoingChannel.setSound(null, null);

    NotificationChannel missedChannel =
        new NotificationChannel(
            CHANNEL_ID_MISSED, "Missed Calls", NotificationManager.IMPORTANCE_HIGH);
    missedChannel.setDescription("Notifications for missed DeltaChat calls");

    notificationManager.createNotificationChannel(incomingChannel);
    notificationManager.createNotificationChannel(ongoingChannel);
    notificationManager.createNotificationChannel(missedChannel);
  }

  private boolean ensureTelecomRegistered() {
    if (telecomRegistered) {
      return true;
    }
    try {
      int capabilities =
          CallsManager.CAPABILITY_BASELINE | CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING;
      callsManager.registerAppWithTelecom(capabilities);
      telecomRegistered = true;
      Log.d(TAG, "Successfully registered through Telecom");
    } catch (Exception e) {
      Log.e(TAG, "Failed to register with Telecom", e);
      telecomRegistered = false;
    }
    return telecomRegistered;
  }

  private void disconnectTelecom(CallSession session, DisconnectCause cause) {
    CallControlScope scope = session != null ? session.callControlScope : null;
    if (scope == null) {
      Log.d(TAG, "No active CallControlScope, skipping disconnect");
      return;
    }

    scope.disconnect(
        cause,
        new Continuation<CallControlResult>() {
          @NonNull
          @Override
          public CoroutineContext getContext() {
            return EmptyCoroutineContext.INSTANCE;
          }

          @Override
          public void resumeWith(@NonNull Object result) {
            Log.d(TAG, "Telecom disconnect completed: " + result);
          }
        });
  }

  private void addEventListeners() {
    DcEventCenter eventCenter = DcHelper.getEventCenter(this.appContext);
    eventCenter.removeObservers(this);

    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_INCOMING_CALL, this);
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_INCOMING_CALL_ACCEPTED, this);
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_OUTGOING_CALL_ACCEPTED, this);
    eventCenter.addMultiAccountObserver(DcContext.DC_EVENT_CALL_ENDED, this);
  }

  private void createServiceConnection() {
    serviceConnection =
        new ServiceConnection() {
          @Override
          public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (CallCoordinator.this) {
              CallService.LocalBinder binder = (CallService.LocalBinder) service;
              callService = binder.getService();
              Log.d(TAG, "Bound to CallService");

              if (activeSession == null) {
                Log.d(TAG, "Call already ended, not initializing service");
                stopAndUnbindService();
                notificationManager.cancel(NOTIFICATION_ID_CALL);
                return;
              }

              if (!activeSession.isIncoming) {
                // For outgoing call, show notification immediately
                String calleeName = getSafeName(displayName.getValue());

                showOrUpdateOngoingNotification(
                    appContext.getString(R.string.calling_person, calleeName));
              } else if (activeSession.answerInProgress) {
                String callerName = getSafeName(displayName.getValue());
                showOrUpdateOngoingNotification(
                    appContext.getString(R.string.call_with, callerName));
              }

              // Initialize call
              callService.initializeCall();

              if (!activeSession.isIncoming) {
                mainHandler.removeCallbacks(outgoingRingtoneRunnable);
                mainHandler.postDelayed(outgoingRingtoneRunnable, 1500);
              }

              if (pendingMediaCapture) {
                pendingMediaCapture = false;
                callService.startMediaCapture();
              }
            }
          }

          @Override
          public void onServiceDisconnected(ComponentName name) {
            synchronized (CallCoordinator.this) {
              callService = null;
              isServiceBound = false;
            }
            Log.d(TAG, "Unbound from CallService");
          }
        };
  }

  private synchronized void startAndBindService() {
    Intent serviceIntent = new Intent(this.appContext, CallService.class);
    this.appContext.startService(serviceIntent);

    // Set isServiceBound based on bindService return value
    isServiceBound =
        this.appContext.bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);

    Log.d(TAG, "Bind service result: " + isServiceBound);
  }

  private synchronized void stopAndUnbindService() {
    if (isServiceBound) {
      try {
        this.appContext.unbindService(serviceConnection);
        Log.d(TAG, "Service unbound successfully");
      } catch (IllegalArgumentException e) {
        Log.e(TAG, "Service was not registered or already unbound", e);
      } finally {
        isServiceBound = false;
        callService = null;
      }
    }

    Intent serviceIntent = new Intent(this.appContext, CallService.class);
    this.appContext.stopService(serviceIntent);
  }

  // LiveData Getters

  public LiveData<PeerConnection.PeerConnectionState> getConnectionState() {
    return connectionState;
  }

  public LiveData<Boolean> getCallActive() {
    return callActive;
  }

  public synchronized int getActiveCallAccountId() {
    return activeSession != null ? activeSession.accId : -1;
  }

  public synchronized int getActiveCallChatId() {
    return activeSession != null && activeSession.chatId != null ? activeSession.chatId : -1;
  }

  public long getCallConnectedAtElapsedRealtime() {
    return callConnectedAtElapsedRealtime;
  }

  public LiveData<VideoTrack> getLocalVideoTrack() {
    return localVideoTrack;
  }

  public LiveData<VideoTrack> getRemoteVideoTrack() {
    return remoteVideoTrack;
  }

  public LiveData<Boolean> getLocalAudioEnabled() {
    return localAudioEnabled;
  }

  public LiveData<Boolean> getLocalVideoEnabled() {
    return localVideoEnabled;
  }

  public LiveData<Boolean> getRemoteAudioEnabled() {
    return remoteAudioEnabled;
  }

  public LiveData<Boolean> getRemoteVideoEnabled() {
    return remoteVideoEnabled;
  }

  public LiveData<Boolean> getIsRelayUsed() {
    return isRelayUsed;
  }

  public LiveData<String> getErrorMessage() {
    return errorMessage;
  }

  public LiveData<String> getDisplayName() {
    return displayName;
  }

  public LiveData<Icon> getDisplayIcon() {
    return displayIcon;
  }

  public LiveData<Boolean> getOutgoingCallPlaced() {
    return outgoingCallPlaced;
  }

  public LiveData<Boolean> getAnsweredElsewhere() {
    return answeredElsewhere;
  }

  public LiveData<CallEndpointCompat> getCurrentAudioEndpoint() {
    return currentAudioEndpoint;
  }

  public LiveData<List<CallEndpointCompat>> getAvailableAudioEndpoints() {
    return availableAudioEndpoints;
  }

  static CallEndpointCompat findPreferredEndpoint(
      List<CallEndpointCompat> endpoints, boolean startsWithVideo) {
    if (endpoints == null || endpoints.isEmpty()) return null;

    for (CallEndpointCompat endpoint : endpoints) {
      int type = endpoint.getType();
      if (type == CallEndpointCompat.TYPE_BLUETOOTH
          || type == CallEndpointCompat.TYPE_WIRED_HEADSET) {
        return endpoint;
      }
    }

    int fallbackType =
        startsWithVideo ? CallEndpointCompat.TYPE_SPEAKER : CallEndpointCompat.TYPE_EARPIECE;

    for (CallEndpointCompat endpoint : endpoints) {
      if (endpoint.getType() == fallbackType) {
        return endpoint;
      }
    }

    return null;
  }

  public LiveData<Boolean> getIsFrontCamera() {
    return isFrontCamera;
  }

  public LiveData<Boolean> getMediaCaptureReady() {
    return mediaCaptureReady;
  }

  // State Update Methods (CallService)

  public void updateConnectionState(PeerConnection.PeerConnectionState state) {
    Log.d(TAG, "updateConnectionState: " + state);
    if (state == PeerConnection.PeerConnectionState.CONNECTED
        && callConnectedAtElapsedRealtime == 0) {
      callConnectedAtElapsedRealtime = SystemClock.elapsedRealtime();
    }
    connectionState.postValue(state);

    // Handle connection failures
    if (state == PeerConnection.PeerConnectionState.FAILED
        || state == PeerConnection.PeerConnectionState.CLOSED) {
      handleConnectionEnded(state);
    }
  }

  public void updateLocalVideoTrack(VideoTrack track) {
    Log.d(TAG, "updateLocalVideoTrack: " + (track != null));
    localVideoTrack.postValue(track);
  }

  public void updateRemoteVideoTrack(VideoTrack track) {
    Log.d(TAG, "updateRemoteVideoTrack: " + (track != null));
    remoteVideoTrack.postValue(track);
  }

  public void updateRemoteMutedState(boolean audioEnabled, boolean videoEnabled) {
    Log.d(TAG, "updateRemoteMutedState: audio=" + audioEnabled + ", video=" + videoEnabled);
    remoteAudioEnabled.postValue(audioEnabled);
    remoteVideoEnabled.postValue(videoEnabled);
  }

  public void updateRelayUsage(Boolean isRelay) {
    Log.d(TAG, "updateRelayUsage: " + isRelay);
    isRelayUsed.postValue(isRelay);
  }

  public void updateFrontCamera(boolean front) {
    Log.d(TAG, "updateFrontCamera: " + front);
    isFrontCamera.postValue(front);
  }

  public void updateMediaCaptureReady(boolean ready) {
    Log.d(TAG, "updateMediaCaptureReady: " + ready);
    mediaCaptureReady.postValue(ready);
  }

  public void reportError(String error) {
    Log.e(TAG, "reportError: " + error);
    errorMessage.postValue(error);
  }

  // Delayed Media Initialization Support

  public synchronized void startMediaCapture() {
    Log.d(TAG, "startMediaCapture");
    if (callService != null) {
      callService.startMediaCapture();
    } else {
      Log.d(TAG, "Service not ready, deferring media capture");
      pendingMediaCapture = true;
    }
  }

  public synchronized void answerCall(boolean fromTelecom) {
    Log.d(TAG, "answerCall: fromTelecom=" + fromTelecom);

    if (activeSession == null || !activeSession.isIncoming) {
      Log.w(TAG, "Not an incoming call");
      return;
    }

    if (activeSession.answerInProgress) {
      Log.d(TAG, "Answer already in progress");
      return;
    }

    activeSession.answerInProgress = true;

    if (callService != null) {
      callService.stopRingtone();
    }

    // Only notify Telecom if the answer originated from UI
    if (!fromTelecom) {
      CallControlScope scope = activeSession.callControlScope;
      if (scope != null) {
        scope.answer(
            CallAttributesCompat.CALL_TYPE_VIDEO_CALL,
            new Continuation<CallControlResult>() {
              @NonNull
              @Override
              public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
              }

              @Override
              public void resumeWith(@NonNull Object result) {
                if (result instanceof CallControlResult) {
                  Log.d(TAG, "Answer succeeded with CallControlScope");
                } else if (result instanceof kotlin.Result.Failure) {
                  Log.e(TAG, "Answer failed", ((kotlin.Result.Failure) result).exception);
                  reportError("Failed to answer call");
                }
              }
            });
      }
    }

    if (!hasMicrophonePermission()) {
      Log.w(TAG, "Mic permission missing, prompting user with notification");

      launchCallActivity();
      showPermissionNeededNotification(getSafeName(displayName.getValue()));

      return;
    }

    answerAfterPermissions();
  }

  public void answerWebRTC() {
    Log.d(TAG, "answerWebRTC");

    if (activeSession == null || !activeSession.isIncoming) {
      Log.w(TAG, "Not an incoming call");
      return;
    }

    if (activeSession.offerSdp == null) {
      Log.e(TAG, "No pending offer SDP");
      reportError("Call data missing");
      return;
    }

    // Tell service to process offer and create answer
    if (callService != null) {
      callService.answerIncomingCall();
    } else {
      Log.e(TAG, "Cannot answer, service not ready");
      reportError("Service not ready");
    }
  }

  public synchronized String getPendingOfferSdp() {
    return activeSession != null ? activeSession.offerSdp : null;
  }

  public synchronized void clearPendingOfferSdp() {
    if (activeSession != null) activeSession.offerSdp = null;
  }

  // RPC Signaling (CallService)

  public void handleOfferReady(String offerSdp) {
    Log.d(TAG, "Offer SDP ready, sending via RPC");

    final CallSession session;
    final int accId, chatId;
    final boolean video;
    synchronized (this) {
      if (activeSession == null || activeSession.isIncoming) {
        Log.d(TAG, "No active outgoing call, not handling offer");
        return;
      }
      session = activeSession;
      accId = session.accId;
      chatId = session.chatId;
      video = session.startsWithVideo;
    }

    new Thread(
            () -> {
              int callId;
              try {
                // RPC returns the final callId
                callId = rpc.placeOutgoingCall(accId, chatId, offerSdp, video);
                Log.d(TAG, "Outgoing call initiated, final callId: " + callId);
              } catch (RpcException e) {
                Log.e(TAG, "Failed to send offer with RPC", e);
                reportError("Failed to initiate call: " + e.getMessage());
                return;
              }

              synchronized (CallCoordinator.this) {
                if (!isLive(session) || session != activeSession) {
                  Log.w(TAG, "Call gone during placement, ending backend call " + callId);
                  try {
                    rpc.endCall(accId, callId);
                  } catch (RpcException e) {
                    Log.e(TAG, "Failed to end backend call", e);
                  }
                  return;
                }
                session.callId = callId;
              }

              completeOutgoingCall(accId, callId, chatId);
            })
        .start();
  }

  public void handleAnswerReady(String answerSdp) {
    Log.d(TAG, "handleAnswerReady, sending via RPC");
    final Integer accId, callId;
    synchronized (this) {
      if (activeSession == null) return;
      accId = activeSession.accId;
      callId = activeSession.callId;
    }
    new Thread(
            () -> {
              try {
                rpc.acceptIncomingCall(accId, callId, answerSdp);
                Log.d(TAG, "Answer sent successfully");
              } catch (RpcException e) {
                Log.e(TAG, "Failed to send answer with RPC", e);
                reportError("Failed to answer call: " + e.getMessage());
              }
            })
        .start();
  }

  // Call Control Methods (CallViewModel)

  public synchronized void showIncomingCallScreen(int accId, int callId) {
    CallSession session = findSession(accId, callId);
    if (session == null || session != activeSession || !activeSession.isIncoming) {
      Log.d(TAG, "showIncomingCallScreen: no matching active incoming call");
      return;
    }

    if (activeSession.answerInProgress || hasOngoingCall()) {
      Log.d(TAG, "Call already being answered or ongoing");
      return;
    }

    // Launch CallActivity
    Intent intent = new Intent(appContext, CallActivity.class);
    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    appContext.startActivity(intent);

    Log.d(TAG, "Showing incoming call screen: accId=" + accId + ", callId=" + callId);
  }

  public synchronized void endCall(boolean fromTelecom) {
    Log.d(TAG, "endCall: fromTelecom=" + fromTelecom);

    if (!hasActiveCall()) {
      Log.w(TAG, "No active call to end");
      return;
    }

    CallSession session = activeSession;
    notifyBackendCallEnded(session);

    DisconnectCause cause = null;
    if (!fromTelecom) {
      cause =
          session.isIncoming && !session.answerInProgress
              ? new DisconnectCause(DisconnectCause.REJECTED)
              : new DisconnectCause(DisconnectCause.LOCAL);
    }

    // Cleanup
    teardownSession(session, cause);
  }

  public synchronized void setAudioEnabled(boolean enabled) {
    Log.d(TAG, "setAudioEnabled: " + enabled);

    localAudioEnabled.postValue(enabled);

    if (callService != null) {
      callService.setAudioEnabled(enabled);

      callService.sendMutedState(enabled, Boolean.TRUE.equals(localVideoEnabled.getValue()));
    }
  }

  public synchronized void setVideoEnabled(boolean enabled) {
    Log.d(TAG, "setVideoEnabled: " + enabled);

    if (callService != null) {
      boolean success = callService.setVideoEnabled(enabled);
      if (!success && enabled) {
        enabled = false;
        reportError("Camera unavailable");
      }
    }

    localVideoEnabled.postValue(enabled);

    if (callService != null) {
      callService.sendMutedState(Boolean.TRUE.equals(localAudioEnabled.getValue()), enabled);
    }
  }

  public synchronized void switchCamera() {
    Log.d(TAG, "switchCamera");
    if (callService != null) {
      callService.switchCamera();
    }
  }

  public synchronized void startOutgoingCall() {
    Log.d(TAG, "startOutgoingCall");

    if (activeSession == null || activeSession.isIncoming) {
      Log.w(TAG, "No active outgoing call, ignoring");
      return;
    }

    if (activeSession.outgoingStarted) {
      Log.w(TAG, "Outgoing call already started, ignoring duplicate");
      return;
    }

    if (callService != null) {
      activeSession.outgoingStarted = callService.startOutgoingCall();
    }
  }

  // Setup Audio Endpoint Flow Collection

  private CallEndpointCompat getPreferredStartingEndpoint(boolean startsWithVideo) {
    try {
      Flow<List<CallEndpointCompat>> endpointsFlow =
          callsManager.getAvailableStartingCallEndpoints();

      // Block and get first emission from Flow
      List<CallEndpointCompat> endpoints =
          BuildersKt.runBlocking(
              EmptyCoroutineContext.INSTANCE,
              (scope, continuation) -> FlowKt.first(endpointsFlow, continuation));

      CallEndpointCompat preferred = findPreferredEndpoint(endpoints, startsWithVideo);
      if (preferred != null) {
        Log.d(TAG, "Preferred endpoint: " + preferred.getName() + ", type=" + preferred.getType());
      }

      return preferred;

    } catch (Exception e) {
      Log.e(TAG, "Failed to get preferred starting endpoint", e);
      return null;
    }
  }

  private synchronized void setupAudioEndpointCollection(
      CallSession session, CallControlScope scope) {
    Log.d(TAG, "Setting up audio endpoint flow collection");

    if (session != activeSession) {
      Log.d(TAG, "No active session, skipping audio endpoint setup");
      return;
    }

    audioFlowScope = CoroutineScopeKt.CoroutineScope(Dispatchers.getMain());

    availableAudioEndpointsSource =
        FlowLiveDataConversions.asLiveData(
            scope.getAvailableEndpoints(), audioFlowScope.getCoroutineContext(), 5000L);

    availableAudioEndpoints.addSource(
        availableAudioEndpointsSource,
        value -> {
          Log.d(
              TAG,
              "Available audio endpoints changed, count: " + (value != null ? value.size() : 0));
          availableAudioEndpoints.setValue(value);

          if (session.endpointTask != null) {
            mainHandler.removeCallbacks(session.endpointTask);
            session.endpointTask = null;
          }

          // Turns out the system Bluetooth/AudioService will trigger a second audio change
          // And Telecom tries to prevent it but doesn't always success, so a delayed
          // switch is still needed as a backup
          if (!hasAutoSelectedEndpoint) {
            hasAutoSelectedEndpoint = true;

            if (value != null && !value.isEmpty()) {
              session.endpointTask =
                  () -> {
                    synchronized (CallCoordinator.this) {
                      if (session != activeSession) {
                        return;
                      }
                    }

                    final CallEndpointCompat finalPreferred =
                        findPreferredEndpoint(value, session.startsWithVideo);
                    if (finalPreferred != null) {
                      Log.d(TAG, "Auto-selecting endpoint: " + finalPreferred.getName());
                      requestAudioEndpointChange(finalPreferred);
                    } else {
                      Log.d(TAG, "No preferred endpoint found");
                    }

                    // Only start collecting current audio endpoint after we made the selection
                    // The delay is to avoid a Telecom problem where at the beginning it will switch
                    // endpoints rapidly
                    startCurrentEndpointCollection(scope);
                  };
              mainHandler.postDelayed(session.endpointTask, 1000);
            }
          } else {
            session.endpointTask = () -> startCurrentEndpointCollection(scope);
            mainHandler.postDelayed(session.endpointTask, 500);
          }
        });
  }

  private synchronized void startCurrentEndpointCollection(CallControlScope scope) {
    if (currentAudioEndpointSource != null) {
      return;
    }

    if (audioFlowScope == null) {
      // Likely in cleaning
      return;
    }

    Log.d(TAG, "Starting current endpoint flow collection");

    // Only add source if not already started
    currentAudioEndpointSource =
        FlowLiveDataConversions.asLiveData(
            scope.getCurrentCallEndpoint(), audioFlowScope.getCoroutineContext(), 5000L);

    currentAudioEndpoint.addSource(
        currentAudioEndpointSource,
        value1 -> {
          Log.d(
              TAG,
              "Current audio endpoint changed: " + (value1 != null ? value1.getName() : "null"));
          currentAudioEndpoint.setValue(value1);
        });
  }

  // Request Audio Endpoint Change
  public synchronized void requestAudioEndpointChange(CallEndpointCompat endpoint) {
    if (endpoint == null) {
      return;
    }

    Log.d(TAG, "Requesting audio endpoint change to: " + endpoint.getName());

    if (activeSession == null || activeSession.callControlScope == null) {
      Log.w(TAG, "No active call scope, cannot change endpoint");
      return;
    }

    activeSession.callControlScope.requestEndpointChange(
        endpoint,
        new Continuation<CallControlResult>() {
          @NonNull
          @Override
          public CoroutineContext getContext() {
            return EmptyCoroutineContext.INSTANCE;
          }

          @Override
          public void resumeWith(@NonNull Object result) {
            if (result instanceof CallControlResult.Success) {
              Log.d(TAG, "Audio endpoint change succeeded");
            } else if (result instanceof CallControlResult.Error) {
              int errorCode = ((CallControlResult.Error) result).getErrorCode();
              Log.e(TAG, "Audio endpoint change failed with error code: " + errorCode);
              reportError("Failed to change audio device");
            }
          }
        });
  }

  // Helper (CallService)

  public synchronized String fetchIceServers() throws RpcException {
    if (activeSession == null) {
      throw new RpcException("No active call");
    }
    if (activeSession.cachedIceServersJson != null) {
      String cached = activeSession.cachedIceServersJson;
      activeSession.cachedIceServersJson = null;
      Log.d(TAG, "Using pre-fetched ICE servers");
      return cached;
    }
    return rpc.iceServers(activeSession.accId);
  }

  private void prefetchIceServers(CallSession session) {
    final int accId = session.accId;
    new Thread(
            () -> {
              try {
                String iceServersJson = rpc.iceServers(accId);
                synchronized (CallCoordinator.this) {
                  if (isLive(session)) {
                    session.cachedIceServersJson = iceServersJson;
                    Log.d(TAG, "ICE servers pre-fetched");
                  }
                }
              } catch (RpcException e) {
                Log.e(TAG, "Failed to pre-fetch ICE servers", e);
              }
            })
        .start();
  }

  public synchronized String getCachedIceServers() {
    if (activeSession != null && activeSession.cachedIceServersJson != null) {
      String cached = activeSession.cachedIceServersJson;
      activeSession.cachedIceServersJson = null;
      return cached;
    }
    return null;
  }

  @Override
  public void handleEvent(@NonNull DcEvent event) {
    int eventId = event.getId();
    int accId = event.getAccountId();
    int callId = event.getData1Int(); // This is not semantically correct but shall work fine

    // It seems this observer can fire on either main or background thread
    // Always move to background
    eventExecutor.execute(
        () -> {
          switch (eventId) {
            case DcContext.DC_EVENT_INCOMING_CALL:
              String offerSdp = event.getData2Str();
              new Thread(
                      () -> {
                        boolean hasVideo;
                        try {
                          hasVideo = this.rpc.callInfo(accId, callId).hasVideo;
                        } catch (RpcException e) {
                          Log.e(TAG, "Rpc.callInfo() failed", e);
                          hasVideo = false;
                        }
                        onIncomingCall(accId, callId, offerSdp, hasVideo);
                      })
                  .start();
              break;
            case DcContext.DC_EVENT_INCOMING_CALL_ACCEPTED:
              boolean fromThisDevice = event.getData2Int() != 0; // Data2 is from_this_device
              onIncomingCallAccepted(accId, callId, fromThisDevice);
              break;
            case DcContext.DC_EVENT_OUTGOING_CALL_ACCEPTED:
              String answerSDP = event.getData2Str();
              onOutgoingCallAccepted(accId, callId, answerSDP);
              break;
            case DcContext.DC_EVENT_CALL_ENDED:
              onCallEnded(accId, callId);
              break;
          }
        });
  }

  private synchronized void onIncomingCall(
      int accId, int callId, String offerSdp, boolean startsWithVideo) {
    Log.d(TAG, "onIncomingCall: accId=" + accId + ", callId=" + callId);

    if (hasActiveCall()) {
      Log.d(
          TAG,
          "Ignoring second incoming call while one is active (accId="
              + accId
              + ", callId="
              + callId
              + ")");
      return;
    }

    CallSession session = setupIncomingCallState(accId, callId, offerSdp, startsWithVideo);
    if (session == null) return;

    DcContext dcContext = ApplicationContext.getDcAccounts().getAccount(accId);
    DcChat dcChat = dcContext.getChat(session.chatId);
    String callerName = getSafeName(getNameFromChat(dcChat));
    Icon callerIcon = getIconFromChat(this.appContext, dcChat);

    displayIcon.postValue(callerIcon);

    // Add to CallsManager
    CallAttributesCompat callAttributes = createCallAttributes(session, callerName);
    addCallToTelecom(session, callAttributes);

    // Show CallStyle notification
    showIncomingCallNotification(callerName, callerIcon);

    prefetchIceServers(session);
  }

  public synchronized void handleIncomingCallFromConversation(
      int accId, int callId, String offerSdp, boolean hasVideo) {
    Log.d(TAG, "handleIncomingCallFromConversation: accId=" + accId + ", callId=" + callId);

    if (offerSdp == null || offerSdp.isEmpty()) {
      Log.e(TAG, "Cannot start incoming call: no SDP offer");
      return;
    }

    if (hasActiveCall()) {
      Log.d(
          TAG,
          "Ignoring second incoming call while one is active (accId="
              + accId
              + ", callId="
              + callId
              + ")");
      return;
    }

    CallSession session = setupIncomingCallState(accId, callId, offerSdp, hasVideo);
    if (session == null) return;

    DcContext dcContext = ApplicationContext.getDcAccounts().getAccount(accId);
    DcChat dcChat = dcContext.getChat(session.chatId);
    String callerName = getNameFromChat(dcChat);

    new Thread(
            () -> {
              Icon callerIcon = getIconFromChat(this.appContext, dcChat);
              displayIcon.postValue(callerIcon);
            })
        .start();

    // Add to CallsManager
    CallAttributesCompat callAttributes = createCallAttributes(session, callerName);
    addCallToTelecom(session, callAttributes);

    startAndBindService();

    launchCallActivity();
  }

  private synchronized void onIncomingCallAccepted(int accId, int callId, boolean fromThisDevice) {
    Log.d(
        TAG,
        "onIncomingCallAccepted: accId="
            + accId
            + ", callId="
            + callId
            + ", fromThisDevice="
            + fromThisDevice);

    CallSession session = findSession(accId, callId);
    if (session == null) {
      Log.d(TAG, "Accepted event matches no tracked call, ignoring");
      return;
    }

    if (!fromThisDevice) {
      onCallAnsweredOnOtherDevice();
      return;
    }

    String callerName = getSafeName(displayName.getValue());
    showOrUpdateOngoingNotification(appContext.getString(R.string.call_with, callerName));
  }

  private synchronized void onCallAnsweredOnOtherDevice() {
    Log.d(TAG, "Call was answered on another device");

    if (activeSession == null) {
      Log.d(TAG, "No active call, ignoring");
      return;
    }

    // Prevent notifyBackendCallEnded() from firing during WebRTC teardown.
    // The call is still active on the other device.
    activeSession.hasNotifiedBackend = true;

    notificationManager.cancel(NOTIFICATION_ID_CALL);

    answeredElsewhere.postValue(true);

    teardownSession(activeSession, new DisconnectCause(DisconnectCause.REMOTE));
  }

  private synchronized void onOutgoingCallAccepted(int accId, int callId, String answerSdp) {
    Log.d(
        TAG, "onOutgoingCallAccepted: accId=" + accId + ", callId=" + callId + ", got answer SDP");

    CallSession session = findSession(accId, callId);
    if (session == null || session.isIncoming) {
      Log.w(TAG, "Answer doesn't match the active outgoing call, ignoring");
      return;
    }

    if (callService != null) {
      callService.stopRingtone();
      callService.handleAnswerSdp(answerSdp);
    }

    // Call control scope should transition to ACTIVE
    if (session.callControlScope != null) {
      session.callControlScope.setActive(
          new Continuation<CallControlResult>() {
            @NonNull
            @Override
            public CoroutineContext getContext() {
              return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(@NonNull Object result) {
              if (result instanceof CallControlResult) {
                Log.d(TAG, "Outgoing call set to active: " + result);
              } else if (result instanceof kotlin.Result.Failure) {
                Log.e(TAG, "Failed to set active", ((kotlin.Result.Failure) result).exception);
              }
            }
          });
    }

    String calleeName = getSafeName(displayName.getValue());
    showOrUpdateOngoingNotification(appContext.getString(R.string.call_with, calleeName));
  }

  private void onCallEnded(int accId, int callId) {
    final boolean shouldNotifyMissed;
    final int notifyAcc, notifyChat, notifyCall;

    synchronized (this) {
      CallSession session = findSession(accId, callId);
      if (session == null) {
        Log.w(TAG, "CALL_ENDED matches no tracked call, ignoring");
        return;
      }

      session.hasNotifiedBackend = true;

      shouldNotifyMissed =
          session.isIncoming
              && !session.answerInProgress
              && session.chatId != null
              && session.callId != null;
      notifyAcc = session.accId;
      notifyChat = shouldNotifyMissed ? session.chatId : 0;
      notifyCall = shouldNotifyMissed ? session.callId : 0;

      teardownSession(session, new DisconnectCause(DisconnectCause.REMOTE));
    }

    if (shouldNotifyMissed) {
      Util.runOnBackground(
          () ->
              DcHelper.getNotificationCenter(appContext)
                  .notifyMessage(notifyAcc, notifyChat, notifyCall));
    }
  }

  private synchronized void handleConnectionEnded(PeerConnection.PeerConnectionState state) {
    Log.d(TAG, "handleConnectionEnded: " + state);

    CallSession session = activeSession;
    if (session == null) {
      Log.w(TAG, "Call already ended or no active call");
      return;
    }

    notifyBackendCallEnded(session);

    DisconnectCause cause =
        state == PeerConnection.PeerConnectionState.FAILED
            ? new DisconnectCause(DisconnectCause.REMOTE, "PeerConnection failed")
            : new DisconnectCause(DisconnectCause.LOCAL, "PeerConnection closed");

    // Cleanup
    teardownSession(session, cause);
  }

  private synchronized void cleanupSession(CallSession session) {
    if (!sessions.remove(session)) {
      return;
    }

    if (session.endpointTask != null) {
      mainHandler.removeCallbacks(session.endpointTask);
      session.endpointTask = null;
    }

    if (session != activeSession) {
      Log.d(TAG, "Cleaned up non-active session");
      return;
    }
    activeSession = null;
    callConnectedAtElapsedRealtime = 0;
    callActive.postValue(false);

    mainHandler.post(
        () -> {
          try {
            notificationManager.cancel(NOTIFICATION_ID_CALL);
          } catch (Exception e) {
            Log.w(TAG, "Cancel notification failed", e);
          }
        });

    if (callService != null) {
      try {
        callService.stopForegroundAndDismiss();
      } catch (Exception e) {
        Log.w(TAG, "stopForegroundAndDismiss failed", e);
      }
    }

    this.activeCallViewModel = null;
    this.hasAutoSelectedEndpoint = false;
    this.pendingMediaCapture = false;

    mainHandler.removeCallbacks(outgoingRingtoneRunnable);

    mainHandler.post(
        () -> {
          if (answerMediaObserver != null) {
            getMediaCaptureReady().removeObserver(answerMediaObserver);
            answerMediaObserver = null;
            Log.d(TAG, "Removed answer media observer");
          }

          if (currentAudioEndpointSource != null) {
            currentAudioEndpoint.removeSource(currentAudioEndpointSource);
            currentAudioEndpointSource = null;
            Log.d(TAG, "Removed current audio endpoint source");
          }

          if (availableAudioEndpointsSource != null) {
            availableAudioEndpoints.removeSource(availableAudioEndpointsSource);
            availableAudioEndpointsSource = null;
            Log.d(TAG, "Removed available audio endpoints source");
          }
        });

    // Clear LiveData
    connectionState.postValue(PeerConnection.PeerConnectionState.CLOSED);
    clearLiveData();

    if (audioFlowScope != null) {
      CoroutineScopeKt.cancel(audioFlowScope, null);
      audioFlowScope = null;
      Log.d(TAG, "Cancelled audio flow scope");
    }

    // Clear notifications
    notificationManager.cancel(NOTIFICATION_ID_CALL);

    // Stop service
    stopAndUnbindService();

    Log.d(TAG, "Call cleanup complete");
  }

  private synchronized void notifyBackendCallEnded(CallSession session) {
    if (session == null) {
      Log.w(TAG, "No call to notify backend about");
      return;
    }
    if (session.hasNotifiedBackend) {
      Log.d(TAG, "Backend already notified of call end");
      return;
    }

    if (session.callId == null || session.callId < 0) {
      Log.w(TAG, "Cannot notify backend, invalid callId");
      return;
    }
    session.hasNotifiedBackend = true;
    final int accId = session.accId;
    final int callId = session.callId;
    new Thread(
            () -> {
              try {
                rpc.endCall(accId, callId);
                Log.d(TAG, "Backend notified: call ended");
              } catch (RpcException e) {
                Log.e(TAG, "Failed to notify backend of call end", e);
              }
            })
        .start();
  }

  private synchronized void teardownSession(CallSession session, DisconnectCause cause) {
    if (cause != null) {
      disconnectTelecom(session, cause);
    }

    if (session == activeSession && callService != null) {
      callService.stopRingtone();
      callService.endCall();
    }

    cleanupSession(session);
  }

  private void resetLiveDataForNewCall() {
    connectionState.postValue(PeerConnection.PeerConnectionState.NEW);
    answeredElsewhere.postValue(false); // clearLiveData() must not reset answeredElsewhere
    mediaCaptureReady.postValue(false);
    callConnectedAtElapsedRealtime = 0;
    clearLiveData();
  }

  private void clearLiveData() {
    localVideoTrack.postValue(null);
    remoteVideoTrack.postValue(null);
    localAudioEnabled.postValue(true);
    localVideoEnabled.postValue(true);
    remoteAudioEnabled.postValue(true);
    remoteVideoEnabled.postValue(true);
    isRelayUsed.postValue(false);
    errorMessage.postValue(null);
    outgoingCallPlaced.postValue(false);
    currentAudioEndpoint.postValue(null);
    availableAudioEndpoints.postValue(null);
    mediaCaptureReady.postValue(false);
  }

  public synchronized void initiateOutgoingCall(int accId, int chatId, boolean startsWithVideo) {
    Log.d(TAG, "Initiating outgoing call: accId=" + accId + ", chatId=" + chatId);

    if (hasActiveCall()) {
      Log.w(TAG, "Already have an active call, cannot start new one");
      return;
    }

    resetLiveDataForNewCall();

    CallSession session = new CallSession(accId, -1, false); // Placeholder call ID
    session.chatId = chatId;
    session.startsWithVideo = startsWithVideo;
    sessions.add(session);
    activeSession = session;

    // Get callee info
    DcContext dcContext = ApplicationContext.getDcAccounts().getAccount(accId);
    DcChat dcChat = dcContext.getChat(chatId);
    String calleeName = getNameFromChat(dcChat);
    displayName.postValue(calleeName);
    callActive.postValue(true);

    // This is fine because icon is UI only and not used elsewhere
    new Thread(
            () -> {
              Icon calleeIcon = getIconFromChat(this.appContext, dcChat);
              displayIcon.postValue(calleeIcon);
            })
        .start();

    if (hasMicrophonePermission()) {
      startAndBindService();
    }

    launchCallActivity();
  }

  public synchronized void completeOutgoingCall(int accId, int callId, int chatId) {
    Log.d(TAG, "Completing outgoing call with accId=" + accId + ", callId=" + callId);

    if (activeSession == null || activeSession.isIncoming) {
      Log.w(TAG, "No active outgoing call to complete");
      return;
    }

    if (activeSession.accId != accId
        || activeSession.chatId == null
        || activeSession.chatId != chatId) {
      Log.w(TAG, "Cannot complete outgoing call, mismatch in call parameters");
      return;
    }

    activeSession.callId = callId;
    outgoingCallPlaced.postValue(true);

    // Get callee info
    String calleeName = displayName.getValue();

    // Create call attributes
    CallAttributesCompat callAttributes = createCallAttributes(activeSession, calleeName);

    // Add call to CallsManager
    addCallToTelecom(activeSession, callAttributes);
  }

  @Nullable
  private synchronized CallSession setupIncomingCallState(
      int accId, int callId, String offerSdp, boolean startsWithVideo) {
    if (hasActiveCall()) {
      Log.w(TAG, "Already have an active call, ignoring incoming call");
      return null;
    }

    resetLiveDataForNewCall();

    CallSession session = new CallSession(accId, callId, true);
    session.startsWithVideo = startsWithVideo;
    session.offerSdp = offerSdp;
    sessions.add(session);
    activeSession = session;

    DcContext dcContext = ApplicationContext.getDcAccounts().getAccount(accId);
    int chatId = dcContext.getMsg(callId).getChatId();
    session.chatId = chatId;
    DcChat dcChat = dcContext.getChat(chatId);
    String callerName = getNameFromChat(dcChat);

    displayName.postValue(callerName);
    callActive.postValue(true);

    return session;
  }

  public synchronized void ensureServiceStarted() {
    if (isServiceBound || !hasActiveCall()) {
      return;
    }
    Log.d(TAG, "Starting service after permission grant");
    startAndBindService();
  }

  private void addCallToTelecom(CallSession session, CallAttributesCompat callAttributes) {
    if (!ensureTelecomRegistered()) {
      Log.e(TAG, "Telecom registration failed, continue without it");
      return;
    }

    try {
      callsManager.addCall(
          callAttributes,
          // These callbacks are only invoked by remote surfaces (BT headset, watch, Android
          // Auto)
          // onAnswer
          (callType, continuation) -> {
            Log.d(TAG, "CallControlScope: onAnswer with type: " + callType);
            if (session == activeSession && session.isIncoming) {
              answerCall(true);
            }
            return Unit.INSTANCE;
          },
          // onDisconnect
          (disconnectCause, continuation) -> {
            Log.d(TAG, "CallControlScope: onDisconnect, cause: " + disconnectCause);
            if (session == activeSession) endCall(true);
            return Unit.INSTANCE;
          },
          // onSetActive
          continuation -> {
            Log.d(TAG, "CallControlScope: onSetActive");
            return Unit.INSTANCE;
          },
          // onSetInactive
          continuation -> {
            Log.d(TAG, "CallControlScope: onSetInactive");
            return Unit.INSTANCE;
          },
          // CallControlScope lambda
          scope -> {
            synchronized (CallCoordinator.this) {
              if (!isLive(session)) {
                scope.disconnect(
                    new DisconnectCause(DisconnectCause.LOCAL),
                    new Continuation<CallControlResult>() {
                      @NonNull
                      @Override
                      public CoroutineContext getContext() {
                        return EmptyCoroutineContext.INSTANCE;
                      }

                      @Override
                      public void resumeWith(@NonNull Object result) {
                        Log.d(TAG, "Orphaned scope disconnected: " + result);
                      }
                    });
                return Unit.INSTANCE;
              }

              Log.d(TAG, "CallControlScope initialized");
              session.callControlScope = scope;
            }
            if (session == activeSession) {
              mainHandler.post(() -> setupAudioEndpointCollection(session, scope));
            }
            return Unit.INSTANCE;
          },
          new Continuation<Unit>() {
            @NonNull
            @Override
            public CoroutineContext getContext() {
              return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(@NonNull Object result) {
              if (result instanceof kotlin.Result.Failure) {
                Log.e(TAG, "addCall failed", ((kotlin.Result.Failure) result).exception);
                telecomRegistered = false;
                synchronized (CallCoordinator.this) {
                  session.callControlScope = null;
                }
              } else {
                Log.d(TAG, "addCall completed");
              }
            }
          });
    } catch (Exception e) {
      Log.e(TAG, "Failed to add call to Telecom", e);
      telecomRegistered = false;
    }
  }

  private CallAttributesCompat createCallAttributes(CallSession session, String callerName) {
    Uri addressUri = Uri.parse(CALL_IDENTIFIER_SCHEME + session.callId);

    return new CallAttributesCompat(
        callerName,
        addressUri,
        session.isIncoming
            ? CallAttributesCompat.DIRECTION_INCOMING
            : CallAttributesCompat.DIRECTION_OUTGOING,
        CallAttributesCompat.CALL_TYPE_VIDEO_CALL,
        CallAttributesCompat.SUPPORTS_SET_INACTIVE,
        getPreferredStartingEndpoint(session.startsWithVideo));
  }

  public synchronized void ensureServiceStartedFromForeground() {
    if (isServiceBound || !hasActiveCall()) {
      return;
    }
    if (activeSession.isIncoming && !activeSession.answerInProgress) {
      return;
    }
    if (!hasMicrophonePermission()) {
      return;
    }
    Log.d(TAG, "Starting service from foreground context");
    startAndBindService();
  }

  private @NonNull String getSafeName(@Nullable String name) {
    return TextUtils.isEmpty(name) ? appContext.getString(R.string.unnamed) : name;
  }

  private void showIncomingCallNotification(@NonNull String callerName, Icon callerIcon) {
    // Check notification permission
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (!hasNotificationPermission()) {
        Log.w(TAG, "POST_NOTIFICATIONS permission not granted, cannot show notification");
        return;
      }
    }

    // Check full screen intent permission on Android 14+
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      if (!canUseFullScreenIntent()) {
        Log.w(TAG, "Full screen intent permission not granted, notification will appear normally");
      }
    }

    // Answer intent
    Intent answerIntent = new Intent(this.appContext, CallActivity.class);
    answerIntent.setAction(CallActivity.ACTION_ANSWER_CALL);
    answerIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);

    PendingIntent answerPendingIntent =
        PendingIntent.getActivity(
            this.appContext,
            PI_ANSWER,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    // Decline intent
    Intent declineIntent = new Intent(this.appContext, CallActionReceiver.class);
    declineIntent.setAction(CallActivity.ACTION_DECLINE_CALL);

    PendingIntent declinePendingIntent =
        PendingIntent.getBroadcast(
            this.appContext,
            PI_DECLINE,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    // Full screen intent
    Intent fullScreenIntent = new Intent(this.appContext, CallActivity.class);
    fullScreenIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

    PendingIntent fullScreenPendingIntent =
        PendingIntent.getActivity(
            this.appContext,
            PI_FULLSCREEN,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    Notification.Builder builder;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      // Android 12+, CallStyle
      Person caller =
          new Person.Builder().setName(callerName).setIcon(callerIcon).setImportant(true).build();

      builder =
          new Notification.Builder(this.appContext, CHANNEL_ID_INCOMING)
              .setSmallIcon(R.drawable.icon_notification)
              .setContentTitle("Incoming call")
              .setContentText("Incoming call from " + callerName)
              .setStyle(
                  Notification.CallStyle.forIncomingCall(
                          caller, declinePendingIntent, answerPendingIntent)
                      .setIsVideo(activeSession.startsWithVideo))
              .addPerson(caller)
              .setFullScreenIntent(fullScreenPendingIntent, true)
              .setOngoing(true)
              .setCategory(Notification.CATEGORY_CALL);
    } else {
      // Android 8-12: Notification with actions
      builder =
          new Notification.Builder(this.appContext, CHANNEL_ID_INCOMING)
              .setSmallIcon(R.drawable.icon_notification)
              .setContentTitle("Incoming call")
              .setContentText("Incoming call from " + callerName)
              .setFullScreenIntent(fullScreenPendingIntent, true)
              .setOngoing(true)
              .setColorized(true)
              .setCategory(Notification.CATEGORY_CALL)
              .addAction(
                  new Notification.Action.Builder(
                          Icon.createWithResource(this.appContext, R.drawable.baseline_call_end_24),
                          "Decline",
                          declinePendingIntent)
                      .build())
              .addAction(
                  new Notification.Action.Builder(
                          Icon.createWithResource(this.appContext, R.drawable.baseline_call_24),
                          "Answer",
                          answerPendingIntent)
                      .build());
    }

    Notification notification = builder.build();
    notification.flags |= Notification.FLAG_INSISTENT;
    notificationManager.notify(NOTIFICATION_ID_CALL, notification);
  }

  private Notification buildOngoingCallNotification(
      String statusText, @NonNull String displayName, Icon icon) {
    Intent activityIntent = new Intent(this.appContext, CallActivity.class);
    activityIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);

    Intent hangupIntent = new Intent(this.appContext, CallActionReceiver.class);
    hangupIntent.setAction(CallActivity.ACTION_HANGUP_CALL);

    PendingIntent hangupPendingIntent =
        PendingIntent.getBroadcast(
            this.appContext,
            PI_HANGUP,
            hangupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    PendingIntent contentIntent =
        PendingIntent.getActivity(
            this.appContext,
            PI_ONGOING_CONTENT,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    Notification.Builder builder;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      Person person =
          new Person.Builder().setName(displayName).setIcon(icon).setImportant(true).build();

      builder =
          new Notification.Builder(this.appContext, CHANNEL_ID_ONGOING)
              .setSmallIcon(R.drawable.icon_notification)
              .setContentTitle("Ongoing call")
              .setContentText(statusText)
              .setContentIntent(contentIntent)
              .setStyle(Notification.CallStyle.forOngoingCall(person, hangupPendingIntent))
              .addPerson(person)
              .setOngoing(true)
              .setCategory(Notification.CATEGORY_CALL);
    } else {
      builder =
          new Notification.Builder(this.appContext, CHANNEL_ID_ONGOING)
              .setSmallIcon(R.drawable.icon_notification)
              .setContentTitle("Ongoing call")
              .setContentText(statusText)
              .setContentIntent(contentIntent)
              .setOngoing(true)
              .setColorized(true)
              .setCategory(Notification.CATEGORY_CALL)
              .addAction(
                  new Notification.Action.Builder(
                          Icon.createWithResource(this.appContext, R.drawable.baseline_call_end_24),
                          "Hang up",
                          hangupPendingIntent)
                      .build());
    }

    return builder.build();
  }

  private void showOrUpdateOngoingNotification(String statusText) {
    if (callService == null) {
      Log.w(TAG, "Cannot show notification, service not ready");
      return;
    }

    // Check notification permission
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (!hasNotificationPermission()) {
        Log.w(TAG, "POST_NOTIFICATIONS permission not granted, cannot update notification");
        return;
      }
    }

    String name = getSafeName(displayName.getValue());
    Icon icon = displayIcon.getValue();

    Notification notification = buildOngoingCallNotification(statusText, name, icon);
    callService.startForegroundWithNotification(NOTIFICATION_ID_CALL, notification);

    Log.d(TAG, "Ongoing notification shown/updated: " + statusText);
  }

  private void launchCallActivity() {
    Intent intent = new Intent(this.appContext, CallActivity.class);
    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    this.appContext.startActivity(intent);

    Log.d(TAG, "Launching CallActivity, hasActiveViewModel: " + (activeCallViewModel != null));
  }

  public synchronized void setActiveCallViewModel(CallViewModel viewModel) {
    this.activeCallViewModel = viewModel;
  }

  public synchronized void clearActiveCallViewModel() {
    this.activeCallViewModel = null;
  }

  private synchronized CallSession findSession(int accId, int callId) {
    for (CallSession s : sessions) {
      if (s.matches(accId, callId)) return s;
    }
    return null;
  }

  private synchronized boolean isLive(CallSession s) {
    return s != null && sessions.contains(s);
  }

  public synchronized boolean hasActiveCall() {
    return activeSession != null;
  }

  public synchronized boolean hasOngoingCall() {
    if (activeSession == null) return false;

    PeerConnection.PeerConnectionState state = connectionState.getValue();
    return state != null && state != PeerConnection.PeerConnectionState.NEW;
  }

  public synchronized boolean isIncomingCall() {
    return activeSession != null && activeSession.isIncoming;
  }

  public synchronized boolean isStartsWithVideo() {
    return activeSession != null && activeSession.startsWithVideo;
  }

  public synchronized boolean isAnswerInProgress() {
    return activeSession != null && activeSession.answerInProgress;
  }

  public synchronized void setStartsWithVideo(boolean startsWithVideo) {
    if (activeSession != null) activeSession.startsWithVideo = startsWithVideo;
  }

  // Permission helpers

  public boolean hasMicrophonePermission() {
    return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
        == PackageManager.PERMISSION_GRANTED;
  }

  public boolean hasCameraPermission() {
    return ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA)
        == PackageManager.PERMISSION_GRANTED;
  }

  public boolean hasMediaPermissions() {
    return hasMicrophonePermission() && hasCameraPermission();
  }

  @RequiresApi(api = Build.VERSION_CODES.TIRAMISU)
  public boolean hasNotificationPermission() {
    return ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
        == PackageManager.PERMISSION_GRANTED;
  }

  @RequiresApi(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  public boolean canUseFullScreenIntent() {
    NotificationManager notificationManager =
        (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
    return notificationManager != null && notificationManager.canUseFullScreenIntent();
  }

  private void showPermissionNeededNotification(String callerName) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (!hasNotificationPermission()) {
        Log.w(TAG, "Cannot show permission-needed notification: no notification permission");
        return;
      }
    }

    Intent activityIntent = new Intent(appContext, CallActivity.class);
    activityIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

    PendingIntent contentIntent =
        PendingIntent.getActivity(
            appContext,
            PI_FULLSCREEN,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

    String title = appContext.getString(R.string.call_with, callerName);
    String text = appContext.getString(R.string.call_grant_mic_permission);

    Notification.Builder builder =
        new Notification.Builder(appContext, CHANNEL_ID_INCOMING)
            .setSmallIcon(R.drawable.icon_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setFullScreenIntent(contentIntent, true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL);

    notificationManager.notify(NOTIFICATION_ID_CALL, builder.build());

    Log.d(TAG, "Showing permission-needed notification");
  }

  public void answerAfterPermissions() {
    Log.d(TAG, "answerAfterPermissions");

    String callerName = getSafeName(displayName.getValue());
    showOrUpdateOngoingNotification(appContext.getString(R.string.call_with, callerName));

    startMediaCapture();

    mainHandler.post(
        () -> {
          LiveData<Boolean> mediaReady = getMediaCaptureReady();

          if (Boolean.TRUE.equals(mediaReady.getValue())) {
            answerWebRTC();
            return;
          }

          answerMediaObserver =
              new Observer<Boolean>() {
                @Override
                public void onChanged(Boolean ready) {
                  if (Boolean.TRUE.equals(ready)) {
                    mediaReady.removeObserver(this);
                    answerMediaObserver = null;
                    answerWebRTC();
                  }
                }
              };
          mediaReady.observeForever(answerMediaObserver);
        });
  }
}
