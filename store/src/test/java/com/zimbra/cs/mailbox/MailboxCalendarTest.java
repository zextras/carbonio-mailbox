// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.calendar.ZCalendar.ZCalendarBuilder;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Appointment.CalendarMetadata;
import com.zimbra.cs.mailbox.calendar.IcalXmlStrMap;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.mailbox.calendar.cache.CalSummaryCache.CalendarDataResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MailboxCalendarTest extends MailboxTestSuite {

  private static final String ATTENDEE = "attendee@test.com";
  private static final long RANGE_START = Instant.parse("2030-01-01T00:00:00Z").toEpochMilli();
  private static final long RANGE_END = Instant.parse("2030-01-31T00:00:00Z").toEpochMilli();

  private Account organizer;
  private Mailbox mailbox;
  private MailboxCalendar calendar;

  @BeforeEach
  void setUp() throws Exception {
    organizer = createAccount().create();
    mailbox = mailboxOf(organizer);
    calendar = new MailboxCalendar(mailbox);
  }

  @Test
  void attendeeReplyUpdatesOrganizerAppointment() throws Exception {
    int id = addMeeting(organizer, "meeting-1");

    calendar.processICalReplies(null, ZCalendarBuilder.build(reply(organizer, "meeting-1")), null);

    assertEquals(IcalXmlStrMap.PARTSTAT_ACCEPTED, attendeePartStat(calendar, id));
  }

  @Test
  void replyForOtherLocalOrganizerUpdatesTheirAppointment() throws Exception {
    Account otherOrganizer = createAccount().create();
    MailboxCalendar otherCalendar = new MailboxCalendar(mailboxOf(otherOrganizer));
    int id = addMeeting(otherOrganizer, "meeting-1");

    calendar.processICalReplies(
        null, ZCalendarBuilder.build(reply(otherOrganizer, "meeting-1")), null);

    assertEquals(IcalXmlStrMap.PARTSTAT_ACCEPTED, attendeePartStat(otherCalendar, id));
  }

  @Test
  void changesOwnPartStatInReceivedInvitation() throws Exception {
    int id = addInvite(organizer, "meeting-1", "boss@test.com", organizer.getName());

    calendar.modifyPartStat(
        null, id, null, null, organizer.getName(), null, null, IcalXmlStrMap.PARTSTAT_DECLINED,
        false, 0, System.currentTimeMillis());

    assertEquals(
        IcalXmlStrMap.PARTSTAT_DECLINED, partStatOf(calendar, id, organizer.getName()));
  }

  @Test
  void findsAppointmentsByUid() throws Exception {
    int first = addMeeting(organizer, "meeting-1");
    int second = addMeeting(organizer, "meeting-2");

    Map<String, Appointment> found =
        calendar.getCalendarItemsByUid(null, List.of("meeting-1", "meeting-2"));

    assertEquals(first, found.get("meeting-1").getId());
    assertEquals(second, found.get("meeting-2").getId());
  }

  @Test
  void listsAppointmentsInRange() throws Exception {
    int id = addMeeting(organizer, "meeting-1");

    List<Integer> ids =
        calendar
            .listCalendarItemsForRange(null, RANGE_START, RANGE_END, Mailbox.ID_FOLDER_CALENDAR)
            .getAllIds();

    assertEquals(List.of(id), ids);
  }

  @Test
  void summarizesAppointmentsInRange() throws Exception {
    int id = addMeeting(organizer, "meeting-1");

    CalendarDataResult result =
        calendar.getCalendarSummaryForRange(
            null, Mailbox.ID_FOLDER_CALENDAR, RANGE_START, RANGE_END);

    assertEquals("meeting-1", result.data.getCalendarItemData(id).getUid());
  }

  @Test
  void returnsMetadataOfAppointmentsInRange() throws Exception {
    int id = addMeeting(organizer, "meeting-1");

    Collection<CalendarMetadata> metadata =
        calendar.getCalendarItemMetadata(Mailbox.ID_FOLDER_CALENDAR, RANGE_START, RANGE_END);

    CalendarMetadata only = metadata.iterator().next();
    assertEquals(1, metadata.size());
    assertEquals(id, only.itemId);
    assertEquals("meeting-1", only.uid);
  }

  @Test
  void enablesAndDisablesSharedCalendarReminder() throws Exception {
    Account owner = createAccount().create();
    Mountpoint mountpoint =
        new MailboxFolders(mailbox)
            .createMountpoint(
                null, Mailbox.ID_FOLDER_USER_ROOT, "shared", owner.getId(),
                Mailbox.ID_FOLDER_CALENDAR, null, MailItem.Type.APPOINTMENT, 0, (byte) 0, false);

    calendar.enableSharedReminder(null, mountpoint.getId(), true);
    boolean enabled = reload(mountpoint).isReminderEnabled();
    calendar.enableSharedReminder(null, mountpoint.getId(), false);

    assertTrue(enabled);
    assertFalse(reload(mountpoint).isReminderEnabled());
  }

  private Mailbox mailboxOf(Account account) throws Exception {
    return MailboxManager.getInstance().getMailboxByAccountId(account.getId());
  }

  private Mountpoint reload(Mountpoint mountpoint) throws Exception {
    return (Mountpoint)
        mailbox.getItemById(null, mountpoint.getId(), MailItem.Type.MOUNTPOINT);
  }

  private int addMeeting(Account owner, String uid) throws Exception {
    return addInvite(owner, uid, owner.getName(), ATTENDEE);
  }

  private int addInvite(Account owner, String uid, String organizerAddress, String attendeeAddress)
      throws Exception {
    String ical =
        "BEGIN:VCALENDAR\r\n"
            + "VERSION:2.0\r\n"
            + "PRODID:-//test//EN\r\n"
            + "METHOD:REQUEST\r\n"
            + "BEGIN:VEVENT\r\n"
            + "UID:" + uid + "\r\n"
            + "SEQUENCE:0\r\n"
            + "DTSTAMP:20300101T000000Z\r\n"
            + "DTSTART:20300110T100000Z\r\n"
            + "DTEND:20300110T110000Z\r\n"
            + "SUMMARY:Meeting\r\n"
            + "ORGANIZER:mailto:" + organizerAddress + "\r\n"
            + "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE:mailto:" + attendeeAddress + "\r\n"
            + "END:VEVENT\r\n"
            + "END:VCALENDAR\r\n";
    Invite invite = Invite.createFromCalendar(owner, "", ZCalendarBuilder.build(ical), true).get(0);
    return new MailboxCalendar(mailboxOf(owner))
        .addInvite(null, invite, Mailbox.ID_FOLDER_CALENDAR)
        .calItemId;
  }

  private static String reply(Account owner, String uid) {
    return "BEGIN:VCALENDAR\r\n"
        + "VERSION:2.0\r\n"
        + "PRODID:-//test//EN\r\n"
        + "METHOD:REPLY\r\n"
        + "BEGIN:VEVENT\r\n"
        + "UID:" + uid + "\r\n"
        + "SEQUENCE:0\r\n"
        + "DTSTAMP:20300102T000000Z\r\n"
        + "DTSTART:20300110T100000Z\r\n"
        + "DTEND:20300110T110000Z\r\n"
        + "ORGANIZER:mailto:" + owner.getName() + "\r\n"
        + "ATTENDEE;PARTSTAT=ACCEPTED:mailto:" + ATTENDEE + "\r\n"
        + "END:VEVENT\r\n"
        + "END:VCALENDAR\r\n";
  }

  private static String attendeePartStat(MailboxCalendar calendar, int id) throws Exception {
    return partStatOf(calendar, id, ATTENDEE);
  }

  private static String partStatOf(MailboxCalendar calendar, int id, String address)
      throws Exception {
    return calendar
        .getCalendarItemById(null, id)
        .getDefaultInviteOrNull()
        .getMatchingAttendee(address)
        .getPartStat();
  }
}
