package dev.nuclr.plugin.core.panel.sharewisp;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

import dev.nuclr.platform.NuclrCredentialException;
import dev.nuclr.platform.NuclrCredentialStore;
import lombok.extern.slf4j.Slf4j;

/**
 * The two secrets sharing needs, in the OS credential store: this install's anonymous
 * key (made on the first share) and each share's delete token. A delete token is
 * what makes a share "mine": lose it and the share can only expire.
 *
 * <p>Every call may block or make the OS ask to unlock the store: never on the event
 * thread. Nothing here caches or logs a value.
 */
@Slf4j
public final class ShareSecrets {

	static final String INSTALL_KEY = "sharewisp/install-key";
	static final String TOKEN_PREFIX = "sharewisp/delete-token/";

	private static final SecureRandom RANDOM = new SecureRandom();

	private final NuclrCredentialStore store;

	public ShareSecrets(NuclrCredentialStore store) {
		this.store = store;
	}

	/** This install's key, made and stored on first use. */
	public String installKey() throws NuclrCredentialException {
		Optional<String> existing = require().get(INSTALL_KEY);
		if (existing.isPresent() && !existing.get().isBlank()) {
			return existing.get();
		}
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		String key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		require().set(INSTALL_KEY, key);
		return key;
	}

	/** Whether this install already has a key (so it was registered before). */
	public boolean hasInstallKey() throws NuclrCredentialException {
		return require().get(INSTALL_KEY).filter(k -> !k.isBlank()).isPresent();
	}

	public void saveDeleteToken(String shareId, String token) throws NuclrCredentialException {
		require().set(TOKEN_PREFIX + shareId, token);
	}

	public Optional<String> deleteToken(String shareId) throws NuclrCredentialException {
		return require().get(TOKEN_PREFIX + shareId);
	}

	/** Forget a share's token, reporting nothing: clean-up must not undo what the user did. */
	public void forgetQuietly(String shareId) {
		if (store == null) {
			return;
		}
		try {
			store.delete(TOKEN_PREFIX + shareId);
		} catch (NuclrCredentialException | RuntimeException e) {
			log.warn("Could not delete a stored share token: {}", e.getMessage());
		}
	}

	private NuclrCredentialStore require() throws NuclrCredentialException {
		if (store == null) {
			throw new NuclrCredentialException(NuclrCredentialException.Reason.UNAVAILABLE,
					"This system has no credential store, so Commander cannot keep a share's delete key.");
		}
		return store;
	}
}
