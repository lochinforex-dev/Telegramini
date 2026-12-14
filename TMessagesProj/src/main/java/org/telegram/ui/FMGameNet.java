package org.telegram.ui;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Plays shashka / chess with a friend through a private Telegram chat.
 *
 * A message carries a hidden code (a few invisible characters) after its visible text. The code holds only numbers:
 * what kind of message it is, the game, and for a move the two squares. Nothing in it is ever executed.
 * Everything that is read is checked: wrong length, wrong checksum, unknown game, wrong person, an illegal move
 * or a move out of turn are simply ignored. An invitation from somebody who is not in the contacts is ignored too.
 */
public class FMGameNet implements NotificationCenter.NotificationCenterDelegate {

    public static final int T_INVITE = 1, T_ACCEPT = 2, T_DECLINE = 3, T_MOVE = 4, T_RESIGN = 5, T_CANCEL = 6;
    public static final int ST_WAITING = 0, ST_INVITED = 1, ST_ACTIVE = 2, ST_ENDED = 3;

    /** The prefix that marks the hidden code (it differs from the profile badge marker). */
    private static final String PREFIX = "\u2063\u2063\u2063\u2063";
    private static final char[] DIGITS = {'\u200B', '\u200C', '\u2063', '\u2060'};
    private static final int MAX_HEX = 40;

    public static class Game {
        public int id;
        public int type; // FMGameActivity.CHECKERS / CHESS
        public long opp;
        public String oppName = "";
        public int color; // my color: 1 white, -1 black
        public int status;
        public int resigned; // color that resigned, 0 none
        public long time;
        public ArrayList<int[]> moves = new ArrayList<>(); // {from, to, promo}

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("t", type);
            o.put("o", opp);
            o.put("n", oppName);
            o.put("c", color);
            o.put("s", status);
            o.put("r", resigned);
            o.put("d", time);
            StringBuilder sb = new StringBuilder();
            for (int[] m : moves) {
                sb.append(m[0]).append(',').append(m[1]).append(',').append(m[2]).append(';');
            }
            o.put("m", sb.toString());
            return o;
        }

