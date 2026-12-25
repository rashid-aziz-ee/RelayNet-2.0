import com.example.relaynet.data.AuthenticatedPayload;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.GeneralSecurityException;
import java.util.Base64;

public class CryptoSmokeTest {
    private static int passed;
    private static void verify(boolean result, String name) {
        if (!result) throw new AssertionError(name);
        passed++;
        System.out.println("PASS " + name);
    }

    private static void rejected(String encrypted, KeyPair keys, String aad, String name) throws Exception {
        boolean failed = false;
        try { AuthenticatedPayload.decrypt(encrypted, keys.getPrivate(), aad); }
        catch (GeneralSecurityException expected) { failed = true; }
        verify(failed, name);
    }

    public static void main(String[] args) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair bob = generator.generateKeyPair(), eve = generator.generateKeyPair();
        String aad = "MSG2|sample|alice|bob|123|4|false";
        String text = "Flood alert | سیلاب ¦ مدد چاہیے";
        String encrypted = AuthenticatedPayload.encrypt(text, bob.getPublic(), aad);
        verify(text.equals(AuthenticatedPayload.decrypt(encrypted, bob.getPrivate(), aad)), "Unicode round trip");
        verify(!encrypted.equals(AuthenticatedPayload.encrypt(text, bob.getPublic(), aad)), "fresh encryption randomness");
        rejected(encrypted, eve, aad, "wrong private key");
        rejected(encrypted, bob, aad.replace("bob", "eve"), "recipient metadata tampering");
        rejected(encrypted, bob, aad.replace("|4|", "|5|"), "initial TTL metadata tampering");
        String[] parts = encrypted.split(":");
        byte[] bytes = Base64.getDecoder().decode(parts[4]); bytes[0] ^= 1;
        parts[4] = Base64.getEncoder().encodeToString(bytes);
        rejected(String.join(":", parts), bob, aad, "ciphertext tampering");
        rejected("plaintext", bob, aad, "plaintext downgrade");
        rejected("ENC:CTR:legacy", bob, aad, "unsupported legacy CTR");
        System.out.println(passed + " crypto checks passed");
    }
}
