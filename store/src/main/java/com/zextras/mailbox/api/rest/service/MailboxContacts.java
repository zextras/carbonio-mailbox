/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.service;

import com.zextras.mailbox.api.rest.resource.dto.ContactResponse;
import com.zextras.mailbox.api.rest.resource.dto.FolderResponse;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import java.util.List;
import java.util.Optional;

public interface MailboxContacts {

  List<ContactResponse> search(Account account, String query) throws ServiceException;

  Optional<ContactResponse> getContact(Account account, int id) throws ServiceException;

  List<FolderResponse> folders(Account account) throws ServiceException;
}
