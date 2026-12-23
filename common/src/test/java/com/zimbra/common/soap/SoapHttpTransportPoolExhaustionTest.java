// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.common.soap;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SoapHttpTransportPoolExhaustionTest {

  private static HttpServer remoteServer;
  private static String baseUri;

  @BeforeAll
  static void startRemoteServer() throws IOException {
    remoteServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    remoteServer.createContext("/success", exchange -> respond(exchange, 200, "<NoOpResponse/>"));
    remoteServer.setExecutor(null);
    remoteServer.start();
    baseUri = "http://localhost:" + remoteServer.getAddress().getPort() + "/";
  }

  @AfterAll
  static void stopRemoteServer() {
    remoteServer.stop(0);
  }

  /**
   * SoapHttpTransport.invoke() used to throw PROXY_ERROR on a status outside {200, 500, 422}
   * before ever reading the response entity, and the finally block's
   * method.releaseConnection() does not return an obtained-but-unconsumed response's connection
   * to ZimbraHttpConnectionManager's shared internal pool. One call more than the per-host pool
   * limit to the same host used to be enough to permanently block every subsequent internal SOAP
   * call to that host inside AbstractConnPool.getPoolEntryBlocking() (CO-4941's counterpart in
   * SoapHttpTransport; see UserServletRemoteResourceTest for the UserServlet occurrence that was
   * fixed first).
   */
  @ParameterizedTest
  @ValueSource(ints = {403, 404, 502})
  void failedCallsDoNotExhaustTheInternalConnectionPool(int failureStatus) throws IOException {
    String failurePath = "failure-" + failureStatus;
    remoteServer.createContext("/" + failurePath, exchange -> respond(exchange, failureStatus, "failure body"));
    int moreThanMaxConnectionsPerHost = LC.httpclient_internal_connmgr_max_host_connections.intValue() + 1;

    assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () -> {
          for (int i = 0; i < moreThanMaxConnectionsPerHost; i++) {
            assertThrows(ServiceException.class, () -> invoke(failurePath));
          }
          assertDoesNotThrow(() -> invoke("success"));
        });
  }

  private static Element invoke(String documentName) throws IOException, ServiceException {
    SoapHttpTransport transport = new SoapHttpTransport(baseUri);
    return transport.invoke(new Element.XMLElement(documentName), true, true, null, null, null);
  }

  private static void respond(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
