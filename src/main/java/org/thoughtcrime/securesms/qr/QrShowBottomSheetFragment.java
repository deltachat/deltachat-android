package org.thoughtcrime.securesms.qr;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.util.Util;

public class QrShowBottomSheetFragment extends BottomSheetDialogFragment {

  private static final String ARG_CHAT_ID = "chat_id";

  private QrShowView qrShowView;
  private boolean sheetConfigured;

  public static QrShowBottomSheetFragment newInstance(int chatId) {
    QrShowBottomSheetFragment fragment = new QrShowBottomSheetFragment();
    Bundle args = new Bundle();
    args.putInt(ARG_CHAT_ID, chatId);
    fragment.setArguments(args);
    return fragment;
  }

  @Override
  public int getTheme() {
    return R.style.QrShowBottomSheetDialog;
  }

  @Nullable
  @Override
  public View onCreateView(
      @NonNull LayoutInflater inflater,
      @Nullable ViewGroup container,
      @Nullable Bundle savedInstanceState) {
    return inflater.inflate(R.layout.qr_show_bottom_sheet, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
    super.onViewCreated(view, savedInstanceState);

    int chatId = getArguments() != null ? getArguments().getInt(ARG_CHAT_ID, 0) : 0;
    qrShowView = view.findViewById(R.id.qr_show_view);
    qrShowView.setBackground(null);
    qrShowView.setClipToOutline(false);
    qrShowView.setElevation(0);
    QrShowView.setBrightness(requireDialog().getWindow());
    qrShowView.bind(chatId, this::dismiss);
    qrShowView.activate();
    view.findViewById(R.id.menu_button).setOnClickListener(this::showMenu);
  }

  private void showMenu(View anchor) {
    PopupMenu popup = new PopupMenu(anchor.getContext(), anchor);
    Menu menu = popup.getMenu();
    menu.add(Menu.NONE, R.id.copy, Menu.NONE, R.string.menu_copy_to_clipboard);
    menu.add(Menu.NONE, R.id.withdraw, Menu.NONE, R.string.withdraw_qr_code);
    Util.redMenuItem(menu, R.id.withdraw);
    popup.setOnMenuItemClickListener(
        item -> {
          if (item.getItemId() == R.id.copy) {
            qrShowView.copyQrData();
          } else {
            qrShowView.withdrawQr();
          }
          return true;
        });
    popup.show();
  }

  @Override
  public void onStart() {
    super.onStart();

    BottomSheetDialog dialog = (BottomSheetDialog) getDialog();
    if (dialog == null) return;

    View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
    if (bottomSheet == null) return;

    BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(bottomSheet);
    behavior.setShouldRemoveExpandedCorners(false);

    if (!sheetConfigured) {
      sheetConfigured = true;

      int screenHeight = getResources().getDisplayMetrics().heightPixels;

      int topOffset = 0;
      View toolbar = requireActivity().findViewById(R.id.toolbar);
      if (toolbar != null) {
        int[] toolbarPosition = new int[2];
        toolbar.getLocationOnScreen(toolbarPosition);
        topOffset = toolbarPosition[1] + toolbar.getHeight();
      }

      ViewGroup.LayoutParams sheetParams = bottomSheet.getLayoutParams();
      sheetParams.height = screenHeight - topOffset;
      bottomSheet.setLayoutParams(sheetParams);

      behavior.setFitToContents(true);
      behavior.setSkipCollapsed(false);
      behavior.setPeekHeight(screenHeight / 2);
      behavior.setState(BottomSheetBehavior.STATE_COLLAPSED);

      qrShowView.trackSheet(
          bottomSheet,
          behavior,
          (state, parentHeight) -> {
            if (state == BottomSheetBehavior.STATE_COLLAPSED) {
              return parentHeight - behavior.getPeekHeight();
            }
            if (state == BottomSheetBehavior.STATE_EXPANDED) {
              return behavior.getExpandedOffset();
            }
            return -1;
          });

      int minPeekHeight = screenHeight / 2;
      int maxPeekHeight = screenHeight * 6 / 10; // 50% + 10%
      QrShowView showView = qrShowView;
      bottomSheet.addOnLayoutChangeListener(
          (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int peekHeight =
                Math.max(
                    minPeekHeight, Math.min(maxPeekHeight, showView.getPreferredVisibleHeight()));
            if (behavior.getPeekHeight() != peekHeight) {
              behavior.setPeekHeight(peekHeight);
            }
          });
    }

    bottomSheet.setBackground(QrShowView.createBackground(requireContext()));
    bottomSheet.setClipToOutline(true);
  }

  @Override
  public void onDestroyView() {
    if (qrShowView != null) {
      qrShowView.deactivate();
      qrShowView = null;
    }
    sheetConfigured = false;
    super.onDestroyView();
  }
}
