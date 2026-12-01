// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxItemStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.service.mail.CopyActionResult;
import com.zimbra.cs.service.mail.ItemActionHelper;
import com.zimbra.cs.service.util.ItemId;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public class MailboxItems implements MailboxItemStore {

  private final Mailbox mbox;

  public MailboxItems(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * @return the item with the specified ID.
   * @throws NoSuchItemException if the item does not exist
   */
  @Override
  public ZimbraMailItem getItemById(OpContext octxt, ItemIdentifier id, MailItemType type)
      throws ServiceException {
    return mbox.getItemById(
        OperationContext.asOperationContext(octxt), id.id, MailItem.Type.fromCommon(type), false);
  }

  /**
   * @returns MailItems with the specified ids.
   * @throws NoSuchItemException if any item does not exist
   */
  @Override
  public List<ZimbraMailItem> getItemsById(OpContext octxt, Collection<ItemIdentifier> ids)
      throws ServiceException {
    List<Integer> idInts = Lists.newArrayListWithCapacity(ids.size());
    for (ItemIdentifier iid : ids) {
      idInts.add(iid.id);
    }
    MailItem[] mitms =
        mbox.getItemById(OperationContext.asOperationContext(octxt), idInts, MailItem.Type.UNKNOWN);
    if (null == mitms || (mitms.length == 0)) {
      return Collections.emptyList();
    }
    return Lists.newArrayList(mitms);
  }

  /**
   * Delete <tt>MailItem</tt>s with given ids. If there is no <tt>MailItem</tt> for a given id, that
   * id is ignored.
   *
   * @param octxt operation context or {@code null}
   * @param itemIds item ids
   * @param nonExistingItems If not null, This gets populated with the item IDs of nonExisting items
   */
  @Override
  public void delete(OpContext octxt, List<Integer> itemIds, List<Integer> nonExistingItems)
      throws ServiceException {
    mbox.delete(
        (OperationContext) octxt,
        Ints.toArray(itemIds),
        MailItem.Type.UNKNOWN,
        null,
        nonExistingItems);
  }

  /**
   * Copies the items identified in {@link idlist} to folder {@link targetFolder}
   *
   * @param idlist - list of item ids for items to copy
   * @param targetFolder - Destination folder
   * @return The item IDs of the created items - these may be full item IDs in the case of remote
   *     folders
   */
  @Override
  public List<String> copyItemAction(
      OpContext ctxt, ItemIdentifier targetFolder, List<ItemIdentifier> idlist)
      throws ServiceException {
    if ((idlist == null) || idlist.isEmpty()) {
      return Collections.emptyList();
    }
    List<Integer> ids = Lists.newArrayListWithExpectedSize(idlist.size());
    for (ItemIdentifier ident : idlist) {
      if (mbox.referencesOtherMailbox(ident)) {
        // Mailbox doesn't support copying from another mailbox because ItemActionHelper
        // only supports a list of int ids.  This isn't a problem for local IMAP because
        // requests are proxied to the selected folder's owner.
        throw ServiceException.FAILURE("Unexpected attempt to copy item from mountpoint", null);
      }
      ids.add(ident.id);
    }
    ItemActionHelper op =
        ItemActionHelper.COPY(
            (OperationContext) ctxt,
            mbox,
            null,
            ids,
            MailItem.Type.UNKNOWN,
            null,
            new ItemId(targetFolder));
    CopyActionResult caResult = (CopyActionResult) op.getResult();
    return caResult.getCreatedIds();
  }
}
