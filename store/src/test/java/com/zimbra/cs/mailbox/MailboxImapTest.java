// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mime.ParsedMessage;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxImapTest extends MailboxTestSuite {

  private Mailbox mailbox;
  private MailboxImap imap;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    imap = new MailboxImap(mailbox);
    imap.beginTrackingImap();
  }

  @Test
  void findsItemByImapUid() throws Exception {
    Message message = addMessage(Mailbox.ID_FOLDER_INBOX);

    MailItem found = imap.getItemByImapId(null, message.getImapUid(), Mailbox.ID_FOLDER_INBOX);

    assertEquals(message.getId(), found.getId());
  }

  @Test
  void resetGivesNewImapUidsThatFindTheItems() throws Exception {
    Message message = addMessage(Mailbox.ID_FOLDER_INBOX);
    int oldUid = message.getImapUid();

    List<Integer> newUids = imap.resetImapUid(null, List.of(message.getId()));

    int newUid = newUids.get(0);
    assertNotEquals(oldUid, newUid);
    assertEquals(
        message.getId(), imap.getItemByImapId(null, newUid, Mailbox.ID_FOLDER_INBOX).getId());
  }

  @Test
  void recordingImapSessionClearsRecentMessages() throws Exception {
    addMessage(Mailbox.ID_FOLDER_INBOX);
    addMessage(Mailbox.ID_FOLDER_INBOX);
    int recentBefore = imap.getImapRecent(null, Mailbox.ID_FOLDER_INBOX);

    imap.recordImapSession(Mailbox.ID_FOLDER_INBOX);

    assertEquals(2, recentBefore);
    assertEquals(0, imap.getImapRecent(null, Mailbox.ID_FOLDER_INBOX));
    assertEquals(
        mailbox.getLastItemId(), imap.getImapRecentCutoff(null, Mailbox.ID_FOLDER_INBOX));
  }

  @Test
  void returnsOnlyItemsModifiedInFolderSinceLastSync() throws Exception {
    int lastSync = mailbox.getLastChangeID();
    Message inInbox = addMessage(Mailbox.ID_FOLDER_INBOX);
    addMessage(Mailbox.ID_FOLDER_SENT);

    List<Integer> modified =
        imap.getIdsOfModifiedItemsInFolder(null, lastSync, Mailbox.ID_FOLDER_INBOX);

    assertEquals(List.of(inInbox.getId()), modified);
  }

  private Message addMessage(int folderId) throws Exception {
    ParsedMessage parsedMessage =
        new ParsedMessage("From: sender@test.com\r\nTo: rcpt@test.com".getBytes(), false);
    DeliveryOptions options = new DeliveryOptions().setFolderId(folderId);
    return new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null);
  }
}
