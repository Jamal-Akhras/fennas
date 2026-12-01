package io.github.jamalakhras.fennas.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class FennasTest {

    @Test
    void usesTheLocalGatewayWhenNoAddressIsGiven() {
        assertThat(Fennas.baseUrl(null)).isEqualTo("http://localhost:8080");
        assertThat(Fennas.baseUrl("")).isEqualTo("http://localhost:8080");
    }

    @Test
    void dropsTrailingSlashesFromTheAddress() {
        assertThat(Fennas.baseUrl("https://gate.example.com/")).isEqualTo("https://gate.example.com");
        assertThat(Fennas.baseUrl("https://gate.example.com//")).isEqualTo("https://gate.example.com");
        assertThat(Fennas.baseUrl("https://gate.example.com")).isEqualTo("https://gate.example.com");
    }

    @Test
    void returnsTheKeyItWasGiven() {
        assertThat(Fennas.apiKey("fen_abc")).isEqualTo("fen_abc");
    }

    @Test
    void refusesAMissingKeyAndSaysHowToSetOne() {
        assertThatThrownBy(() -> Fennas.apiKey(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Set FENNAS_API_KEY or pass an API key");
        assertThatThrownBy(() -> Fennas.apiKey("")).hasMessage("Set FENNAS_API_KEY or pass an API key");
    }

    @Test
    void readsWholeNumbersAndIgnoresTheRest() {
        assertThat(Fennas.number("7")).isEqualTo(7L);
        assertThat(Fennas.number("+7")).isNull();
        assertThat(Fennas.number("-7")).isNull();
        assertThat(Fennas.number("Wed, 21 Oct 2026 07:28:00 GMT")).isNull();
        assertThat(Fennas.number(null)).isNull();
    }

    @Test
    void buildsAReceiptFromWhatTheHeadersHold() {
        Receipt receipt = Receipt.of(name -> name.equals(Fennas.COST) ? List.of("0.04 USD") : List.of());

        assertThat(receipt).isEqualTo(new Receipt(null, "0.04 USD", null, null));
    }

    @Test
    void buildsARefusalWithoutAMessage() {
        Refusal refusal = Refusal.of(name -> name.equals(Fennas.ERROR) ? List.of("x") : List.of(), 400, null)
                .orElseThrow();

        assertThat(refusal).isEqualTo(new Refusal("x", "", 400, null, null));
    }
}
