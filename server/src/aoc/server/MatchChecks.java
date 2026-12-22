package aoc.server;

import ru.ius.david.cgs.CountryData;
import ru.ius.david.cgs.WarManager;
import ru.ius.david.cgs.game.CountryState;
import ru.ius.david.cgs.game.GameManager;
import ru.ius.david.cgs.game.InputAction;
import ru.ius.david.cgs.game.actions.ChangeSpeedAction;
import ru.ius.david.cgs.game.actions.ClickAttackAction;
import ru.ius.david.cgs.game.actions.ClickDiplomacyAction;
import ru.ius.david.cgs.game.actions.DeclareWarAction;
import ru.ius.david.cgs.game.actions.JustifyWarAction;
import ru.ius.david.cgs.game.actions.RequestPeaceAction;
import ru.ius.david.cgs.game.actions.SelectCountryAction;
import ru.ius.david.cgs.game.actions.SetResourceStockpileFloorAction;
import ru.ius.david.cgs.multiplayer.MultiplayerManager;
import ru.ius.david.cgs.multiplayer.WorldStateSnapshot;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What one {@link TestPlayer} does and checks in a {@link MatchTest}. A client shows its own clicks
 * at once whether the server took them or not, so results are read from the server's snapshots before
 * the client applies them, never from the client's own world.
 *
 * <ul>
 *   <li>attacker: justifies and declares war on the defender, attacks with a strong click, asks for peace.</li>
 *   <li>defender: sees that war and its land shrink.</li>
 *   <li>switcher: clicks another country after pressing Ready.</li>
 * </ul>
 */
final class MatchChecks {
    /** Two neighbours far from the switcher's countries, by tag, on the Napoleonic map. */
    private static final String ATTACKER = "FRA3", DEFENDER = "SPA3", FIRST_CHOICE = "SWE", FINAL_CHOICE = "RUS2";
    /** Attack clicks are worth this much after a few upgrades (seen in real matches: 1450 to 19125). */
    private static final float STRONG = 1500f;

    private final MultiplayerManager mp;
    private final String role;
    private final Map<String, String> results = new LinkedHashMap<>();
    private int myKey = -1, enemyKey = -1;
    private String myTag;
    private volatile boolean picked;
    private int step;
    private long stepSince = System.currentTimeMillis();

    // The server's view of this player's country, from the last snapshot.
    private int snapshots, seen;
    private long diplomacy, gold, pixels, enemyPixels;
    private boolean casusBelli, warListed, seesGold;
    private int day;
    private long before;

    MatchChecks(MultiplayerManager mp, String role) {
        this.mp = mp;
        this.role = role;
    }

    /** World loaded: choose a country and press Ready, as the pick menu does. */
    void pick() {
        myTag = role.equals("attacker") ? ATTACKER : role.equals("defender") ? DEFENDER : FIRST_CHOICE;
        myKey = keyOf(myTag);
        enemyKey = keyOf(role.equals("attacker") ? DEFENDER : ATTACKER);
        mp.selectCountry(myKey);
        mp.setReady(true);
        if (role.equals("switcher")) {
            // Clicks another country while waiting for the others; the game plays that one.
            myTag = FINAL_CHOICE;
            myKey = keyOf(myTag);
        }
        DedicatedServer.log("Picked " + name(myKey) + " (" + myTag + ") and pressed Ready");
        picked = true;
    }

    private static WarManager wars() { return GameManager.getInstance().getWarManager(); }

    private static int keyOf(String tag) {
        for (CountryData c : wars().getCountries().values()) if (tag.equalsIgnoreCase(c.tag)) return c.colorKey;
        throw new IllegalStateException("No country with tag " + tag + " on this map");
    }

    private static String name(int key) {
        CountryData c = wars().getCountryData(key);
        return c == null ? "?" : c.name;
    }

    /** A snapshot from the server, before the client applies it. */
    void snapshot(WorldStateSnapshot s) {
        if (!picked) return;
        snapshots++;
        day = s.gameDays;
        String me = name(myKey), enemy = name(enemyKey);
        for (WorldStateSnapshot.CountrySnapshot c : s.countries) {
            if (c.name.equals(me)) {
                seen++;
                diplomacy = c.diplomacyPoints;
                gold = c.gold;
                pixels = c.currentPixels;
                casusBelli = c.casusBelliTargets != null && c.casusBelliTargets.containsKey(enemyKey);
            } else if (c.name.equals(enemy)) {
                enemyPixels = c.currentPixels;
            }
        }
        warListed = false;
        if (s.wars != null) {
            for (WorldStateSnapshot.WarSnapshot w : s.wars) {
                if ((w.attackerColorKey == myKey && w.defenderColorKey == enemyKey) || (w.attackerColorKey == enemyKey && w.defenderColorKey == myKey)) warListed = true;
            }
        }
    }

    private void check(String what, boolean ok, String detail) {
        results.put(what, (ok ? "ok" : "FAILED") + " (" + detail + ")");
        DedicatedServer.log("CHECK " + (ok ? "ok      " : "FAILED  ") + what + ": " + detail);
        next();
    }

    private void next() {
        step++;
        stepSince = System.currentTimeMillis();
    }

    private boolean waited(double seconds) { return System.currentTimeMillis() - stepSince > seconds * 1000; }

