// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockserver.integration.ClientAndServer.startClientAndServer;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import com.zimbra.common.auth.ZAuthToken;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.integration.ClientAndServer;

class UserServletRemoteResourceTest {

  private static final String CONTENT = "remote content";
  private static ClientAndServer remoteServer;

  @BeforeAll
  static void startRemoteServer() {
    remoteServer = startClientAndServer();
    remoteServer
        .when(request().withPath("/content"))
        .respond(response(CONTENT).withStatusCode(200));
  }

  @AfterAll
  static void stopRemoteServer() {
    remoteServer.stop();
  }

  @ParameterizedTest
  @ValueSource(ints = {403, 404, 502})
  void failedFetchesDoNotExhaustTheInternalConnectionPool(int failureStatus) {
    String failurePath = "/failure-" + failureStatus;
    remoteServer
        .when(request().withPath(failurePath))
        .respond(response("failure body").withStatusCode(failureStatus));
    int moreThanMaxConnectionsPerHost =
        LC.httpclient_internal_connmgr_max_host_connections.intValue() + 1;

    byte[] content =
        assertTimeoutPreemptively(
            Duration.ofSeconds(30),
            () -> {
              for (int i = 0; i < moreThanMaxConnectionsPerHost; i++) {
                assertThrows(ServiceException.class, () -> fetch(failurePath));
              }
              return fetch("/content");
            });

    assertArrayEquals(CONTENT.getBytes(StandardCharsets.UTF_8), content);
  }

  private static byte[] fetch(String path) throws ServiceException {
    String url = "http://localhost:" + remoteServer.getPort() + path;
    return UserServlet.getRemoteResource(new ZAuthToken("token"), url).getSecond();
  }
}
