package com.vibehud;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class HudRenderer {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFFB3B3B3;
    private static final int DIM = 0xFF7A7A7A;
    private static final float STEP = 80f; // degrees between lyric lines on the ring

    // ------------------------------------------------------------ pixel sprites for reactive particles
    private static final String[] SPARK = {".X.", "XXX", ".X."};
    private static final String[] HEART = {".XX.XX.", "XXXXXXX", "XXXXXXX", ".XXXXX.", "..XXX..", "...X..."};
    private static final String[] NOTE = {"..XXX", "..X.X", "..X..", "..X..", "XXX..", "XXX.."};
    private static final String[] STAR = {"...X...", "...X...", "..XXX..", "XXXXXXX", "..XXX..", "...X...", "...X..."};
    private static final String[] FLAKE = {"X..X..X", ".X.X.X.", "..XXX..", "XXXXXXX", "..XXX..", ".X.X.X.", "X..X..X"};
    private static final String[] FLAME = {"...X...", "..XX...", "..XXX..", ".XXXX.X", ".XXXXXX", "XXXXXXX", ".XXXXX."};
    private static final String[] DROP = {"..X..", "..X..", ".XXX.", "XXXXX", "XXXXX", ".XXX."};

    // theme: 0 generic, 1 heart, 2 fire, 3 snow, 4 rain, 5 star, 6 note, 7 dark
    private static final Map<String, Integer> THEMES = new HashMap<>();

    static {
        put(1, "love", "heart", "hearts", "kiss", "baby", "darling", "lover", "romance", "crush");
        put(2, "fire", "burn", "burning", "flame", "flames", "hot", "fireworks", "lit", "smoke");
        put(3, "snow", "cold", "ice", "winter", "frozen", "freeze", "christmas", "snowman", "frost");
        put(4, "rain", "cry", "tears", "crying", "water", "ocean", "sea", "river", "drown", "storm");
        put(5, "star", "stars", "shine", "shining", "light", "bright", "gold", "golden", "diamond", "sparkle", "magic", "sky");
        put(6, "sing", "song", "music", "dance", "dancing", "beat", "sound", "voice", "radio", "melody");
        put(7, "night", "dark", "darkness", "shadow", "ghost", "death", "dead", "demon", "black");
    }

    private static void put(int theme, String... words) {
        for (String w : words) THEMES.put(w, theme);
    }

    private static final class Particle {
        float x, y, vx, vy, life, max, gravity;
        int rgb;
        String[] sprite;
    }

    private final Config cfg;
    private final MediaReader api;
    private final LyricsService lyrics;
    private final AlbumArt art;
    public volatile boolean editing = false;
    private static final MediaReader.Track DEMO = new MediaReader.Track("demo", "Snowman", "Sia", "", 171000);

    // ------------------------------------------------------------ effect state
    private final List<Particle> parts = new ArrayList<>();
    private final List<float[]> rings = new ArrayList<>(); // x, y, age
    private final Random rnd = new Random();
    private final Map<Integer, Float> vis = new HashMap<>();
    private float pulse = 0f;
    private long onsetNs = 0, lastFrameNs = 0;
    private int lastKey = -999, lastLine = -999;
    private boolean wantBurst = false, wantRing = false;
    private String burstWord = "";
    private float tipX, tipY, lineX, lineY;
    private boolean tipValid = false;
    private float dispIdx = 0f;       // smoothed line index for the carousel
    private double faceAngle = 0.0;   // smoothed direction the ring faces
    private boolean faceInit = false;

    public HudRenderer(Config cfg, MediaReader api, LyricsService lyrics, AlbumArt art) {
        this.cfg = cfg;
        this.api = api;
        this.lyrics = lyrics;
        this.art = art;
    }

    private int acc() {
        return art.accent();
    }

    // ================================================================ main entry

    public void render(DrawContext c, RenderTickCounter tick) {
        MediaReader.Track t = api.track();
        long pos = api.progressMs();
        if (t == null) {
            if (!editing) return;
            t = DEMO;
            pos = 41000;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        int W = c.getScaledWindowWidth();
        int H = c.getScaledWindowHeight();

        long nowNs = System.nanoTime();
        float dt = lastFrameNs == 0 ? 0.016f : Math.min(0.1f, (nowNs - lastFrameNs) / 1e9f);
        lastFrameNs = nowNs;
        updateFx(pos, nowNs);

        tipValid = false;
        if (cfg.fx && !editing && api.isPlaying()) drawVignette(c, W, H);
        if (cfg.lyrics || editing) {
            boolean world = cfg.orbit && mc.player != null && mc.world != null && !editing;
            if (world) drawWorldLyrics(c, pos, W, H, tick, dt);
            else drawLyrics(c, pos, W, H);
        }
        if (cfg.pill || editing) drawPill(c, t, pos, W);
        if (cfg.card || editing) drawCard(c, t, pos, W);

        if (cfg.fx) {
            if (wantBurst && tipValid) spawnBurst(tipX, tipY, burstWord);
            if (wantRing && tipValid) spawnLineFx(lineX, lineY);
            wantBurst = false;
            wantRing = false;
            stepAndDrawParticles(c, dt);
        }
    }

    /** Detects new words / lines so the effects can react to the lyrics. */
    private void updateFx(long pos, long nowNs) {
        List<LyricsService.Line> L = lyrics.lines();
        long p = pos + cfg.lyricsOffsetMs;
        int i = L.isEmpty() ? -1 : lyrics.indexAt(p);
        if (i >= 0 && !L.get(i).text().isBlank()) {
            long nextStart = i + 1 < L.size() ? L.get(i + 1).startMs() : 0;
            WordPos wp = wordPos(L.get(i), p, nextStart);
            int key = i * 1000 + wp.idx;
            if (i != lastLine) {
                lastLine = i;
                wantRing = true;
            }
            if (key != lastKey) {
                lastKey = key;
                onsetNs = nowNs;
                wantBurst = true;
                burstWord = wp.words[wp.idx];
            }
        }
        pulse = (float) Math.exp(-((nowNs - onsetNs) / 1e9) / 0.20);
        if (!api.isPlaying()) pulse = 0f;
    }

    // ================================================================ hit boxes {x, y, w, h}

    public int[] cardBounds(int W, int H) {
        return new int[]{W - 140 - 6 + cfg.cardX, 6 + cfg.cardY, 140, 64};
    }

    public int[] pillBounds(int W) {
        int w = Math.min(290, W - 20);
        return new int[]{(W - w) / 2 + cfg.pillX, 6 + cfg.pillY, w, 44};
    }

    public int[] lyricsBounds(int W, int H) {
        return new int[]{(int) (W * 0.06) + cfg.lyricsX, (int) (H * 0.58) + cfg.lyricsY, (int) (W * 0.88), (int) (H * 0.18)};
    }

    /** 0 none, 1 previous, 2 play/pause, 3 next (GUI-scaled mouse coordinates). */
    public int buttonAt(int mx, int my, int W, int H) {
        if (!cfg.card || api.track() == null) return 0;
        int[] b = cardBounds(W, H);
        int cxm = b[0] + 94, cy = b[1] + 36;
        if (Math.hypot(mx - (cxm - 20), my - cy) <= 8) return 1;
        if (Math.hypot(mx - cxm, my - cy) <= 10) return 2;
        if (Math.hypot(mx - (cxm + 20), my - cy) <= 8) return 3;
        return 0;
    }

    // ================================================================ card (top-right)

    private void drawCard(DrawContext c, MediaReader.Track t, long pos, int W) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int ac = acc();
        int[] b = cardBounds(W, 0);
        int x = b[0], y = b[1], w = b[2], h = b[3];

        rrect(c, x, y, w, h, 4, 0xE61C1C1C);
        int bump = cfg.fx ? Math.round(pulse * 2f) : 0;
        drawArt(c, x + 8 - bump, y + 8 - bump, 42 + bump * 2);

        int tx = x + 56, tw = w - 56 - 8;
        c.drawText(tr, tr.trimToWidth(t.title(), tw), tx, y + 8, WHITE, false);
        c.drawText(tr, tr.trimToWidth(t.artist(), tw), tx, y + 18, GRAY, false);

        int cxm = x + 94, cy = y + 36;
        iconPrev(c, cxm - 20, cy, WHITE);
        disc(c, cxm, cy, 8, 0xFF000000 | ac);
        if (api.isPlaying()) {
            c.fill(cxm - 3, cy - 3, cxm - 1, cy + 4, 0xFF1A1A1A);
            c.fill(cxm + 1, cy - 3, cxm + 3, cy + 4, 0xFF1A1A1A);
        } else {
            iconPlay(c, cxm, cy, 0xFF1A1A1A);
        }
        iconNext(c, cxm + 20, cy, WHITE);

        String a = fmt(pos), e = fmt(t.durationMs());
        int ty = y + 53;
        c.drawText(tr, a, x + 8, ty, GRAY, false);
        c.drawText(tr, e, x + w - 8 - tr.getWidth(e), ty, GRAY, false);
        int bx = x + 8 + tr.getWidth(a) + 5, bw = (x + w - 8 - tr.getWidth(e) - 5) - bx;
        c.fill(bx, y + 56, bx + bw, y + 58, 0xFF4A4A4A);
        double frac = t.durationMs() > 0 ? Math.min(1.0, pos / (double) t.durationMs()) : 0;
        int fw = (int) (bw * frac);
        c.fill(bx, y + 56, bx + fw, y + 58, 0xFF000000 | ac);
        disc(c, bx + fw, y + 57, 3, 0xFF000000 | ac);
    }

    // ================================================================ pill (top-center)

    private void drawPill(DrawContext c, MediaReader.Track t, long pos, int W) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int ac = acc();
        int[] bb = pillBounds(W);
        int x = bb[0], y = bb[1], w = bb[2], h = bb[3];

        int glowA = cfg.fx ? 0x55 + (int) (0xA0 * pulse) : 0x66;
        rrect(c, x - 1, y - 1, w + 2, h + 2, 4, argb(glowA, ac));
        rrect(c, x, y, w, h, 4, 0xE6161410);
        int bump = cfg.fx ? Math.round(pulse * 2f) : 0;
        drawArt(c, x + 6 - bump, y + 6 - bump, 24 + bump * 2);

        int tx = x + 36, maxX = x + w - 8;
        String head = t.artist() + " - " + t.title();
        c.drawText(tr, tr.trimToWidth(head, w - 36 - 34), tx, y + 6, GRAY, false);

        long now = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            double wave = Math.abs(Math.sin(now / 170.0 + i * 1.7));
            int bh = api.isPlaying() ? 2 + (int) (4 * wave + 4 * pulse * (0.6 + 0.4 * wave)) : 2;
            int bx = x + w - 20 + i * 3;
            c.fill(bx, y + 14 - bh, bx + 2, y + 14, 0xFF000000 | ac);
        }

        List<LyricsService.Line> L = lyrics.lines();
        int i = L.isEmpty() ? -1 : lyrics.indexAt(pos + cfg.lyricsOffsetMs);
        int ly = y + 18;
        if (i >= 0 && !L.get(i).text().isBlank()) {
            long nextStart = i + 1 < L.size() ? L.get(i + 1).startMs() : 0;
            WordPos wp = wordPos(L.get(i), pos + cfg.lyricsOffsetMs, nextStart);
            int cx = tx;
            for (int k = 0; k < wp.words.length; k++) {
                String word = wp.words[k];
                int ww = tr.getWidth(word);
                if (cx + ww > maxX) break;
                if (k < wp.idx) {
                    c.drawText(tr, word, cx, ly, WHITE, false);
                } else if (k == wp.idx) {
                    c.fill(cx - 2, ly - 1, cx + ww + 2, ly + 9, 0xFF000000 | ac);
                    c.drawText(tr, word, cx, ly, 0xFF1A1A1A, false);
                } else {
                    c.drawText(tr, word, cx, ly, DIM, false);
                }
                cx += ww + tr.getWidth(" ");
            }
        } else {
            c.drawText(tr, tr.trimToWidth(t.album(), maxX - tx), tx, ly, DIM, false);
        }

        int bw = w - 36 - 8;
        bar(c, tx, y + 31, bw, 2, pos, t.durationMs(), 0xFF000000 | ac);
        c.drawText(tr, fmt(pos), tx, y + 35, DIM, false);
        String b = fmt(t.durationMs());
        c.drawText(tr, b, tx + bw - tr.getWidth(b), y + 35, DIM, false);
    }

    // ================================================================ lyrics hanging in the world

    private void drawWorldLyrics(DrawContext c, long pos, int W, int H, RenderTickCounter tick, float dt) {
        MinecraftClient mc = MinecraftClient.getInstance();
        List<LyricsService.Line> L = lyrics.lines();
        if (L.isEmpty()) return;
        long p = pos + cfg.lyricsOffsetMs;
        int cur = lyrics.indexAt(p);
        if (cur < 0) return;

        float pt = tick.getTickProgress(false);
        boolean third = !mc.options.getPerspective().isFirstPerson();
        boolean front = mc.options.getPerspective() == Perspective.THIRD_PERSON_FRONT;
        float yaw = mc.player.getYaw(pt) + (front ? 180f : 0f);
        float pitch = mc.player.getPitch(pt) * (front ? -1f : 1f);
        double sy = Math.sin(Math.toRadians(yaw)), cy = Math.cos(Math.toRadians(yaw));
        double sp = Math.sin(Math.toRadians(pitch)), cp = Math.cos(Math.toRadians(pitch));
        double fx = -sy * cp, fy = -sp, fz = cy * cp;   // camera forward
        double rx = -cy, rz = -sy;                      // camera right
        double ux = -sy * sp, uy = cp, uz = cy * sp;    // camera up
        Vec3d eye = mc.player.getLerpedEyePos(pt);
        Vec3d cam = third ? eye.subtract(fx * 4, fy * 4, fz * 4) : eye;
        Vec3d center = eye.add(0, -0.35, 0);

        // the ring slowly swings round to wherever you are looking, so lyrics stay findable
        double lookAngle = Math.atan2(cy, -sy);
        if (!faceInit) {
            faceAngle = lookAngle;
            faceInit = true;
        }
        double diff = Math.atan2(Math.sin(lookAngle - faceAngle), Math.cos(lookAngle - faceAngle));
        faceAngle += diff * Math.min(1.0, dt * 1.6);

        if (Math.abs(cur - dispIdx) > 4) dispIdx = cur;
        dispIdx += (cur - dispIdx) * Math.min(1f, dt * 5f);

        double tanHalf = Math.tan(Math.toRadians(mc.options.getFov().getValue()) / 2.0);
        double focal = (H / 2.0) / tanHalf;
        TextRenderer tr = mc.textRenderer;
        double t = System.nanoTime() / 1e9;
        int ac = acc();

        for (int k = -1; k <= 2; k++) {
            int idx = cur + k;
            if (idx < 0 || idx >= L.size()) continue;
            String text = L.get(idx).text();
            if (text.isBlank()) continue;
            boolean isCur = k == 0;

            double a = faceAngle + Math.toRadians((idx - dispIdx) * STEP) + Math.sin(t * 0.6 + idx) * 0.05;
            double R = 3.4;
            double bob = Math.sin(t * 1.3 + idx * 0.9) * 0.06 + (isCur ? pulse * 0.05 : 0);
            Vec3d P = center.add(Math.cos(a) * R, 0.2 - 0.22 * Math.abs(idx - dispIdx) + bob, Math.sin(a) * R);
            double dx = P.x - cam.x, dy = P.y - cam.y, dz = P.z - cam.z;
            double zc = dx * fx + dy * fy + dz * fz;
            if (zc < 0.5) continue;
            double xc = dx * rx + dz * rz;
            double yc = dx * ux + dy * uy + dz * uz;
            float scrX = (float) (W / 2.0 + xc / zc * focal);
            float scrY = (float) (H / 2.0 - yc / zc * focal);
            if (scrX < -W * 0.6 || scrX > W * 1.6) continue;

            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double nx = -Math.cos(a), nz = -Math.sin(a);
            double facing = Math.abs((nx * dx + nz * dz) / dist);
            float baseH = isCur ? 0.30f + 0.05f * pulse : 0.22f;
            float size = (float) Math.max(0.3, Math.min(5.0, baseH * focal / zc / 9.0));
            float squash = (float) Math.max(0.4, facing);

            // blocks between the camera and the text hide it
            boolean blocked = false;
            try {
                HitResult hr = mc.world.raycast(new RaycastContext(cam, P,
                        RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));
                blocked = hr.getType() != HitResult.Type.MISS;
            } catch (Throwable ignored) {
            }
            float v = vis.getOrDefault(idx, 1f);
            v += ((blocked ? 0.08f : 1f) - v) * Math.min(1f, dt * 8f);
            vis.put(idx, v);
            if (vis.size() > 24) vis.clear();

            double fade = isCur ? 1.0 : 0.55;
            int alpha = (int) (255 * fade * v * Math.min(1.0, 0.25 + facing * 1.2));
            if (alpha < 12) continue;

            float total = tr.getWidth(text);
            c.getMatrices().pushMatrix();
            c.getMatrices().translate(scrX, scrY);
            c.getMatrices().scale(size * squash, size);
            c.getMatrices().translate(-total / 2f, -4.5f);
            if (isCur) {
                if (cfg.fx) drawAura(c, total, alpha, ac);
                long nextStart = idx + 1 < L.size() ? L.get(idx + 1).startMs() : 0;
                WordPos wp = wordPos(L.get(idx), p, nextStart);
                float tip = drawWordsFx(c, wp, p, alpha, ac);
                tipX = scrX + (-total / 2f + tip) * size * squash;
                tipY = scrY;
                lineX = scrX;
                lineY = scrY;
                tipValid = v > 0.4f;
            } else {
                outlined(c, text, 0, 0, 0xFFFFFF, alpha);
            }
            c.getMatrices().popMatrix();
        }
    }

    // ================================================================ on-screen lyrics (when world mode is off / editor)

    private void drawLyrics(DrawContext c, long pos, int W, int H) {
        List<LyricsService.Line> L = lyrics.lines();
        float leftX = W * 0.06f + cfg.lyricsX, rightX = W * 0.56f + cfg.lyricsX;
        float upY = H * 0.60f + cfg.lyricsY, lowY = H * 0.70f + cfg.lyricsY;
        int ac = acc();

        if (L.isEmpty()) {
            if (!editing) return;
            String[] w = {"I", "want", "you", "to", "know"};
            long[] st = {0, 0, 0, 0, 0};
            drawSung(c, new WordPos(w, 4, 0.5f, st), 100000, leftX, upY, 1.8f, 255, ac);
            drawScaled(c, "Can't hold me close, baby", rightX, lowY, 1.3f, 150);
            return;
        }
        long p = pos + cfg.lyricsOffsetMs;
        int i = lyrics.indexAt(p);
        if (i < 0) return;

        boolean left = i % 2 == 0;
        if (i + 1 < L.size() && !L.get(i + 1).text().isBlank()) {
            drawScaled(c, L.get(i + 1).text(), left ? rightX : leftX, lowY, 1.3f, 150);
        }
        LyricsService.Line cur = L.get(i);
        if (cur.text().isBlank()) return;
        long nextStart = i + 1 < L.size() ? L.get(i + 1).startMs() : 0;
        WordPos wp = wordPos(cur, p, nextStart);
        int alpha = (int) (255 * Math.min(1.0, 0.15 + (p - cur.startMs()) / 250.0));
        drawSung(c, wp, p, left ? leftX : rightX, upY, 1.8f, alpha, ac);
    }

    private void drawSung(DrawContext c, WordPos wp, long p, float x, float y, float s, int alpha, int ac) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        c.getMatrices().pushMatrix();
        c.getMatrices().translate(x, y);
        c.getMatrices().scale(s, s);
        int total = tr.getWidth(String.join(" ", wp.words));
        if (cfg.fx) drawAura(c, total, alpha, ac);
        float tip = drawWordsFx(c, wp, p, alpha, ac);
        c.getMatrices().popMatrix();
        tipX = x + tip * s;
        tipY = y + 4 * s;
        lineX = x + total * s / 2f;
        lineY = y + 4 * s;
        tipValid = true;
    }

    private void drawScaled(DrawContext c, String text, float x, float y, float s, int alpha) {
        c.getMatrices().pushMatrix();
        c.getMatrices().translate(x, y);
        c.getMatrices().scale(s, s);
        outlined(c, text, 0, 0, 0xFFFFFF, alpha);
        c.getMatrices().popMatrix();
    }

    // ================================================================ the fancy text

    /** Neon glow behind the current line; breathes with every word. */
    private void drawAura(DrawContext c, float total, int alpha, int ac) {
        float k = alpha / 255f;
        int[] pad = {9, 6, 3};
        int[] a0 = {10, 16, 24};
        for (int i = 0; i < 3; i++) {
            int a = (int) ((a0[i] + 60 * pulse) * k);
            rrect(c, -pad[i], -pad[i] + 1, (int) total + pad[i] * 2, 9 + pad[i] * 2 - 2, 4, argb(a, ac));
        }
    }

    /**
     * Draws the line at the current matrix origin, letter by letter: sung words settle from gold to white
     * with a little wave, the newest letter pops, and keywords tint the word. Returns the x of the typing tip.
     */
    private float drawWordsFx(DrawContext c, WordPos wp, long p, int alpha, int ac) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        double t = System.nanoTime() / 1e9;
        boolean fx = cfg.fx;
        float cx = 0;

        for (int k = 0; k < wp.idx; k++) {
            String w = wp.words[k];
            String ws = w + " ";
            long age = p - wp.starts[k];
            if (fx && age >= 0 && age < 700) {
                int base = themeColor(w, ac);
                int col = lerpRgb(base, 0xFFFFFF, Math.min(1f, age / 500f));
                float amp = (1f - age / 700f) * 2.2f;
                float x = cx;
                for (int ci = 0; ci < w.length(); ci++) {
                    String ch = String.valueOf(w.charAt(ci));
                    float dy = (float) Math.sin(t * 9 + ci * 0.7 + k) * amp;
                    float pop = 1f + 0.6f * Math.max(0f, 1f - age / 220f);
                    drawGlyph(c, ch, x, dy, pop, col, alpha);
                    x += tr.getWidth(ch);
                }
            } else {
                outlined(c, ws, Math.round(cx), 0, 0xFFFFFF, alpha);
            }
            cx += tr.getWidth(ws);
        }

        String cur = wp.words[wp.idx];
        int shown = Math.min(cur.length(), (int) Math.ceil(wp.frac * cur.length()));
        int col = themeColor(cur, ac);
        float lettersTyped = wp.frac * cur.length();
        for (int ci = 0; ci < shown; ci++) {
            Text glyph = Text.literal(String.valueOf(cur.charAt(ci))).formatted(Formatting.BOLD);
            int gw = tr.getWidth(glyph);
            float newest = lettersTyped - ci;               // 0..1 for the letter being typed
            float pop = fx ? 1f + 0.8f * Math.max(0f, 1f - newest / 2f) + 0.12f * pulse : 1f;
            float dy = fx ? (float) Math.sin(t * 10 + ci * 0.8) * 1.2f : 0f;
            c.getMatrices().pushMatrix();
            c.getMatrices().translate(cx + gw / 2f, 4.5f + dy);
            c.getMatrices().scale(pop, pop);
            c.getMatrices().translate(-gw / 2f, -4.5f);
            outlined(c, glyph, 0, 0, col, alpha);
            c.getMatrices().popMatrix();
            cx += gw;
        }
        return cx;
    }

    private void drawGlyph(DrawContext c, String ch, float x, float dy, float pop, int rgb, int alpha) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        float gw = tr.getWidth(ch);
        c.getMatrices().pushMatrix();
        c.getMatrices().translate(x + gw / 2f, 4.5f + dy);
        c.getMatrices().scale(pop, pop);
        c.getMatrices().translate(-gw / 2f, -4.5f);
        outlined(c, ch, 0, 0, rgb, alpha);
        c.getMatrices().popMatrix();
    }

    private int themeColor(String word, int ac) {
        switch (themeOf(word)) {
            case 1: return 0xFF4D7A;
            case 2: return 0xFF9A2E;
            case 3: return 0xCFEFFF;
            case 4: return 0x5CB8FF;
            case 5: return 0xFFE680;
            case 7: return 0xB48CFF;
            default: return ac;
        }
    }

    private static int themeOf(String word) {
        String w = word.toLowerCase().replaceAll("[^a-z]", "");
        return THEMES.getOrDefault(w, w.isEmpty() ? -1 : 0);
    }

    // ================================================================ particles

    private void spawnBurst(float x, float y, String word) {
        int theme = themeOf(word);
        if (theme < 0) return;
        int ac = acc();
        int n = theme == 0 ? 5 : 10;
        for (int i = 0; i < n; i++) {
            Particle q = new Particle();
            q.x = x + rnd.nextFloat() * 6 - 3;
            q.y = y + rnd.nextFloat() * 6 - 3;
            double ang = rnd.nextDouble() * Math.PI * 2;
            float sp = 15 + rnd.nextFloat() * 40;
            q.vx = (float) Math.cos(ang) * sp;
            q.vy = (float) Math.sin(ang) * sp;
            q.life = q.max = 0.7f + rnd.nextFloat() * 0.8f;
            switch (theme) {
                case 1 -> { q.sprite = HEART; q.rgb = 0xFF4D7A; q.gravity = -20; }
                case 2 -> { q.sprite = FLAME; q.rgb = 0xFF9A2E; q.gravity = -45; }
                case 3 -> { q.sprite = FLAKE; q.rgb = 0xDFF4FF; q.gravity = 10; q.vx *= 0.5f; q.vy *= 0.5f; }
                case 4 -> { q.sprite = DROP; q.rgb = 0x5CB8FF; q.gravity = 110; q.vy = Math.abs(q.vy) * 0.3f; }
                case 5 -> { q.sprite = STAR; q.rgb = 0xFFE680; q.gravity = 0; }
                case 6 -> { q.sprite = NOTE; q.rgb = ac; q.gravity = -22; }
                case 7 -> { q.sprite = SPARK; q.rgb = 0xA070FF; q.gravity = 12; }
                default -> { q.sprite = SPARK; q.rgb = rnd.nextBoolean() ? ac : 0xFFFFFF; q.gravity = 30; }
            }
            addParticle(q);
        }
    }

    /** New lyric line: a shockwave ring plus a spray of sparks and notes. */
    private void spawnLineFx(float x, float y) {
        rings.add(new float[]{x, y, 0f});
        if (rings.size() > 6) rings.remove(0);
        int ac = acc();
        for (int i = 0; i < 12; i++) {
            Particle q = new Particle();
            q.x = x + (rnd.nextFloat() - 0.5f) * 80;
            q.y = y + rnd.nextFloat() * 8 - 4;
            q.vx = (rnd.nextFloat() - 0.5f) * 30;
            q.vy = -10 - rnd.nextFloat() * 25;
            q.life = q.max = 0.9f + rnd.nextFloat() * 0.8f;
            q.gravity = -6;
            if (rnd.nextInt(4) == 0) {
                q.sprite = NOTE;
                q.rgb = ac;
            } else {
                q.sprite = SPARK;
                q.rgb = rnd.nextBoolean() ? ac : 0xFFFFFF;
            }
            addParticle(q);
        }
    }

    private void addParticle(Particle q) {
        if (parts.size() > 220) parts.remove(0);
        parts.add(q);
    }

    private void stepAndDrawParticles(DrawContext c, float dt) {
        int ac = acc();
        for (int i = rings.size() - 1; i >= 0; i--) {
            float[] r = rings.get(i);
            r[2] += dt;
            if (r[2] > 0.8f) {
                rings.remove(i);
                continue;
            }
            float k = r[2] / 0.8f;
            float rad = 8 + 70 * (1f - (1f - k) * (1f - k));
            int a = (int) (170 * (1f - k));
            for (int d = 0; d < 36; d++) {
                double ang = d * Math.PI * 2 / 36;
                int px = (int) (r[0] + Math.cos(ang) * rad);
                int py = (int) (r[1] + Math.sin(ang) * rad * 0.35);
                c.fill(px, py, px + 2, py + 1, argb(a, ac));
            }
        }
        for (int i = parts.size() - 1; i >= 0; i--) {
            Particle q = parts.get(i);
            q.life -= dt;
            if (q.life <= 0) {
                parts.remove(i);
                continue;
            }
            q.vy += q.gravity * dt;
            q.vx *= (1f - Math.min(1f, dt * 0.8f));
            q.x += q.vx * dt;
            q.y += q.vy * dt;
            int a = (int) (255 * Math.min(1f, q.life / q.max * 1.6f));
            drawSprite(c, q.sprite, (int) q.x, (int) q.y, argb(a, q.rgb));
        }
    }

    private void drawSprite(DrawContext c, String[] pat, int x, int y, int argb) {
        int ox = pat[0].length() / 2, oy = pat.length / 2;
        for (int r = 0; r < pat.length; r++) {
            String row = pat[r];
            for (int col = 0; col < row.length(); col++) {
                if (row.charAt(col) == 'X') c.fill(x + col - ox, y + r - oy, x + col - ox + 1, y + r - oy + 1, argb);
            }
        }
    }

    /** Soft coloured glow around the screen edges that throbs with each word. */
    private void drawVignette(DrawContext c, int W, int H) {
        float strength = 0.25f + 0.75f * pulse;
        int ac = acc();
        for (int i = 0; i < 6; i++) {
            int a = (int) (30 * strength * (1f - i / 6f));
            if (a < 1) continue;
            int col = argb(a, ac);
            c.fill(0, i * 2, W, i * 2 + 2, col);
            c.fill(0, H - i * 2 - 2, W, H - i * 2, col);
            c.fill(i * 2, 0, i * 2 + 2, H, col);
            c.fill(W - i * 2 - 2, 0, W - i * 2, H, col);
        }
    }

    // ================================================================ word timing

    private record WordPos(String[] words, int idx, float frac, long[] starts) {
    }

    /** Line-synced lyrics only give line starts, so words are spread across the line by length. */
    private WordPos wordPos(LyricsService.Line line, long pos, long nextStart) {
        String[] words = line.text().trim().split("\\s+");
        long end = nextStart > line.startMs() ? nextStart : line.startMs() + 4000;
        long window = Math.max(600, Math.min((long) ((end - line.startMs()) * 0.85), 7000));
        float p = Math.max(0f, Math.min(1f, (pos - line.startMs()) / (float) window));
        int total = 0;
        for (String w : words) total += w.length() + 1;
        long[] starts = new long[words.length];
        int a2 = 0;
        for (int i = 0; i < words.length; i++) {
            starts[i] = line.startMs() + (long) (window * (a2 / (double) total));
            a2 += words[i].length() + 1;
        }
        float target = p * total;
        int acc = 0;
        for (int i = 0; i < words.length; i++) {
            int wl = words[i].length() + 1;
            if (target <= acc + wl || i == words.length - 1) {
                return new WordPos(words, i, Math.max(0f, Math.min(1f, (target - acc) / wl)), starts);
            }
            acc += wl;
        }
        return new WordPos(words, 0, 0f, starts);
    }

    // ================================================================ drawing helpers

    private static int argb(int a, int rgb) {
        return (Math.max(0, Math.min(255, a)) << 24) | (rgb & 0xFFFFFF);
    }

    private static int lerpRgb(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }

    private void outlined(DrawContext c, String s, int x, int y, int rgb, int alpha) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int a = Math.max(8, Math.min(255, alpha));
        int dark = Math.max(8, (int) (a * 0.85)) << 24;
        c.drawText(tr, s, x + 1, y, dark, false);
        c.drawText(tr, s, x - 1, y, dark, false);
        c.drawText(tr, s, x, y + 1, dark, false);
        c.drawText(tr, s, x, y - 1, dark, false);
        c.drawText(tr, s, x, y, (a << 24) | (rgb & 0xFFFFFF), false);
    }

    private void outlined(DrawContext c, Text s, int x, int y, int rgb, int alpha) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int a = Math.max(8, Math.min(255, alpha));
        int dark = Math.max(8, (int) (a * 0.85)) << 24;
        c.drawText(tr, s, x + 1, y, dark, false);
        c.drawText(tr, s, x - 1, y, dark, false);
        c.drawText(tr, s, x, y + 1, dark, false);
        c.drawText(tr, s, x, y - 1, dark, false);
        c.drawText(tr, s, x, y, (a << 24) | (rgb & 0xFFFFFF), false);
    }

    private void drawArt(DrawContext c, int x, int y, int size) {
        Identifier id = art.id();
        if (id == null) {
            rrect(c, x, y, size, size, 2, 0xFF2A2A2A);
            c.fill(x + size / 2 - 1, y + size / 4, x + size / 2 + 1, y + size * 3 / 4, 0xFF000000 | acc());
            return;
        }
        c.drawTexture(RenderPipelines.GUI_TEXTURED, id, x, y, 0f, 0f, size, size,
                art.width(), art.height(), art.width(), art.height());
    }

    private void bar(DrawContext c, int x, int y, int w, int h, long pos, long dur, int color) {
        c.fill(x, y, x + w, y + h, 0xFF3A3A3A);
        if (dur > 0) {
            int fw = (int) (w * Math.min(1.0, pos / (double) dur));
            c.fill(x, y, x + fw, y + h, color);
        }
    }

    private void rrect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        c.fill(x, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = (int) Math.ceil(r - Math.sqrt(r * r - dy * dy));
            c.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            c.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, color);
        }
    }

    private void disc(DrawContext c, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.floor(Math.sqrt(r * r + 0.5 - dy * dy));
            c.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }

    private void iconPlay(DrawContext c, int cx, int cy, int color) {
        for (int i = 0; i < 7; i++) {
            int len = 4 - Math.abs(i - 3);
            c.fill(cx - 2, cy - 3 + i, cx - 2 + len, cy - 2 + i, color);
        }
    }

    private void iconNext(DrawContext c, int cx, int cy, int color) {
        for (int i = 0; i < 9; i++) {
            int len = 5 - Math.abs(i - 4);
            c.fill(cx - 4, cy - 4 + i, cx - 4 + len, cy - 3 + i, color);
        }
        c.fill(cx + 2, cy - 4, cx + 4, cy + 5, color);
    }

    private void iconPrev(DrawContext c, int cx, int cy, int color) {
        for (int i = 0; i < 9; i++) {
            int len = 5 - Math.abs(i - 4);
            c.fill(cx + 4 - len, cy - 4 + i, cx + 4, cy - 3 + i, color);
        }
        c.fill(cx - 4, cy - 4, cx - 2, cy + 5, color);
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }
}
