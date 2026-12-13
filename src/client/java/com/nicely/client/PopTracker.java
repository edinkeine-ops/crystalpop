package com.nicely.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Zählt Totem-Pops durch End Crystals.
 * Fix: Das Pop-Paket kommt oft VOR dem "Crystal entfernt"-Paket. Deshalb wird der Pop
 * erst als "wartend" gemerkt und ein paar Ticks später gegen verschwundene Crystals geprüft.
 */
public class PopTracker {
    private static final int MATCH_TICKS = 4;        // erlaubter Zeitabstand Crystal <-> Pop
    private static final double MATCH_DIST = 12;     // erlaubter Abstand
    private static final int RESET_TICKS = 100;      // Zähler-Reset nach 5 s

    private static long tick = 0;
    private static final Map<Integer, Vec3> knownCrystals = new HashMap<>();

    private record Removed(long tick, Vec3 pos) {}
    private static final List<Removed> removed = new ArrayList<>();

    private record Pending(UUID id, String name, Vec3 pos, long tick) {}
    private static final List<Pending> pending = new ArrayList<>();

    private record Count(int pops, long lastTick) {}
    private static final Map<UUID, Count> counts = new HashMap<>();

    public static void tick(Minecraft mc) {
        tick++;
        if (mc.level == null) { knownCrystals.clear(); pending.clear(); return; }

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
                removed.add(new Removed(tick, en.getValue()));
                it.remove();
            }
        }
        removed.removeIf(r -> tick - r.tick() > 20);

        Iterator<Pending> pit = pending.iterator();
        while (pit.hasNext()) {
            Pending p = pit.next();
            if (crystalNear(p)) {
                register(mc, p);
                pit.remove();
            } else if (tick - p.tick() > MATCH_TICKS) {
                pit.remove(); // war kein Crystal-Pop
            }
        }
    }

    /** Vom Mixin bei Entity-Status 35 (Totem-Pop). */
    public static void onPop(Entity entity) {
        pending.add(new Pending(entity.getUUID(), entity.getName().getString(), entity.position(), tick));
    }

    private static boolean crystalNear(Pending p) {
        for (Removed r : removed) {
            if (Math.abs(r.tick() - p.tick()) <= MATCH_TICKS && r.pos().distanceTo(p.pos()) <= MATCH_DIST) return true;
        }
        return false;
    }

    private static void register(Minecraft mc, Pending p) {
        Count old = counts.get(p.id());
        int pops = (old != null && tick - old.lastTick() <= RESET_TICKS) ? old.pops() + 1 : 1;
        counts.put(p.id(), new Count(pops, tick));
        if (!Config.popDisplay) return;

        String label = switch (pops) {
            case 1 -> "Single Tap";
            case 2 -> "Double Tap";
            case 3 -> "Triple Tap";
            default -> pops + "x Tap";
        };
        Component msg = Component.literal(p.name() + ": ").withStyle(ChatFormatting.WHITE)
                .append(Component.literal(label).withStyle(pops >= 3 ? ChatFormatting.RED : pops == 2 ? ChatFormatting.GOLD : ChatFormatting.GREEN));
        mc.gui.setOverlayMessage(msg, false);
        if (Config.popInChat && mc.player != null) mc.player.displayClientMessage(msg, false);
    }
}
