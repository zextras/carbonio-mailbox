// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.service.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.soap.Element;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.soap.JaxbUtil;
import com.zimbra.soap.mail.message.OpenIMAPFolderRequest;
import com.zimbra.soap.mail.message.OpenIMAPFolderResponse;
import com.zimbra.soap.mail.type.ImapMessageInfo;
import java.util.List;
import org.junit.jupiter.api.Test;
import qa.unittest.TestUtil;

class OpenImapFolderTest extends MailboxTestSuite {

  @Test
  void returnsMessagesOfTheFolder() throws Exception {
    Account account = createAccount().create();
    Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(account);
    Message message = TestUtil.addMessage(mbox, "Hello");
    OpenIMAPFolderRequest request = new OpenIMAPFolderRequest(String.valueOf(Mailbox.ID_FOLDER_INBOX));
    request.setLimit(10);

    Element response =
        new OpenImapFolder()
            .handle(JaxbUtil.jaxbToElement(request), ServiceTestUtil.getRequestContext(account));

    List<ImapMessageInfo> messages =
        JaxbUtil.<OpenIMAPFolderResponse>elementToJaxb(response).getImapMessageInfo();
    assertEquals(1, messages.size());
    assertEquals(message.getId(), messages.get(0).getId());
    assertEquals(MailItem.Type.MESSAGE.toString(), messages.get(0).getType());
  }
}
