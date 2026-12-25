package org.rpgengine.inference.downloads;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import org.springframework.core.env.Environment;

/**
 * Validated settings of the download service's client. Only the address is an owner setting, read from {@value #URL}. An
 * invalid address fails startup with a message that names the setting but not its value.
 *
 * @param baseUrl scheme, host and port of the service, without a trailing slash
 * @param timeout bound of one whole call; the service answers at once, whatever a download does
 */
record DownloadSettings(String baseUrl, Duration timeout) {
    static final String URL = "engine.inference.model-downloads.url";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * @param environment source of {@value #URL}, which must be set
     * @return settings with the fixed time limit
     * @throws IllegalStateException when the address is not an http or https origin
     */
    static DownloadSettings from(Environment environment) {
        return new DownloadSettings(origin(environment.getProperty(URL, "")), DEFAULT_TIMEOUT);
    }

    /** @return the URI of a route, which starts with a slash */
    URI uri(String path) {
        return URI.create(baseUrl + path);
    }

    private static String origin(String text) {
        URI uri;
        try {
            uri = new URI(text.strip());
        } catch (URISyntaxException malformed) {
            // The exception quotes its input, which may hold a private address.
            throw new IllegalStateException(URL + " must be an http or https URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || !(path.isEmpty() || path.equals("/"))) {
            throw new IllegalStateException(URL + " must be an http or https URL with a host and no path");
        }
        return scheme + "://" + uri.getRawAuthority();
    }
}
