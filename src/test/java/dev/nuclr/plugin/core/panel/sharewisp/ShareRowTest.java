package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.sharewisp.ShareRow.Live;

class ShareRowTest {

	private static MyShares.Entry entry(int files, long expiresAt) {
		return new MyShares.Entry("S", "files", "a.txt", files, 5, "https://sharewisp.com/s/S", 1, expiresAt);
	}

	@Test
	void titles() {
		assertEquals("a.txt", ShareRow.title(entry(1, 0)));
		assertEquals("a.txt and 1 more", ShareRow.title(entry(2, 0)));
		assertEquals("a.txt and 4 more", ShareRow.title(entry(5, 0)));
	}

	@Test
	void states() {
		assertEquals("Could not check", ShareRow.state(entry(1, 100), null, 50));
		assertEquals("Expired", ShareRow.state(entry(1, 100), null, 100));
		assertEquals("Live", ShareRow.state(entry(1, 100), new Live("live", 0, null, null), 50));
		assertEquals("Deleted", ShareRow.state(entry(1, 100), new Live("deleting", 0, null, "owner"), 50));
		assertEquals("Taken down", ShareRow.state(entry(1, 100), new Live("deleting", 0, null, "takedown"), 50));
		assertEquals("Delete key lost", ShareRow.state(entry(1, 100), new Live("lost", 0, null, null), 50));
		assertEquals("Expired", ShareRow.state(entry(1, 100), new Live("lost", 0, null, null), 150));
	}

	@Test
	void downloads() {
		assertEquals("", ShareRow.downloads(null));
		assertEquals("3", ShareRow.downloads(new Live("live", 3, null, null)));
		assertEquals("3 of 10", ShareRow.downloads(new Live("live", 3, 10, null)));
	}
}
