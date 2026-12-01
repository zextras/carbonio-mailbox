// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.base.Joiner;
import com.zimbra.client.ZFolder.Color;
import com.zimbra.client.ZMailbox.ZActionResult;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxTagStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.MailConstants;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public class ZMailboxTags implements MailboxTagStore {

  private final ZMailbox zmbox;

  public ZMailboxTags(ZMailbox zmbox) {
    this.zmbox = zmbox;
  }

  /**
   * @return current List of all tags in the mailbox
   * @throws ServiceException on error
   */
  public List<ZTag> getAllTags() throws ServiceException {
    zmbox.populateTagCache();
    List<ZTag> result = new ArrayList<>(zmbox.mNameToTag.values());
    Collections.sort(result);
    return result;
  }

    /**
   * @return current list of all tags names in the mailbox, sorted
   * @throws ServiceException on error
   */
  public List<String> getAllTagNames() throws ServiceException {
    zmbox.populateTagCache();
    ArrayList<String> names = new ArrayList<>(zmbox.mNameToTag.keySet());
    Collections.sort(names);
    return names;
  }

  /**
   * returns the tag the specified name, or null if no such tag exists.
   *
   * @param name tag name
   * @return the tag, or null if tag not found
   * @throws ServiceException on error
   */
  public ZTag getTagByName(String name) throws ServiceException {
    zmbox.populateTagCache();
    return zmbox.mNameToTag.get(name);
  }

  /**
   * returns the tag with the specified id, or null if no such tag exists.
   *
   * @param id the tag id
   * @return tag with given id, or null
   * @throws ServiceException on error
   */
  public ZTag getTagById(String id) throws ServiceException {
    zmbox.populateTagCache();
    ZItem item = zmbox.mItemCache.getById(id);
    if (item instanceof ZTag) {
      return (ZTag) item;
    } else {
      return null;
    }
  }

  /**
   * create a new tag with the specified color.
   *
   * @return newly created tag
   * @param name name of the tag
   * @param color optional color of the tag
   * @throws ServiceException if an error occurs
   */
  public ZTag createTag(String name, ZTag.Color color) throws ServiceException {
    Element req = zmbox.newRequestElement(MailConstants.CREATE_TAG_REQUEST);
    Element tagEl = req.addUniqueElement(MailConstants.E_TAG);
    tagEl.addAttribute(MailConstants.A_NAME, name);
    if (color != null) {
      if (color == ZTag.Color.rgbColor) {
        tagEl.addAttribute(MailConstants.A_RGB, color.getRgbColor());
      } else {
        tagEl.addAttribute(MailConstants.A_COLOR, color.getValue());
      }
    }
    Element createdTagEl = zmbox.invoke(req).getElement(MailConstants.E_TAG);
    ZTag tag = getTagById(createdTagEl.getAttribute(MailConstants.A_ID));
    return tag != null ? tag : new ZTag(createdTagEl);
  }

  /**
   * modifies the tag's color
   *
   * @return action result
   * @param id id of tag to modify
   * @param color color of tag to modify
   * @throws ServiceException on error
   */
  public ZActionResult modifyTagColor(String id, ZTag.Color color) throws ServiceException {
    if (color == ZTag.Color.rgbColor) {
      return zmbox.doAction(
          zmbox.tagAction("color", id).addAttribute(MailConstants.A_RGB, color.getRgbColor()));
    } else {
      return zmbox.doAction(zmbox.tagAction("color", id).addAttribute(MailConstants.A_COLOR, color.getValue()));
    }
  }

  /**
   * mark all items with tag as read
   *
   * @param id id of tag to mark read
   * @return action reslult
   * @throws ServiceException on error
   */
  public ZActionResult markTagRead(String id) throws ServiceException {
    return zmbox.doAction(zmbox.tagAction("read", id));
  }

  /**
   * delete tag
   *
   * @param id id of tag to delete
   * @return action result
   * @throws ServiceException on error
   */
  public ZActionResult deleteTag(String id) throws ServiceException {
    return zmbox.doAction(zmbox.tagAction("delete", id));
  }

  /**
   * rename tag
   *
   * @param id id of tag
   * @param name new name of tag
   * @throws ServiceException on error
   * @return action result
   */
  public ZActionResult renameTag(String id, String name) throws ServiceException {
    return zmbox.doAction(zmbox.tagAction("rename", id).addAttribute(MailConstants.A_NAME, name));
  }

  @Override
  public void flagItemAsRead(OpContext octxt, ItemIdentifier itemId, MailItemType type)
      throws ServiceException {
    /* TODO: will this work for contacts - and does it even need to? */
    zmbox.markMessageRead(itemId.toString(), true);
  }

  @Override
  public void alterTag(
      OpContext octxt, Collection<ItemIdentifier> ids, String tagName, boolean addTag)
      throws ServiceException {
    String idStr = ZMailbox.itemIdsToString(ids);
    zmbox.doAction(
        zmbox.itemAction(addTag ? "tag" : "!tag", idStr, null)
            .addAttribute(MailConstants.A_TAG_NAMES, tagName));
  }

  @Override
  public void setTags(
      OpContext octxt, Collection<ItemIdentifier> itemIds, int flags, Collection<String> tags)
      throws ServiceException {
    String idStr = ZMailbox.itemIdsToString(itemIds);
    Element actionEl = zmbox.itemAction("update", idStr, null);
    String tagList = Joiner.on(",").join(tags);
    actionEl.addAttribute(MailConstants.A_TAG_NAMES, tagList);
    actionEl.addAttribute(MailConstants.A_FLAGS, String.valueOf(flags));
    zmbox.doAction(actionEl);
  }
}
