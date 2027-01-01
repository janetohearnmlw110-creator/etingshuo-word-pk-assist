package com.ets100.secondary.assist.wireless;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 生成自签名 X.509 v3 证书（RSA 2048 + SHA256withRSA），用于 ADB 无线调试配对的 TLS 客户端身份。
 * 不依赖 BouncyCastle；DER 结构手工编码，证书可用标准 CertificateFactory 解析。
 */
public final class SelfSignedCert {
    private SelfSignedCert() {}

    public static X509Certificate generate(KeyPair keyPair) throws Exception {
        RSAPublicKey pub = (RSAPublicKey) keyPair.getPublic();
        byte[] serialBytes = new byte[16];
        new java.security.SecureRandom().nextBytes(serialBytes);
        serialBytes[0] &= 0x7f;
        if (serialBytes[0] == 0) serialBytes[0] = 1;
        BigInteger serial = new BigInteger(1, serialBytes);

        byte[] version = tlv(0xA0, integer(BigInteger.valueOf(2)));
        byte[] serialDer = integer(serial);
        byte[] sigAlg = seq(oid(1, 2, 840, 113549, 1, 1, 11), nul());
        byte[] issuer = name();
        byte[] validity = seq(utc("20200101000000Z"), utc("20491231235959Z"));
        byte[] subject = issuer;
        byte[] spki = seq(
                seq(oid(1, 2, 840, 113549, 1, 1, 1), nul()),
                bitString(seq(integer(pub.getModulus()), integer(pub.getPublicExponent())))
        );
        byte[] tbs = seq(version, serialDer, sigAlg, issuer, validity, subject, spki);

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();

        byte[] certDer = seq(tbs, sigAlg, bitString(signature));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate cert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
        cert.verify(pub);
        return cert;
    }

    public static String pem(String type, byte[] der) {
        String b64 = java.util.Base64.getEncoder().encodeToString(der);
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN ").append(type).append("-----\n");
        for (int i = 0; i < b64.length(); i += 64) {
            sb.append(b64, i, Math.min(b64.length(), i + 64)).append('\n');
        }
        sb.append("-----END ").append(type).append("-----\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ DER

    private static byte[] name() {
        return seq(
                set(seq(oid(2, 5, 4, 6), utf8("US"))),
                set(seq(oid(2, 5, 4, 10), utf8("Android"))),
                set(seq(oid(2, 5, 4, 3), utf8("Adb")))
        );
    }

    private static byte[] integer(BigInteger v) { return tlv(0x02, v.toByteArray()); }

    private static byte[] nul() { return new byte[]{0x05, 0x00}; }

    private static byte[] utf8(String s) { return tlv(0x0C, s.getBytes(StandardCharsets.UTF_8)); }

    private static byte[] utc(String value) {
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
            in.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = in.parse(value);
            SimpleDateFormat out = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
            out.setTimeZone(TimeZone.getTimeZone("UTC"));
            return tlv(0x17, out.format(d).getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] bitString(byte[] data) {
        byte[] content = new byte[data.length + 1];
        content[0] = 0;
        System.arraycopy(data, 0, content, 1, data.length);
        return tlv(0x03, content);
    }

    private static byte[] oid(int... arcs) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(40 * arcs[0] + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int v = arcs[i];
            if (v < 128) {
                out.write(v);
            } else {
                int[] tmp = new int[8];
                int n = 0;
                while (v > 0) { tmp[n++] = v & 0x7f; v >>>= 7; }
                for (int j = n - 1; j >= 0; j--) out.write((j > 0 ? 0x80 : 0) | tmp[j]);
            }
        }
        return tlv(0x06, out.toByteArray());
    }

    private static byte[] seq(byte[]... parts) { return tlv(0x30, concat(parts)); }
    private static byte[] set(byte[]... parts) { return tlv(0x31, concat(parts)); }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else {
            int n = 0;
            int v = len;
            while (v > 0) { n++; v >>>= 8; }
            out.write(0x80 | n);
            for (int i = n - 1; i >= 0; i--) out.write((len >>> (8 * i)) & 0xff);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }
}
