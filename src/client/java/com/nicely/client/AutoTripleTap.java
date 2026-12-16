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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Triple Tap mit geteilter Arbeit: DU machst den ersten Schlag (Sprint-Hit), die Mod macht den Rest inkl. Luft-Hit.
 *  Taste drücken = bereit (armed). Dein nächster Schlag auf einen Spieler startet einen Durchlauf:
 *  Obsidian + Crystal neben den Gegner, Crystal schlagen, Luft-Hit (Mod), Flugbahn berechnen,
 *  Obsidian in Flugrichtung, 2 weitere Crystals setzen und schlagen. Danach ist die Mod wieder nicht bereit.
 *
 * (Alte Beschreibung des Voll-Automatik-Ablaufs:)
 * Voll automatischer Triple Tap. Ablauf nach Tastendruck:
 *  1. Kamera springt sofort zum Gegner, du läufst + sprintest automatisch auf ihn zu
 *  2. Schon beim Anlaufen: Obsidian neben den Gegner + Crystal darauf (PRE-PLACE, wartet)
 *  3. Sprint-Hit mit der Faust
 *  4. Crystal sofort schlagen
 *  5. Gegner in der Luft schlagen
 *  6. Flugbahn berechnen, Obsidian in Flugrichtung, 2 weitere Crystals setzen und schlagen
 * Vor jeder Aktion schaut die Kamera zum Ziel; die Aktion folgt 1 Tick später (Server kennt dann die Blickrichtung).
 */
public class AutoTripleTap {
    private enum K { APPROACH, PLAN_FIRST, PLACE_OBI, PLACE_CRYSTAL, SPRINT_HIT, HIT_CRYSTAL, AIR_HIT, WAIT_USER_HIT, PLAN_SECOND }
    private record Job(K kind, BlockPos pos) {}

    private static final ArrayDeque<Job> queue = new ArrayDeque<>();
    private static final List<Vec3> history = new ArrayList<>();
    private static List<Job> pending = null;

    private static boolean running = false;
    private static boolean armed = false;          // bereit: nächster Schlag auf einen Spieler startet einen Durchlauf
    private static boolean prevAttackDown = false, userEdge = false;
    private static boolean holdRun = false;   // vorwärts + sprint bis zum Sprint-Hit
    private static boolean chase = false;     // in diesem Tick hinterherlaufen
    private static boolean sprintHeld = false, forwardHeld = false;
    private static Player target;
    private static BlockPos q1, q2;
    private static Vec3 q2Land;
    private static Direction q2Dir;
    /** Platzhalter: der Job meint 'das aktuelle q1 / q2' (kann sich noch ändern, falls der Platz belegt ist). */
    private static final BlockPos Q1_MARK = new BlockPos(0, -1000, 0), Q2_MARK = new BlockPos(0, -1001, 0);
    private static String failMsg = null;
    private static int wait, jobTicks, totalTicks, lastAimTick = -1;
    /** Nach einem Schaden ist der Gegner ~10 Ticks fast unverwundbar -> Crystals brauchen Mindestabstand, sonst poppt kein Totem. */
    private static final int CRYSTAL_GAP = 0; // der Luft-Hit dazwischen beendet den Damage-Tick, kein extra Warten nötig
    /** IDs schon geschlagener Crystals: so wird das alte (noch sichtbare) Crystal nicht nochmal 'geschlagen' und das nächste kann sofort gesetzt werden. */
    private static final Set<Integer> hitIds = new HashSet<>();
    private static int lastDetonation = -999;
    private static final boolean DEBUG = true; // schreibt Schritte in den Chat (zum Fehler finden)
    private static float serverYaw, serverPitch;  // Blickrichtung, die der Server gerade kennt (vor dem Neu-Ausrichten)
    private static boolean airborneSeen = false, landedLogged = false;
    private static boolean forceReady = false; // nächster Schritt darf im selben Tick folgen (Setzen direkt nach Setzen/Schlagen)

    public static boolean isRunning() { return running; }

    // ------------------------------------------------------------ Start / Stop

