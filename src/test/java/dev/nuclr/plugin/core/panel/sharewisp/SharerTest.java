package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.nuclr.plugin.core.panel.sharewisp.FakeSettings;

/** The whole share flow against a small fake of the Sharewisp API. */
class SharerTest {

	private HttpServer server;
	private final List<String> calls = new CopyOnWriteArrayList<>();
	private final Map<Integer, byte[]> stored = new ConcurrentHashMap<>();
	private final Map<String, String> lastHeaders = new ConcurrentHashMap<>();
	/** Answers queued per call ("PUT", "POST /shares"...): status + JSON body; empty means success. */
	private final Map<String, List<String[]>> failures = new ConcurrentHashMap<>();
	private final AtomicInteger registered = new AtomicInteger();
	private boolean keyKnown = true;

	private MemoryStore store;
	private MyShares myShares;
	private Sharer sharer;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
		store = new MemoryStore();
		myShares = new MyShares(new FakeSettings());
		var api = new SharewispApi(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
		sharer = new Sharer(api, new ShareSecrets(store), myShares, Clock.systemUTC(), millis -> {
		});
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private void handle(HttpExchange x) throws IOException {
		String method = x.getRequestMethod();
		String path = x.getRequestURI().getPath();
		byte[] body = x.getRequestBody().readAllBytes();
		String call = method + " " + path;
		calls.add(call);
		x.getRequestHeaders().forEach((k, v) -> lastHeaders.put(k.toLowerCase(), v.get(0)));
		String kind = method.equals("PUT") ? "PUT" : call;
		var queued = failures.get(kind);
		if (queued != null && !queued.isEmpty()) {
			String[] f = queued.remove(0);
			reply(x, Integer.parseInt(f[0]), f[1]);
			return;
		}
		switch (call) {
			case "POST /api/v1/keys" -> {
				registered.incrementAndGet();
				keyKnown = true;
				reply(x, 200, "{\"tier\":\"normal\",\"maxFileBytes\":10485760,\"maxFiles\":20,\"maxExpiryDays\":30,"
						+ "\"sharesPerDay\":50,\"liveBytes\":1}");
			}
			case "POST /api/v1/shares" -> {
				if (!keyKnown) {
					reply(x, 401, "{\"error\":\"unknown_key\",\"message\":\"Install key is not registered.\"}");
				} else {
					reply(x, 201, "{\"id\":\"S1\",\"deleteToken\":\"DT\",\"draftDeadline\":1}");
				}
			}
			case "POST /api/v1/shares/S1/publish" ->
				reply(x, 200, "{\"id\":\"S1\",\"url\":\"https://sharewisp.com/s/S1\",\"expiresAt\":99}");
			case "DELETE /api/v1/shares/S1" -> reply(x, 204, null);
			default -> {
				if (method.equals("PUT") && path.startsWith("/api/v1/shares/S1/files/")) {
					stored.put(Integer.parseInt(path.substring(path.lastIndexOf('/') + 1)), body);
					reply(x, 200, "{\"state\":\"stored\"}");
				} else {
					reply(x, 404, "{\"error\":\"not_found\",\"message\":\"no\"}");
				}
			}
		}
	}

	private static void reply(HttpExchange x, int status, String json) throws IOException {
		if (json == null) {
			x.sendResponseHeaders(status, -1);
			x.close();
			return;
		}
		byte[] b = json.getBytes(StandardCharsets.UTF_8);
		x.getResponseHeaders().set("Content-Type", "application/json");
		x.sendResponseHeaders(status, b.length);
		x.getResponseBody().write(b);
		x.close();
	}

	private void fail(String kind, int status, String json) {
		failures.computeIfAbsent(kind, k -> new CopyOnWriteArrayList<>()).add(new String[] { String.valueOf(status), json });
	}

	private static Snapshot snapshot(String... namesAndContents) throws IOException {
		var sources = new java.util.ArrayList<Snapshot.Source>();
		for (int i = 0; i < namesAndContents.length; i += 2) {
			byte[] bytes = namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8);
			sources.add(new Snapshot.Source(namesAndContents[i], () -> new ByteArrayInputStream(bytes)));
		}
		return Snapshot.take(sources, 100, null);
	}

