# VibeHUD (Minecraft 1.21.11, Fabric, client-side, Windows)

Shows whatever Windows says is playing (Spotify app, YouTube in Chrome/Edge/Brave, most players):
bottom-right card, top-center pill with the live lyric line, and big word-by-word lyrics.
No login or API key. A hidden PowerShell process reads the Windows media session
(the same info as the volume flyout). Lyrics come from LRCLIB.

## Build
Push this folder to GitHub -> Actions -> "build" -> download the `vibehud-jar` artifact.
Or locally: JDK 21 + Gradle 9.2+, `gradle build`, jar in `build/libs/`.
Put the jar in `.minecraft/mods` with Fabric API.

## Use
Play something, then check `/vibe now`.
Keys: `\` play/pause, `]` next, `[` previous (Controls -> VibeHUD).
`/vibe move` drag the HUD parts (R reset, Esc save). `/vibe card|pill|lyrics` toggle. `/vibe offset <ms>` fix lyric timing.

Lyrics hang in the world around you (first and third person, blocks hide them); `/vibe orbit` switches back to flat on-screen lyrics, `/vibe fx` toggles particles/glow. Colours come from the album cover; keywords (love, fire, snow, rain, star, night...) trigger matching effects. Open chat or your inventory to click the card's prev / pause / next buttons.
`/vibe now` shows what is detected and why cover art may be missing.
