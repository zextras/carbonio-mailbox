// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mailbox.FolderStore;
import com.zimbra.common.mailbox.GrantGranteeType;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.datasource.DataSourceTask;
import com.zimbra.cs.db.DbScheduledTask;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mime.ParsedMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxFoldersTest extends MailboxTestSuite {

  private static final int MESSAGES_PER_WORKER = 20;
  private static final int TOGGLES_PER_MESSAGE = 21;

  private Mailbox mailbox;
  private MailboxFolders folders;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    folders = new MailboxFolders(mailbox);
  }

  @Test
  void changesDefaultView() throws Exception {
    Folder folder = createFolder("projects");

    folders.setFolderDefaultView(null, folder.getId(), MailItem.Type.CONTACT);

    assertEquals(MailItem.Type.CONTACT, reload(folder).getDefaultView());
  }

  @Test
  void changesSubscriptionUrl() throws Exception {
    Folder folder =
        folders.createFolder(
            null, "/holidays", calendarOptions().setUrl("https://calendar.test.com/old.ics"));

    folders.setFolderUrl(null, folder.getId(), "https://calendar.test.com/new.ics");

    assertEquals("https://calendar.test.com/new.ics", reload(folder).getUrl());
  }

  @Test
  void schedulesSyncForSubscribedCalendar() throws Exception {
    folders.createFolder(
        null,
        "holidays",
        Mailbox.ID_FOLDER_USER_ROOT,
        calendarOptions().setUrl("https://calendar.test.com/holidays.ics"));

    assertEquals(
        1, DbScheduledTask.getTasks(DataSourceTask.class.getName(), mailbox.getId()).size());
  }

  @Test
  void dropsUrlOnNewMailFolder() throws Exception {
    Folder.FolderOptions options =
        new Folder.FolderOptions()
            .setDefaultView(MailItem.Type.MESSAGE)
            .setUrl("https://feeds.test.com/news");

    Folder byName = folders.createFolder(null, "news", Mailbox.ID_FOLDER_USER_ROOT, options);
    Folder byPath = folders.createFolder(null, "/archive/news", options);

    assertEquals("", reload(byName).getUrl());
    assertEquals("", reload(byPath).getUrl());
    assertEquals(
        0, DbScheduledTask.getTasks(DataSourceTask.class.getName(), mailbox.getId()).size());
  }

  @Test
  void rejectsFeedImportIntoMailFolder() throws Exception {
    Folder folder = createFolder("news");

    ServiceException exception =
        assertThrows(
            ServiceException.class,
            () -> folders.importFeed(null, folder.getId(), "https://feeds.test.com/news", false));

    assertEquals(ServiceException.INVALID_REQUEST, exception.getCode());
  }

  @Test
  void changesWebOfflineSyncDays() throws Exception {
    Folder folder = createFolder("projects");

    folders.setFolderWebOfflineSyncDays(null, folder.getId(), 7);

    assertEquals(7, reload(folder).getWebOfflineSyncDays());
  }

  @Test
  void changesSearchFolderQuery() throws Exception {
    SearchFolder search =
        folders.createSearchFolder(
            null, Mailbox.ID_FOLDER_USER_ROOT, "unread", "is:unread", "message", "dateDesc", 0,
            (byte) 0);

    folders.modifySearchFolder(null, search.getId(), "is:flagged", "conversation", "dateAsc");

    SearchFolder modified = folders.getSearchFolderById(null, search.getId());
    assertEquals("is:flagged", modified.getQuery());
    assertEquals("conversation", modified.getReturnTypes());
    assertEquals("dateAsc", modified.getSortField());
  }

  @Test
  void subscribesAndUnsubscribesFolder() throws Exception {
    Folder folder = createFolder("projects");

    folders.flagFolderAsSubscribed(null, folder);
    boolean subscribed = reload(folder).isIMAPSubscribed();
    folders.flagFolderAsUnsubscribed(null, folder);

    assertTrue(subscribed);
    assertFalse(reload(folder).isIMAPSubscribed());
  }

  @Test
  void grantsFolderAccessToUser() throws Exception {
    Folder folder = createFolder("projects");
    Account grantee = createAccount().create();

    folders.modifyFolderGrant(null, folder, GrantGranteeType.usr, grantee.getId(), "r", null);

    ACL.Grant grant = reload(folder).getACL().getGrants().get(0);
    assertEquals(grantee.getId(), grant.getGranteeId());
    assertEquals(ACL.RIGHT_READ, grant.getGrantedRights());
  }

  @Test
  void listsCreatedFolder() throws Exception {
    Folder folder = createFolder("projects");

    List<Folder> list = folders.getFolderList(null, SortBy.NONE);
    List<FolderStore> hierarchy = folders.getUserRootSubfolderHierarchy(null);

    assertTrue(list.stream().anyMatch(item -> item.getId() == folder.getId()));
    assertTrue(hierarchy.stream().anyMatch(item -> ((Folder) item).getId() == folder.getId()));
  }

  @Test
  void keepsFolderCountsExactWhenSameUserMarksMessagesConcurrently() throws Exception {
    List<Integer> first = addReadMessagesToInbox(MESSAGES_PER_WORKER);
    List<Integer> second = addReadMessagesToInbox(MESSAGES_PER_WORKER);

    Concurrently.run(toggleUnread(first), toggleUnread(second));

    int expected = 2 * MESSAGES_PER_WORKER;
    assertFolderCounts(expected, expected, inbox());
    mailbox.purge(MailItem.Type.FOLDER);
    assertFolderCounts(expected, expected, inbox());
  }

  @Test
  void givesEachConcurrentWriteItsOwnChangeNumber() throws Exception {
    List<Integer> first = addReadMessagesToInbox(MESSAGES_PER_WORKER);
    List<Integer> second = addReadMessagesToInbox(MESSAGES_PER_WORKER);
    int before = mailbox.getLastChangeID();

    Concurrently.run(toggleUnread(first), toggleUnread(second));

    int writes = 2 * MESSAGES_PER_WORKER * TOGGLES_PER_MESSAGE;
    assertEquals(before + writes, mailbox.getLastChangeID());
  }

  @Test
  void keepsFolderHighestModseqAtLastChangeWhenSameUserMarksMessagesConcurrently()
      throws Exception {
    List<Integer> first = addReadMessagesToInbox(MESSAGES_PER_WORKER);
    List<Integer> second = addReadMessagesToInbox(MESSAGES_PER_WORKER);

    Concurrently.run(toggleUnread(first), toggleUnread(second));

    int lastChange = mailbox.getLastChangeID();
    assertEquals(lastChange, inbox().getImapMODSEQ());
    mailbox.purge(MailItem.Type.FOLDER);
    assertEquals(lastChange, inbox().getImapMODSEQ());
  }

  private Callable<Void> toggleUnread(List<Integer> messageIds) {
    MailboxTags tags = new MailboxTags(mailbox);
    return () -> {
      for (int round = 0; round < TOGGLES_PER_MESSAGE; round++) {
        boolean unread = round % 2 == 0;
        for (int messageId : messageIds) {
          tags.alterTag(null, messageId, MailItem.Type.MESSAGE, Flag.FlagInfo.UNREAD, unread, null);
        }
      }
      return null;
    };
  }

  private List<Integer> addReadMessagesToInbox(int count) throws Exception {
    List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      ParsedMessage parsedMessage =
          new ParsedMessage(
              ("From: sender@test.com\r\nTo: rcpt@test.com\r\nSubject: message "
                      + System.nanoTime())
                  .getBytes(),
              false);
      DeliveryOptions options = new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX);
      ids.add(new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null).getId());
    }
    return ids;
  }

  private Folder inbox() throws Exception {
    return folders.getFolderById(null, Mailbox.ID_FOLDER_INBOX);
  }

  private static void assertFolderCounts(int items, int unread, Folder folder) {
    assertEquals(items, folder.getItemCount(), "items in folder");
    assertEquals(unread, folder.getUnreadCount(), "unread items in folder");
  }

  private Folder createFolder(String name) throws Exception {
    return folders.createFolder(null, "/" + name, new Folder.FolderOptions());
  }

  private static Folder.FolderOptions calendarOptions() {
    return new Folder.FolderOptions().setDefaultView(MailItem.Type.APPOINTMENT);
  }

  private Folder reload(Folder folder) throws Exception {
    return folders.getFolderById(null, folder.getId());
  }
}
