package dev.nuclr.plugin.core.panel.sharewisp;

import static dev.nuclr.plugin.core.panel.sharewisp.Messages.tr;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import dev.nuclr.platform.plugin.NuclrResource;
import lombok.extern.slf4j.Slf4j;

/**
 * A row of the Sharewisp panel: the panel root (My shares) or one share made from this
 * machine, with what Sharewisp said about it when the panel was listed.
 */
@Slf4j
public final class ShareRow extends NuclrResource {

	private static final long serialVersionUID = 1L;

	static final String ROOT_UUID = "sharewisp://";
	static final String NAME = "Name";
	static final String SIZE = "Size";
	static final String DOWNLOADS = "Downloads";
	static final String EXPIRES = "Expires";
	static final String STATE = "State";
	static final List<String> COLUMNS = List.of(NAME, SIZE, DOWNLOADS, EXPIRES, STATE);

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm")
			.withZone(ZoneId.systemDefault());

	/** What Sharewisp said about a share, or why it could not. */
	record Live(String state, int downloads, Integer maxDownloads, String reason) {
	}

	private final MyShares.Entry entry;
	private final Live live;

	private ShareRow(MyShares.Entry entry, Live live) {
		super(null);
		this.entry = entry;
		this.live = live;
	}

	static ShareRow root() {
		var row = new ShareRow(null, null);
		row.setUuid(ROOT_UUID);
		row.setName(tr("panel.root"));
		row.setFullPath(ROOT_UUID);
		row.setFolder(true);
		return row;
	}

	static ShareRow of(MyShares.Entry entry, Live live, long now) {
		var row = new ShareRow(entry, live);
		row.setUuid(ROOT_UUID + "share/" + entry.id());
		row.setName(title(entry));
		row.setFullPath(entry.url() == null || entry.url().isBlank() ? ROOT_UUID + entry.id() : entry.url());
		row.setFolder(false);
		row.setLength(entry.bytes());
		var m = row.getMetadata();
		m.put(NAME, row.getName());
		m.put(SIZE, ShareDialog.size(entry.bytes()));
		m.put(DOWNLOADS, downloads(live));
		m.put(EXPIRES, entry.expiresAt() > 0 ? WHEN.format(Instant.ofEpochMilli(entry.expiresAt())) : "");
		m.put(STATE, state(entry, live, now));
		return row;
	}

	static boolean isOurs(NuclrResource resource) {
		return resource instanceof ShareRow
				|| resource != null && resource.getUuid() != null && resource.getUuid().startsWith(ROOT_UUID);
	}

	/** The share this row shows, or {@code null} for the root. */
	MyShares.Entry entry() {
		return entry;
	}

	/** A share whose link still works, as far as is known: Open and Copy link make sense. */
	boolean usable(long now) {
		return entry != null && entry.url() != null && !entry.url().isBlank() && !entry.expired(now)
				&& (live == null || "live".equals(live.state()) || "unknown".equals(live.state()));
	}

	/** Ask Sharewisp about a share; never throws. */
	static Live fetch(Sharer sharer, MyShares.Entry entry) {
		try {
			var status = sharer.status(entry.id());
			if (status.isEmpty()) {
				return new Live("lost", 0, null, null);
			}
			var s = status.get();
			int downloads = s.files() == null ? 0 : s.files().stream().mapToInt(SharewispApi.FileStatus::downloads).sum();
			Integer most = s.files() == null || s.files().isEmpty() ? null : s.files().get(0).maxDownloads();
			return new Live(s.status(), downloads, most, s.removalReason());
		} catch (ShareException e) {
			return new Live(e.gone() ? "gone" : "unknown", 0, null, null);
		} catch (Exception e) {
			log.info("Could not read a share's status: {}", e.getMessage());
			return new Live("unknown", 0, null, null);
		}
	}

	static String state(MyShares.Entry entry, Live live, long now) {
		if (live == null) {
			return entry.expired(now) ? tr("shares.state.expired") : tr("shares.state.unknown");
		}
		return switch (live.state()) {
			case "live" -> tr("shares.state.live");
			case "expired", "gone" -> tr("shares.state.expired");
			case "deleting" -> "owner".equals(live.reason()) ? tr("shares.state.deleted") : tr("shares.state.removed");
			case "lost" -> entry.expired(now) ? tr("shares.state.expired") : tr("shares.state.lost");
			case "uploading" -> tr("shares.state.unfinished");
			default -> entry.expired(now) ? tr("shares.state.expired") : tr("shares.state.unknown");
		};
	}

	static String title(MyShares.Entry entry) {
		return entry.files() > 1 ? tr("shares.title.more", entry.title(), entry.files() - 1) : entry.title();
	}

	static String downloads(Live live) {
		if (live == null || !"live".equals(live.state()) && !"expired".equals(live.state())) {
			return "";
		}
		return live.maxDownloads() == null ? String.valueOf(live.downloads())
				: tr("shares.downloads.limited", live.downloads(), live.maxDownloads());
	}
}
