package com.lab.l4;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import org.junit.jupiter.api.Test;

class L4LoadBalancerTest {

    @Test
    void noHealthyBackendClosesTheClientConnection() throws IOException {
        try (var server = new ServerSocket(0);
             var client = new Socket("localhost", server.getLocalPort())) {
            Socket accepted = server.accept();

            L4LoadBalancer.handle(accepted, List.of(), new RoundRobin());

            assertThat(accepted.isClosed()).isTrue();
            assertThat(client.getInputStream().read()).isEqualTo(-1);   // the client sees EOF
        }
    }

    @Test
    void clientIsClosedEvenIfTheStrategyThrows() throws IOException {
        try (var server = new ServerSocket(0);
             var client = new Socket("localhost", server.getLocalPort())) {
            Socket accepted = server.accept();
            Strategy broken = healthy -> { throw new IllegalStateException("bug in pick"); };

            assertThatThrownBy(() -> L4LoadBalancer.handle(accepted, List.of(new Backend("localhost", 1)), broken))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(accepted.isClosed()).isTrue();
        }
    }
}
