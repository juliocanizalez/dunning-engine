package io.github.juliocanizalez.dunning.webhook;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class SignatureVerifier {

  private static final String ALGORITHM = "HmacSHA256";
  private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");
  private static final long TOLERANCE_SECONDS = Duration.ofMinutes(5).toSeconds();
  private static final int MIN_SECRET_BYTES = 32;

  private final SecretKeySpec key;
  private final Clock clock;

  SignatureVerifier(@Value("${dunning.webhook-secret}") String secret, Clock clock) {
    var bytes = secret.getBytes(UTF_8);
    if (bytes.length < MIN_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "dunning.webhook-secret needs at least " + MIN_SECRET_BYTES + " bytes");
    }
    this.key = new SecretKeySpec(bytes, ALGORITHM);
    this.clock = clock;
  }

  boolean isValid(String header, byte[] body) {
    var matcher = HEADER.matcher(header);
    if (!matcher.matches()) {
      return false;
    }
    var timestamp = matcher.group(1);
    long skew = Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp));
    return MessageDigest.isEqual(sign(timestamp, body), HexFormat.of().parseHex(matcher.group(2)))
        && skew <= TOLERANCE_SECONDS;
  }

  private byte[] sign(String timestamp, byte[] body) {
    try {
      var mac = Mac.getInstance(ALGORITHM);
      mac.init(key);
      mac.update((timestamp + ".").getBytes(UTF_8));
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
