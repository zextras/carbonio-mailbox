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
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxItemsTest extends MailboxTestSuite {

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
