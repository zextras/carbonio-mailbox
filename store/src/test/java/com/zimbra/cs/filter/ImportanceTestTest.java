// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.filter;

import static org.junit.jupiter.api.Assertions.*;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.util.ArrayUtil;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.DeliveryContext;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxMail;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.service.util.ItemId;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Unit test for {@link com.zimbra.cs.filter.jsieve.ImportanceTest}.
 *
 * @author ysasaki
 */
public final class ImportanceTestTest extends MailboxTestSuite {
  private static Account account;

  @BeforeAll
  public static void init() throws Exception {
    Provisioning prov = Provisioning.getInstance();
    prov.createDomain("zimbra.com", new HashMap<>());
    account = prov.createAccount("test@zimbra.com", "secret", new HashMap<>());
  }

  @Test
  void testImportant() throws Exception {
    RuleManager.clearCachedRules(account);
    account.setMailSieveScript("if importance \"high\" { tag \"important\"; }");
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(account);

    List<ItemId> ids =
        RuleManager.applyRulesToIncomingMessage(
            new OperationContext(mbox),
            mbox,
            new ParsedMessage("From: sender@zimbra.com\nImportance: High".getBytes(), false),
            0,
            account.getName(),
            new DeliveryContext(),
            Mailbox.ID_FOLDER_INBOX,
            true);
    assertEquals(1, ids.size());
    Message msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
    assertEquals("important", ArrayUtil.getFirstElement(msg.getTags()));

    ids =
        RuleManager.applyRulesToIncomingMessage(
            new OperationContext(mbox),
            mbox,
            new ParsedMessage("From: sender@zimbra.com\nX-Priority: 1".getBytes(), false),
            0,
            account.getName(),
            new DeliveryContext(),
            Mailbox.ID_FOLDER_INBOX,
            true);
    assertEquals(1, ids.size());
    msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
    assertEquals("important", ArrayUtil.getFirstElement(msg.getTags()));
  }

  @Test
  void testLowPriority() throws Exception {
    RuleManager.clearCachedRules(account);
    account.setMailSieveScript("if importance \"low\" { tag \"low\"; }");
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(account);

    List<ItemId> ids =
        RuleManager.applyRulesToIncomingMessage(
            new OperationContext(mbox),
            mbox,
            new ParsedMessage("From: sender@zimbra.com\nImportance: Low".getBytes(), false),
            0,
            account.getName(),
            new DeliveryContext(),
            Mailbox.ID_FOLDER_INBOX,
            true);
    assertEquals(1, ids.size());
    Message msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
    assertEquals("low", ArrayUtil.getFirstElement(msg.getTags()));

    ids =
        RuleManager.applyRulesToIncomingMessage(
            new OperationContext(mbox),
            mbox,
            new ParsedMessage("From: sender@zimbra.com\nX-Priority: 5".getBytes(), false),
            0,
            account.getName(),
            new DeliveryContext(),
            Mailbox.ID_FOLDER_INBOX,
            true);
    assertEquals(1, ids.size());
    msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
    assertEquals("low", ArrayUtil.getFirstElement(msg.getTags()));
  }

  @Test
  void testNormal() throws Exception {
    RuleManager.clearCachedRules(account);
    account.setMailSieveScript("if importance \"normal\" { tag \"normal\"; }");
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(account);

    List<ItemId> ids =
        RuleManager.applyRulesToIncomingMessage(
            new OperationContext(mbox),
            mbox,
            new ParsedMessage("From: sender@zimbra.com".getBytes(), false),
            0,
            account.getName(),
            new DeliveryContext(),
            Mailbox.ID_FOLDER_INBOX,
            true);
    assertEquals(1, ids.size());
    Message msg = new MailboxMail(mbox).getMessageById(null, ids.get(0).getId());
    assertEquals("normal", ArrayUtil.getFirstElement(msg.getTags()));
  }
}
