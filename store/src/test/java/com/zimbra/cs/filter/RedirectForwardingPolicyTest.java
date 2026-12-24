// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zimbra.cs.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.DeliveryContext;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxItems;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.service.mail.DirectInsertionMailboxManager;
import com.zimbra.cs.service.util.ItemId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedirectForwardingPolicyTest extends MailboxTestSuite {

	private Account target;

	@BeforeEach
	void setUp() throws Exception {
		target = createAccount().create();
	}

	@Test
	void userFilterDoesNotRedirectWhenForwardingInFiltersIsDisabled() throws Exception {
		Account owner = createOwner(false);
		owner.setMailSieveScript(redirect(""));

		List<ItemId> ids = deliverTo(owner);

		assertEquals(0, inboxCount(target));
		assertEquals(1, ids.size());
		assertEquals(1, inboxCount(owner));
	}

	@Test
	void userFilterDoesNotRedirectCopyWhenForwardingInFiltersIsDisabled() throws Exception {
		Account owner = createOwner(false);
		owner.setMailSieveScript(redirect(":copy "));

		deliverTo(owner);

		assertEquals(0, inboxCount(target));
		assertEquals(1, inboxCount(owner));
	}

	@Test
	void userOutgoingFilterDoesNotRedirectWhenForwardingInFiltersIsDisabled() throws Exception {
		Account owner = createOwner(false);
		owner.setMailOutgoingSieveScript(redirect(":copy "));

		sendFrom(owner);

		assertEquals(0, inboxCount(target));
	}

	@Test
	void userFilterRedirectsWhenForwardingInFiltersIsEnabled() throws Exception {
		Account owner = createOwner(true);
		owner.setMailSieveScript(redirect(""));

		deliverTo(owner);

		assertEquals(1, inboxCount(target));
		assertEquals(0, inboxCount(owner));
	}

	@Test
	void adminFilterStillRedirectsWhenForwardingInFiltersIsDisabled() throws Exception {
		Account owner = createOwner(false);
		owner.setAdminSieveScriptBefore(redirect(":copy "));

		deliverTo(owner);

		assertEquals(1, inboxCount(target));
		assertEquals(1, inboxCount(owner));
	}

	private Account createOwner(boolean forwardingInFiltersEnabled) throws ServiceException {
		Account owner = createAccount()
				.withAttribute(Provisioning.A_zimbraFeatureMailForwardingInFiltersEnabled,
						forwardingInFiltersEnabled ? "TRUE" : "FALSE")
				.create();
		RuleManager.clearCachedRules(owner);
		return owner;
	}

	private String redirect(String option) {
		return "require [\"copy\", \"redirect\"];\nredirect " + option + "\"" + target.getName() + "\";\n";
	}

	private List<ItemId> deliverTo(Account owner) throws Exception {
		Mailbox mbox = mailboxOf(owner);
		return RuleManager.applyRulesToIncomingMessage(new OperationContext(mbox), mbox,
				new ParsedMessage(message(owner).getBytes(), false), 0, owner.getName(),
				new DeliveryContext(), Mailbox.ID_FOLDER_INBOX, true);
	}

	private void sendFrom(Account owner) throws Exception {
		Mailbox mbox = mailboxOf(owner);
		RuleManager.applyRulesToOutgoingMessage(new OperationContext(mbox), mbox,
				new ParsedMessage(message(owner).getBytes(), false), Mailbox.ID_FOLDER_SENT, true, 0, null,
				Mailbox.ID_AUTO_INCREMENT);
	}

	private String message(Account owner) {
		return "From: sender@test.com\nTo: " + owner.getName() + "\nSubject: Test\n\nHello World";
	}

	private int inboxCount(Account account) throws ServiceException {
		List<Integer> ids = new MailboxItems(mailboxOf(account))
				.getItemIds(null, Mailbox.ID_FOLDER_INBOX)
				.getIds(MailItem.Type.MESSAGE);
		return ids == null ? 0 : ids.size();
	}

	private Mailbox mailboxOf(Account account) throws ServiceException {
		return new DirectInsertionMailboxManager().getMailboxByAccount(account);
	}
}
