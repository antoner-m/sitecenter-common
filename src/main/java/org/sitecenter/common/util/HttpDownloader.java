package org.sitecenter.common.util;

import org.sitecenter.common.struct.PairList;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.sitecenter.common.net.GuardProxy;
import org.sitecenter.common.net.GuardedConnect;

import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class HttpDownloader {
    public static Map<String, List<String>> sanitizeMap(Map<String, List<String>> map) {
        Map<String, List<String>> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                sanitizedMap.put(entry.getKey(), entry.getValue());
            } else {
                sanitizedMap.put("", entry.getValue());
            }
        }
        return sanitizedMap;
    }

    /**
     * Opens an HTTP(S) connection that is routed through the SSRF guard ({@link GuardProxy}): the target address is
     * checked after DNS resolution and pinned, and every redirect hop is a new, separately checked connection.
     * The first hop is also pre-checked here so callers get {@link org.sitecenter.common.net.BlockedAddressException}
     * or {@link java.net.UnknownHostException} directly. Only http/https URLs are accepted.
     */
    static HttpURLConnection openGuarded(String url) throws IOException {
        URL u = new URL(url);
        String protocol = u.getProtocol();
        if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
            throw new MalformedURLException("Only http and https URLs are supported: " + protocol);
        }
        GuardedConnect.resolveAllowed(u.getHost());
        return (HttpURLConnection) u.openConnection(GuardProxy.proxy());
    }

    public static HttpDownloadResponse downloadWithHeaders(String url) throws IOException {
        return downloadWithHeaders(url, 10, 30);
    }

    public static HttpDownloadResponse downloadWithHeaders(String url, int connectTimeoutSeconds, int readTimeoutSeconds) throws IOException {
        HttpURLConnection connection = openGuarded(url);
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(connectTimeoutSeconds*1000); // timeout for connection
            connection.setReadTimeout(readTimeoutSeconds*1000); // timeout for reading data
            connection.connect();

            int statusCode = connection.getResponseCode();
            Map<String, List<String>> headers = connection.getHeaderFields();

            InputStream inputStream;
            if (statusCode >= 200 && statusCode < 300) {
                // Success responses (2xx)
                inputStream = connection.getInputStream();
            } else {
                // Error responses (4xx, 5xx)
                inputStream = connection.getErrorStream();
            }

            if (inputStream == null) {
                return new HttpDownloadResponse(new byte[]{}, headers, statusCode);
            }
            try (BufferedInputStream in = new BufferedInputStream(inputStream);
                 ByteArrayOutputStream baStream = new ByteArrayOutputStream()) {
                byte[] dataBuffer = new byte[1024];
                int bytesRead;
                while ((bytesRead = in.read(dataBuffer, 0, 1024)) != -1) {
                    baStream.write(dataBuffer, 0, bytesRead);
                }
                return new HttpDownloadResponse(baStream.toByteArray(), sanitizeMap(headers), statusCode);
            }
        } catch (IOException e) {
            throw e;
        } finally {
            connection.disconnect();
        }
    }
}
