package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class ReadAttachmentsTest {

    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final FakeProvider PROVIDER = new FakeProvider();
    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final ApiKey SHOTS_KEY = ApiKey.generate(new SecureRandom());
    private static final Path CONFIG = writeConfig();
    private static final int LEFT = 60;
    private static final String[] SCREEN = {
        "Kind regards,",
        "Jane Doe",
        "jane@example.com",
        "Acme Logistics",
        "",
        "Card on file 4111 1111 1111 1111",
        "Expires next spring",
        "",
        "Call me on +44 20 7946 0958",
        "after lunch"
    };

    @LocalServerPort
    private int gatewayPort;

    @DynamicPropertySource
    static void server(DynamicPropertyRegistry registry) {
        registry.add("fennas.config", CONFIG::toString);
        registry.add("fennas.admin.port", TestPorts::free);
        registry.add("fennas.admin.token", () -> "a-long-enough-admin-token-for-tests-0004");
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.close();
    }

    @Test
    void refusesAScreenshotHoldingACardNumber() throws Exception {
        PROVIDER.reset();
        HttpResponse<String> response = send(image("4111 1111 1111 1111"));
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("messages[0].content[1]");
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void forwardsAScreenshotWithNothingInIt() throws Exception {
        PROVIDER.reset();
        PROVIDER.respond(200, "{\"id\":\"c\",\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}");
        String data = image("Weekly report is ready");
        HttpResponse<String> response = send(data);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(PROVIDER.received()).hasSize(1);
        assertThat(PROVIDER.received().getFirst().body()).contains(data);
    }

    @Test
    void refusesAMatchedScreenshotWithoutTheCoverImagesFeature() throws Exception {
        PROVIDER.reset();
        HttpResponse<String> response = send(image("Write to jane@example.com"));
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("cover-images").doesNotContain("jane@example.com");
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void coversAnEmailInAScreenshotAndRestoresTheAnswer() throws Exception {
        PROVIDER.reset();
        PROVIDER.respond(
                200,
                "{\"id\":\"c\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"Write to [EMAIL_1]\"}}],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}");
        String data = image("Write to jane@example.com");

        HttpResponse<String> response = send(data, SHOTS_KEY);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Write to jane@example.com");
        String sent = PROVIDER.received().getFirst().body();
        Matcher matcher =
                Pattern.compile("data:image/png;base64,([A-Za-z0-9+/=]+)").matcher(sent);
        assertThat(matcher.find()).isTrue();
        assertThat(matcher.group()).isNotEqualTo(data);
        BufferedImage covered =
                ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(matcher.group(1))));
        assertThat(covered.getWidth()).isEqualTo(900);
        assertThat(covered.getHeight()).isEqualTo(160);
    }

    @Test
    void coversAnAnthropicImageBeforeDispatchAndRestoresTheMockResponse() throws Exception {
        PROVIDER.reset();
        PROVIDER.respond(200, """
                {"id":"msg_test","type":"message","role":"assistant","model":"fixture-vision",
                 "content":[{"type":"text","text":"Write to [EMAIL_1]"}],"stop_reason":"end_turn",
                 "usage":{"input_tokens":7,"output_tokens":3}}
                """);
        String original = image("Write to jane@example.com").substring("data:image/png;base64,".length());
        String body = """
                {"model":"vision","max_tokens":32,"messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"%s"}},
                  {"type":"text","text":"Transcribe the label"}]}]}
                """.formatted(original);
        var response = TestHttp.send(
                "POST",
                gatewayPort,
                "/anthropic/v1/messages",
                body,
                "Content-Type",
                "application/json",
                "x-api-key",
                SHOTS_KEY.value(),
                "anthropic-version",
                "2023-06-01");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Write to jane@example.com").doesNotContain("[EMAIL_1]");
        var calls = PROVIDER.received();
        assertThat(calls).hasSize(1);
        var sent = calls.getFirst();
        assertThat(sent.path()).isEqualTo("/v1/messages");
        assertThat(sent.headers().get("Anthropic-version")).containsExactly("2023-06-01");
        assertThat(sent.body()).doesNotContain(original, "jane@example.com");
        var forwarded = JsonMapper.builder().build().readTree(sent.body());
        var source = forwarded.at("/messages/0/content/0/source");
        assertThat(source.path("type").asString()).isEqualTo("base64");
        assertThat(source.path("media_type").asString()).isEqualTo("image/png");
        assertThat(forwarded.path("model").asString()).isEqualTo("fixture-vision");
        BufferedImage covered = ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(source.path("data").asString())));
        assertThat(covered.getWidth()).isEqualTo(900);
        assertThat(covered.getHeight()).isEqualTo(160);
    }

    @Test
    void leavesNoInkOfACoveredValueAndCoversNothingBesideIt() throws Exception {
        PROVIDER.reset();
        PROVIDER.respond(
                200,
                "{\"id\":\"c\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"Write to [EMAIL_1]\"}}],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}");

        HttpResponse<String> response = send(screenshot(), SHOTS_KEY);

        assertThat(response.statusCode()).isEqualTo(200);
        BufferedImage covered = received();
        SoftAssertions soft = new SoftAssertions();
        soft.assertThat(response.body()).contains("Write to jane@example.com");
        soft.assertThat(ink(covered, rectangle(2, "jane@example.com")))
                .as("email")
                .isZero();
        soft.assertThat(ink(covered, rectangle(5, "4111 1111 1111 1111")))
                .as("card")
                .isZero();
        soft.assertThat(ink(covered, rectangle(8, "+44 20 7946 0958")))
                .as("phone")
                .isZero();
        soft.assertThat(ink(covered, rectangle(1, "Doe"))).as("Doe").isPositive();
        soft.assertThat(ink(covered, rectangle(3, "Acme"))).as("Acme").isPositive();
        soft.assertThat(ink(covered, rectangle(5, "file"))).as("file").isPositive();
        soft.assertThat(ink(covered, rectangle(6, "Expires"))).as("Expires").isPositive();
        soft.assertThat(ink(covered, rectangle(8, "on"))).as("on").isPositive();
        soft.assertThat(ink(covered, rectangle(9, "after"))).as("after").isPositive();
        soft.assertAll();
    }

    @Test
    void refusesAnOrdinaryPdfWhenThePolicyRequiresInspection() throws Exception {
        PROVIDER.reset();
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(file);
        }
        String data = Base64.getEncoder().encodeToString(file.toByteArray());
        String body = """
                {"model":"qwen3","messages":[{"role":"user","content":[
                  {"type":"file","file":{"filename":"report.pdf","file_data":"data:application/pdf;base64,%s"}}]}]}""".formatted(data);

        HttpResponse<String> response = sendBody(body, SHOTS_KEY);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body())
                .contains("policy_denied", "Fennas cannot read the PDF")
                .doesNotContain(data);
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void startsWithTheReaderWarmedUp(CapturedOutput output) {
        assertThat(output.getAll()).contains("Reading attachments on");
    }

    private static BufferedImage received() throws IOException {
        Matcher matcher = Pattern.compile("data:image/png;base64,([A-Za-z0-9+/=]+)")
                .matcher(PROVIDER.received().getFirst().body());
        assertThat(matcher.find()).isTrue();
        return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(matcher.group(1))));
    }

    private static int ink(BufferedImage image, Rectangle2D area) {
        int count = 0;
        for (int y = (int) Math.floor(area.getMinY()); y < Math.ceil(area.getMaxY()); y++) {
            for (int x = (int) Math.floor(area.getMinX()); x < Math.ceil(area.getMaxX()); x++) {
                Color pixel = new Color(image.getRGB(x, y));
                if (pixel.getBlue() - pixel.getRed() > 40) {
                    count++;
                }
            }
        }
        return count;
    }

    private static Rectangle2D rectangle(int row, String part) throws IOException {
        String line = SCREEN[row];
        FontRenderContext context = new FontRenderContext(null, true, true);
        Font font = font(44f);
        double x = LEFT
                + font.getStringBounds(line.substring(0, line.indexOf(part)), context)
                        .getWidth();
        Rectangle2D ink = font.createGlyphVector(context, part).getVisualBounds();
        return new Rectangle2D.Double(x + ink.getX(), baseline(row) + ink.getY(), ink.getWidth(), ink.getHeight());
    }

    private static int baseline(int row) {
        return 90 + 70 * row;
    }

    private static String screenshot() throws IOException {
        BufferedImage image = new BufferedImage(1400, 900, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.setColor(new Color(0, 0, 160));
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        graphics.setFont(font(44f));
        for (int row = 0; row < SCREEN.length; row++) {
            graphics.drawString(SCREEN[row], LEFT, baseline(row));
        }
        graphics.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray());
    }

    private HttpResponse<String> send(String data) throws IOException, InterruptedException {
        return send(data, KEY);
    }

    private HttpResponse<String> send(String data, ApiKey key) throws IOException, InterruptedException {
        String body = "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + data
                + "\"}}]}]}";
        return sendBody(body, key);
    }

    private HttpResponse<String> sendBody(String body, ApiKey key) throws IOException, InterruptedException {
        return TestHttp.send(
                "POST",
                gatewayPort,
                "/v1/chat/completions",
                body,
                "Content-Type",
                "application/json",
                "Authorization",
                "Bearer " + key.value());
    }

    private static String image(String line) throws IOException {
        BufferedImage image = new BufferedImage(900, 160, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.setColor(Color.BLACK);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setFont(font(48f));
        graphics.drawString(line, 40, 95);
        graphics.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray());
    }

    private static Font font(float size) throws IOException {
        try (InputStream in = PDFont.class.getResourceAsStream(FONT)) {
            return Font.createFont(Font.TRUETYPE_FONT, in).deriveFont(size);
        } catch (FontFormatException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path writeConfig() {
        String config = """
                dataClasses: [public, internal, confidential]
                providers:
                  ollama: { format: openai, baseUrl: "%1$s/v1", region: local }
                  mock-claude: { format: anthropic, baseUrl: "%1$s", region: local }
                models:
                  qwen3: { provider: ollama, upstream: "qwen3:32b", price: free }
                  vision: { provider: mock-claude, upstream: "fixture-vision", price: free }
                tenants:
                  support-bot:
                    models: [qwen3]
                    dataClass: internal
                  screens:
                    models: [qwen3, vision]
                    dataClass: internal
                    policy: covering
                keys:
                  - { id: %2$s, tenant: support-bot, sha256: %3$s }
                  - { id: %4$s, tenant: screens, sha256: %5$s }
                policies:
                  default:
                    guards:
                      - type: data-class
                        regions: { public: [local], internal: [local], confidential: [local] }
                    redact:
                      email: [public, internal, confidential]
                    refuse:
                      card: [public, internal, confidential]
                      secret: [public, internal, confidential]
                  covering:
                    guards:
                      - type: data-class
                        regions: { public: [local], internal: [local], confidential: [local] }
                    features:
                      cover-images: [public, internal]
                    redact:
                      email: [public, internal, confidential]
                      card: [public, internal, confidential]
                      phone: [public, internal, confidential]
                audit: { mode: off }
                """.formatted(PROVIDER.baseUrl(), KEY.id(), KEY.sha256(), SHOTS_KEY.id(), SHOTS_KEY.sha256());
        try {
            Path file = Files.createTempFile("fennas", ".yaml");
            file.toFile().deleteOnExit();
            return Files.writeString(file, config);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
