package com.stech.schat.service;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/** SSRF protection for URLs that other people give us (webhook endpoints, push endpoints): public HTTPS hosts only. */
final class UrlGuard {
    interface Resolver { InetAddress[] resolve(String host) throws UnknownHostException; }

    private UrlGuard() {}

    static final Resolver DNS = InetAddress::getAllByName;

    /** https, a real hostname (no IP literal, no credentials), a normal port, and every address it resolves to is public. */
    static boolean isPublicHttps(String url, Resolver resolver) {
        try {
            if (url == null || url.length() > 2048) return false;
            URI u = new URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getUserInfo() != null || u.getHost() == null) return false;
            int port = u.getPort();
            if (port != -1 && port != 443 && port != 8443) return false;
            String host = u.getHost();
            if (host.contains(":") || host.matches("[0-9.]+") || !host.contains(".") || host.endsWith(".local") || host.endsWith(".internal")) return false;
            InetAddress[] all = resolver.resolve(host);
            if (all.length == 0) return false;
            for (InetAddress a : all) if (!isPublicAddress(a)) return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isPublicAddress(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xFF, o1 = b[1] & 0xFF;
            if (o0 == 0 || o0 >= 240) return false;                       // "this network", reserved/broadcast
            if (o0 == 100 && o1 >= 64 && o1 <= 127) return false;         // carrier-grade NAT
            if (o0 == 192 && o1 == 0 && (b[2] & 0xFF) == 0) return false; // IETF protocol assignments
            if (o0 == 198 && (o1 == 18 || o1 == 19)) return false;        // benchmarking
        } else if ((b[0] & 0xFE) == 0xFC) {
            return false;                                                 // IPv6 unique-local fc00::/7
        }
        return true;
    }
}
