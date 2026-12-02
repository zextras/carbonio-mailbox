// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.DataSource;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.db.DbDataSource;
import com.zimbra.cs.db.DbDataSource.DataSourceItem;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.soap.admin.type.DataSourceType;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxMailTest extends MailboxTestSuite {

  private static final int MESSAGES_PER_WORKER = 20;

  private Account account;
  private Mailbox mailbox;
  private MailboxMail mail;

  @BeforeEach
  void setUp() throws Exception {
    account = createAccount().create();
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    mail = new MailboxMail(mailbox);
  }

  @Test
  void dedupesCopyOfMessageSentToSelf() throws Exception {
    account.modify(Map.of(Provisioning.A_zimbraPrefDedupeMessagesSentToSelf, "dedupeAll"));
    addSentMessage("<sent@test.com>", "hello");

    assertTrue(mail.dedupeForSelfMsg(parse("<sent@test.com>", "hello")));
    assertFalse(mail.dedupeForSelfMsg(parse("<other@test.com>", "hello")));
  }

  @Test
  void joinsParentConversationWhenSubjectMatches() throws Exception {
    Message parent = addMessage("<parent@test.com>", "hello", Mailbox.ID_FOLDER_INBOX);

    int conversationId =
        mail.getConversationIdFromReferent(
            parse("<reply@test.com>", "Re: hello").getMimeMessage(), parent.getId());

    assertEquals(parent.getConversationId(), conversationId);
  }

  @Test
  void startsNewConversationWhenSubjectChanges() throws Exception {
    Message parent = addMessage("<parent@test.com>", "hello", Mailbox.ID_FOLDER_INBOX);

    int conversationId =
        mail.getConversationIdFromReferent(
            parse("<reply@test.com>", "another topic").getMimeMessage(), parent.getId());

    assertEquals(Mailbox.ID_AUTO_INCREMENT, conversationId);
  }

  @Test
  void findsConversationBySubjectHash() throws Exception {
    addMessage("<first@test.com>", "hello", Mailbox.ID_FOLDER_INBOX);
    Message reply =
        addMessage(
            "<second@test.com>\r\nIn-Reply-To: <first@test.com>",
            "Re: hello",
            Mailbox.ID_FOLDER_INBOX);

    Conversation found = mail.getConversationByHash(null, Mailbox.getHash("hello"));

    assertEquals(reply.getConversationId(), found.getId());
  }

  @Test
  void countsSizeOfImportedMessagesAsDataSourceUsage() throws Exception {
    Folder folder = createFolder("imported");
    DataSource dataSource = createImapDataSource(folder);
    Message message = importMessage(dataSource, folder, "uid-1");

    assertEquals(message.getSize(), mail.getDataSourceUsage(dataSource));
    assertEquals(message.getSize(), mail.getTotalDataSourceUsage());
  }

  @Test
  void marksPurgedImportedMessageByRemoteId() throws Exception {
    Folder folder = createFolder("imported");
    DataSource dataSource = createImapDataSource(folder);
    Message message = importMessage(dataSource, folder, "uid-1");

    mail.purgeDataSourceMessage(null, message, dataSource.getId());

    assertTrue(mail.dataSourceMessageIsPurged(dataSource, "uid-1"));
  }

  @Test
  void keepsMailboxAndInboxCountersExactWhenSameUserReceivesMessagesConcurrently()
      throws Exception {
    account.setBatchedIndexingSize(Integer.MAX_VALUE);
    long sizeBefore = mailbox.getSize();
    Map<Integer, Long> added = Collections.synchronizedMap(new HashMap<>());

    Concurrently.run(
        addMessages("first", "first topic", added), addMessages("second", "second topic", added));

    long addedSize = added.values().stream().mapToLong(Long::longValue).sum();
    int count = 2 * MESSAGES_PER_WORKER;
    assertEquals(count, added.size(), "distinct message ids");
    assertEquals(sizeBefore + addedSize, mailbox.getSize(), "mailbox size");
    mailbox.purge(MailItem.Type.FOLDER);
    Folder inbox = new MailboxFolders(mailbox).getFolderById(null, Mailbox.ID_FOLDER_INBOX);
    assertEquals(count, inbox.getItemCount(), "items in inbox");
    assertEquals(count, inbox.getUnreadCount(), "unread in inbox");
    assertEquals(addedSize, inbox.getTotalSize(), "size of inbox");
  }

  @Test
  void putsRepliesFromTwoThreadsInTheParentConversation() throws Exception {
    account.setBatchedIndexingSize(Integer.MAX_VALUE);
    Message parent = addMessage("<parent@test.com>", "hello", Mailbox.ID_FOLDER_INBOX);
    Map<Integer, Long> added = Collections.synchronizedMap(new HashMap<>());

    Concurrently.run(
        addReplies("first", "parent@test.com", added),
        addReplies("second", "parent@test.com", added));

    mailbox.purge(MailItem.Type.CONVERSATION);
    mailbox.purge(MailItem.Type.MESSAGE);
    Set<Integer> conversations = new HashSet<>();
    conversations.add(mail.getMessageById(null, parent.getId()).getConversationId());
    for (int id : added.keySet()) {
      conversations.add(mail.getMessageById(null, id).getConversationId());
    }
    assertEquals(1, conversations.size(), "conversations " + conversations);
    Conversation conversation = mail.getConversationById(null, conversations.iterator().next());
    assertEquals(2 * MESSAGES_PER_WORKER + 1, conversation.getMessageCount(), "messages in it");
  }

  private Callable<Void> addMessages(String prefix, String subject, Map<Integer, Long> added) {
    return () -> {
      for (int i = 0; i < MESSAGES_PER_WORKER; i++) {
        DeliveryOptions options =
            new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX).setFlags(Flag.BITMASK_UNREAD);
        Message message =
            mail.addMessage(null, parse("<" + prefix + i + "@test.com>", subject + " " + i), options, null);
        added.put(message.getId(), message.getSize());
      }
      return null;
    };
  }

  private Callable<Void> addReplies(String prefix, String parentId, Map<Integer, Long> added) {
    return () -> {
      for (int i = 0; i < MESSAGES_PER_WORKER; i++) {
        Message message =
            addMessage(
                "<" + prefix + i + "@test.com>\r\nIn-Reply-To: <" + parentId + ">",
                "Re: hello",
                Mailbox.ID_FOLDER_INBOX);
        added.put(message.getId(), message.getSize());
      }
      return null;
    };
  }

  private Folder createFolder(String name) throws Exception {
    return new MailboxFolders(mailbox).createFolder(null, "/" + name, new Folder.FolderOptions());
  }

  private DataSource createImapDataSource(Folder folder) throws Exception {
    Map<String, Object> attrs = new HashMap<>();
    attrs.put(Provisioning.A_zimbraDataSourceFolderId, String.valueOf(folder.getId()));
    attrs.put(Provisioning.A_zimbraDataSourceHost, "imap.test.com");
    attrs.put(Provisioning.A_zimbraDataSourcePort, "993");
    attrs.put(Provisioning.A_zimbraDataSourceUsername, "user");
    attrs.put(Provisioning.A_zimbraDataSourcePassword, "secret");
    attrs.put(Provisioning.A_zimbraDataSourceConnectionType, "ssl");
    attrs.put(Provisioning.A_zimbraDataSourceEnabled, "TRUE");
    return Provisioning.getInstance()
        .createDataSource(account, DataSourceType.imap, "imported", attrs);
  }

  private Message importMessage(DataSource dataSource, Folder folder, String remoteId)
      throws Exception {
    Message message = addMessage("<" + remoteId + "@test.com>", "hello", folder.getId());
    DbDataSource.addMapping(
        dataSource, new DataSourceItem(0, folder.getId(), folder.getName(), new Metadata()));
    DbDataSource.addMapping(
        dataSource, new DataSourceItem(folder.getId(), message.getId(), remoteId, new Metadata()));
    return message;
  }

  private void addSentMessage(String messageId, String subject) throws Exception {
    DeliveryOptions options =
        new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_SENT).setFlags(Flag.BITMASK_FROM_ME);
    mail.addMessage(null, parse(messageId, subject), options, null);
  }

  private Message addMessage(String messageId, String subject, int folderId) throws Exception {
    DeliveryOptions options = new DeliveryOptions().setFolderId(folderId);
    return mail.addMessage(null, parse(messageId, subject), options, null);
  }

  private static ParsedMessage parse(String messageId, String subject) throws Exception {
    String raw =
        "From: sender@test.com\r\nTo: rcpt@test.com\r\nMessage-ID: "
            + messageId
            + "\r\nSubject: "
            + subject
            + "\r\n\r\nbody";
    return new ParsedMessage(raw.getBytes(), false);
  }
}
