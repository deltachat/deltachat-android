package org.thoughtcrime.securesms.qr;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcEvent;
import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGImageView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.shape.CornerFamily;
import com.google.android.material.shape.MaterialShapeDrawable;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcEventCenter;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.util.ThemeUtil;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

public class QrShowView extends FrameLayout implements DcEventCenter.DcEventDelegate {

  private static final String TAG = "QrShowView";

  public interface CloseListener {
    void onClose();
  }

  private int chatId;
  private int numJoiners;
  private boolean active;

  private DcContext dcContext;
  private DcEventCenter dcEventCenter;
  private CloseListener closeListener;
  private String inviteUrl;

  private SVGImageView qrImageView;
  private TextView instructionView;

  public QrShowView(@NonNull Context context) {
    this(context, null);
  }

  public QrShowView(@NonNull Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    init();
  }

  public QrShowView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    init();
  }

  private void init() {
    LayoutInflater.from(getContext()).inflate(R.layout.qr_show_view, this, true);

    qrImageView = findViewById(R.id.qrImage);
    GradientDrawable qrShape = new GradientDrawable();
    qrShape.setCornerRadius(ViewUtil.dpToPx(16));
    qrImageView.setBackground(qrShape);
    qrImageView.setClipToOutline(true);
    instructionView = findViewById(R.id.qr_show_instruction);

    findViewById(R.id.share_link_button).setOnClickListener(v -> shareInviteURL());

    setBackground(createBackground(getContext()));
    setClipToOutline(true);
    setElevation(ViewUtil.dpToPx(4));
  }

  public static MaterialShapeDrawable createBackground(@NonNull Context context) {
    MaterialShapeDrawable shapeDrawable = new MaterialShapeDrawable();
    shapeDrawable.setShapeAppearanceModel(
        shapeDrawable.getShapeAppearanceModel().toBuilder()
            .setTopLeftCorner(CornerFamily.ROUNDED, ViewUtil.dpToPx(18))
            .setTopRightCorner(CornerFamily.ROUNDED, ViewUtil.dpToPx(18))
            .build());

    // in light mode, use a darker background so that the white QR code stands out
    int bgColor = ThemeUtil.isDarkTheme(context) ? R.color.background_material_dark : R.color.gray5;
    shapeDrawable.setFillColor(ColorStateList.valueOf(context.getResources().getColor(bgColor)));
    return shapeDrawable;
  }

  public void bind(int chatId, @NonNull CloseListener closeListener) {
    this.chatId = chatId;
    this.closeListener = closeListener;
    if (active) {
      loadQr();
    }
  }

  public void activate() {
    if (active) return;

    active = true;
    numJoiners = 0;
    dcContext = DcHelper.getContext(getContext());
    dcEventCenter = DcHelper.getEventCenter(getContext());
    dcEventCenter.addObserver(DcContext.DC_EVENT_SECUREJOIN_INVITER_PROGRESS, this);
    setKeepScreenOn(true);

    loadQr();
  }

  public void deactivate() {
    if (!active) return;

    active = false;
    setKeepScreenOn(false);
    if (dcEventCenter != null) {
      dcEventCenter.removeObservers(this);
    }
  }

  public static void setBrightness(@Nullable Window window) {
    if (window == null) return;

    WindowManager.LayoutParams params = window.getAttributes();
    params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL;
    window.setAttributes(params);
  }

  public boolean isActive() {
    return active;
  }

  @Override
  protected void onDetachedFromWindow() {
    deactivate();
    super.onDetachedFromWindow();
  }

  private void loadQr() {
    try {
      bindIdentity();

      inviteUrl = dcContext.getSecurejoinQr(chatId);
      if (TextUtils.isEmpty(inviteUrl)) {
        throw new Exception("Empty secure-join QR payload");
      }

      String svgData = dcContext.createQrSvg(inviteUrl);
      if (TextUtils.isEmpty(svgData)) {
        throw new Exception("Empty QR SVG");
      }

      qrImageView.setSVG(SVG.getFromString(svgData));
    } catch (Exception e) {
      Log.e(TAG, "Cannot create secure-join QR", e);
      requestClose();
    }
  }

  private void bindIdentity() {
    String name;
    int instructionRes;

    if (chatId == 0) {
      name = DcHelper.get(getContext(), DcHelper.CONFIG_DISPLAY_NAME);
      if (name.isEmpty()) {
        name = getResources().getString(R.string.unnamed);
      }
      instructionRes = R.string.qrshow_join_contact_hint;
    } else {
      DcChat chat = dcContext.getChat(chatId);
      name = chat.getName();
      instructionRes =
          chat.getType() == DcChat.DC_CHAT_TYPE_GROUP
              ? R.string.qrshow_join_group_hint
              : R.string.qrshow_join_channel_hint;
    }

    instructionView.setText(getResources().getString(instructionRes, name));
  }

  public void setHiddenHeight(int hiddenHeight) {
    NestedScrollView scrollView = findViewById(R.id.qr_show_scroll);
    View content = findViewById(R.id.qr_show_content);

    int bottom = hiddenHeight + getBottomNavigation();
    if (scrollView.getPaddingBottom() != bottom) {
      scrollView.setPadding(0, 0, 0, bottom);
    }

    if (content.getHeight() == 0) return;

    int viewportHeight = scrollView.getHeight() - bottom;
    int availableWidth = content.getWidth() - content.getPaddingLeft() - content.getPaddingRight();
    int size =
        Math.max(ViewUtil.dpToPx(8), Math.min(availableWidth, viewportHeight - getNonQrHeight()));

    ViewGroup.LayoutParams params = qrImageView.getLayoutParams();
    if (params.height != size) {
      params.width = size;
      params.height = size;
      qrImageView.setLayoutParams(params);
    }
  }

  public int getPreferredVisibleHeight() {
    View content = findViewById(R.id.qr_show_content);
    if (content.getHeight() == 0) return 0;

    int availableWidth = content.getWidth() - content.getPaddingLeft() - content.getPaddingRight();
    return getNonQrHeight()
        + Math.min(availableWidth, ViewUtil.dpToPx(240))
        + getBottomNavigation();
  }

  private int getBottomNavigation() {
    WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
    if (ViewUtil.isEdgeToEdgeSupported() && insets != null) {
      return insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
    }
    return 0;
  }

  private int getNonQrHeight() {
    return findViewById(R.id.qr_show_content).getHeight()
        - qrImageView.getHeight()
        - findViewById(R.id.qr_show_top_space).getHeight()
        - findViewById(R.id.qr_show_bottom_space).getHeight();
  }

  private void shareInviteURL() {
    if (inviteUrl == null) return;

    try {
      String hint = getResources().getString(R.string.share_invite_link_hint);
      Intent intent = new Intent(Intent.ACTION_SEND);
      intent.setType("text/plain");
      intent.putExtra(Intent.EXTRA_TEXT, inviteUrl);
      if (Build.VERSION.SDK_INT < 35) { // SDK 35 = Android 15
        intent.putExtra(Intent.EXTRA_TITLE, hint); // hint above the shared text, Android 10-14
      }
      Intent chooser =
          Intent.createChooser(intent, hint); // hint in title, Android 5-9, ignored later
      chooser.putExtra(Intent.EXTRA_METADATA_TEXT, hint); // hint in subtitle, Android 15+
      getContext().startActivity(chooser);
    } catch (Exception e) {
      Log.e(TAG, "Failed to share invite URL", e);
    }
  }

  public void copyQrData() {
    Util.writeTextToClipboard(getContext(), inviteUrl);
    Toast.makeText(getContext(), R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
  }

  public void withdrawQr() {
    if (!active) return;

    Context context = getContext();
    String message;

    if (chatId == 0) {
      message = context.getString(R.string.withdraw_verifycontact_explain);
    } else {
      DcChat chat = dcContext.getChat(chatId);
      if (chat.getType() == DcChat.DC_CHAT_TYPE_GROUP) {
        message = context.getString(R.string.withdraw_verifygroup_explain, chat.getName());
      } else {
        message = context.getString(R.string.withdraw_joinbroadcast_explain, chat.getName());
      }
    }

    AlertDialog.Builder builder = new AlertDialog.Builder(context);
    builder.setTitle(R.string.withdraw_qr_code);
    builder.setMessage(message);
    builder.setPositiveButton(
        R.string.reset,
        (dialog, which) -> {
          dcContext.setConfigFromQr(dcContext.getSecurejoinQr(chatId));
          requestClose();
        });
    builder.setNegativeButton(R.string.cancel, null);

    AlertDialog dialog = builder.show();
    Util.redPositiveButton(dialog);
  }

  private void requestClose() {
    deactivate();
    if (closeListener != null) {
      closeListener.onClose();
    }
  }

  @Override
  public void handleEvent(@NonNull DcEvent event) {
    if (!active || event.getId() != DcContext.DC_EVENT_SECUREJOIN_INVITER_PROGRESS) {
      return;
    }

    int contactId = event.getData1Int();
    long progress = event.getData2Int();
    String msg = null;

    if (progress == 300) {
      msg =
          String.format(
              getResources().getString(R.string.qrshow_x_joining),
              dcContext.getContact(contactId).getDisplayName());
      numJoiners++;
    } else if (progress == 600) {
      msg =
          String.format(
              getResources().getString(R.string.qrshow_x_verified),
              dcContext.getContact(contactId).getDisplayName());
    } else if (progress == 800) {
      msg =
          String.format(
              getResources().getString(R.string.qrshow_x_has_joined_group),
              dcContext.getContact(contactId).getDisplayName());
    }

    if (msg != null) {
      Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
    }

    if (progress == 1000) {
      numJoiners--;
      if (numJoiners <= 0) {
        requestClose();
      }
    }
  }

  public interface SheetTop {
    int topForState(int state, int parentHeight);
  }

  public void trackSheet(
      @NonNull View sheet, @NonNull BottomSheetBehavior<?> behavior, @NonNull SheetTop sheetTop) {
    behavior.addBottomSheetCallback(
        new BottomSheetBehavior.BottomSheetCallback() {
          @Override
          public void onStateChanged(@NonNull View bottomSheet, int newState) {
            updateHiddenHeight(sheet, sheetTop, newState);
          }

          @Override
          public void onSlide(@NonNull View bottomSheet, float slideOffset) {}
        });
    sheet.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
            updateHiddenHeight(sheet, sheetTop, behavior.getState()));
  }

  private void updateHiddenHeight(@NonNull View sheet, @NonNull SheetTop sheetTop, int state) {
    int parentHeight = ((View) sheet.getParent()).getHeight();
    int top = sheetTop.topForState(state, parentHeight);
    if (top < 0) return;
    setHiddenHeight(Math.max(0, top + sheet.getHeight() - parentHeight));
  }
}
