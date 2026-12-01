package io.github.fatahillah.walletledger.common.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import org.jspecify.annotations.Nullable;

/** Loads the RSA signing key pair from configuration, or generates one for local development. */
final class RsaKeys {

  static final int MIN_KEY_BITS = 2048;

  private RsaKeys() {}

  /** Returns null when no key is configured. */
  static @Nullable KeyPair fromConfig(@Nullable String configured) {
    if (configured == null || configured.isBlank()) {
      return null;
    }
    // Accept PEM ("-----BEGIN ... KEY-----" lines) or bare base64 of the DER bytes.
    String base64 = configured.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
    try {
      byte[] der = Base64.getDecoder().decode(base64);
      KeyFactory rsa = KeyFactory.getInstance("RSA");
      if (!(rsa.generatePrivate(new PKCS8EncodedKeySpec(der)) instanceof RSAPrivateCrtKey priv)) {
        throw new IllegalStateException("JWT private key must be an RSA key in PKCS#8 format");
      }
      var pub =
          (RSAPublicKey)
              rsa.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
      return checkSize(new KeyPair(pub, priv));
    } catch (IllegalArgumentException | GeneralSecurityException e) {
      // Do not include the input in the message: it is secret.
      throw new IllegalStateException("JWT private key could not be parsed (expected PKCS#8 RSA)");
    }
  }

  static KeyPair generate() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(MIN_KEY_BITS);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot generate RSA key pair", e);
    }
  }

  private static KeyPair checkSize(KeyPair pair) {
    int bits = ((RSAPrivateKey) pair.getPrivate()).getModulus().bitLength();
    if (bits < MIN_KEY_BITS) {
      throw new IllegalStateException(
          "JWT private key is " + bits + " bits; at least " + MIN_KEY_BITS + " are required");
    }
    return pair;
  }
}
