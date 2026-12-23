package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.nuclr.platform.plugin.NuclrResource;

class SharewispSourcesTest {

	@TempDir
	Path tmp;

	/** A resource as a panel hands it over: a local path, or only a stream (SSH, S3). */
	static final class Res extends NuclrResource {
		private static final long serialVersionUID = 1L;
		private final byte[] remote;

		Res(Path path, String name, boolean folder, byte[] remote) {
			super(path);
			setName(name);
			setFolder(folder);
			this.remote = remote;
		}

		@Override
		public InputStream openInputStream(OpenOption... options) {
			if (remote == null) {
				throw new UnsupportedOperationException();
			}
			return new ByteArrayInputStream(remote);
		}
	}

	@Test
	void localRemoteFoldersAndUnreadable() throws Exception {
		Path local = Files.writeString(tmp.resolve("a.txt"), "local");
		var sources = SharewispPlugin.sources(List.of(
				new Res(local, "a.txt", false, null),
				new Res(null, "b.txt", false, "remote".getBytes()),
				new Res(tmp, "dir", true, null),
				new Res(null, "c.txt", false, null)));
		assertEquals(4, sources.size());
		try (var snap = Snapshot.take(sources, 100, null)) {
			assertEquals(List.of("a.txt", "b.txt"), snap.items().stream().map(Snapshot.Item::name).toList());
			assertEquals(List.of(Snapshot.Reason.FOLDER, Snapshot.Reason.UNREADABLE),
					snap.skipped().stream().map(Snapshot.Skipped::reason).toList());
		}
	}

	@Test
	void nothingToShare() {
		assertEquals(0, SharewispPlugin.sources(null).size());
	}

}
