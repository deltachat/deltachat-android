package org.thoughtcrime.securesms.components;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ImageView;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.constraintlayout.widget.ConstraintLayout;
import com.amulyakhare.textdrawable.TextDrawable;
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.mms.GlideRequests;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.util.ViewUtil;

public class AvatarView extends ConstraintLayout {

  private AvatarImageView avatarImage;
  private ImageView badgeImage;

  public AvatarView(Context context) {
    super(context);
    init();
  }

  public AvatarView(Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    init();
  }

  public AvatarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    init();
  }

  private void init() {
    inflate(getContext(), R.layout.avatar_view, this);

    avatarImage = findViewById(R.id.avatar_image);
    badgeImage = findViewById(R.id.badge_image);
  }

  public void setAvatar(
      @NonNull GlideRequests requestManager,
      @Nullable Recipient recipient,
      boolean quickContactEnabled) {
    avatarImage.setAvatar(requestManager, recipient, quickContactEnabled);
  }

  public void setImageDrawable(@Nullable Drawable drawable) {
    avatarImage.setImageDrawable(drawable);
  }

  public void setAvatarClickListener(OnClickListener listener) {
    avatarImage.setOnClickListener(listener);
  }

  public void setSeenRecently(boolean enabled) {
    if (enabled) {
      badgeImage.setImageDrawable(
          AppCompatResources.getDrawable(getContext(), R.drawable.ic_circle_status_online));
    }
    badgeImage.setVisibility(enabled ? View.VISIBLE : View.GONE);
  }

  public void setConnectivity(int connectivity) {
    if (connectivity >= DcContext.DC_CONNECTIVITY_CONNECTED
        || connectivity >= DcContext.DC_CONNECTIVITY_WORKING) {
      badgeImage.setVisibility(View.GONE);
      return;
    }

    final int id;
    if (connectivity >= DcContext.DC_CONNECTIVITY_CONNECTING) {
      id = R.color.status_dot_connecting;
    } else {
      id = R.color.status_dot_offline;
    }
    int size = ViewUtil.dpToPx(getContext(), 24);
    badgeImage.setImageDrawable(
        TextDrawable.builder()
            .beginConfig()
            .width(size)
            .height(size)
            .textColor(Color.WHITE)
            .fontSize(ViewUtil.dpToPx(getContext(), 23))
            .bold()
            .endConfig()
            .buildRound("", getResources().getColor(id)));
    badgeImage.setVisibility(View.VISIBLE);
  }

  public void setBadge(@DrawableRes int iconRes, @ColorInt int color) {
    int size = ViewUtil.dpToPx(getContext(), 24);
    Drawable dot = TextDrawable.builder().buildRound(" ", color);
    Drawable icon = AppCompatResources.getDrawable(getContext(), iconRes).mutate();
    LayerDrawable badge = new LayerDrawable(new Drawable[] {dot, icon});
    int inset = size / 4;
    badge.setLayerInset(1, inset, inset, inset, inset);
    badgeImage.setImageDrawable(badge);
    badgeImage.setVisibility(View.VISIBLE);
  }

  public void hideBadge() {
    badgeImage.setVisibility(View.GONE);
  }

  public void clear(@NonNull GlideRequests glideRequests) {
    avatarImage.clear(glideRequests);
  }
}
