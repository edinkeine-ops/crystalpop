package com.nicely.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/** Schlägt automatisch einen End Crystal, sobald das Fadenkreuz darauf zeigt. */
public class AutoHit {
    public static void tick(Minecraft mc) {
        if (mc.player == null || mc.gameMode == null || mc.screen != null) return;
        if (mc.hitResult instanceof EntityHitResult hit
                && hit.getType() == HitResult.Type.ENTITY
                && hit.getEntity() instanceof EndCrystal crystal) {
            mc.gameMode.attack(mc.player, crystal);
            mc.player.swing(InteractionHand.MAIN_HAND);
        }
    }
}
