package dev.nuclr.plugin.core.panel.sharewisp;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.nuclr.platform.NuclrCredentialException;
import lombok.extern.slf4j.Slf4j;

/**
 * Publishes an approved {@link Snapshot}: draft, upload each file, publish, then
 * remember the share in My shares. The delete token is saved before the first byte
 * goes out, so a share that fails half-way can still be deleted; a draft that is never
 * published expires on the server within the hour.
 *
 * <p>Blocking throughout: run it off the event thread.
 */
@Slf4j
public final class Sharer {

	/** Tries per file for a dropped connection or a busy server. */
	static final int ATTEMPTS = 3;

	/** Told as each file finishes, {@code done} of {@code total}. */
	@FunctionalInterface
	public interface Progress {
		void uploaded(int done, int total);
	}

	private final SharewispApi api;
	private final ShareSecrets secrets;
	private final MyShares myShares;
	private final Clock clock;
	private final Sleeper sleeper;

	interface Sleeper {
		void sleep(long millis) throws InterruptedException;
	}

	public Sharer(SharewispApi api, ShareSecrets secrets, MyShares myShares) {
		this(api, secrets, myShares, Clock.systemUTC(), Thread::sleep);
	}

	Sharer(SharewispApi api, ShareSecrets secrets, MyShares myShares, Clock clock, Sleeper sleeper) {
		this.api = api;
		this.secrets = secrets;
		this.myShares = myShares;
		this.clock = clock;
		this.sleeper = sleeper;
	}

	/** Shares made from this machine. */
	public MyShares myShares() {
		return myShares;
	}

	/** This install's limits, registering its key on first use. Ask before showing the dialog. */
	public SharewispApi.Tier limits() throws ShareException, NuclrCredentialException {
		SharewispApi.Tier tier = api.register(secrets.installKey());
		known = tier;
		return tier;
	}

	private volatile SharewispApi.Tier known;

	/** The limits last learned, without asking the server; {@code null} before the first share. */
	public SharewispApi.Tier knownLimits() {
		return known;
	}

	/**
	 * Share every file of the snapshot.
	 *
	 * @param maxDownloads per-file limit, or {@code null} for none
	 * @return the published share; its {@code url} is for the user
	 * @throws ShareException when Sharewisp refuses or cannot be reached; code {@code cancelled} when
	 *                        {@code cancelled} was set (the draft is deleted then)
	 */
	public SharewispApi.Published share(Snapshot snapshot, int expiryDays, Integer maxDownloads,
			AtomicBoolean cancelled, Progress progress) throws ShareException, NuclrCredentialException {
		List<Snapshot.Item> items = snapshot.items();
		if (items.isEmpty()) {
			throw new ShareException(0, "nothing", "Nothing to share.", 0);
		}
		String key = secrets.installKey();
		List<SharewispApi.FileDecl> decls = new ArrayList<>();
		for (Snapshot.Item item : items) {
			decls.add(new SharewispApi.FileDecl(item.name(), item.size(), item.sha256()));
		}

		SharewispApi.Draft draft;
		try {
			draft = api.createDraft(key, "files", decls, expiryDays, maxDownloads);
		} catch (ShareException e) {
			if (!"unknown_key".equals(e.code())) {
				throw e;
			}
			api.register(key); // the server forgot this key (or never saw it): register, then once more
			draft = api.createDraft(key, "files", decls, expiryDays, maxDownloads);
		}
		secrets.saveDeleteToken(draft.id(), draft.deleteToken());

		boolean published = false;
		try {
			for (int slot = 0; slot < items.size(); slot++) {
				checkCancelled(cancelled);
				upload(key, draft, slot, items.get(slot), cancelled);
				if (progress != null) {
					progress.uploaded(slot + 1, items.size());
				}
			}
			checkCancelled(cancelled);
			SharewispApi.Published result = api.publish(key, draft.deleteToken(), draft.id());
			published = true;
			Snapshot.Item first = items.get(0);
			List<String> dropped = myShares.add(new MyShares.Entry(result.id(), "files", first.name(), items.size(),
					snapshot.totalBytes(), result.url(), clock.millis(), result.expiresAt()));
			dropped.forEach(secrets::forgetQuietly);
			return result;
		} finally {
			if (!published) {
				discard(draft);
			}
		}
	}

	/** Delete a share made from this machine and forget it. A share already gone is simply forgotten. */
	public void delete(String shareId) throws ShareException, NuclrCredentialException {
		var token = secrets.deleteToken(shareId);
		if (token.isPresent()) {
			api.delete(token.get(), shareId);
		}
		forget(shareId);
	}

	/** Current downloads and state of a share made from this machine; empty when its token is lost. */
	public java.util.Optional<SharewispApi.Status> status(String shareId) throws ShareException, NuclrCredentialException {
		var token = secrets.deleteToken(shareId);
		if (token.isEmpty()) {
			return java.util.Optional.empty();
		}
		return java.util.Optional.of(api.status(token.get(), shareId));
	}

	/** Drop a share from My shares and its token from the store, leaving the server alone. */
	public void forget(String shareId) {
		myShares.remove(shareId);
		secrets.forgetQuietly(shareId);
	}

	private void upload(String key, SharewispApi.Draft draft, int slot, Snapshot.Item item, AtomicBoolean cancelled)
			throws ShareException {
		for (int attempt = 1;; attempt++) {
			try {
				api.putFile(key, draft.deleteToken(), draft.id(), slot, item.file());
				return;
			} catch (ShareException e) {
				if (!e.transientFailure() || attempt >= ATTEMPTS) {
					throw e;
				}
				long wait = e.retryAfterSeconds() > 0 ? Math.min(e.retryAfterSeconds(), 60) * 1000L : 2000L * attempt;
				log.info("Share upload of slot {} failed ({}), trying again in {} ms", slot, e.code(), wait);
				try {
					sleeper.sleep(wait);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					throw cancelledException();
				}
				checkCancelled(cancelled);
			}
		}
	}

	private void discard(SharewispApi.Draft draft) {
		try {
			api.delete(draft.deleteToken(), draft.id());
		} catch (ShareException e) {
			log.info("Could not delete an unpublished share draft ({}); it expires on its own", e.code());
		}
		secrets.forgetQuietly(draft.id());
	}

	private static void checkCancelled(AtomicBoolean cancelled) throws ShareException {
		if (cancelled != null && cancelled.get()) {
			throw cancelledException();
		}
	}

	private static ShareException cancelledException() {
		return new ShareException(0, "cancelled", "Sharing was cancelled.", 0);
	}
}
