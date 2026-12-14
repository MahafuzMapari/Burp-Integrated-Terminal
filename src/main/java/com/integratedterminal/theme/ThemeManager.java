package com.integratedterminal.theme;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.utils.OsUtil;
import com.jediterm.core.Color;
import com.jediterm.terminal.emulator.ColorPalette;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Resolves light/dark mode (following Burp by default), colour palettes and fonts. */
public final class ThemeManager {

    /** Immutable palette: 16 ANSI colours plus UI colours. */
    public static final class Palette {
        public final java.awt.Color background, foreground, cursor, selectionBg, selectionFg, foundBg, foundFg;
        public final java.awt.Color[] ansi;

        Palette(java.awt.Color bg, java.awt.Color fg, java.awt.Color cursor, java.awt.Color selBg,
                java.awt.Color selFg, java.awt.Color foundBg, java.awt.Color foundFg, java.awt.Color[] ansi) {
            this.background = bg; this.foreground = fg; this.cursor = cursor; this.selectionBg = selBg;
            this.selectionFg = selFg; this.foundBg = foundBg; this.foundFg = foundFg; this.ansi = ansi;
        }
    }

    private static final int[] DARK_ANSI = {
        0x000000, 0xcd3131, 0x0dbc79, 0xe5e510, 0x2472c8, 0xbc3fbc, 0x11a8cd, 0xe5e5e5,
        0x666666, 0xf14c4c, 0x23d18b, 0xf5f543, 0x3b8eea, 0xd670d6, 0x29b8db, 0xffffff };
    private static final int[] LIGHT_ANSI = {
        0x000000, 0xcd3131, 0x107c10, 0x7a6a00, 0x0451a5, 0xbc05bc, 0x0598bc, 0x555555,
        0x666666, 0xcd3131, 0x14a014, 0x8a7d00, 0x0451a5, 0xbc05bc, 0x0598bc, 0x333333 };

    private final BooleanSupplier burpIsDark;
    /** Enumerating installed fonts can take seconds on systems with many fonts, so it is done once, off the UI thread. */
    private static final java.util.concurrent.CompletableFuture<Set<String>> FONTS = new java.util.concurrent.CompletableFuture<>();
    private static volatile boolean prefetchStarted;

    public ThemeManager(BooleanSupplier burpIsDark) {
        this.burpIsDark = burpIsDark;
        prefetchFonts();
    }

    /** Starts loading the installed font family names on a background thread (idempotent). */
    public static synchronized void prefetchFonts() {
        if (prefetchStarted) return;
        prefetchStarted = true;
        Thread t = new Thread(() -> {
            try {
                FONTS.complete(new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames())));
            } catch (RuntimeException | Error e) {
                FONTS.complete(new HashSet<>());
            }
        }, "IT-fonts");
        t.setDaemon(true);
        t.start();
    }

    /** Sorted installed font families (waits for the background load if it has not finished). */
    public static String[] allFontFamilies() {
        prefetchFonts();
        try {
            return FONTS.get().stream().sorted().toArray(String[]::new);
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new String[0];
        }
    }

    public boolean isDark(TerminalSettings s) {
        switch (s.theme) {
            case DARK: return true;
            case LIGHT: return false;
            default:
                try { return burpIsDark.getAsBoolean(); } catch (RuntimeException e) { return true; }
        }
    }

    public Palette palette(TerminalSettings s) {
        boolean dark = isDark(s);
        java.awt.Color bg = parseHex(s.backgroundHex, dark ? new java.awt.Color(0x1e1e1e) : java.awt.Color.WHITE);
        java.awt.Color fg = parseHex(s.foregroundHex, dark ? new java.awt.Color(0xd4d4d4) : new java.awt.Color(0x1e1e1e));
        int[] src = dark ? DARK_ANSI : LIGHT_ANSI;
        java.awt.Color[] ansi = new java.awt.Color[16];
        for (int i = 0; i < 16; i++) ansi[i] = new java.awt.Color(src[i]);
        return new Palette(bg, fg, fg,
                dark ? new java.awt.Color(0x264f78) : new java.awt.Color(0xadd6ff), fg,
                dark ? new java.awt.Color(0x8a6d00) : new java.awt.Color(0xffe58f),
                dark ? java.awt.Color.WHITE : java.awt.Color.BLACK, ansi);
    }

    /** xterm-compatible 256 colour palette built on the theme's 16 ANSI colours. */
    public static ColorPalette toJediPalette(Palette p) {
        final Color[] table = new Color[256];
        for (int i = 0; i < 16; i++) table[i] = new Color(p.ansi[i].getRed(), p.ansi[i].getGreen(), p.ansi[i].getBlue());
        int[] steps = {0, 95, 135, 175, 215, 255};
        for (int i = 0; i < 216; i++) {
            table[16 + i] = new Color(steps[(i / 36) % 6], steps[(i / 6) % 6], steps[i % 6]);
        }
        for (int i = 0; i < 24; i++) { int v = 8 + i * 10; table[232 + i] = new Color(v, v, v); }
        return new ColorPalette() {
            @Override protected Color getForegroundByColorIndex(int idx) { return table[idx & 0xff]; }
            @Override protected Color getBackgroundByColorIndex(int idx) { return table[idx & 0xff]; }
        };
    }

    public Font font(TerminalSettings s) {
        String family = s.fontFamily;
        if (family == null || family.isBlank() || !available(family)) family = preferredFamily();
        return new Font(family, Font.PLAIN, s.fontSize);
    }

    private String preferredFamily() {
        String[] candidates;
        switch (OsUtil.family()) {
            case WINDOWS: candidates = new String[] {"Cascadia Mono", "Consolas", "Courier New"}; break;
            case MAC: candidates = new String[] {"Menlo", "Monaco", "Courier New"}; break;
            default: candidates = new String[] {"DejaVu Sans Mono", "Liberation Mono", "Noto Sans Mono"}; break;
        }
        for (String c : candidates) if (available(c)) return c;
        return Font.MONOSPACED;
    }

    private boolean available(String family) {
        prefetchFonts();
        try {
            return FONTS.get().contains(family);
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    public static java.awt.Color parseHex(String hex, java.awt.Color fallback) {
        if (hex == null || hex.isBlank()) return fallback;
        String h = hex.startsWith("#") ? hex.substring(1) : hex;
        if (h.length() != 6) return fallback;
        try { return new java.awt.Color(Integer.parseInt(h, 16)); } catch (NumberFormatException e) { return fallback; }
    }
}
