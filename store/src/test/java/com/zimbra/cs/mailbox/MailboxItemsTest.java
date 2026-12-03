// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mime.ParsedMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxItemsTest extends MailboxTestSuite {

  private static final int MESSAGES = 40;

  private Account account;
  private Mailbox mailbox;
  private MailboxItems items;

  @BeforeEach
  void setUp() throws Exception {
    account = createAccount().create();
    account.setDumpsterEnabled(true);
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    items = new MailboxItems(mailbox);
  }

  @Test
  void returnsRevisionsOfDeletedItemFromDumpster() throws Exception {
    Message message = addMessageToInbox();
    items.delete(null, message.getId(), MailItem.Type.MESSAGE);

    List<MailItem> revisions =
        items.getDumpsterAllRevisions(null, message.getId(), MailItem.Type.MESSAGE);

    assertEquals(List.of(message.getId()), idsOf(revisions));
  }

  @Test
  void returnsCurrentItemAsOnlyRevision() throws Exception {
    Message message = addMessageToInbox();

    List<MailItem> revisions = items.getAllRevisions(null, message.getId(), MailItem.Type.MESSAGE);

    assertEquals(List.of(message.getId()), idsOf(revisions));
  }

  @Test
  void returnsRevisionOnlyForItsVersion() throws Exception {
    Message message = addMessageToInbox();
    int version = message.getVersion();

    MailItem current = items.getItemRevision(null, message.getId(), MailItem.Type.MESSAGE, version);
    MailItem other =
        items.getItemRevision(null, message.getId(), MailItem.Type.MESSAGE, version + 1);

    assertEquals(message.getId(), current.getId());
    assertNull(other);
  }

  @Test
  void returnsRevisionOfDeletedItemFromDumpster() throws Exception {
    Message message = addMessageToInbox();
    int version = message.getVersion();
    items.delete(null, message.getId(), MailItem.Type.MESSAGE);

    MailItem revision =
        items.getDumpsterItemRevision(null, message.getId(), MailItem.Type.MESSAGE, version);

    assertEquals(message.getId(), revision.getId());
  }

  @Test
  void findsItemByUuid() throws Exception {
    Folder folder =
        new MailboxFolders(mailbox).createFolder(null, "/projects", new Folder.FolderOptions());

    MailItem found = items.getItemByUuid(null, folder.getUuid(), MailItem.Type.FOLDER);

    assertEquals(folder.getId(), found.getId());
  }

  @Test
  void changesItemDate() throws Exception {
    Message message = addMessageToInbox();
    long date = 1_000_000_000_000L;

    items.setDate(null, message.getId(), MailItem.Type.MESSAGE, date);

    assertEquals(date, mailbox.getItemById(null, message.getId(), MailItem.Type.MESSAGE).getDate());
  }

  @Test
  void copiesItemsToTargetFolder() throws Exception {
    Message first = addMessageToInbox();
    Message second = addMessageToInbox();

    List<String> copiedIds =
        items.copyItemAction(
            new OperationContext(account),
            identifierOf(Mailbox.ID_FOLDER_SENT),
            List.of(identifierOf(first.getId()), identifierOf(second.getId())));

    assertEquals(2, copiedIds.size());
    for (String copiedId : copiedIds) {
      MailItem copy = mailbox.getItemById(null, Integer.parseInt(copiedId), MailItem.Type.MESSAGE);
      assertEquals(Mailbox.ID_FOLDER_SENT, copy.getFolderId());
    }
  }

  @Test
  void returnsItemsByIdentifier() throws Exception {
    Message first = addMessageToInbox();
    Message second = addMessageToInbox();

    List<ZimbraMailItem> found =
        items.getItemsById(
            null, List.of(identifierOf(first.getId()), identifierOf(second.getId())));

    assertEquals(
        List.of(first.getId(), second.getId()),
        found.stream().map(item -> ((MailItem) item).getId()).toList());
  }

  @Test
  void keepsFolderCountsExactWhenSameUserMovesAndReadsMessagesConcurrently() throws Exception {
    account.setBatchedIndexingSize(Integer.MAX_VALUE);
    Folder moved =
        new MailboxFolders(mailbox).createFolder(null, "/moved", new Folder.FolderOptions());
    List<Integer> ids = addUnreadMessagesToInbox(MESSAGES);

    Concurrently.run(moveTo(ids, moved.getId()), markRead(ids));

    assertFolderCounts(Mailbox.ID_FOLDER_INBOX, 0, 0);
    assertFolderCounts(moved.getId(), MESSAGES, 0);
    mailbox.purge(MailItem.Type.FOLDER);
    assertFolderCounts(Mailbox.ID_FOLDER_INBOX, 0, 0);
    assertFolderCounts(moved.getId(), MESSAGES, 0);
  }

  @Test
  void keepsConversationUnreadExactWhenSameUserReadsItsMessagesConcurrently() throws Exception {
    account.setBatchedIndexingSize(Integer.MAX_VALUE);
    List<Integer> ids = addUnreadRepliesToInbox(MESSAGES);
    int half = MESSAGES / 2;

    Concurrently.run(markRead(ids.subList(0, half)), markRead(ids.subList(half, MESSAGES)));

    MailboxMail mail = new MailboxMail(mailbox);
    int conversationId = mail.getMessageById(null, ids.get(0)).getConversationId();
    assertEquals(0, mail.getConversationById(null, conversationId).getUnreadCount(), "cached");
    mailbox.purge(MailItem.Type.CONVERSATION);
    mailbox.purge(MailItem.Type.MESSAGE);
    assertEquals(0, mail.getConversationById(null, conversationId).getUnreadCount(), "stored");
    assertFolderCounts(Mailbox.ID_FOLDER_INBOX, MESSAGES, 0);
  }

  private Callable<Void> moveTo(List<Integer> ids, int folderId) {
    return () -> {
      for (int id : ids) {
        items.move(null, id, MailItem.Type.MESSAGE, folderId);
      }
      return null;
    };
  }

  private Callable<Void> markRead(List<Integer> ids) {
    return () -> {
      for (int id : ids) {
        new MailboxTags(mailbox)
            .alterTag(null, id, MailItem.Type.MESSAGE, Flag.FlagInfo.UNREAD, false, null);
      }
      return null;
    };
  }

  private void assertFolderCounts(int folderId, int items, int unread) throws Exception {
    Folder folder = new MailboxFolders(mailbox).getFolderById(null, folderId);
    assertEquals(items, folder.getItemCount(), "items in " + folder.getName());
    assertEquals(unread, folder.getUnreadCount(), "unread in " + folder.getName());
  }

  private List<Integer> addUnreadMessagesToInbox(int count) throws Exception {
    List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      ids.add(addUnread("Message-ID: <m" + i + "@test.com>\r\nSubject: message " + i).getId());
    }
    return ids;
  }

  private List<Integer> addUnreadRepliesToInbox(int count) throws Exception {
    List<Integer> ids = new ArrayList<>();
    ids.add(addUnread("Message-ID: <parent@test.com>\r\nSubject: hello").getId());
    for (int i = 1; i < count; i++) {
      ids.add(
          addUnread(
                  "Message-ID: <r"
                      + i
                      + "@test.com>\r\nIn-Reply-To: <parent@test.com>\r\nSubject: Re: hello")
              .getId());
    }
    return ids;
  }

  private Message addUnread(String headers) throws Exception {
    ParsedMessage parsedMessage =
        new ParsedMessage(
            ("From: sender@test.com\r\nTo: rcpt@test.com\r\n" + headers + "\r\n\r\nbody")
                .getBytes(),
            false);
    DeliveryOptions options =
        new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX).setFlags(Flag.BITMASK_UNREAD);
    return new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null);
  }

  private Message addMessageToInbox() throws Exception {
    ParsedMessage parsedMessage =
        new ParsedMessage("From: sender@test.com\r\nTo: rcpt@test.com".getBytes(), false);
    DeliveryOptions options = new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX);
    return new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null);
  }

  private ItemIdentifier identifierOf(int id) {
    return ItemIdentifier.fromAccountIdAndItemId(account.getId(), id);
  }

  private static List<Integer> idsOf(List<MailItem> mailItems) {
    return mailItems.stream().map(MailItem::getId).toList();
  }
}
