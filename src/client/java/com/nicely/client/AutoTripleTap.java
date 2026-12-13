package com.nicely.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Ablauf (Taste drücken, während du auf Obsidian/Bedrock zielst):
 *  0 Crystal auf A setzen -> 1 schlagen -> 2 Block B daneben setzen
 *  -> 3 Crystal auf B (oder A) setzen -> 4 schlagen -> 5 Crystal auf A setzen -> 6 schlagen
 * = 3 Crystal-Explosionen kurz hintereinander.
 */
public class AutoTripleTap {
    private static boolean running = false;
    private static int step = 0;
    private static int wait = 0;
    private static int retries = 0;
    private static BlockPos baseA, baseB, last;
    private static Direction dirB;

    public static boolean isRunning() { return running; }

    public static void toggle(Minecraft mc) {
        if (running) { stop(mc, "Auto Triple Tap abgebrochen"); return; }
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            say(mc, "Ziele auf einen Obsidian-/Bedrock-Block");
            return;
        }
        BlockPos pos = hit.getBlockPos();
        if (!validBase(mc, pos)) { say(mc, "Der Block muss Obsidian oder Bedrock sein"); return; }
        if (slotOf(mc, Items.END_CRYSTAL) < 0) { say(mc, "Keine End Crystals in der Hotbar"); return; }

        baseA = pos;
        dirB = pickDirection(mc, pos);
        baseB = pos.relative(dirB);
        last = pos;
        step = 0; wait = 0; retries = 0;
        running = true;
    }

    public static void tick(Minecraft mc) {
        if (!running) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null || mc.screen != null) { running = false; return; }
        if (mc.player.distanceToSqr(Vec3.atCenterOf(baseA)) > 36) { stop(mc, "Zu weit weg, abgebrochen"); return; }
        if (wait > 0) { wait--; return; }

        boolean done;
        switch (step) {
            case 0 -> done = placeCrystal(mc, baseA);
            case 1 -> done = hit(mc, baseA);
            case 2 -> { placeBlockB(mc); done = true; }
            case 3 -> { BlockPos t = validBase(mc, baseB) ? baseB : baseA; done = placeCrystal(mc, t); if (done) last = t; }
            case 4 -> done = hit(mc, last);
            case 5 -> { done = placeCrystal(mc, baseA); if (done) last = baseA; }
            case 6 -> done = hit(mc, baseA);
            default -> done = true;
        }

        if (done) {
            retries = 0;
            boolean placedCrystal = (step == 0 || step == 3 || step == 5);
            wait = placedCrystal ? Config.hitDelay : 0; // nach dem Setzen kurz warten, dann schlagen
            step++;
            if (step > 6) running = false;
        } else if (++retries > 12) {
            stop(mc, "Auto Triple Tap: Schritt " + step + " fehlgeschlagen");
        }
    }

    // ---- Aktionen ----

    private static boolean placeCrystal(Minecraft mc, BlockPos base) {
        if (!crystalsAt(mc, base).isEmpty()) return false; // altes Crystal noch da, warten
        if (!validBase(mc, base) || !mc.level.isEmptyBlock(base.above())) return false;
        if (!select(mc, Items.END_CRYSTAL)) return false;
        BlockHitResult r = new BlockHitResult(new Vec3(base.getX() + 0.5, base.getY() + 1.0, base.getZ() + 0.5), Direction.UP, base, false);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, r);
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private static boolean hit(Minecraft mc, BlockPos base) {
        List<EndCrystal> list = crystalsAt(mc, base);
        if (list.isEmpty()) return false; // Crystal noch nicht beim Client angekommen
        mc.gameMode.attack(mc.player, list.get(0));
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private static void placeBlockB(Minecraft mc) {
        if (!mc.level.isEmptyBlock(baseB)) return;          // B ist schon belegt -> überspringen
        if (!select(mc, Items.OBSIDIAN)) return;            // kein Obsidian -> überspringen
        Vec3 v = Vec3.atCenterOf(baseA).add(dirB.getStepX() * 0.5, 0, dirB.getStepZ() * 0.5);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(v, dirB, baseA, false));
        mc.player.swing(InteractionHand.MAIN_HAND);
    }

    // ---- Helfer ----

    private static List<EndCrystal> crystalsAt(Minecraft mc, BlockPos base) {
        return mc.level.getEntitiesOfClass(EndCrystal.class, new AABB(base.above()).inflate(0.4));
    }

    private static boolean validBase(Minecraft mc, BlockPos p) {
        return mc.level.getBlockState(p).is(Blocks.OBSIDIAN) || mc.level.getBlockState(p).is(Blocks.BEDROCK);
    }

    private static int slotOf(Minecraft mc, Item item) {
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getItem(i).is(item)) return i;
        return -1;
    }

    private static boolean select(Minecraft mc, Item item) {
        int s = slotOf(mc, item);
        if (s < 0) return false;
        mc.player.getInventory().setSelectedSlot(s);
        return true;
    }

    /** Seite für Block B: Richtung zum nächsten Spieler, sonst rechts neben deiner Blickrichtung. */
    private static Direction pickDirection(Minecraft mc, BlockPos a) {
        Player nearest = null; double best = 100;
        for (Player p : mc.level.players()) {
            if (p == mc.player) continue;
            double d = p.distanceToSqr(Vec3.atCenterOf(a));
            if (d < best) { best = d; nearest = p; }
        }
        if (nearest == null) return mc.player.getDirection().getClockWise();
        double dx = nearest.getX() - (a.getX() + 0.5), dz = nearest.getZ() - (a.getZ() + 0.5);
        if (Math.abs(dx) > Math.abs(dz)) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private static void stop(Minecraft mc, String msg) { running = false; say(mc, msg); }
    private static void say(Minecraft mc, String msg) { mc.gui.setOverlayMessage(Component.literal(msg), false); }
}
