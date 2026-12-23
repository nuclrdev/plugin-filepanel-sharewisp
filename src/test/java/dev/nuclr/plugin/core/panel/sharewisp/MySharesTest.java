package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.sharewisp.FakeSettings;

class MySharesTest {

	private static MyShares.Entry entry(String id) {
		return new MyShares.Entry(id, "files", "a.txt", 1, 10, "https://sharewisp.com/s/" + id, 1, 2);
	}

	@Test
	void newestFirstAndReplacedById() {
		var shares = new MyShares(new FakeSettings());
		shares.add(entry("a"));
		shares.add(entry("b"));
		shares.add(entry("a"));
		assertEquals(List.of("a", "b"), shares.entries().stream().map(MyShares.Entry::id).toList());
		shares.remove("a");
		assertEquals(List.of("b"), shares.entries().stream().map(MyShares.Entry::id).toList());
	}

	@Test
	void oldestFallOffAndAreReported() {
		var shares = new MyShares(new FakeSettings());
		for (int i = 0; i < MyShares.MAX; i++) {
			assertTrue(shares.add(entry("s" + i)).isEmpty());
		}
		assertEquals(List.of("s0"), shares.add(entry("new")));
		assertEquals(MyShares.MAX, shares.entries().size());
	}

	@Test
	void survivesWhatTheSettingsFileHolds() {
		var settings = new FakeSettings();
		settings.set(MyShares.NAMESPACE, MyShares.KEY, List.of("junk", java.util.Map.of("id", "x", "files", 2)));
		var only = new MyShares(settings).entries();
		assertEquals(1, only.size());
		assertEquals(2, only.get(0).files());
	}
}
