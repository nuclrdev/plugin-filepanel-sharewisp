package dev.nuclr.plugin.core.panel.sharewisp;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;



/**
 * The Sharewisp API (sharewisp.com/api/v1), one call per method, blocking: never on
 * the event thread. Every failure is a {@link ShareException} carrying the server's
 * error code, so callers can tell a quota from a malware refusal.
 *
 * <p>The install key goes only in {@code Authorization}, the delete token only in
 * {@code X-Delete-Token}; neither is ever logged.
 */
public final class SharewispApi {

	/** Production. A developer can point Commander elsewhere with {@code -Dnuclr.sharewisp.url=...}. */
	public static final String DEFAULT_BASE = "https://sharewisp.com";

	private static final String DELETE_TOKEN = "X-Delete-Token";
	private static final String USER_AGENT = "Nuclr Commander";
	private static final Duration CALL = Duration.ofSeconds(30);
	/** One file is at most 10 MB; a slow line still gets there. */
	private static final Duration UPLOAD = Duration.ofMinutes(5);

	/** What the server allows this install key. */
	public record Tier(String tier, long maxFileBytes, int maxFiles, int maxExpiryDays, int sharesPerDay,
			long liveBytes) {
	}

	/** One declared file of a draft. */
	public record FileDecl(String name, long size, String sha256) {
	}

	public record Draft(String id, String deleteToken, long draftDeadline) {
	}

	public record Published(String id, String url, long expiresAt) {
	}

	public record FileStatus(int slot, String name, long size, int downloads, Integer maxDownloads) {
	}

	/** {@code status} is {@code uploading}, {@code live}, {@code expired} or {@code deleting} (deleted or taken down; see {@code removalReason}). */
	public record Status(String id, String kind, String status, Long expiresAt, String removalReason,
			List<FileStatus> files) {
	}

	private record DraftRequest(String kind, List<FileDecl> files, int expiryDays, Integer maxDownloads) {
	}

	private record ErrorBody(String error, String message, Long retryAfter) {
	}

	private final URI base;
	private final HttpClient client;

	public SharewispApi() {
		this(URI.create(System.getProperty("nuclr.sharewisp.url", DEFAULT_BASE)));
	}

	public SharewispApi(URI base) {
		this.base = URI.create(base.toString().replaceAll("/+$", "") + "/");
		this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
				.followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.getDefault()).build();
	}

	/** Register (or re-register, harmlessly) an install key and learn its limits. */
	public Tier register(String installKey) throws ShareException {
		return call(request("api/v1/keys", CALL).header("Authorization", bearer(installKey))
				.POST(HttpRequest.BodyPublishers.noBody()), Tier.class);
	}

	/** Open a draft: {@code kind} is {@code files} or {@code chat}. */
	public Draft createDraft(String installKey, String kind, List<FileDecl> files, int expiryDays,
			Integer maxDownloads) throws ShareException {
		String body = Json.write(new DraftRequest(kind, files, expiryDays, maxDownloads));
		return call(request("api/v1/shares", CALL).header("Authorization", bearer(installKey))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)), Draft.class);
	}

	/** Upload one declared file from a snapshot on disk. Identical retries are accepted. */
	public void putFile(String installKey, String deleteToken, String id, int slot, Path file) throws ShareException {
		HttpRequest.BodyPublisher body;
		try {
			body = HttpRequest.BodyPublishers.ofFile(file);
		} catch (IOException e) {
			throw ShareException.local(e);
		}
		call(request("api/v1/shares/" + path(id) + "/files/" + slot, UPLOAD).header("Authorization", bearer(installKey))
				.header(DELETE_TOKEN, deleteToken).header("Content-Type", "application/octet-stream").PUT(body), Map.class);
	}

	/** Make a draft live once every file is stored. */
	public Published publish(String installKey, String deleteToken, String id) throws ShareException {
		return call(request("api/v1/shares/" + path(id) + "/publish", CALL).header("Authorization", bearer(installKey))
				.header(DELETE_TOKEN, deleteToken).POST(HttpRequest.BodyPublishers.noBody()), Published.class);
	}

	/** Downloads, expiry and state, for My shares. */
	public Status status(String deleteToken, String id) throws ShareException {
		return call(request("api/v1/shares/" + path(id), CALL).header(DELETE_TOKEN, deleteToken).GET(), Status.class);
	}

	/** Delete a share now. Deleting one that is already gone is not an error. */
	public void delete(String deleteToken, String id) throws ShareException {
		try {
			call(request("api/v1/shares/" + path(id), CALL).header(DELETE_TOKEN, deleteToken).DELETE(), null);
		} catch (ShareException e) {
			if (!e.gone()) {
				throw e;
			}
		}
	}

	private HttpRequest.Builder request(String relative, Duration timeout) {
		return HttpRequest.newBuilder(base.resolve(relative)).timeout(timeout).header("User-Agent", USER_AGENT)
				.header("Accept", "application/json");
	}

	private <T> T call(HttpRequest.Builder builder, Class<T> type) throws ShareException {
		HttpResponse<String> response;
		try {
			response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw ShareException.local(new IOException("interrupted", e));
		} catch (IOException e) {
			throw ShareException.network(e);
		}
		int code = response.statusCode();
		if (code >= 200 && code < 300) {
			if (type == null || code == 204) {
				return null;
			}
			try {
				return Json.read(response.body(), type);
			} catch (IOException e) {
				throw new ShareException(code, "bad_response", "Sharewisp sent an answer Commander cannot read.", 0);
			}
		}
		ErrorBody error = null;
		try {
			error = Json.read(response.body(), ErrorBody.class);
		} catch (IOException | RuntimeException ignored) {
			// Not ours: a proxy or load balancer page. Fall through to the status alone.
		}
		long retry = error != null && error.retryAfter() != null ? error.retryAfter()
				: response.headers().firstValueAsLong("Retry-After").orElse(0);
		throw new ShareException(code, error != null && error.error() != null ? error.error() : "http_" + code,
				error != null && error.message() != null ? error.message() : "Sharewisp answered HTTP " + code + ".",
				retry);
	}

	private static String bearer(String installKey) {
		return "Bearer " + installKey;
	}

	private static String path(String id) {
		return URLEncoder.encode(id, StandardCharsets.UTF_8);
	}
}
