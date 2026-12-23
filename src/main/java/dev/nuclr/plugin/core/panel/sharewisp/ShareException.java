package dev.nuclr.plugin.core.panel.sharewisp;

import java.io.IOException;

/**
 * A share call that failed: an answer from Sharewisp ({@link #status} and the server's
 * {@link #code}, e.g. {@code quota}, {@code malware}, {@code rate_limited}), or a local or
 * network failure ({@code status} 0).
 */
public final class ShareException extends Exception {

	private static final long serialVersionUID = 1L;

	private final int status;
	private final String code;
	private final long retryAfterSeconds;

	public ShareException(int status, String code, String message, long retryAfterSeconds) {
		super(message);
		this.status = status;
		this.code = code;
		this.retryAfterSeconds = retryAfterSeconds;
	}

	static ShareException network(IOException e) {
		ShareException x = new ShareException(0, "network", "Could not reach Sharewisp: " + e.getMessage(), 0);
		x.initCause(e);
		return x;
	}

	static ShareException local(IOException e) {
		ShareException x = new ShareException(0, "local", e.getMessage(), 0);
		x.initCause(e);
		return x;
	}

	/** HTTP status, or 0 when nothing came back. */
	public int status() {
		return status;
	}

	/** The server's error code, or {@code network} / {@code local}. */
	public String code() {
		return code;
	}

	/** Seconds to wait before trying again, or 0. */
	public long retryAfterSeconds() {
		return retryAfterSeconds;
	}

	/** The share no longer exists (deleted, expired or taken down). */
	public boolean gone() {
		return status == 404 || status == 410;
	}

	/** Worth trying the same call again later: the network, a busy server, a rate limit. */
	public boolean transientFailure() {
		return status == 0 && "network".equals(code) || status == 429 && "rate_limited".equals(code)
				|| status == 502 || status == 503 || status == 504;
	}
}
