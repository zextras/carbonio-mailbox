/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api;

import com.zextras.mailbox.api.rest.service.AccountService;
import com.zextras.mailbox.api.rest.service.ContactService;
import com.zextras.mailbox.api.rest.service.ConfigService;
import com.zextras.mailbox.api.rest.service.CosService;
import com.zextras.mailbox.api.rest.service.LocalMailboxContacts;
import com.zextras.mailbox.api.rest.service.MailboxService;
import com.zextras.mailbox.api.rest.service.RemoteMailboxContacts;
import com.zimbra.client.ZMailbox;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.StoreAttributeManager;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.soap.SoapProvisioning;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.util.AccountUtil;

public final class InternalApiServices {

  private InternalApiServices() {}

  public static MailboxService mailboxService() {
    return new MailboxService(
        Provisioning::getInstance,
        () -> {
          try {
            return MailboxManager.getInstance();
          } catch (ServiceException e) {
            throw new InternalApiInitializationException(e);
          }
        },
        () -> {
          try {
            return SoapProvisioning.getAdminInstance();
          } catch (ServiceException e) {
            throw new InternalApiInitializationException(e);
          }
        });
  }

  public static AccountService accountService(MailboxService mailboxService) {
    return new AccountService(Provisioning::getInstance, mailboxService);
  }

  public static ContactService contactService(AccountService accountService) {
    return new ContactService(
        accountService,
        new LocalMailboxContacts(InternalApiServices::mailboxManager),
        new RemoteMailboxContacts(InternalApiServices::homeServerMailbox));
  }

  public static ZMailbox homeServerMailbox(Account account) throws ServiceException {
    final ZMailbox.Options options = new ZMailbox.Options();
    options.setNoSession(true);
    options.setAuthToken(AuthProvider.getAuthToken(account).toZAuthToken());
    options.setUri(AccountUtil.getSoapUri(account));
    return new ZMailbox(options);
  }

  private static MailboxManager mailboxManager() {
    try {
      return MailboxManager.getInstance();
    } catch (ServiceException e) {
      throw new InternalApiInitializationException(e);
    }
  }

  public static CosService cosService() {
    return new CosService(Provisioning::getInstance);
  }

  public static ConfigService configService() {
    return new ConfigService(
        Provisioning::getInstance,
        () -> {
          try {
            return StoreAttributeManager.getInstance();
          } catch (ServiceException e) {
            throw new InternalApiInitializationException(e);
          }
        });
  }
}
