package dev.nuclr.plugin.core.panel.sharewisp;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import dev.nuclr.platform.NuclrCredentialStore;

/** An in-memory credential store. */
final class MemoryStore implements NuclrCredentialStore {

	final Map<String, String> values = new ConcurrentHashMap<>();

	@Override
	public Optional<String> get(String key) {
		return Optional.ofNullable(values.get(key));
	}

	@Override
	public void set(String key, String secret) {
		values.put(key, secret);
	}

	@Override
	public void delete(String key) {
		values.remove(key);
	}
}
