package dev.mrpauk.spicyplayer;

import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.os.Build;

/**
 * Typefaces extracted from Spotify 9.1.80.2221: Spotify Mix UI (Latin) + official
 * Cyrillic subsets used as fallback, exactly how Encore composes its font families.
 */
public final class Fonts {
    private static Typeface uiRegular, uiBold, titleBold, titleXBold;

    private Fonts() {}

    private static Typeface build(AssetManager am, String main, String fallback) {
        Typeface m = Typeface.createFromAsset(am, "fonts/" + main);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.graphics.fonts.FontFamily fm = new android.graphics.fonts.FontFamily.Builder(
                        new android.graphics.fonts.Font.Builder(am, "fonts/" + main).build()).build();
                android.graphics.fonts.FontFamily ff = new android.graphics.fonts.FontFamily.Builder(
                        new android.graphics.fonts.Font.Builder(am, "fonts/" + fallback).build()).build();
                return new Typeface.CustomFallbackBuilder(fm).addCustomFallback(ff).build();
            } catch (Throwable ignored) {}
        }
        return m;
    }

    public static void init(android.content.Context c) {
        if (uiRegular != null) return;
        AssetManager am = c.getApplicationContext().getAssets();
        uiRegular = build(am, "MixUI-Regular.otf", "MixUI-Cyrl-Regular.otf");
        uiBold = build(am, "MixUI-Bold.otf", "MixUI-Cyrl-Bold.otf");
        titleBold = build(am, "MixTitle-Bold.otf", "MixTitle-Cyrl-Bold.otf");
        titleXBold = build(am, "MixTitle-Extrabold.otf", "MixTitle-Cyrl-Extrabold.otf");
    }

    public static Typeface uiRegular() { return uiRegular; }
    public static Typeface uiBold() { return uiBold; }
    public static Typeface titleBold() { return titleBold; }
    public static Typeface titleXBold() { return titleXBold; }
}
