// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.imap;

import static org.junit.jupiter.api.Assertions.*;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ImapPathTest extends MailboxTestSuite {

	private Account acct;

	@BeforeEach
	void setUp() throws Exception {
		acct = createAccount().create();
	}

	@AfterEach
	void tearDown() throws Exception {
		setLocalServerAttr("zimbraImapDisplayMailFoldersOnly", "");
	}

	@Test
	void contactsAndCalendarFoldersAreHiddenEvenIfServerAsksToShowThem() throws Exception {
		setLocalServerAttr("zimbraImapDisplayMailFoldersOnly", "FALSE");
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);

		assertFalse(new ImapPath("Contacts", credentials).isVisible());
		assertFalse(new ImapPath("Calendar", credentials).isVisible());
		assertTrue(new ImapPath("INBOX", credentials).isVisible());
	}

	@Test
	void sentItemsIsHiddenForWindowsMobile5() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.WM5);

		assertFalse(new ImapPath(null, "Sent Items", credentials).isValidImapPath());
		assertFalse(new ImapPath(null, "Sent Items/Archive", credentials).isValidImapPath());
		assertTrue(new ImapPath(null, "INBOX", credentials).isValidImapPath());
	}

	private static void setLocalServerAttr(String name, String value) throws Exception {
		Server server = Provisioning.getInstance().getLocalServer();
		Provisioning.getInstance().modifyAttrs(server, Map.of(name, value));
	}


	@Test
	void testWildCardStar() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("*", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '*'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"*\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}

	@Test
	void testWildCardPercent() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("%", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '*'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"%\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}

	@Test
	void testWildCardPercent2() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("%/%", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '*'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"%/%\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}

	@Test
	void testHomeWildCard() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("/home/*", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '/home/*'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"home/*\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}

	@Test
	void testHomePercent() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("/home/%", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '/home/%'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"home/%\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}

	@Test
	void testHomePercent2() throws Exception {
		ImapCredentials credentials = new ImapCredentials(acct, ImapCredentials.EnabledHack.NONE);
		ImapPath i4Path = new ImapPath("/home/%/%", credentials, ImapPath.Scope.UNPARSED);
		assertNotNull(i4Path, "Should be able to instantiate ImapPath for '/home/%/%'");
		String owner = i4Path.getOwner();
		assertNull(owner, "owner part of the path should be null. Was " + owner);
		assertTrue(i4Path.belongsTo(credentials),
				"belongsTo should return TRUE with same credentials as were passed to the constructor");
		assertEquals(acct.toString(), i4Path.getOwnerAccount().toString(), "Incorrect owner account");
		assertEquals("\"home/%/%\"", i4Path.asUtf7String(), "Incorrect UTF7-encoded path");
	}
}
