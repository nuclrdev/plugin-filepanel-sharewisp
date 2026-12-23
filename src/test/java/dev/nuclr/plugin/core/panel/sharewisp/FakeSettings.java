package dev.nuclr.plugin.core.panel.sharewisp;

import java.util.LinkedHashMap;
import java.util.Map;

import dev.nuclr.platform.NuclrSettings;

/** Settings in memory. */
final class FakeSettings implements NuclrSettings {

	private final Map<String, Object> values = new LinkedHashMap<>();

	@Override
	public void set(String namespace, String key, Object value) {
		values.put(namespace + "/" + key, value);
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T> T get(String namespace, String key) {
		return (T) values.get(namespace + "/" + key);
	}

	@Override
	public <T> T getOrDefault(String namespace, String key, T defaultValue) {
		T value = get(namespace, key);
		return value == null ? defaultValue : value;
	}

	@Override
	public boolean isDeveloperModeOn() {
		return false;
	}
}
