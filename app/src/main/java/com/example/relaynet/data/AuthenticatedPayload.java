package com.example.relaynet.data;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/** Versioned authenticated encryption for private message content. Not sender authentication. */
public final class AuthenticatedPayload {
    public static final String PREFIX = "ENC:GCM:";
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    private AuthenticatedPayload() {}

    public static String encrypt(String plaintext, PublicKey recipient, String associatedData)
            throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey key = generator.generateKey();
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, key);
        aes.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        byte[] ciphertext = aes.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] nonce = aes.getIV();
        if (nonce.length != 12) throw new GeneralSecurityException("Unexpected GCM nonce length");

        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsa.init(Cipher.ENCRYPT_MODE, recipient, OAEP);
        Base64.Encoder b64 = Base64.getEncoder();
        return PREFIX + b64.encodeToString(rsa.doFinal(key.getEncoded())) + ":"
                + b64.encodeToString(nonce) + ":" + b64.encodeToString(ciphertext);
    }

    public static String decrypt(String encrypted, PrivateKey recipient, String associatedData)
            throws GeneralSecurityException {
        if (!encrypted.startsWith(PREFIX)) throw new GeneralSecurityException("Unsupported ciphertext version");
        String[] parts = encrypted.split(":", -1);
        if (parts.length != 5) throw new GeneralSecurityException("Invalid ciphertext");
        Base64.Decoder b64 = Base64.getDecoder();
        try {
            byte[] nonce = b64.decode(parts[3]);
            byte[] ciphertext = b64.decode(parts[4]);
            if (nonce.length != 12 || ciphertext.length < 16) throw new GeneralSecurityException("Invalid GCM data");
            Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            rsa.init(Cipher.DECRYPT_MODE, recipient, OAEP);
            byte[] rawKey = rsa.doFinal(b64.decode(parts[2]));
            if (rawKey.length != 32) throw new GeneralSecurityException("Invalid key length");
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(rawKey, "AES"), new GCMParameterSpec(128, nonce));
            aes.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            return new String(aes.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalidBase64) {
            throw new GeneralSecurityException("Invalid ciphertext encoding", invalidBase64);
        }
    }
}
