package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import java.nio.file.Path;

public record LoadedConfig(Path path, GatewayConfig config, String version) {

    public Path resolve(String relativePath) {
        return path.toAbsolutePath().resolveSibling(relativePath).normalize();
    }
}
