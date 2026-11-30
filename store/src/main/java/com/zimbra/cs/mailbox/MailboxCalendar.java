// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.zimbra.client.ZMailbox.Options;
import com.zimbra.client.ZMailbox;
import com.zimbra.common.account.Key.AccountBy;
import com.zimbra.common.calendar.ICalTimeZone;
import com.zimbra.common.calendar.TimeZoneMap;
import com.zimbra.common.calendar.ZCalendar.ICalTok;
import com.zimbra.common.calendar.ZCalendar.ZComponent;
import com.zimbra.common.calendar.ZCalendar.ZProperty;
import com.zimbra.common.calendar.ZCalendar;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.mailbox.calendar.Util;
import com.zimbra.cs.mailbox.calendar.cache.CalSummaryCache.CalendarDataResult;
import com.zimbra.cs.mailbox.calendar.cache.CalendarCacheManager;
import com.zimbra.cs.mailbox.util.TypedIdList;
import com.zimbra.cs.redolog.op.DismissCalendarItemAlarm;
import com.zimbra.cs.redolog.op.EnableSharedReminder;
import com.zimbra.cs.redolog.op.SnoozeCalendarItemAlarm;
import com.zimbra.cs.service.util.ItemId;
import com.zimbra.cs.session.PendingModifications.Change;
import com.zimbra.cs.util.AccountUtil;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;

public class MailboxCalendar {

  private final Mailbox mbox;

