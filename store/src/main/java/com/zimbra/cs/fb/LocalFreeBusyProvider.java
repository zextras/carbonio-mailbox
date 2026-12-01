// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.fb;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.AccessManager;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.GuestAccount;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.Rights.User;
import com.zimbra.cs.fb.FreeBusy.FBInstance;
import com.zimbra.cs.fb.FreeBusy.Interval;
import com.zimbra.cs.fb.FreeBusy.IntervalList;
import com.zimbra.cs.mailbox.Appointment;
import com.zimbra.cs.mailbox.Flag;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxCalendar;
import com.zimbra.cs.mailbox.MailboxFolders;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.calendar.IcalXmlStrMap;
import com.zimbra.cs.mailbox.calendar.cache.CalSummaryCache.CalendarDataResult;
import com.zimbra.cs.mailbox.calendar.cache.CalendarItemData;
import com.zimbra.cs.mailbox.calendar.cache.FullInstanceData;
import com.zimbra.cs.mailbox.calendar.cache.InstanceData;

public class LocalFreeBusyProvider {

    /**
     *
     * @param mbox
     * @param start
     * @param end
     * @param folder folder to run free/busy search on; FreeBusyQuery.CALENDAR_FOLDER_ALL (-1) for all folders
     * @param exAppt appointment to exclude; calculate free/busy assuming
     *               the specified appointment wasn't there
     * @return
     * @throws ServiceException
     */
    public static FreeBusy getFreeBusyList(
            Account authAcct, boolean asAdmin, Mailbox mbox, String name, long start, long end, int folder, Appointment exAppt)
    throws ServiceException {
        AccessManager accessMgr = AccessManager.getInstance();
        boolean accountAceAllowed = accessMgr.canDo(authAcct,
            Provisioning.getInstance().getAccountByMailbox(mbox), User.R_viewFreeBusy, asAdmin);
         
        // Check effective domain/global setting for public (unauthenticated) access
        if (accountAceAllowed && authAcct instanceof GuestAccount) {
            try {
                Provisioning provisioning = Provisioning.getInstance();
                Account targetAccount = Provisioning.getInstance().getAccountByMailbox(mbox);
                Domain targetDomain = provisioning.getDomain(targetAccount);
                boolean publicFreeBusyAllowed = targetDomain != null
                        ? targetDomain.getBooleanAttr(Provisioning.A_carbonioPublicFreeBusyAllowed, false)
                        : provisioning.getConfig().getBooleanAttr(Provisioning.A_carbonioPublicFreeBusyAllowed, false);

                if (!publicFreeBusyAllowed) {
                    accountAceAllowed = false;
                    ZimbraLog.fb.debug("Public free/busy access denied - carbonioPublicFreeBusyAllowed=false");
                }
            } catch (ServiceException e) {
                ZimbraLog.fb.debug("Error checking public free/busy access configuration", e);
            }
        }
         
        int numAllowedFolders = 0;

        int exApptId = exAppt == null ? -1 : exAppt.getId();

        IntervalList intervals = new IntervalList(start, end);

        List<CalendarDataResult> calDataResultList;
        if (folder == FreeBusyQuery.CALENDAR_FOLDER_ALL) {
            calDataResultList = new MailboxCalendar(mbox).getAllCalendarsSummaryForRange(null, start, end);
        } else {
            calDataResultList = new ArrayList<>(1);
            calDataResultList.add(new MailboxCalendar(mbox).getCalendarSummaryForRange(null, folder, start, end));
        }
        for (CalendarDataResult result : calDataResultList) {
            int folderId = result.data.getFolderId();
            Folder f = new MailboxFolders(mbox).getFolderById(null, folderId);
            if ((f.getFlagBitmask() & Flag.BITMASK_EXCLUDE_FREEBUSY) != 0) {
                ZimbraLog.fb.debug("Calendar '%s' id=%s ignored - has EXCLUDE_FREEBUSY flag set", f.getName(), folderId);
                continue;
            }
            // Free/busy must be allowed by folder or at account-level.
            boolean folderFBAllowed = Appointment.allowFreeBusyAccess(f, authAcct, asAdmin);
            if (folderFBAllowed)
                ++numAllowedFolders;
            if (!folderFBAllowed && !accountAceAllowed) {
                ZimbraLog.fb.debug("Calendar '%s' id=%s ignored - folderFBAllowed=%s accountAceAllowed=%s",
                        f.getName(), folderId, folderFBAllowed, accountAceAllowed);
                continue;
            }
            for (Iterator<CalendarItemData> iter = result.data.calendarItemIterator(); iter.hasNext(); ) {
                CalendarItemData appt = iter.next();
                int apptId = appt.getCalItemId();
                if (apptId == exApptId)
                    continue;
                FullInstanceData defaultInstance = appt.getDefaultData();
                if (defaultInstance == null)
                    continue;
                boolean isTransparent = false;
                String transp = defaultInstance.getTransparency();
                isTransparent = IcalXmlStrMap.TRANSP_TRANSPARENT.equals(transp);
                long defaultDuration = 0;
                if (defaultInstance.getDuration() != null)
                    defaultDuration = defaultInstance.getDuration();
                String defaultFreeBusy = defaultInstance.getFreeBusyActual();
                for (Iterator<InstanceData> instIter = appt.instanceIterator(); instIter.hasNext(); ) {
                    InstanceData instance = instIter.next();
                    long instStart = instance.getDtStart() != null ? instance.getDtStart() : 0;
                    // Skip instances that are outside the time range but were returned due to alarm being in range.
                    if (instStart >= end)
                        continue;
                    long dur = defaultDuration;
                    if (instance.getDuration() != null)
                        dur = instance.getDuration();
                    if (dur <= 0)  // Only consider instances with non-zero, positive duration.
                        continue;
                    long instEnd = instStart + dur;

                    long recurIdDt = 0;
                    // Skip if instance is TRANSPARENT to free/busy searches.
                    if (instance instanceof FullInstanceData) {
                        FullInstanceData fullInst = (FullInstanceData) instance;
                        String transpInst = fullInst.getTransparency();
                        recurIdDt = fullInst.getRecurrenceId();
                        if (IcalXmlStrMap.TRANSP_TRANSPARENT.equals(transpInst))
                            continue;
                    } else if (isTransparent) {
                        continue;
                    }

                    String freeBusy = instance.getFreeBusyActual();
                    if (freeBusy == null)
                        freeBusy = defaultFreeBusy;
                    if (!IcalXmlStrMap.FBTYPE_FREE.equals(freeBusy)) {
                        FBInstance fbInst = new FBInstance(freeBusy, instStart, instEnd, apptId, recurIdDt);
                        Interval ival = new Interval(instStart, instEnd, freeBusy, fbInst);
                        intervals.addInterval(ival);
                    }
                }
            }
        }
        if (!accountAceAllowed && numAllowedFolders == 0 && !LC.freebusy_disable_nodata_status.booleanValue()) {
            Interval nodata = new Interval(start, end, IcalXmlStrMap.FBTYPE_NODATA);
            intervals.addInterval(nodata);
        }
        return new FreeBusy(name, intervals, start, end);
    }

