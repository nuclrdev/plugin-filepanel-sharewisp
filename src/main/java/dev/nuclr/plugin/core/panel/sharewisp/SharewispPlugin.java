package dev.nuclr.plugin.core.panel.sharewisp;

import static dev.nuclr.plugin.core.panel.sharewisp.Messages.tr;

import java.awt.Component;
import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.SwingUtilities;

import dev.nuclr.platform.plugin.BaseNuclrPlugin;
import dev.nuclr.platform.plugin.FilePanelNuclrPlugin;
import dev.nuclr.platform.plugin.NuclrContextMenuItem;
import dev.nuclr.platform.plugin.NuclrMenuResource;
import dev.nuclr.platform.plugin.NuclrPluginCallback;
import dev.nuclr.platform.plugin.NuclrPluginContext;
import dev.nuclr.platform.plugin.NuclrResource;
import lombok.extern.slf4j.Slf4j;

/**
 * Sharewisp in Commander. Two jobs:
 * <ul>
 * <li>A share destination: its manifest declares {@code "share"}, so Ctrl+Shift+S offers it, and
 * Commander calls {@link #act} with {@link #SHARE_FILES} and the selection once its own secret
 * check is done. The upload dialog takes it from there.</li>
 * <li>A panel (Alt+F1/F2 &gt; Sharewisp) listing the shares made from this machine, with downloads,
 * expiry and state: Enter opens a link, F8 deletes a share, the context menu copies its link.</li>
 * </ul>
 */
@Slf4j
public final class SharewispPlugin implements FilePanelNuclrPlugin {

	/** Commander's Share action: share {@code selectedResources}. */
	public static final String SHARE_FILES = "share.files";
	/** {@link #SHARE_FILES} data: the window to open the dialog over. */
	static final String OWNER_KEY = "owner";
	/** Commander's share popup asks what sharing the selection here would mean; see {@link #describe}. */
	static final String SHARE_DESCRIBE = "share.describe";
	static final String DESCRIPTION_KEY = "share.description";
	static final String DETAILS_KEY = "share.details";
	static final String WARNING_KEY = "share.warning";
	static final String UNAVAILABLE_KEY = "share.unavailable";
	/** The free tier's limits, shown until the server has told this install its own. */
	static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024 * 1024;
	static final int DEFAULT_MAX_DAYS = 30;

	private static final String PATH_OPENED = "filepanel.path.opened";
	private static final String HOST_DELETE = "filepanel.delete";
	private static final String HOST_DELETE_KEY = "delete";
	private static final String HOST_DELETE_PERMANENT = "delete.permanent";
	private static final String OPEN = "sharewisp.open";
	private static final String COPY_LINK = "sharewisp.copy";
	private static final String DELETE = "sharewisp.delete";

	private final String uuid = UUID.randomUUID().toString();
	private NuclrPluginContext context;
	private Sharer sharer;
	private volatile NuclrResource currentResource = ShareRow.root();
	private volatile boolean focused;

	@Override
	public String uuid() {
		return uuid;
	}

	@Override
	public void preinit(NuclrPluginContext context) {
		if (context != null) {
			Messages.use(context.getLocale());
		}
		this.context = context;
		this.sharer = context == null ? null
				: new Sharer(new SharewispApi(), new ShareSecrets(context.getCredentialStore()),
						new MyShares(context.getSettings()));
	}

	/** For tests: a sharer over fakes. */
	void use(Sharer sharer) {
		this.sharer = sharer;
	}

	@Override
	public void init() {
	}

	@Override
	public NuclrPluginContext getContext() {
		return context;
	}

	@Override
	public void unload() {
		context = null;
	}

	@Override
	public void closeResource() {
	}

	@Override
	public boolean onFocusGained() {
		focused = true;
		return true;
	}

	@Override
	public void onFocusLost() {
		focused = false;
	}

	@Override
	public boolean isFocused() {
		return focused;
	}

	@Override
	public NuclrResource getCurrentResource() {
		return currentResource;
	}

	@Override
	public boolean supports(NuclrResource resource) {
		return ShareRow.isOurs(resource);
	}

	@Override
	public MenuItemsHolder getPluginMenuItems() {
		var item = new MenuItem();
		item.setText("Sharewisp");
		item.setUuid(ShareRow.ROOT_UUID);
		item.setPath(ShareRow.root());
		var holder = new MenuItemsHolder();
		holder.setTitle(tr("panel.root"));
		holder.setMenuItems(List.of(item));
		return holder;
	}

	@Override
	public NuclrResourceData openResource(NuclrResource resource, AtomicBoolean cancelled) {
		return openResource(resource, cancelled, null);
	}

