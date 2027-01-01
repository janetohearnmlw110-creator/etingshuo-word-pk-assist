package com.ets100.secondary.assist.wireless;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

/**
 * 本机 ADB 客户端身份：首次使用时生成 RSA 2048 密钥和自签名证书，保存在应用私有目录。
 * 配对成功后 adbd 会把对应公钥加入 adb_keys；之后重连复用同一身份，无需再次配对。
 */
public final class AdbIdentity {
    public static class Identity {
        public PrivateKey key;
        public String certPem;
        public X509Certificate cert;
    }

    private static Identity cached;

    private AdbIdentity() {}

    public static synchronized Identity get(Context ctx) throws Exception {
        if (cached != null) return cached;
        File dir = new File(ctx.getFilesDir(), "wireless");
        File keyFile = new File(dir, "adbkey.pem");
        File certFile = new File(dir, "adbcert.pem");
        Identity id = new Identity();
        if (keyFile.exists() && certFile.exists()) {
            try {
                id.certPem = readText(certFile);
                id.key = AdbClient.loadKey(readText(keyFile));
                cached = id;
                return id;
            } catch (Throwable ignored) {
                // 文件损坏：重新生成
            }
        }
        if (!dir.exists()) dir.mkdirs();
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        X509Certificate cert = SelfSignedCert.generate(kp);
        id.key = kp.getPrivate();
        id.cert = cert;
        id.certPem = SelfSignedCert.pem("CERTIFICATE", cert.getEncoded());
        String keyPem = SelfSignedCert.pem("PRIVATE KEY", kp.getPrivate().getEncoded());
        writeText(keyFile, keyPem);
        writeText(certFile, id.certPem);
        cached = id;
        return id;
    }

    private static String readText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeText(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f, false);
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } finally {
            out.close();
        }
    }
}
