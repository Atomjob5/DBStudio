package com.dbstudio.server;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Compatibility readers only. Imported passwords are subsequently stored through SecretStore. */
final class ConnectionImportCredentials {
    private ConnectionImportCredentials() {}

    static String navicat(String encoded, boolean legacy) throws Exception {
        byte[] ciphertext = hex(encoded);
        byte[] plaintext = legacy ? navicatLegacy(ciphertext) : decrypt("AES/CBC/PKCS5Padding", "AES",
                "libcckeylibcckey".getBytes(StandardCharsets.US_ASCII),
                "libcciv libcciv ".getBytes(StandardCharsets.US_ASCII), ciphertext);
        try { return utf8(plaintext); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    static byte[] dbeaver(byte[] ciphertext) throws Exception {
        // DBeaver DefaultValueEncryptor stores the IV before the AES ciphertext.
        if (ciphertext.length <= 16) throw new IllegalArgumentException("Invalid credentials");
        return decrypt("AES/CBC/PKCS5Padding", "AES", hex("babb4a9f774ab853c96c2d653dfe544a"),
                Arrays.copyOf(ciphertext, 16), Arrays.copyOfRange(ciphertext, 16, ciphertext.length));
    }

    private static byte[] navicatLegacy(byte[] ciphertext) throws Exception {
        byte[] key = MessageDigest.getInstance("SHA-1").digest("3DC5CA39".getBytes(StandardCharsets.US_ASCII));
        Cipher encrypt = Cipher.getInstance("Blowfish/ECB/NoPadding");
        Cipher decrypt = Cipher.getInstance("Blowfish/ECB/NoPadding");
        encrypt.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "Blowfish"));
        decrypt.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "Blowfish"));
        byte[] seed = new byte[8]; Arrays.fill(seed, (byte) 0xff);
        byte[] chain = encrypt.doFinal(seed);
        byte[] result = new byte[ciphertext.length];
        int offset = 0;
        while (offset + 8 <= ciphertext.length) {
            byte[] block = decrypt.doFinal(ciphertext, offset, 8);
            for (int i = 0; i < 8; i++) {
                result[offset + i] = (byte) (block[i] ^ chain[i]);
                chain[i] ^= ciphertext[offset + i];
            }
            Arrays.fill(block, (byte) 0); offset += 8;
        }
        if (offset < ciphertext.length) {
            byte[] tail = encrypt.doFinal(chain);
            for (int i = offset; i < ciphertext.length; i++) result[i] = (byte) (ciphertext[i] ^ tail[i - offset]);
            Arrays.fill(tail, (byte) 0);
        }
        Arrays.fill(key, (byte) 0); Arrays.fill(chain, (byte) 0);
        return result;
    }

    private static byte[] decrypt(String transformation, String algorithm, byte[] key, byte[] iv,
                                  byte[] ciphertext) throws Exception {
        Cipher cipher = Cipher.getInstance(transformation);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, algorithm), new IvParameterSpec(iv));
        return cipher.doFinal(ciphertext);
    }

    private static byte[] hex(String value) {
        if (value.length() % 2 != 0 || !value.matches("[0-9a-fA-F]+")) throw new IllegalArgumentException("Invalid ciphertext");
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

    private static String utf8(byte[] bytes) throws Exception {
        String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) {
            throw new IllegalArgumentException("Invalid password text");
        }
        return value;
    }
}
