// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.server;

public interface MailboxServerHooks {

  MailboxServerHooks NONE = new MailboxServerHooks() {};

  default void beforeStartup() {}

  default void beforeServing() {}

  default void beforeShutdown() {}
}
