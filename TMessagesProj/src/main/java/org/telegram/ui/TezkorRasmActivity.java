package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;

/**
 * Second step of "Tezkor rasm": the photo is taken, now choose contacts (private chats only, no groups).
 * The photo is sent to each chosen contact as a Telegram "view once" photo.
 */
public class TezkorRasmActivity extends BaseFragment {

    private static final int BLUE = 0xFF2481E0;
    private static final int ORANGE = 0xFFB86E00;
    private static final int ORANGE_BG = 0xFFFFF4DE;

    private final String photoPath;
    private final boolean permanent;
    private final ArrayList<Item> allContacts = new ArrayList<>();
    private final ArrayList<Item> shown = new ArrayList<>();
    private final HashSet<Long> selected = new HashSet<>();

    private RecyclerView list;
    private ContactsAdapter adapter;
    private TextView sendButton;
    private TextView emptyView;
    private boolean sending;

    /** One line of the list: a person, or (for the permanent photo) a group too. */
    private static class Item {
        long id;
        TLRPC.User user;
        TLRPC.Chat chat;
        String name = "";
        String username = "";
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("tezkor_rasm", Context.MODE_PRIVATE);
    }

    /** People chosen the last time: they are shown first and already ticked. */
    private HashSet<Long> loadLast() {
        HashSet<Long> set = new HashSet<>();
        try {
            String raw = prefs().getString(permanent ? "last_perm" : "last", "");
            for (String part : raw.split(",")) {
                if (!part.trim().isEmpty()) {
                    set.add(Long.parseLong(part.trim()));
                }
            }
        } catch (Throwable ignored) {
        }
        return set;
    }

