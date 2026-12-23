package dev.nuclr.plugin.core.panel.sharewisp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import lombok.extern.slf4j.Slf4j;

/**
 * A private copy of what is about to be shared, taken once: the dialog and the upload see
 * the same bytes, even if the originals change or sit on a remote server.
 * Lives in a temporary folder only this user can read, deleted on {@link #close()}.
 */
@Slf4j
public final class Snapshot implements AutoCloseable {

	/** Something to share: the name it goes out under and how to read it. */
	public record Source(String name, Opener opener) {
	}

	@FunctionalInterface
	public interface Opener {
		InputStream open() throws IOException;
	}

	/** One copied file: {@code size} and {@code sha256} are of the copy. */
	public record Item(String name, Path file, long size, String sha256) {
	}

	/** Why a source was left out. */
	public record Skipped(String name, Reason reason, String detail) {
	}

	public enum Reason {
		TOO_LARGE, EMPTY, UNREADABLE, FOLDER
	}

	/** Thrown by an {@link Opener} for a folder: folders are not shared (yet). */
	public static final class FolderException extends IOException {
		private static final long serialVersionUID = 1L;

		public FolderException() {
			super("folder");
		}
	}

	private final Path dir;
	private final List<Item> items;
	private final List<Skipped> skipped;

	private Snapshot(Path dir, List<Item> items, List<Skipped> skipped) {
		this.dir = dir;
		this.items = List.copyOf(items);
		this.skipped = List.copyOf(skipped);
	}

	/**
	 * Copy every source. A source over {@code maxBytes}, empty or unreadable is
	 * skipped and reported, never half-copied. Blocking: run off the event thread.
	 */
	public static Snapshot take(List<Source> sources, long maxBytes, AtomicBoolean cancelled) throws IOException {
		Path dir = privateTempDir();
		List<Item> items = new ArrayList<>();
		List<Skipped> skipped = new ArrayList<>();
		try {
			int n = 0;
			for (Source source : sources) {
				if (cancelled != null && cancelled.get()) {
					throw new IOException("cancelled");
				}
				Path copy = dir.resolve("f" + n++);
				MessageDigest sha;
				try {
					sha = MessageDigest.getInstance("SHA-256");
				} catch (NoSuchAlgorithmException e) {
					throw new IllegalStateException(e);
				}
				long size;
				try (InputStream in = source.opener().open();
						OutputStream out = new DigestOutputStream(Files.newOutputStream(copy), sha)) {
					size = copyAtMost(in, out, maxBytes + 1, cancelled);
				} catch (IOException | RuntimeException e) {
					Files.deleteIfExists(copy);
					if (cancelled != null && cancelled.get()) {
						throw new IOException("cancelled", e);
					}
					skipped.add(new Skipped(source.name(), e instanceof FolderException ? Reason.FOLDER : Reason.UNREADABLE,
							e.getMessage()));
					continue;
				}
				if (size > maxBytes || size == 0) {
					Files.deleteIfExists(copy);
					skipped.add(new Skipped(source.name(), size == 0 ? Reason.EMPTY : Reason.TOO_LARGE, null));
					continue;
				}
				items.add(new Item(source.name(), copy, size, HexFormat.of().formatHex(sha.digest())));
			}
			return new Snapshot(dir, items, skipped);
		} catch (IOException | RuntimeException e) {
			deleteTree(dir);
			throw e;
		}
	}

	public List<Item> items() {
		return items;
	}

	public List<Skipped> skipped() {
		return skipped;
	}

	public long totalBytes() {
		return items.stream().mapToLong(Item::size).sum();
	}

	@Override
	public void close() {
		deleteTree(dir);
	}

	/** Copies up to {@code limit} bytes and returns how many it copied. */
	private static long copyAtMost(InputStream in, OutputStream out, long limit, AtomicBoolean cancelled)
			throws IOException {
		byte[] buf = new byte[64 * 1024];
		long total = 0;
		int n;
		while (total < limit && (n = in.read(buf, 0, (int) Math.min(buf.length, limit - total))) >= 0) {
			if (cancelled != null && cancelled.get()) {
				throw new IOException("cancelled");
			}
			out.write(buf, 0, n);
			total += n;
		}
		return total;
	}

	private static Path privateTempDir() throws IOException {
		if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
			return Files.createTempDirectory("nuclr-share-",
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
		}
		return Files.createTempDirectory("nuclr-share-"); // Windows: %TEMP% is already per user
	}

	private static void deleteTree(Path dir) {
		if (!Files.exists(dir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(dir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				} catch (IOException e) {
					log.warn("Could not delete share snapshot file {}: {}", p, e.getMessage());
				}
			});
		} catch (IOException e) {
			log.warn("Could not clean share snapshot {}: {}", dir, e.getMessage());
		}
	}
}
