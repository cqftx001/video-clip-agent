package com.videoagent.video;

import com.videoagent.AppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Downloads a direct video link (an HTTPS URL that returns the MP4 file itself) to local disk.
 *
 * The server fetches a URL that a user typed, so it must not be usable to reach internal machines
 * (SSRF). Before every request, including after each redirect, the host is resolved and rejected if
 * it is loopback / private / link-local (e.g. 127.0.0.1, 10.x, 192.168.x, 169.254.169.254).
 * Redirects are followed by hand (max 3) so each hop gets the same check.
 */
@Component
public class LinkDownloader {

    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final int MAX_REDIRECTS = 3;

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .proxy(ProxySelector.getDefault())
            .build();
    private final boolean allowPrivateHosts;
    private final long maxBytes;

    public LinkDownloader(AppProperties props) {
        this.allowPrivateHosts = props.link().allowPrivateHosts();
        this.maxBytes = props.link().maxBytes();
    }

    /** Throws IllegalArgumentException with a readable message if the URL is not allowed. */
    public URI checkUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean schemeOk = scheme.equals("https") || (allowPrivateHosts && scheme.equals("http"));
        if (!schemeOk) throw new IllegalArgumentException("only https:// links are supported");
        if (uri.getHost() == null) throw new IllegalArgumentException("URL has no host");
        if (!allowPrivateHosts) {
            try {
                for (InetAddress addr : InetAddress.getAllByName(uri.getHost())) {
                    if (isInternal(addr)) {
                        throw new IllegalArgumentException("host resolves to an internal address: " + uri.getHost());
                    }
                }
            } catch (java.net.UnknownHostException e) {
                throw new IllegalArgumentException("unknown host: " + uri.getHost());
            }
        }
        return uri;
    }

    static boolean isInternal(InetAddress a) {
        if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return true;
        }
        // IPv6 unique local addresses fc00::/7 (Java's isSiteLocal only knows the old fec0::/10).
        return a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc;
    }

    /** Downloads to a temp file first and moves it into place, so a half download never looks finished. */
    public void download(String url, Path target) throws IOException {
        URI uri = URI.create(url.trim());
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            uri = checkUrl(uri.toString());
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(30)).GET().build();
            HttpResponse<InputStream> res;
            try {
                res = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("download interrupted", e);
            }
            int code = res.statusCode();
            if (REDIRECTS.contains(code)) {
                res.body().close();
                String location = res.headers().firstValue("Location")
                        .orElseThrow(() -> new IOException("redirect without Location header"));
                uri = uri.resolve(location);
                continue;
            }
            if (code != 200) {
                res.body().close();
                throw new IOException("download failed: HTTP " + code + " from " + uri.getHost());
            }
            long length = res.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (length > maxBytes) {
                res.body().close();
                throw new IOException("file is " + length + " bytes, more than the limit of " + maxBytes);
            }
            Path tmp = target.resolveSibling(target.getFileName() + ".part");
            try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(tmp)) {
                copyLimited(in, out);
            } catch (IOException e) {
                Files.deleteIfExists(tmp);
                throw e;
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        throw new IOException("too many redirects");
    }

    /** Content-Length can be missing or wrong, so count the bytes while copying too. */
    private void copyLimited(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) throw new IOException("file is larger than the limit of " + maxBytes + " bytes");
            out.write(buf, 0, n);
        }
    }
}
