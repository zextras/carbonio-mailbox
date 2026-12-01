// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.collect.Lists;
import com.zimbra.common.mailbox.FolderConstants;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mailbox.MailItem.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class CalendarFolders {

  private final Mailbox mbox;

  public CalendarFolders(Mailbox mbox) {
    this.mbox = mbox;
  }

  public void validateCalendarIds(OperationContext octxt, List<Integer> calendarIds) throws ServiceException {
    for (int id : calendarIds) {
      if (!new MailboxFolders(mbox).getFolderById(octxt, id).isCalendar()) {
        throw ServiceException.FAILURE("Item with ID " + id + " is NOT a calendar");
      }
    }
  }

  public List<Mountpoint> getCalendarMountpoints(OperationContext octxt, SortBy sort)
      throws ServiceException {
    mbox.lock.lock();
    try {
      List<Mountpoint> calFolders = Lists.newArrayList();
      for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.MOUNTPOINT, -1, sort)) {
        if (((Mountpoint) item).isCalendar()) {
          calFolders.add((Mountpoint) item);
        }
      }
      return calFolders;
    } finally {
      mbox.lock.release();
    }
  }

  public List<Folder> getCalendarFolders(OperationContext octxt, SortBy sort)
      throws ServiceException {
    mbox.lock.lock(false);
    try {
      List<Folder> calFolders = Lists.newArrayList();
      for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.FOLDER, -1, sort)) {
        if (((Folder) item).isCalendar()) {
          calFolders.add((Folder) item);
        }
      }
      for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.MOUNTPOINT, -1, sort)) {
        if (((Folder) item).isCalendar()) {
          calFolders.add((Folder) item);
        }
      }
      return calFolders;
    } finally {
      mbox.lock.release();
    }
  }

  public List<Folder> getCalendarGroups(OperationContext octxt, SortBy sort)
          throws ServiceException {
    mbox.lock.lock(false);
    try {
      List<Folder> calFolders = new ArrayList<>();
      for (MailItem item : new MailboxItems(mbox).getItemList(octxt, MailItem.Type.FOLDER, -1, sort)) {
        if (((Folder) item).isCalendarGroup()) {
          calFolders.add((Folder) item);
        }
      }
      return calFolders;
    } finally {
      mbox.lock.release();
    }
  }

  public boolean existsCalendarGroupByName(OperationContext octxt, String groupName) throws ServiceException {
    return getCalendarGroups(octxt, SortBy.NAME_ASC).stream()
            .map(Folder::getName)
            .toList()
            .contains(groupName);
  }

  public void tryRenameCalendarGroup(OperationContext octxt, Folder group, String groupName) throws ServiceException {
    if (existsCalendarGroupByName(octxt, groupName))
      throw ServiceException.GROUP_NAME_ALREADY_EXIST(groupName);
    new MailboxFolders(mbox).renameFolder(octxt, group, groupName);
  }

  public Optional<Folder> getCalendarGroupById(OperationContext octxt, int id) throws ServiceException {
    return getCalendarGroups(octxt, SortBy.NAME_ASC).stream()
            .filter(group -> group.getId() == id).findFirst();
  }

  public List<Folder> getCalendarsInTrash(OperationContext octxt) throws ServiceException {
      return getTrashFolder(octxt)
              .getSubfolders(octxt)
              .stream()
              .filter(Folder::isCalendar)
              .toList();
  }

  private Folder getTrashFolder(OperationContext octxt) throws ServiceException {
    return new MailboxFolders(mbox).getFolderById(octxt, FolderConstants.ID_FOLDER_TRASH);
  }
}
