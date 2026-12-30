package io.github.juliocanizalez.dunning;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.UnaryOperator;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
      "dunning.webhook-secret=" + IntegrationTest.SECRET,
      "dunning.poll-interval=1000d"
    })
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
public abstract class IntegrationTest {

  protected static final String SECRET = "test-webhook-secret-that-is-long-enough";
  protected static final Instant START = Instant.parse("2027-03-01T12:00:00Z");
  private static final KeyPair KEYS = rsaKeys();
  private static final Path PUBLIC_KEY = writePublicKey();

  @Autowired protected MockMvc mvc;
  @Autowired protected JdbcClient jdbc;
  @Autowired protected MutableClock clock;
  @Autowired protected FakeGateway gateway;

  @DynamicPropertySource
  static void jwtKey(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.security.oauth2.resourceserver.jwt.public-key-location",
        () -> PUBLIC_KEY.toUri().toString());
  }

  @BeforeEach
  void reset() {
    jdbc.sql("alter table case_transition disable trigger case_transition_no_truncate").update();
    jdbc.sql("truncate webhook_event, dunning_case, case_transition").update();
    jdbc.sql("alter table case_transition enable trigger case_transition_no_truncate").update();
    clock.set(START);
    gateway.reset();
  }

  protected static String failed(String eventId, String invoiceId) {
    return """
    {"id":"%s","type":"payment.failed","invoiceId":"%s","subscriptionId":"sub_1",\
    "amountMinor":4900,"currency":"USD"}\
    """
        .formatted(eventId, invoiceId);
  }

  protected static String succeeded(String eventId, String invoiceId) {
    return """
    {"id":"%s","type":"payment.succeeded","invoiceId":"%s"}\
    """
        .formatted(eventId, invoiceId);
  }

  protected static String sign(String secret, Instant at, String body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
      var digest = mac.doFinal((at.getEpochSecond() + "." + body).getBytes(UTF_8));
      return "t=" + at.getEpochSecond() + ",v1=" + HexFormat.of().formatHex(digest);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  protected ResultActions deliver(String body, String signature) throws Exception {
    var request = post("/webhooks/payments").content(body);
    if (signature != null) {
      request.header("X-Signature", signature);
    }
    return mvc.perform(request);
  }

  protected ResultActions deliver(String body) throws Exception {
    return deliver(body, sign(SECRET, clock.instant(), body));
  }

  protected UUID openCase(String invoiceId) throws Exception {
    deliver(failed("evt_" + invoiceId, invoiceId));
    return jdbc.sql("select id from dunning_case where invoice_id = :invoice")
        .param("invoice", invoiceId)
        .query(UUID.class)
        .single();
  }

  protected String stateOf(UUID id) {
    return jdbc.sql("select state from dunning_case where id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  protected static String token(UnaryOperator<JWTClaimsSet.Builder> customize, KeyPair keys) {
    var claims =
        new JWTClaimsSet.Builder()
            .subject("ops@example.test")
            .audience("dunning-engine")
            .expirationTime(Date.from(Instant.now().plusSeconds(300)));
    var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), customize.apply(claims).build());
    try {
      jwt.sign(new RSASSASigner(keys.getPrivate()));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return jwt.serialize();
  }

  protected static String token(UnaryOperator<JWTClaimsSet.Builder> customize) {
    return token(customize, KEYS);
  }

  protected static MockHttpServletRequestBuilder as(
      String scope, MockHttpServletRequestBuilder request) {
    return request.header("Authorization", "Bearer " + token(c -> c.claim("scope", scope)));
  }

  protected static KeyPair rsaKeys() {
    try {
      var generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static Path writePublicKey() {
    var pem =
        "-----BEGIN PUBLIC KEY-----\n"
            + Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n";
    try {
      var file = Files.createTempFile("jwt-public", ".pem");
      file.toFile().deleteOnExit();
      return Files.writeString(file, pem);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
