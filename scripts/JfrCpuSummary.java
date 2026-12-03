import jdk.jfr.consumer.RecordingFile;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/** Streams a local JFR recording; avoids expanding every frame into a large JSON file. */
class JfrCpuSummary {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("recording startUtc endUtc");
        var start = Instant.parse(args[1]);
        var end = Instant.parse(args[2]);
        var inclusive = new HashMap<String, Integer>();
        var leaf = new HashMap<String, Integer>();
        var threads = new HashMap<String, Integer>();
        int samples = 0;
        try (var recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                if (!event.getEventType().getName().equals("jdk.ExecutionSample")
                        || event.getStartTime().isBefore(start) || event.getStartTime().isAfter(end)) continue;
                samples++;
                var thread = event.getThread("sampledThread");
                if (thread != null) threads.merge(thread.getJavaName(), 1, Integer::sum);
                var stack = event.getStackTrace();
                if (stack == null) continue;
                var seen = new HashSet<String>();
                boolean first = true;
                for (var frame : stack.getFrames()) {
                    var method = frame.getMethod();
                    var name = method.getType().getName() + "." + method.getName();
                    if (first) { leaf.merge(name, 1, Integer::sum); first = false; }
                    if (seen.add(name)) inclusive.merge(name, 1, Integer::sum);
                }
            }
        }
        System.out.println("Execution samples only; inclusive stacks overlap. Not a CPU-time census.");
        System.out.println("File: " + args[0] + " interval: " + start + " .. " + end + " samples: " + samples);
        print("Leaf", leaf, samples); print("Inclusive", inclusive, samples); print("Threads", threads, samples);
    }
    private static void print(String title, Map<String, Integer> counts, int samples) {
        System.out.println("\n" + title);
        counts.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed())
                .limit(35).forEach(e -> System.out.printf(Locale.ROOT, "%6d %6.2f%% %s%n",
                        e.getValue(), samples == 0 ? 0 : e.getValue() * 100.0 / samples, e.getKey()));
    }
}