    /** Taste: bereit machen / abbrechen. */
    public static void toggle(Minecraft mc) {
        if (running) { stop(mc, "Auto Triple Tap abgebrochen"); return; }
        if (armed) { armed = false; say(mc, "Auto Triple Tap: nicht bereit"); return; }
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        if (slotOf(mc, Items.OBSIDIAN) < 0 || slotOf(mc, Items.END_CRYSTAL) < 0) {
            say(mc, "Obsidian und End Crystals in die Hotbar legen"); return;
        }
        armed = true;
        say(mc, "Auto Triple Tap: bereit - schlag einen Gegner, um einen Durchlauf zu starten");
    }

    private static void startRun(Minecraft mc, Player t) {
        target = t;
        queue.clear(); history.clear(); pending = null; q1 = null; q2 = null; failMsg = null; lastDetonation = -999; hitIds.clear(); forceReady = false; airborneSeen = false; landedLogged = false;
        queue.add(new Job(K.PLAN_FIRST, null));
        wait = 0; jobTicks = 0; totalTicks = 0; lastAimTick = -1;
        holdRun = false; chase = false;
        running = true;
        armed = false;
    }

    /** Spieler unter deinem Fadenkreuz (für deinen eigenen Schlag). */
    private static Player crosshairPlayer(Minecraft mc) {
        if (mc.hitResult instanceof EntityHitResult hit && hit.getType() == HitResult.Type.ENTITY
                && hit.getEntity() instanceof Player p && p != mc.player) return p;
        return null;
    }

    private static void stop(Minecraft mc, String msg) {
        running = false; holdRun = false; chase = false; armed = false;
        queue.clear(); pending = null;
        releaseKeys(mc);
        say(mc, msg);
    }

    // ------------------------------------------------------------ Hauptschleife

    public static void tick(Minecraft mc) {
        if (mc.options != null) { // steigende Flanke deiner Angriffstaste
            boolean down = mc.options.keyAttack.isDown();
            userEdge = down && !prevAttackDown;
            prevAttackDown = down;
        }
        if (!running && armed && userEdge && mc.player != null && mc.level != null && mc.screen == null) {
            Player t = crosshairPlayer(mc);
            if (t != null && mc.player.distanceTo(t) <= 6.0F) { startRun(mc, t); userEdge = false; }
        }
        if (!running) return;
        tickInner(mc);
        if (mc.options != null) {
            if (running && (holdRun || chase)) { // Laufen + Sprinten aufrechterhalten
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                forwardHeld = true; sprintHeld = true;
            } else {
                releaseKeys(mc);
            }
        }
    }

    private static void tickInner(Minecraft mc) {
        chase = false;
        if (mc.player == null || mc.level == null || mc.gameMode == null || mc.screen != null) {
            running = false; holdRun = false; queue.clear(); return;
        }
        totalTicks++;
        if (target == null || target.isRemoved() || !target.isAlive()) { stop(mc, "Gegner nicht mehr da"); return; }
        if (totalTicks > 300) { stop(mc, "Zeitüberschreitung (gesamt)"); return; }

        history.add(target.position());
        if (history.size() > 8) history.remove(0);
        boolean airNow = heightAboveGround(mc, target) > 0.35;
        if (airNow) airborneSeen = true;
        else if (airborneSeen && !landedLogged) { landedLogged = true; dbg(mc, "Gegner ist gelandet (Tick " + totalTicks + ")"); }

        for (int guard = 0; guard < 4; guard++) {
            Job j = queue.peek();
            if (j == null) { stop(mc, "Triple Tap fertig"); return; }

            if (wait > 0) { wait--; Vec3 pre = aimPoint(mc, j); if (pre != null) setAim(mc, pre); return; }

            Vec3 ap = aimPoint(mc, j);
            boolean ready = (ap == null) || forceReady || aimAndReady(mc, ap);
            forceReady = false;

            int r = run(mc, j, ready);
            if (r < 0) { stop(mc, failMsg != null ? failMsg : "Abgebrochen bei Schritt " + j.kind()); return; }
            if (r == 0) {
                if (++jobTicks > timeout(j.kind())) stop(mc, timeoutMsg(j.kind()));
                return;
            }

            queue.poll();
            if (pending != null) {
                for (int i = pending.size() - 1; i >= 0; i--) queue.addFirst(pending.get(i));
                pending = null;
            }
            jobTicks = 0;

            Job nxt = queue.peek();
            wait = (j.kind() == K.PLACE_CRYSTAL && nxt != null && nxt.kind() == K.HIT_CRYSTAL) ? Config.hitDelay : 0;
            if (nxt != null) { Vec3 np = aimPoint(mc, nxt); if (np != null) setAim(mc, np); } // schon vordrehen

            boolean planningStep = (ap == null) || j.kind() == K.APPROACH;
            // Obsidian -> Crystal und Crystal-Schlag -> nächstes Crystal auf DEMSELBEN Block: im selben Tick (schneller).
            // Der Server verarbeitet die Pakete der Reihe nach, das neue Crystal wird also gleich nach der Explosion gesetzt.
            boolean sameCellChain = nxt != null && nxt.kind() == K.PLACE_CRYSTAL && wait == 0
                    && ((j.kind() == K.PLACE_OBI && cell(nxt) != null && cell(nxt).equals(cell(j))) || j.kind() == K.HIT_CRYSTAL);
            if (sameCellChain) { forceReady = true; continue; }
            if (!planningStep) return; // Aktion war's -> nächster Tick
        }
    }

