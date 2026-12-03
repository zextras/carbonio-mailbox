// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mailbox.ContactConstants;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mime.ParsedContact;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxContactTest extends MailboxTestSuite {

  private static final int CONTACTS_PER_WORKER = 20;

  private Mailbox mailbox;
  private MailboxContact contacts;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    account.setBatchedIndexingSize(Integer.MAX_VALUE);
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    contacts = new MailboxContact(mailbox);
  }

  @Test
  void keepsMailboxAndFolderCountersExactWhenSameUserCreatesContactsConcurrently()
      throws Exception {
    int contactsBefore = mailbox.getContactCount();
    long sizeBefore = mailbox.getSize();
    Map<Integer, Long> created = Collections.synchronizedMap(new HashMap<>());

    Concurrently.run(createContacts("first", created), createContacts("second", created));

    long createdSize = created.values().stream().mapToLong(Long::longValue).sum();
    int count = 2 * CONTACTS_PER_WORKER;
    assertEquals(count, created.size(), "distinct contact ids");
    assertEquals(contactsBefore + count, mailbox.getContactCount(), "mailbox contacts");
    assertEquals(sizeBefore + createdSize, mailbox.getSize(), "mailbox size");
    mailbox.purge(MailItem.Type.FOLDER);
    Folder folder = new MailboxFolders(mailbox).getFolderById(null, Mailbox.ID_FOLDER_CONTACTS);
    assertEquals(count, folder.getItemCount(), "items in contacts folder");
    assertEquals(createdSize, folder.getTotalSize(), "size of contacts folder");
  }

  private Callable<Void> createContacts(String prefix, Map<Integer, Long> created) {
    return () -> {
      for (int i = 0; i < CONTACTS_PER_WORKER; i++) {
        Map<String, Object> fields = new HashMap<>();
        fields.put(ContactConstants.A_email, prefix + i + "@test.com");
        Contact contact =
            contacts.createContact(
                null, new ParsedContact(fields), Mailbox.ID_FOLDER_CONTACTS, null);
        created.put(contact.getId(), contact.getSize());
      }
      return null;
    };
  }
}
