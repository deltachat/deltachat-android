package org.thoughtcrime.securesms.components;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.RpcException;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcChatlist;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.util.Util;

public final class ConversationCard {
  private static final String TAG = "ConversationCard";

  public final @NonNull DcChat chat;
  public final @Nullable DcContact contact;
  public final @Nullable int[] members;
  public final @Nullable String subtitle;
  public final @NonNull String description;
  public final @NonNull String sharedChats;
  public final @NonNull String explanation;
  public final boolean showAddMembers;
  public final boolean showSetDescription;
  public final boolean showQrInvite;

  private ConversationCard(
      @NonNull DcChat chat,
      @Nullable DcContact contact,
      @Nullable int[] members,
      @Nullable String subtitle,
      @NonNull String description,
      @NonNull String sharedChats,
      @NonNull String explanation,
      boolean showAddMembers,
      boolean showSetDescription,
      boolean showQrInvite) {
    this.chat = chat;
    this.contact = contact;
    this.members = members;
    this.subtitle = subtitle;
    this.description = description;
    this.sharedChats = sharedChats;
    this.explanation = explanation;
    this.showAddMembers = showAddMembers;
    this.showSetDescription = showSetDescription;
    this.showQrInvite = showQrInvite;
  }

  public static boolean shouldShow(@NonNull DcChat chat) {
    if (chat.isSelfTalk() || chat.isDeviceTalk()) {
      return false;
    }
    switch (chat.getType()) {
      case DcChat.DC_CHAT_TYPE_SINGLE:
      case DcChat.DC_CHAT_TYPE_GROUP:
      case DcChat.DC_CHAT_TYPE_OUT_BROADCAST:
      case DcChat.DC_CHAT_TYPE_IN_BROADCAST:
        return true;
      default:
        return false;
    }
  }

  @WorkerThread
  public static @Nullable ConversationCard build(@NonNull Context context, int chatId) {
    DcContext dcContext = DcHelper.getContext(context);
    DcChat chat = dcContext.getChat(chatId);
    if (chat.getId() == 0) {
      return null;
    }
    switch (chat.getType()) {
      case DcChat.DC_CHAT_TYPE_GROUP:
        return buildGroup(context, dcContext, chat);
      case DcChat.DC_CHAT_TYPE_SINGLE:
        return buildOneToOne(context, dcContext, chat);
      case DcChat.DC_CHAT_TYPE_OUT_BROADCAST:
      case DcChat.DC_CHAT_TYPE_IN_BROADCAST:
        return buildChannel(context, dcContext, chat);
      default:
        return null;
    }
  }

  private static ConversationCard buildGroup(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat) {
    int[] members = dcContext.getChatContacts(chat.getId());
    boolean showActions = chat.canSend();
    String description = loadDescription(context, dcContext, chat);

    String subtitle = context.getString(R.string.tab_group);
    if (members.length > 1 || Util.contains(members, DcContact.DC_CONTACT_ID_SELF)) {
      subtitle =
          context.getString(
              R.string.chat_card_subtitle,
              subtitle,
              context
                  .getResources()
                  .getQuantityString(R.plurals.n_members, members.length, members.length));
    }

    return new ConversationCard(
        chat,
        null,
        members,
        subtitle,
        description,
        "",
        context.getString(R.string.chat_card_group_explain),
        showActions,
        showActions && description.isEmpty(),
        showActions);
  }

  private static @Nullable ConversationCard buildOneToOne(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat) {
    int[] contactIds = dcContext.getChatContacts(chat.getId());
    if (contactIds.length < 1) {
      return null;
    }
    DcContact contact = dcContext.getContact(contactIds[0]);
    String status = contact.getStatus();

    return new ConversationCard(
        chat,
        contact,
        null,
        null,
        status != null ? status.trim() : "",
        loadSharedChats(context, dcContext, chat.getId(), contact.getId()),
        "",
        false,
        false,
        false);
  }

  private static ConversationCard buildChannel(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat) {
    String description = loadDescription(context, dcContext, chat);
    String subtitle = context.getString(R.string.channel);

    if (!chat.isOutBroadcast()) {
      return new ConversationCard(
          chat, null, null, subtitle, description, "", "", false, false, false);
    }

    int[] members = dcContext.getChatContacts(chat.getId());
    boolean showActions = chat.canSend();
    subtitle =
        context.getString(
            R.string.chat_card_subtitle,
            subtitle,
            context
                .getResources()
                .getQuantityString(R.plurals.n_recipients, members.length, members.length));

    return new ConversationCard(
        chat,
        null,
        members,
        subtitle,
        description,
        "",
        context.getString(R.string.chat_card_channel_explain),
        false,
        showActions && description.isEmpty(),
        showActions);
  }

  private static @NonNull String loadDescription(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat) {
    try {
      Rpc rpc = DcHelper.getRpc(context);
      String description = rpc.getChatDescription(dcContext.getAccountId(), chat.getId());
      return description != null ? description.trim() : "";
    } catch (RpcException e) {
      Log.e(TAG, "RPC error loading chat description", e);
      return "";
    }
  }

  private static @NonNull String loadSharedChats(
      @NonNull Context context, @NonNull DcContext dcContext, int currentChatId, int contactId) {
    DcChatlist chatlist = dcContext.getChatlist(0, null, contactId);
    String firstName = null;
    int total = 0;
    for (int i = 0; i < chatlist.getCnt(); i++) {
      int sharedChatId = chatlist.getChatId(i);
      if (sharedChatId == currentChatId) {
        continue;
      }
      if (firstName == null) {
        firstName = dcContext.getChat(sharedChatId).getName();
      }
      total++;
    }

    if (firstName == null) {
      return context.getString(R.string.chat_card_no_shared_chats);
    }
    int more = total - 1;
    if (more == 0) {
      return context.getString(R.string.chat_card_shared_chats, firstName);
    }
    return context
        .getResources()
        .getQuantityString(R.plurals.chat_card_shared_chats_and_more, more, firstName, more);
  }
}
