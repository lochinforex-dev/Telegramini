package org.telegram.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

/**
 * Opens the "FastMessenger Helper" page (all logic is in TaqvimYordamchi) from the chat list row.
 * The trash button in the top bar clears the finished files kept in the chat.
 */
public class YordamchiActivity extends BaseFragment {

    private static final int CLEAR_ID = 1;

    private TaqvimYordamchi page;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        // no "Connecting..." in the title: this page works without internet
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle("FastMessenger Helper");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == CLEAR_ID) {
                    confirmClear();
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(CLEAR_ID, R.drawable.msg_delete);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        page = new TaqvimYordamchi(this, context,
                Theme.getColor(Theme.key_windowBackgroundWhiteBlackText),
                0xFF1F8A70,
                Theme.getColor(Theme.key_windowBackgroundGray));
        root.addView(page, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        fragmentView = root;
        return root;
    }

    private void confirmClear() {
        if (getParentActivity() == null || page == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(TaqvimYordamchi.tr("Tarixni tozalash", "Очистить историю", "Clear history"));
        builder.setMessage(TaqvimYordamchi.tr("Chatdagi barcha tayyor fayllar o'chiriladi. Yuklab olingan nusxalar telefonda qoladi.",
                "Все готовые файлы в чате будут удалены. Скачанные копии останутся на телефоне.",
                "All finished files in this chat will be deleted. Copies you already downloaded stay on the phone."));
        builder.setPositiveButton(TaqvimYordamchi.tr("O'chirish", "Удалить", "Delete"), (dialog, which) -> {
            if (page != null) {
                page.clearHistory();
            }
        });
        builder.setNegativeButton(TaqvimYordamchi.tr("Bekor qilish", "Отмена", "Cancel"), null);
        showDialog(builder.create());
    }
}
