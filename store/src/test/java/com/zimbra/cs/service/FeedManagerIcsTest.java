// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mime.MimeConstants;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.service.FeedManager.RemoteDataInfo;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.Test;

class FeedManagerIcsTest extends MailboxTestSuite {

	@Test
	void parsesIcsFeed() throws Exception {
		Account account = createAccount().create();
		String ics = String.join("\r\n",
				"BEGIN:VCALENDAR",
				"VERSION:2.0",
				"PRODID:test",
				"BEGIN:VEVENT",
				"UID:event-1",
				"DTSTAMP:20261201T100000Z",
				"DTSTART:20261210T100000Z",
				"DTEND:20261210T110000Z",
				"SUMMARY:Holiday",
				"END:VEVENT",
				"END:VCALENDAR",
				"");

		List<?> items = FeedManager.retrieveRemoteDatasource(account, remoteData(ics), null).getItems();

		assertEquals(1, items.size());
		assertEquals("event-1", ((Invite) items.get(0)).getUid());
	}

	private static RemoteDataInfo remoteData(String body) {
		BufferedInputStream content = new BufferedInputStream(
				new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
		return new RemoteDataInfo(HttpStatus.OK_200, 0, content, MimeConstants.P_CHARSET_UTF8, 0);
	}
}
