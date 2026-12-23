package dev.nuclr.plugin.core.panel.sharewisp;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;

/** The few dialogs the plugin needs; every one closes on Escape, like all of Commander's. */
final class Dialogs {

	private Dialogs() {
	}

	static void closeOnEscape(JDialog dialog, Runnable onEscape) {
		var root = dialog.getRootPane();
		root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
				"nuclr.dialog.close");
		root.getActionMap().put("nuclr.dialog.close", new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(ActionEvent event) {
				onEscape.run();
			}
		});
	}

	/** Yes/No, No by default; Escape answers No. */
	static boolean confirm(Component parent, String title, String message) {
		var pane = new JOptionPane(message, JOptionPane.QUESTION_MESSAGE, JOptionPane.YES_NO_OPTION);
		pane.setInitialValue(JOptionPane.NO_OPTION);
		var dialog = pane.createDialog(parent, title);
		dialog.setVisible(true);
		dialog.dispose();
		return Integer.valueOf(JOptionPane.YES_OPTION).equals(pane.getValue());
	}

	static void error(Component parent, String title, String message) {
		JOptionPane.showMessageDialog(parent, message, title, JOptionPane.ERROR_MESSAGE);
	}
}
