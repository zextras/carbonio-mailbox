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
import io.vavr.control.Try;
import java.util.List;
import java.util.stream.Collectors;

public class ContactService {

  private final AccountService accountService;
  private final MailboxContacts localContacts;
  private final MailboxContacts remoteContacts;

  public ContactService(AccountService accountService, MailboxContacts localContacts,
      MailboxContacts remoteContacts) {
    this.accountService = accountService;
    this.localContacts = localContacts;
    this.remoteContacts = remoteContacts;
  }

  public Try<List<ContactResponse>> search(String accountId, String query, List<Integer> folderIds) {
    if (query == null || query.isBlank()) {
      return Try.failure(ServiceException.INVALID_REQUEST("query is required", null));
    }
    return accountService.getAccount(accountId)
        .mapTry(account -> contactsOf(account).search(account, inFolders(query, folderIds)));
  }

  public Try<ContactResponse> getContact(String accountId, int contactId) {
    return accountService.getAccount(accountId)
        .mapTry(account -> contactsOf(account).getContact(account, contactId)
            .orElseThrow(() -> ServiceException.NOT_FOUND("No such contact with ID: " + contactId)));
  }

  public Try<List<FolderResponse>> folders(String accountId, String view) {
    return accountService.getAccount(accountId)
        .mapTry(account -> contactsOf(account).folders(account))
        .map(folders -> withView(folders, view));
  }

  static String inFolders(String query, List<Integer> folderIds) {
    if (folderIds.isEmpty()) {
      return query;
    }
    final String folderFilter = folderIds.stream()
        .map(folderId -> "inid:" + folderId)
        .collect(Collectors.joining(" OR ", "(", ")"));
    return "(" + query + ") " + folderFilter;
  }

  private MailboxContacts contactsOf(Account account) throws ServiceException {
    return account.isOnLocalServer() ? localContacts : remoteContacts;
  }

  private static List<FolderResponse> withView(List<FolderResponse> folders, String view) {
    if (view == null || view.isBlank()) {
      return folders;
    }
    return folders.stream().filter(folder -> view.equalsIgnoreCase(folder.view())).toList();
  }
}
