// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.MoreObjects;
import com.zimbra.client.ZMailbox.Options;
import com.zimbra.client.ZMailbox;
import com.zimbra.common.account.Key.AccountBy;
import com.zimbra.common.calendar.ICalTimeZone;
import com.zimbra.common.calendar.ParsedDateTime;
import com.zimbra.common.calendar.TimeZoneMap;
import com.zimbra.common.calendar.ZCalendar.ICalTok;
import com.zimbra.common.calendar.ZCalendar.ZComponent;
import com.zimbra.common.calendar.ZCalendar.ZProperty;
import com.zimbra.common.calendar.ZCalendar.ZVCalendar;
import com.zimbra.common.calendar.ZCalendar;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.StringUtil;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.fb.FreeBusy;
import com.zimbra.cs.fb.FreeBusyQuery;
import com.zimbra.cs.fb.LocalFreeBusyProvider;
import com.zimbra.cs.mailbox.Appointment.AlarmData;
import com.zimbra.cs.mailbox.Appointment.CalendarMetadata;
import com.zimbra.cs.mailbox.Appointment.ReplyInfo;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.Tag.NormalizedTags;
import com.zimbra.cs.mailbox.calendar.CalendarMailSender;
import com.zimbra.cs.mailbox.calendar.IcalXmlStrMap;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.mailbox.calendar.RecurId;
import com.zimbra.cs.mailbox.calendar.Util;
import com.zimbra.cs.mailbox.calendar.ZOrganizer;
import com.zimbra.cs.mailbox.calendar.cache.CalSummaryCache.CalendarDataResult;
import com.zimbra.cs.mailbox.calendar.cache.CalendarCacheManager;
import com.zimbra.cs.mailbox.util.TypedIdList;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.redolog.op.CreateCalendarItemPlayer;
import com.zimbra.cs.redolog.op.CreateCalendarItemRecorder;
import com.zimbra.cs.redolog.op.CreateInvite;
import com.zimbra.cs.redolog.op.DismissCalendarItemAlarm;
import com.zimbra.cs.redolog.op.EnableSharedReminder;
import com.zimbra.cs.redolog.op.ICalReply;
import com.zimbra.cs.redolog.op.ModifyInvitePartStat;
import com.zimbra.cs.redolog.op.SetCalendarItem;
import com.zimbra.cs.redolog.op.SnoozeCalendarItemAlarm;
import com.zimbra.cs.service.util.ItemId;
import com.zimbra.cs.session.PendingModifications.Change;
import com.zimbra.cs.util.AccountUtil.AccountAddressMatcher;
import com.zimbra.cs.util.AccountUtil;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.mail.internet.MimeMessage;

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
      new MailboxFolders(mbox).getFolderById(folderId);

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
    return getCalendarItemsForRange(octxt, -1, -1, folderId, null);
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
        if (invites.length > 0) {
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
      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);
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
      Appointment calItem = getCalendarItemById(octxt, calItemId);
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
      Appointment calItem = getCalendarItemById(octxt, calItemId);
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
      Mountpoint mpt = new MailboxFolders(mbox).getMountpointById(octxt, mountpointId);
      mpt.enableReminder(enable);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Collection<CalendarMetadata> getCalendarItemMetadata(
      int folderId, long start, long end) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getCalendarItemMetadata", null);
      Folder f = new MailboxFolders(mbox).getFolderById(folderId);
      if (!f.canAccess(ACL.RIGHT_READ)) {
        throw ServiceException.PERM_DENIED("you do not have sufficient permissions");
      }
      success = true;
      return Mailbox.APPOINTMENT_REPOSITORY.getCalendarMetadata(f, start, end);
    } finally {
      mbox.endTransaction(success);
    }
  }

  private void checkCalendarType(MailItem item) throws ServiceException {
    MailItem.Type type = item.getType();
    if (type != MailItem.Type.APPOINTMENT) {
      throw MailServiceException.NO_SUCH_CALITEM(item.getId());
    }
  }

  /**
   * Get Calendar entry associated with {@code id} as long as the calendar belongs to this mailbox
   * Note: This means that entries for mounted calendars are NOT returned.
   */
  public Appointment getCalendarItemById(OperationContext octxt, ItemId id)
      throws ServiceException {
    if ((id == null) || (!id.belongsTo(mbox))) {
      return null;
    }
    return getCalendarItemById(octxt, id.getId());
  }

  public Appointment getCalendarItemById(OperationContext octxt, int id) throws ServiceException {
    mbox.lock.lock(false);
    try {
      MailItem item = mbox.getItemById(octxt, id, MailItem.Type.UNKNOWN);
      checkCalendarType(item);
      return (Appointment) item;
    } finally {
      mbox.lock.release();
    }
  }

  Appointment getCalendarItemById(int id) throws ServiceException {
    MailItem item = mbox.getItemById(id, MailItem.Type.UNKNOWN);
    checkCalendarType(item);
    return (Appointment) item;
  }

  Appointment getCalendarItem(MailItem.UnderlyingData data) throws ServiceException {
    return (Appointment) mbox.getItem(data);
  }

  public Appointment getAppointmentById(OperationContext octxt, int id) throws ServiceException {
    return (Appointment) mbox.getItemById(octxt, id, MailItem.Type.APPOINTMENT);
  }

  /**
   * Returns a <tt>Collection</tt> of all {@link CalendarItem}s which overlap the specified time
   * period. There is no guarantee that the returned calendar items actually contain a recurrence
   * within the range; all that is required is that there is some intersection between the
   * (<tt>start</tt>, <tt>end</tt>) range and the period from the start time of the calendar item's
   * first recurrence to the end time of its last recurrence.
   *
   * <p>If a <tt>folderId</tt> is specified, only calendar items in that folder are returned. If
   * {@link Mailbox#ID_AUTO_INCREMENT} is passed in as the <tt>folderId</tt>, all calendar items not in
   * <tt>Spam</tt> or <tt>Trash</tt> are returned.
   *
   * @param octxt The {@link OperationContext}.
   * @param type If MailItem.TYPE_APPOINTMENT or MailItem.TYPE_UNKNOWN return only appointments.
   * @param start The start time of the range, in milliseconds. <tt>-1</tt> means to leave the start
   *     time unconstrained.
   * @param end The end time of the range, in milliseconds. <tt>-1</tt> means to leave the end time
   *     unconstrained.
   * @param folderId The folder to search for matching calendar items, or {@link Mailbox#ID_AUTO_INCREMENT}
   *     to search all non-Spam and Trash folders in the mailbox.
   * @perms {@link ACL#RIGHT_READ} on all returned calendar items.
   * @throws ServiceException
   */
  public List<Appointment> getCalendarItemsForRange(
      OperationContext octxt,
      long start,
      long end,
      int folderId,
      int[] excludeFolders)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getCalendarItemsForRange", octxt);

      // if they specified a folder, make sure it actually exists
      if (folderId != Mailbox.ID_AUTO_INCREMENT) {
        new MailboxFolders(mbox).getFolderById(folderId);
      }

      // get the list of all visible calendar items in the specified folder
      List<Appointment> calItems = new ArrayList<>();
      List<MailItem.UnderlyingData> invData =
          Mailbox.APPOINTMENT_REPOSITORY.getCalendars(mbox, start, end, folderId, excludeFolders);
      for (MailItem.UnderlyingData data : invData) {
        try {
          Appointment calItem = getCalendarItem(data);
          if (folderId == calItem.getFolderId()
              || (folderId == Mailbox.ID_AUTO_INCREMENT && calItem.inMailbox())) {
            if (calItem.canAccess(ACL.RIGHT_READ)) {
              calItems.add(calItem);
            }
          }
        } catch (ServiceException e) {
          ZimbraLog.calendar.warn(
              "Error while retrieving calendar item "
                  + data.id
                  + " in mailbox "
                  + mbox.getId()
                  + "; skipping item",
              e);
        }
      }
      success = true;
      return calItems;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public FreeBusy getFreeBusy(OperationContext octxt, Account account, long start, long end, int folder)
      throws ServiceException {
    return getFreeBusy(octxt, account.getName(), start, end, folder, null);
  }

  public FreeBusy getFreeBusy(OperationContext octxt, Account account, long start, long end, Appointment exAppt)
      throws ServiceException {
    return getFreeBusy(
        octxt, account.getName(), start, end, FreeBusyQuery.CALENDAR_FOLDER_ALL, exAppt);
  }

  public FreeBusy getFreeBusy(
      OperationContext octxt, String name, long start, long end, int folder, Appointment exAppt)
      throws ServiceException {
    mbox.lock.lock(false);
    try {
      Account authAcct;
      boolean asAdmin;
      if (octxt != null) {
        authAcct = octxt.getAuthenticatedUser();
        asAdmin = octxt.isUsingAdminPrivileges();
      } else {
        authAcct = null;
        asAdmin = false;
      }
      return LocalFreeBusyProvider.getFreeBusyList(
          authAcct, asAdmin, mbox, name, start, end, folder, exAppt);
    } finally {
      mbox.lock.release();
    }
  }

  public Appointment getCalendarItemByUid(OperationContext octxt, String uid)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getCalendarItemByUid", octxt);
      MailItem.UnderlyingData data = Mailbox.APPOINTMENT_REPOSITORY.getCalendar(mbox, uid);
      Appointment calItem = (Appointment) mbox.getItem(data);
      success = true;
      return calItem;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Map<String, Appointment> getCalendarItemsByUid(OperationContext octxt, List<String> uids)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getCalendarItemsByUid", octxt);
      ArrayList<String> uidList = new ArrayList<>(uids);
      Map<String, Appointment> calItems = new HashMap<>();
      List<MailItem.UnderlyingData> invData = Mailbox.APPOINTMENT_REPOSITORY.getCalendars(mbox, uids);
      for (MailItem.UnderlyingData data : invData) {
        try {
          Appointment calItem = getCalendarItem(data);
          calItems.put(calItem.getUid(), calItem);
          uidList.remove(calItem.getUid());
        } catch (ServiceException e) {
          ZimbraLog.calendar.warn(
              "Error while retrieving calendar item %d; skipping item", data.id, e);
        }
      }
      success = true;
      for (String missingUid : uidList) {
        calItems.put(missingUid, null);
      }
      return calItems;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * @param exceptions can be NULL
   * @return calendar item ID
   */
  public Appointment setCalendarItem(
      OperationContext octxt,
      int folderId,
      int flags,
      String[] tags,
      SetCalendarItemData defaultInv,
      SetCalendarItemData[] exceptions,
      List<ReplyInfo> replies,
      long nextAlarm)
      throws ServiceException {
    flags = (flags & ~Flag.FLAGS_SYSTEM);
    SetCalendarItem redoRecorder =
        new SetCalendarItem(mbox.getId(), mbox.attachmentsIndexingEnabled(), flags, tags);

    boolean success = false;
    try {
      mbox.beginTransaction("setCalendarItem", octxt, redoRecorder);
      Tag.NormalizedTags ntags = new Tag.NormalizedTags(mbox, tags);

      // Make a single list containing default and exceptions.
      int scidLen = (defaultInv != null ? 1 : 0) + (exceptions != null ? exceptions.length : 0);
      List<SetCalendarItemData> scidList = new ArrayList<>(scidLen);
      if (defaultInv != null) {
        defaultInv.invite.setLastFullSeqNo(defaultInv.invite.getSeqNo());
        scidList.add(defaultInv);
      }
      if (exceptions != null) {
        for (SetCalendarItemData scid : exceptions) {
          scid.invite.setLastFullSeqNo(scid.invite.getSeqNo());
          scidList.add(scid);
        }
      }

      Appointment calItem = null;

      // bug 19868: Preserve invId of existing Invites.  We have to do this before making any
      // calls to processNewInvite() because it'll delete all existing Invites and we'll lose
      // old invId information.
      if (!scidList.isEmpty()) {
        calItem = getCalendarItemByUid(octxt, scidList.get(0).invite.getUid());
        for (SetCalendarItemData scid : scidList) {
          int idBeingSet = scid.invite.getMailItemId();
          if (idBeingSet <= 0) {
            if (calItem != null) {
              Invite currInv = calItem.getInvite(scid.invite.getRecurId());
              if (currInv != null) {
                scid.invite.setInviteId(currInv.getMailItemId());
                // Carry over local-only setting.
                boolean currLO = currInv.isLocalOnly();
                boolean newLO = scid.invite.isLocalOnly();
                scid.invite.setLocalOnly(currLO && newLO);
              } else {
                scid.invite.setInviteId(mbox.getNextItemId(Mailbox.ID_AUTO_INCREMENT));
              }
            } else {
              scid.invite.setInviteId(mbox.getNextItemId(Mailbox.ID_AUTO_INCREMENT));
            }
          }
        }

        // If modifying an existing calendar item, inherit intended f/b from old version
        // if new version doesn't specify it.  (bug 41002)
        if (calItem != null && calItem.getFolderId() != Mailbox.ID_FOLDER_TRASH) {
          Invite currSeries = calItem.getDefaultInviteOrNull();
          for (SetCalendarItemData scid : scidList) {
            if (!scid.invite.hasFreeBusy()) {
              Invite currInv = calItem.getInvite(scid.invite.getRecurId());
              if (currInv == null) { // Inherit from series as fallback.
                currInv = currSeries;
              }
              if (currInv != null && currInv.hasFreeBusy()) {
                if (scid.invite.isTransparent()) {
                  // New invite is transparent.  New intended f/b must be free.
                  scid.invite.setFreeBusy(IcalXmlStrMap.FBTYPE_FREE);
                } else {
                  // New invite is opaque.
                  if (IcalXmlStrMap.FBTYPE_FREE.equals(currInv.getFreeBusy())) {
                    // An opaque invite cannot have intended f/b value of free.  Make it busy.
                    scid.invite.setFreeBusy(IcalXmlStrMap.FBTYPE_BUSY);
                  } else {
                    // Current intended f/b has a non-free value, so keep it.  It's better
                    // to preserve tentative or OOO value than to unconditionally change to busy.
                    scid.invite.setFreeBusy(currInv.getFreeBusy());
                  }
                }
              }
            }
          }
        }
      }

      // trace logging
      if (!scidList.isEmpty()) {
        Invite invLog = scidList.get(0).invite;
        String idStr = calItem != null ? Integer.toString(calItem.getId()) : "(new)";
        ZimbraLog.calendar.info(
            "setCalendarItem: id=%s, folderId=%d, subject=\"%s\", UID=%s",
            idStr,
            folderId,
            (invLog != null && invLog.isPublic() ? invLog.getName() : "(private)"),
            invLog.getUid());
      }

      redoRecorder.setData(defaultInv, exceptions, replies, nextAlarm);

      AlarmData oldAlarmData = null;
      for (SetCalendarItemData scid : scidList) {
        if (scid.message == null) {
          scid.invite.setDontIndexMimeMessage(
              true); // the MimeMessage is fake, so we don't need to index it
          String desc = scid.invite.getDescription();
          if (desc != null && desc.length() > Invite.getMaxDescInMeta()) {
            MimeMessage mm = CalendarMailSender.createCalendarMessage(scid.invite);
            scid.message =
                new ParsedMessage(
                    mm, octxt == null ? System.currentTimeMillis() : octxt.getTimestamp(), true);
          }
        }
      }

      if (scidList.size() > 0) {
        SetCalendarItemData scid = scidList.get(0);
        if (calItem == null) {
          // ONLY create an calendar item if this is a REQUEST method...otherwise don't.
          String method = scid.invite.getMethod();
          if ("REQUEST".equals(method) || "PUBLISH".equals(method)) {
            try {
              calItem =
                  createCalendarItem(
                      folderId,
                      flags,
                      ntags,
                      scid.invite.getUid(),
                      scid.message,
                      scid.invite);
            } catch (MailServiceException e) {
              if (e.getCode() == MailServiceException.ALREADY_EXISTS) {
                // bug 49106 - did not find the appointment above in getCalendarItemByUid(), but the
                // mail_item exists
                ZimbraLog.calendar.error(
                    "failed to create calendar item; already exists. cause: "
                        + (scidList.isEmpty()
                            ? "no items in uid list."
                            : "uid not found in appointment: "
                                + scidList.get(0).invite.getUid()
                                + " or bad mail_item type"));
              }
              throw e;
            }
          } else {
            return null; // for now, just ignore this Invitation
          }
        } else {
          calItem.snapshotRevision();

          // Preserve alarm time before any modification is made to the item.
          if (calItem.getAlarmData() != null) {
            oldAlarmData = (AlarmData) calItem.getAlarmData().clone();
          }

          calItem.setTags(flags, ntags);
          calItem.processNewInvite(
              scid.message,
              scid.invite,
              folderId,
              nextAlarm,
              false /* preserveAlarms */,
              true /* replaceExistingInvites */,
              false /* updatePrevFolders */);
        }
        redoRecorder.setCalendarItemAttrs(calItem.getId(), calItem.getFolderId());
      }
      if (scidList.size() > 1) {
        // remove the first one. it is already processed
        scidList.remove(0);
        // exceptions
        calItem.processNewInviteExceptions(scidList, folderId, nextAlarm);
      }

      // Recompute alarm time after processing all Invites.
      if (nextAlarm == Appointment.NEXT_ALARM_KEEP_CURRENT) {
        nextAlarm =
            oldAlarmData != null ? oldAlarmData.getNextAt() : Appointment.NEXT_ALARM_FROM_NOW;
      }
      calItem.updateNextAlarm(nextAlarm, oldAlarmData, false);

      // Override replies list if one is provided.
      // Null list means keep existing replies.  Empty list means to clear existing replies.
      // List with one or more replies means replacing existing replies.
      if (replies != null) {
        calItem.setReplies(replies);
      }
      mbox.index.add(calItem);

      success = true;
      return calItem;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public AddInviteData addInvite(OperationContext octxt, Invite inv, int folderId)
      throws ServiceException {
    boolean addRevision = true; // Always rev the calendar item.
    return addInvite(octxt, inv, folderId, null, false, false, addRevision, false);
  }

  public AddInviteData addInvite(
      OperationContext octxt, Invite inv, int folderId, ParsedMessage pm, boolean updatePrevFolders)
      throws ServiceException {
    boolean addRevision = true; // Always rev the calendar item.
    return addInvite(octxt, inv, folderId, pm, false, false, addRevision, updatePrevFolders);
  }

  public AddInviteData addInvite(
      OperationContext octxt,
      Invite inv,
      int folderId,
      boolean preserveExistingAlarms,
      boolean addRevision)
      throws ServiceException {
    return addInvite(octxt, inv, folderId, null, preserveExistingAlarms, false, addRevision);
  }

  public AddInviteData addInvite(
      OperationContext octxt,
      Invite inv,
      int folderId,
      ParsedMessage pm,
      boolean preserveExistingAlarms,
      boolean discardExistingInvites,
      boolean addRevision)
      throws ServiceException {
    return addInvite(
        octxt,
        inv,
        folderId,
        pm,
        preserveExistingAlarms,
        discardExistingInvites,
        addRevision,
        false);
  }

  /**
   * Directly add an Invite into the system...this process also gets triggered when we add a Message
   * that has a text/calendar Mime part: but this API is useful when you don't want to add a
   * corresponding message.
   *
   * @param octxt
   * @param inv
   * @param folderId
   * @param pm NULL is OK here
   * @param preserveExistingAlarms
   * @param discardExistingInvites
   * @param addRevision if true and revisioning is enabled and calendar item exists already, add a
   *     revision with current snapshot of the calendar item
   * @param updatePrevFolders
   * @return AddInviteData
   * @throws ServiceException
   */
  public AddInviteData addInvite(
      OperationContext octxt,
      Invite inv,
      int folderId,
      ParsedMessage pm,
      boolean preserveExistingAlarms,
      boolean discardExistingInvites,
      boolean addRevision,
      boolean updatePrevFolders)
      throws ServiceException {
    if (pm == null) {
      inv.setDontIndexMimeMessage(true); // the MimeMessage is fake, so we don't need to index it
      String desc = inv.getDescription();
      if (inv.hasAttachment() || (desc != null && (desc.length() > Invite.getMaxDescInMeta()))) {
        MimeMessage mm = CalendarMailSender.createCalendarMessage(inv);
        pm =
            new ParsedMessage(
                mm, octxt == null ? System.currentTimeMillis() : octxt.getTimestamp(), true);
      }
    }

    if (inv.getXZimbraDescriptionHtml() == null) {
      String htmlDesc = new MailboxMail(mbox).getMsgHtmlDesc(pm);
      if (!StringUtil.isNullOrEmpty(htmlDesc)) {
        inv.setXZimbraDescriptionHtml(htmlDesc);
      }
    }

    byte[] data = null;
    try {
      if (pm != null) {
        data = pm.getRawData();
      }
    } catch (IOException ioe) {
      throw ServiceException.FAILURE("Caught IOException", ioe);
    }

    CreateInvite redoRecorder =
        new CreateInvite(
            mbox.getId(), inv, folderId, data, preserveExistingAlarms, discardExistingInvites, addRevision);

    boolean success = false;
    try {
      mbox.beginTransaction("addInvite", octxt, redoRecorder);
      CreateInvite redoPlayer = (octxt == null ? null : (CreateInvite) octxt.getPlayer());

      if (redoPlayer == null || redoPlayer.getCalendarItemId() == 0) {
        int currId = inv.getMailItemId();
        if (currId <= 0) {
          inv.setInviteId(mbox.getNextItemId(Mailbox.ID_AUTO_INCREMENT));
        } else {
          inv.setInviteId(currId);
        }
      }

      Appointment calItem = getCalendarItemByUid(octxt, inv.getUid());
      boolean processed = true;
      if (calItem == null) {
        // ONLY create an calendar item if this is a REQUEST method...otherwise don't.
        if (inv.getMethod().equals("REQUEST") || inv.getMethod().equals("PUBLISH")) {
          calItem = createCalendarItem(folderId, 0, null, inv.getUid(), pm, inv);
        } else {
          return null; // for now, just ignore this Invitation
        }
      } else {
        if (!mbox.checkItemChangeID(calItem)) {
          throw MailServiceException.MODIFY_CONFLICT();
        }
        if (inv.getMethod().equals("REQUEST") || inv.getMethod().equals("PUBLISH")) {
          // Preserve invId.  (bug 19868)
          Invite currInv = calItem.getInvite(inv.getRecurId());
          if (currInv != null) {
            inv.setInviteId(currInv.getMailItemId());
          }
        }
        if (addRevision) {
          calItem.snapshotRevision();
        }
        processed =
            calItem.processNewInvite(
                pm,
                inv,
                folderId,
                Appointment.NEXT_ALARM_KEEP_CURRENT,
                preserveExistingAlarms,
                discardExistingInvites,
                updatePrevFolders);
      }

      if (Invite.isOrganizerMethod(
          inv.getMethod())) { // Don't update the index for replies. (bug 55317)
        mbox.index.add(calItem);
      }

      redoRecorder.setCalendarItemAttrs(calItem.getId(), calItem.getFolderId());

      success = true;
      if (processed) {
        return new AddInviteData(
            calItem.getId(),
            inv.getMailItemId(),
            inv.getComponentNum(),
            calItem.getModifiedSequence(),
            calItem.getSavedSequence());
      } else {
        return null;
      }
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Process an iCalendar REPLY containing a single VEVENT or VTODO.
   *
   * @param inv REPLY iCalendar object
   */
  public void processICalReply(OperationContext octxt, Invite inv, String sender)
      throws ServiceException {
    ICalReply redoRecorder = new ICalReply(mbox.getId(), inv, sender);
    boolean success = false;
    try {
      mbox.beginTransaction("iCalReply", octxt, redoRecorder);
      String uid = inv.getUid();
      Appointment calItem = getCalendarItemByUid(octxt, uid);
      if (calItem == null) {
        ZimbraLog.calendar.warn("Unknown calendar item UID %s", uid);
        return;
      }
      calItem.snapshotRevision();
      calItem.processNewInviteReply(
          inv, sender, false /* don't update prev folders */, mbox.new NextItemIdGetter());
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  void processICalReplies(OperationContext octxt, ZVCalendar cal, String sender)
      throws ServiceException {
    // Reply from Outlook will usually have PRODID set to the following:
    //
    // Outlook2007+ZCO: PRODID:-//Microsoft Corporation//Outlook 12.0 MIMEDIR//EN
    // Outlook2010+ZCO: PRODID:-//Microsoft Corporation//Outlook 14.0 MIMEDIR//EN
    // Outlook20xx+Exchange: PRODID:Microsoft Exchange Server 2007
    //   (if Exchange is Exchange 2007; Exchange 2010 probably works similarly)
    //
    // Lowest common denominator is "Microsoft" substring.
    String prodId = cal.getPropVal(ICalTok.PRODID, null);
    boolean fromOutlook = prodId != null && prodId.toLowerCase().contains("microsoft");

    AccountAddressMatcher acctMatcher = new AccountAddressMatcher(mbox.getAccount());
    List<Invite> components = Invite.createFromCalendar(mbox.getAccount(), null, cal, false);
    for (Invite inv : components) {
      String orgAddress;
      if (inv.hasOrganizer()) {
        ZOrganizer org = inv.getOrganizer();
        orgAddress = org.getAddress();
      } else {
        ZimbraLog.calendar.warn("No ORGANIZER found in REPLY.  Assuming current mailbox.");
        orgAddress = mbox.getAccount().getName();
      }
      if (acctMatcher.matches(orgAddress)) {
        // bug 62042: Fixup bad RECURRENCE-ID sent by Outlook when replying to an orphan instance.
        // Date is correct relative to the organizer's time zone, but time is set to 000000 and
        // the time zone is set to the attendee's time zone.  Fix it up by taking the series DTSTART
        // in the organizer's appointment and replacing the date part with the value from supplied
        // RECURRENCE-ID.
        if (fromOutlook && !inv.isAllDayEvent() && inv.hasRecurId()) {
          RecurId rid = inv.getRecurId();
          if (rid.getDt() != null && rid.getDt().hasZeroTime()) {
            Appointment calItem = getCalendarItemByUid(octxt, inv.getUid());
            if (calItem != null) {
              Invite seriesInv = calItem.getDefaultInviteOrNull();
              if (seriesInv != null) {
                ParsedDateTime seriesDtStart = seriesInv.getStartTime();
                if (seriesDtStart != null) {
                  ParsedDateTime fixedDt = seriesDtStart.cloneWithNewDate(rid.getDt());
                  RecurId fixedRid = new RecurId(fixedDt, rid.getRange());
                  ZimbraLog.calendar.debug(
                      "Fixed up invalid RECURRENCE-ID with zero time; before=[%s], after=[%s]",
                      rid, fixedRid);
                  inv.setRecurId(fixedRid);
                }
              }
            }
          }
        }
        processICalReply(octxt, inv, sender);
      } else {
        Account orgAccount = inv.getOrganizerAccount();
        // Unknown organizer
        if (orgAccount == null) {
          ZimbraLog.calendar.warn("Unknown organizer " + orgAddress + " in REPLY");
          continue;
        }
        if (Provisioning.getInstance().onLocalServer(orgAccount)) {
          // Run in the context of organizer's mailbox.
          Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(orgAccount);
          OperationContext orgOctxt = new OperationContext(mbox);
          new MailboxCalendar(mbox).processICalReply(orgOctxt, inv, sender);
        } else {
          // Organizer's mailbox is on a remote server.
          String uri = AccountUtil.getSoapUri(orgAccount);
          if (uri == null) {
            ZimbraLog.calendar.warn("Unable to determine URI for organizer account %s", orgAddress);
            continue;
          }
          try {
            // TODO: Get the iCalendar data from the
            // MIME part since we already have it.
            String ical;
            try (StringWriter sr = new StringWriter()) {
              inv.setMethod(ICalTok.REPLY.toString());
              inv.newToICalendar(true).toICalendar(sr);
              ical = sr.toString();
            }
            Options options = new Options();
            AuthToken authToken = AuthToken.getCsrfUnsecuredAuthToken(mbox.getAuthToken(octxt));
            options.setAuthToken(authToken.toZAuthToken());
            options.setTargetAccount(orgAccount.getName());
            options.setTargetAccountBy(AccountBy.name);
            options.setUri(uri);
            options.setNoSession(true);
            ZMailbox zmbox = ZMailbox.getMailbox(options);
            zmbox.setAccountId(orgAccount.getId());
            zmbox.iCalReply(ical, sender);
          } catch (IOException e) {
            throw ServiceException.FAILURE(
                "Error while posting REPLY to organizer mailbox host", e);
          }
        }
      }
    }
  }

  /**
   * Modify the Participant-Status of your LOCAL data part of an calendar item -- this is used when
   * you Reply to an Invite so that you can track the fact that you've replied to it.
   */
  public void modifyPartStat(
      OperationContext octxt,
      int calItemId,
      RecurId recurId,
      String cnStr,
      String addressStr,
      String cutypeStr,
      String roleStr,
      String partStatStr,
      Boolean rsvp,
      int seqNo,
      long dtStamp)
      throws ServiceException {

    ModifyInvitePartStat redoRecorder =
        new ModifyInvitePartStat(
            mbox.getId(),
            calItemId,
            recurId,
            cnStr,
            addressStr,
            cutypeStr,
            roleStr,
            partStatStr,
            rsvp,
            seqNo,
            dtStamp);

    boolean success = false;
    try {
      mbox.beginTransaction("updateInvitePartStat", octxt, redoRecorder);
      Appointment calItem = getCalendarItemById(calItemId);
      Account acct = mbox.getAccount();
      mbox.markItemModified(calItem, Change.INVITE);
      calItem.modifyPartStat(
          acct, recurId, cnStr, addressStr, cutypeStr, roleStr, partStatStr, rsvp, seqNo, dtStamp);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  Appointment createCalendarItem(
      int folderId,
      int flags,
      NormalizedTags ntags,
      String uid,
      ParsedMessage pm,
      Invite invite)
      throws ServiceException {
    // FIXME: assuming that we're in the middle of a AddInvite op
    CreateCalendarItemPlayer redoPlayer =
        (CreateCalendarItemPlayer) mbox.currentChange().getRedoPlayer();
    CreateCalendarItemRecorder redoRecorder =
        (CreateCalendarItemRecorder) mbox.currentChange().getRedoRecorder();

    int newCalItemId =
        redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getCalendarItemId();
    int createId = mbox.getNextItemId(newCalItemId);

    Appointment calItem =
        Appointment.create(
            createId,
            new MailboxFolders(mbox).getFolderById(folderId),
            flags,
            ntags,
            uid,
            pm,
            invite);

    if (redoRecorder != null) {
      redoRecorder.setCalendarItemAttrs(calItem.getId(), calItem.getFolderId());
    }
    return calItem;
  }

  public static final class SetCalendarItemData {
    public Invite invite;
    public ParsedMessage message;

    @Override
    public String toString() {
      return MoreObjects.toStringHelper(this)
          .add("inv", invite)
          .add("hasBody", message != null)
          .toString();
    }
  }

  public static final class AddInviteData {
    public final int calItemId;
    public final int invId;
    public final int compNum;
    public final int modSeq;
    public final int rev;

    AddInviteData(int calItemId, int invId, int compNum, int modSeq, int rev) {
      this.calItemId = calItemId;
      this.invId = invId;
      this.compNum = compNum;
      this.modSeq = modSeq;
      this.rev = rev;
    }
  }
}
