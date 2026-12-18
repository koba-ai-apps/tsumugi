package io.github.kobaaiapps.tsumugi.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedKeyManager;

/**
 * 受け手の自前の証明書（EC P-256・自己署名・CN=Tsumugi）。Android には証明書を作る公開の部品が無いので、最小の DER を手で組む。
 * fp（DER の SHA-256）＝中継での受け手の宛先＝回線が QR で覚えて留める指紋。置き場は Android 側が決める（keyBytes と der を出し入れ）。
 * server()＝この証明書で TLS の受ける側になる SSLContext（待ちの線と素通しの線の両方で同じ物を出す）。
 */
public final class SelfCert {
    public final PrivateKey key;
    public final X509Certificate cert;
    public final byte[] der;
    private static final String ALIAS = "baton";

    private SelfCert(PrivateKey key, X509Certificate cert, byte[] der) {
        this.key = key;
        this.cert = cert;
        this.der = der;
    }

    /** 新しく作る（鍵の組・通し番号 128bit の乱数・期限は 9999 年の末＝期限で切れない）。 */
    public static SelfCert make() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        KeyPair kp = g.generateKeyPair();
        byte[] serial = new byte[16];
        new SecureRandom().nextBytes(serial);
        serial[0] = (byte) ((serial[0] & 0x7f) | 0x01);   // 正の数で、頭の 0 を省いた形のまま
        byte[] sigAlg = seq(oid(new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x04, 0x03, 0x02}));   // ecdsa-with-SHA256（引数なし）
        byte[] name = seq(set(seq(oid(new byte[]{0x55, 0x04, 0x03}), tlv(0x0c, "Tsumugi".getBytes(StandardCharsets.UTF_8)))));   // CN=Tsumugi
        long from = System.currentTimeMillis() - 86400000L;   // 時計のずれで「まだ有効でない」にならないよう 1 日前から
        byte[] validity = seq(tlv(0x17, time("yyMMddHHmmss'Z'", from)), tlv(0x18, "99991231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = seq(tlv(0xa0, tlv(0x02, new byte[]{2})),   // [0] 版3
                tlv(0x02, serial), sigAlg, name, validity, name, kp.getPublic().getEncoded());
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bits = new byte[sig.length + 1];   // BIT STRING の頭＝使わないビットの数（0）
        System.arraycopy(sig, 0, bits, 1, sig.length);
        byte[] der = seq(tbs, sigAlg, tlv(0x03, bits));
        return load(kp.getPrivate().getEncoded(), der);
    }

    /** 覚えておいた物から戻す。鍵と証明書が組でなければ GeneralSecurityException。 */
    public static SelfCert load(byte[] pkcs8, byte[] der) throws GeneralSecurityException {
        PrivateKey k = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        X509Certificate c = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
        Signature s = Signature.getInstance("SHA256withECDSA");
        byte[] probe = "baton".getBytes(StandardCharsets.US_ASCII);
        s.initSign(k);
        s.update(probe);
        byte[] sig = s.sign();
        s.initVerify(c.getPublicKey());
        s.update(probe);
        if (!s.verify(sig)) throw new GeneralSecurityException("鍵と証明書が組でない");
        return new SelfCert(k, c, der.clone());
    }

    /** 秘密鍵（PKCS#8）。画面や記録に出さない。 */
    public byte[] keyBytes() {
        return key.getEncoded();
    }

    /** 証明書（DER）の SHA-256・小文字の 16 進 64 桁。 */
    public String fp() {
        try {
            return Link.hex(MessageDigest.getInstance("SHA-256").digest(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** この証明書で TLS の受ける側になる（相手の証明書は求めない）。 */
    public SSLContext server() throws GeneralSecurityException {
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(new KeyManager[]{new Keys()}, null, new SecureRandom());
        return c;
    }

    private SSLContext ctx;

    /** 繋いだ TCP の線（時間切れ・TCP_NODELAY は掛けてから渡す）の上で、受ける側として握手する。 */
    SSLSocket serve(Socket raw) throws IOException {
        SSLContext c;
        synchronized (this) {
            try {
                if (ctx == null) ctx = server();
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
            c = ctx;
        }
        SSLSocket s = (SSLSocket) c.getSocketFactory().createSocket(raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
        s.setUseClientMode(false);
        s.startHandshake();
        return s;
    }

    /** 鍵の渡し方（EC の鍵1つだけ・受ける側だけ）。Android（Conscrypt）は Engine の方を呼ぶことがあるので両方を返す。 */
    private final class Keys extends X509ExtendedKeyManager {
        private boolean ec(String keyType) {
            return "EC".equals(keyType) || "EC_EC".equals(keyType);
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return ec(keyType) ? new String[]{ALIAS} : null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return ec(keyType) ? ALIAS : null;
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return ec(keyType) ? ALIAS : null;
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return ALIAS.equals(alias) ? new X509Certificate[]{cert} : null;
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return ALIAS.equals(alias) ? key : null;
        }
    }

    // ---- DER の最小の組み立て

    private static byte[] time(String fmt, long t) {
        SimpleDateFormat f = new SimpleDateFormat(fmt, Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(t)).getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] tlv(int tag, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = body.length;
        if (n < 0x80) {
            o.write(n);
        } else if (n < 0x100) {
            o.write(0x81);
            o.write(n);
        } else {
            o.write(0x82);
            o.write(n >> 8);
            o.write(n);
        }
        o.write(body, 0, n);
        return o.toByteArray();
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, cat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, cat(parts));
    }

    private static byte[] oid(byte[] body) {
        return tlv(0x06, body);
    }
}
