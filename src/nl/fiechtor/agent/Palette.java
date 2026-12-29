package nl.fiechtor.agent;

import android.content.res.Configuration;

// The app's colours, after Wake Router: neutral black, white and grey, with colour kept for
// status. One set for light and one for dark, following the phone.
final class Palette {
    final boolean night;
    // Screen, raised surface and the quieter fill inside one; hairline borders.
    final int bg, panel, sub, line;
    // Text, secondary text, and the filled primary action with what is written on it.
    final int fg, muted, primary, ink;
    // Status only.
    final int green, amber, red, amberBg;

    private Palette(boolean night) {
        this.night = night;
        bg = night ? 0xff101012 : 0xfffafafa;
        panel = night ? 0xff18181b : 0xffffffff;
        sub = night ? 0xff242428 : 0xfff4f4f5;
        line = night ? 0xff303036 : 0xffe4e4e7;
        fg = night ? 0xfffafafa : 0xff18181b;
        muted = night ? 0xffa1a1aa : 0xff71717a;
        primary = fg;
        ink = night ? 0xff18181b : 0xfffafafa;
        green = night ? 0xff65d5a2 : 0xff16774a;
        amber = night ? 0xfff5bc75 : 0xffa55b14;
        red = night ? 0xfffda4af : 0xffb91c1c;
        amberBg = night ? 0xff2a2218 : 0xfffdf3e7;
    }

    static boolean night(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
    static Palette of(Configuration c) { return new Palette(night(c)); }
}
