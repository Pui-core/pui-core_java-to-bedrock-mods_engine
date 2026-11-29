package dev.puicore.modbridge.platform.fabric;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.geysermc.geyser.api.connection.GeyserConnection;

/** ブラウザーにプレイヤー本人のミニマップだけを配信する。 */
final class JourneyMapWeb implements AutoCloseable {
    private static final String ROOT = "/journeymap/";
    private static final Gson GSON = new Gson();

    private final URI origin;
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    // プレイヤーの接続状態と地図の採取はゲームスレッドだけで扱う。
    private final Map<UUID, Session> players = new HashMap<>();
    private final Map<String, Session> tokens = new ConcurrentHashMap<>();

    static JourneyMapWeb startConfigured() {
        String address = System.getProperty("modbridge.journeymap.web");
        if (address == null || address.isBlank()) return null;
        try {
            var web = new JourneyMapWeb(URI.create(address));
            ModBridgeFabric.LOG.info("[modbridge] JourneyMap Web minimap listening on {}", web.origin);
            return web;
        } catch (IllegalArgumentException | IOException failure) {
            ModBridgeFabric.LOG.error("[modbridge] JourneyMap Web minimap unavailable", failure);
            return null;
        }
    }

    private JourneyMapWeb(URI origin) throws IOException {
        int port = origin.getPort();
        if (!"http".equals(origin.getScheme()) || origin.getHost() == null || port < 1 || port > 65535
                || origin.getUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                || (!origin.getPath().isEmpty() && !origin.getPath().equals("/"))) {
            throw new IllegalArgumentException("Set modbridge.journeymap.web to http://host:port");
        }
        var address = new InetSocketAddress(origin.getHost(), port);
        if (address.isUnresolved() || address.getAddress().isAnyLocalAddress()) {
            throw new IllegalArgumentException("JourneyMap Web needs a specific local address");
        }
        var page = resource("index.html");
        var style = resource("map.css");
        var script = resource("map.js");
        this.origin = origin;
        server = HttpServer.create(address, 16);
        server.createContext(ROOT, exchange -> handle(exchange, page, style, script));
        server.setExecutor(executor);
        server.start();
    }

    private static byte[] resource(String name) throws IOException {
        try (var input = JourneyMapWeb.class.getResourceAsStream("/journeymap-web/" + name)) {
            if (input == null) throw new IOException("Missing JourneyMap Web resource: " + name);
            return input.readAllBytes();
        }
    }

    String open(UUID player, GeyserConnection connection) {
        revoke(player);
        var session = new Session(connection);
        players.put(player, session);
        tokens.put(session.token, session);
        // フラグメントはページの HTTP リクエストや参照元に含まれない。
        return origin.resolve(ROOT) + "#" + session.token;
    }

    boolean isOpen(UUID player, GeyserConnection connection) {
        Session session = players.get(player);
        if (session == null) return false;
        if (connection != session.connection) {
            revoke(player);
            return false;
        }
        return true;
    }

    void revoke(UUID player) {
        Session session = players.remove(player);
        if (session != null) {
            tokens.remove(session.token);
            session.body = null;
        }
    }

    void publish(UUID player, JourneyMapViews.Frame frame) {
        Session session = players.get(player);
        if (session == null) return;
        if (frame == null) {
            session.body = null;
        } else if (session.previous == null || session.body == null || !sameFrame(session.previous, frame)) {
            int[] rgb = new int[frame.colors().length];
            for (int index = 0; index < rgb.length; index++) {
                rgb[index] = JourneyMapPresentation.shadedRgb(frame.colors()[index], frame.shades()[index]);
            }
            byte[] json = GSON.toJson(new WebFrame(frame.width(), rgb,
                    // Web 側はモブの顔のアイコンを持たないので、区分の目印に直す。
                    Arrays.stream(frame.markers()).map(JourneyMapPresentation::category).toArray())).getBytes(StandardCharsets.UTF_8);
            session.body = json;
        }
        session.previous = frame;
    }

    private static boolean sameFrame(JourneyMapViews.Frame before, JourneyMapViews.Frame after) {
        return before.width() == after.width() && Arrays.equals(before.colors(), after.colors())
                && Arrays.equals(before.shades(), after.shades())
                && Arrays.equals(before.markers(), after.markers());
    }

    private void handle(HttpExchange exchange, byte[] page, byte[] style, byte[] script) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy",
                    "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; base-uri 'none'");
            if (!exchange.getRequestMethod().equals("GET")) {
                headers.set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            switch (exchange.getRequestURI().getRawPath()) {
                case ROOT -> send(exchange, "text/html; charset=utf-8", page);
                case ROOT + "map.css" -> send(exchange, "text/css; charset=utf-8", style);
                case ROOT + "map.js" -> send(exchange, "text/javascript; charset=utf-8", script);
                case ROOT + "frame" -> sendFrame(exchange);
                default -> exchange.sendResponseHeaders(404, -1);
            }
        }
    }

    private void sendFrame(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        Session session = authorization != null && authorization.startsWith("Bearer ")
                ? tokens.get(authorization.substring(7)) : null;
        if (session == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        byte[] body = session.body;
        if (body == null) {
            exchange.sendResponseHeaders(204, -1);
        } else {
            send(exchange, "application/json; charset=utf-8", body);
        }
    }

    private static void send(HttpExchange exchange, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
        players.clear();
        tokens.clear();
    }

    private static final class Session {
        private final String token = UUID.randomUUID().toString();
        private final GeyserConnection connection;
        private JourneyMapViews.Frame previous;
        private volatile byte[] body;

        private Session(GeyserConnection connection) {
            this.connection = connection;
        }
    }

    private record WebFrame(int width, int[] terrain, int[] markers) {}
}
