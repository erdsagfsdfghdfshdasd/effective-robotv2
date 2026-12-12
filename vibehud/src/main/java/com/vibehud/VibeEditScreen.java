package com.vibehud;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/** Drag the card, the top pill and the lyrics wherever you want. Esc saves. */
public class VibeEditScreen extends Screen {
    private final Config cfg;
    private final HudRenderer hud;
    private int dragging = 0; // 1 card, 2 pill, 3 lyrics
    private int lastX, lastY;
    private boolean wasDown;

    public VibeEditScreen(Config cfg, HudRenderer hud) {
        super(Text.literal("VibeHUD layout"));
        this.cfg = cfg;
        this.hud = hud;
    }

    @Override
    protected void init() {
        hud.editing = true;
    }

    @Override
    public void removed() {
        hud.editing = false;
        cfg.save();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private static boolean inside(int[] b, int mx, int my) {
        return mx >= b[0] && mx <= b[0] + b[2] && my >= b[1] && my <= b[1] + b[3];
    }

    private static void box(DrawContext c, int[] b, int color) {
        c.fill(b[0] - 1, b[1] - 1, b[0] + b[2] + 1, b[1], color);
        c.fill(b[0] - 1, b[1] + b[3], b[0] + b[2] + 1, b[1] + b[3] + 1, color);
        c.fill(b[0] - 1, b[1], b[0], b[1] + b[3], color);
        c.fill(b[0] + b[2], b[1], b[0] + b[2] + 1, b[1] + b[3], color);
    }

    @Override
    public void render(DrawContext c, int mx, int my, float delta) {
        // The HUD itself is already drawn underneath this screen (with demo data in edit mode).
        int W = width, H = height;
        long win = MinecraftClient.getInstance().getWindow().getHandle();
        boolean down = GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;

        if (GLFW.glfwGetKey(win, GLFW.GLFW_KEY_R) == GLFW.GLFW_PRESS) {
            cfg.cardX = cfg.cardY = cfg.pillX = cfg.pillY = cfg.lyricsX = cfg.lyricsY = 0;
        }

        if (down && !wasDown) {
            if (inside(hud.cardBounds(W, H), mx, my)) dragging = 1;
            else if (inside(hud.pillBounds(W), mx, my)) dragging = 2;
            else if (inside(hud.lyricsBounds(W, H), mx, my)) dragging = 3;
            else dragging = 0;
        }
        if (down && dragging != 0) {
            int dx = mx - lastX, dy = my - lastY;
            switch (dragging) {
                case 1 -> {
                    cfg.cardX += dx;
                    cfg.cardY += dy;
                    int[] b = hud.cardBounds(W, H);
                    cfg.cardX -= Math.max(0, -b[0]) - Math.max(0, b[0] + b[2] - W);
                    cfg.cardY -= Math.max(0, -b[1]) - Math.max(0, b[1] + b[3] - H);
                }
                case 2 -> {
                    cfg.pillX += dx;
                    cfg.pillY += dy;
                    int[] b = hud.pillBounds(W);
                    cfg.pillX -= Math.max(0, -b[0]) - Math.max(0, b[0] + b[2] - W);
                    cfg.pillY -= Math.max(0, -b[1]) - Math.max(0, b[1] + b[3] - H);
                }
                case 3 -> {
                    cfg.lyricsX = Math.max(-W / 2, Math.min(W / 2, cfg.lyricsX + dx));
                    cfg.lyricsY = Math.max((int) (-H * 0.55), Math.min((int) (H * 0.30), cfg.lyricsY + dy));
                }
            }
        }
        if (!down) dragging = 0;
        wasDown = down;
        lastX = mx;
        lastY = my;

        box(c, hud.cardBounds(W, H), dragging == 1 ? 0xFFFFC832 : 0x88FFFFFF);
        box(c, hud.pillBounds(W), dragging == 2 ? 0xFFFFC832 : 0x88FFFFFF);
        box(c, hud.lyricsBounds(W, H), dragging == 3 ? 0xFFFFC832 : 0x44FFFFFF);

        String hint = "Drag the boxes to move them  -  R: reset  -  Esc: save & close";
        c.drawCenteredTextWithShadow(textRenderer, hint, W / 2, H / 2 - 4, 0xFFFFFFFF);
    }
}
