package com.vibehud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.function.Consumer;

/**
 * Reads the Windows "now playing" media session (Spotify app, YouTube in a browser, etc.)
 * through a hidden PowerShell process, and sends play/pause/next/previous back to it.
 */
public class MediaReader {
    public record Track(String id, String title, String artist, String album, long durationMs) {
    }

    private volatile Track track;
    private volatile boolean playing;
    private volatile long sampleProgress;
    private volatile long sampleAt;
    private volatile Process proc;
    private volatile BufferedWriter stdin;
    public volatile String artStatus = "no art received yet";
    private String lastId = "";

    public Consumer<Track> onTrackChange = t -> {
    };
    public Consumer<byte[]> onArt = b -> {
    };
    public Consumer<String> onMessage = s -> {
    };

    public static boolean supported() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    public void start() {
        if (!supported()) return;
        Thread t = new Thread(this::run, "VibeHUD-Media");
        t.setDaemon(true);
        t.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Process p = proc;
            if (p != null) p.destroy();
        }));
    }

    public Track track() {
        return track;
    }

    public boolean isPlaying() {
        return playing;
    }

    public long progressMs() {
        Track t = track;
        if (t == null) return 0;
        long p = sampleProgress;
        if (playing) p += System.currentTimeMillis() - sampleAt;
        if (t.durationMs() > 0) p = Math.min(p, t.durationMs());
        return Math.max(0, p);
    }

    public void playPause() {
        sampleProgress = progressMs();
        sampleAt = System.currentTimeMillis();
        playing = !playing;
        send("playpause");
    }

    public void next() {
        send("next");
    }

    public void previous() {
        send("prev");
    }

    private synchronized void send(String cmd) {
        try {
            BufferedWriter w = stdin;
            if (w != null) {
                w.write(cmd);
                w.newLine();
                w.flush();
            }
        } catch (Exception ignored) {
        }
    }

    private void run() {
        Path script;
        try {
            script = FabricLoader.getInstance().getConfigDir().resolve("vibehud-media.ps1");
            try (InputStream in = MediaReader.class.getResourceAsStream("/vibehud-media.ps1")) {
                Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            onMessage.accept("Could not write the PowerShell helper: " + e.getMessage());
            return;
        }

        while (true) {
            try {
                ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                        "-ExecutionPolicy", "Bypass", "-File", script.toString());
                pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                Process p = pb.start();
                proc = p;
                stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) handle(line);
                }
            } catch (Exception e) {
                onMessage.accept("PowerShell media reader failed: " + e.getMessage());
            }
            track = null;
            playing = false;
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    private void handle(String line) {
        try {
            JsonObject j = JsonParser.parseString(line).getAsJsonObject();
            String type = str(j, "type");
            if (type.equals("art")) {
                byte[] img = Base64.getDecoder().decode(str(j, "data"));
                artStatus = "received " + img.length + " bytes";
                onArt.accept(img);
                return;
            }
            if (type.equals("dbg")) {
                artStatus = str(j, "msg");
                return;
            }
            if (type.equals("error")) {
                onMessage.accept(str(j, "msg"));
                return;
            }
            if (!j.has("has") || !j.get("has").getAsBoolean() || str(j, "title").isBlank()) {
                track = null;
                playing = false;
                return;
            }
            String[] ta = clean(str(j, "title"), str(j, "artist"), str(j, "app"));
            long dur = j.has("dur") ? j.get("dur").getAsLong() : 0;
            Track nt = new Track(ta[0] + "|" + ta[1], ta[0], ta[1], str(j, "album"), dur);
            sampleProgress = j.has("pos") ? j.get("pos").getAsLong() : 0;
            sampleAt = System.currentTimeMillis();
            playing = j.has("playing") && j.get("playing").getAsBoolean();
            track = nt;
            if (!nt.id().equals(lastId)) {
                lastId = nt.id();
                onTrackChange.accept(nt);
            }
        } catch (Exception ignored) {
        }
    }

    /** Browsers report YouTube titles like "Sia - Snowman (Official Video)"; tidy those for display and lyrics lookup. */
    static String[] clean(String title, String artist, String app) {
        boolean spotify = app.toLowerCase().contains("spotify");
        String t = title.replaceAll("(?i)\\s*[(\\[][^)\\]]*(official|video|lyric|audio|visuali[sz]er|hd|4k|remaster)[^)\\]]*[)\\]]", "").trim();
        String a = artist.replaceAll("(?i)\\s*-\\s*topic$", "").replaceAll("(?i)vevo$", "").trim();
        if (!spotify) {
            int i = t.indexOf(" - ");
            if (i > 0) {
                a = t.substring(0, i).trim();
                t = t.substring(i + 3).trim();
            }
        }
        return new String[]{t, a};
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }
}