    public static void main(String[] args) {
        IntervalList l = new IntervalList(0, 100);
        Interval toAdd;

        System.out.println("List: "+ l);

        toAdd = new Interval(50, 60, IcalXmlStrMap.FBTYPE_BUSY);
        l.addInterval(toAdd);
        System.out.println("Added: "+toAdd+ l);
        toAdd = new Interval(10, 20, IcalXmlStrMap.FBTYPE_BUSY_TENTATIVE);
        l.addInterval(toAdd);
        System.out.println("Added: "+toAdd+ l);
        toAdd = new Interval(20, 30, IcalXmlStrMap.FBTYPE_BUSY_UNAVAILABLE);
        l.addInterval(toAdd);
        System.out.println("Added: "+toAdd+ l);
        toAdd = new Interval(15, 35, IcalXmlStrMap.FBTYPE_BUSY);
        l.addInterval(toAdd);
        System.out.println("Added: "+toAdd+ l);

        try {
            Mailbox mbox = MailboxManager.getInstance().getMailboxById(1);
            FreeBusy fb = getFreeBusyList(Provisioning.getInstance().getAccountByMailbox(mbox), false, mbox, Provisioning.getInstance()
                .getAccountByMailbox(mbox).getName(), 0, Long.MAX_VALUE, FreeBusyQuery.CALENDAR_FOLDER_ALL, null);
            System.out.println(fb);
        } catch (ServiceException e){
            System.out.println("EXCEPTION: "+e);
            e.printStackTrace();
        }

    }
}
