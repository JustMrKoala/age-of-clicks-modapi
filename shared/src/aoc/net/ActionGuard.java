package aoc.net;

import com.badlogic.gdx.Gdx;
import com.esotericsoftware.kryonet.Connection;
import ru.ius.david.cgs.CountryData;
import ru.ius.david.cgs.WarManager;
import ru.ius.david.cgs.game.CountryState;
import ru.ius.david.cgs.game.GameManager;
import ru.ius.david.cgs.game.InputAction;
import ru.ius.david.cgs.game.PlayerState;
import ru.ius.david.cgs.game.actions.ClickAttackAction;
import ru.ius.david.cgs.game.actions.SelectCountryAction;
import ru.ius.david.cgs.multiplayer.GameServer;
import ru.ius.david.cgs.multiplayer.NetworkProtocol;

import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Looks at players' actions on the host before {@code GameServer.handleMessage} checks them itself. */
public final class ActionGuard {
    /** Countries players gave up by choosing another; released on the game thread. */
    private static final Queue<Integer> released = new ConcurrentLinkedQueue<>();

    private ActionGuard() {}

    /** Start of {@code GameServer.handleMessage} (network thread). */
    public static void check(GameServer server, Connection c, Object message) {
        if (!(message instanceof NetworkProtocol.InputMessage in) || in.actions == null) return;
        NetworkProtocol.PlayerInfo p = server.getPlayers().get(c.getID());
        if (p == null) return;
        try {
            for (Iterator<InputAction> it = in.actions.iterator(); it.hasNext(); ) {
                InputAction a = it.next();
                if (a instanceof ClickAttackAction attack) limitPower(p, attack);
                else if (a instanceof SelectCountryAction select && !acceptChoice(server, p, select)) it.remove();
            }
        } catch (RuntimeException e) {
            Gdx.app.log("MP", "Could not check actions of " + p.playerName + ": " + e);
        }
    }

    /**
     * An attack click is worth click power x (1 + weapons factories / 2) x 100 x army efficiency, so
     * it passes the game's fixed limit of 1000 after a few upgrades and every attack was thrown away.
     * The limit now grows with the country; the margin covers breakthroughs, bonuses and an upgrade
     * the player's game already counted.
     */
    private static void limitPower(NetworkProtocol.PlayerInfo p, ClickAttackAction a) {
        float max = 1000f;
        GameManager gm = GameManager.getInstance();
        WarManager wm = gm.getWarManager();
        CountryData cd = wm == null ? null : wm.getCountryData(p.selectedColorKey);
        PlayerState ps = cd == null ? null : gm.getPlayerStateForCountry(cd.name);
        CountryState cs = cd == null ? null : gm.getWorldCountries().get(cd.name);
        if (ps != null) max = Math.max(max, ps.getClickGoldPower() * (1f + ps.getWeaponsFactoryLevel() * 0.5f) * 1000f);
        if (cs != null) max = Math.max(max, cs.getClickGoldPower() * (1f + cs.getWeaponsFactoryLevel() * 0.5f) * 1000f);
        if (a.power > max) a.power = max;
    }

    /**
     * The game sends the chosen country when a player presses Ready, but plays the country that is
     * selected when the match begins. A player who clicked another one in between was refused every
     * action for the rest of the match. The client does announce its final country at the start, only
     * that message was refused too (it still names a placeholder country as its sender).
     */
    private static boolean acceptChoice(GameServer server, NetworkProtocol.PlayerInfo p, SelectCountryAction a) {
        if (a.playerId != p.playerId) return true; // the game refuses and reports this itself
        a.sourceCountryName = null;
        int before = p.selectedColorKey;
        if (a.colorKey == before) return false; // known
        WarManager wm = GameManager.getInstance().getWarManager();
        if (wm == null || wm.getCountryData(a.colorKey) == null) return false;
        for (NetworkProtocol.PlayerInfo o : server.getPlayers().values()) {
            if (o != p && o.selectedColorKey == a.colorKey) {
                Gdx.app.log("MP", p.playerName + " wants a country that " + o.playerName + " already plays");
                return false;
            }
        }
        if (before != -1) {
            // Only as the match begins; not a way to change sides later.
            if (server.getCurrentTick() > START_TICKS) return false;
            released.add(before);
        }
        Gdx.app.log("MP", p.playerName + " plays #" + Integer.toHexString(a.colorKey) + " instead of #" + Integer.toHexString(before));
        return true;
    }

    /** Server ticks (about a second each) in which a changed choice still counts: slow computers start late. */
    private static final int START_TICKS = 60;

    private static Field playerStates;

    /** Start of {@code GameServer.update} (game thread): the computer takes over the countries given up. */
    public static void beforeUpdate() {
        for (Integer key; (key = released.poll()) != null; ) {
            GameManager gm = GameManager.getInstance();
            WarManager wm = gm.getWarManager();
            CountryData cd = wm == null ? null : wm.getCountryData(key);
            if (cd == null) continue;
            wm.removeHumanPlayerColor(key);
            try {
                if (playerStates == null) {
                    playerStates = GameManager.class.getDeclaredField("playerStates");
                    playerStates.setAccessible(true);
                }
                ((Map<?, ?>) playerStates.get(gm)).remove(cd.name);
            } catch (ReflectiveOperationException e) {
                Gdx.app.log("MP", "Could not hand " + cd.name + " back to the computer: " + e);
            }
        }
    }
}
