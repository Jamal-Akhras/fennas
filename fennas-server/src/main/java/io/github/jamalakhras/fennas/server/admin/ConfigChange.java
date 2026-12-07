package io.github.jamalakhras.fennas.server.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

record ConfigChange(
        @Schema(
                requiredMode = RequiredMode.REQUIRED,
                description = "SHA-256 of the configuration now running, or on a dry run the one this change would"
                        + " produce")
        String version,

        @Schema(requiredMode = RequiredMode.REQUIRED, description = "The version the edit was made against")
        String previous,

        @Schema(
                requiredMode = RequiredMode.REQUIRED,
                description = "False when the config already said this; nothing was written")
        boolean changed,

        @Schema(
                requiredMode = RequiredMode.REQUIRED,
                description = "A unified diff of fennas.yaml as Fennas writes it, before and after. Empty when"
                        + " nothing changes. Key hashes and detector patterns and terms are shown as (hidden)")
        String diff) {}
