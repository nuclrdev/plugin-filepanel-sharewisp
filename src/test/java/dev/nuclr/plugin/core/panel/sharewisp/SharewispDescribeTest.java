package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.nuclr.platform.plugin.NuclrResource;

class SharewispDescribeTest {

	private static final long MB = 1024 * 1024;

	@BeforeAll
	static void english() {
		Messages.use(Locale.ENGLISH);
	}

	private static NuclrResource file(String name, long length, boolean folder) {
		var r = new SharewispSourcesTest.Res(null, name, folder, null);
		r.setLength(length);
		return r;
	}

	@Test
	void filesThatFitGetTheLimitsAndNoWarning() {
		var answer = SharewispPlugin.describe(List.of(file("a.txt", 5 * MB, false)), 10 * MB, 30);
		assertNotNull(answer.get(SharewispPlugin.DESCRIPTION_KEY));
		assertEquals(List.of("Up to 10 MB per file", "Link lasts up to 30 days", "Delete any time in My shares"),
				answer.get(SharewispPlugin.DETAILS_KEY));
		assertFalse(answer.containsKey(SharewispPlugin.WARNING_KEY));
		assertFalse(answer.containsKey(SharewispPlugin.UNAVAILABLE_KEY));
	}

	@Test
	void foldersAndLargeFilesAreLeftOut() {
		var answer = SharewispPlugin.describe(List.of(file("a.txt", 1, false), file("dir", 0, true),
				file("big.zip", 11 * MB, false), file("big2.zip", 12 * MB, false)), 10 * MB, 30);
		assertEquals("Left out: 1 folder, 2 files over 10 MB", answer.get(SharewispPlugin.WARNING_KEY));
	}

	@Test
	void nothingThatFitsCannotGo() {
		var answer = SharewispPlugin.describe(List.of(file("big.zip", 11 * MB, false)), 10 * MB, 30);
		assertTrue(((String) answer.get(SharewispPlugin.UNAVAILABLE_KEY)).startsWith("Nothing here can go"));
	}
}
