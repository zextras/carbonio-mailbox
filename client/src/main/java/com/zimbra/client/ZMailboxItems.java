// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxItemStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.common.zclient.ZClientException;
import com.zimbra.soap.mail.message.ItemActionRequest;
import com.zimbra.soap.mail.message.ItemActionResponse;
import com.zimbra.soap.mail.type.ActionResult;
import com.zimbra.soap.mail.type.ActionSelector;
import java.util.Collection;
import java.util.List;

public class ZMailboxItems implements MailboxItemStore {

  private final ZMailbox zmbox;

  public ZMailboxItems(ZMailbox zmbox) {
    this.zmbox = zmbox;
  }

  /**
   * Copies the items identified in {@link idlist} to folder {@link targetFolder}
   *
   * @param idlist - list of item ids for items to copy
   * @param targetFolder - Destination folder
   */
  @Override
  public List<String> copyItemAction(
      OpContext ctxt, ItemIdentifier targetFolder, List<ItemIdentifier> idlist)
      throws ServiceException {
    ItemActionResponse resp = zmbox.copyItemAction(targetFolder, idlist);
    return Lists.newArrayList(resp.getAction().getNewlyCreatedIds());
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
    String ids = Joiner.on(",").join(itemIds);
    ActionSelector action =
        ActionSelector.createForIdsAndOperation(ids, MailConstants.OP_HARD_DELETE);
    action.setNonExistentIds(true);
    ItemActionRequest req = new ItemActionRequest(action);
    ItemActionResponse resp = zmbox.invokeJaxb(req);
    ActionResult ar = resp.getAction();

    for (String id : ar.getNonExistentIds().split(",")) {
      if (id.length() > 0) {
        nonExistingItems.add(Integer.parseInt(id));
      }
    }
  }

  /** Note that only messages and contacts can be returned by this currently. */
  @Override
  public ZimbraMailItem getItemById(OpContext octxt, ItemIdentifier id, MailItemType type)
      throws ServiceException {
    switch (type) {
      case MESSAGE:
        return zmbox.getMessageById(id);
      case CONTACT:
        return zmbox.getContact(id);
      case UNKNOWN:
        try {
          return zmbox.getContact(id);
        } catch (ServiceException se) {
        }
        return zmbox.getMessageById(id);
      default:
        break;
    }
    throw ZClientException.NO_SUCH_ITEM(id.id);
  }

  @Override
  public List<ZimbraMailItem> getItemsById(OpContext octxt, Collection<ItemIdentifier> ids)
      throws ServiceException {
    List<ZimbraMailItem> zmis = Lists.newArrayListWithExpectedSize(ids.size());
    for (ItemIdentifier id : ids) {
      zmis.add(getItemById(octxt, id, MailItemType.UNKNOWN));
    }
    return zmis;
  }
}
