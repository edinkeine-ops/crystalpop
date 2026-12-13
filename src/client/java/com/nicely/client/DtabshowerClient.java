package com.nicely.client;

import com.mojang.brigadier.arguments.BoolArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

public class DtabshowerClient implements ClientModInitializer {
    /** Auto-Hit: standardmäßig AUS. Nur in Singleplayer / auf Servern nutzen, wo es erlaubt ist. */
    public static boolean autoHit = false;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            PopTracker.tick(mc);
            if (autoHit) AutoHit.tick(mc);
        });

        // /crystalpop autohit true|false
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("crystalpop")
                .then(ClientCommandManager.literal("autohit")
                    .then(ClientCommandManager.argument("an", BoolArgumentType.bool())
                        .executes(ctx -> {
                            autoHit = BoolArgumentType.getBool(ctx, "an");
                            ctx.getSource().sendFeedback(Component.literal("CrystalPop AutoHit: " + (autoHit ? "AN" : "AUS")));
                            return 1;
                        })))));
    }
}
