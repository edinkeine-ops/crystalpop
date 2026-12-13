package com.nicely.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.phys.Vec3;

import java.util.*;

public class PopTracker {
    private static final int CRYSTAL_MATCH_TICKS = 3;   // Crystal muss so kurz vor dem Pop verschwunden sein
    private static final double CRYSTAL_MATCH_DIST = 12; // und in dieser Nähe
    private static final int RESET_TICKS = 100;          // Pop-Zähler wird nach 5 s zurückgesetzt

    private static long tick = 0;
    private static final Map<Integer, Vec3> knownCrystals = new HashMap<>();
    private static final List<long[]> removedTicks = new ArrayList<>();
    private static final List<Vec3> removedPos = new ArrayList<>();

    private record Count(int pops, long lastTick) {}
    private static final Map<UUID, Count> counts = new HashMap<>();

    /** Jeden Tick: verschwundene End Crystals merken (= explodiert). */
    public static void tick(Minecraft mc) {
        tick++;
        if (mc.level == null) { knownCrystals.clear(); return; }

        Set<Integer> now = new HashSet<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof EndCrystal) {
                now.add(e.getId());
                knownCrystals.put(e.getId(), e.position());
            }
        }
        Iterator<Map.Entry<Integer, Vec3>> it = knownCrystals.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            if (!now.contains(en.getKey())) {
                removedTicks.add(new long[]{tick});
                removedPos.add(en.getValue());
                it.remove();
            }
        }
        // alte Einträge entfernen
        while (!removedTicks.isEmpty() && tick - removedTicks.get(0)[0] > 10) {
            removedTicks.remove(0);
            removedPos.remove(0);
        }
    }

    /** Wird vom Mixin bei Entity-Status 35 (Totem-Pop) aufgerufen. */
    public static void onPop(Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        if (!nearRecentCrystal(entity.position())) return; // nur Crystal-Pops zählen

        Count old = counts.get(entity.getUUID());
        int pops = (old != null && tick - old.lastTick() <= RESET_TICKS) ? old.pops() + 1 : 1;
        counts.put(entity.getUUID(), new Count(pops, tick));

        String label = switch (pops) {
            case 1 -> "Single Tap";
            case 2 -> "Double Tap";
            case 3 -> "Triple Tap";
            default -> pops + "x Tap";
        };
        mc.gui.setOverlayMessage(Component.literal(entity.getName().getString() + ": " + label), false);
    }

    private static boolean nearRecentCrystal(Vec3 pos) {
        for (int i = 0; i < removedPos.size(); i++) {
            if (tick - removedTicks.get(i)[0] <= CRYSTAL_MATCH_TICKS
                    && removedPos.get(i).distanceTo(pos) <= CRYSTAL_MATCH_DIST) return true;
        }
        return false;
    }
}
