package com.zimbra.cs.service.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.soap.SoapTestSuite;
import com.zimbra.soap.mail.message.GetFreeBusyRequest;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("api")
class GetFreeBusyTest extends SoapTestSuite {

  private static final long START = 1_800_000_000_000L;
  private static final long END = START + 3_600_000L;

  @Test
  void returnsNoDataForAnAddressOutsideTheDirectory() throws Exception {
    final var requestor = createAccount().create();
    final var request = new GetFreeBusyRequest(START, END);
    request.setName("someone@external.example");

    final var response = getSoapClient().executeSoap(requestor, request);

    assertEquals(HttpStatus.SC_OK, response.statusCode());
    assertTrue(
        response
            .body()
            .contains(
                "<usr id=\"someone@external.example\"><n s=\"" + START + "\" e=\"" + END + "\"/></usr>"),
        response.body());
  }
}
