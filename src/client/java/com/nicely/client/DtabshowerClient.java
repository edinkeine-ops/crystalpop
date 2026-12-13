package com.nicely.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.BoolArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public class DtabshowerClient implements ClientModInitializer {
    private static KeyMapping tripleKey;
    private static KeyMapping menuKey;

    public static KeyMapping tripleKey() { return tripleKey; }

    @Override
    public void onInitializeClient() {
        Config.load();

        tripleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.dtabshower.triple", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, KeyMapping.Category.MISC));
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.dtabshower.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, KeyMapping.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            PopTracker.tick(mc);
            AutoTripleTap.tick(mc);
            if (Config.autoHit) AutoHit.tick(mc);

            while (menuKey.consumeClick()) {
                if (mc.screen == null) mc.setScreen(new ConfigScreen(null));
            }
            while (tripleKey.consumeClick()) {
                if (mc.screen != null) continue;
                if (!Config.tripleEnabled) {
                    mc.gui.setOverlayMessage(Component.literal("Auto Triple Tap ist aus (Menü: Rechts-Shift)"), false);
                } else {
                    AutoTripleTap.toggle(mc);
                }
            }
        });

        // /crystalpop autohit true|false  (zusätzlich zum Menü)
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("crystalpop")
                .then(ClientCommandManager.literal("autohit")
                    .then(ClientCommandManager.argument("an", BoolArgumentType.bool())
                        .executes(ctx -> {
                            Config.autoHit = BoolArgumentType.getBool(ctx, "an");
                            Config.save();
                            ctx.getSource().sendFeedback(Component.literal("CrystalPop AutoHit: " + (Config.autoHit ? "AN" : "AUS")));
                            return 1;
                        })))));
    }
}
