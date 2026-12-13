package com.nicely.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Voll automatischer Triple Tap (Taste drücken, Gegner im Blick / in der Nähe):
 *  0. Vor JEDER Aktion dreht sich die Kamera zum Ziel (der Server bekommt die Blickrichtung 1 Tick vorher)
 *  1. Sprint-Hit mit der Faust (läuft automatisch auf den Gegner zu und sprintet)
 *  2. Obsidian neben den Gegner setzen, Crystal drauf, Crystal schlagen
 *  3. Gegner in der Luft schlagen (Faust)
 *  4. Flugbahn berechnen, 1 Obsidian in Flugrichtung setzen
 *  5. noch 2 Crystals setzen und schlagen
 * Voraussetzung: Obsidian + End Crystals in der Hotbar, am besten ein leerer Hotbar-Slot (Faust).
 */
public class AutoTripleTap {
    private enum K { SPRINT_HIT, PLAN_FIRST, PLACE_OBI, PLACE_CRYSTAL, HIT_CRYSTAL, AIR_HIT, PLAN_SECOND }
    private record Job(K kind, BlockPos pos) {}

    private static final ArrayDeque<Job> queue = new ArrayDeque<>();
    private static final List<Vec3> history = new ArrayList<>();
    private static List<Job> pending = null;

    private static boolean running = false;
    private static boolean sprintHeld = false;
    private static boolean forwardHeld = false;
    private static int lastAimTick = -1;
    private static Player target;
    private static BlockPos q1;
    private static int wait, jobTicks, totalTicks;

    public static boolean isRunning() { return running; }

    // ------------------------------------------------------------ Start / Stop

    public static void toggle(Minecraft mc) {
        if (running) { stop(mc, "Auto Triple Tap abgebrochen"); return; }
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        Player t = pickTarget(mc);
        if (t == null) { say(mc, "Kein Gegner in der Nähe"); return; }
        if (slotOf(mc, Items.OBSIDIAN) < 0 || slotOf(mc, Items.END_CRYSTAL) < 0) {
            say(mc, "Obsidian und End Crystals in die Hotbar legen"); return;
        }
        target = t;
        queue.clear(); history.clear(); pending = null; q1 = null;
        queue.add(new Job(K.SPRINT_HIT, null));
        queue.add(new Job(K.PLAN_FIRST, null));
        wait = 0; jobTicks = 0; totalTicks = 0; lastAimTick = -1;
        running = true;
        say(mc, "Auto Triple Tap gegen " + t.getName().getString());
    }

    private static void stop(Minecraft mc, String msg) {
        running = false;
        queue.clear();
        pending = null;
        releaseKeys(mc);
        say(mc, msg);
    }

    // ------------------------------------------------------------ Hauptschleife

    public static void tick(Minecraft mc) {
        if (!running) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null || mc.screen != null) {
            running = false; queue.clear(); releaseKeys(mc); return;
        }
        totalTicks++;
        if (target == null || target.isRemoved() || !target.isAlive()) { stop(mc, "Gegner nicht mehr da"); return; }
        if (totalTicks > 300) { stop(mc, "Zeitüberschreitung"); return; }

        history.add(target.position());
        if (history.size() > 8) history.remove(0);

