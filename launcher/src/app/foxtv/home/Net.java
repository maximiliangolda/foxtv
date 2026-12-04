package app.foxtv.home;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * The only network code in FoxTV. Three destinations, nothing else:
 *  - the Hue Bridge in the home network (HTTPS; its self-signed certificate is remembered when
 *    pairing and must match afterwards),
 *  - Home Assistant in the home network, if set up (its address and token come from foxtv.sh;
 *    with HTTPS its certificate is remembered on first use, like the bridge's),
 *  - Open-Meteo for the weather (normal HTTPS, no account, only the chosen place's coordinates).
 * No analytics, no other hosts.
 */
final class Net {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Net() {}

    /** Runs work off the main thread and hands the result (or null on failure) back on it. */
    static <T> void async(Work<T> work, Consumer<T> done) {
        IO.execute(() -> {
            T result;
            try {
                result = work.run();
            } catch (Exception e) {
                result = null;
            }
            final T r = result;
            MAIN.post(() -> done.accept(r));
        });
    }

    interface Work<T> {
        T run() throws Exception;
    }

    static String get(String url) throws IOException {
        return request("GET", url, null, null, null);
    }

    /**
     * An HTTP request. With {@code pin} (a holder of the bridge certificate's SHA-256, hex), TLS
     * trusts exactly that certificate; an empty pin accepts the first one and stores it.
     */
    static String request(String method, String url, String body, String key, final String[] pin) throws IOException {
        return send(method, url, body, key == null ? null : "hue-application-key", key, pin, false);
    }

    /** A Home Assistant request: bearer token, and an HTTP error is an error (e.g. a wrong token). */
    static String bearer(String method, String url, String body, String token, final String[] pin) throws IOException {
        return send(method, url, body, "Authorization", "Bearer " + token, pin, true);
    }

    private static String send(String method, String url, String body, String header, String value,
            final String[] pin, boolean strict) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(6000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        if (header != null) c.setRequestProperty(header, value);
        if (pin != null && c instanceof HttpsURLConnection) pinTo((HttpsURLConnection) c, pin);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream o = c.getOutputStream()) {
                o.write(b);
            }
        }
        int code = c.getResponseCode();
        if (strict && code >= 400) {
            c.disconnect();
            throw new IOException("HTTP " + code);
        }
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) throw new IOException("HTTP " + code);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } finally {
            in.close();
            c.disconnect();
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void pinTo(HttpsURLConnection c, final String[] pin) throws IOException {
        TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String auth) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("no certificate");
                String seen = sha256(chain[0].getEncoded());
                if (pin[0] == null || pin[0].isEmpty()) pin[0] = seen;
                else if (!pin[0].equals(seen)) throw new CertificateException("bridge certificate changed");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {tm}, null);
            c.setSSLSocketFactory(ctx.getSocketFactory());
        } catch (Exception e) {
            throw new IOException(e);
        }
        // The bridge is addressed by its IP; its certificate names its bridge id instead.
        final String host = c.getURL().getHost();
        c.setHostnameVerifier((h, s) -> h.equals(host));
    }

    static String sha256(byte[] data) throws CertificateException {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder s = new StringBuilder();
            for (byte b : d) s.append(String.format("%02x", b));
            return s.toString();
        } catch (Exception e) {
            throw new CertificateException(e);
        }
    }
}
