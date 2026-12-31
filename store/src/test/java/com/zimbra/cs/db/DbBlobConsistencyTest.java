// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.db.DbPool.DbConnection;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxItems;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import qa.unittest.TestUtil;

class DbBlobConsistencyTest extends MailboxTestSuite {

	private static final int CURRENT_VERSION = 0;

	private Mailbox mbox;
	private DbConnection conn;

	@BeforeEach
	void setUp() throws Exception {
		Account account = createAccount()
				.withAttribute(ZAttrProvisioning.A_zimbraDumpsterEnabled, "TRUE")
				.create();
		mbox = MailboxManager.getInstance().getMailboxByAccount(account);
		conn = DbPool.getConnection(mbox);
	}

	@AfterEach
	void tearDown() {
		DbPool.quietClose(conn);
	}

	@Test
	void countsOnlyCurrentVersionsOfRequestedItems() throws Exception {
		Message current = TestUtil.addMessage(mbox, "current");
		Message old = TestUtil.addMessage(mbox, "old");

		int rows = countMailItems(idRevs(current.getId(), CURRENT_VERSION, old.getId(), 3));

		assertEquals(1, rows);
	}

	@Test
	void countsNothingWhenNoCurrentVersionIsRequested() throws Exception {
		Message message = TestUtil.addMessage(mbox, "message");

		int rows = countMailItems(idRevs(message.getId(), 2));

		assertEquals(0, rows);
	}

	@Test
	void deletesCurrentVersionFromDumpster() throws Exception {
		Message message = moveToDumpster(TestUtil.addMessage(mbox, "message"));

		DbBlobConsistency.delete(conn, mbox, idRevs(message.getId(), CURRENT_VERSION));

		assertEquals(0, countDumpsterItems(idRevs(message.getId(), CURRENT_VERSION)));
	}

	@Test
	void keepsDumpsterWhenNoCurrentVersionIsRequested() throws Exception {
		Message message = moveToDumpster(TestUtil.addMessage(mbox, "message"));

		DbBlobConsistency.delete(conn, mbox, idRevs(message.getId(), 2));

		assertEquals(1, countDumpsterItems(idRevs(message.getId(), CURRENT_VERSION)));
	}

	@Test
	void exportsCurrentVersionsToFile() throws Exception {
		Message message = TestUtil.addMessage(mbox, "exported subject");
		String path = "/tmp/" + UUID.randomUUID() + ".txt";

		DbBlobConsistency.export(conn, mbox, DbMailItem.TABLE_MAIL_ITEM, "id",
				idRevs(message.getId(), CURRENT_VERSION), path);

		assertTrue(readServerFile(path).contains("exported subject"));
	}

	private Message moveToDumpster(Message message) throws Exception {
		new MailboxItems(mbox).delete(null, message.getId(), MailItem.Type.MESSAGE, null);
		return message;
	}

	private int countMailItems(Multimap<Integer, Integer> idRevs) throws Exception {
		return DbBlobConsistency.getNumRows(conn, mbox, DbMailItem.TABLE_MAIL_ITEM, "id", idRevs);
	}

	private int countDumpsterItems(Multimap<Integer, Integer> idRevs) throws Exception {
		return DbBlobConsistency.getNumRows(conn, mbox, DbMailItem.TABLE_MAIL_ITEM_DUMPSTER, "id", idRevs);
	}

	private String readServerFile(String path) throws Exception {
		try (PreparedStatement stmt = conn.prepareStatement("SELECT CAST(LOAD_FILE(?) AS CHAR)")) {
			stmt.setString(1, path);
			try (ResultSet rs = stmt.executeQuery()) {
				rs.next();
				return String.valueOf(rs.getString(1));
			}
		}
	}

	private static Multimap<Integer, Integer> idRevs(int... idVersionPairs) {
		Multimap<Integer, Integer> idRevs = HashMultimap.create();
		for (int i = 0; i < idVersionPairs.length; i += 2) {
			idRevs.put(idVersionPairs[i], idVersionPairs[i + 1]);
		}
		return idRevs;
	}
}
