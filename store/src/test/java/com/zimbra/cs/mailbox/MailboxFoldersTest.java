// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mailbox.FolderStore;
import com.zimbra.common.mailbox.GrantGranteeType;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.index.SortBy;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxFoldersTest extends MailboxTestSuite {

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
            null, "/news", new Folder.FolderOptions().setUrl("https://feeds.test.com/old"));

    folders.setFolderUrl(null, folder.getId(), "https://feeds.test.com/new");

    assertEquals("https://feeds.test.com/new", reload(folder).getUrl());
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

  private Folder createFolder(String name) throws Exception {
    return folders.createFolder(null, "/" + name, new Folder.FolderOptions());
  }

  private Folder reload(Folder folder) throws Exception {
    return folders.getFolderById(null, folder.getId());
  }
}
