package org.thoughtcrime.securesms;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import org.thoughtcrime.securesms.components.ConversationCard;
import org.thoughtcrime.securesms.mms.GlideRequests;
import org.thoughtcrime.securesms.util.Util;

public class ConversationCardAdapter
    extends RecyclerView.Adapter<ConversationCardAdapter.CardViewHolder> {

  public interface Listener {
    void onAddMemberClicked();

    void onSetDescriptionClicked();

    void onAvatarClicked();

    void onQrInviteClicked();

    void onProfileClicked();
  }

  private static final long CARD_ITEM_ID = 1;

  private final @NonNull Context context;
  private final @NonNull GlideRequests glideRequests;
  private final @NonNull Listener listener;
  private @Nullable ConversationCard card;
  private int loadGeneration;

  public ConversationCardAdapter(
      @NonNull Context context, @NonNull GlideRequests glideRequests, @NonNull Listener listener) {
    this.context = context;
    this.glideRequests = glideRequests;
    this.listener = listener;
    setHasStableIds(true);
  }

  public boolean hasCard() {
    return card != null;
  }

  public void load(int chatId) {
    final int generation = ++loadGeneration;
    final Context appContext = context.getApplicationContext();
    Util.runOnAnyBackgroundThread(
        () -> {
          ConversationCard newCard = ConversationCard.build(appContext, chatId);
          Util.runOnMain(
              () -> {
                if (generation == loadGeneration) {
                  setCard(newCard);
                }
              });
        });
  }

  public void clear() {
    loadGeneration++;
    setCard(null);
  }

  private void setCard(@Nullable ConversationCard newCard) {
    boolean hadCard = card != null;
    card = newCard;
    if (hadCard && newCard == null) {
      notifyItemRemoved(0);
    } else if (!hadCard && newCard != null) {
      notifyItemInserted(0);
    } else if (newCard != null) {
      notifyItemChanged(0);
    }
  }

  @Override
  public int getItemCount() {
    return card != null ? 1 : 0;
  }

  @Override
  public long getItemId(int position) {
    return CARD_ITEM_ID;
  }

  @NonNull
  @Override
  public CardViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    View view =
        LayoutInflater.from(context).inflate(R.layout.conversation_item_card, parent, false);
    return new CardViewHolder(view);
  }

  @Override
  public void onBindViewHolder(@NonNull CardViewHolder holder, int position) {
    if (card != null) {
      holder.bind(card, glideRequests, listener);
    }
  }

  @Override
  public void onViewRecycled(@NonNull CardViewHolder holder) {
    holder.unbind(glideRequests);
  }

  static class CardViewHolder extends RecyclerView.ViewHolder {
    private final ProfileAvatarItem header;
    private final TextView subtitle;
    private final TextView sharedChats;
    private final View setDescription;
    private final TextView description;
    private final TextView explanation;
    private final View actions;
    private final View addMembers;
    private final View qrInvite;

    CardViewHolder(@NonNull View itemView) {
      super(itemView);
      header = itemView.findViewById(R.id.header);
      subtitle = itemView.findViewById(R.id.subtitle);
      setDescription = itemView.findViewById(R.id.set_description);
      description = itemView.findViewById(R.id.description);
      sharedChats = itemView.findViewById(R.id.shared_chats);
      explanation = itemView.findViewById(R.id.explanation);
      actions = itemView.findViewById(R.id.actions);
      addMembers = itemView.findViewById(R.id.add_members);
      qrInvite = itemView.findViewById(R.id.qr_invite);
    }

    void bind(
        @NonNull ConversationCard card,
        @NonNull GlideRequests glideRequests,
        @NonNull Listener listener) {
      unbind(glideRequests);
      header.set(glideRequests, card.chat, card.contact, card.members);
      header.setOnClickListener(v -> listener.onProfileClicked());
      boolean canEditAvatar = card.chat.isMultiUser() && card.chat.canSend();
      if (canEditAvatar && TextUtils.isEmpty(card.chat.getProfileImage())) {
        header.setBadge(
            R.drawable.ic_camera_alt_24,
            itemView.getContext().getResources().getColor(R.color.delta_accent));
      } else {
        header.hideBadge();
      }
      if (canEditAvatar) {
        header.setAvatarClickListener(v -> listener.onAvatarClicked());
      } else {
        header.setAvatarClickListener(v -> listener.onProfileClicked());
      }
      if (card.subtitle != null) {
        subtitle.setText(card.subtitle);
        subtitle.setVisibility(View.VISIBLE);
      }

      setTextOrHide(sharedChats, card.sharedChats);
      setDescription.setVisibility(card.showSetDescription ? View.VISIBLE : View.GONE);
      setDescription.setOnClickListener(v -> listener.onSetDescriptionClicked());
      setTextOrHide(description, card.description);
      setTextOrHide(explanation, card.explanation);

      addMembers.setVisibility(card.showAddMembers ? View.VISIBLE : View.GONE);
      addMembers.setOnClickListener(v -> listener.onAddMemberClicked());
      qrInvite.setVisibility(card.showQrInvite ? View.VISIBLE : View.GONE);
      qrInvite.setOnClickListener(v -> listener.onQrInviteClicked());

      boolean hasActions = card.showAddMembers || card.showQrInvite;
      actions.setVisibility(hasActions ? View.VISIBLE : View.GONE);
    }

    void unbind(@NonNull GlideRequests glideRequests) {
      header.unbind(glideRequests);
    }

    private static void setTextOrHide(TextView view, String text) {
      if (text.isEmpty()) {
        view.setVisibility(View.GONE);
      } else {
        view.setText(text);
        view.setVisibility(View.VISIBLE);
      }
    }
  }
}
