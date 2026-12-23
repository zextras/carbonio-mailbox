/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.service;

import com.zextras.mailbox.api.rest.resource.dto.ContactResponse;
import com.zextras.mailbox.api.rest.resource.dto.FolderResponse;
import com.zimbra.client.ZFolder;
import com.zimbra.client.ZMailbox;
import com.zimbra.client.ZMountpoint;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Contact;
import com.zimbra.cs.mailbox.MailServiceException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.json.JSONException;

public class RemoteMailboxContacts implements MailboxContacts {

  static final int PAGE_SIZE = 500;

  private final RemoteMailboxProvider remoteMailboxProvider;

  public RemoteMailboxContacts(RemoteMailboxProvider remoteMailboxProvider) {
    this.remoteMailboxProvider = remoteMailboxProvider;
  }

  @Override
  public List<ContactResponse> search(Account account, String query) throws ServiceException {
    final ZMailbox mailbox = remoteMailboxProvider.open(account);
    final List<String> ids = searchContactIds(mailbox, query);
    final Map<Integer, String> folderPaths = folderPaths(mailbox);
    final List<ContactResponse> contacts = new ArrayList<>();
    for (int from = 0; from < ids.size(); from += PAGE_SIZE) {
      final List<String> page = ids.subList(from, Math.min(from + PAGE_SIZE, ids.size()));
      for (Element contact : getContacts(mailbox, page)) {
        contacts.add(toResponse(contact, folderPaths));
      }
    }
    return contacts;
  }

  @Override
  public Optional<ContactResponse> getContact(Account account, int id) throws ServiceException {
    final ZMailbox mailbox = remoteMailboxProvider.open(account);
    try {
      final List<Element> contacts = getContacts(mailbox, List.of(String.valueOf(id)));
      if (contacts.isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(toResponse(contacts.getFirst(), folderPaths(mailbox)));
    } catch (ServiceException e) {
      if (MailServiceException.NO_SUCH_CONTACT.equals(e.getCode())) {
        return Optional.empty();
      }
      throw e;
    }
  }

  @Override
  public List<FolderResponse> folders(Account account) throws ServiceException {
    final List<FolderResponse> folders = new ArrayList<>();
    addHierarchy(remoteMailboxProvider.open(account).getUserRoot(), folders);
    return folders;
  }

  private static List<String> searchContactIds(ZMailbox mailbox, String query) throws ServiceException {
    final List<String> ids = new ArrayList<>();
    boolean more = true;
    for (int offset = 0; more; offset += PAGE_SIZE) {
      final Element request = mailbox.newRequestElement(MailConstants.SEARCH_REQUEST);
      request.addAttribute(MailConstants.A_SEARCH_TYPES, "contact");
      request.addAttribute(MailConstants.A_QUERY_LIMIT, PAGE_SIZE);
      request.addAttribute(MailConstants.A_QUERY_OFFSET, offset);
      request.addAttribute(MailConstants.E_QUERY, query, Element.Disposition.CONTENT);
      final Element response = mailbox.invoke(request);
      for (Element hit : response.listElements(MailConstants.E_CONTACT)) {
        ids.add(hit.getAttribute(MailConstants.A_ID));
      }
      more = response.getAttributeBool(MailConstants.A_QUERY_MORE, false);
    }
    return ids;
  }

  private static List<Element> getContacts(ZMailbox mailbox, List<String> ids) throws ServiceException {
    final Element request = mailbox.newRequestElement(MailConstants.GET_CONTACTS_REQUEST);
    request.addAttribute(MailConstants.A_RETURN_HIDDEN_ATTRS, true);
    for (String id : ids) {
      request.addNonUniqueElement(MailConstants.E_CONTACT).addAttribute(MailConstants.A_ID, id);
    }
    return mailbox.invoke(request).listElements(MailConstants.E_CONTACT);
  }

  private static Map<Integer, String> folderPaths(ZMailbox mailbox) throws ServiceException {
    final List<FolderResponse> folders = new ArrayList<>();
    addHierarchy(mailbox.getUserRoot(), folders);
    final Map<Integer, String> paths = new LinkedHashMap<>();
    folders.forEach(folder -> paths.put(folder.id(), folder.path()));
    return paths;
  }

  private static void addHierarchy(ZFolder folder, List<FolderResponse> folders) {
    folders.add(toResponse(folder));
    for (ZFolder subfolder : folder.getSubFolders()) {
      addHierarchy(subfolder, folders);
    }
  }

  private static FolderResponse toResponse(ZFolder folder) {
    return new FolderResponse(
        Integer.parseInt(folder.getId()),
        folder.getParentId() == null ? 0 : Integer.parseInt(folder.getParentId()),
        folder.getPath(),
        folder.getDefaultView().name(),
        folder instanceof ZMountpoint);
  }

  private static ContactResponse toResponse(Element contact, Map<Integer, String> folderPaths)
      throws ServiceException {
    final int folderId = contact.getAttributeInt(MailConstants.A_FOLDER);
    return new ContactResponse(
        contact.getAttributeInt(MailConstants.A_ID),
        folderId,
        folderPaths.get(folderId),
        fields(contact));
  }

  private static Map<String, String> fields(Element contact) throws ServiceException {
    final Map<String, List<String>> values = new LinkedHashMap<>();
    for (Element field : contact.listElements(MailConstants.E_ATTRIBUTE)) {
      if (field.getAttribute(MailConstants.A_PART, null) == null) {
        values.computeIfAbsent(field.getAttribute(MailConstants.A_ATTRIBUTE_NAME), name -> new ArrayList<>())
            .add(field.getText());
      }
    }
    final Map<String, String> fields = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> entry : values.entrySet()) {
      fields.put(entry.getKey(), singleOrEncoded(entry.getValue()));
    }
    return fields;
  }

  private static String singleOrEncoded(List<String> values) throws ServiceException {
    if (values.size() == 1) {
      return values.getFirst();
    }
    try {
      return Contact.encodeMultiValueAttr(values.toArray(new String[0]));
    } catch (JSONException e) {
      throw ServiceException.FAILURE("Unable to encode a multi-value contact field", e);
    }
  }
}