        static Game fromJson(JSONObject o) {
            Game g = new Game();
            g.id = o.optInt("id");
            g.type = o.optInt("t");
            g.opp = o.optLong("o");
            g.oppName = o.optString("n", "");
            g.color = o.optInt("c", 1);
            g.status = o.optInt("s");
            g.resigned = o.optInt("r");
            g.time = o.optLong("d");
            String m = o.optString("m", "");
            if (m.length() > 0) {
                for (String part : m.split(";")) {
                    String[] p = part.split(",");
                    if (p.length == 3) {
                        g.moves.add(new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])});
                    }
                }
            }
            return g;
        }

        public int turnColor() {
            return moves.size() % 2 == 0 ? 1 : -1;
        }
    }

    public interface Listener {
        void onGameChanged(Game g);
    }

    private static boolean started;
    private static FMGameNet instance;
    private static final ArrayList<Game> games = new ArrayList<>();
    private static boolean loaded;
    private static Listener listener;
    /** id of the game whose screen is open now (0 = none) */
    public static int viewing;
    private static final Random rnd = new Random();
    private static final java.util.HashMap<Long, Long> lastInviteAt = new java.util.HashMap<>();
    private static final java.util.HashSet<Integer> shownInvites = new java.util.HashSet<>();
    private static final java.util.HashSet<Integer> toldCancelled = new java.util.HashSet<>();

    public static void setListener(Listener l) {
        listener = l;
    }

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    // ------------------------------------------------------------------ start

    /** Called once from the chat list; later calls do nothing. */
    public static void start() {
        // Online play with Telegram friends is switched off: nothing listens to chat messages any more.
        if (true) {
            return;
        }
        if (started) {
            return;
        }
        started = true;
        instance = new FMGameNet();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            NotificationCenter.getInstance(a).addObserver(instance, NotificationCenter.didReceiveNewMessages);
            NotificationCenter.getInstance(a).addObserver(instance, NotificationCenter.messageReceivedByServer);
        }
    }

    // ------------------------------------------------------------------ storage

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("fm_games_net", Context.MODE_PRIVATE);
    }

    private static synchronized void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        games.clear();
        try {
            JSONArray arr = new JSONArray(prefs().getString("games", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                games.add(Game.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    public static synchronized void save() {
        try {
            // keep the list short: the 30 newest
            while (games.size() > 30) {
                games.remove(0);
            }
            JSONArray arr = new JSONArray();
            for (Game g : games) {
                arr.put(g.toJson());
            }
            prefs().edit().putString("games", arr.toString()).apply();
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    public static synchronized List<Game> list() {
        load();
        return new ArrayList<>(games);
    }

    public static synchronized Game find(int id) {
        load();
        for (Game g : games) {
            if (g.id == id) {
                return g;
            }
        }
        return null;
    }

    public static synchronized void remove(int id) {
        load();
        for (int i = 0; i < games.size(); i++) {
            if (games.get(i).id == id) {
                games.remove(i);
                break;
            }
        }
        save();
    }

    private static boolean blockedInvites(long uid) {
        return prefs().getBoolean("stop_" + uid, false);
    }

    public static void setBlockedInvites(long uid, boolean b) {
        prefs().edit().putBoolean("stop_" + uid, b).apply();
    }

    // ------------------------------------------------------------------ the hidden code

    private static int check(String hex) {
        int s = 17;
        for (int i = 0; i < hex.length(); i++) {
            s = (s * 31 + Character.digit(hex.charAt(i), 16) + 1) & 0xFF;
        }
        return s;
    }

    private static String hex(int v, int n) {
        String s = Integer.toHexString(v);
        while (s.length() < n) {
            s = "0" + s;
        }
        return s.substring(s.length() - n);
    }

    /**
     * payload: kind(1) game(1) id(8) then data; a 2 digit checksum goes at the end.
     * The hidden code is put right after the FIRST visible character, never at the end of the message:
     * Telegram's server cuts invisible characters off the start and the end of a message.
     */
    private static String encode(String visible, String payload) {
        if (visible.length() < 2) {
            visible = visible + "\u265F";
        }
        String full = payload + hex(check(payload), 2);
        StringBuilder sb = new StringBuilder(visible.substring(0, 1)).append(PREFIX);
        for (int i = 0; i < full.length(); i++) {
            int d = Character.digit(full.charAt(i), 16);
            sb.append(DIGITS[(d >> 2) & 3]).append(DIGITS[d & 3]);
        }
        sb.append(visible.substring(1));
        return sb.toString();
    }

    /** Returns the payload hex without the checksum, or null when anything is wrong. */
    static String decode(String text) {
        if (text == null || text.length() > 600) {
            return null;
        }
        int at = text.indexOf(PREFIX);
        if (at < 0) {
            return null;
        }
        int pos = at + PREFIX.length();
        int end = pos;
        while (end < text.length() && digitIndex(text.charAt(end)) >= 0) {
            end++;
        }
        int n = end - pos;
        if (n <= 0 || n % 2 != 0 || n > MAX_HEX * 2 + 4) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = pos; i < end; i += 2) {
            sb.append(Character.forDigit(digitIndex(text.charAt(i)) * 4 + digitIndex(text.charAt(i + 1)), 16));
        }
        String full = sb.toString();
        if (full.length() < 12) {
            return null;
        }
        String payload = full.substring(0, full.length() - 2);
        if (!hex(check(payload), 2).equals(full.substring(full.length() - 2))) {
            return null;
        }
        return payload;
    }

    private static int digitIndex(char c) {
        for (int i = 0; i < 4; i++) {
            if (DIGITS[i] == c) {
                return i;
            }
        }
        return -1;
    }

    private static int num(String s, int from, int len) {
        return Integer.parseInt(s.substring(from, from + len), 16);
    }

    // ------------------------------------------------------------------ sending

    private static void send(int account, long dialogId, String text, boolean silent) {
        SendMessagesHelper.SendMessageParams p = SendMessagesHelper.SendMessageParams.of(text, dialogId);
        if (silent) {
            p.notify = false;
        }
        SendMessagesHelper.getInstance(account).sendMessage(p);
    }

    private static String head(int kind, Game g) {
        return hex(kind, 1) + hex(g.type, 1) + hex(g.id, 8);
    }

    private static String gameName(int type) {
        return type == FMGameActivity.CHECKERS ? tr("Shashka", "Шашки", "Checkers") : tr("Shaxmat", "Шахматы", "Chess");
    }

    /** Sends an invitation and returns the new game (or null when the person cannot be invited). */
    public static Game invite(int account, TLRPC.User user, int type) {
        if (user == null || user.bot || user.self || user.id <= 0) {
            return null;
        }
        load();
        if (hasOpen()) {
            return null;
        }
        synchronized (FMGameNet.class) {
            for (int i = games.size() - 1; i >= 0; i--) {
                if (games.get(i).status == ST_ENDED) {
                    games.remove(i);
                }
            }
        }
        Game g = new Game();
        g.id = 1 + rnd.nextInt(0x7FFFFFFE);
        g.type = type;
        g.opp = user.id;
        g.oppName = nameOf(user);
        g.color = 1; // the one who invites plays white
        g.status = ST_WAITING;
        g.time = System.currentTimeMillis();
        synchronized (FMGameNet.class) {
            games.add(g);
        }
        save();
        TLRPC.User me = UserConfig.getInstance(account).getCurrentUser();
        String myName = me == null ? "" : nameOf(me);
        String visible = (type == FMGameActivity.CHECKERS ? "\u26AB " : "\u265F ")
                + tr("O'ynash uchun FastMessenger'ni Play Market'dan o'rnatishingiz mumkin.",
                "\u0414\u043b\u044f \u0438\u0433\u0440\u044b \u043c\u043e\u0436\u043d\u043e \u0443\u0441\u0442\u0430\u043d\u043e\u0432\u0438\u0442\u044c FastMessenger \u0438\u0437 Play Market.",
                "To play, you can install FastMessenger from Play Market.");
        send(account, user.id, encode(visible, head(T_INVITE, g)), false);
        return g;
    }

    /** true while I have a game that is waiting for an answer or is being played */
    public static synchronized boolean hasOpen() {
        load();
        for (Game g : games) {
            if (g.status == ST_WAITING || g.status == ST_ACTIVE) {
                return true;
            }
        }
        return false;
    }

    /** I take my invitation back before the friend answered */
    public static void cancel(int account, Game g) {
        // Nothing is sent: a friend with ordinary Telegram would only see a stray piece in the chat.
        // If the friend (with FastMessenger) answers this invitation later, he is told it was cancelled.
        remove(g.id);
    }

    public static void accept(int account, Game g) {
        g.status = ST_ACTIVE;
        g.color = -1;
        save();
        send(account, g.opp, encode("\u265F", head(T_ACCEPT, g)), true);
    }

    public static void decline(int account, Game g) {
        send(account, g.opp, encode("\u265F", head(T_DECLINE, g)), true);
        remove(g.id);
    }

    public static void sendMove(int account, Game g, int from, int to, int promo) {
        int seq = g.moves.size();
        g.moves.add(new int[]{from, to, promo});
        save();
        String payload = head(T_MOVE, g) + hex(seq, 2) + hex(from, 2) + hex(to, 2) + hex(promo, 1);
        send(account, g.opp, encode("\u265F", payload), true);
    }

    public static void resign(int account, Game g) {
        g.resigned = g.color;
        g.status = ST_ENDED;
        save();
        send(account, g.opp, encode("\u265F", head(T_RESIGN, g)), true);
    }

    private static String nameOf(TLRPC.User u) {
        String f = u.first_name == null ? "" : u.first_name;
        String l = u.last_name == null ? "" : u.last_name;
        // the badge marker is invisible; strip every zero width character from the shown name
        String n = (f + " " + l).replaceAll("[\\u200B-\\u200F\\u2060-\\u2064\\uFEFF]", "").trim();
        if (n.length() > 30) {
            n = n.substring(0, 30);
        }
        return n;
    }

    // ------------------------------------------------------------------ position helpers

    /** Plays a game's moves from the start. Returns {FMCheckers or FMChess} in the right slot. */
    public static FMCheckers replayCheckers(Game g) {
        FMCheckers pos = new FMCheckers();
        for (int[] m : g.moves) {
            FMCheckers.Move mv = pickChecker(pos, m[0], m[1]);
            if (mv == null) {
                break;
            }
            pos.apply(mv);
        }
        return pos;
    }

    public static FMChess replayChess(Game g) {
        FMChess pos = new FMChess();
        for (int[] m : g.moves) {
            int mv = pickChess(pos, m[0], m[1], m[2]);
            if (mv < 0) {
                break;
            }
            pos = pos.make(mv);
        }
        return pos;
    }

    public static FMCheckers.Move pickChecker(FMCheckers pos, int from, int to) {
        for (FMCheckers.Move m : pos.moves()) {
            if (m.from() == from && m.to() == to) {
                return m;
            }
        }
        return null;
    }

    public static int pickChess(FMChess pos, int from, int to, int promo) {
        int fallback = -1;
        for (int m : pos.legalMoves()) {
            if (FMChess.from(m) == from && FMChess.to(m) == to) {
                if (FMChess.promo(m) == promo) {
                    return m;
                }
                if (fallback < 0) {
                    fallback = m;
                }
            }
        }
        return promo == 0 ? fallback : -1;
    }

    // ------------------------------------------------------------------ receiving

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        try {
            if (id == NotificationCenter.didReceiveNewMessages) {
                if (args.length < 2 || !(args[0] instanceof Long) || !(args[1] instanceof ArrayList)) {
                    return;
                }
                long did = (Long) args[0];
                if (did <= 0) {
                    return; // private chats only
                }
                ArrayList<?> arr = (ArrayList<?>) args[1];
                for (Object o : arr) {
                    if (o instanceof MessageObject) {
                        onMessage(account, did, (MessageObject) o);
                    }
                }
            } else if (id == NotificationCenter.messageReceivedByServer) {
                // my own control and move messages are not kept in my chat
                if (args.length >= 3 && args[0] instanceof Integer && args[1] instanceof Integer && args[2] instanceof TLRPC.Message) {
                    TLRPC.Message m = (TLRPC.Message) args[2];
                    long to = 0;
                    if (args.length > 3 && args[3] instanceof Long) {
                        to = (Long) args[3];
                    }
                    if (to <= 0 && m.dialog_id > 0) {
                        to = m.dialog_id;
                    }
                    if (to <= 0 && m.peer_id != null) {
                        to = m.peer_id.user_id;
                    }
                    if (m.out && m.message != null && m.message.contains(PREFIX) && to > 0) {
                        String p = decode(m.message);
                        if (p != null && p.length() > 0) {
                            deleteLocal(account, to, (Integer) args[1]);
                        }
                    }
                }
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static final java.util.HashSet<String> deletedKeys = new java.util.HashSet<>();

    private static void deleteLocal(int account, long did, int msgId) {
        if (!deletedKeys.add(account + ":" + did + ":" + msgId)) {
            return; // already removed
        }
        ArrayList<Integer> ids = new ArrayList<>();
        ids.add(msgId);
        MessagesController.getInstance(account).deleteMessages(ids, null, null, did, 0, false, 0);
    }

    private void onMessage(int account, long did, MessageObject mo) {
        if (mo == null || mo.messageOwner == null || mo.isOut()) {
            return;
        }
        String text = mo.messageOwner.message;
        if (text == null || !text.contains(PREFIX)) {
            return;
        }
        String p = decode(text);
        if (p == null || p.length() < 10) {
            return;
        }
        int kind = num(p, 0, 1);
        int type = num(p, 1, 1);
        int gid = num(p, 2, 8);
        if (type != FMGameActivity.CHECKERS && type != FMGameActivity.CHESS) {
            return;
        }
        // a message older than a day is not an invitation to act on
        int now = (int) (System.currentTimeMillis() / 1000);
        if (mo.messageOwner.date > 0 && now - mo.messageOwner.date > 24 * 3600) {
            return;
        }
        final int msgId = mo.getId();
        load();
        if (kind == T_INVITE) {
            if (p.length() != 10) {
                return;
            }
            if (onInvite(account, did, gid, type)) {
                deleteLocal(account, did, msgId); // an invitation I understood leaves no text in my chat
            }
            return;
        }
        // every control message of the game is removed from my chat at once, whatever happens next
        deleteLocal(account, did, msgId);
        Game g = find(gid);
        if (g == null && (kind == T_ACCEPT || kind == T_MOVE) && !toldCancelled.contains(gid)) {
            // an answer to an invitation I took back: only a FastMessenger user can send this, so tell him
            toldCancelled.add(gid);
            Game gone = new Game();
            gone.id = gid;
            gone.type = type;
            gone.opp = did;
            send(account, did, encode("\u265F", head(T_CANCEL, gone)), true);
            deleteLocal(account, did, msgId);
            return;
        }
        if (g == null || g.opp != did || g.type != type) {
            return; // not a game of mine with this person
        }
        boolean changed = false;
        if (kind == T_CANCEL && (g.status == ST_INVITED || (g.status == ST_ACTIVE && g.moves.isEmpty())) && p.length() == 10) {
            final String who = g.oppName;
            remove(g.id);
            deleteLocal(account, did, msgId);
            AndroidUtilities.runOnUIThread(() -> {
                toast(tr(who + " taklifni bekor qildi.", who + " отменил приглашение.", who + " cancelled the invitation."));
                if (listener != null) {
                    listener.onGameChanged(null);
                }
            });
            return;
        }
        if (kind == T_ACCEPT && g.status == ST_WAITING && p.length() == 10) {
            g.status = ST_ACTIVE;
            changed = true;
        } else if (kind == T_DECLINE && g.status == ST_WAITING && p.length() == 10) {
            g.status = ST_ENDED;
            g.resigned = 0;
            changed = true;
            AndroidUtilities.runOnUIThread(() -> toast(tr("Do'stingiz taklifni rad etdi.", "Друг отклонил приглашение.", "Your friend declined the invitation.")));
        } else if (kind == T_RESIGN && g.status == ST_ACTIVE && p.length() == 10) {
            g.resigned = -g.color;
            g.status = ST_ENDED;
            changed = true;
        } else if (kind == T_MOVE && g.status == ST_ACTIVE && p.length() == 10 + 2 + 2 + 2 + 1) {
            int seq = num(p, 10, 2), from = num(p, 12, 2), to = num(p, 14, 2), promo = num(p, 16, 1);
            if (seq == g.moves.size() && g.turnColor() == -g.color && from < 64 && to < 64 && promo < 8) {
                boolean ok;
                if (type == FMGameActivity.CHECKERS) {
                    FMCheckers pos = replayCheckers(g);
                    ok = pos.result() == 0 && pickChecker(pos, from, to) != null;
                } else {
                    FMChess pos = replayChess(g);
                    ok = pos.result() == 0 && pickChess(pos, from, to, promo) >= 0;
                }
                if (ok) {
                    g.moves.add(new int[]{from, to, promo});
                    changed = true;
                }
            }
        }
        // control messages never stay in the chat
        deleteLocal(account, did, msgId);
        if (changed) {
            save();
            final Game gg = g;
            final int what = kind;
            AndroidUtilities.runOnUIThread(() -> {
                if (listener != null) {
                    listener.onGameChanged(gg);
                }
                if (viewing != gg.id) {
                    tell(account, gg, what); // the game screen is not open: tell the person
                }
            });
        }
    }

    private boolean onInvite(int account, long did, int gid, int type) {
        // only people from my contacts, and only when I have not asked to stop their invitations
        if (ContactsController.getInstance(account).contactsDict.get(did) == null) {
            return false;
        }
        if (blockedInvites(did)) {
            return false;
        }
        if (org.telegram.messenger.PrivateChatController.getInstance().isLocked(did)) {
            return false; // a person from "Maxfiy chatlar" must not pop up on the screen
        }
        if (hasOpen()) {
            // one game at a time: the inviter is told "no" quietly
            Game busy = new Game();
            busy.id = gid;
            busy.type = type;
            busy.opp = did;
            send(account, did, encode("\u265F", head(T_DECLINE, busy)), true);
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = lastInviteAt.get(did);
        if (last != null && now - last < 60_000L) {
            return false; // at most one invitation a minute from one person
        }
        if (find(gid) != null || shownInvites.contains(gid)) {
            return false;
        }
        lastInviteAt.put(did, now);
        shownInvites.add(gid);
        TLRPC.User u = MessagesController.getInstance(account).getUser(did);
        final Game g = new Game();
        g.id = gid;
        g.type = type;
        g.opp = did;
        g.oppName = u == null ? "" : nameOf(u);
        g.color = -1;
        g.status = ST_INVITED;
        g.time = now;
        synchronized (FMGameNet.class) {
            games.add(g);
        }
        save();
        AndroidUtilities.runOnUIThread(() -> showInvite(account, g));
        return true;
    }

    public static void showInvite(int account, Game g) {
        BaseFragment f = LaunchActivity.getLastFragment();
        if (f == null || f.getParentActivity() == null) {
            return; // it stays in the list of invitations
        }
        AlertDialog.Builder b = new AlertDialog.Builder(f.getParentActivity());
        b.setTitle(gameName(g.type) + tr(" taklifi", " — приглашение", " invitation"));
        b.setMessage(tr(g.oppName + " sizni o'ynashga taklif qildi.", g.oppName + " приглашает вас сыграть.", g.oppName + " invited you to play."));
        b.setPositiveButton(tr("Qabul qilish", "Принять", "Accept"), (d, w) -> {
            accept(account, g);
            f.presentFragment(new FMGameActivity(g.id));
        });
        b.setNegativeButton(tr("Rad etish", "Отклонить", "Decline"), (d, w) -> decline(account, g));
        b.setNeutralButton(tr("Bu odamdan kerak emas", "Не получать от него", "Stop invites from this person"), (d, w) -> {
            setBlockedInvites(g.opp, true);
            decline(account, g);
        });
        f.showDialog(b.create());
    }

    /** a short notice when something happens in a game while its screen is closed */
    private static void tell(int account, Game g, int kind) {
        String who = g.oppName.isEmpty() ? tr("Do'stingiz", "Друг", "Your friend") : g.oppName;
        BaseFragment f = LaunchActivity.getLastFragment();
        if (org.telegram.messenger.PrivateChatController.getInstance().isLocked(g.opp)) {
            return;
        }
        if (kind == T_RESIGN && f != null && f.getParentActivity() != null) {
            AlertDialog.Builder b = new AlertDialog.Builder(f.getParentActivity());
            b.setTitle(tr("Siz yutdingiz!", "Вы победили!", "You won!"));
            b.setMessage(tr(who + " taslim bo'ldi.", who + " сдался.", who + " resigned."));
            b.setPositiveButton(tr("Yopish", "Закрыть", "Close"), null);
            f.showDialog(b.create());
        }
    }

    private static void toast(String s) {
        try {
            android.widget.Toast.makeText(ApplicationLoader.applicationContext, s, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignore) {
        }
    }
}