	@Test
	void sharesEveryFileAndRemembersTheShare() throws Exception {
		assertEquals(20, sharer.limits().maxFiles());
		try (var snap = snapshot("a.txt", "hello", "b.txt", "world")) {
			var progress = new CopyOnWriteArrayList<Integer>();
			var result = sharer.share(snap, 7, null, new AtomicBoolean(), (done, total) -> progress.add(done));
			assertEquals("https://sharewisp.com/s/S1", result.url());
			assertEquals(List.of(1, 2), progress);
		}
		assertArrayEquals("hello".getBytes(), stored.get(0));
		assertArrayEquals("world".getBytes(), stored.get(1));
		assertEquals("DT", lastHeaders.get("x-delete-token"));
		assertTrue(lastHeaders.get("authorization").startsWith("Bearer "));
		assertEquals("DT", store.values.get(ShareSecrets.TOKEN_PREFIX + "S1"));
		var entry = myShares.find("S1").orElseThrow();
		assertEquals("a.txt", entry.title());
		assertEquals(2, entry.files());
		assertEquals(10, entry.bytes());
		assertEquals(99, entry.expiresAt());
	}

	@Test
	void theInstallKeyIsMadeOnceAndKept() throws Exception {
		sharer.limits();
		String key = store.values.get(ShareSecrets.INSTALL_KEY);
		sharer.limits();
		assertEquals(key, store.values.get(ShareSecrets.INSTALL_KEY));
		assertEquals(43, key.length()); // 32 bytes, base64url without padding
	}

	@Test
	void aDroppedUploadIsTriedAgain() throws Exception {
		fail("PUT", 503, "{\"error\":\"unavailable\",\"message\":\"busy\"}");
		try (var snap = snapshot("a.txt", "hello")) {
			sharer.share(snap, 1, 10, null, null);
		}
		assertEquals(2, calls.stream().filter(c -> c.startsWith("PUT")).count());
		assertTrue(myShares.find("S1").isPresent());
	}

	@Test
	void aRefusedFileDeletesTheDraftAndLeavesNothingBehind() throws Exception {
		fail("PUT", 422, "{\"error\":\"malware\",\"message\":\"Malware found\"}");
		try (var snap = snapshot("a.txt", "hello")) {
			var e = assertThrows(ShareException.class, () -> sharer.share(snap, 1, null, null, null));
			assertEquals("malware", e.code());
			assertEquals("Malware found", e.getMessage());
		}
		assertTrue(calls.contains("DELETE /api/v1/shares/S1"));
		assertFalse(store.values.containsKey(ShareSecrets.TOKEN_PREFIX + "S1"));
		assertTrue(myShares.entries().isEmpty());
	}

	@Test
	void anUnknownKeyIsRegisteredAndTheDraftTriedOnceMore() throws Exception {
		keyKnown = false;
		try (var snap = snapshot("a.txt", "hello")) {
			sharer.share(snap, 1, null, null, null);
		}
		assertEquals(1, registered.get());
	}

	@Test
	void cancellingDeletesTheDraft() throws Exception {
		var cancelled = new AtomicBoolean();
		try (var snap = snapshot("a.txt", "hello", "b.txt", "world")) {
			var e = assertThrows(ShareException.class,
					() -> sharer.share(snap, 1, null, cancelled, (done, total) -> cancelled.set(true)));
			assertEquals("cancelled", e.code());
		}
		assertEquals(1, calls.stream().filter(c -> c.startsWith("PUT")).count());
		assertTrue(calls.contains("DELETE /api/v1/shares/S1"));
		assertTrue(myShares.entries().isEmpty());
	}

	@Test
	void deleteRemovesAndForgets() throws Exception {
		try (var snap = snapshot("a.txt", "hello")) {
			sharer.share(snap, 1, null, null, null);
		}
		sharer.delete("S1");
		assertTrue(calls.contains("DELETE /api/v1/shares/S1"));
		assertTrue(myShares.entries().isEmpty());
		assertFalse(store.values.containsKey(ShareSecrets.TOKEN_PREFIX + "S1"));
	}

	@Test
	void snapshotSkipsWhatCannotGoAndCleansUp() throws Exception {
		Path dir;
		try (var snap = Snapshot.take(List.of(
				new Snapshot.Source("big.bin", () -> new ByteArrayInputStream(new byte[101])),
				new Snapshot.Source("empty.txt", () -> new ByteArrayInputStream(new byte[0])),
				new Snapshot.Source("gone.txt", () -> {
					throw new IOException("no such file");
				}),
				new Snapshot.Source(".env", () -> new ByteArrayInputStream("PASSWORD=abcdefgh".getBytes()))), 100, null)) {
			assertEquals(List.of(".env"), snap.items().stream().map(Snapshot.Item::name).toList());
			assertEquals(List.of(Snapshot.Reason.TOO_LARGE, Snapshot.Reason.EMPTY, Snapshot.Reason.UNREADABLE),
					snap.skipped().stream().map(Snapshot.Skipped::reason).toList());
			assertEquals("d2a84f4b8b650937ec8f73cd8be2c74add5a911ba64df27458ed8229da804a26".length(),
					snap.items().get(0).sha256().length());
			dir = snap.items().get(0).file().getParent();
		}
		assertFalse(java.nio.file.Files.exists(dir));
	}
}
