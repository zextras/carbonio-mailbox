// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.db;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.db.DbPool.DbConnection;
import com.zimbra.cs.mailbox.Mailbox;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

public final class DbTagTotals {

  public record Totals(int itemCount, int unread, long version) {}

  private DbTagTotals() {}

  public static void add(Mailbox mbox, int tagId, int countDelta, int unreadDelta)
      throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "UPDATE tag_totals SET item_count = item_count + ?, unread = unread + ?,"
                + " version = version + 1 WHERE account_id = ? AND tag_id = ?")) {
      stmt.setInt(1, countDelta);
      stmt.setInt(2, unreadDelta);
      stmt.setString(3, mbox.getAccountId());
      stmt.setInt(4, tagId);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("updating totals of tag " + tagId, e);
    }
  }

  public static void set(Mailbox mbox, int tagId, int itemCount, int unread)
      throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "INSERT INTO tag_totals (account_id, tag_id, item_count, unread, version)"
                + " VALUES (?, ?, ?, ?, 1) ON DUPLICATE KEY UPDATE item_count = VALUES(item_count),"
                + " unread = VALUES(unread), version = version + 1")) {
      stmt.setString(1, mbox.getAccountId());
      stmt.setInt(2, tagId);
      stmt.setInt(3, itemCount);
      stmt.setInt(4, unread);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("setting totals of tag " + tagId, e);
    }
  }

  public static void insertIfMissing(Mailbox mbox, int tagId, int itemCount, int unread)
      throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "INSERT INTO tag_totals (account_id, tag_id, item_count, unread, version)"
                + " VALUES (?, ?, ?, ?, 0) ON DUPLICATE KEY UPDATE account_id = account_id")) {
      stmt.setString(1, mbox.getAccountId());
      stmt.setInt(2, tagId);
      stmt.setInt(3, itemCount);
      stmt.setInt(4, unread);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("creating totals of tag " + tagId, e);
    }
  }

  public static Map<Integer, Totals> load(Mailbox mbox) throws ServiceException {
    return load(mbox.getOperationConnection(), mbox.getAccountId());
  }

  public static Map<Integer, Totals> load(DbConnection conn, String accountId)
      throws ServiceException {
    Map<Integer, Totals> totals = new HashMap<>();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "SELECT tag_id, item_count, unread, version FROM tag_totals WHERE account_id = ?")) {
      stmt.setString(1, accountId);
      try (ResultSet rs = stmt.executeQuery()) {
        while (rs.next()) {
          totals.put(rs.getInt(1), new Totals(rs.getInt(2), rs.getInt(3), rs.getLong(4)));
        }
      }
    } catch (SQLException e) {
      throw ServiceException.FAILURE("loading tag totals of account " + accountId, e);
    }
    return totals;
  }

  public static void delete(Mailbox mbox, int tagId) throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement("DELETE FROM tag_totals WHERE account_id = ? AND tag_id = ?")) {
      stmt.setString(1, mbox.getAccountId());
      stmt.setInt(2, tagId);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("deleting totals of tag " + tagId, e);
    }
  }

  public static void deleteAll(DbConnection conn, String accountId) throws ServiceException {
    try (PreparedStatement stmt =
        conn.prepareStatement("DELETE FROM tag_totals WHERE account_id = ?")) {
      stmt.setString(1, accountId);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("deleting tag totals of account " + accountId, e);
    }
  }
}
