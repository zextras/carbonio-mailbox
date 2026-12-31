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
import com.zimbra.cs.index.SearchParams;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.index.ZimbraQueryResults;
import com.zimbra.cs.mailbox.Contact;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.MailServiceException;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxContact;
import com.zimbra.cs.mailbox.MailboxFolders;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Mountpoint;
import com.zimbra.cs.mailbox.OperationContext;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

public class LocalMailboxContacts implements MailboxContacts {

  private final Supplier<MailboxManager> mailboxManagerSupplier;

  public LocalMailboxContacts(Supplier<MailboxManager> mailboxManagerSupplier) {
    this.mailboxManagerSupplier = mailboxManagerSupplier;
  }

  @Override
  public List<ContactResponse> search(Account account, String query) throws ServiceException {
    final Mailbox mailbox = mailboxManagerSupplier.get().getMailboxByAccount(account);
    final OperationContext context = new OperationContext(mailbox);
    final FolderPaths folderPaths = new FolderPaths(mailbox, context);
    final List<ContactResponse> contacts = new ArrayList<>();
    try (ZimbraQueryResults results = mailbox.index.search(context, contactSearch(query))) {
      while (results.hasNext()) {
        final MailItem item = results.getNext().getMailItem();
        if (item instanceof Contact contact) {
          contacts.add(toResponse(contact, folderPaths));
        }
      }
    } catch (IOException e) {
      throw ServiceException.FAILURE("Unable to close contact search results", e);
    }
    return contacts;
  }

  @Override
  public Optional<ContactResponse> getContact(Account account, int id) throws ServiceException {
    final Mailbox mailbox = mailboxManagerSupplier.get().getMailboxByAccount(account);
    final OperationContext context = new OperationContext(mailbox);
    try {
      final Contact contact = new MailboxContact(mailbox).getContactById(context, id);
      return Optional.of(toResponse(contact, new FolderPaths(mailbox, context)));
    } catch (MailServiceException.NoSuchItemException e) {
      return Optional.empty();
    }
  }

  @Override
  public List<FolderResponse> folders(Account account) throws ServiceException {
    final Mailbox mailbox = mailboxManagerSupplier.get().getMailboxByAccount(account);
    final OperationContext context = new OperationContext(mailbox);
    final Folder userRoot = new MailboxFolders(mailbox).getFolderById(context, Mailbox.ID_FOLDER_USER_ROOT);
    final List<FolderResponse> folders = new ArrayList<>();
    addHierarchy(userRoot, context, folders);
    return folders;
  }

  private static SearchParams contactSearch(String query) {
    final SearchParams params = new SearchParams();
    params.setTypes(EnumSet.of(MailItem.Type.CONTACT));
    params.setQueryString(query);
    params.setSortBy(SortBy.NONE);
    return params;
  }

  private static void addHierarchy(Folder folder, OperationContext context, List<FolderResponse> folders)
      throws ServiceException {
    folders.add(toResponse(folder));
    for (Folder subfolder : folder.getSubfolders(context)) {
      addHierarchy(subfolder, context, folders);
    }
  }

  private static FolderResponse toResponse(Folder folder) {
    return new FolderResponse(
        folder.getId(),
        folder.getFolderId(),
        folder.getPath(),
        folder.getDefaultView().toString(),
        folder instanceof Mountpoint);
  }

  private static ContactResponse toResponse(Contact contact, FolderPaths folderPaths) throws ServiceException {
    return new ContactResponse(
        contact.getId(),
        contact.getFolderId(),
        folderPaths.of(contact.getFolderId()),
        contact.getAllFields());
  }

  private static final class FolderPaths {

    private final MailboxFolders folders;
    private final OperationContext context;
    private final Map<Integer, String> paths = new HashMap<>();

    private FolderPaths(Mailbox mailbox, OperationContext context) {
      this.folders = new MailboxFolders(mailbox);
      this.context = context;
    }

    private String of(int folderId) throws ServiceException {
      final String known = paths.get(folderId);
      if (known != null) {
        return known;
      }
      final String path = folders.getFolderById(context, folderId).getPath();
      paths.put(folderId, path);
      return path;
    }
  }
}
