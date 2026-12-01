// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.datasource.imap;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.zimbra.cs.mailclient.imap.ListData;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ImapUtilTest {

    private List<ListData> folders = new ArrayList<ListData>();

    @BeforeEach
    public void preTest() {
        folders.clear();
        folders.add(new ListData("INBOX", '/'));
        folders.add(new ListData("Inbox", '/'));    //dup
        folders.add(new ListData("Inbox/sub", '/'));
        folders.add(new ListData("Personal", '/'));
        folders.add(new ListData("Receipts", '/'));
        folders.add(new ListData("Travel", '/'));
        folders.add(new ListData("Work", '/'));
        folders.add(new ListData("[Gmail]", '/'));
        folders.add(new ListData("[Gmail]/All Mail", '/'));
        folders.add(new ListData("[Gmail]/Drafts", '/'));
        folders.add(new ListData("[Gmail]/Sent Mail", '/'));
        folders.add(new ListData("[Gmail]/Spam", '/'));
        folders.add(new ListData("[Gmail]/Starred", '/'));
        folders.add(new ListData("[Gmail]/Trash", '/'));
        folders.add(new ListData("Inbox/a", '/'));
        folders.add(new ListData("Inbox/b", '/'));
        folders.add(new ListData("Inbox/c", '/'));
        folders.add(new ListData("travel", '/'));   //different from Travel
    }

 @Test
 void testSortFolders() {
  List<ListData> result = ImapUtil.sortFolders(this.folders);
  assertEquals(result.size(), this.folders.size() - 1); //dup of "INBOX"
  this.folders.add(new ListData("INbox/t/a", '/'));
  this.folders.add(new ListData("INBox/t/a", '/'));
  result = ImapUtil.sortFolders(this.folders);
  assertEquals(result.size(), this.folders.size() - 1);

  folders.add(new ListData("INBox/T/a", '/'));
  folders.add(new ListData("INBox/T/A", '/'));
  result = ImapUtil.sortFolders(this.folders);
  assertEquals(result.size(), this.folders.size() - 1);
 }

 @Test
 void testComparator() {
  List<ListData> result = ImapUtil.sortFolders(this.folders);
  assertEquals("Inbox/sub", result.get(1).getMailbox());
  assertEquals("Inbox/a", result.get(4).getMailbox());
 }

 @Test
 void testInboxInferiorsFollowInbox() {
  List<ListData> result =
      ImapUtil.sortFolders(
          List.of(new ListData("abc", '/'), new ListData("inbox/aa", '/'), new ListData("inbox", '/')));
  assertEquals(
      List.of("inbox", "inbox/aa", "abc"),
      result.stream().map(ListData::getMailbox).toList());
 }

 @Test
 void testInboxInferiorWithoutInboxAddsDefaultInbox() {
  List<ListData> result =
      ImapUtil.sortFolders(List.of(new ListData("abc", '/'), new ListData("inbox/aa", '/')));
  assertEquals(
      List.of("INBOX", "inbox/aa", "abc"),
      result.stream().map(ListData::getMailbox).toList());
 }
}
