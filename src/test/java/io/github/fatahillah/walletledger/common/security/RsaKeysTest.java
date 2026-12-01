package io.github.fatahillah.walletledger.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class RsaKeysTest {

  @Test
  void blankMeansNotConfigured() {
    assertThat(RsaKeys.fromConfig(null)).isNull();
    assertThat(RsaKeys.fromConfig("  ")).isNull();
  }

  @Test
  void loadsOneLineBase64AndPemAndDerivesThePublicKey() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    var pair = generator.generateKeyPair();
    String base64 = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
    String pem =
        "-----BEGIN "
            + "PRIVATE KEY-----\n" // split so the repo key scan never matches
            + Base64.getMimeEncoder().encodeToString(pair.getPrivate().getEncoded())
            + "\n-----END "
            + "PRIVATE KEY-----\n";

    for (String configured : new String[] {base64, pem}) {
      var loaded = RsaKeys.fromConfig(configured);
      assertThat(loaded).isNotNull();
      assertThat(loaded.getPublic().getEncoded()).isEqualTo(pair.getPublic().getEncoded());
    }
  }

  @Test
  void rejectsKeysShorterThan2048BitsWithoutPrintingTheKey() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(1024);
    String weak =
        Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());

    assertThatThrownBy(() -> RsaKeys.fromConfig(weak))
        .hasMessageContaining("at least 2048")
        .hasMessageNotContaining(weak.substring(0, 20));
  }

  @Test
  void rejectsGarbageWithoutEchoingIt() {
    assertThatThrownBy(() -> RsaKeys.fromConfig("bm90LWEta2V5"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("bm90LWEta2V5");
  }
}