    private static int timeout(K k) {
        return switch (k) {
            case APPROACH, SPRINT_HIT -> 120;
            case PLAN_FIRST -> 10;
            case PLAN_SECOND -> 10;
            case WAIT_USER_HIT -> 80;
            default -> 30;
        };
    }

    private static String timeoutMsg(K k) {
        return switch (k) {
            case HIT_CRYSTAL -> "Crystal wurde nicht gesetzt (Platz blockiert, Server lehnt ab oder zu weit weg)";
            case PLACE_OBI -> "Obsidian konnte nicht gesetzt werden";
            case PLACE_CRYSTAL -> "Crystal konnte nicht gesetzt werden";
            case APPROACH -> "Gegner nicht erreicht";
            case SPRINT_HIT -> "Sprint-Hit nicht möglich (zu weit weg?)";
            case AIR_HIT -> "Gegner in der Luft nicht erreicht";
            default -> "Zeitüberschreitung bei Schritt " + k;
        };
    }

    private static BlockPos cell(Job j) {
        BlockPos p = j.pos();
        if (p == Q1_MARK) return q1;
        if (p == Q2_MARK) return q2;
        return p;
    }

    private static int run(Minecraft mc, Job j, boolean ready) {
        switch (j.kind()) {
            case APPROACH: return approach(mc);
            case PLAN_FIRST: return planFirst(mc);
            case PLACE_OBI: return placeObi(mc, j, ready);
            case PLACE_CRYSTAL: return placeCrystal(mc, cell(j), ready) ? 1 : 0;
            case SPRINT_HIT: return sprintHit(mc, ready);
            case HIT_CRYSTAL: return hitCrystal(mc, cell(j), ready);
            case AIR_HIT: return airHit(mc, ready);
            case WAIT_USER_HIT: return waitUserHit();
            case PLAN_SECOND: return planSecond(mc);
            default: return -1;
        }
    }

    // ------------------------------------------------------------ Schritte

    /** Auf den Gegner zulaufen (Kamera schaut ihn an), bis Obsidian/Crystal neben ihm erreichbar sind. */
    private static int approach(Minecraft mc) {
        double d = mc.player.getEyePosition().distanceTo(target.getBoundingBox().getCenter());
        return d <= 4.2 ? 1 : 0;
    }

