package com.vibehud;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class VibeHudClient implements ClientModInitializer {
    public static final String ID = "vibehud";

    private static Config cfg;
    private static MediaReader media;
    private static LyricsService lyrics;
    private static AlbumArt art;
    private static HudRenderer renderer;

    private static boolean openEditor = false;
    private static boolean wasMouseDown = false;
    private static long lastMsgAt = 0;
    private static String lastMsg = "";

    @Override
    public void onInitializeClient() {
        cfg = Config.load();
        media = new MediaReader();
        lyrics = new LyricsService();
        art = new AlbumArt();

        media.onTrackChange = t -> {
            art.clear();
            lyrics.load(t);
        };
        media.onArt = art::loadBytes;
        media.onMessage = VibeHudClient::chatThrottled;
        media.start();

        renderer = new HudRenderer(cfg, media, lyrics, art);
        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES,
                Identifier.of(ID, "hud"), (ctx, tick) -> renderer.render(ctx, tick));

        KeyBinding.Category cat = KeyBinding.Category.create(Identifier.of(ID, "keys"));
        KeyBinding kPlay = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.vibehud.playpause", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_BACKSLASH, cat));
        KeyBinding kNext = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.vibehud.next", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_BRACKET, cat));
        KeyBinding kPrev = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.vibehud.prev", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_BRACKET, cat));
        KeyBinding kEdit = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.vibehud.edit", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, cat));
        KeyBinding kToggle = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.vibehud.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, cat));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (kPlay.wasPressed()) media.playPause();
            while (kNext.wasPressed()) media.next();
            while (kPrev.wasPressed()) media.previous();
            while (kEdit.wasPressed()) openEditor = true;
            if (openEditor) {
                openEditor = false;
                mc.setScreen(new VibeEditScreen(cfg, renderer));
            }
            pollCardClicks(mc);
            while (kToggle.wasPressed()) {
                boolean on = !(cfg.card || cfg.pill || cfg.lyrics);
                cfg.card = on;
                cfg.pill = on;
                cfg.lyrics = on;
                cfg.save();
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> {
            if (!MediaReader.supported()) chat("VibeHUD only reads media on Windows.");
        });

        registerCommands();
    }

    /** Lets you click prev / pause / next on the card whenever a screen with a free cursor is open (chat, inventory...). */
    private static void pollCardClicks(MinecraftClient mc) {
        if (mc.currentScreen == null || mc.currentScreen instanceof VibeEditScreen) {
            wasMouseDown = false;
            return;
        }
        long win = mc.getWindow().getHandle();
        boolean down = GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        if (down && !wasMouseDown) {
            int sw = mc.getWindow().getScaledWidth(), sh = mc.getWindow().getScaledHeight();
            int mx = (int) (mc.mouse.getX() * sw / (double) mc.getWindow().getWidth());
            int my = (int) (mc.mouse.getY() * sh / (double) mc.getWindow().getHeight());
            switch (renderer.buttonAt(mx, my, sw, sh)) {
                case 1 -> media.previous();
                case 2 -> media.playPause();
                case 3 -> media.next();
                default -> {
                }
            }
        }
        wasMouseDown = down;
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(literal("vibe")
                        .then(literal("help").executes(ctx -> {
                            var s = ctx.getSource();
                            s.sendFeedback(Text.literal("VibeHUD shows whatever Windows says is playing.").formatted(Formatting.GREEN));
                            s.sendFeedback(Text.literal("/vibe now - show what it currently detects"));
                            s.sendFeedback(Text.literal("/vibe move - drag the HUD parts, /vibe resetpos"));
                            s.sendFeedback(Text.literal("/vibe card | pill | lyrics | orbit | fx - toggle parts"));
                            s.sendFeedback(Text.literal("/vibe offset <ms> - shift lyric timing"));
                            s.sendFeedback(Text.literal("Click the card buttons while chat/inventory is open, or use keys: \\ ] ["));
                            return 1;
                        }))
                        .then(literal("now").executes(ctx -> {
                            MediaReader.Track t = media.track();
                            ctx.getSource().sendFeedback(Text.literal(t == null
                                    ? "Nothing detected. Play something in Spotify / your browser."
                                    : "Detected: " + t.artist() + " - " + t.title()
                                    + (media.isPlaying() ? " (playing)" : " (paused)")));
                            ctx.getSource().sendFeedback(Text.literal("Cover art: " + media.artStatus + " / " + art.status));
                            return 1;
                        }))
                        .then(literal("move").executes(ctx -> {
                            openEditor = true;
                            return 1;
                        }))
                        .then(literal("resetpos").executes(ctx -> {
                            cfg.cardX = cfg.cardY = cfg.pillX = cfg.pillY = cfg.lyricsX = cfg.lyricsY = 0;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("HUD positions reset."));
                            return 1;
                        }))
                        .then(literal("card").executes(ctx -> {
                            cfg.card = !cfg.card;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("Card: " + (cfg.card ? "on" : "off")));
                            return 1;
                        }))
                        .then(literal("pill").executes(ctx -> {
                            cfg.pill = !cfg.pill;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("Top pill: " + (cfg.pill ? "on" : "off")));
                            return 1;
                        }))
                        .then(literal("orbit").executes(ctx -> {
                            cfg.orbit = !cfg.orbit;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("World lyrics (floating around you): " + (cfg.orbit ? "on" : "off")));
                            return 1;
                        }))
                        .then(literal("fx").executes(ctx -> {
                            cfg.fx = !cfg.fx;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("Effects (particles, glow, pulse): " + (cfg.fx ? "on" : "off")));
                            return 1;
                        }))
                        .then(literal("lyrics").executes(ctx -> {
                            cfg.lyrics = !cfg.lyrics;
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("On-screen lyrics: " + (cfg.lyrics ? "on" : "off")));
                            return 1;
                        }))
                        .then(literal("offset").then(argument("ms", IntegerArgumentType.integer(-5000, 5000)).executes(ctx -> {
                            cfg.lyricsOffsetMs = IntegerArgumentType.getInteger(ctx, "ms");
                            cfg.save();
                            ctx.getSource().sendFeedback(Text.literal("Lyrics offset: " + cfg.lyricsOffsetMs + " ms"));
                            return 1;
                        })))));
    }

    private static void chatThrottled(String msg) {
        long now = System.currentTimeMillis();
        if (msg.equals(lastMsg) && now - lastMsgAt < 30_000) return;
        lastMsg = msg;
        lastMsgAt = now;
        chat(msg);
    }

    public static void chat(String msg) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.execute(() -> {
            if (mc.player != null) {
                mc.player.sendMessage(Text.literal("[VibeHUD] ").formatted(Formatting.GREEN)
                        .append(Text.literal(msg).formatted(Formatting.WHITE)), false);
            }
        });
    }
}
