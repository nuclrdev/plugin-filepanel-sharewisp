package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JButton;

import org.junit.jupiter.api.Test;

import dev.nuclr.platform.NuclrCredentialException;

class ShareDialogTest {

	@Test
	void sizes() {
		assertEquals("14 B", ShareDialog.size(14));
		assertEquals("175.8 KB", ShareDialog.size(180_000));
		assertEquals("10 MB", ShareDialog.size(10 << 20));
	}

	@Test
	void failuresSayWhatHappened() {
		assertEquals("Sharewisp refused the share: Malware found in a.exe",
				ShareDialog.message(new ShareException(422, "malware", "Malware found in a.exe", 0)));
		assertEquals("Too many shares in a row. Try again in 2 minutes.",
				ShareDialog.message(new ShareException(429, "rate_limited", "slow", 90)));
		assertEquals("Too many shares in a row. Try again in a minute.",
				ShareDialog.message(new ShareException(429, "rate_limited", "slow", 0)));
		assertEquals("Commander could not keep the share's delete key: locked",
				ShareDialog.message(new NuclrCredentialException(NuclrCredentialException.Reason.ACCESS_FAILED, "locked")));
	}

	@Test
	void theTermsAndThePrivacyNoticeAreAClickAway() {
		var opened = new ArrayList<String>();
		var buttons = new ArrayList<JButton>();
		collect(ShareDialog.terms(opened::add), buttons);
		buttons.forEach(JButton::doClick);
		assertEquals(List.of("https://sharewisp.com/terms", "https://sharewisp.com/privacy"), opened);
	}

	private static void collect(Container container, List<JButton> into) {
		for (Component child : container.getComponents()) {
			if (child instanceof JButton button) {
				into.add(button);
			} else if (child instanceof Container inner) {
				collect(inner, into);
			}
		}
	}

}
