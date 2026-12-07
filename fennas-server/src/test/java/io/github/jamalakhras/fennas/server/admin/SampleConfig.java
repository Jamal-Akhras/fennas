package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.config.ConfigReader;
import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import java.util.Map;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

final class SampleConfig {

    static final String TEXT = """
            dataClasses: [public, internal, confidential]
            providers:
              local: { format: openai, baseUrl: "http://localhost:11434/v1", region: local }
              claude: { format: anthropic, baseUrl: "https://api.anthropic.com", region: us }
            models:
              small:
                provider: local
                upstream: "qwen3:8b"
                price: free
                maxOutputTokens: { default: 1024, cap: 4096 }
              big:
                provider: local
                upstream: "qwen3:32b"
                price: { input: 1, output: 2, cacheRead: 1, cacheWrite: 1 }
                maxOutputTokens: { default: 1024, cap: 4096 }
              bare:
                provider: local
                upstream: "qwen3:1b"
                price: free
              sonnet:
                provider: claude
                upstream: "claude-sonnet"
                price: { input: 3, output: 15, cacheRead: 0.3, cacheWrite: 3.75 }
            tenants:
              app:
                models: [small]
                dataClass: internal
              paid:
                models: [big]
                dataClass: internal
                budget: { limit: 50, period: monthly }
              open:
                models: [small]
                dataClass: public
                policy: loose
              research:
                models: [sonnet]
                dataClass: public
                policy: loose
            keys:
              - { id: AAAAAAAAAAAA, tenant: app, sha256: "0000000000000000000000000000000000000000000000000000000000000000" }
            policies:
              default:
                guards:
                  - { type: request-size, maxBytes: 1048576 }
                  - { type: tool-names, refuse: [run_command] }
                  - type: data-class
                    regions: { public: [local], internal: [local], confidential: [local] }
                features:
                  remote-images: [internal]
                redact:
                  email: [internal, confidential]
                refuse:
                  secret: [public, internal, confidential]
              loose:
                guards:
                  - type: data-class
                    regions: { public: [local, us], internal: [local], confidential: [local] }
            audit: { mode: off }
            """;

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private SampleConfig() {}

    static Map<String, Object> document() {
        return YAML.readValue(TEXT, new TypeReference<>() {});
    }

    static GatewayConfig read(Map<String, Object> document) {
        return ConfigReader.read(document);
    }
}