    private static int planFirst(Minecraft mc) {
        Direction toPlayer = nearestHorizontal(mc.player.getX() - target.getX(), mc.player.getZ() - target.getZ());
        q1 = pickCell(mc, target.position(), prefs(toPlayer), null);
        if (q1 == null) {
            failMsg = "Kein freier Platz neben dem Gegner für Obsidian + Crystal";
            return jobTicks >= 8 ? -1 : 0; // ein paar Ticks erneut versuchen (Gegner bewegt sich)
        }
        dbg(mc, "Obsidian 1 bei " + q1.getX() + "," + q1.getY() + "," + q1.getZ() + "  Abstand zum Gegner " + f(mc.player.distanceTo(target)));
        // Zweites Obsidian gleich jetzt planen: in Richtung, in die dein Schlag den Gegner schickt (von dir weg)
        Vec3 fv = new Vec3(target.getX() - mc.player.getX(), 0, target.getZ() - mc.player.getZ());
        fv = fv.lengthSqr() > 1.0E-4 ? fv.normalize() : new Vec3(1, 0, 0);
        Direction fwdDir = nearestHorizontal(fv.x, fv.z);
        q2Land = target.position().add(fv.x * 1.5, 0, fv.z * 1.5);
        q2Dir = fwdDir;
        q2 = pickCell(mc, q2Land, prefs(fwdDir), q1);
        if (q2 == null) q2 = pickCell(mc, target.position(), prefs(fwdDir), q1);
        if (q2 == null) q2 = pickCell(mc, Vec3.atCenterOf(q1), prefs(fwdDir), q1);
        dbg(mc, "Obsidian 2: " + (q2 == null ? "keins (alles auf Obsidian 1)" : q2.getX() + "," + q2.getY() + "," + q2.getZ()));

        if (q2 != null) {
            // Alles so früh wie möglich: Obsidian 2 beim Warten auf Crystal 1, Crystal 2 sofort nach Explosion 1,
            // dann Luft-Hit, dann Crystal 2 schlagen, Crystal 3 sofort nachsetzen und schlagen.
            pending = List.of(
                    new Job(K.PLACE_OBI, Q1_MARK), new Job(K.PLACE_CRYSTAL, Q1_MARK),
                    new Job(K.PLACE_OBI, Q2_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK),
                    new Job(K.PLACE_CRYSTAL, Q2_MARK), new Job(K.AIR_HIT, null),
                    new Job(K.HIT_CRYSTAL, Q2_MARK), new Job(K.PLACE_CRYSTAL, Q2_MARK), new Job(K.HIT_CRYSTAL, Q2_MARK));
        } else {
            pending = List.of(
                    new Job(K.PLACE_OBI, Q1_MARK), new Job(K.PLACE_CRYSTAL, Q1_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK),
                    new Job(K.AIR_HIT, null),
                    new Job(K.PLACE_CRYSTAL, Q1_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK),
                    new Job(K.PLACE_CRYSTAL, Q1_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK));
        }
        return 1;
    }

    private static int placeObi(Minecraft mc, Job j, boolean ready) {
        BlockPos q = cell(j);
        if (q == null) return -1;
        if (validBase(mc, q)) return 1;
        if (!ready) return 0;
        // Direkt vor dem Setzen prüfen: steht jemand (du oder der Gegner) inzwischen im Weg? Dann neuen Platz suchen.
        if (!cellFree(mc, q)) {
            BlockPos n = (j.pos() == Q2_MARK)
                    ? pickCell(mc, q2Land, prefs(q2Dir), q1)
                    : pickCell(mc, target.position(), prefs(nearestHorizontal(mc.player.getX() - target.getX(), mc.player.getZ() - target.getZ())), null);
            if (n != null && !n.equals(q)) { if (j.pos() == Q2_MARK) q2 = n; else q1 = n; }
            return 0;
        }
        if (jobTicks % 3 != 0) return 0;
        if (!placeObsidianRaw(mc, q)) { failMsg = "Kein Obsidian in der Hotbar"; return -1; }
        return validBase(mc, q) ? 1 : 0;
    }

    /** Ist die Obsidian-Zelle + die 2 Blöcke darüber (Crystal) frei von Entities (du, Gegner, ...)? */
    private static boolean cellFree(Minecraft mc, BlockPos q) {
        if (!mc.level.isEmptyBlock(q) || !mc.level.isEmptyBlock(q.above()) || !mc.level.isEmptyBlock(q.above(2))) return false;
        AABB column = new AABB(q.getX(), q.getY(), q.getZ(), q.getX() + 1.0, q.getY() + 3.0, q.getZ() + 1.0);
        if (!mc.level.getEntities((Entity) null, column).isEmpty()) return false;
        // Sicherheitsabstand zu dir (damit du nicht in den Block hineinläufst)
        return !(Math.abs(q.getX() + 0.5 - mc.player.getX()) < 1.2 && Math.abs(q.getZ() + 0.5 - mc.player.getZ()) < 1.2
                && mc.player.getY() < q.getY() + 3.0 && mc.player.getY() + 1.8 > q.getY());
    }

