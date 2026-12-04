package app.foxtv.home;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The smallest DTLS 1.2 client the Hue Entertainment API needs: pre-shared key, one cipher
 * (TLS_PSK_WITH_AES_128_GCM_SHA256, RFC 5487), no certificates, no renegotiation. Everything uses
 * Java's own AES-GCM, HMAC-SHA256 and SHA-256, so FoxTV needs no crypto library.
 *
 * The handshake checks the bridge's Finished message, so only a bridge that knows the key is
 * accepted; afterwards {@link #send} encrypts each datagram as one application-data record.
 */
final class Dtls implements Closeable {
    private static final int CIPHER = 0x00A8;                 // TLS_PSK_WITH_AES_128_GCM_SHA256
    private static final int HANDSHAKE = 22, CCS = 20, ALERT = 21, APP = 23;
    private static final int CLIENT_HELLO = 1, SERVER_HELLO = 2, HELLO_VERIFY = 3, SERVER_KEY_EXCHANGE = 12,
            SERVER_HELLO_DONE = 14, CLIENT_KEY_EXCHANGE = 16, FINISHED = 20;

    private final DatagramSocket sock;
    private final byte[] identity, psk;
    private final byte[] clientRandom = new byte[32];
    private byte[] serverRandom, master;
    private byte[] clientKey, serverKey, clientIv, serverIv;
    private final ByteArrayOutputStream transcript = new ByteArrayOutputStream();
    private int epoch, msgSeq;
    private long seq;
    private boolean ready;

    /** Connects and runs the handshake; throws when the bridge does not answer or refuses. */
    Dtls(String host, int port, byte[] identity, byte[] psk) throws IOException {
        this.identity = identity;
        this.psk = psk;
        sock = new DatagramSocket();
        sock.connect(new InetSocketAddress(host, port));
        sock.setSoTimeout(1000);
        try {
            handshake();
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            sock.close();
            throw e instanceof IOException ? (IOException) e : new IOException("DTLS: " + e, e);
        }
    }

    // ---------------------------------------------------------------- handshake

    private void handshake() throws IOException, GeneralSecurityException {
        new SecureRandom().nextBytes(clientRandom);
        byte[] cookie = new byte[0];
        byte[] hello = clientHello(cookie);
        byte[][] flight = {record(HANDSHAKE, handshakeMsg(CLIENT_HELLO, hello, true))};

        // 1. ClientHello, maybe once more with the cookie the bridge asks for.
        boolean done = false, sawHello = false;
        // The bridge resends its whole reply when a packet got lost: each message counts once.
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int attempt = 0; attempt < 6 && !done; attempt++) {
            sendAll(flight);
            long until = System.currentTimeMillis() + 1000;
            while (!done && System.currentTimeMillis() < until) {
                byte[] d = receive();
                if (d == null) break;
                for (byte[][] m : handshakeMessages(d)) {
                    int type = m[0][0] & 255;
                    int mseq = ((m[2][4] & 255) << 8) | (m[2][5] & 255);
                    if (type != HELLO_VERIFY && !seen.add(mseq)) continue;
                    if (type == HELLO_VERIFY) {
                        if (sawHello) continue;                  // a late duplicate
                        byte[] b = m[1];
                        cookie = Arrays.copyOfRange(b, 3, 3 + (b[2] & 255));
                        msgSeq = 1;
                        transcript.reset();                      // the first hello is not hashed
                        flight = new byte[][] {record(HANDSHAKE, handshakeMsg(CLIENT_HELLO, clientHello(cookie), true))};
                        sendAll(flight);
                        until = System.currentTimeMillis() + 1000;
                    } else if (type == SERVER_HELLO) {
                        byte[] b = m[1];
                        serverRandom = Arrays.copyOfRange(b, 2, 34);
                        int sid = b[34] & 255;
                        int suite = ((b[35 + sid] & 255) << 8) | (b[36 + sid] & 255);
                        if (suite != CIPHER) throw new IOException("bridge chose cipher " + suite);
                        addTranscript(m);
                        sawHello = true;
                    } else if (type == SERVER_KEY_EXCHANGE) {
                        addTranscript(m);                        // only an identity hint
                    } else if (type == SERVER_HELLO_DONE && sawHello) {
                        addTranscript(m);
                        done = true;
                    }
                }
            }
        }
        if (!done) throw new SocketTimeoutException("bridge did not answer");

        // 2. Key exchange: the PSK premaster secret (RFC 4279), then the keys.
        ByteArrayOutputStream cke = new ByteArrayOutputStream();
        u16(cke, identity.length);
        cke.write(identity);
        byte[] ckeMsg = handshakeMsg(CLIENT_KEY_EXCHANGE, cke.toByteArray(), true);
        ByteArrayOutputStream pms = new ByteArrayOutputStream();
        u16(pms, psk.length);
        pms.write(new byte[psk.length]);
        u16(pms, psk.length);
        pms.write(psk);
        master = prf(pms.toByteArray(), "master secret", concat(clientRandom, serverRandom), 48);
        byte[] kb = prf(master, "key expansion", concat(serverRandom, clientRandom), 40);
        clientKey = Arrays.copyOfRange(kb, 0, 16);
        serverKey = Arrays.copyOfRange(kb, 16, 32);
        clientIv = Arrays.copyOfRange(kb, 32, 36);
        serverIv = Arrays.copyOfRange(kb, 36, 40);

        byte[] r1 = record(HANDSHAKE, ckeMsg);
        byte[] r2 = record(CCS, new byte[] {1});
        epoch = 1;
        seq = 0;
        byte[] verify = prf(master, "client finished", sha256(transcript.toByteArray()), 12);
        byte[] fin = handshakeMsg(FINISHED, verify, true);
        byte[] r3 = encrypted(HANDSHAKE, fin);
        byte[] expect = prf(master, "server finished", sha256(transcript.toByteArray()), 12);

        // 3. Wait for the bridge's ChangeCipherSpec and its (encrypted) Finished.
        for (int attempt = 0; attempt < 6; attempt++) {
            sendAll(new byte[][] {r1, r2, r3});
            long until = System.currentTimeMillis() + 1000;
            while (System.currentTimeMillis() < until) {
                byte[] d = receive();
                if (d == null) break;
                int off = 0;
                while (off + 13 <= d.length) {
                    int type = d[off] & 255, ep = ((d[off + 3] & 255) << 8) | (d[off + 4] & 255);
                    int len = ((d[off + 11] & 255) << 8) | (d[off + 12] & 255);
                    if (off + 13 + len > d.length) break;
                    byte[] body = Arrays.copyOfRange(d, off + 13, off + 13 + len);
                    if (type == ALERT && ep == 0) throw new IOException("bridge refused the key");
                    if (type == HANDSHAKE && ep == 1) {
                        byte[] plain = decrypt(type, Arrays.copyOfRange(d, off, off + 13), body);
                        if ((plain[0] & 255) == FINISHED) {
                            byte[] got = Arrays.copyOfRange(plain, 12, 24);
                            if (!MessageDigest.isEqual(got, expect)) throw new IOException("bridge Finished does not match");
                            ready = true;
                            return;
                        }
                    }
                    off += 13 + len;
                }
            }
        }
        throw new SocketTimeoutException("no Finished from bridge");
    }

    private byte[] clientHello(byte[] cookie) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0xFE);
        b.write(0xFD);                                          // DTLS 1.2
        b.write(clientRandom);
        b.write(0);                                             // no session id
        b.write(cookie.length);
        b.write(cookie);
        u16(b, 2);
        u16(b, CIPHER);
        b.write(1);
        b.write(0);                                             // no compression
        return b.toByteArray();
    }

    /** A handshake message with its DTLS header (unfragmented); hashed when asked. */
    private byte[] handshakeMsg(int type, byte[] body, boolean hash) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(type);
        u24(b, body.length);
        u16(b, msgSeq++);
        u24(b, 0);
        u24(b, body.length);
        b.write(body);
        byte[] m = b.toByteArray();
        if (hash) transcript.write(m);
        return m;
    }

    private void addTranscript(byte[][] m) throws IOException {
        transcript.write(m[2]);
    }

    /** Handshake messages in a datagram of plaintext records: {type}, body, full message. */
    private static java.util.List<byte[][]> handshakeMessages(byte[] d) {
        java.util.List<byte[][]> out = new java.util.ArrayList<>();
        int off = 0;
        while (off + 13 <= d.length) {
            int type = d[off] & 255, ep = ((d[off + 3] & 255) << 8) | (d[off + 4] & 255);
            int len = ((d[off + 11] & 255) << 8) | (d[off + 12] & 255);
            if (off + 13 + len > d.length) break;
            if (type == ALERT && ep == 0) throw new IllegalStateException("alert " + (d[off + 14] & 255));
            if (type == HANDSHAKE && ep == 0) {
                int p = off + 13, end = p + len;
                while (p + 12 <= end) {
                    int mlen = ((d[p + 1] & 255) << 16) | ((d[p + 2] & 255) << 8) | (d[p + 3] & 255);
                    int flen = ((d[p + 9] & 255) << 16) | ((d[p + 10] & 255) << 8) | (d[p + 11] & 255);
                    if (flen != mlen || p + 12 + mlen > end) break;   // fragments are not expected here
                    out.add(new byte[][] {{d[p]}, Arrays.copyOfRange(d, p + 12, p + 12 + mlen),
                            Arrays.copyOfRange(d, p, p + 12 + mlen)});
                    p += 12 + mlen;
                }
            }
            off += 13 + len;
        }
        return out;
    }

    // ---------------------------------------------------------------- records

    private byte[] header(int type, int length) {
        byte[] h = new byte[13];
        h[0] = (byte) type;
        h[1] = (byte) 0xFE;
        h[2] = (byte) 0xFD;
        h[3] = (byte) (epoch >> 8);
        h[4] = (byte) epoch;
        for (int i = 0; i < 6; i++) h[5 + i] = (byte) (seq >> (40 - 8 * i));
        h[11] = (byte) (length >> 8);
        h[12] = (byte) length;
        return h;
    }

    private byte[] record(int type, byte[] body) {
        byte[] r = concat(header(type, body.length), body);
        seq++;
        return r;
    }

    /** An AES-128-GCM record: explicit nonce = epoch and sequence number, as RFC 6347 suggests. */
    private byte[] encrypted(int type, byte[] plain) throws GeneralSecurityException {
        byte[] h = header(type, plain.length);
        byte[] explicit = Arrays.copyOfRange(h, 3, 11);
        byte[] aad = new byte[13];
        System.arraycopy(h, 3, aad, 0, 8);
        aad[8] = (byte) type;
        aad[9] = (byte) 0xFE;
        aad[10] = (byte) 0xFD;
        aad[11] = (byte) (plain.length >> 8);
        aad[12] = (byte) plain.length;
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(clientKey, "AES"),
                new GCMParameterSpec(128, concat(clientIv, explicit)));
        c.updateAAD(aad);
        byte[] body = concat(explicit, c.doFinal(plain));
        h[11] = (byte) (body.length >> 8);
        h[12] = (byte) body.length;
        seq++;
        return concat(h, body);
    }

    private byte[] decrypt(int type, byte[] h, byte[] body) throws GeneralSecurityException {
        byte[] explicit = Arrays.copyOfRange(body, 0, 8);
        int plainLen = body.length - 8 - 16;
        byte[] aad = new byte[13];
        System.arraycopy(h, 3, aad, 0, 8);
        aad[8] = (byte) type;
        aad[9] = (byte) 0xFE;
        aad[10] = (byte) 0xFD;
        aad[11] = (byte) (plainLen >> 8);
        aad[12] = (byte) plainLen;
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(serverKey, "AES"),
                new GCMParameterSpec(128, concat(serverIv, explicit)));
        c.updateAAD(aad);
        return c.doFinal(body, 8, body.length - 8);
    }

    /** One encrypted datagram of application data (a HueStream message). */
    void send(byte[] data) throws IOException {
        if (!ready) throw new IOException("not connected");
        try {
            byte[] r = encrypted(APP, data);
            sock.send(new DatagramPacket(r, r.length));
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    private void sendAll(byte[][] records) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] r : records) b.write(r);
        byte[] d = b.toByteArray();
        sock.send(new DatagramPacket(d, d.length));
    }

    private byte[] receive() throws IOException {
        byte[] buf = new byte[4096];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        try {
            sock.receive(p);
        } catch (SocketTimeoutException e) {
            return null;
        }
        return Arrays.copyOf(buf, p.getLength());
    }

    @Override
    public void close() {
        if (ready) {
            try {
                // close_notify, so the bridge frees the stream at once
                byte[] r = encrypted(ALERT, new byte[] {1, 0});
                sock.send(new DatagramPacket(r, r.length));
            } catch (Exception ignored) {
            }
        }
        ready = false;
        sock.close();
    }

    // ---------------------------------------------------------------- TLS 1.2 PRF (SHA-256)

    static byte[] prf(byte[] secret, String label, byte[] seed, int n) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.length == 0 ? new byte[1] : secret, "HmacSHA256"));
        byte[] s = concat(label.getBytes(java.nio.charset.StandardCharsets.US_ASCII), seed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] a = s;
        while (out.size() < n) {
            a = mac.doFinal(a);
            mac.update(a);
            byte[] chunk = mac.doFinal(s);
            out.write(chunk, 0, chunk.length);
        }
        return Arrays.copyOf(out.toByteArray(), n);
    }

    private static byte[] sha256(byte[] b) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static void u16(ByteArrayOutputStream b, int v) {
        b.write(v >> 8);
        b.write(v);
    }

    private static void u24(ByteArrayOutputStream b, int v) {
        b.write(v >> 16);
        b.write(v >> 8);
        b.write(v);
    }
}