    private void saveLast() {
        StringBuilder sb = new StringBuilder();
        for (Long id : selected) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(id);
        }
        prefs().edit().putString(permanent ? "last_perm" : "last", sb.toString()).apply();
    }

    public TezkorRasmActivity(String photoPath) {
        this(photoPath, false);
    }

    public TezkorRasmActivity(String photoPath, boolean permanent) {
        super();
        this.photoPath = photoPath;
        this.permanent = permanent;
    }

    private static String tr(String uz, String ru, String en) {
        return TezkorRasmFlow.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle(permanent ? tr("Doimiy rasm", "Обычное фото", "Regular photo") : tr("Tezkor rasm", "Быстрое фото", "Quick photo"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        loadContacts();
        int textColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        int grayColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        // top: small preview of the photo and a note
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(8), dp(14), dp(8));
        ImageView thumb = new ImageView(context);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setCornerRadius(dp(10));
        thumbBg.setColor(ORANGE_BG);
        thumb.setBackground(thumbBg);
        thumb.setClipToOutline(true);
        Bitmap preview = loadPreview();
        if (preview != null) {
            thumb.setImageBitmap(preview);
        }
        header.addView(thumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView note = new TextView(context);
        note.setText(permanent
                ? tr("Rasm oddiy yuboriladi va chatda qoladi. Chat va guruhlarni tanlashingiz mumkin.", "Фото отправится как обычное и останется в чате. Можно выбрать чаты и группы.", "The photo is sent as a regular photo and stays in the chat. You can pick chats and groups.")
                : tr("Rasm bir marta ko'riladi va ochilgach o'chadi.", "Фото можно открыть один раз, после просмотра оно исчезнет.", "The photo can be opened once, then it disappears."));
        note.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        note.setTextColor(ORANGE);
        note.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable noteBg = new GradientDrawable();
        noteBg.setCornerRadius(dp(12));
        noteBg.setColor(ORANGE_BG);
        note.setBackground(noteBg);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        noteLp.leftMargin = dp(12);
        header.addView(note, noteLp);
        root.addView(header, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76), Gravity.TOP));

        // search field
        EditText search = new EditText(context);
        search.setHint(permanent ? tr("Chatni qidirish", "Поиск чатов", "Search chats") : tr("Kontaktni qidirish", "Поиск контактов", "Search contacts"));
        search.setHintTextColor(grayColor);
        search.setTextColor(textColor);
        search.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setCornerRadius(dp(22));
        searchBg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
        search.setBackground(searchBg);
        FrameLayout.LayoutParams searchLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP);
        searchLp.topMargin = dp(80);
        searchLp.leftMargin = dp(14);
        searchLp.rightMargin = dp(14);
        root.addView(search, searchLp);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter(s == null ? "" : s.toString());
            }
        });

        // contacts list
        list = new RecyclerView(context);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(90));
        adapter = new ContactsAdapter(context);
        list.setAdapter(adapter);
        FrameLayout.LayoutParams listLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        listLp.topMargin = dp(130);
        root.addView(list, listLp);

        emptyView = new TextView(context);
        emptyView.setText(tr("Kontaktlar topilmadi", "Контакты не найдены", "No contacts found"));
        emptyView.setTextColor(grayColor);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        emptyView.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams emptyLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(emptyView, emptyLp);

        // send button
        sendButton = new TextView(context);
        sendButton.setTextColor(Color.WHITE);
        sendButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        sendButton.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        sendButton.setGravity(Gravity.CENTER);
        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setCornerRadius(dp(14));
        sendBg.setColor(BLUE);
        sendButton.setBackground(sendBg);
        sendButton.setOnClickListener(v -> send());
        FrameLayout.LayoutParams sendLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50), Gravity.BOTTOM);
        sendLp.leftMargin = dp(16);
        sendLp.rightMargin = dp(16);
        sendLp.bottomMargin = dp(16);
        root.addView(sendButton, sendLp);

        applyFilter("");
        updateSendButton();
        fragmentView = root;
        return root;
    }

    private Bitmap loadPreview() {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8;
            Bitmap b = BitmapFactory.decodeFile(photoPath, o);
            if (b == null) {
                return null;
            }
            int rotation = 0;
            try {
                int orientation = new ExifInterface(photoPath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (orientation == ExifInterface.ORIENTATION_ROTATE_90) {
                    rotation = 90;
                } else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) {
                    rotation = 180;
                } else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) {
                    rotation = 270;
                }
            } catch (Throwable ignored) {
            }
            if (rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotation);
                Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (r != b) {
                    b.recycle();
                }
                b = r;
            }
            return b;
        } catch (Throwable e) {
            return null;
        }
    }

    private Item userItem(TLRPC.User user) {
        Item it = new Item();
        it.id = user.id;
        it.user = user;
        String n = UserObject.getUserName(user);
        it.name = n == null ? "" : n;
        it.username = user.username == null ? "" : user.username;
        return it;
    }

    private void loadContacts() {
        allContacts.clear();
        HashSet<Long> seen = new HashSet<>();
        if (permanent) {
            // every chat of the chat list where the user may send a photo
            ArrayList<TLRPC.Dialog> dialogs = getMessagesController().getAllDialogs();
            for (int i = 0; i < dialogs.size(); i++) {
                TLRPC.Dialog d = dialogs.get(i);
                long id = d.id;
                if (id == 0 || DialogObject.isEncryptedDialog(id) || DialogObject.isFolderDialogId(id) || !seen.add(id)) {
                    continue;
                }
                if (DialogObject.isUserDialog(id)) {
                    TLRPC.User user = getMessagesController().getUser(id);
                    if (user == null || user.deleted || user.bot || user.id == 777000 || UserObject.isReplyUser(user)) {
                        continue;
                    }
                    allContacts.add(userItem(user));
                } else {
                    TLRPC.Chat chat = getMessagesController().getChat(-id);
                    if (chat == null || ChatObject.isForum(chat) || !ChatObject.canSendPhoto(chat) || ChatObject.isNotInChat(chat)) {
                        continue;
                    }
                    Item it = new Item();
                    it.id = id;
                    it.chat = chat;
                    it.name = chat.title == null ? "" : chat.title;
                    it.username = chat.username == null ? "" : chat.username;
                    allContacts.add(it);
                }
            }
        }
        ArrayList<TLRPC.TL_contact> contacts = ContactsController.getInstance(currentAccount).contacts;
        for (int i = 0; i < contacts.size(); i++) {
            TLRPC.User user = getMessagesController().getUser(contacts.get(i).user_id);
            if (user == null || user.deleted || user.bot || UserObject.isUserSelf(user) || user.id == 777000) {
                continue;
            }
            if (seen.add(user.id)) {
                allContacts.add(userItem(user));
            }
        }
        final HashSet<Long> last = loadLast();
        selected.clear();
        for (Item u : allContacts) {
            if (last.contains(u.id)) {
                selected.add(u.id);
            }
        }
        final boolean keepOrder = permanent;
        Collections.sort(allContacts, (a, b) -> {
            boolean la = last.contains(a.id);
            boolean lb = last.contains(b.id);
            if (la != lb) {
                return la ? -1 : 1;
            }
            if (keepOrder) {
                return 0; // the order of the chat list
            }
            return a.name.compareToIgnoreCase(b.name);
        });
    }

    private void applyFilter(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.getDefault());
        shown.clear();
        for (Item item : allContacts) {
            if (q.isEmpty()) {
                shown.add(item);
                continue;
            }
            if (item.name.toLowerCase(Locale.getDefault()).contains(q) || item.username.toLowerCase(Locale.getDefault()).contains(q)) {
                shown.add(item);
            }
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        if (emptyView != null) {
            emptyView.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void updateSendButton() {
        if (sendButton == null) {
            return;
        }
        int n = selected.size();
        sendButton.setText(String.format(Locale.US, tr("Yuborish (%d)", "Отправить (%d)", "Send (%d)"), n));
        sendButton.setAlpha(n > 0 && !sending ? 1f : 0.45f);
    }

    private void send() {
        if (sending || selected.isEmpty()) {
            return;
        }
        File photo = new File(photoPath);
        if (!photo.exists()) {
            Toast.makeText(getParentActivity(), tr("Rasm topilmadi", "Фото не найдено", "Photo not found"), Toast.LENGTH_LONG).show();
            return;
        }
        sending = true;
        saveLast();
        updateSendButton();
        for (Long dialogId : selected) {
            // ttl = view once: Telegram shows "tap to view", opens it one time and then deletes it
            SendMessagesHelper.prepareSendingPhoto(getAccountInstance(), photoPath, null, dialogId, null, null, null, null, null, null, null, permanent ? 0 : TezkorRasmFlow.ONCE_TTL, null, true, 0, 0, null);
        }
        if (getParentActivity() != null) {
            Toast.makeText(getParentActivity(), permanent ? tr("Rasm yuborildi", "Фото отправлено", "Photo sent") : tr("Tezkor rasm yuborildi", "Быстрое фото отправлено", "Quick photo sent"), Toast.LENGTH_SHORT).show();
        }
        finishFragment();
    }

    private class ContactsAdapter extends RecyclerView.Adapter<ContactsAdapter.Holder> {

        private final Context context;

        ContactsAdapter(Context context) {
            this.context = context;
        }

        class Holder extends RecyclerView.ViewHolder {
            final Row row;

            Holder(Row row) {
                super(row);
                this.row = row;
            }
        }

        @Override
        public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            Row row = new Row(context);
            row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62)));
            return new Holder(row);
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            final Item user = shown.get(position);
            holder.row.bind(user, selected.contains(user.id));
            holder.row.setOnClickListener(v -> {
                if (selected.contains(user.id)) {
                    selected.remove(user.id);
                } else {
                    selected.add(user.id);
                }
                notifyItemChanged(holder.getAdapterPosition());
                updateSendButton();
            });
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }
    }

    private class Row extends FrameLayout {

        private final BackupImageView avatar;
        private final AvatarDrawable avatarDrawable = new AvatarDrawable();
        private final TextView name;
        private final TextView check;

        Row(Context context) {
            super(context);
            avatar = new BackupImageView(context);
            avatar.setRoundRadius(dp(22));
            addView(avatar, new LayoutParams(dp(44), dp(44), Gravity.LEFT | Gravity.CENTER_VERTICAL));
            ((LayoutParams) avatar.getLayoutParams()).leftMargin = dp(14);

            name = new TextView(context);
            name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
            name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams nlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.CENTER_VERTICAL);
            nlp.leftMargin = dp(72);
            nlp.rightMargin = dp(60);
            addView(name, nlp);

            check = new TextView(context);
            check.setGravity(Gravity.CENTER);
            check.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            check.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            LayoutParams clp = new LayoutParams(dp(24), dp(24), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            clp.rightMargin = dp(18);
            addView(check, clp);
        }

        void bind(Item item, boolean checked) {
            if (item.user != null) {
                avatarDrawable.setInfo(currentAccount, item.user);
                avatar.setForUserOrChat(item.user, avatarDrawable);
            } else {
                avatarDrawable.setInfo(currentAccount, item.chat);
                avatar.setForUserOrChat(item.chat, avatarDrawable);
            }
            name.setText(item.name);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            if (checked) {
                bg.setColor(BLUE);
                check.setText("\u2713");
                check.setTextColor(Color.WHITE);
            } else {
                bg.setColor(Color.TRANSPARENT);
                bg.setStroke(dp(2), 0xFF9AA0A6);
                check.setText("");
            }
            check.setBackground(bg);
        }
    }
}
