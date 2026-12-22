package aoc.net;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.utils.I18NBundle;
import ru.ius.david.cgs.game.GameManager;
import ru.ius.david.cgs.game.LanguageManager;
import ru.ius.david.cgs.game.SettingsManager;
import ru.ius.david.cgs.multiplayer.NetworkProtocol;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * One language for country names in a match. The game uses a country's translated name as its key,
 * in the world, in every snapshot and in every action, and each computer loads those names in its own
 * language. An English client then finds none of a Russian server's countries: no gold, no
 * days of its own country, and its actions end up at a placeholder country. So each player tells its
 * language when joining, and a client loads the names in the host's language (player 0). What the
 * player reads stays in their own language: the game translates by country tag for display.
 */
public final class MatchLanguage {
    /** Added to the join request's graphics quality (which nothing reads): MARK + 100 * language + quality + 1. */
    private static final int MARK = 710_000;

    /** Language code of the host of the match we are in, null when unknown (then our own is used, as in the plain game). */
    private static volatile String host;

    private MatchLanguage() {}

    public static int joinQuality(SettingsManager s) {
        return MARK + 100 * s.getLanguageIndex() + Math.max(0, Math.min(98, s.getGraphicsQuality() + 1));
    }

    /** The language a player joined with, or null when their loader is too old to tell. */
    public static String of(NetworkProtocol.PlayerInfo p) {
        int i = (p.graphicsQuality - MARK) / 100;
        return p.graphicsQuality < MARK || i >= SettingsManager.SUPPORTED_LANGUAGES.length ? null : SettingsManager.SUPPORTED_LANGUAGES[i];
    }

    public static void onConnecting() { host = null; }

    public static void onLobby(NetworkProtocol.LobbyState s) { if (s != null) read(s.players); }

    public static void onStart(NetworkProtocol.GameStartMessage m) { if (m != null) read(m.players); }

    private static void read(List<NetworkProtocol.PlayerInfo> players) {
        if (players == null) return;
        // By id: the "host" label can be on another entry (the lobby's creator).
        for (NetworkProtocol.PlayerInfo p : players) {
            if (p == null || p.playerId != 0) continue;
            String lang = of(p);
            if (lang != null && !lang.equals(host)) {
                host = lang;
                Gdx.app.log("MP", "Country names in this match: " + lang);
            }
        }
    }

    /** The match's language when it differs from ours, else null. */
    private static String foreign() {
        String h = host;
        return h == null || !GameManager.getInstance().isNetworkMode() || h.equalsIgnoreCase(LanguageManager.getCurrentLanguage()) ? null : h;
    }

    // ---- stand-ins for LanguageManager in WarManager.loadCountryNames ----

    public static String getLangSuffix() {
        String lang = foreign();
        return lang == null ? LanguageManager.getLangSuffix() : suffix(lang);
    }

    public static boolean has(String key) {
        String lang = foreign();
        return lang == null ? LanguageManager.has(key) : lookup(lang, key) != null;
    }

    public static String get(String key) {
        String lang = foreign();
        if (lang == null) return LanguageManager.get(key);
        String v = lookup(lang, epochKey(key));
        if (v == null) v = lookup(lang, key);
        return v == null ? key : v;
    }

    /** As in {@code LanguageManager.getLangSuffix()}. */
    static String suffix(String lang) {
        return switch (lang) {
            case "RU" -> "Rus";
            case "EN" -> "Eng";
            case "ZH_TW" -> "ZhTw";
            default -> lang.charAt(0) + lang.substring(1).toLowerCase(Locale.ROOT);
        };
    }

    private static String bundleLang;
    private static I18NBundle bundle;

    private static synchronized String lookup(String lang, String key) {
        try {
            if (!lang.equals(bundleLang)) {
                Locale locale = lang.equals("ZH_TW") ? new Locale("zh", "TW") : new Locale(lang.toLowerCase(Locale.ROOT));
                bundle = I18NBundle.createBundle(Gdx.files.internal("i18n/Bundle"), locale, "UTF-8");
                bundleLang = lang;
            }
            return bundle.get(key);
        } catch (RuntimeException missing) {
            return null;
        }
    }

    private static String epochKey(String key) {
        try {
            Method year = LanguageManager.class.getDeclaredMethod("getCurrentScenarioYear");
            year.setAccessible(true);
            return LanguageManager.getEpochSubstitutedKey(key, (int) year.invoke(null));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return key;
        }
    }
}
