package dev.nuclr.plugin.core.panel.sharewisp;

import static dev.nuclr.plugin.core.panel.sharewisp.Messages.tr;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import dev.nuclr.platform.NuclrCredentialException;

import lombok.extern.slf4j.Slf4j;

/**
 * Sharing files, in one dialog that moves through its steps: copy and check the files,
 * let the user review what goes out (sizes, left-out files, expiry, download limit; Commander
 * already showed possible secrets before this dialog opened), upload, then show the link, already on the clipboard.
 *
 * <p>Escape or closing the window cancels whatever is running; an unpublished draft is
 * deleted and the private copies are removed.
 */
@Slf4j
public final class ShareDialog {

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm")
			.withZone(ZoneId.systemDefault());
	/** Expiry choices in days, cut to what the install's tier allows. */
	private static final int[] DAYS = { 1, 3, 7, 14, 30 };
	private static final int DEFAULT_DAYS = 7;
	/** Findings listed one by one; the rest are counted. */
	private static final int SHOWN_FINDINGS = 8;
	private static final int TEXT_WIDTH = 420;
	/** What the user agrees to by sharing; production always, whatever server a developer points at. */
	static final String TERMS_URL = "https://sharewisp.com/terms";
	static final String PRIVACY_URL = "https://sharewisp.com/privacy";

	private final JDialog dialog;
	private final Sharer sharer;
	private final List<Snapshot.Source> sources;
	private final AtomicBoolean cancelled = new AtomicBoolean();
	private Snapshot snapshot;
	private boolean closed;
	private int running;

	private ShareDialog(Component parent, List<Snapshot.Source> sources, Sharer sharer) {
		this.sources = List.copyOf(sources);
		this.sharer = sharer;
		this.dialog = new JDialog(parent == null ? null : SwingUtilities.getWindowAncestor(parent), tr("share.title"),
				java.awt.Dialog.ModalityType.MODELESS);
		dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
		Dialogs.closeOnEscape(dialog, dialog::dispose);
		dialog.addWindowListener(new WindowAdapter() {
			@Override
			public void windowClosed(WindowEvent event) {
				cancelled.set(true);
				release(true, false);
			}
		});
	}

	/**
	 * Open the dialog and start copying {@code sources}. Call on the event thread.
	 *
	 * @return the dialog, for tests and screenshots
	 */
	public static JDialog show(Component parent, List<Snapshot.Source> sources, Sharer sharer) {
		var share = new ShareDialog(parent, sources, sharer);
		share.preparing();
		share.dialog.setLocationRelativeTo(parent);
		share.dialog.setVisible(true);
		share.prepare();
		return share.dialog;
	}

	// ------------------------------------------------------------------ steps

	private void preparing() {
		var bar = new JProgressBar();
		bar.setIndeterminate(true);
		var form = form();
		var at = at();
		form.add(text(tr("share.preparing", sources.size())), at);
		at.gridy++;
		at.fill = GridBagConstraints.HORIZONTAL;
		form.add(bar, at);
		lay(form, cancelButton());
	}

	private void prepare() {
		background(() -> {
			SharewispApi.Tier tier = sharer.limits();
			Snapshot snap = Snapshot.take(sources, tier.maxFileBytes(), cancelled);
			SwingUtilities.invokeLater(() -> {
				if (!keep(snap)) {
					return;
				}
				review(tier, snap);
			});
		});
	}

	private void review(SharewispApi.Tier tier, Snapshot snap) {
		var form = form();
		var at = at();
		var items = snap.items();

		if (!items.isEmpty()) {
			form.add(text(tr("share.summary", items.size(), size(snap.totalBytes()))), at);
			at.gridy++;
			var list = new JList<>(items.toArray(Snapshot.Item[]::new));
			list.setVisibleRowCount(Math.min(items.size(), 6));
			list.setFocusable(false);
			list.setCellRenderer(new FileRow());
			at.fill = GridBagConstraints.HORIZONTAL;
			form.add(new JScrollPane(list), at);
			at.fill = GridBagConstraints.NONE;
			at.gridy++;
		}
		for (var skipped : snap.skipped()) {
			form.add(note(tr("share.skipped." + skipped.reason().name().toLowerCase(Locale.ROOT), skipped.name(),
					size(tier.maxFileBytes())), null), at);
			at.gridy++;
		}

		boolean tooMany = items.size() > tier.maxFiles();
		if (items.isEmpty() || tooMany) {
			form.add(note(items.isEmpty() ? tr("share.nothing") : tr("share.too.many", tier.maxFiles()), warning()), at);
			lay(form, closeButton());
			return;
		}

		var days = new JComboBox<String>();
		var dayValues = new ArrayList<Integer>();
		for (int d : DAYS) {
			if (d <= tier.maxExpiryDays()) {
				dayValues.add(d);
				days.addItem(d == 1 ? tr("share.days.one") : tr("share.days.many", d));
			}
		}
		days.setSelectedIndex(Math.max(0, dayValues.indexOf(Math.min(DEFAULT_DAYS, tier.maxExpiryDays()))));
		var limit = new JCheckBox(tr("share.limit"));
		var most = new JSpinner(new SpinnerNumberModel(10, 1, 10_000, 1));
		most.setEnabled(false);
		limit.addActionListener(e -> most.setEnabled(limit.isSelected()));

		var options = new JPanel(new GridBagLayout());
		var o = at();
		o.weightx = 0;
		o.insets = new Insets(2, 0, 2, 8);
		options.add(new JLabel(tr("share.expiry")), o);
		o.gridx = 1;
		options.add(days, o);
		o.gridx = 0;
		o.gridy = 1;
		options.add(limit, o);
		o.gridx = 1;
		options.add(most, o);
		at.insets = new Insets(12, 4, 4, 4);
		form.add(options, at);
		at.gridy++;
		form.add(terms(this::browse), at);

		var share = new JButton(tr("share.button"));
		share.addActionListener(e -> upload(snap, dayValues.get(days.getSelectedIndex()),
				limit.isSelected() ? (Integer) most.getValue() : null));
		lay(form, share, cancelButton());
		dialog.getRootPane().setDefaultButton(share);
		share.requestFocusInWindow();
	}

