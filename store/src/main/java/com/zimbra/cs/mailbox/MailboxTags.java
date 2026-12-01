// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.Strings;
import com.google.common.primitives.Ints;
import com.zimbra.common.mailbox.Color;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxTagStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.StringUtil;
import com.zimbra.cs.mailbox.MailItem.TargetConstraint;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.mailbox.Tag.NormalizedTags;
import com.zimbra.cs.redolog.op.AlterItemTag;
import com.zimbra.cs.redolog.op.CreateTag;
import com.zimbra.cs.redolog.op.SetItemTags;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class MailboxTags implements MailboxTagStore {

  private final Mailbox mbox;

  public MailboxTags(Mailbox mbox) {
    this.mbox = mbox;
  }

  public Tag getTagById(OperationContext octxt, int id) throws ServiceException {
    return (Tag) mbox.getItemById(octxt, id, MailItem.Type.TAG);
  }

  public List<Tag> getTagList(OperationContext octxt) throws ServiceException {
    List<Tag> tags = new ArrayList<>();
    for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.TAG)) {
      tags.add((Tag) item);
    }
    return tags;
  }

  /**
   * Returns the tag with the given name.
   *
   * @throws ServiceException
   *     <ul>
   *       <li>{@link ServiceException#INVALID_REQUEST} if the name is null or empty
   *       <li>{@link MailServiceException#NO_SUCH_TAG} if the tag does not exist
   *     </ul>
   */
  public Tag getTagByName(OperationContext octxt, String name) throws ServiceException {
    if (Strings.isNullOrEmpty(name)) {
      throw ServiceException.INVALID_REQUEST("tag name may not be null", null);
    }

    boolean success = false;
    try {
      mbox.beginReadTransaction("getTagByName", octxt);
      if (!mbox.hasFullAccess()) {
        throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
      }

      Tag tag = mbox.checkAccess(getTagByName(name));
      success = true;
      return tag;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void alterTag(
      OperationContext octxt,
      int itemId,
      MailItem.Type type,
      Flag.FlagInfo finfo,
      boolean addTag,
      TargetConstraint tcon)
      throws ServiceException {
    alterTag(octxt, new int[] {itemId}, type, finfo, addTag, tcon);
  }

  public void alterTag(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      Flag.FlagInfo finfo,
      boolean addTag,
      TargetConstraint tcon)
      throws ServiceException {
    AlterItemTag redoRecorder = new AlterItemTag(mbox.getId(), itemIds, type, finfo.flagName, addTag, tcon);

    boolean success = false;
    try {
      mbox.beginTransaction("alterTag", octxt, redoRecorder);
      mbox.setOperationTargetConstraint(tcon);

      alterTag(itemIds, type, finfo.toFlag(mbox), addTag);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void alterTag(
      OperationContext octxt,
      int itemId,
      MailItem.Type type,
      String tagName,
      boolean addTag,
      TargetConstraint tcon)
      throws ServiceException {
    alterTag(octxt, new int[] {itemId}, type, tagName, addTag, tcon);
  }

  public void alterTag(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      String tagName,
      boolean addTag,
      TargetConstraint tcon)
      throws ServiceException {
    AlterItemTag redoRecorder = new AlterItemTag(mbox.getId(), itemIds, type, tagName, addTag, tcon);

    boolean success = false;
    try {
      mbox.beginTransaction("alterTag", octxt, redoRecorder);
      mbox.setOperationTargetConstraint(tcon);

      Tag tag;
      try {
        tag = getTagByName(tagName);
      } catch (NoSuchItemException nsie) {
        if (tagName.startsWith(Tag.FLAG_NAME_PREFIX)) {
          throw nsie;
        }
        Tag.NormalizedTags ntags = new NormalizedTags(mbox, new String[] {tagName}, addTag, true);
        if (ntags.getTags().length == 0) {
          success = true;
          return;
        }
        tag = getTagByName(ntags.getTags()[0]);
      }

      alterTag(itemIds, type, tag, addTag);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  void alterTag(int[] itemIds, MailItem.Type type, Tag tag, boolean addTag)
      throws ServiceException {
    MailItem[] items = mbox.getItemById(itemIds, type);
    for (MailItem item : items) {
      if (!(item instanceof Conversation)) {
        if (!mbox.checkItemChangeID(item) && item instanceof Tag) {
          throw MailServiceException.MODIFY_CONFLICT();
        }
      }
    }

    for (MailItem item : items) {
      if (item == null) {
        continue;
      }

      if (tag.getId() == Flag.ID_UNREAD) {
        item.alterUnread(addTag);
      } else {
        item.alterTag(tag, addTag);
      }
    }
  }

  public void setTags(
      OperationContext octxt, int itemId, MailItem.Type type, int flags, String[] tags)
      throws ServiceException {
    setTags(octxt, itemId, type, flags, tags, null);
  }

  public void setTags(
      OperationContext octxt,
      int itemId,
      MailItem.Type type,
      int flags,
      String[] tags,
      TargetConstraint tcon)
      throws ServiceException {
    setTags(octxt, new int[] {itemId}, type, flags, tags, tcon);
  }

  public void setTags(
      OperationContext octxt,
      int[] itemIds,
      MailItem.Type type,
      int flags,
      String[] tags,
      TargetConstraint tcon)
      throws ServiceException {
    if (flags == MailItem.FLAG_UNCHANGED && tags == MailItem.TAG_UNCHANGED) {
      return;
    }

    SetItemTags redoRecorder = new SetItemTags(mbox.getId(), itemIds, type, flags, tags, tcon);

    boolean success = false;
    try {
      mbox.beginTransaction("setTags", octxt, redoRecorder);
      mbox.setOperationTargetConstraint(tcon);

      MailItem[] items = mbox.getItemById(itemIds, type);
      for (MailItem item : items) {
        mbox.checkItemChangeID(item);
      }
      Flag unreadFlag = getFlagById(Flag.ID_UNREAD);

      Tag.NormalizedTags ntags =
          tags == MailItem.TAG_UNCHANGED ? null : new Tag.NormalizedTags(mbox, tags, true, true);

      for (MailItem item : items) {
        if (item == null) {
          continue;
        }
        int iflags = flags;
        Tag.NormalizedTags itags = ntags;
        if ((iflags & MailItem.FLAG_UNCHANGED) != 0) {
          iflags = item.getFlagBitmask();
        }
        if (itags == null) {
          itags = new Tag.NormalizedTags(item.getTags());
        }
        // special-case "unread" -- it's passed in with the flags, but the server process it
        // separately
        boolean iunread = (iflags & Flag.BITMASK_UNREAD) > 0;
        iflags &= ~Flag.BITMASK_UNREAD;

        item.setTags(iflags, itags);
        if (unreadFlag.canTag(item)) {
          item.alterUnread(iunread);
        }
      }

      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Tag createTag(OperationContext octxt, String name, byte color) throws ServiceException {
    return createTag(octxt, name, new Color(color));
  }

  public Tag createTag(OperationContext octxt, String name, Color color) throws ServiceException {
    name = StringUtil.stripControlCharacters(name);
    if (Strings.isNullOrEmpty(name)) {
      throw ServiceException.INVALID_REQUEST("tag must have a name", null);
    }
    CreateTag redoRecorder = new CreateTag(mbox.getId(), name, color);

    boolean success = false;
    try {
      mbox.beginTransaction("createTag", octxt, redoRecorder);
      if (!mbox.hasFullAccess()) {
        throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
      }

      CreateTag redoPlayer = (CreateTag) mbox.currentChange().getRedoPlayer();
      int tagId = redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getTagId();
      Tag tag = createTagInternal(tagId, name, color, true);
      redoRecorder.setTagId(tag.getId());
      success = true;
      return tag;
    } finally {
      mbox.endTransaction(success);
    }
  }

  @Override
  public void flagItemAsRead(OpContext octxt, ItemIdentifier itemId, MailItemType type)
      throws ServiceException {
    alterTag(
        OperationContext.asOperationContext(octxt),
        itemId.id,
        MailItem.Type.fromCommon(type),
        Flag.FlagInfo.UNREAD,
        false,
        null);
  }

  @Override
  public void alterTag(
      OpContext octxt, Collection<ItemIdentifier> ids, String tagName, boolean addTag)
      throws ServiceException {
    alterTag(
        OperationContext.asOperationContext(octxt),
        Ints.toArray(ItemIdentifier.toIds(ids)),
        MailItem.Type.UNKNOWN,
        tagName,
        addTag,
        null);
  }

  @Override
  public void setTags(
      OpContext octxt, Collection<ItemIdentifier> itemIds, int flags, Collection<String> tags)
      throws ServiceException {
    List<Integer> ids = ItemIdentifier.toIds(itemIds);
    setTags(
        OperationContext.asOperationContext(octxt),
        Ints.toArray(ids),
        MailItem.Type.UNKNOWN,
        flags,
        tags.toArray(new String[0]),
        null);
  }

  Tag createTagInternal(int tagId, String name, Color color, boolean listed)
      throws ServiceException {
    try {
      Tag tag = getTagByName(name);
      if (!listed) {
        // want an implicitly-created tag but there's already a listed tag, so just return it
        // unchanged
        return tag;
      } else if (tag.isListed()) {
        // can't have two listed tags with the same name
        throw MailServiceException.ALREADY_EXISTS(name);
      }

      // promote an implicitly-created tag to a listed tag
      mbox.markItemCreated(tag);
      tag.setListed();
      if (!name.equals(tag.getName())) {
        tag.rename(name);
      }
      tag.setColor(color);
      return tag;
    } catch (NoSuchItemException nsie) {
      // no conflict, so just create the new tag as requested
      return Tag.create(mbox, mbox.getNextItemId(tagId), name, color, listed);
    }
  }

  public Flag getFlagById(int flagId) throws ServiceException {
    Flag flag = Flag.of(mbox, flagId);
    if (flag == null) {
      throw MailServiceException.NO_SUCH_TAG(flagId);
    }
    return flag;
  }

  Tag getTagById(int id) throws ServiceException {
    return (Tag) mbox.getItemById(id, MailItem.Type.TAG);
  }

  Tag getTagByName(String name) throws ServiceException {
    Tag tag =
        name.startsWith(Tag.FLAG_NAME_PREFIX)
            ? Flag.of(mbox, name)
            : mbox.mTagCache.get(name.toLowerCase());
    if (tag == null) {
      throw MailServiceException.NO_SUCH_TAG(name);
    }
    return tag;
  }
}
