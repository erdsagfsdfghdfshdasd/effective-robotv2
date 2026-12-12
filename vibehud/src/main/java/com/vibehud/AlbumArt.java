package com.vibehud;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

/** Turns the cover image from Windows into a Minecraft texture (square-cropped, max 128px). */
public class AlbumArt {
    private volatile Identifier id;
    private volatile int w = 64, h = 64;
    private int counter = 0;
    public volatile String status = "none";
    private volatile int accent = 0xFFC832;

    public int accent() {
        return accent;
    }

    private static int pickAccent(BufferedImage im) {
        double hx = 0, hy = 0, ws = 0, sSum = 0;
        for (int y = 0; y < im.getHeight(); y += 2) {
            for (int x = 0; x < im.getWidth(); x += 2) {
                int rgb = im.getRGB(x, y);
                float[] hsb = Color.RGBtoHSB((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, null);
                double wgt = hsb[1] * hsb[2];
                hx += Math.cos(hsb[0] * 2 * Math.PI) * wgt;
                hy += Math.sin(hsb[0] * 2 * Math.PI) * wgt;
                sSum += hsb[1] * wgt;
                ws += wgt;
            }
        }
        if (ws < 5) return 0xF0F0F0;
        double h = Math.atan2(hy, hx) / (2 * Math.PI);
        if (h < 0) h += 1;
        float s = (float) Math.min(1.0, Math.max(0.55, (sSum / ws) * 1.2));
        return Color.HSBtoRGB((float) h, s, 0.95f) & 0xFFFFFF;
    }

    public Identifier id() {
        return id;
    }

    public int width() {
        return w;
    }

    public int height() {
        return h;
    }

    public void clear() {
        accent = 0xFFC832;
        replace(null, 64, 64);
    }

    public void loadBytes(byte[] data) {
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) {
                status = "image format not readable by Java";
                return;
            }
            int side = Math.min(src.getWidth(), src.getHeight());
            BufferedImage sq = src.getSubimage((src.getWidth() - side) / 2, (src.getHeight() - side) / 2, side, side);
            int out = Math.min(128, side);
            BufferedImage scaled = new BufferedImage(out, out, BufferedImage.TYPE_INT_ARGB);
            var g = scaled.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(sq, 0, 0, out, out, null);
            g.dispose();
            accent = pickAccent(scaled);
            NativeImage img = new NativeImage(out, out, false);
            for (int y = 0; y < out; y++)
                for (int x = 0; x < out; x++)
                    img.setColorArgb(x, y, scaled.getRGB(x, y) | 0xFF000000);
            replace(img, out, out);
            status = "loaded " + out + "px";
        } catch (Exception e) {
            status = "decode failed: " + e;
        }
    }

    private void replace(NativeImage img, int iw, int ih) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.execute(() -> {
            Identifier old = id;
            if (img != null) {
                Identifier nid = Identifier.of("vibehud", "art/" + (counter++));
                NativeImageBackedTexture tex = new NativeImageBackedTexture(() -> "vibehud_art", img);
                mc.getTextureManager().registerTexture(nid, tex);
                tex.upload();
                id = nid;
                w = iw;
                h = ih;
            } else {
                id = null;
            }
            if (old != null) mc.getTextureManager().destroyTexture(old);
        });
    }
}
