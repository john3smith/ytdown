package com.local.ytdown;

import java.util.Locale;

final class AppSearch {
    private AppSearch() {}

    static String key(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s._-]+", "");
    }

    static String index(String label, String name) {
        String aliases = switch (name) {
            case "com.sec.android.app.sbrowser" -> " 삼성 인터넷 브라우저 Samsung Internet Browser";
            case "com.sec.android.app.sbrowser.beta" -> " 삼성 인터넷 브라우저 베타 Samsung Internet Browser Beta";
            default -> "";
        };
        return key(label + " " + name + aliases);
    }
}
