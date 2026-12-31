// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoginAsGrantReportTest extends MailboxTestSuite {

  private final InMemoryAppender appender = new InMemoryAppender();
  private Account owner;
  private Account grantee;

  @BeforeEach
  void setUp() throws Exception {
    owner = createAccount().create();
    grantee = createAccount().create();
    appender.start();
    ZimbraLog.acl.setLevel(com.zimbra.common.util.Log.Level.info);
    aclLogger().addAppender(appender);
  }

  @AfterEach
  void tearDown() throws Exception {
    aclLogger().removeAppender(appender);
    clearData();
    initData();
  }

  @Test
  void logsTheCountAndEveryGrantFound() throws Exception {
    ExistingAces.add(owner, grantee.getId() + " usr " + RightConsts.RT_loginAs);

    report(new LoginAsGrants(Provisioning::getInstance));

    assertTrue(appender.has("Found 1 loginAs grants"), appender.lines.toString());
    assertTrue(
        appender.has(
            "loginAs grant found, target: account "
                + owner.getName()
                + ", grantee: "
                + grantee.getName()),
        appender.lines.toString());
  }

  @Test
  void saysWhenNoGrantIsFound() {
    report(new LoginAsGrants(Provisioning::getInstance));

    assertTrue(appender.has("No loginAs grants found"), appender.lines.toString());
  }

  @Test
  void reportsThatTheCallbackIsActive() {
    report(new LoginAsGrants(Provisioning::getInstance));

    assertEquals(List.of(), appender.linesContaining("callback is not active"));
  }

  @Test
  void logsSearchFailuresWithoutThrowing() {
    final var failing =
        new LoginAsGrants(Provisioning::getInstance) {
          @Override
          public List<LoginAsGrants.LoginAsGrant> find() throws ServiceException {
            throw ServiceException.FAILURE("directory unavailable", null);
          }
        };

    report(failing);

    assertTrue(appender.has("Unable to search for loginAs grants"), appender.lines.toString());
  }

  private static void report(LoginAsGrants grants) {
    new LoginAsGrantReport(grants).run();
  }

  private static Logger aclLogger() {
    return (Logger) LogManager.getLogger("zimbra.acl");
  }

  private static class InMemoryAppender extends AbstractAppender {

    private final List<String> lines = new CopyOnWriteArrayList<>();

    InMemoryAppender() {
      super("loginas-report-test", null, null, true, Property.EMPTY_ARRAY);
    }

    @Override
    public void append(LogEvent event) {
      lines.add(event.getMessage().getFormattedMessage());
    }

    boolean has(String text) {
      return !linesContaining(text).isEmpty();
    }

    List<String> linesContaining(String text) {
      return lines.stream().filter(line -> line.contains(text)).toList();
    }
  }
}
