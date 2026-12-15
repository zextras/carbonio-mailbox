/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.server;

import com.zextras.mailbox.util.MailboxServerExtension;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.store.StoreManager;
import com.zimbra.cs.store.file.FileBlobStore;
import java.io.IOException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

@Tag("e2e")
class MailboxServerHooksTest {

	private static final StoreOverrideHooks hooks = new StoreOverrideHooks();

	@RegisterExtension
	static final MailboxServerExtension server = new MailboxServerExtension().withHooks(hooks);

	@Test
	void beforeStartup_ReplacesStore() {
		Assertions.assertSame(hooks.store, StoreManager.getInstance());
	}

	@Test
	void beforeServing_RunsAfterStoreStarted() {
		Assertions.assertTrue(hooks.storeStartedBeforeServing);
	}

	private static class StoreOverrideHooks implements MailboxServerHooks {

		private final RecordingStore store = new RecordingStore();
		private boolean storeStartedBeforeServing;

		@Override
		public void beforeStartup() {
			StoreManager.setInstance(store);
		}

		@Override
		public void beforeServing() {
			storeStartedBeforeServing = store.started;
		}
	}

	private static class RecordingStore extends FileBlobStore {

		private boolean started;

		@Override
		public void startup() throws IOException, ServiceException {
			super.startup();
			started = true;
		}
	}
}
