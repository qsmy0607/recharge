package cn.lkx.kami.provider;

import java.util.Locale;

public final class ChannelSelection {
    private ChannelSelection() { }

    public static Channel parse(String raw) {
        if (raw == null || raw.isBlank()) return Channel.KAMI;
        try { return Channel.valueOf(raw.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("unsupported channel"); }
    }
}
