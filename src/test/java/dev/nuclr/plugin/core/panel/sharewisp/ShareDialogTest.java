package dev.nuclr.plugin.core.panel.sharewisp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.nuclr.platform.NuclrCredentialException;

class ShareDialogTest {

	@Test
	void sizes() {
		assertEquals("14 B", ShareDialog.size(14));
		assertEquals("175.8 KB", ShareDialog.size(180_000));
		assertEquals("10.0 MB", ShareDialog.size(10 << 20));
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

}
