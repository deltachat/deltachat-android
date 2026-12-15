package org.thoughtcrime.securesms.connect;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.util.concurrent.TimeUnit;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.notifications.NotificationCenter;
import org.thoughtcrime.securesms.service.FetchForegroundService;
import org.thoughtcrime.securesms.service.SendingForegroundService;
import org.thoughtcrime.securesms.service.SendingWaiter;

public class FetchWorker extends Worker {
  private static final String TAG = "FetchWorker";
  private static final long SENDING_MAX_RUNTIME_MS = 5 * 60 * 1000;

  /** With push notifications, use ~1h interval */
  public static final long WITH_PUSH_INTERVAL =
      PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS * 4;

  /** Without push notifications, use ~15min interval */
  public static final long WITHOUT_PUSH_INTERVAL =
      PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS * 4;

  /** Tag used for the periodic worker if push isn't available */
  private static final String periodicWorkTag = "FetchWorker";

  private static volatile long periodicInterval;

  private final @NonNull Context context;

  public FetchWorker(@NonNull Context context, @NonNull WorkerParameters params) {
    super(context, params);
    this.context = context;
  }

  // doWork() is called in a background thread;
  // once we return, Worker is considered to have finished and will be destroyed,
  // this does not necessarily mean, that the app is killed, we may or may not keep running,
  // therefore we do not stopIo() here.
  @Override
  public @NonNull Result doWork() {
    Log.i(TAG, "++++++++++++++++++ doWork() started ++++++++++++++++++");

    // getAccounts() blocks until ApplicationContext.onCreate() has finished,
    // which also started I/O. backgroundFetch() returns when fetching is done or timeout.
    FetchForegroundService.fetchStarted();
    // stop() on DC_EVENT_ACCOUNTS_BACKGROUND_FETCH_DONE
    if (!DcHelper.getAccounts(context).backgroundFetch(60)) {
      FetchForegroundService.stop(context);
    }

    // If there are still outgoing messages, keep running until the queue is drained.
    // Workers are stopped after 10 minutes, the next run resumes the queue.
    ForegroundDetector foregroundDetector = ForegroundDetector.getInstance();
    if ((foregroundDetector == null || foregroundDetector.isBackground())
        && !SendingWaiter.isSendingFinished(context)
        && SendingWaiter.tryStartSession()) {
      try {
        Log.i(TAG, "doWork(): sending not finished, continuing in foreground");
        setForegroundAsync(createSendingForegroundInfo()).get();
        SendingWaiter.awaitQueueEmpty(context, SENDING_MAX_RUNTIME_MS, null);
      } catch (Exception e) {
        Log.w(TAG, "Could not continue sending in foreground", e);
      } finally {
        SendingWaiter.endSession();
      }
    }

    Log.i(TAG, "++++++++++++++++++ doWork() will return ++++++++++++++++++");
    return Result.success();
  }

  private ForegroundInfo createSendingForegroundInfo() {
    SendingForegroundService.createNotificationChannel(context);
    Notification notification =
        new NotificationCompat.Builder(context, NotificationCenter.CH_SENDING)
            .setContentTitle(context.getString(R.string.sending))
            .setSmallIcon(R.drawable.notification_permanent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build();
    return new ForegroundInfo(
        NotificationCenter.ID_SENDING_WORKER,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
  }

  // Enqueues a one-time job that sends pending messages once the network is available again.
  public static void enqueueFlushJob(Context context) {
    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    OneTimeWorkRequest flushWorkRequest =
        new OneTimeWorkRequest.Builder(FetchWorker.class).setConstraints(constraints).build();
    WorkManager.getInstance(context)
        .enqueueUniqueWork("SendFlushWorker", ExistingWorkPolicy.KEEP, flushWorkRequest);
  }

  public static void enqueuePeriodic(Context context, long interval) {
    ExistingPeriodicWorkPolicy existingWorkPolicy;
    // Update the FetchWorker only if the interval is different
    if (FetchWorker.periodicInterval == interval) {
      existingWorkPolicy = ExistingPeriodicWorkPolicy.KEEP;
    } else {
      existingWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE;
    }
    FetchWorker.periodicInterval = interval;
    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    PeriodicWorkRequest fetchWorkRequest =
        new PeriodicWorkRequest.Builder(
                FetchWorker.class,
                interval, // usually 15 minutes
                TimeUnit.MILLISECONDS,
                PeriodicWorkRequest
                    .MIN_PERIODIC_FLEX_MILLIS, // the start may be preferred by up to 5 minutes,
                // so we run every 10-15 minutes
                TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build();
    WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(
            FetchWorker.periodicWorkTag, existingWorkPolicy, fetchWorkRequest);
  }
}
