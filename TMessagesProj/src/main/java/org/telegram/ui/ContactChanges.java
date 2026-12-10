package org.telegram.ui;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.List;

/**
 * "Kontakt o'zgarishlari": keeps a short list of what the contacts changed (profile picture, username, phone).
 * The three hooks are called from MessagesController just before it applies the update to the user.
 * Only what the server tells the app is written down, nothing is hidden or read from other places.
 */
public final class ContactChanges {

    private ContactChanges() {
    }

    public static final int PHOTO = 1;
    public static final int USERNAME = 2;
    public static final int PHONE = 3;

    private static final int MAX = 300;
    private static final String PREFS = "contact_changes";

    public static class Entry {
        public long time;
        public long userId;
        public int type;
        public String oldValue = "";
        public String newValue = "";
        public String name = "";
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized List<Entry> load() {
        List<Entry> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs().getString("list", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Entry e = new Entry();
                e.time = o.optLong("t");
                e.userId = o.optLong("u");
                e.type = o.optInt("y");
                e.oldValue = o.optString("o");
                e.newValue = o.optString("n");
                e.name = o.optString("m");
                list.add(e);
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static synchronized void add(Entry e) {
        try {
            List<Entry> list = load();
            list.add(0, e);
            while (list.size() > MAX) {
                list.remove(list.size() - 1);
            }
            JSONArray arr = new JSONArray();
            for (Entry x : list) {
                JSONObject o = new JSONObject();
                o.put("t", x.time);
                o.put("u", x.userId);
                o.put("y", x.type);
                o.put("o", x.oldValue);
                o.put("n", x.newValue);
                o.put("m", x.name);
                arr.put(o);
            }
            prefs().edit().putString("list", arr.toString()).putInt("unseen", prefs().getInt("unseen", 0) + 1).apply();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void clear() {
        prefs().edit().remove("list").putInt("unseen", 0).apply();
    }

    /** How many changes were written since the list was opened the last time. */
    public static int unseen() {
        return prefs().getInt("unseen", 0);
    }

    public static void markSeen() {
        prefs().edit().putInt("unseen", 0).apply();
    }

    private static boolean tracked(TLRPC.User user) {
        return user != null && user.id != 0 && UserObject.isContact(user) && !UserObject.isUserSelf(user) && !user.bot;
    }

    private static Entry make(TLRPC.User user, int type) {
        Entry e = new Entry();
        e.time = System.currentTimeMillis();
        e.userId = user.id;
        e.type = type;
        String n = UserObject.getUserName(user);
        e.name = n == null ? "" : n;
        return e;
    }

    private static long photoId(TLRPC.UserProfilePhoto p) {
        return p == null ? 0 : p.photo_id;
    }

    private static String publicName(String single, List<TLRPC.TL_username> list) {
        if (single != null && !single.isEmpty()) {
            return single;
        }
        if (list != null) {
            for (TLRPC.TL_username u : list) {
                if (u != null && u.active && u.username != null && !u.username.isEmpty()) {
                    return u.username;
                }
            }
        }
        return "";
    }

    /** Call before user.photo is replaced. */
    public static void onPhoto(TLRPC.User user, TLRPC.UserProfilePhoto newPhoto) {
        try {
            if (!tracked(user)) {
                return;
            }
            long oldId = photoId(user.photo);
            long newId = photoId(newPhoto);
            if (oldId == newId) {
                return;
            }
            Entry e = make(user, PHOTO);
            e.newValue = newId == 0 ? "" : "1";
            add(e);
        } catch (Throwable ignored) {
        }
    }

    /** Call before the username of the user is replaced. */
    public static void onUsername(TLRPC.User user, List<TLRPC.TL_username> newNames) {
        try {
            if (!tracked(user)) {
                return;
            }
            String oldName = publicName(user.username, user.usernames);
            String newName = publicName(null, newNames);
            if (true || oldName.equals(newName)) { // usernames are not reported any more (they gave wrong results)
                return;
            }
            Entry e = make(user, USERNAME);
            e.oldValue = oldName;
            e.newValue = newName;
            add(e);
        } catch (Throwable ignored) {
        }
    }

    /** Call before the phone number of the user is replaced. */
    public static void onPhone(TLRPC.User user, String newPhone) {
        try {
            if (!tracked(user)) {
                return;
            }
            String oldPhone = user.phone == null ? "" : user.phone;
            String np = newPhone == null ? "" : newPhone;
            if (oldPhone.equals(np) || oldPhone.isEmpty()) {
                return;
            }
            Entry e = make(user, PHONE);
            e.oldValue = oldPhone;
            e.newValue = np;
            add(e);
        } catch (Throwable ignored) {
        }
    }

    /** Call when a full (not "min") copy of a user arrives from the server and replaces the old one. */
    public static void onUserReplaced(TLRPC.User oldUser, TLRPC.User newUser) {
        try {
            if (oldUser == null || newUser == null || oldUser == newUser || newUser.min || oldUser.min || !tracked(newUser)) {
                return;
            }
            if (!UserObject.isContact(oldUser)) {
                return;
            }
            if (photoId(oldUser.photo) != photoId(newUser.photo)) {
                Entry e = make(newUser, PHOTO);
                e.newValue = photoId(newUser.photo) == 0 ? "" : "1";
                add(e);
            }
            String oldName = publicName(oldUser.username, oldUser.usernames);
            String newName = publicName(newUser.username, newUser.usernames);
            // an old copy without a username is usually just an incomplete copy of the contact, not a real
            // change, so "no username -> username" is not reported here (a real change arrives as an update)
            if (false && !oldName.isEmpty() && !oldName.equals(newName)) {
                Entry e = make(newUser, USERNAME);
                e.oldValue = oldName;
                e.newValue = newName;
                add(e);
            }
            String op = oldUser.phone == null ? "" : oldUser.phone;
            String np = newUser.phone == null ? "" : newUser.phone;
            if (!op.isEmpty() && !np.isEmpty() && !op.equals(np)) {
                Entry e = make(newUser, PHONE);
                e.oldValue = op;
                e.newValue = np;
                add(e);
            }
        } catch (Throwable ignored) {
        }
    }
}