    private void send(InputAction a) { mp.enqueueAction(a); }

    /** Called every 50 ms; true when this player is done. */
    boolean step() {
        if (!picked) return false;
        GameManager gm = GameManager.getInstance();
        CountryState mine = gm.getPlayerCountry();
        switch (step) {
            case 0 -> {
                // The server sends snapshots once everyone is ready: the pick menu closes here.
                if (snapshots == 0 && !waited(90)) return false;
                if (snapshots == 0) {
                    check("match runs", false, "no snapshot within 90 s");
                    return true;
                }
                SelectCountryAction sca = new SelectCountryAction(mp.getLocalPlayerId(), myKey);
                sca.sourceCountryName = name(myKey);
                send(sca);
                gm.setPlayerCountryByName(name(myKey));
                wars().setPlayerCountry(myKey);
                check("match runs", true, "day " + day);
            }
            case 1 -> {
                if (!gm.isLocalPlayerConfirmedByHost() && !waited(10)) return false;
                check("server knows my country", gm.isLocalPlayerConfirmedByHost(), name(myKey));
                seen = 0;
                before = snapshots;
            }
            case 2 -> {
                if (snapshots - before < 4 && !waited(10)) return false;
                // Applied snapshots must show in our own country, or the player sees nothing happen.
                seesGold = seen > 0 && mine != null && Math.abs(mine.getGold() - gold) <= Math.max(50, gold / 5);
                check("server's numbers reach my country", seesGold, "in " + seen + " of " + (snapshots - before) + " snapshots, gold here "
                        + (mine == null ? "none" : mine.getGold()) + ", on the server " + gold);
                before = diplomacy;
                for (int i = 0; i < 400; i++) send(new ClickDiplomacyAction(0, false));
            }
            case 3 -> {
                if (diplomacy - before < 400 && !waited(8)) return false;
                check("my clicks count on the server", diplomacy - before >= 400, "diplomacy points " + before + " -> " + diplomacy);
                send(new SetResourceStockpileFloorAction(0, "iron", 50));
                before = snapshots;
            }
            case 4 -> {
                if (snapshots - before < 3 && !waited(8)) return false;
                check("still connected after a stockpile order", snapshots - before >= 3, (snapshots - before) + " snapshots after it");
                if (role.equals("attacker")) {
                    send(new JustifyWarAction(0, myKey, enemyKey));
                    send(new ChangeSpeedAction(0, 8));
                }
            }
            case 5 -> {
                if (role.equals("switcher")) return true;
                if (role.equals("defender")) {
                    if (!warListed && !waited(60)) return false;
                    check("the other player's war reaches me", warListed, "at war with " + name(enemyKey) + " on day " + day);
                    before = pixels;
                    return false;
                }
                if (!casusBelli && !waited(45)) return false;
                check("justified a war", casusBelli, "day " + day);
                send(new ChangeSpeedAction(0, 1));
                send(new DeclareWarAction(0, myKey, enemyKey));
            }
            case 6 -> {
                if (role.equals("defender")) {
                    if (pixels >= before && !waited(20)) return false;
                    check("my land changes in the war", pixels != before, before + " -> " + pixels + " pixels");
                    return true;
                }
                if (!warListed && !waited(10)) return false;
                check("declared war", warListed, name(myKey) + " vs " + name(enemyKey));
                before = 0;
            }
            case 7 -> {
                // The orchestrator reads from the server's log whether these were accepted.
                int[] border = border();
                if (border == null && !waited(5)) return false;
                if (border != null) {
                    for (int i = 0; i < 10; i++) send(new ClickAttackAction(0, myKey, enemyKey, STRONG, border[0], border[1], false));
                }
                check("sent strong attacks", border != null, border == null ? "no border found" : "10 x " + STRONG + " at " + border[0] + "," + border[1]);
            }
            case 8 -> {
                if (!waited(4)) return false;
                send(new RequestPeaceAction(0, myKey, enemyKey));
                check("asked for peace", true, "see the server's log");
            }
            default -> { return waited(3); }
        }
        return false;
    }

    /** A pixel of the enemy next to our land. */
    private int[] border() {
        WarManager w = wars();
        int width = w.getMapWidth(), height = w.getMapHeight();
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                if (w.getOwnerAt(x, y) == enemyKey && (w.getOwnerAt(x - 1, y) == myKey || w.getOwnerAt(x, y - 1) == myKey)) return new int[]{x, y};
            }
        }
        return null;
    }

    boolean report(boolean hostLost, int unknownCountries, int total) {
        results.put("every country in the snapshots is known here", (unknownCountries == 0 ? "ok" : "FAILED") + " (" + unknownCountries + " unknown in " + total + " snapshots)");
        if (hostLost) results.put("stayed connected", "FAILED (lost the server)");
        int bad = 0;
        for (Map.Entry<String, String> e : results.entrySet()) {
            if (e.getValue().startsWith("FAILED")) bad++;
            DedicatedServer.log("  " + e.getKey() + ": " + e.getValue());
        }
        DedicatedServer.log("RESULT: " + (bad == 0 ? "PASS" : "FAIL") + " - " + role + ", " + (results.size() - bad) + " of " + results.size() + " checks ok");
        return bad == 0;
    }
}