	/** Only the root opens: the shares, each with what Sharewisp says about it now. */
	@Override
	public NuclrResourceData openResource(NuclrResource resource, AtomicBoolean cancelled, EntrySink sink) {
		if (resource == null || !supports(resource) || sharer == null) {
			return null;
		}
		if (resource instanceof ShareRow row && row.entry() != null) {
			return null; // a share is not a folder; Enter on it opens its link instead
		}
		currentResource = ShareRow.root();
		var data = new NuclrResourceData();
		data.setColumnNames(ShareRow.COLUMNS);
		if (sink != null) {
			sink.columns(ShareRow.COLUMNS);
		}
		var entries = sharer.myShares().entries();
		var live = new ShareRow.Live[entries.size()];
		var threads = new ArrayList<Thread>();
		for (int i = 0; i < entries.size(); i++) {
			int at = i;
			threads.add(Thread.ofVirtual().name("nuclr-sharewisp-status")
					.start(() -> live[at] = ShareRow.fetch(sharer, entries.get(at))));
		}
		long deadline = System.currentTimeMillis() + 15_000;
		for (var thread : threads) {
			try {
				thread.join(Math.max(1, deadline - System.currentTimeMillis()));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		long now = System.currentTimeMillis();
		for (int i = 0; i < entries.size(); i++) {
			if (cancelled != null && cancelled.get()) {
				break;
			}
			var row = ShareRow.of(entries.get(i), live[i], now);
			data.getEntries().add(row);
			if (sink != null) {
				sink.add(row);
			}
		}
		return data;
	}

	@Override
	public List<NuclrMenuResource> menuItems(NuclrResource resource) {
		if (resource instanceof ShareRow row && row.entry() != null) {
			return List.of(new NuclrMenuResource(tr("key.open"), "F3", OPEN),
					new NuclrMenuResource(tr("key.delete"), "F8", DELETE));
		}
		return List.of();
	}

	@Override
	public List<NuclrContextMenuItem> contextMenuItems(NuclrResource focused, List<NuclrResource> selected) {
		if (!(focused instanceof ShareRow row) || row.entry() == null) {
			return List.of();
		}
		boolean usable = row.usable(System.currentTimeMillis());
		return List.of(item(tr("context.open"), OPEN, "view", usable, false),
				item(tr("context.copy"), COPY_LINK, "copy", usable, false), NuclrContextMenuItem.separator(),
				item(usable ? tr("context.delete") : tr("context.forget"), DELETE, "delete", true, usable));
	}

	@Override
	public void act(BaseNuclrPlugin other, String actionType, List<NuclrResource> selectedResources,
			NuclrResource focusedResource, Map<String, Object> data, NuclrPluginCallback callback) {
		switch (actionType) {
			case SHARE_FILES -> share(selectedResources, data);
			case SHARE_DESCRIBE -> {
				if (data != null) {
					var tier = sharer == null ? null : sharer.knownLimits();
					data.putAll(describe(selectedResources,
							tier != null && tier.maxFileBytes() > 0 ? tier.maxFileBytes() : DEFAULT_MAX_FILE_BYTES,
							tier != null && tier.maxExpiryDays() > 0 ? tier.maxExpiryDays() : DEFAULT_MAX_DAYS));
				}
			}
			case PATH_OPENED, OPEN -> openLink(focusedResource);
			case COPY_LINK -> copyLink(focusedResource);
			case DELETE, HOST_DELETE, HOST_DELETE_KEY, HOST_DELETE_PERMANENT -> delete(focusedResource, data);
			default -> log.debug("Sharewisp panel ignoring action [{}]", actionType);
		}
	}

	private void share(List<NuclrResource> resources, Map<String, Object> data) {
		var sources = sources(resources);
		if (sources.isEmpty() || sharer == null) {
			return;
		}
		Component owner = data != null && data.get(OWNER_KEY) instanceof Component c ? c : null;
		SwingUtilities.invokeLater(() -> ShareDialog.show(owner, sources, sharer));
	}

	/**
	 * What sharing these resources here would mean, for Commander's share popup: what a share is,
	 * the limits, and what will be left out. Answered from what is known, never the network: the
	 * popup waits only two seconds.
	 */
	static Map<String, Object> describe(List<NuclrResource> resources, long maxFileBytes, int maxDays) {
		var out = new java.util.LinkedHashMap<String, Object>();
		String limit = ShareDialog.size(maxFileBytes);
		out.put(DESCRIPTION_KEY, tr("describe.text"));
		out.put(DETAILS_KEY, List.of(tr("describe.size", limit), tr("describe.days", maxDays), tr("describe.delete")));
		int folders = 0;
		int tooBig = 0;
		int fit = 0;
		for (var resource : resources == null ? List.<NuclrResource>of() : resources) {
			if (resource == null) {
				continue;
			}
			if (resource.isFolder()) {
				folders++;
			} else if (resource.getLength() > maxFileBytes) {
				tooBig++;
			} else {
				fit++;
			}
		}
		if (fit == 0 && folders + tooBig > 0) {
			out.put(UNAVAILABLE_KEY, tr("describe.nothing", limit));
		} else if (folders + tooBig > 0) {
			var parts = new ArrayList<String>();
			if (folders > 0) {
				parts.add(tr("describe.folders", folders));
			}
			if (tooBig > 0) {
				parts.add(tr("describe.too.big", tooBig, limit));
			}
			out.put(WARNING_KEY, tr("describe.left.out", String.join(", ", parts)));
		}
		return out;
	}

	/** What to upload from Commander's resources; a folder becomes a source that is left out. */
	static List<Snapshot.Source> sources(List<NuclrResource> resources) {
		var out = new ArrayList<Snapshot.Source>();
		if (resources == null) {
			return out;
		}
		for (var resource : resources) {
			if (resource != null) {
				out.add(new Snapshot.Source(name(resource), () -> open(resource)));
			}
		}
		return out;
	}

	private static String name(NuclrResource resource) {
		String name = resource.getName();
		if (name == null || name.isBlank()) {
			name = resource.getPath() != null && resource.getPath().getFileName() != null
					? resource.getPath().getFileName().toString() : "file";
		}
		return name;
	}

	private static InputStream open(NuclrResource resource) throws IOException {
		if (resource.isFolder()) {
			throw new Snapshot.FolderException();
		}
		if (resource.getPath() != null) {
			return Files.newInputStream(resource.getPath());
		}
		try {
			return resource.openInputStream();
		} catch (UnsupportedOperationException e) {
			throw new IOException("this panel cannot read its files", e);
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException(e.getMessage(), e);
		}
	}

	private void openLink(NuclrResource resource) {
		if (!(resource instanceof ShareRow row) || !row.usable(System.currentTimeMillis())) {
			return;
		}
		try {
			Desktop.getDesktop().browse(URI.create(row.entry().url()));
		} catch (Exception e) {
			Dialogs.error(null, "Sharewisp", e.getMessage());
		}
	}

	private void copyLink(NuclrResource resource) {
		if (resource instanceof ShareRow row && row.usable(System.currentTimeMillis())) {
			Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(row.entry().url()), null);
		}
	}

	/** Delete a live share after asking; a dead one is only taken off the list. */
	private void delete(NuclrResource resource, Map<String, Object> data) {
		if (!(resource instanceof ShareRow row) || row.entry() == null || sharer == null) {
			return;
		}
		var entry = row.entry();
		if (!row.usable(System.currentTimeMillis())) {
			sharer.forget(entry.id());
			refresh(data);
			return;
		}
		if (!Dialogs.confirm(null, tr("context.delete"), tr("shares.delete.confirm", entry.title()))) {
			return;
		}
		Thread.ofVirtual().name("nuclr-sharewisp-delete").start(() -> {
			try {
				sharer.delete(entry.id());
				refresh(null);
			} catch (Exception e) {
				String message = ShareDialog.message(e);
				SwingUtilities.invokeLater(() -> Dialogs.error(null, tr("context.delete"), message));
			}
		});
	}

	private void refresh(Map<String, Object> data) {
		if (data != null) {
			data.put("result.refresh", true);
		}
		var current = context;
		if (current != null) {
			current.getEventBus().emit("refresh.plugin.file.panel", Map.of("plugin.uuid", uuid), null);
		}
	}

	@Override
	public String getCurrentLocationDisplayText() {
		return "Sharewisp: " + tr("panel.root");
	}

	@Override
	public String getWindowTitle() {
		return getCurrentLocationDisplayText();
	}

	@Override
	public String getSelectionSummaryText(List<NuclrResource> selected) {
		if (selected == null || selected.isEmpty()) {
			return getCurrentLocationDisplayText();
		}
		var first = selected.get(0);
		return selected.size() == 1 && first instanceof ShareRow row && row.entry() != null
				? row.getName() + "   " + row.getMetadata().getOrDefault(ShareRow.STATE, "")
				: tr("summary.items", selected.size());
	}

	private static NuclrContextMenuItem item(String label, String action, String icon, boolean enabled,
			boolean destructive) {
		return NuclrContextMenuItem.builder().label(label).actionType(action).iconKey(icon).enabled(enabled)
				.destructive(destructive).build();
	}
}
