package haaa.shitbotvelocity.websocket;

import haaa.shitbot.core.onebot.transport.WebSocketTransport;
import haaa.shitbot.websocket.jdk.JdkWebSocketTransportFactory;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class JdkWebSocketTransportTest {
    @Test
    public void zeroConnectionLostTimeoutDisablesTransportPingTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread accept = new Thread(() -> {
                try (Socket client = server.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    String key = null;
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        if (line.regionMatches(true, 0, "Sec-WebSocket-Key:", 0, 18)) {
                            key = line.substring(18).trim();
                        }
                    }
                    String acceptKey = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                                    .getBytes(StandardCharsets.US_ASCII)));
                    OutputStream output = client.getOutputStream();
                    output.write(("HTTP/1.1 101 Switching Protocols\r\n"
                            + "Upgrade: websocket\r\n"
                            + "Connection: Upgrade\r\n"
                            + "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                    // Keep the socket idle without answering WebSocket pings.
                    Thread.sleep(3000L);
                } catch (Exception ignored) {
                }
            }, "test-ws-server");
            accept.setDaemon(true);
            accept.start();

            CountDownLatch opened = new CountDownLatch(1);
            CountDownLatch closed = new CountDownLatch(1);
            AtomicInteger closeCode = new AtomicInteger(-1);
            WebSocketTransport transport = new JdkWebSocketTransportFactory().create(
                    URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/websocket"),
                    Collections.<String, String>emptyMap(),
                    5000,
                    0,
                    65536,
                    new WebSocketTransport.Listener() {
                        @Override public void onOpen() { opened.countDown(); }
                        @Override public void onText(String message) { }
                        @Override public void onClose(int code, String reason, boolean remote) {
                            closeCode.set(code);
                            closed.countDown();
                        }
                        @Override public void onError(Throwable error) { }
                    });
            try {
                assertTrue(transport.connectBlocking(5, TimeUnit.SECONDS));
                assertTrue(opened.await(2, TimeUnit.SECONDS));
                // Previously, 0 was clamped to 1s and aborted after 1.5s with 1006 pong timeout.
                assertFalse("Transport must not abort when connectionLostTimeoutSeconds=0",
                        closed.await(2100, TimeUnit.MILLISECONDS));
                assertTrue(transport.isOpen());
                assertEquals(-1, closeCode.get());
            } finally {
                transport.abort(1000, "done");
            }
        }
    }
}
