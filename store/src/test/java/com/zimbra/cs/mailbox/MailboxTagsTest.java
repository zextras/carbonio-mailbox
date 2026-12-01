// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mime.ParsedMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxTagsTest extends MailboxTestSuite {

  private static final String TAG_NAME = "work";
  private static final int MESSAGES_PER_WORKER = 20;
  private static final int TOGGLES_PER_MESSAGE = 21;

  private Mailbox mailbox;
  private MailboxTags tags;
  private ExecutorService executor;

  @BeforeEach
  void setUp() throws Exception {
    Account account = createAccount().create();
    mailbox = MailboxManager.getInstance().getMailboxByAccountId(account.getId());
    tags = new MailboxTags(mailbox);
    tags.createTag(null, TAG_NAME, (byte) 0);
    executor = Executors.newFixedThreadPool(2);
  }

  @AfterEach
  void tearDown() {
    executor.shutdownNow();
  }

  @Test
  void keepsTagCountsExactWhenSameUserTagsConcurrently() throws Exception {
    List<Integer> first = addUnreadMessages(MESSAGES_PER_WORKER);
    List<Integer> second = addUnreadMessages(MESSAGES_PER_WORKER);

    runConcurrently(toggleTag(first), toggleTag(second));

    int expected = 2 * MESSAGES_PER_WORKER;
    assertTagCounts(expected, tags.getTagByName(null, TAG_NAME));
    mailbox.purge(MailItem.Type.TAG);
    assertTagCounts(expected, tags.getTagByName(null, TAG_NAME));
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

  private void runConcurrently(Callable<Void> first, Callable<Void> second) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Void>> results = new ArrayList<>();
    for (Callable<Void> work : List.of(first, second)) {
      results.add(
          executor.submit(
              () -> {
                start.await();
                return work.call();
              }));
    }
    start.countDown();
    for (Future<Void> result : results) {
      result.get();
    }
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
