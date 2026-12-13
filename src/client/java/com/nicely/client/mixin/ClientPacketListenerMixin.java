package com.nicely.client.mixin;

import com.nicely.client.PopTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Inject(method = "handleEntityEvent", at = @At("TAIL"))
    private void crystalpop$onEntityEvent(ClientboundEntityEventPacket packet, CallbackInfo ci) {
        if (packet.getEventId() != 35) return; // 35 = Totem of Undying
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Entity e = packet.getEntity(mc.level);
        if (e != null) PopTracker.onPop(e);
    }
}
