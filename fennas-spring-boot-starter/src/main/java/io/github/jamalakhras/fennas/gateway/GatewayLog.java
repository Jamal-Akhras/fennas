package io.github.jamalakhras.fennas.gateway;

import java.util.regex.Pattern;

final class GatewayLog {

    private static final Pattern CONTROLS = Pattern.compile("\\r\\n|[\\p{Cc}\\p{Zl}\\p{Zp}]");

    private GatewayLog() {}

    static String field(String value) {
        return CONTROLS.matcher(value).replaceAll(" ");
    }
}
