package io.github.jamalakhras.tollgate.server.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.jamalakhras.tollgate.testsupport.TestPorts;
import java.io.IOException;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.http.HttpResponse;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class ServerPortsTest {

    private static final int ADMIN_PORT = TestPorts.free();
    private static final String ADMIN_TOKEN = "a-long-enough-admin-token-for-tests-0002";

    @LocalServerPort
    private int gatewayPort;

    @LocalManagementPort
    private int metricsPort;

    @DynamicPropertySource
    static void adminPort(DynamicPropertyRegistry registry) {
        registry.add("tollgate.admin.port", () -> ADMIN_PORT);
        registry.add("tollgate.admin.token", () -> ADMIN_TOKEN);
    }

    @Test
    void servesTheAdminApiOnTheAdminPort() throws Exception {
        HttpResponse<String> response = get(ADMIN_PORT, "/admin/v1/info", "Authorization", "Bearer " + ADMIN_TOKEN);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"service\":\"tollgate\"");
        assertThat(get(ADMIN_PORT, "/v3/api-docs/admin").statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/admin/v1/info",
                "/%61dmin/v1/info",
                "/admin;x=1/v1/info",
                "/./admin/v1/info",
                "/v3/api-docs",
                "/v3/api-docs.yaml",
                "/v3/api-docs/admin.yaml"
            })
    void hidesAdminRoutesOnTheGatewayPort(String path) throws Exception {
        assertThat(get(gatewayPort, path).statusCode()).isIn(400, 404);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/console/",
                "/%63onsole/",
                "/console%2F",
                "/admin/../console/",
                "/./console/",
                "/console/../admin/v1/info",
                "/%2e/console/"
            })
    void hidesTheConsoleOnTheGatewayPort(String path) throws Exception {
        assertThat(get(gatewayPort, path).statusCode()).isIn(400, 404);
    }

    @Test
    void servesTheConsoleOnTheAdminPortWhenAnEncodedPathNamesIt() throws Exception {
        assertThat(get(ADMIN_PORT, "/%63onsole/").statusCode())
                .isEqualTo(get(ADMIN_PORT, "/console/").statusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/../console/", "/./console/", "/console/../console/"})
    void neverRoutesTheConsoleWrongOnTheAdminPortWhenDotSegmentsNameIt(String path) throws Exception {
        assertThat(get(ADMIN_PORT, path).statusCode())
                .isIn(get(ADMIN_PORT, "/console/").statusCode(), 400, 404);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/console/../v1/chat/completions",
                "/admin/../v1/chat/completions",
                "/./v1/chat/completions",
                "/%76%31/chat/completions"
            })
    void hidesGatewayRoutesOnTheAdminPortHoweverThePathIsWritten(String path) throws Exception {
        assertThat(get(ADMIN_PORT, path).statusCode()).isIn(400, 404);
    }

    @Test
    void asksForTheAdminTokenOnTheAdminPort() throws Exception {
        assertThat(get(ADMIN_PORT, "/admin/v1/info").statusCode()).isEqualTo(401);
        assertThat(get(ADMIN_PORT, "/admin/v1/info", "Authorization", "Bearer wrong")
                        .statusCode())
                .isEqualTo(401);
    }

    @Test
    void hidesGatewayRoutesOnTheAdminPort() throws Exception {
        assertThat(get(ADMIN_PORT, "/v1/chat/completions").statusCode()).isEqualTo(404);
    }

    @Test
    void keepsBothPortsOffOtherNetworkInterfaces() throws Exception {
        Optional<InetAddress> address = nonLoopbackAddress();
        assumeTrue(address.isPresent(), "no non-loopback IPv4 interface on this machine");

        connect(InetAddress.getLoopbackAddress(), gatewayPort);
        assertThatThrownBy(() -> connect(address.get(), gatewayPort))
                .isInstanceOfAny(ConnectException.class, SocketTimeoutException.class);
        assertThatThrownBy(() -> connect(address.get(), ADMIN_PORT))
                .isInstanceOfAny(ConnectException.class, SocketTimeoutException.class);
    }

    @Test
    void answersOnTheMetricsPortOnlyOnLoopbackByDefault() throws Exception {
        Optional<InetAddress> address = nonLoopbackAddress();
        assumeTrue(address.isPresent(), "no non-loopback IPv4 interface on this machine");

        connect(InetAddress.getLoopbackAddress(), metricsPort);
        assertThatThrownBy(() -> connect(address.get(), metricsPort))
                .isInstanceOfAny(ConnectException.class, SocketTimeoutException.class);
    }

    private static void connect(InetAddress address, int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), 2_000);
        }
    }

    private static Optional<InetAddress> nonLoopbackAddress() throws SocketException {
        return NetworkInterface.networkInterfaces()
                .flatMap(NetworkInterface::inetAddresses)
                .filter(address -> address instanceof Inet4Address)
                .filter(address -> !address.isLoopbackAddress() && !address.isLinkLocalAddress())
                .findFirst();
    }

    private static HttpResponse<String> get(int port, String path, String... headers)
            throws IOException, InterruptedException {
        return TestHttp.get(port, path, headers);
    }
}
