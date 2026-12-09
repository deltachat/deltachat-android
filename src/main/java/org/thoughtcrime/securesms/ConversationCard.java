package org.thoughtcrime.securesms;

import android.content.Context;
import android.text.TextUtils;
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
import java.util.ArrayList;
import java.util.List;
import org.thoughtcrime.securesms.connect.DcHelper;

final class ConversationCard {
  private static final String TAG = "ConversationCard";

  static final boolean ONE_TO_ONE_FIRST_CONTACT_ONLY = false;
  static final boolean KEEP_NO_MESSAGE_TEXT = false;
  static final boolean ACTIONS_NEW_CHAT_ONLY = true;

  private static final int FIRST_CONTACT_MAX_MSGS = 10;
  private static final int NEW_CHAT_MAX_MSGS = 10;
  private static final int MAX_SHARED_CHAT_NAMES = 2;

  final @NonNull DcChat chat;
  final @Nullable DcContact contact;
  final @Nullable int[] members;
  final @NonNull String description;
  final @NonNull String sharedChats;
  final boolean showAddMembers;
  final boolean showSetDescription;
  final boolean showQrInvite;

  private ConversationCard(
      @NonNull DcChat chat,
      @Nullable DcContact contact,
      @Nullable int[] members,
      @NonNull String description,
      @NonNull String sharedChats,
      boolean showAddMembers,
      boolean showSetDescription,
      boolean showQrInvite) {
    this.chat = chat;
    this.contact = contact;
    this.members = members;
    this.description = description;
    this.sharedChats = sharedChats;
    this.showAddMembers = showAddMembers;
    this.showSetDescription = showSetDescription;
    this.showQrInvite = showQrInvite;
  }

  static boolean shouldShow(
      @NonNull DcContext dcContext, @NonNull DcChat chat, @NonNull int[] msgIds) {
    if (!chat.isEncrypted() || chat.isSelfTalk() || chat.isDeviceTalk()) {
      return false;
    }
    switch (chat.getType()) {
      case DcChat.DC_CHAT_TYPE_GROUP:
      case DcChat.DC_CHAT_TYPE_OUT_BROADCAST:
      case DcChat.DC_CHAT_TYPE_IN_BROADCAST:
        return true;
      case DcChat.DC_CHAT_TYPE_SINGLE:
        return !ONE_TO_ONE_FIRST_CONTACT_ONLY
            || chat.isContactRequest()
            || hasOnlyInfoMessages(dcContext, msgIds);
      default:
        return false;
    }
  }

  private static boolean hasOnlyInfoMessages(@NonNull DcContext dcContext, @NonNull int[] msgIds) {
    if (msgIds.length > FIRST_CONTACT_MAX_MSGS) {
      return false;
    }
    for (int msgId : msgIds) {
      if (!dcContext.getMsg(msgId).isInfo()) {
        return false;
      }
    }
    return true;
  }

  private static boolean isNewChat(@NonNull DcChat chat, int msgCount) {
    return !ACTIONS_NEW_CHAT_ONLY || chat.isUnpromoted() || msgCount <= NEW_CHAT_MAX_MSGS;
  }

  @WorkerThread
  static @Nullable ConversationCard build(@NonNull Context context, int chatId, int msgCount) {
    DcContext dcContext = DcHelper.getContext(context);
    DcChat chat = dcContext.getChat(chatId);
    if (chat.getId() == 0) {
      return null;
    }
    switch (chat.getType()) {
      case DcChat.DC_CHAT_TYPE_GROUP:
        return buildGroup(context, dcContext, chat, msgCount);
      case DcChat.DC_CHAT_TYPE_SINGLE:
        return buildOneToOne(context, dcContext, chat);
      case DcChat.DC_CHAT_TYPE_OUT_BROADCAST:
      case DcChat.DC_CHAT_TYPE_IN_BROADCAST:
        return buildChannel(context, dcContext, chat, msgCount);
      default:
        return null;
    }
  }

  private static ConversationCard buildGroup(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat, int msgCount) {
    int[] members = dcContext.getChatContacts(chat.getId());
    boolean showActions = chat.canSend() && chat.isEncrypted() && isNewChat(chat, msgCount);
    String description = loadDescription(context, dcContext, chat);

    return new ConversationCard(
        chat,
        null,
        members,
        description,
        "",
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
        status != null ? status.trim() : "",
        loadSharedChats(context, dcContext, chat.getId(), contact.getId()),
        false,
        false,
        false);
  }

  private static ConversationCard buildChannel(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull DcChat chat, int msgCount) {
    boolean showActions = chat.isOutBroadcast() && chat.canSend() && isNewChat(chat, msgCount);
    int[] members = chat.isOutBroadcast() ? dcContext.getChatContacts(chat.getId()) : null;
    String description = loadDescription(context, dcContext, chat);

    return new ConversationCard(
        chat,
        null,
        members,
        description,
        "",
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
    List<String> names = new ArrayList<>();
    int total = 0;
    for (int i = 0; i < chatlist.getCnt(); i++) {
      int sharedChatId = chatlist.getChatId(i);
      if (sharedChatId == currentChatId) {
        continue;
      }
      total++;
      if (names.size() < MAX_SHARED_CHAT_NAMES) {
        names.add(dcContext.getChat(sharedChatId).getName());
      }
    }

    if (total == 0) {
      return context.getString(R.string.chat_card_no_shared_chats);
    }
    String joined = TextUtils.join(", ", names);
    int more = total - names.size();
    if (more == 0) {
      return context.getString(R.string.chat_card_shared_chats, joined);
    }
    return context
        .getResources()
        .getQuantityString(R.plurals.chat_card_shared_chats_and_more, more, joined, more);
  }
}
