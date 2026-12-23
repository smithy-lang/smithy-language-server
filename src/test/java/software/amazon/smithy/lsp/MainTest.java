package software.amazon.smithy.lsp;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

public class MainTest {
    private static final String DID_OPEN = """
            {"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{
            "uri":"%s","languageId":"smithy","version":1,
            "text":"$version: \\"2\\"\\nnamespace com.foo\\n"}}}"""
            .formatted(Path.of(System.getProperty("java.io.tmpdir"), "main-test.smithy").toUri());

    static Stream<Arguments> messageSequences() {
        long livePid = ProcessHandle.current().pid();
        return Stream.of(
                Arguments.of("no traffic", List.of(), 1),
                Arguments.of("null processId", List.of(initialize("null"), initialized(), DID_OPEN), 1),
                Arguments.of("live processId", List.of(initialize(String.valueOf(livePid)), initialized(), DID_OPEN), 1),
                Arguments.of("shutdown", List.of(initialize("null"), initialized(), DID_OPEN, shutdown()), 0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messageSequences")
    public void exitsWhenStdinCloses(String name, List<String> messages, int exitCode) throws Exception {
        Process process = startMain(ProcessBuilder.Redirect.PIPE);
        try {
            try (OutputStream stdin = process.getOutputStream()) {
                writeMessages(stdin, messages);
                if (!messages.isEmpty()) {
                    assertInitializeResponse(process.getInputStream());
                }
                if (messages.contains(shutdown())) {
                    readResponse(process.getInputStream(), 2);
                }
            }

            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "server did not exit after stdin closed");
            assertEquals(exitCode, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messageSequences")
    public void exitsWhenSocketCloses(String name, List<String> messages, int exitCode) throws Exception {
        // Main connects to "localhost", so listen on the same address.
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getByName("localhost"))) {
            serverSocket.setSoTimeout(20_000);
            Process process = startMain("--port", String.valueOf(serverSocket.getLocalPort()));
            try {
                try (Socket socket = serverSocket.accept()) {
                    writeMessages(socket.getOutputStream(), messages);
                    if (!messages.isEmpty()) {
                        assertInitializeResponse(socket.getInputStream());
                    }
                    if (messages.contains(shutdown())) {
                        // Closing a socket with unread data resets the connection, and on
                        // Windows the server then loses messages it hasn't read yet.
                        readResponse(socket.getInputStream(), 2);
                    }
                }

                assertTrue(process.waitFor(20, TimeUnit.SECONDS), "server did not exit after socket closed");
                assertEquals(exitCode, process.exitValue());
            } finally {
                process.destroyForcibly();
            }
        }
    }

    @Test
    public void sendsDiagnosticsBeforeExitingWhenStdinCloses() throws Exception {
        Process process = startMain(ProcessBuilder.Redirect.PIPE);
        try {
            try (OutputStream stdin = process.getOutputStream()) {
                writeMessages(stdin, List.of(initialize("null"), initialized(), DID_OPEN));
            }

            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "server did not exit after stdin closed");
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(stdout, containsString("\"method\":\"textDocument/publishDiagnostics\""));
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    public void exitsWithZeroAfterShutdown() throws Exception {
        assertEquals(0, exitCodeAfter(initialize("null"), initialized(), shutdown(), exit()));
    }

    @Test
    public void exitsWithOneWithoutShutdown() throws Exception {
        assertEquals(1, exitCodeAfter(initialize("null"), initialized(), exit()));
    }

    @Test
    public void exitsWithOneWhenListenerFails(@TempDir Path root) throws Exception {
        // Loading this project during initialize runs out of a 64 MB heap, and the
        // OutOfMemoryError stops the message listener.
        Files.writeString(root.resolve("smithy-build.json"), """
                {"version": "1.0", "sources": ["model"]}""");
        Files.createDirectory(root.resolve("model"));
        StringBuilder model = new StringBuilder("$version: \"2\"\nnamespace com.example\n");
        for (int i = 0; i < 40_000; i++) {
            model.append("structure S").append(i).append(" { a: String, b: Integer, c: String }\n");
        }
        Files.writeString(root.resolve("model/big.smithy"), model);
        String initialize = """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"processId":null,
                "workspaceFolders":[{"uri":"%s","name":"root"}],"capabilities":{}}}"""
                .formatted(root.toUri());

        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path stderr = root.resolve("stderr.txt");
        Process process = new ProcessBuilder(java.toString(), "-Xmx64m",
                "-cp", System.getProperty("java.class.path"), Main.class.getName())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(stderr.toFile())
                .start();
        // Keep stdin open until the server exits, so the listener failure ends it and not EOF.
        try (OutputStream stdin = process.getOutputStream()) {
            writeMessages(stdin, List.of(initialize));
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "server did not exit after the listener failed");
            assertEquals(1, process.exitValue());
            assertThat(Files.readString(stderr), containsString("java.lang.OutOfMemoryError"));
        } finally {
            process.destroyForcibly();
        }
    }

    private static int exitCodeAfter(String... messages) throws Exception {
        Process process = startMain();
        // Keep stdin open until the server exits, so the exit notification ends it and not EOF.
        try (OutputStream stdin = process.getOutputStream()) {
            writeMessages(stdin, List.of(messages));
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "server did not exit after the exit notification");
            return process.exitValue();
        } finally {
            process.destroyForcibly();
        }
    }

    private static Process startMain(String... args) throws IOException {
        return startMain(ProcessBuilder.Redirect.DISCARD, args);
    }

    private static Process startMain(ProcessBuilder.Redirect output, String... args) throws IOException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>(List.of(
                java.toString(), "-cp", System.getProperty("java.class.path"), Main.class.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command)
                .redirectOutput(output)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private static void assertInitializeResponse(InputStream in) {
        assertThat(readResponse(in, 1), containsString("\"result\":{\"capabilities\":"));
    }

    private static String readResponse(InputStream in, int id) {
        return assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (true) {
                String message = readMessage(in);
                if (message.contains("\"id\":" + id + ",")) {
                    return message;
                }
            }
        });
    }

    private static String readMessage(InputStream in) throws IOException {
        int contentLength = -1;
        String line;
        while (!(line = readHeaderLine(in)).isEmpty()) {
            if (line.startsWith("Content-Length: ")) {
                contentLength = Integer.parseInt(line.substring("Content-Length: ".length()));
            }
        }
        return new String(in.readNBytes(contentLength), StandardCharsets.UTF_8);
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c == -1) {
                throw new EOFException("stream closed before the expected response");
            }
            if (c != '\r') {
                line.append((char) c);
            }
        }
        return line.toString();
    }

    private static void writeMessages(OutputStream out, List<String> messages) throws IOException {
        for (String message : messages) {
            byte[] content = message.getBytes(StandardCharsets.UTF_8);
            String header = "Content-Length: " + content.length + "\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.US_ASCII));
            out.write(content);
        }
        out.flush();
    }

    private static String initialize(String processId) {
        return """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"processId":%s,"capabilities":{}}}"""
                .formatted(processId);
    }

    private static String initialized() {
        return """
                {"jsonrpc":"2.0","method":"initialized","params":{}}""";
    }

    private static String shutdown() {
        return """
                {"jsonrpc":"2.0","id":2,"method":"shutdown"}""";
    }

    private static String exit() {
        return """
                {"jsonrpc":"2.0","method":"exit"}""";
    }
}
