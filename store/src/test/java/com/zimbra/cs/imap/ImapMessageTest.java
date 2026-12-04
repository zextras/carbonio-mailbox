// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.imap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.soap.mail.type.ImapMessageInfo;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ImapMessageTest {

  @Test
  void createsMessageFromImapMessageInfo() {
    ImapMessage message =
        new ImapMessage(new ImapMessageInfo(10, 20, "MESSAGE", 0, "work,personal"));

    assertEquals(10, message.getMsgId());
    assertEquals(20, message.getImapUid());
    assertArrayEquals(new String[] {"work", "personal"}, message.getTags());
    assertFalse(message.isAdded());
    assertFalse(message.isExpunged());
  }

  @Test
  void resetClearsSessionFlags() {
    ImapMessage message = new ImapMessage(10, 20, 0, null).setExpunged().setAdded(true);

    message.reset();

    assertFalse(message.isAdded());
    assertFalse(message.isExpunged());
  }

  @Test
  void onlyMessagesAreSupported() {
    assertEquals(Set.of(MailItem.Type.MESSAGE), ImapMessage.SUPPORTED_TYPES);
    assertThrows(
        UnsupportedOperationException.class,
        () -> ImapMessage.SUPPORTED_TYPES.add(MailItem.Type.CONTACT));
  }
}
