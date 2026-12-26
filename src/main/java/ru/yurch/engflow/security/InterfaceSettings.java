package ru.yurch.engflow.security;

import java.util.List;

public record InterfaceSettings(Scheme scheme, String accent, boolean darkHeader, boolean compact, int pageSize, Style style) {

    public static final List<Integer> PAGE_SIZES = List.of(25, 50, 100, 200);
    public static final InterfaceSettings DEFAULTS = new InterfaceSettings(Scheme.STEEL_BLUE, null, false, false, 25, Style.PRECISION);

    public enum Style {

        PRECISION("Precision"), SOFT("Soft"), STUDIO("Studio");

        public final String label;

        Style(String label) {
            this.label = label;
        }
    }

    public enum Scheme {

        GRAPHITE("Graphite", "#F4F5F6", "#252A31", "#353D48", "#E9EBEE", "#DFE2E6"), STEEL_BLUE("Steel Blue", "#F0F4F8", "#243B53",
                "#3269A6", "#E4EDF7", "#D7E0EA"), NORDIC("Nordic", "#F0F5F5", "#253E43", "#26777B", "#E1EFEF",
                        "#D6E3E3"), MIDNIGHT("Midnight", "#F3F5F8", "#29394C", "#365D8A", "#E5ECF5", "#DCE2E9"), WARM_STONE("Warm Stone",
                                "#F5F4F1", "#393A36", "#626E5E", "#E8ECE5",
                                "#E1E0DA"), MONOCHROME("Monochrome", "#FAFAFA", "#18181B", "#18181B", "#EEEEEF", "#DEDEE1");

        public final String label;
        public final String accent;
        private final String palette;

        Scheme(String label, String background, String text, String accent, String active, String border) {
            this.label = label;
            this.accent = accent;
            this.palette = "--app-bg:" + background + ";--text:" + text + ";--accent:" + accent
                    + ";--active:" + active + ";--border:" + border + ";";
        }

        public boolean dark() {
            return this == MIDNIGHT;
        }

        public String preview() {
            return palette + header(dark());
        }
    }

    public InterfaceSettings {
        if (scheme == null || style == null || !PAGE_SIZES.contains(pageSize)) {
            throw new IllegalArgumentException("Выберите схему и количество строк из списка.");
        }
        if (accent != null && (!accent.matches("#[0-9a-fA-F]{6}") || contrast(accent) < 4.5)) {
            throw new IllegalArgumentException("Выберите более тёмный цвет. Контраст с белым должен быть не ниже 4,5 к 1.");
        }
    }

    private static double contrast(String color) {
        double luminance = 0.2126 * channel(color, 1) + 0.7152 * channel(color, 3) + 0.0722 * channel(color, 5);
        return 1.05 / (luminance + 0.05);
    }

    private static double channel(String color, int start) {
        double value = Integer.parseInt(color.substring(start, start + 2), 16) / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static String header(boolean dark) {
        return dark ? "--top:#202D3D;--top-text:#F0F4F8;" : "--top:#FFFFFF;--top-text:var(--text);";
    }

    public String css() {
        return ":root{" + scheme.palette + header(darkHeader) + (accent == null ? "" : "--accent:" + accent + ";")
                + (compact ? "--row-height:30px;--cell-y:2px;--row-control:25px;" : "") + "}";
    }
}