    private static boolean placeCrystal(Minecraft mc, BlockPos base, boolean ready) {
        if (!ready) return false;
        if (!freshCrystalsAt(mc, base).isEmpty()) return false; // dort steht schon ein (neues) Crystal
        if (!validBase(mc, base) || !mc.level.isEmptyBlock(base.above())) return false;
        return placeCrystalRaw(mc, base);
    }

    private static boolean placeObsidianRaw(Minecraft mc, BlockPos q) {
        if (!select(mc, Items.OBSIDIAN)) return false;
        BlockPos floor = q.below();
        Vec3 v = new Vec3(floor.getX() + 0.5, floor.getY() + 1.0, floor.getZ() + 0.5);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(v, Direction.UP, floor, false));
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private static boolean placeCrystalRaw(Minecraft mc, BlockPos base) {
        if (!select(mc, Items.END_CRYSTAL)) return false;
        Vec3 v = new Vec3(base.getX() + 0.5, base.getY() + 1.0, base.getZ() + 0.5);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(v, Direction.UP, base, false));
        mc.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    /** Sprint-Hit mit der Faust, sobald in Reichweite, sprintend und die Kamera auf den Gegner zeigt. */
    private static int sprintHit(Minecraft mc, boolean ready) {
        if (mc.player.distanceTo(target) > 3.4) return 0; // weiterlaufen
        if (!ready) return 0;
        if (!mc.player.isSprinting() && jobTicks < 40) return 0;
        selectFist(mc);
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND);
        holdRun = false; // Laufen beenden
        return 1;
    }

    private static int hitCrystal(Minecraft mc, BlockPos base, boolean ready) {
        List<EndCrystal> list = freshCrystalsAt(mc, base);
        if (list.isEmpty()) {
            // Noch kein neues Crystal da: nach einiger Zeit erneut setzen (Server hat evtl. abgelehnt)
            if (jobTicks >= 8 && jobTicks % 8 == 0) {
                if (!validBase(mc, base)) placeObsidianRaw(mc, base);
                else placeCrystalRaw(mc, base);
            }
            return 0;
        }
        EndCrystal c = list.get(0);
        if (mc.player.getEyePosition().distanceTo(c.getBoundingBox().getCenter()) > 5.0) return 0; // kein Hinterherlaufen
        if (!ready) return 0;
        if (totalTicks - lastDetonation < Config.crystalGap) return 0; // Abstand zur letzten Explosion (einstellbar im Menü)
        mc.gameMode.attack(mc.player, c);
        mc.player.swing(InteractionHand.MAIN_HAND);
        hitIds.add(c.getId());
        dbg(mc, "Crystal geschlagen, " + (lastDetonation < 0 ? "erstes" : (totalTicks - lastDetonation) + " Ticks nach dem vorigen"));
        lastDetonation = totalTicks;
        return 1;
    }

    /** Gegner in der Luft schlagen (Faust), läuft hinterher falls nötig. */
    private static int airHit(Minecraft mc, boolean ready) {
        Vec3 eye = mc.player.getEyePosition();
        AABB box = target.getBoundingBox();
        double d = Math.sqrt(box.distanceToSqr(eye));        // Abstand Auge -> Hitbox (so prüft es der Server)
        double h = heightAboveGround(mc, target);

        if (jobTicks >= 10) {
            dbg(mc, "Luft-Hit uebersprungen: Abstand " + f(d) + ", Hoehe " + f(h));
            say(mc, "Luft-Hit nicht moeglich (zu weit weg oder nicht in der Luft)");
            return 1; // weiter mit den letzten Crystals
        }
        if (d > 3.1) return 0;            // normale Schlag-Reichweite, kein Hinterherlaufen
        if (h <= 0.35) return 0;          // nur schlagen, wenn er WIRKLICH in der Luft ist

        // Die Blickrichtung, die der Server kennt, muss die Hitbox des Gegners treffen (sonst wird der Schlag evtl. ignoriert)
        double yr = Math.toRadians(serverYaw), pr = Math.toRadians(serverPitch);
        Vec3 look = new Vec3(-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr));
        if (box.inflate(0.15).clip(eye, eye.add(look.scale(3.4))).isEmpty()) return 0;

        selectFist(mc);
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND);
        dbg(mc, "Luft-Hit! Abstand " + f(d) + ", Hoehe " + f(h));
        return 1;
    }

    /** Höhe der Füße über dem Boden darunter (Blöcke). */
    private static double heightAboveGround(Minecraft mc, Player p) {
        BlockPos feet = BlockPos.containing(p.getX(), p.getY(), p.getZ());
        BlockPos floor = findFloor(mc, feet.below());
        if (floor == null) return 99.0; // kein Boden in Sicht -> in der Luft
        return p.getY() - (floor.getY() + 1.0);
    }

    /** Wartet auf DEINEN Luft-Hit (Kamera zeigt dabei auf den Gegner). Nach 2 s geht es auch ohne weiter. */
    private static int waitUserHit() {
        if (userEdge) return 1;
        if (jobTicks >= 40) return 1;
        return 0;
    }

    /** Misst 2 Ticks lang die Geschwindigkeit, berechnet die Landestelle und plant die letzten 2 Crystals. */
    private static int planSecond(Minecraft mc) {
        if (jobTicks < 2) return 0;
        Vec3 v = velocity();
        Direction dirV = (Math.abs(v.x) < 0.02 && Math.abs(v.z) < 0.02)
                ? nearestHorizontal(target.getX() - mc.player.getX(), target.getZ() - mc.player.getZ())
                : nearestHorizontal(v.x, v.z);

        // Wo ist der Gegner, wenn die Crystals explodieren (ca. 8 Ticks später)? Dort das Obsidian, nicht an der späteren Landestelle.
        Vec3 land = predictLanding(mc, target.position(), v, 8);
        q2Land = land; q2Dir = dirV;
        q2 = pickCell(mc, land, prefs(dirV), q1);                              // 1. Landestelle
        if (q2 == null) q2 = pickCell(mc, target.position(), prefs(dirV), q1); // 2. neben dem Gegner jetzt
        if (q2 == null) q2 = pickCell(mc, Vec3.atCenterOf(q1), prefs(dirV), q1); // 3. neben dem ersten Obsidian
        if (q2 == null) say(mc, "Kein Platz fuer das zweite Obsidian - nutze das erste");
        dbg(mc, "Flug v=" + f(v.x) + "," + f(v.y) + "," + f(v.z) + "  Obsidian 2: " + (q2 == null ? "keins" : q2.getX() + "," + q2.getY() + "," + q2.getZ()));

        if (q2 != null) { // Obsidian in Flugrichtung, dann 2 Crystals nacheinander auf DIESES Obsidian
            pending = List.of(
                    new Job(K.PLACE_OBI, Q2_MARK),
                    new Job(K.PLACE_CRYSTAL, Q2_MARK), new Job(K.HIT_CRYSTAL, Q2_MARK),
                    new Job(K.PLACE_CRYSTAL, Q2_MARK), new Job(K.HIT_CRYSTAL, Q2_MARK));
        } else {          // kein Platz in Flugrichtung -> beide Crystals nacheinander auf den ersten Block
            pending = List.of(
                    new Job(K.PLACE_CRYSTAL, Q1_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK),
                    new Job(K.PLACE_CRYSTAL, Q1_MARK), new Job(K.HIT_CRYSTAL, Q1_MARK));
        }
        return 1;
    }

    // ------------------------------------------------------------ Zielen

    private static Vec3 aimPoint(Minecraft mc, Job j) {
        switch (j.kind()) {
            case APPROACH:
            case SPRINT_HIT:
            case WAIT_USER_HIT:
                return target.getBoundingBox().getCenter();
            case AIR_HIT: // etwas vorhalten, der Gegner fliegt
                return target.getBoundingBox().getCenter().add(velocity().scale(1.0));
            case PLACE_OBI: {
                BlockPos f = cell(j).below();
                return new Vec3(f.getX() + 0.5, f.getY() + 1.0, f.getZ() + 0.5);
            }
            case PLACE_CRYSTAL:
                return new Vec3(cell(j).getX() + 0.5, cell(j).getY() + 1.0, cell(j).getZ() + 0.5);
            case HIT_CRYSTAL: {
                List<EndCrystal> list = freshCrystalsAt(mc, cell(j));
                if (!list.isEmpty()) return list.get(0).getBoundingBox().getCenter();
                return new Vec3(cell(j).getX() + 0.5, cell(j).getY() + 2.0, cell(j).getZ() + 0.5);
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
        serverYaw = mc.player.getYRot();   // das hat der Server zuletzt von uns bekommen
        serverPitch = mc.player.getXRot();
        setAim(mc, p);
        return ready;
    }

    // ------------------------------------------------------------ Berechnung

    private static boolean isAirborne() {
        if (history.size() < 2) return false;
        return Math.abs(history.get(history.size() - 1).y - history.get(history.size() - 2).y) > 0.05;
    }

    private static Vec3 velocity() {
        int n = history.size();
        if (n < 3) return Vec3.ZERO;
        return history.get(n - 1).subtract(history.get(n - 3)).scale(0.5);
    }

    /** Flugsimulation: Schwerkraft 0.08, Luftwiderstand 0.98 (vertikal) / 0.91 (horizontal). */
    private static Vec3 predictLanding(Minecraft mc, Vec3 start, Vec3 v, int maxTicks) {
        Vec3 sim = start;
        double vx = v.x, vy = v.y, vz = v.z;
        for (int t = 0; t < maxTicks; t++) {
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

    /**
     * Freie Zelle (Obsidian-Position) neben 'around'. Die ganze Spalte (Obsidian + 2 Blöcke Crystal-Platz)
     * muss frei von Entities sein, sonst lehnt der Server das Crystal ab. Crystal muss auch schlagbar sein.
     */
    private static BlockPos pickCell(Minecraft mc, Vec3 around, Direction[] order, BlockPos avoid) {
        BlockPos center = BlockPos.containing(around.x, around.y, around.z);
        Vec3 eye = mc.player.getEyePosition();
        Vec3 fwd = new Vec3(target.getX() - mc.player.getX(), 0, target.getZ() - mc.player.getZ()); // Richtung zum Gegner = "vorne"
        boolean hasFwd = fwd.lengthSqr() > 1.0E-4;
        if (hasFwd) fwd = fwd.normalize();
        for (int dist = 1; dist <= 2; dist++) {
            for (Direction d : order) {
                BlockPos cell = center.relative(d, dist);
                BlockPos floor = findFloor(mc, cell.below());
                if (floor == null) continue;
                BlockPos q = floor.above();
                if (avoid != null && q.equals(avoid)) continue;
                if (!mc.level.isEmptyBlock(q) || !mc.level.isEmptyBlock(q.above()) || !mc.level.isEmptyBlock(q.above(2))) continue;
                AABB column = new AABB(q.getX(), q.getY(), q.getZ(), q.getX() + 1.0, q.getY() + 3.0, q.getZ() + 1.0);
                if (!mc.level.getEntities((Entity) null, column).isEmpty()) continue;
                if (!cellFree(mc, q)) continue; // inkl. Sicherheitsabstand zu dir
                if (hasFwd) { // nie hinter oder neben dir
                    double ahead = (q.getX() + 0.5 - mc.player.getX()) * fwd.x + (q.getZ() + 0.5 - mc.player.getZ()) * fwd.z;
                    if (ahead < 0.5) continue;
                }
                if (eye.distanceTo(Vec3.atCenterOf(q)) > 4.2) continue;
                if (eye.distanceTo(new Vec3(q.getX() + 0.5, q.getY() + 2.0, q.getZ() + 0.5)) > 4.2) continue;
                return q;
            }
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

    /** Crystals an dieser Stelle, die wir noch nicht geschlagen haben. */
    private static List<EndCrystal> freshCrystalsAt(Minecraft mc, BlockPos base) {
        List<EndCrystal> out = new ArrayList<>(crystalsAt(mc, base));
        out.removeIf(e -> hitIds.contains(e.getId()));
        return out;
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

    private static void dbg(Minecraft mc, String msg) {
        if (DEBUG && mc.player != null) mc.player.displayClientMessage(Component.literal("[TT] " + msg), false);
    }

    private static String f(double d) { return String.format("%.1f", d); }

    private static void say(Minecraft mc, String msg) {
        if (mc.gui != null) mc.gui.setOverlayMessage(Component.literal(msg), false);
    }
}