	private void upload(Snapshot snap, int expiryDays, Integer maxDownloads) {
		var bar = new JProgressBar(0, snap.items().size());
		var label = text(tr("share.uploading", 0, snap.items().size()));
		var form = form();
		var at = at();
		form.add(label, at);
		at.gridy++;
		at.fill = GridBagConstraints.HORIZONTAL;
		form.add(bar, at);
		lay(form, cancelButton());
		background(() -> {
			var published = sharer.share(snap, expiryDays, maxDownloads, cancelled, (done, total) ->
					SwingUtilities.invokeLater(() -> {
						bar.setValue(done);
						label.setText(tr("share.uploading", Math.min(done + 1, total), total));
					}));
			SwingUtilities.invokeLater(() -> {
				if (!closed) {
					done(published);
				}
			});
		});
	}

	private void done(SharewispApi.Published published) {
		release(false, true); // the files are out; the private copies can go now
		copy(published.url());
		var link = new JTextField(published.url(), 34);
		link.setEditable(false);
		var copy = new JButton(tr("share.copy"));
		copy.addActionListener(e -> copy(published.url()));
		var open = new JButton(tr("share.open"));
		open.addActionListener(e -> browse(published.url()));

		var form = form();
		var at = at();
		at.gridwidth = 3;
		form.add(text(tr("share.done", WHEN.format(Instant.ofEpochMilli(published.expiresAt())))), at);
		at.gridy++;
		at.gridwidth = 1;
		at.fill = GridBagConstraints.HORIZONTAL;
		at.weightx = 1;
		form.add(link, at);
		at.gridx = 1;
		at.fill = GridBagConstraints.NONE;
		at.weightx = 0;
		form.add(copy, at);
		at.gridx = 2;
		form.add(open, at);
		var close = closeButton();
		lay(form, close);
		dialog.getRootPane().setDefaultButton(close);
		close.requestFocusInWindow();
	}

	private void failed(String message) {
		var form = form();
		form.add(note(message, warning()), at());
		var close = closeButton();
		lay(form, close);
		dialog.getRootPane().setDefaultButton(close);
	}

	// ------------------------------------------------------------------ work

	@FunctionalInterface
	private interface Work {
		void run() throws Exception;
	}

	/** Run off the event thread; a failure, unless cancelled, shows as the failed step. */
	private void background(Work work) {
		synchronized (this) {
			running++;
		}
		Thread.ofVirtual().name("nuclr-share").start(() -> {
			try {
				work.run();
			} catch (Exception e) {
				if (!cancelled.get()) {
					String message = message(e);
					log.info("Sharing failed: {}", e instanceof ShareException s ? s.code() : e.toString());
					SwingUtilities.invokeLater(() -> {
						if (!closed) {
							failed(message);
						}
					});
				}
			} finally {
				release(false, false);
			}
		});
	}

	/** Hold on to the snapshot, or drop it at once when the dialog is already gone. */
	private synchronized boolean keep(Snapshot snap) {
		if (closed) {
			snap.close();
			return false;
		}
		snapshot = snap;
		return true;
	}

	/**
	 * The private copies go once the dialog is closed and nothing is still reading them,
	 * or straight away once the share is published.
	 */
	private synchronized void release(boolean closing, boolean now) {
		if (closing) {
			closed = true;
		} else if (!now) {
			running--;
		}
		if (snapshot != null && (now || closed && running == 0)) {
			snapshot.close();
			snapshot = null;
		}
	}

