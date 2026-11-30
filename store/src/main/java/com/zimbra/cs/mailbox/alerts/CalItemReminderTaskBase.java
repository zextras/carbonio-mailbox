// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox.alerts;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.mailbox.Appointment;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxCalendar;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.ScheduledTask;
import com.zimbra.cs.mailbox.calendar.Invite;

/**
 */
public abstract class CalItemReminderTaskBase extends ScheduledTask {

    static final String CAL_ITEM_ID_PROP_NAME = "calItemId";
    static final String INV_ID_PROP_NAME = "invId";
    static final String COMP_NUM_PROP_NAME = "compNum";
    static final String NEXT_INST_START_PROP_NAME = "nextInstStart";

    /**
     * Computes a result, or throws an exception if unable to do so.
     *
     * @return computed result
     * @throws Exception if unable to compute a result
     */
    public Appointment call() throws Exception {
        if (ZimbraLog.scheduler.isDebugEnabled())
            ZimbraLog.scheduler.debug("Running task %s", this);
        Mailbox mbox = MailboxManager.getInstance().getMailboxById(getMailboxId());
        if (mbox == null) {
            ZimbraLog.scheduler.error("Mailbox with id %s does not exist", getMailboxId());
            return null;
        }
        Integer calItemId = Integer.valueOf(getProperty(CAL_ITEM_ID_PROP_NAME));
        Appointment calItem;
        try {
            calItem = new MailboxCalendar(mbox).getCalendarItemById(null, calItemId);
        } catch (ServiceException e) {
            ZimbraLog.scheduler.warn("Calendar item with id %s does not exist", calItemId);
            return null;
        }
        if (calItem.inTrash()) {
            ZimbraLog.scheduler.debug("Calendar item with id %s is in Trash", calItemId);
            return null;
        }
        Integer invId = Integer.valueOf(getProperty(INV_ID_PROP_NAME));
        Integer compNum = Integer.valueOf(getProperty(COMP_NUM_PROP_NAME));
        Invite invite = calItem.getInvite(invId, compNum);
        if (invite == null) {
            ZimbraLog.scheduler.warn("Invite with id %s and comp num %s does not exist", invId, compNum);
            return null;
        }
        sendReminder(calItem, invite);
        return calItem;
    }

    protected abstract void sendReminder(Appointment calItem, Invite invite) throws Exception;
}
