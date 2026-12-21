package org.thoughtcrime.securesms;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import java.io.PrintWriter;
import java.io.StringWriter;

public class CrashReportActivity extends Activity {
  private static final String CRASH_SUBJECT = "crash_subject";
  private static final String CRASH_MESSAGE = "crash_message";
  private static final int MAX_MESSAGE_LENGTH = 100000;
  private static final long MIN_REPORT_INTERVAL_MS = 10000; // 10s

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    String subject = getIntent().getStringExtra(CRASH_SUBJECT);
    String message = getIntent().getStringExtra(CRASH_MESSAGE);
    if (subject != null && message != null) {
      Intent intent = new Intent(android.content.Intent.ACTION_SEND);
      intent.setType("text/plain");
      intent.putExtra(android.content.Intent.EXTRA_SUBJECT, subject);
      intent.putExtra(Intent.EXTRA_TEXT, subject + "\n\n" + message);
      intent.putExtra(Intent.EXTRA_EMAIL, new String[] {"delta-android@merlinux.eu"});
      startActivity(Intent.createChooser(intent, subject));
    }
    finish();
  }

  public static void startFor(Context context, Throwable throwable) {
    StringWriter stringWriter = new StringWriter();
    throwable.printStackTrace(new PrintWriter(stringWriter, true));
    String errorMsg =
        "Android " + Build.VERSION.RELEASE + ":\n" + stringWriter.getBuffer().toString();
    errorMsg = limitSize(errorMsg);
    String subject =
        context.getString(R.string.app_name)
            + " "
            + BuildConfig.VERSION_NAME
            + "-"
            + BuildConfig.FLAVOR
            + " Crash Report";

    Intent intent = new Intent(context, CrashReportActivity.class);
    intent.putExtra(CRASH_SUBJECT, subject);
    intent.putExtra(CRASH_MESSAGE, errorMsg);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    context.startActivity(intent);
  }

  public static boolean shouldStartReport(Context context) {
    SharedPreferences prefs = context.getSharedPreferences("crash_report", Context.MODE_PRIVATE);
    long now = System.currentTimeMillis();
    long last = prefs.getLong("last_crash", 0);
    // commit() is used instead of apply() because thread is about to die
    prefs.edit().putLong("last_crash", now).commit();
    return last == 0 || now - last >= MIN_REPORT_INTERVAL_MS;
  }

  private static String limitSize(String text) {
    if (text.length() <= MAX_MESSAGE_LENGTH) {
      return text;
    }
    String marker = "\n[...]\n";
    int keep = MAX_MESSAGE_LENGTH / 2;
    return text.substring(0, keep) + marker + text.substring(text.length() - keep);
  }

  /** Returns true if this is the ":crash" process. */
  public static boolean isCrashProcess(ApplicationContext context) {
    String processName = null;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      processName = ApplicationContext.getProcessName();
    } else {
      ActivityManager activityManager =
          (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
      if (activityManager != null && activityManager.getRunningAppProcesses() != null) {
        for (ActivityManager.RunningAppProcessInfo info :
            activityManager.getRunningAppProcesses()) {
          if (info.pid == Process.myPid()) {
            processName = info.processName;
            break;
          }
        }
      }
    }
    return processName != null && processName.endsWith(":crash");
  }
}
