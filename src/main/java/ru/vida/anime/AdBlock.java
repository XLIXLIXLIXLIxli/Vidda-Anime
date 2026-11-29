package ru.vida.anime;

import android.net.Uri;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.util.Collections;

/**
 * Блокировка рекламы и счётчиков по адресу запроса — по белому списку.
 * Kodik каждый раз подставляет разный набор рекламных площадок (VAST/VPAID/SSP), поэтому чёрный список
 * всегда отстаёт. Здесь пропускаются только плеер Kodik, его видео-CDN и шрифты; всё остальное
 * получает пустой ответ, рекламный модуль получает ошибку и пропускает ролик.
 * Kodik сам просит блокировать рекламу по URL, а не по CSS-классам: иначе плеер «зависает».
 */
final class AdBlock {
    private AdBlock() {}

    /** Разрешённые домены (вместе с поддоменами). */
    private static final String[] ALLOWED = {
        "vida.invalid",                         // наша оболочка
        "kodikplayer.com",                      // плеер
        "kodikres.com", "kodik.biz", "kodik.info", "kodik.cc", "kodik.top", "kodikapi.com", // ресурсы и хранилище Kodik
        "solodcdn.com",                         // видео (HLS)
        "irsdn.net",                            // запасной CDN, указан в коде плеера
        "fonts.googleapis.com", "fonts.gstatic.com",
    };

    /** Пути на разрешённых доменах, которые всё равно блокируются. */
    private static final String[] BLOCKED_PATHS = {
        "adsbygoogle", "/ads/", "/vast", "/vpaid", "/advert",
    };

    static boolean isAd(Uri u) {
        String scheme = u.getScheme();
        if (scheme == null || !(scheme.equals("http") || scheme.equals("https"))) return false; // data:, blob:
        String host = u.getHost();
        if (host == null) return false;
        host = host.toLowerCase();
        if (!allowed(host)) return true;
        String path = u.getPath() == null ? "" : u.getPath().toLowerCase();
        for (String p : BLOCKED_PATHS) if (path.contains(p)) return true;
        return false;
    }

    private static boolean allowed(String host) {
        for (String d : ALLOWED) if (host.equals(d) || host.endsWith("." + d)) return true;
        return false;
    }

    static WebResourceResponse empty() {
        WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8",
            new ByteArrayInputStream(new byte[0]));
        r.setStatusCodeAndReasonPhrase(204, "No Content");
        r.setResponseHeaders(Collections.singletonMap("Access-Control-Allow-Origin", "*"));
        return r;
    }
}
