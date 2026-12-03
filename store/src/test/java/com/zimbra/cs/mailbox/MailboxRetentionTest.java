// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.mime.ParsedMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxRetentionTest extends MailboxTestSuite {

  private Mailbox mailbox;
  private MailboxRetention retention;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    account.setDumpsterEnabled(true);
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    retention = new MailboxRetention(mailbox);
  }

  @Test
  void deletesOneItemFromDumpster() throws Exception {
    Message deleted = addMessageAndDelete();
    Message kept = addMessageAndDelete();

    int count = retention.deleteFromDumpster(null, new int[] {deleted.getId()});

    assertEquals(1, count);
    assertNotInDumpster(deleted);
    assertEquals(kept.getId(), dumpsterItem(kept).getId());
  }

  @Test
  void emptiesDumpster() throws Exception {
    Message first = addMessageAndDelete();
    Message second = addMessageAndDelete();

    int count = retention.emptyDumpster(null);

    assertEquals(2, count);
    assertNotInDumpster(first);
    assertNotInDumpster(second);
  }

  private Message addMessageAndDelete() throws Exception {
    ParsedMessage parsedMessage =
        new ParsedMessage("From: sender@test.com\r\nTo: rcpt@test.com".getBytes(), false);
    DeliveryOptions options = new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX);
    Message message = new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null);
    new MailboxItems(mailbox).delete(null, message.getId(), MailItem.Type.MESSAGE);
    return message;
  }

  private MailItem dumpsterItem(Message message) throws Exception {
    return mailbox.getDumpsterItemById(null, message.getId(), MailItem.Type.MESSAGE);
  }

  private void assertNotInDumpster(Message message) {
    assertThrows(NoSuchItemException.class, () -> dumpsterItem(message));
  }
}
