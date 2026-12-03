// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zimbra.cs.redolog.op;

import static org.junit.jupiter.api.Assertions.*;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mime.MimeConstants;
import com.zimbra.common.util.ByteUtil;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxMail;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.MailboxTestUtil;
import com.zimbra.cs.mailbox.Message;
import javax.mail.util.ByteArrayDataSource;
import org.junit.jupiter.api.Test;

public class CreateMessageTest extends MailboxTestSuite {

	private Mailbox createTestMailbox() throws Exception {
		Account account = createAccount().create();
		return MailboxManager.getInstance().getMailboxByAccount(account);
	}

	private CreateMessage createTestMessageRedoableOp(Mailbox mailbox) throws Exception {
		final byte[] rawMessage = ByteUtil.getContent(MailboxTestUtil.generateMessage("test").getRawInputStream(), 0);
		final long msgSize = rawMessage.length;
		final CreateMessage op = new CreateMessage(mailbox.getId() /* mailboxId */, "rcpt@example.com",
				false /* shared */, "message digest",
				msgSize /* msgSize */, 6 /* folderId */,
				true /* noICal */, 0 /* flags */,
				new String[]{"tag"});
		op.setMessageBodyInfo(new ByteArrayDataSource(rawMessage, MimeConstants.CT_MESSAGE_RFC822), msgSize);
		op.setMessageId(-1);
		op.setConvId(-1);
		return op;
	}

	@Test
	void startSetsTimestamp() throws Exception {
		final CreateMessage op = createTestMessageRedoableOp(createTestMailbox());
		assertEquals(-1, op.mReceivedDate, "receivedDate != -1 before start");
		op.start(7);
		assertEquals(7, op.mReceivedDate, "receivedDate != 7");
		assertEquals(7, op.getTimestamp(), "timestamp != 7");
	}

	@Test
	void redo() throws Exception {
		final Mailbox testMailbox = createTestMailbox();
		final CreateMessage op = createTestMessageRedoableOp(testMailbox);
		op.redo();

		// Look in the mailbox and see if the message is there.
		Message msg =
				new MailboxMail(testMailbox).getMessageById(op.getOperationContext(), testMailbox.getLastItemId());
		assertEquals("test", msg.getSubject(), "subject != test");
		assertEquals("Bob Evans <bob@example.com>", msg.getSender(), "sender != bob@example.com");
		assertEquals(6, msg.getFolderId(), "folderId != 6");
	}
}
