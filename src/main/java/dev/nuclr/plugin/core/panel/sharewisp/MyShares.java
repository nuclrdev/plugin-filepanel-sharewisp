package dev.nuclr.plugin.core.panel.sharewisp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.nuclr.platform.NuclrSettings;

/**
 * Shares made from this machine, newest first, in the plugin's settings. Only what is
 * safe to keep in a plain file: the delete tokens live in {@link ShareSecrets}, and a
 * chat's link (whose {@code #key} opens it) is never stored here.
 */
public final class MyShares {

	static final String NAMESPACE = "dev.nuclr.plugin.core.panel.sharewisp";
	static final String KEY = "shares";
	/** Older entries fall off; a share lives 30 days at most anyway. */
	static final int MAX = 200;

	/**
	 * One share. {@code url} is empty for a chat. {@code title} is the first file's name.
	 */
	public record Entry(String id, String kind, String title, int files, long bytes, String url, long createdAt,
			long expiresAt) {

		Map<String, Object> toMap() {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", id);
			m.put("kind", kind);
			m.put("title", title);
			m.put("files", files);
			m.put("bytes", bytes);
			m.put("url", url == null ? "" : url);
			m.put("createdAt", createdAt);
			m.put("expiresAt", expiresAt);
			return m;
		}

		static Entry fromValue(Object value) {
			if (!(value instanceof Map<?, ?> m) || !(m.get("id") instanceof String id) || id.isBlank()) {
				return null;
			}
			return new Entry(id, string(m.get("kind")), string(m.get("title")), (int) number(m.get("files")),
					number(m.get("bytes")), string(m.get("url")), number(m.get("createdAt")),
					number(m.get("expiresAt")));
		}

		/** Past its expiry at {@code now}. */
		public boolean expired(long now) {
			return expiresAt > 0 && now >= expiresAt;
		}
	}

	private final NuclrSettings settings;

	public MyShares(NuclrSettings settings) {
		this.settings = settings;
	}

	public synchronized List<Entry> entries() {
		Object stored = settings == null ? null : settings.get(NAMESPACE, KEY);
		if (!(stored instanceof List<?> list)) {
			return List.of();
		}
		List<Entry> out = new ArrayList<>(list.size());
		for (Object value : list) {
			Entry e = Entry.fromValue(value);
			if (e != null) {
				out.add(e);
			}
		}
		return List.copyOf(out);
	}

	public Optional<Entry> find(String id) {
		return entries().stream().filter(e -> e.id().equals(id)).findFirst();
	}

	/**
	 * Add a new share at the top, replacing one with the same id.
	 *
	 * @return the ids that fell off the end, whose delete tokens the caller should forget
	 */
	public synchronized List<String> add(Entry entry) {
		List<Entry> all = new ArrayList<>();
		List<String> dropped = new ArrayList<>();
		all.add(entry);
		for (Entry e : entries()) {
			if (e.id().equals(entry.id())) {
				continue;
			}
			if (all.size() < MAX) {
				all.add(e);
			} else {
				dropped.add(e.id());
			}
		}
		save(all);
		return dropped;
	}

	public synchronized void remove(String id) {
		save(entries().stream().filter(e -> !e.id().equals(id)).toList());
	}

	private void save(List<Entry> all) {
		if (settings != null) {
			settings.set(NAMESPACE, KEY, all.stream().map(Entry::toMap).toList());
		}
	}

	private static String string(Object o) {
		return o instanceof String s ? s : "";
	}

	private static long number(Object o) {
		return o instanceof Number n ? n.longValue() : 0;
	}
}
