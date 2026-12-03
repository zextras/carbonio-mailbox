// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import com.zimbra.client.ZMailbox.ZActionResult;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxItemStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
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
    ItemActionResponse resp = copyItemAction(targetFolder, idlist);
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

  /**
   * hard delete item(s).
   *
   * @param ids list of item ids to act on
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items. A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult deleteItem(String ids, String targetConstraints) throws ServiceException {
    return zmbox.doAction(zmbox.itemAction("delete", ids, targetConstraints));
  }

  /**
   * permanently delete item(s) from the dumpster
   *
   * @param ids list of item ids to act on
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult dumpsterDeleteItem(String ids) throws ServiceException {
    return zmbox.doAction(zmbox.itemAction("dumpsterdelete", ids, null));
  }

  /**
   * mark item as read/unread
   *
   * @param ids list of ids to act on
   * @param read mark read (TRUE) or unread (FALSE)
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items. A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult markItemRead(String ids, boolean read, String targetConstraints)
      throws ServiceException {
    return zmbox.doAction(zmbox.itemAction(read ? "read" : "!read", ids, targetConstraints));
  }

  /**
   * flag/unflag items
   *
   * @param ids list of ids to act on
   * @param flag flag (TRUE) or unflag (FALSE)
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items. A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult flagItem(String ids, boolean flag, String targetConstraints)
      throws ServiceException {
    return zmbox.doAction(zmbox.itemAction(flag ? "flag" : "!flag", ids, targetConstraints));
  }

  /**
   * tag/untag items
   *
   * @param ids list of ids to act on
   * @param tagId id of tag to tag/untag with
   * @param tag tag (TRUE) or untag (FALSE)
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items. A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult tagItem(String ids, String tagId, boolean tag, String targetConstraints)
      throws ServiceException {
    return zmbox.doAction(
        zmbox.itemAction(tag ? "tag" : "!tag", ids, targetConstraints)
            .addAttribute(MailConstants.A_TAG, tagId));
  }

  /**
   * move conversations
   *
   * @param ids list of item ids to act on
   * @param destFolderId id of destination folder
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult moveItem(String ids, String destFolderId, String targetConstraints)
      throws ServiceException {
    return zmbox.doAction(
        zmbox.itemAction("move", ids, targetConstraints)
            .addAttribute(MailConstants.A_FOLDER, destFolderId));
  }

  /**
   * update items(s)
   *
   * @param ids list of items to act on
   * @param destFolderId optional destination folder
   * @param tagList optional new list of tag ids
   * @param flags optional new value for flags
   * @param targetConstraints list of characters comprised of TC_INCLUDE_* strings. Constrains the
   *     set of affected items A leading '-' means to negate the constraint(s). Use null for no
   *     constraints.
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult updateItem(
      String ids, String destFolderId, String tagList, String flags, String targetConstraints)
      throws ServiceException {
    Element actionEl = zmbox.itemAction("update", ids, targetConstraints);
    if (destFolderId != null && destFolderId.length() > 0) {
      actionEl.addAttribute(MailConstants.A_FOLDER, destFolderId);
    }
    if (tagList != null) {
      actionEl.addAttribute(MailConstants.A_TAGS, tagList);
    }
    if (flags != null) {
      actionEl.addAttribute(MailConstants.A_FLAGS, flags);
    }
    return zmbox.doAction(actionEl);
  }

  /**
   * recover items from the dumpster to the specified folder
   *
   * @param ids list of item ids to act on
   * @param destFolderId id of destination folder
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult recoverItem(String ids, String destFolderId) throws ServiceException {
    return zmbox.doAction(
        zmbox.itemAction("recover", ids, null).addAttribute(MailConstants.A_FOLDER, destFolderId));
  }

  public ItemActionResponse copyItemAction(ItemIdentifier targetFolder, List<ItemIdentifier> idList)
      throws ServiceException {
    String ids = Joiner.on(',').join(idList);
    ActionSelector action = ActionSelector.createForIdsAndOperation(ids, MailConstants.OP_COPY);
    action.setFolder(targetFolder.toString(zmbox.getAccountId()));
    action.setNewlyCreatedIds(true);
    ItemActionRequest req = new ItemActionRequest(action);
    return zmbox.invokeJaxb(req);
  }
}
