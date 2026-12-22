package aoc.server;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Plays a whole match without a window: the real lobby service, the real match server and three
 * players in three languages, each in its own process with the real loader as agent, so both sides run
 * the code players run. See {@link MatchChecks} for what they do. Run it with
 * {@code tools/test-multiplayer.sh}, which prepares the folder this starts in.
 *
 * <pre>
 * tools/test-multiplayer.sh                      own lobby service on this machine
 * tools/test-multiplayer.sh --unpatched          same, without our repairs: must FAIL
 * tools/test-multiplayer.sh --server https://... on a running central server, through its tunnel
 * </pre>
 */
public final class MatchTest {
    private static int API = 54700;
    private static final String SCENARIO = "scenarios/Napoleonic Wars 1812/";
    private static final List<Process> processes = new ArrayList<>();
    private static final Map<String, String> results = new LinkedHashMap<>();
    private static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static String jvm, gameJar;
    private static boolean unpatched;

    private record Role(String name, String language, boolean tunnel) {}

    public static void main(String[] args) throws Exception {
        String remote = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--unpatched")) {
                unpatched = true;
                API = 54710; // may run next to the normal test
            }
            else if (args[i].equals("--server") && i + 1 < args.length) remote = args[++i].replaceAll("/+$", "");
            else throw new IllegalArgumentException("Unknown option " + args[i]);
        }
        jvm = new File(System.getProperty("java.home"), "bin/java").getPath();
        gameJar = new File(".").getCanonicalFile().listFiles((d, n) -> n.startsWith("desktop-") && n.endsWith(".jar"))[0].getName();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (Process p : processes) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        }));
        System.exit(run(remote) ? 0 : 1);
    }

    private static boolean run(String remote) throws Exception {
        String api = remote != null ? remote : "http://127.0.0.1:" + API;
        if (remote == null) {
            Files.writeString(new File("lobby-service.properties").toPath(), "server_name=match test\nport=" + API + "\npool_first_port=" + (API + 1)
                    + "\npool_size=1\nscenarios=" + SCENARIO + "\ncreate_cooldown_seconds=0\nmemory_per_match=900m\n");
            start("service", List.of("-cp", "aoc-server.jar" + File.pathSeparator + gameJar, "aoc.server.LobbyService"));
        }
        JsonValue info = null;
        for (long end = System.currentTimeMillis() + 20_000; info == null && System.currentTimeMillis() < end; ) {
            try {
                info = call(HttpRequest.newBuilder(URI.create(api + "/api/info")).GET());
            } catch (java.io.IOException e) {
                Thread.sleep(300);
            }
        }
        if (info == null) return fail("the lobby service did not answer");

        List<Role> roles = List.of(new Role("attacker", "EN", remote != null), new Role("defender", "DE", true), new Role("switcher", "RU", remote != null));
        // As the attacker's MULTIPLAYER window does; an unpatched loader did not send its language.
        String body = "{\"name\":\"zz match test\",\"scenario\":\"" + SCENARIO + "\",\"needed\":" + roles.size() + ",\"host\":\"attacker\""
                + (unpatched ? "" : ",\"language\":\"EN\"") + "}";
        JsonValue lobby = call(HttpRequest.newBuilder(URI.create(api + "/api/lobbies")).POST(HttpRequest.BodyPublishers.ofString(body)));
        if (lobby.get("port") == null) return fail("no lobby: " + lobby);
        int port = lobby.getInt("port");
        DedicatedServer.log("Lobby " + lobby.getString("id") + " on port " + port + " of " + api);
        Thread.sleep(4000); // the time the loader waits after creating one

        Map<Role, Process> players = new LinkedHashMap<>();
        int relayPort = 0;
        for (Role r : roles) {
            int p = port;
            if (r.tunnel()) {
                String ws = api.replaceFirst("^http", "ws") + "/ws/" + port;
                File log = new File("logs/relay-" + r.name() + ".log");
                start("relay-" + r.name(), List.of("-cp", "app/aoc-loader.jar" + File.pathSeparator + gameJar, "aoc.api.internal.TunnelRelay", ws));
                p = relayPort(log);
                if (p == 0) return fail("the tunnel relay did not start, see " + log);
            }
            players.put(r, start(r.name(), List.of("-Xmx900m", "-javaagent:app/aoc-loader.jar", "-Daoc.port=" + p, "-Daoc.checks=" + r.name(),
                    "-Daoc.language=" + r.language(), "-cp", "aoc-server.jar" + File.pathSeparator + gameJar, "aoc.server.TestPlayer", "127.0.0.1", r.name(), "300")));
            Thread.sleep(500);
        }
        long end = System.currentTimeMillis() + 240_000;
        for (Map.Entry<Role, Process> e : players.entrySet()) {
            boolean done = e.getValue().waitFor(Math.max(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            results.put(e.getKey().name() + " (" + e.getKey().language() + (e.getKey().tunnel() ? ", through the tunnel relay)" : ")"),
                    done && e.getValue().exitValue() == 0 ? "ok" : done ? "FAILED" : "FAILED (did not finish)");
            for (String line : lines("logs/" + e.getKey().name() + ".log")) {
                if (line.contains("CHECK ") || line.contains("unknown here") && results.size() < 2) System.out.println("  " + e.getKey().name() + " " + line.replaceFirst("^\\[server [^]]*] ", ""));
            }
        }
        if (remote == null) serverLog(new File("logs/lobby-" + lobby.getString("id") + ".log"));
        System.out.println();
        results.forEach((k, v) -> System.out.println((v.startsWith("ok") ? "ok      " : "FAILED  ") + k + (v.length() > 6 ? ": " + v.replaceFirst("^(ok|FAILED) ?", "") : "")));
        boolean pass = results.values().stream().allMatch(v -> v.startsWith("ok"));
        System.out.println("MATCH TEST: " + (pass ? "PASS" : "FAIL") + "  (logs in " + new File("logs").getCanonicalPath() + ")");
        return pass;
    }

    /** What only the server can tell: whether it accepted and finished the actions. */
    private static void serverLog(File log) throws Exception {
        List<String> all = lines(log.getPath());
        long attacks = all.stream().filter(l -> l.contains("ClickAttack(player=")).count();
        long refused = all.stream().filter(l -> l.contains("SECURITY:")).count();
        List<String> errors = all.stream().filter(l -> l.contains("Error executing") || l.contains("Exception") || l.contains("Dropping connection")).toList();
        results.put("server ran the strong attacks", (attacks >= 10 ? "ok" : "FAILED") + " (" + attacks + " of 10)");
        results.put("server refused nothing", (refused == 0 ? "ok" : "FAILED") + " (" + refused + " actions refused)");
        results.put("peace request handled", all.stream().anyMatch(l -> l.contains("RequestPeace(")) ? "ok" : "FAILED");
        results.put("no errors on the server", errors.isEmpty() ? "ok" : "FAILED (" + errors.size() + ", first: " + errors.get(0) + ")");
    }

    private static boolean fail(String why) {
        System.out.println("MATCH TEST: FAIL - " + why);
        return false;
    }

    private static int relayPort(File log) throws Exception {
        for (int i = 0; i < 50; i++) {
            for (String l : lines(log.getPath())) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("listening on 127\\.0\\.0\\.1:(\\d+)").matcher(l);
                if (m.find()) return Integer.parseInt(m.group(1));
            }
            Thread.sleep(200);
        }
        return 0;
    }

    private static List<String> lines(String file) throws Exception {
        File f = new File(file);
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).lines().toList() : List.of();
    }

    private static Process start(String name, List<String> args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(jvm, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
        if (unpatched) cmd.add("-Daoc.netpatches=false");
        cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(new File("logs/" + name + ".log")).start();
        processes.add(p);
        return p;
    }

    private static JsonValue call(HttpRequest.Builder r) throws Exception {
        return new JsonReader().parse(http.send(r.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString()).body());
    }
}
