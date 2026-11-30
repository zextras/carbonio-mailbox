// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.filter;

import static org.junit.jupiter.api.Assertions.*;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.filter.jsieve.ListTest;
import com.zimbra.cs.mailbox.DeliveryContext;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxMail;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.service.util.ItemId;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Unit test for {@link ListTest}.
 *
 * @author ysasaki
 */
public final class ListTestTest extends MailboxTestSuite {


	@Test
	void test() throws Exception {
		Account account = createAccount().create();
		RuleManager.clearCachedRules(account);
		account.setMailSieveScript("if list { tag \"list\"; }");
		Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(account);

		// X-Zimbra-DL header exists
		List<ItemId> ids = RuleManager.applyRulesToIncomingMessage(new OperationContext(mbox), mbox,
				new ParsedMessage(
						"From: sender@zimbra.com\nX-Zimbra-DL: list@zimbra.com\nSubject: test".getBytes(),
						false),
				0, account.getName(), new DeliveryContext(), Mailbox.ID_FOLDER_INBOX, true);
		assertEquals(1, ids.size());
		Message msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
		assertEquals("list", msg.getTags()[0]);

		// List-Id header exists
		ids = RuleManager.applyRulesToIncomingMessage(new OperationContext(mbox), mbox,
				new ParsedMessage(
						"From: sender@zimbra.com\nList-Id: list.zimbra.com\nSubject: test".getBytes(), false),
				0, account.getName(), new DeliveryContext(), Mailbox.ID_FOLDER_INBOX, true);
		assertEquals(1, ids.size());
		msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
		assertEquals("list", msg.getTags()[0]);
	}

}
