package aoc.net;

import com.esotericsoftware.kryo.Kryo;
import ru.ius.david.cgs.game.InputAction;
import ru.ius.david.cgs.game.actions.ChooseTierOptionAction;
import ru.ius.david.cgs.game.actions.SetResourceStockpileFloorAction;
import ru.ius.david.cgs.game.actions.SetSocialBudgetPartAction;
import ru.ius.david.cgs.game.actions.SetTradeOrderAction;

import java.util.ArrayList;
import java.util.List;

/**
 * Player actions the game forgot to register for the network. Sending one threw an exception in
 * the sender's game. The order is part of the protocol: only ever append, and never reorder.
 */
public final class ExtraActions {
    private static final List<Class<? extends InputAction>> TYPES = List.of(ChooseTierOptionAction.class,
            SetResourceStockpileFloorAction.class, SetSocialBudgetPartAction.class, SetTradeOrderAction.class);

    private ExtraActions() {}

    public static void register(Kryo kryo) {
        for (Class<?> c : TYPES) kryo.register(c);
    }

    /**
     * The tick message repeats every action to every player, who only use a few of them (nukes,
     * lasers, speed, sounds). Players without this fix cannot read the added types, so those stay out.
     */
    public static ArrayList<InputAction> forClients(ArrayList<InputAction> actions) {
        if (actions == null || actions.stream().noneMatch(a -> a != null && TYPES.contains(a.getClass()))) return actions;
        ArrayList<InputAction> out = new ArrayList<>(actions);
        out.removeIf(a -> a != null && TYPES.contains(a.getClass()));
        return out;
    }
}
