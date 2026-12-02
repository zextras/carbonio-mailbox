// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mime.ParsedMessage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxTagsTest extends MailboxTestSuite {

  private static final String TAG_NAME = "work";
  private static final int MESSAGES_PER_WORKER = 20;
  private static final int TOGGLES_PER_MESSAGE = 21;
  private static final int TAGS_PER_WORKER = 20;

  private Mailbox mailbox;
  private MailboxTags tags;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    tags = new MailboxTags(mailbox);
    tags.createTag(null, TAG_NAME, (byte) 0);
  }

  @Test
  void keepsTagCountsExactWhenSameUserTagsConcurrently() throws Exception {
    List<Integer> first = addUnreadMessages(MESSAGES_PER_WORKER);
    List<Integer> second = addUnreadMessages(MESSAGES_PER_WORKER);

    Concurrently.run(toggleTag(first), toggleTag(second));

    int expected = 2 * MESSAGES_PER_WORKER;
    assertTagCounts(expected, tags.getTagByName(null, TAG_NAME));
    mailbox.purge(MailItem.Type.TAG);
    assertTagCounts(expected, tags.getTagByName(null, TAG_NAME));
  }

  @Test
  void givesEachConcurrentlyCreatedTagItsOwnId() throws Exception {
    int before = mailbox.getLastItemId();
    Set<Integer> ids = Collections.synchronizedSet(new HashSet<>());

    Concurrently.run(createTags("first", ids), createTags("second", ids));

    int created = 2 * TAGS_PER_WORKER;
    assertEquals(created, ids.size(), "distinct tag ids");
    assertEquals(before + created, mailbox.getLastItemId());
    mailbox.purge(MailItem.Type.TAG);
    for (int i = 0; i < TAGS_PER_WORKER; i++) {
      assertNotNull(tags.getTagByName(null, "first-" + i));
      assertNotNull(tags.getTagByName(null, "second-" + i));
    }
  }

  private Callable<Void> createTags(String prefix, Set<Integer> ids) {
    return () -> {
      for (int i = 0; i < TAGS_PER_WORKER; i++) {
        ids.add(tags.createTag(null, prefix + "-" + i, (byte) 0).getId());
      }
      return null;
    };
  }

  private Callable<Void> toggleTag(List<Integer> messageIds) {
    return () -> {
      for (int round = 0; round < TOGGLES_PER_MESSAGE; round++) {
        boolean add = round % 2 == 0;
        for (int messageId : messageIds) {
          tags.alterTag(null, messageId, MailItem.Type.MESSAGE, TAG_NAME, add, null);
        }
      }
      return null;
    };
  }

  private List<Integer> addUnreadMessages(int count) throws Exception {
    List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      ParsedMessage parsedMessage =
          new ParsedMessage(
              ("From: sender@test.com\r\nTo: rcpt@test.com\r\nSubject: message " + ids.size())
                  .getBytes(),
              false);
      DeliveryOptions options =
          new DeliveryOptions().setFolderId(Mailbox.ID_FOLDER_INBOX).setFlags(Flag.BITMASK_UNREAD);
      ids.add(new MailboxMail(mailbox).addMessage(null, parsedMessage, options, null).getId());
    }
    return ids;
  }

  private static void assertTagCounts(int expected, Tag tag) {
    assertEquals(expected, tag.getItemCount(), "tagged items");
    assertEquals(expected, tag.getUnreadCount(), "unread tagged items");
  }
}