  public MailboxCalendar(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * @param start start time of range, in milliseconds. {@code -1} means to leave the start time
   *     unconstrained.
   * @param end end time of range, in milliseconds. {@code -1} means to leave the end time
   *     unconstrained.
   */
  public TypedIdList listCalendarItemsForRange(
      OperationContext octxt, long start, long end, int folderId)
      throws ServiceException {
    if (folderId == Mailbox.ID_AUTO_INCREMENT) {
      return new TypedIdList();
    }
    boolean success = false;
    try {
      mbox.beginReadTransaction("listCalendarItemsForRange", octxt);

      // if they specified a folder, make sure it actually exists
      mbox.getFolderById(folderId);

      // get the list of all visible calendar items in the specified folder
      TypedIdList ids = Mailbox.APPOINTMENT_REPOSITORY.listCalendars(mbox, start, end, folderId, null);
      success = true;
      return ids;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public List<Appointment> getCalendarItems(
      OperationContext octxt, int folderId) throws ServiceException {
    return mbox.getCalendarItemsForRange(octxt, -1, -1, folderId, null);
  }

  public void writeICalendarForCalendarItems(
      Writer writer,
      OperationContext octxt,
      Collection<Appointment> calItems,
      boolean useOutlookCompatMode,
      boolean ignoreErrors,
      boolean needAppleICalHacks,
      boolean trimCalItemsList)
      throws ServiceException {
    writeICalendarForCalendarItems(
        writer,
        octxt,
        calItems,
        null,
        useOutlookCompatMode,
        ignoreErrors,
        needAppleICalHacks,
        trimCalItemsList,
        false);
  }

  public void writeICalendarForCalendarItems(
      Writer writer,
      OperationContext octxt,
      Collection<Appointment> calItems,
      Folder f,
      boolean useOutlookCompatMode,
      boolean ignoreErrors,
      boolean needAppleICalHacks,
      boolean trimCalItemsList,
      boolean escapeHtmlTags)
      throws ServiceException {
    writeICalendarForCalendarItems(
        writer,
        octxt,
        calItems,
        f,
        useOutlookCompatMode,
        ignoreErrors,
        needAppleICalHacks,
        trimCalItemsList,
        escapeHtmlTags,
        false /* includeAttaches */);
  }

  public void writeICalendarForCalendarItems(
      Writer writer,
      OperationContext octxt,
      Collection<Appointment> calItems,
      Folder f,
      boolean useOutlookCompatMode,
      boolean ignoreErrors,
      boolean needAppleICalHacks,
      boolean trimCalItemsList,
      boolean escapeHtmlTags,
      boolean includeAttaches)
      throws ServiceException {
    mbox.lock.lock();
    try {
      writer.write("BEGIN:VCALENDAR\r\n");
      if (f != null) {
        writer.write("X-WR-CALNAME:");
        writer.write(f.getName());
        writer.write("\r\n");
        writer.write("X-WR-CALID:");
        writer.write(new ItemId(f).toString());
        writer.write("\r\n");
      }

      ZProperty prop;
      prop = new ZProperty(ICalTok.PRODID, ZCalendar.sCarbonioProdID);
      prop.toICalendar(writer, needAppleICalHacks);
      prop = new ZProperty(ICalTok.VERSION, ZCalendar.sIcalVersion);
      prop.toICalendar(writer, needAppleICalHacks);
      prop = new ZProperty(ICalTok.METHOD, ICalTok.PUBLISH.toString());
      prop.toICalendar(writer, needAppleICalHacks);

      // timezones
      ICalTimeZone localTz = Util.getAccountTimeZone(mbox.getAccount());
      TimeZoneMap tzmap = new TimeZoneMap(localTz);
      for (Appointment calItem : calItems) {
        tzmap.add(calItem.getTimeZoneMap());
      }
      // iterate the tzmap and add all the VTimeZone's
      for (Iterator<ICalTimeZone> iter = tzmap.tzIterator(); iter.hasNext(); ) {
        ICalTimeZone tz = iter.next();
        tz.newToVTimeZone().toICalendar(writer, needAppleICalHacks);
      }
      tzmap = null; // help keep memory consumption low

      // build all the event components and add them to the Calendar
      for (Iterator<Appointment> iter = calItems.iterator(); iter.hasNext(); ) {
        Appointment calItem = iter.next();
        boolean allowPrivateAccess =
            calItem.isPublic()
                || calItem.allowPrivateAccess(
                    octxt.getAuthenticatedUser(), octxt.isUsingAdminPrivileges());
        if (trimCalItemsList) {
          iter.remove(); // help keep memory consumption low
        }
        Invite[] invites = calItem.getInvites();
        if (invites != null && invites.length > 0) {
          boolean appleICalExdateHack =
              LC.calendar_apple_ical_compatible_canceled_instances.booleanValue();
          ZComponent[] comps = null;
          try {
            comps =
                Invite.toVComponents(
                    invites,
                    allowPrivateAccess,
                    useOutlookCompatMode,
                    appleICalExdateHack,
                    includeAttaches);
          } catch (ServiceException e) {
            if (ignoreErrors) {
              ZimbraLog.calendar.warn(
                  "Error retrieving iCalendar data for item %s: %s",
                  calItem.getId(), e.getMessage(), e);
            } else {
              throw e;
            }
          }
          if (comps != null) {
            for (ZComponent comp : comps) {
              comp.toICalendar(writer, needAppleICalHacks, escapeHtmlTags);
            }
          }
        }
      }

      writer.write("END:VCALENDAR\r\n");
    } catch (IOException e) {
      throw ServiceException.FAILURE("Error writing iCalendar", e);
    } finally {
      mbox.lock.release();
    }
  }

  public CalendarDataResult getCalendarSummaryForRange(
      OperationContext octxt, int folderId, long start, long end) throws ServiceException {
    mbox.lock.lock(false);
    try {
      Folder folder = mbox.getFolderById(folderId);
      if (!folder.canAccess(ACL.RIGHT_READ)) {
        throw ServiceException.PERM_DENIED(
            "you do not have sufficient permissions on folder " + folder.getName());
      }
      return CalendarCacheManager.getInstance()
          .getSummaryCache()
          .getCalendarSummary(octxt, mbox.getAccountId(), folderId, start, end, true);
    } finally {
      mbox.lock.release();
    }
  }

  public List<CalendarDataResult> getAllCalendarsSummaryForRange(
      OperationContext octxt, long start, long end) throws ServiceException {
    boolean success = false;
    try {
      // folder cache is populated in beginTransaction...
      mbox.beginReadTransaction("getAllCalendarsSummaryForRange", octxt);
      success = true;
      List<CalendarDataResult> list = new ArrayList<>();
      for (Folder folder : mbox.listAllFolders()) {
        if (folder.inTrash() || folder.inSpam()) {
          continue;
        }
        // Only look at folders of right view type.  We might have to relax this to allow
        // appointments/tasks
        // in any folder, but that requires scanning too many folders each time, most of which don't
        // contain
        // any calendar items.
        if (folder.getDefaultView() != MailItem.Type.APPOINTMENT) {
          continue;
        }
        try {
          if (!folder.canAccess(ACL.RIGHT_READ)) {
            continue;
          }
          CalendarDataResult result =
              CalendarCacheManager.getInstance()
                  .getSummaryCache()
                  .getCalendarSummary(
                      octxt, mbox.getAccountId(), folder.getId(), start, end, true);
          if (result != null) {
            list.add(result);
          }
        } catch (ServiceException se) {
          ZimbraLog.fb.info(
              "Problem getting calendar summary cache for folder '%s' - ignoring",
              folder.getName(), se);
          throw se;
        }
      }
      return list;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public com.zimbra.soap.mail.type.CalendarItemInfo getRemoteCalItemByUID(
      Account ownerAccount, String uid, boolean includeInvites, boolean includeContent)
      throws ServiceException {
    Options options = new Options();
    AuthToken authToken = AuthToken.getCsrfUnsecuredAuthToken(mbox.getAuthToken(mbox.getOperationContext()));
    options.setAuthToken(authToken.toZAuthToken());
    options.setTargetAccount(mbox.getAccount().getName());
    options.setTargetAccountBy(AccountBy.name);
    options.setUri(AccountUtil.getSoapUri(ownerAccount));
    options.setNoSession(true);
    ZMailbox zmbox = ZMailbox.getMailbox(options);
    try {
      return zmbox.getRemoteCalItemByUID(ownerAccount.getId(), uid, includeInvites, includeContent);
    } catch (ServiceException e) {
      String exceptionCode = e.getCode();
      if (exceptionCode.equals(AccountServiceException.NO_SUCH_ACCOUNT)
          || exceptionCode.equals(MailServiceException.NO_SUCH_CALITEM)) {
        ZimbraLog.calendar.debug(
            "Either remote acct or calendar item not found [%s]", exceptionCode);
      } else {
        ZimbraLog.calendar.debug(
            "Unexpected exception thrown when getting remote calendar item - ignoring", e);
      }
      return null;
    }
  }

  public void dismissCalendarItemAlarm(OperationContext octxt, int calItemId, long dismissedAt)
      throws ServiceException {
    DismissCalendarItemAlarm redoRecorder =
        new DismissCalendarItemAlarm(mbox.getId(), calItemId, dismissedAt);
    boolean success = false;
    try {
      mbox.beginTransaction("dismissAlarm", octxt, redoRecorder);
      Appointment calItem = mbox.getCalendarItemById(octxt, calItemId);
      if (calItem == null) {
        throw MailServiceException.NO_SUCH_CALITEM(calItemId);
      }
      mbox.markItemModified(calItem, Change.INVITE);
      calItem.snapshotRevision();
      calItem.updateNextAlarm(dismissedAt + 1, true);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void snoozeCalendarItemAlarm(OperationContext octxt, int calItemId, long snoozeUntil)
      throws ServiceException {
    SnoozeCalendarItemAlarm redoRecorder =
        new SnoozeCalendarItemAlarm(mbox.getId(), calItemId, snoozeUntil);
    boolean success = false;
    try {
      mbox.beginTransaction("snoozeAlarm", octxt, redoRecorder);
      Appointment calItem = mbox.getCalendarItemById(octxt, calItemId);
      if (calItem == null) {
        throw MailServiceException.NO_SUCH_CALITEM(calItemId);
      }
      mbox.markItemModified(calItem, Change.INVITE);
      calItem.snapshotRevision();
      calItem.updateNextAlarm(snoozeUntil, false);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public void enableSharedReminder(OperationContext octxt, int mountpointId, boolean enable)
      throws ServiceException {
    EnableSharedReminder redoRecorder = new EnableSharedReminder(mbox.getId(), mountpointId, enable);

    boolean success = false;
    try {
      mbox.beginTransaction("enableSharedReminders", octxt, redoRecorder);
      Mountpoint mpt = mbox.getMountpointById(octxt, mountpointId);
      mpt.enableReminder(enable);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }
}
