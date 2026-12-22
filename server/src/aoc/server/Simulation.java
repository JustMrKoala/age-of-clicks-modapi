package aoc.server;

import ru.ius.david.cgs.WarManager;
import ru.ius.david.cgs.game.CountryState;
import ru.ius.david.cgs.game.EconomicCycleRules;
import ru.ius.david.cgs.game.GameManager;

/**
 * The part of the world a hosting player's map screen moves forward every frame
 * ({@code MapScreen.updateGameStateFrame}, {@code updateWorldEvents} and
 * {@code drawFrontlineDecorAndFlares}). {@code GameServer} only
 * counts days and runs the players' actions, so without this a windowless host has wars in which no
 * front ever moves, and no autoclickers, buildings in progress, cities or army upkeep.
 */
final class Simulation {
    /** The game counts autoclicker time per frame of 1/60 s, not per second. */
    private static final float FRAME = 1f / 60f;
    /** Longest catch-up after a slow step, in seconds. */
    private static final float MAX_BEHIND = 0.5f;

    private float behind;
    private int errors;
    private long busyNanos, slowest, since = System.nanoTime();
    private float skipped;

    /** @param elapsed real seconds since the last call */
    void advance(float elapsed) {
        GameManager gm = GameManager.getInstance();
        WarManager wm = gm.getWarManager();
        if (wm == null || wm.isDisposed() || wm.getOwnershipGrid() == null) return;
        behind += elapsed;
        if (behind > MAX_BEHIND) {
            skipped += behind - MAX_BEHIND;
            behind = MAX_BEHIND;
        }
        long start = System.nanoTime();
        while (behind >= FRAME) {
            behind -= FRAME;
            try {
                frame(gm, wm);
            } catch (Exception e) {
                // One failing part of the world must not stop everyone's match.
                if (++errors <= 5) {
                    DedicatedServer.log("Simulation error " + errors + ": " + e);
                    e.printStackTrace();
                }
            }
        }
        long took = System.nanoTime() - start;
        busyNanos += took;
        slowest = Math.max(slowest, took);
        report(wm);
    }

    private static void frame(GameManager gm, WarManager wm) {
        gm.setSimClockExternal(true);
        gm.update(FRAME);
        if (gm.isGamePaused() || gm.getPlaySpeed() == 0) return;
        // Army posts along the fronts. The map screen moves them while drawing, but the war itself
        // counts them (militia manpower) and marches the divisions with them.
        if (gm.isClassicCombat()) {
            wm.updateFrontlineDecor(FRAME);
            wm.updateDivisionMarch(FRAME);
        }
        gm.advanceClock(wm, FRAME, 0);
        float seconds = gm.getSimSecondsThisFrame();
        EconomicCycleRules.update(FRAME, seconds);
        CountryState.advanceAllConstruction(seconds);
        // Lists of what to redraw; nobody draws here, so they would only grow.
        wm.consumeDirtyChunks();
        wm.consumeAffectedColors();
    }

    /** Once a minute: is this machine fast enough for the match? */
    private void report(WarManager wm) {
        long now = System.nanoTime();
        if (now - since < 60_000_000_000L) return;
        DedicatedServer.log(String.format(java.util.Locale.ROOT, "Simulation: %d wars, %.0f%% of one core, slowest step %d ms, %.1f s skipped",
                wm.getActiveWars().size(), 100.0 * busyNanos / (now - since), slowest / 1_000_000, skipped));
        since = now;
        busyNanos = 0;
        slowest = 0;
        skipped = 0;
    }
}
