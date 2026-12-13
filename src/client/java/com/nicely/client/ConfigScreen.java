package com.nicely.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.Component;

public class ConfigScreen extends Screen {
    private final Screen parent;

    public ConfigScreen(Screen parent) {
        super(Component.literal("CrystalPop"));
        this.parent = parent;
    }

    private static Component onOff(String label, boolean v) {
        return Component.literal(label + ": " + (v ? "§aAN" : "§cAUS"));
    }

    private Component keyLabel() {
        return Component.literal("Taste Auto Triple Tap: §e[ ")
                .append(DtabshowerClient.tripleKey().getTranslatedKeyMessage())
                .append(Component.literal(" §e]  §7(klicken zum Ändern)"));
    }

    @Override
    protected void init() {
        int w = 240, x = this.width / 2 - w / 2, gap = 22;
        int y = this.height / 2 - 111 + 40;

        Button b1 = Button.builder(onOff("Totem-Anzeige", Config.popDisplay), b -> {
            Config.popDisplay = !Config.popDisplay; b.setMessage(onOff("Totem-Anzeige", Config.popDisplay)); }).bounds(x, y, w, 20).build();
        Button b2 = Button.builder(onOff("Anzeige auch im Chat", Config.popInChat), b -> {
            Config.popInChat = !Config.popInChat; b.setMessage(onOff("Anzeige auch im Chat", Config.popInChat)); }).bounds(x, y + gap, w, 20).build();
        Button b3 = Button.builder(onOff("Auto-Hit (Crystal im Fadenkreuz)", Config.autoHit), b -> {
            Config.autoHit = !Config.autoHit; b.setMessage(onOff("Auto-Hit (Crystal im Fadenkreuz)", Config.autoHit)); }).bounds(x, y + gap * 2, w, 20).build();
        Button b4 = Button.builder(onOff("Auto Triple Tap", Config.tripleEnabled), b -> {
            Config.tripleEnabled = !Config.tripleEnabled; b.setMessage(onOff("Auto Triple Tap", Config.tripleEnabled)); }).bounds(x, y + gap * 3, w, 20).build();
        Button b5 = Button.builder(Component.literal("Schlag-Verzögerung: " + Config.hitDelay + " Tick(s)"), b -> {
            Config.hitDelay = (Config.hitDelay + 1) % 5; b.setMessage(Component.literal("Schlag-Verzögerung: " + Config.hitDelay + " Tick(s)")); })
            .bounds(x, y + gap * 4, w, 20).build();
        Button keyBtn = Button.builder(keyLabel(), b -> {
            Config.save();
            this.minecraft.setScreen(new KeyBindsScreen(this, this.minecraft.options)); }).bounds(x, y + gap * 5, w, 20).build();
        Button done = Button.builder(Component.literal("Fertig"), b -> onClose()).bounds(x, y + gap * 6 + 6, w, 20).build();

        addRenderableWidget(b1); addRenderableWidget(b2); addRenderableWidget(b3);
        addRenderableWidget(b4); addRenderableWidget(b5); addRenderableWidget(keyBtn); addRenderableWidget(done);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.renderBackground(g, mouseX, mouseY, delta);
        int cx = this.width / 2, top = this.height / 2 - 111, bottom = top + 222;
        g.fill(cx - 135, top, cx + 135, bottom, 0xCC0E0E16);
        g.fill(cx - 135, top, cx + 135, top + 2, 0xFF39FF88);
        g.fill(cx - 135, bottom - 2, cx + 135, bottom, 0xFF39FF88);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        int cx = this.width / 2, top = this.height / 2 - 111;
        g.drawCenteredString(this.font, Component.literal("§l§aCrystalPop"), cx, top + 10, 0xFFFFFFFF);
        g.drawCenteredString(this.font, Component.literal("§7Taste = bereit, dann dein erster Schlag, Rest macht die Mod"), cx, top + 24, 0xFFFFFFFF);
        g.drawCenteredString(this.font, Component.literal("§8Nur nutzen, wo es erlaubt ist"), cx, top + 222 - 16, 0xFFFFFFFF);
    }

    @Override
    public void onClose() {
        Config.save();
        this.minecraft.setScreen(parent);
    }
}