	static String message(Exception e) {
		if (e instanceof ShareException s) {
			return switch (s.code()) {
				case "network" -> tr("share.error.network");
				case "unavailable" -> tr("share.error.unavailable");
				case "rate_limited" -> tr("share.error.rate_limited", Math.max(1, (s.retryAfterSeconds() + 59) / 60));
				case "quota", "malware", "too_large", "forbidden" -> tr("share.error.refused", s.getMessage());
				default -> tr("share.error.other", s.getMessage());
			};
		}
		if (e instanceof NuclrCredentialException) {
			return tr("share.error.store", e.getMessage());
		}
		return tr("share.error.other", String.valueOf(e.getMessage()));
	}

	static String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
		}
		if (bytes % (1024 * 1024) == 0) {
			return bytes / (1024 * 1024) + " MB";
		}
		return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
	}

	// ------------------------------------------------------------------ layout

	/** A file in the review list: its name, and its size on the right. */
	private static final class FileRow extends JPanel implements javax.swing.ListCellRenderer<Snapshot.Item> {
		private static final long serialVersionUID = 1L;
		private final JLabel name = new JLabel();
		private final JLabel bytes = new JLabel();

		FileRow() {
			super(new BorderLayout(16, 0));
			setBorder(BorderFactory.createEmptyBorder(1, 6, 1, 6));
			add(name, BorderLayout.CENTER);
			add(bytes, BorderLayout.EAST);
		}

		@Override
		public Component getListCellRendererComponent(JList<? extends Snapshot.Item> list, Snapshot.Item item, int index,
				boolean selected, boolean focused) {
			name.setText(item.name());
			bytes.setText(ShareDialog.size(item.size()));
			setBackground(list.getBackground());
			name.setForeground(list.getForeground());
			bytes.setForeground(UIManager.getColor("Label.disabledForeground"));
			return this;
		}
	}

	private static void copy(String url) {
		Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(url), null);
	}

	private void browse(String url) {
		try {
			Desktop.getDesktop().browse(URI.create(url));
		} catch (Exception e) {
			Dialogs.error(dialog, tr("share.title"), e.getMessage());
		}
	}

	/** The terms the user accepts by pressing Share, said before they press it, with both documents a click away. */
	static JPanel terms(Consumer<String> browse) {
		var links = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		links.add(link(tr("share.terms.open"), TERMS_URL, browse));
		links.add(link(tr("share.privacy.open"), PRIVACY_URL, browse));
		var terms = new JPanel(new BorderLayout(0, 2));
		terms.add(text(tr("share.terms")), BorderLayout.NORTH);
		terms.add(links, BorderLayout.CENTER);
		return terms;
	}

	/** A button that looks like a link, so it takes the keyboard focus too. */
	private static JButton link(String label, String url, Consumer<String> browse) {
		var link = new JButton(label);
		link.putClientProperty("JButton.buttonType", "borderless");
		link.setMargin(new Insets(2, 0, 2, 12));
		Color color = UIManager.getColor("Component.linkColor");
		if (color != null) {
			link.setForeground(color);
		}
		link.setToolTipText(url);
		link.addActionListener(e -> browse.accept(url));
		return link;
	}

	private JButton cancelButton() {
		var cancel = new JButton(tr("common.cancel"));
		cancel.addActionListener(e -> dialog.dispose());
		return cancel;
	}

	private JButton closeButton() {
		var close = new JButton(tr("common.close"));
		close.addActionListener(e -> dialog.dispose());
		return close;
	}

	private static JPanel form() {
		var form = new JPanel(new GridBagLayout());
		form.setBorder(BorderFactory.createEmptyBorder(14, 14, 6, 14));
		return form;
	}

	private static GridBagConstraints at() {
		var at = new GridBagConstraints();
		at.insets = new Insets(4, 4, 4, 4);
		at.anchor = GridBagConstraints.WEST;
		at.gridx = 0;
		at.gridy = 0;
		at.weightx = 1;
		return at;
	}

	private static JLabel text(String plain) {
		return new JLabel("<html><div style='width:" + TEXT_WIDTH + "px'>" + escape(plain) + "</div></html>");
	}

	private static JLabel note(String plain, Color color) {
		var label = text(plain);
		if (color != null) {
			label.setForeground(color);
		}
		return label;
	}

	private static Color warning() {
		Color c = UIManager.getColor("Component.warning.focusedBorderColor");
		return c != null ? c : new Color(0xE8A200);
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private void lay(JComponent form, JButton... buttons) {
		var content = dialog.getContentPane();
		content.removeAll();
		var bar = new JPanel(new FlowLayout(FlowLayout.RIGHT));
		for (var b : buttons) {
			bar.add(b);
		}
		content.add(form, BorderLayout.CENTER);
		content.add(bar, BorderLayout.SOUTH);
		dialog.getRootPane().setDefaultButton(null);
		dialog.pack();
		var size = dialog.getSize();
		dialog.setSize(new Dimension(Math.max(size.width, 480), size.height));
		dialog.revalidate();
		dialog.repaint();
	}
}