        // Mehrere "Planungs"-Schritte (ohne Aktion) dürfen im selben Tick laufen -> schneller
        for (int guard = 0; guard < 4; guard++) {
            Job j = queue.peek();
            if (j == null) { stop(mc, "Triple Tap fertig"); return; }

            if (wait > 0) { wait--; Vec3 pre = aimPoint(mc, j); if (pre != null) setAim(mc, pre); return; }

            // Erst zum Ziel schauen. Aktion erst, wenn die Blickrichtung schon 1 Tick beim Server ist.
            Vec3 ap = aimPoint(mc, j);
            if (ap != null && !aimAndReady(mc, ap)) {
                if (++jobTicks > timeout(j.kind())) stop(mc, "Zeitüberschreitung bei Schritt " + j.kind());
                return;
            }

            int r = run(mc, j);
            if (r < 0) { stop(mc, "Abgebrochen bei Schritt " + j.kind()); return; }
            if (r == 0) {
                if (++jobTicks > timeout(j.kind())) stop(mc, "Zeitüberschreitung bei Schritt " + j.kind());
                return;
            }

            queue.poll();
            if (pending != null) {
                for (int i = pending.size() - 1; i >= 0; i--) queue.addFirst(pending.get(i));
                pending = null;
            }
            jobTicks = 0;
            wait = (j.kind() == K.PLACE_CRYSTAL) ? Config.hitDelay : 0;

            // Schon für den nächsten Schritt vordrehen (spart einen Tick)
            Job nxt = queue.peek();
            if (nxt != null) { Vec3 np = aimPoint(mc, nxt); if (np != null) setAim(mc, np); }

            if (aimPoint(mc, j) != null) return; // Aktion war's -> nächster Tick
        }
    }

    private static int timeout(K k) {
        return switch (k) {
            case SPRINT_HIT -> 120;
            case PLAN_FIRST -> 5;
            case PLAN_SECOND -> 10;
            default -> 25;
        };
    }

    private static int run(Minecraft mc, Job j) {
        switch (j.kind()) {
            case SPRINT_HIT: return sprintHit(mc);
            case PLAN_FIRST: return planFirst(mc);
            case PLACE_OBI: return placeObi(mc, j.pos());
            case PLACE_CRYSTAL: return placeCrystal(mc, j.pos()) ? 1 : 0;
            case HIT_CRYSTAL: return hitCrystal(mc, j.pos()) ? 1 : 0;
            case AIR_HIT: return airHit(mc);
            case PLAN_SECOND: return planSecond(mc);
            default: return -1;
        }
    }

    // ------------------------------------------------------------ Schritte

    /** Sprint-Hit: läuft automatisch auf den Gegner zu (Vorwärts + Sprint gedrückt) und schlägt mit der Faust zu. */
    private static int sprintHit(Minecraft mc) {
        mc.options.keyUp.setDown(true);
        mc.options.keySprint.setDown(true);
        forwardHeld = true; sprintHeld = true;
        if (mc.player.distanceTo(target) > 3.4) return 0;
        if (!mc.player.isSprinting() && jobTicks < 40) return 0; // bis zu 2 s auf echten Sprint warten
        selectFist(mc);
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND);
        releaseKeys(mc);
        return 1;
    }

    private static int planFirst(Minecraft mc) {
        Direction toPlayer = nearestHorizontal(mc.player.getX() - target.getX(), mc.player.getZ() - target.getZ());
        q1 = pickCell(mc, target.position(), prefs(toPlayer), null);
        if (q1 == null) { say(mc, "Kein Platz für Obsidian/Crystal neben dem Gegner"); return -1; }
        pending = List.of(
                new Job(K.PLACE_OBI, q1), new Job(K.PLACE_CRYSTAL, q1), new Job(K.HIT_CRYSTAL, q1),
                new Job(K.AIR_HIT, null), new Job(K.PLAN_SECOND, null));
        return 1;
    }

    private static int placeObi(Minecraft mc, BlockPos q) {
        if (validBase(mc, q)) return 1;
        if (jobTicks % 6 == 0) { // alle 6 Ticks erneut versuchen, falls der Server es nicht angenommen hat
            if (!select(mc, Items.OBSIDIAN)) return -1;
            BlockPos floor = q.below();
            Vec3 v = new Vec3(floor.getX() + 0.5, floor.getY() + 1.0, floor.getZ() + 0.5);
            mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(v, Direction.UP, floor, false));
            mc.player.swing(InteractionHand.MAIN_HAND);
        }
        return 0;
    }

    private static boolean placeCrystal(Minecraft mc, BlockPos base) {
        if (!crystalsAt(mc, base).isEmpty()) return false; // altes Crystal noch da
        if (!validBase(mc, base) || !mc.level.isEmptyBlock(base.above())) return false;
        if (!select(mc, Items.END_CRYSTAL)) return false;
        Vec3 v = new Vec3(base.getX() + 0.5, base.getY() + 1.0, base.getZ() + 0.5);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(v, Direction.UP, base, false));
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private static boolean hitCrystal(Minecraft mc, BlockPos base) {
        List<EndCrystal> list = crystalsAt(mc, base);
        if (list.isEmpty()) return false; // Crystal noch nicht beim Client angekommen
        mc.gameMode.attack(mc.player, list.get(0));
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    /** Gegner in der Luft schlagen (Faust). */
    private static int airHit(Minecraft mc) {
        if (mc.player.distanceTo(target) > 3.6) return 0;
        if (mc.player.getAttackStrengthScale(0.0F) < 0.9F && jobTicks < 8) return 0; // voller Schaden/Knockback
        if (isAirborne() || jobTicks >= 12) {
            selectFist(mc);
            mc.gameMode.attack(mc.player, target);
            mc.player.swing(InteractionHand.MAIN_HAND);
            return 1;
        }
        return 0;
    }

    /** Misst 2 Ticks lang die Geschwindigkeit, berechnet die Landestelle und plant die letzten 2 Crystals. */
    private static int planSecond(Minecraft mc) {
        if (jobTicks < 2) return 0;
        Vec3 v = velocity();
        Direction dirV = (Math.abs(v.x) < 0.02 && Math.abs(v.z) < 0.02)
                ? nearestHorizontal(target.getX() - mc.player.getX(), target.getZ() - mc.player.getZ())
                : nearestHorizontal(v.x, v.z);

        Vec3 land = predictLanding(mc, target.position(), v);
        BlockPos q2 = pickCell(mc, land, prefs(dirV), q1);

        if (q2 != null) {
            pending = List.of(
                    new Job(K.PLACE_OBI, q2), new Job(K.PLACE_CRYSTAL, q2), new Job(K.HIT_CRYSTAL, q2),
                    new Job(K.PLACE_CRYSTAL, q1), new Job(K.HIT_CRYSTAL, q1));
        } else { // kein Platz in Flugrichtung -> beide Crystals auf den ersten Block
            pending = List.of(
                    new Job(K.PLACE_CRYSTAL, q1), new Job(K.HIT_CRYSTAL, q1),
                    new Job(K.PLACE_CRYSTAL, q1), new Job(K.HIT_CRYSTAL, q1));
        }
        return 1;
    }

    // ------------------------------------------------------------ Berechnung

    private static boolean isAirborne() {
        if (history.size() < 2) return false;
        return Math.abs(history.get(history.size() - 1).y - history.get(history.size() - 2).y) > 0.05;
    }

    /** Durchschnittsgeschwindigkeit der letzten 2 Ticks (Blöcke/Tick). */
    private static Vec3 velocity() {
        int n = history.size();
        if (n < 3) return Vec3.ZERO;
        return history.get(n - 1).subtract(history.get(n - 3)).scale(0.5);
    }

    /** Einfache Flugsimulation: Schwerkraft 0.08, Luftwiderstand 0.98 (vertikal) / 0.91 (horizontal). */
    private static Vec3 predictLanding(Minecraft mc, Vec3 start, Vec3 v) {
        Vec3 sim = start;
        double vx = v.x, vy = v.y, vz = v.z;
        for (int t = 0; t < 40; t++) {
            vy = (vy - 0.08) * 0.98;
            vx *= 0.91; vz *= 0.91;
            sim = sim.add(vx, vy, vz);
            BlockPos b = BlockPos.containing(sim.x, sim.y, sim.z);
            if (!mc.level.getBlockState(b).getCollisionShape(mc.level, b).isEmpty()) {
                return new Vec3(sim.x, b.getY() + 1.0, sim.z);
            }
        }
        return sim;
    }

    private static Direction[] prefs(Direction d) {
        return new Direction[]{d, d.getClockWise(), d.getCounterClockWise(), d.getOpposite()};
    }

    /** Sucht eine freie Zelle (Obsidian-Position) neben dem Punkt 'around', die in Reichweite liegt. */
    private static BlockPos pickCell(Minecraft mc, Vec3 around, Direction[] order, BlockPos avoid) {
        BlockPos center = BlockPos.containing(around.x, around.y, around.z);
        for (Direction d : order) {
            BlockPos cell = center.relative(d);
            BlockPos floor = findFloor(mc, cell.below());
            if (floor == null) continue;
            BlockPos q = floor.above();
            if (avoid != null && q.equals(avoid)) continue;
            if (!mc.level.isEmptyBlock(q) || !mc.level.isEmptyBlock(q.above()) || !mc.level.isEmptyBlock(q.above(2))) continue;
            if (!mc.level.getEntities((Entity) null, new AABB(q)).isEmpty()) continue;
            if (mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(q)) > 4.4) continue;
            return q;
        }
        return null;
    }

    private static BlockPos findFloor(Minecraft mc, BlockPos from) {
        for (int i = 0; i <= 5; i++) {
            BlockPos p = from.below(i);
            if (!mc.level.getBlockState(p).getCollisionShape(mc.level, p).isEmpty()) return p;
        }
        return null;
    }

    private static Direction nearestHorizontal(double dx, double dz) {
        if (Math.abs(dx) > Math.abs(dz)) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    // ------------------------------------------------------------ Helfer

    /** Ziel: Spieler unter dem Fadenkreuz, sonst nächster Spieler in Blickrichtung (max. 10 Blöcke). */
    private static Player pickTarget(Minecraft mc) {
        if (mc.hitResult instanceof EntityHitResult hit && hit.getType() == HitResult.Type.ENTITY
                && hit.getEntity() instanceof Player p && p != mc.player) return p;
        Vec3 look = mc.player.getLookAngle();
        Player best = null; double bestD = 100;
        for (Player p : mc.level.players()) {
            if (p == mc.player) continue;
            Vec3 to = p.position().subtract(mc.player.position());
            double d = to.length();
            if (d > 10 || d < 0.01) continue;
            if (to.normalize().dot(look) < 0.3) continue;
            if (d < bestD) { bestD = d; best = p; }
        }
        return best;
    }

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

    /** Faust = leerer Hotbar-Slot; sonst Obsidian (kein Schwert). */
    private static void selectFist(Minecraft mc) {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getItem(i).isEmpty()) { mc.player.getInventory().setSelectedSlot(i); return; }
        }
        if (!select(mc, Items.OBSIDIAN)) select(mc, Items.END_CRYSTAL);
    }

    private static void releaseKeys(Minecraft mc) {
        if (mc.options != null) {
            if (forwardHeld) mc.options.keyUp.setDown(false);
            if (sprintHeld) mc.options.keySprint.setDown(false);
        }
        forwardHeld = false; sprintHeld = false;
    }

    // ------------------------------------------------------------ Zielen

    /** Wohin muss die Kamera schauen, damit der Schritt wirkt? null = Schritt braucht kein Zielen. */
    private static Vec3 aimPoint(Minecraft mc, Job j) {
        switch (j.kind()) {
            case SPRINT_HIT:
            case AIR_HIT:
                return target.getBoundingBox().getCenter();
            case PLACE_OBI: {
                BlockPos f = j.pos().below();
                return new Vec3(f.getX() + 0.5, f.getY() + 1.0, f.getZ() + 0.5);
            }
            case PLACE_CRYSTAL:
                return new Vec3(j.pos().getX() + 0.5, j.pos().getY() + 1.0, j.pos().getZ() + 0.5);
            case HIT_CRYSTAL: {
                List<EndCrystal> list = crystalsAt(mc, j.pos());
                if (!list.isEmpty()) return list.get(0).getBoundingBox().getCenter();
                return new Vec3(j.pos().getX() + 0.5, j.pos().getY() + 2.0, j.pos().getZ() + 0.5);
            }
            default:
                return null;
        }
    }

    private static float[] rotationTo(Minecraft mc, Vec3 p) {
        Vec3 eye = mc.player.getEyePosition();
        double dx = p.x - eye.x, dy = p.y - eye.y, dz = p.z - eye.z;
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0F;
        float pitch = (float) -(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 180.0 / Math.PI);
        return new float[]{yaw, Mth.clamp(pitch, -90.0F, 90.0F)};
    }

    private static void setAim(Minecraft mc, Vec3 p) {
        float[] r = rotationTo(mc, p);
        mc.player.setYRot(r[0]);
        mc.player.setXRot(r[1]);
        lastAimTick = totalTicks;
    }

    /** true, wenn die Kamera schon in einem früheren Tick richtig ausgerichtet wurde (Server kennt die Blickrichtung). */
    private static boolean aimAndReady(Minecraft mc, Vec3 p) {
        float[] r = rotationTo(mc, p);
        boolean ready = lastAimTick >= 0 && lastAimTick < totalTicks
                && Math.abs(Mth.wrapDegrees(r[0] - mc.player.getYRot())) < 15.0F
                && Math.abs(r[1] - mc.player.getXRot()) < 15.0F;
        setAim(mc, p);
        return ready;
    }

    private static void say(Minecraft mc, String msg) {
        if (mc.gui != null) mc.gui.setOverlayMessage(Component.literal(msg), false);
    }
}
