// SPDX-FileCopyrightText: 2022 Synacor, Inc.
//
// SPDX-License-Identifier: Zimbra-1.3

package com.zimbra.cs.service.mail;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.zimbra.common.mime.MimeConstants;
import com.zimbra.common.mime.shim.JavaMailInternetAddress;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Appointment;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxLock;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mailbox.calendar.CalendarMailSender;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.mailbox.calendar.ZAttendee;
import com.zimbra.cs.service.mail.CalendarRequest.MailSendQueue;
import com.zimbra.soap.ZimbraSoapContext;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import javax.mail.Address;
import javax.mail.internet.InternetAddress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

@Disabled
public class CalendarRequestTest {

  private ZimbraSoapContext zsc;
  private OperationContext octxt;
  private Mailbox mbox;
  private Appointment calItem;
  private ZAttendee addedAttendee1;
  private ZAttendee addedAttendee2;
  private MailSendQueue sendQueue;
  private Invite invite1;
  private Invite invite2;
  private Account account;
  private javax.mail.internet.MimeMessage mm;
  private javax.mail.internet.MimeMessage mm2;

  /**
   * @throws java.lang.Exception
   */
  @BeforeEach
  public void setUp() throws Exception {
    Field lock = Mailbox.class.getDeclaredField("lock");
    lock.setAccessible(true);
    MailboxLock mboxLock = mock(MailboxLock.class);
    mbox = mock(Mailbox.class);
    lock.set(mbox, mboxLock);
    octxt = mock(OperationContext.class);
    invite1 = mock(Invite.class);
    invite2 = mock(Invite.class);
    calItem = mock(Appointment.class);
    sendQueue = new CalendarRequest.MailSendQueue();
  }

 /**
  * Test method for {@link
   * com.zimbra.cs.service.mail.CalendarRequest#notifyCalendarItem(com.zimbra.soap.ZimbraSoapContext,
   * com.zimbra.cs.mailbox.OperationContext, com.zimbra.cs.account.Account,
   * com.zimbra.cs.mailbox.Mailbox, Appointment, boolean, java.util.List,
   * boolean, com.zimbra.cs.service.mail.CalendarRequest.MailSendQueue)}.
  *
  * @throws Exception
   */
 @Test
 void testNotifyCalendarItem() throws Exception {

  JavaMailInternetAddress emailAddress =
    new JavaMailInternetAddress("test@zimbra.com", "test", MimeConstants.P_CHARSET_UTF8);

  List<Address> addressList = new ArrayList<Address>();
  addressList.add((Address) new InternetAddress("test1@zimbra.com", "Test 1"));
  addressList.add((Address) new InternetAddress("test2@zimbra.com", "Test 2"));
  List<ZAttendee> attendeeList = new ArrayList<ZAttendee>();
  attendeeList.add(addedAttendee1);
  attendeeList.add(addedAttendee2);

  doReturn(System.currentTimeMillis()).when(octxt.getTimestamp());

  doReturn(1).when(invite1).getMailItemId();
  doReturn(2).when(invite2).getMailItemId();
  doReturn(attendeeList).when(invite1).getAttendees();
  doReturn(attendeeList).when(invite2).getAttendees();
  doReturn(true).when(invite2).hasRecurId();

  when(calItem.isPublic()).thenReturn(true);
  when(calItem.allowPrivateAccess(account, true)).thenReturn(true);
  when(calItem.getId()).thenReturn(1);
  when(calItem.getInvites()).thenReturn(new Invite[]{invite1, invite2});
  when(calItem.getSubpartMessage(1)).thenReturn(mm);
  when(calItem.getSubpartMessage(2)).thenReturn(mm2);

  when(calItem.getType()).thenReturn(MailItem.Type.APPOINTMENT);
  when(mbox.getItemById(octxt, calItem.getId(), MailItem.Type.UNKNOWN)).thenReturn(calItem);
  try (MockedStatic<CalendarMailSender> calendarMailSenderMockedStatic =
    mockStatic(CalendarMailSender.class);
    MockedStatic<CalendarRequest> calendarRequestMockedStatic = mockStatic(CalendarRequest.class)) {
    calendarMailSenderMockedStatic
        .when(() -> CalendarMailSender.toListFromAttendees(attendeeList))
        .thenReturn(addressList);
    calendarRequestMockedStatic
        .when(() -> CalendarRequest.isOnBehalfOfRequest(any(ZimbraSoapContext.class)))
        .thenReturn(false);
    calendarRequestMockedStatic
        .when(() -> CalendarRequest.getAuthenticatedAccount(any(ZimbraSoapContext.class)))
        .thenReturn(account);

    CalendarRequest.notifyCalendarItem(
        zsc, octxt, account, mbox, calItem, true, attendeeList, true, sendQueue);
    assertEquals(1, sendQueue.queue.size());
  }
 }

}
