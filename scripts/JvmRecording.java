import java.io.ByteArrayOutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Temporary, same-user JFR control for Linux JRE images without jcmd.
 * Uses HotSpot's local attach protocol; only recording commands are permitted.
 * Compile on the host, copy the class into the target Pod's /tmp, then remove it.
 */
public class JvmRecording {
    public static void main(String[] args) throws Exception {
        if (!Files.readString(Path.of("/proc/1/comm")).trim().equals("java"))
            throw new IllegalStateException("Expected Java as the container's PID 1");
        String command = switch (args.length == 1 ? args[0] : "") {
            case "start" -> "JFR.start name=ecommerce-cpu settings=profile duration=5m "
                    + "filename=/tmp/ecommerce-cpu.jfr maxsize=32m "
                    + "jdk.InitialEnvironmentVariable#enabled=false "
                    + "jdk.InitialSystemProperty#enabled=false "
                    + "jdk.InitialSecurityProperty#enabled=false";
            case "dump" -> "JFR.dump name=ecommerce-cpu filename=/tmp/ecommerce-cpu.jfr";
            case "stop" -> "JFR.stop name=ecommerce-cpu";
            default -> throw new IllegalArgumentException("Use start, dump or stop");
        };
        Path socket = Path.of("/tmp/.java_pid1");
        Path marker = Path.of("/tmp/.attach_pid1");
        boolean created = false;
        try {
            if (!Files.exists(socket)) {
                if (!Files.exists(marker)) { Files.createFile(marker); created = true; }
                if (new ProcessBuilder("kill", "-QUIT", "1").inheritIO().start().waitFor() != 0)
                    throw new IllegalStateException("Cannot initialize local attach listener");
                long deadline = System.nanoTime() + 10_000_000_000L;
                while (!Files.exists(socket) && System.nanoTime() < deadline) Thread.sleep(50);
                if (!Files.exists(socket)) throw new IllegalStateException("Attach listener unavailable");
            }
            try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                channel.configureBlocking(false);
                channel.connect(UnixDomainSocketAddress.of(socket));
                long deadline = System.nanoTime() + 15_000_000_000L;
                while (!channel.finishConnect()) { checkDeadline(deadline); Thread.sleep(10); }
                var request = ByteBuffer.wrap(("1\0jcmd\0" + command + "\0\0\0")
                        .getBytes(StandardCharsets.UTF_8));
                while (request.hasRemaining()) { channel.write(request); checkDeadline(deadline); }
                var output = new ByteArrayOutputStream();
                var buffer = ByteBuffer.allocate(4096);
                while (true) {
                    int read = channel.read(buffer);
                    if (read < 0) break;
                    if (read > 0) {
                        buffer.flip(); output.write(buffer.array(), 0, buffer.remaining()); buffer.clear();
                        if (output.size() > 65536) throw new IllegalStateException("Unexpected attach response size");
                    } else Thread.sleep(10);
                    checkDeadline(deadline);
                }
                String response = output.toString(StandardCharsets.UTF_8);
                System.out.print(response);
                if (!response.startsWith("0\n") || response.contains("Unknown argument")
                        || response.contains("Could not") || response.contains("Could not find"))
                    throw new IllegalStateException("Recording command did not succeed");
            }
        } finally { if (created) Files.deleteIfExists(marker); }
    }
    private static void checkDeadline(long deadline) {
        if (System.nanoTime() > deadline) throw new IllegalStateException("Attach command timed out");
    }
}
