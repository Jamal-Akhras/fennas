package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.springframework.test.context.DynamicPropertyRegistry;

final class AttachmentHttpFixtures {

    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";

    private AttachmentHttpFixtures() {}

    static void server(DynamicPropertyRegistry registry, Path config) {
        registry.add("fennas.config", config::toString);
        registry.add("fennas.admin.port", TestPorts::free);
        registry.add("fennas.admin.token", () -> "a-long-enough-admin-token-for-tests-0004");
    }

    static HttpResponse<String> sendBody(int gatewayPort, String body, ApiKey key)
            throws IOException, InterruptedException {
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

    static String imageBody(String data) {
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + data
                + "\"}}]}]}";
    }

    static String image(String line) throws IOException {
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

    static Font font(float size) throws IOException {
        try (InputStream in = PDFont.class.getResourceAsStream(FONT)) {
            return Font.createFont(Font.TRUETYPE_FONT, in).deriveFont(size);
        } catch (FontFormatException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pdf() throws IOException {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(file);
        }
        return Base64.getEncoder().encodeToString(file.toByteArray());
    }

    static String pdfBody(String data) {
        return """
                {"model":"qwen3","messages":[{"role":"user","content":[
                  {"type":"file","file":{"filename":"report.pdf","file_data":"data:application/pdf;base64,%s"}}]}]}
                """.formatted(data);
    }

    static Path writeConfig(FakeProvider provider, ApiKey key, ApiKey shotsKey) {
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
                """.formatted(provider.baseUrl(), key.id(), key.sha256(), shotsKey.id(), shotsKey.sha256());
        try {
            Path file = Files.createTempFile("fennas", ".yaml");
            file.toFile().deleteOnExit();
            return Files.writeString(file, config);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
